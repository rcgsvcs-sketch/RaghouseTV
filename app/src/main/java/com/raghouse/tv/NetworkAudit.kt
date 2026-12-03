package com.raghouse.tv

import android.content.Context
import android.net.ConnectivityManager
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.net.ConnectException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.Calendar
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

data class NetDevice(
    val ip: String,
    val name: String?,
    val ports: List<Int>,
    val isRouter: Boolean,
    val isThisTv: Boolean,
    val isNew: Boolean,
    val upnp: String?,
)

/** level: "high", "medium", "low" or "ok" */
data class Finding(val level: String, val title: String, val advice: String, val ip: String? = null)

/**
 * Checks your home Wi-Fi from the TV: which devices are on it, which ones
 * have risky doors (ports) open, whether a new device showed up, and a few
 * settings on the TV itself. It only looks at your own local network and
 * changes nothing. It runs by itself around 3 AM and whenever you ask.
 */
object NetworkAudit {
    private const val TAG = "RagHouseNet"

    /** Port -> (level, what it is, what to do) */
    private val RISKY = mapOf(
        23 to Triple("high", "Telnet is open", "Telnet sends passwords as plain text. Turn it off in this device's settings, or replace the device if it can't be turned off."),
        5555 to Triple("high", "Android debugging (ADB) is open over Wi-Fi", "Anyone on your Wi-Fi can take control of this device. Turn off \"ADB debugging\" / \"Network debugging\" in its developer options."),
        3389 to Triple("high", "Remote Desktop is open", "Only leave Remote Desktop on if you use it, with a strong password."),
        5900 to Triple("high", "Screen sharing (VNC) is open", "Only leave VNC on if you use it, with a strong password."),
        21 to Triple("medium", "FTP file sharing is open", "FTP sends passwords as plain text. Turn it off if you don't use it."),
        445 to Triple("medium", "Windows file sharing (SMB) is open", "Fine for a home PC or storage box you trust. Make sure shared folders have passwords."),
        139 to Triple("medium", "Old Windows file sharing (NetBIOS) is open", "Turn off old SMBv1 / NetBIOS sharing if you don't need it."),
        554 to Triple("medium", "A camera video stream (RTSP) is reachable", "Make sure this camera has its own strong password, not the factory one."),
        1883 to Triple("medium", "A smart-home hub (MQTT) is open without encryption", "Make sure it requires a username and password."),
        22 to Triple("low", "Remote login (SSH) is open", "OK if you use it. Use a strong password or keys."),
        9100 to Triple("low", "A printer accepts jobs from anyone on the Wi-Fi", "Normal for home printers."),
    )
    private val ALIVE_PORTS = intArrayOf(80, 443, 62078, 7000, 8008, 22, 445, 139, 53, 8080, 5555, 9100, 554, 1883)
    private val ALL_PORTS = (ALIVE_PORTS.toList() + RISKY.keys + listOf(23, 21, 3389, 5900, 8443, 8009)).distinct().sorted()

    private lateinit var appCtx: Context
    private val worker = Executors.newSingleThreadScheduledExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    @Volatile var running = false
        private set
    @Volatile var progress = 0
        private set

    fun init(ctx: Context) {
        if (::appCtx.isInitialized) return
        appCtx = ctx.applicationContext
        // Check every 30 minutes whether it's time for the nightly scan (around 3 AM)
        worker.scheduleWithFixedDelay({
            val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
            val last = Prefs.prefs.getLong("netLast", 0L)
            if (hour == 3 && System.currentTimeMillis() - last > 20 * 3_600_000L) scan()
        }, 5, 30, TimeUnit.MINUTES)
    }

    fun addListener(l: () -> Unit) = listeners.add(l)
    fun removeListener(l: () -> Unit) = listeners.remove(l)
    private fun changed() = main.post { listeners.forEach { it() } }

    fun scanNow() {
        if (running) return
        worker.execute { scan() }
    }

    // ---------------- Saved results ----------------

    fun lastScan(): Long = Prefs.prefs.getLong("netLast", 0L)

    fun devices(): List<NetDevice> {
        val arr = readArray("netDevices")
        return (0 until arr.length()).map {
            val o = arr.getJSONObject(it)
            val p = o.optJSONArray("ports") ?: JSONArray()
            NetDevice(
                o.getString("ip"), o.optString("name").ifBlank { null },
                (0 until p.length()).map { i -> p.getInt(i) },
                o.optBoolean("router"), o.optBoolean("tv"), o.optBoolean("new"),
                o.optString("upnp").ifBlank { null },
            )
        }
    }

    fun findings(): List<Finding> {
        val arr = readArray("netFindings")
        return (0 until arr.length()).map {
            val o = arr.getJSONObject(it)
            Finding(o.getString("level"), o.getString("title"), o.getString("advice"), o.optString("ip").ifBlank { null })
        }
    }

    /** Remembers every device seen so far as "known", so only new ones get flagged. */
    fun markAllKnown() {
        val known = knownKeys().toMutableSet()
        devices().forEach { known.add(keyOf(it.ip, it.name)) }
        Prefs.prefs.edit().putString("netKnown", JSONArray(known.toList()).toString()).apply()
        val arr = JSONArray()
        devices().forEach { arr.put(toJson(it.copy(isNew = false))) }
        val f = JSONArray()
        findings().filter { !it.title.startsWith("New device") }.forEach { f.put(toJson(it)) }
        Prefs.prefs.edit().putString("netDevices", arr.toString()).putString("netFindings", f.toString()).apply()
        changed()
    }

    // ---------------- The scan ----------------

    private fun scan() {
        if (running) return
        running = true
        progress = 0
        changed()
        try {
            val myIp = Prefs.localIp() ?: throw IllegalStateException("The TV isn't on Wi-Fi.")
            val prefix = myIp.substringBeforeLast(".")
            val (gateway, dns) = networkInfo()

            // 1. Find devices: knock on a few common doors of every address on this network.
            //    A device answers either by opening or by refusing; silence means nobody's there.
            val pool = Executors.newFixedThreadPool(32)
            val alive = java.util.Collections.synchronizedMap(HashMap<String, MutableList<Int>>())
            val done = AtomicInteger(0)
            for (host in 1..254) {
                val ip = "$prefix.$host"
                pool.execute {
                    if (ip != myIp) {
                        for (port in ALIVE_PORTS) {
                            val r = knock(ip, port, 350)
                            if (r != Knock.SILENT) {
                                alive.getOrPut(ip) { mutableListOf() }
                                break
                            }
                        }
                    }
                    progress = done.incrementAndGet() * 60 / 254
                }
            }
            pool.shutdown()
            pool.awaitTermination(3, TimeUnit.MINUTES)
            if (gateway != null && gateway.startsWith("$prefix.")) alive.getOrPut(gateway) { mutableListOf() }
            changed()

            // 2. For each device found, check every door on the list
            val pool2 = Executors.newFixedThreadPool(16)
            val found = alive.keys.toList()
            val done2 = AtomicInteger(0)
            for (ip in found) {
                pool2.execute {
                    val open = ALL_PORTS.filter { knock(ip, it, 600) == Knock.OPEN }
                    alive[ip] = open.toMutableList()
                    progress = 60 + done2.incrementAndGet() * 30 / maxOf(1, found.size)
                }
            }
            pool2.shutdown()
            pool2.awaitTermination(3, TimeUnit.MINUTES)

            // 3. Ask devices to describe themselves (UPnP / SSDP)
            val upnp = ssdp()
            progress = 95
            changed()

            // 4. Put it together
            val known = knownKeys()
            val firstScan = known.isEmpty()
            val devices = ArrayList<NetDevice>()
            devices.add(NetDevice(myIp, "This TV (Rag House)", emptyList(), false, true, false, null))
            for (ip in found.sortedBy { it.substringAfterLast(".").toIntOrNull() ?: 0 }) {
                val name = try {
                    InetAddress.getByName(ip).canonicalHostName.takeIf { it != ip }
                } catch (_: Exception) {
                    null
                }
                val isNew = !firstScan && keyOf(ip, name) !in known
                devices.add(NetDevice(ip, name, alive[ip] ?: emptyList(), ip == gateway, false, isNew, upnp[ip]))
            }

            val findings = ArrayList<Finding>()
            findings.addAll(checkThisTv())
            findings.addAll(checkWifi())
            for (d in devices) {
                val label = d.name ?: d.ip
                if (d.isNew) findings.add(Finding("medium", "New device on your Wi-Fi: $label", "If you don't recognize it, change your Wi-Fi password. Otherwise mark it as known.", d.ip))
                for (p in d.ports) RISKY[p]?.let { (lvl, title, advice) ->
                    findings.add(Finding(lvl, "$title on ${if (d.isRouter) "your router" else label}", advice, d.ip))
                }
                if (d.isRouter) {
                    if (d.upnp?.contains("InternetGatewayDevice", true) == true) {
                        findings.add(Finding("medium", "UPnP is on in your router", "UPnP lets apps and gadgets open doors from the internet into your home by themselves. Turn it off in the router's settings unless a game console needs it.", d.ip))
                    }
                    if (80 in d.ports && 443 !in d.ports) {
                        findings.add(Finding("low", "Router settings page has no encryption", "Fine at home. Make sure the router's admin password isn't the one printed on the sticker.", d.ip))
                    }
                }
            }
            if (gateway == null) findings.add(Finding("low", "Couldn't find your router", "The scan still listed other devices."))
            dns.takeIf { it.isNotEmpty() }?.let {
                findings.add(Finding("ok", "DNS servers: ${it.joinToString(", ")}", "These look up website names for the TV. If you don't recognize them and didn't set them, check your router."))
            }
            if (findings.none { it.level == "high" || it.level == "medium" }) {
                findings.add(0, Finding("ok", "No serious problems found", "Rag House will check again tonight around 3 AM."))
            }
            findings.sortBy { listOf("high", "medium", "low", "ok").indexOf(it.level) }

            if (firstScan) {
                // The first scan sets what "normal" looks like
                val keys = devices.map { keyOf(it.ip, it.name) }
                Prefs.prefs.edit().putString("netKnown", JSONArray(keys).toString()).apply()
            }

            val dArr = JSONArray(); devices.forEach { dArr.put(toJson(it)) }
            val fArr = JSONArray(); findings.forEach { fArr.put(toJson(it)) }
            Prefs.prefs.edit()
                .putString("netDevices", dArr.toString())
                .putString("netFindings", fArr.toString())
                .putLong("netLast", System.currentTimeMillis())
                .apply()

            val serious = findings.count { it.level == "high" }
            val newOnes = devices.count { it.isNew }
            SecurityLog.add(
                "Network check: ${devices.size} devices, $serious serious problem(s), $newOnes new device(s)",
                alert = serious > 0 || newOnes > 0,
            )
        } catch (e: Exception) {
            Log.w(TAG, "scan failed", e)
            SecurityLog.add("Network check couldn't finish: ${e.message ?: "unknown error"}")
        } finally {
            running = false
            progress = 100
            changed()
        }
    }

    private enum class Knock { OPEN, REFUSED, SILENT }

    private fun knock(ip: String, port: Int, timeout: Int): Knock {
        val s = Socket()
        return try {
            s.connect(InetSocketAddress(ip, port), timeout)
            Knock.OPEN
        } catch (_: ConnectException) {
            Knock.REFUSED // someone's home, but that door is closed
        } catch (_: SocketTimeoutException) {
            Knock.SILENT
        } catch (_: Exception) {
            Knock.SILENT
        } finally {
            try { s.close() } catch (_: Exception) {}
        }
    }

    /** Sends one UPnP "who's there" message and collects the replies for 3 seconds. */
    private fun ssdp(): Map<String, String> {
        val out = HashMap<String, String>()
        val wifi = appCtx.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val lock = wifi?.createMulticastLock("raghouse-ssdp")
        try {
            lock?.acquire()
            DatagramSocket().use { sock ->
                sock.soTimeout = 3000
                val msg = "M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: \"ssdp:discover\"\r\nMX: 2\r\nST: ssdp:all\r\n\r\n".toByteArray()
                sock.send(DatagramPacket(msg, msg.size, InetAddress.getByName("239.255.255.250"), 1900))
                val buf = ByteArray(2048)
                val end = System.currentTimeMillis() + 3000
                while (System.currentTimeMillis() < end) {
                    val p = DatagramPacket(buf, buf.size)
                    try {
                        sock.receive(p)
                    } catch (_: SocketTimeoutException) {
                        break
                    }
                    val text = String(p.data, 0, p.length)
                    val ip = p.address.hostAddress ?: continue
                    val server = Regex("(?im)^server:(.*)$").find(text)?.groupValues?.get(1)?.trim() ?: ""
                    val st = Regex("(?im)^st:(.*)$").find(text)?.groupValues?.get(1)?.trim() ?: ""
                    out[ip] = ((out[ip] ?: "") + " " + server + " " + st).trim().take(300)
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "ssdp failed", e)
        } finally {
            try { lock?.release() } catch (_: Exception) {}
        }
        return out
    }

    /** The router's address and DNS servers. */
    private fun networkInfo(): Pair<String?, List<String>> {
        return try {
            val cm = appCtx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val lp = cm.getLinkProperties(cm.activeNetwork) ?: return null to emptyList()
            val gw = lp.routes.firstOrNull { it.isDefaultRoute && it.gateway is Inet4Address }?.gateway?.hostAddress
            val dns = lp.dnsServers.filterIsInstance<Inet4Address>().mapNotNull { it.hostAddress }
            gw to dns
        } catch (_: Exception) {
            null to emptyList()
        }
    }

    /** Settings on the TV itself. */
    private fun checkThisTv(): List<Finding> {
        val out = ArrayList<Finding>()
        val cr = appCtx.contentResolver
        val adb = try { Settings.Global.getInt(cr, Settings.Global.ADB_ENABLED, 0) == 1 } catch (_: Exception) { false }
        val adbWifi = try { Settings.Global.getInt(cr, "adb_wifi_enabled", 0) == 1 } catch (_: Exception) { false }
        if (adbWifi) {
            out.add(Finding("high", "This TV allows debugging over Wi-Fi", "Anyone on your Wi-Fi could control the TV. Go to Settings > System > Developer options and turn off Network/Wireless debugging."))
        } else if (adb) {
            out.add(Finding("medium", "Developer debugging (ADB) is on for this TV", "Turn off USB/ADB debugging in Settings > System > Developer options when you're done setting up."))
        }
        // Can the Downloader app (or others) still install apps?
        try {
            val pm = appCtx.packageManager
            val installers = listOf("com.esaba.downloader", "com.ixigo.sendfiles", "com.yablio.sendfilestotv")
                .filter { pkg ->
                    try {
                        pm.getPackageInfo(pkg, 0); true
                    } catch (_: Exception) {
                        false
                    }
                }
            if (installers.isNotEmpty()) {
                out.add(Finding("low", "An app that installs other apps is on this TV", "When you're not installing anything, go to Settings > Apps > Security & restrictions > Unknown sources and turn Downloader off."))
            }
        } catch (_: Exception) {
        }
        return out
    }

    /** How the TV's Wi-Fi connection is protected. */
    @Suppress("DEPRECATION")
    private fun checkWifi(): List<Finding> {
        if (Build.VERSION.SDK_INT < 31) return emptyList()
        return try {
            val wifi = appCtx.getSystemService(Context.WIFI_SERVICE) as WifiManager
            when (wifi.connectionInfo.currentSecurityType) {
                0 -> listOf(Finding("high", "Your Wi-Fi has no password", "Anyone nearby can join and see what's on your network. Turn on WPA2 or WPA3 in your router."))
                1 -> listOf(Finding("high", "Your Wi-Fi uses old WEP security", "WEP can be cracked in minutes. Switch your router to WPA2 or WPA3."))
                2 -> listOf(Finding("ok", "Wi-Fi uses WPA2 with a password", "Good. If your router offers WPA3, that's even better."))
                4 -> listOf(Finding("ok", "Wi-Fi uses WPA3", "Great, that's the strongest home Wi-Fi security."))
                else -> emptyList()
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    // ---------------- Helpers ----------------

    private fun keyOf(ip: String, name: String?) = name ?: ip

    private fun knownKeys(): Set<String> {
        val arr = readArray("netKnown")
        return (0 until arr.length()).map { arr.getString(it) }.toSet()
    }

    private fun readArray(key: String): JSONArray = try {
        JSONArray(Prefs.prefs.getString(key, "[]"))
    } catch (_: Exception) {
        JSONArray()
    }

    private fun toJson(d: NetDevice) = JSONObject()
        .put("ip", d.ip).put("name", d.name ?: "").put("ports", JSONArray(d.ports))
        .put("router", d.isRouter).put("tv", d.isThisTv).put("new", d.isNew).put("upnp", d.upnp ?: "")

    private fun toJson(f: Finding) = JSONObject()
        .put("level", f.level).put("title", f.title).put("advice", f.advice).put("ip", f.ip ?: "")

    private val PORT_NAMES = mapOf(
        21 to "FTP", 22 to "SSH", 23 to "Telnet", 53 to "DNS", 80 to "Web", 139 to "NetBIOS",
        443 to "Secure web", 445 to "File sharing", 554 to "Camera stream", 1883 to "MQTT",
        3389 to "Remote Desktop", 5555 to "ADB", 5900 to "VNC", 7000 to "AirPlay", 8008 to "Cast", 8009 to "Cast",
        8080 to "Web (alt)", 8443 to "Secure web (alt)", 9100 to "Printer", 62078 to "iPhone sync",
    )

    fun describePort(p: Int): String = PORT_NAMES[p] ?: p.toString()
}
