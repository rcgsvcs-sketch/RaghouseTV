package com.raghouse.tv

import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * A small web page the TV serves on your home Wi-Fi, so you can add photos
 * and change settings from your phone.
 *
 * Security:
 * - Phones sign in once with the TV's PIN and then use a random token in a
 *   cookie that page scripts can't read. The PIN is never stored on the phone.
 * - Wrong PINs lock that phone out (see LoginGuard).
 * - Only requests addressed to this TV's own address are answered, and every
 *   change must come from the page itself. That blocks other websites (cross-site
 *   requests and "DNS rebinding") from using your browser to reach the TV.
 * - Kids-lock changes also need the parent PIN.
 */
class WebServer(private val ctx: Context) {
    // At most 4 requests at a time, 32 waiting; anything more is turned away
    private val pool = ThreadPoolExecutor(4, 4, 30, TimeUnit.SECONDS, ArrayBlockingQueue(32))
    @Volatile private var running = false

    fun start() {
        if (running) return
        running = true
        thread(name = "raghouse-web", isDaemon = true) {
            while (running) {
                try {
                    ServerSocket().use { ss ->
                        ss.reuseAddress = true
                        ss.bind(InetSocketAddress(Prefs.PORT))
                        while (running) {
                            val s = ss.accept()
                            try {
                                pool.execute { handle(s) }
                            } catch (_: RejectedExecutionException) {
                                try { s.close() } catch (_: Exception) {}
                            }
                        }
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "web server restarting", e)
                    Thread.sleep(3000)
                }
            }
        }
    }

    private fun handle(sock: Socket) {
        sock.use { s ->
            s.soTimeout = 30_000
            val client = s.inetAddress?.hostAddress ?: "unknown"
            val input = BufferedInputStream(s.getInputStream())
            val out = BufferedOutputStream(s.getOutputStream())
            try {
                val head = readHead(input) ?: return
                val lines = head.split("\r\n")
                val first = lines[0].split(" ")
                if (first.size < 2) return
                val method = first[0].uppercase()
                val target = first[1]
                val headers = HashMap<String, String>()
                for (l in lines.drop(1)) {
                    val i = l.indexOf(':')
                    if (i > 0) headers[l.substring(0, i).trim().lowercase()] = l.substring(i + 1).trim()
                }
                val path = target.substringBefore('?')
                val length = headers["content-length"]?.toLongOrNull() ?: 0L

                // Only answer requests addressed to this TV (blocks DNS rebinding)
                if (!hostAllowed(headers["host"])) {
                    send(out, 403, "text/plain", "Forbidden".toByteArray())
                    return
                }
                // Changes must come from this page, not from another website
                if (method != "GET" && path.startsWith("/api/")) {
                    val origin = headers["origin"]
                    if (origin != null && origin != "http://" + headers["host"]) {
                        send(out, 403, "text/plain", "Forbidden".toByteArray())
                        return
                    }
                    if (headers["x-requested-with"] != "RagHouse") {
                        send(out, 403, "text/plain", "Forbidden".toByteArray())
                        return
                    }
                }
                val token = cookie(headers["cookie"], "rh_session")
                val signedIn = Sessions.valid(token)
                route(method, path, length, signedIn, token, client, input, out)
            } catch (e: IllegalArgumentException) {
                // Our own friendly messages ("Type a message first.")
                safeError(out, 400, e.message)
            } catch (e: IllegalStateException) {
                safeError(out, 400, e.message)
            } catch (e: Exception) {
                // Never show internal details to the browser
                Log.w(TAG, "request failed", e)
                safeError(out, 500, "Something went wrong. Try again.")
            }
            try { out.flush() } catch (_: Exception) {}
        }
    }

    private fun safeError(out: OutputStream, code: Int, msg: String?) {
        try {
            sendJson(out, code, JSONObject().put("error", msg ?: "Something went wrong."))
        } catch (_: Exception) {
        }
    }

    private fun hostAllowed(host: String?): Boolean {
        if (host == null) return false
        val h = host.lowercase()
        val ip = Prefs.localIp()
        return h == "$ip:${Prefs.PORT}" || h == "localhost:${Prefs.PORT}" || h == "127.0.0.1:${Prefs.PORT}"
    }

    private fun sessionCookie(token: String?): String =
        "Set-Cookie: rh_session=$token; Path=/; Max-Age=${Sessions.DAYS * 86_400}; HttpOnly; SameSite=Strict\r\n"

    private fun cookie(header: String?, name: String): String? =
        header?.split(";")?.map { it.trim() }?.firstOrNull { it.startsWith("$name=") }?.substringAfter("=")

    private fun route(
        method: String, path: String, length: Long, signedIn: Boolean, token: String?,
        client: String, input: InputStream, out: OutputStream,
    ) {
        when {
            method == "GET" && (path == "/" || path == "/index.html") ->
                send(out, 200, "text/html; charset=utf-8", ctx.assets.open("index.html").use { it.readBytes() }, page = true)

            method == "POST" && path == "/api/login" -> {
                val wait = LoginGuard.waitFor(client)
                if (wait > 0) {
                    sendJson(out, 429, JSONObject().put("error", "Too many wrong tries. Try again in ${wait / 60_000 + 1} minute(s)."))
                    return
                }
                val j = readJson(input, length)
                if (!sameSecret(j.optString("pin").trim(), Prefs.pin)) {
                    LoginGuard.failed(client, "TV PIN")
                    sendJson(out, 401, JSONObject().put("error", "That PIN didn't match. Check the TV's Photos & setup screen."))
                    return
                }
                LoginGuard.succeeded(client)
                val newToken = Sessions.create()
                SecurityLog.add("Phone signed in from $client")
                send(
                    out, 200, "application/json; charset=utf-8", JSONObject().put("ok", true).toString().toByteArray(),
                    extraHeaders = sessionCookie(newToken),
                )
            }

            method == "POST" && path == "/api/logout" -> {
                Sessions.end(token)
                send(
                    out, 200, "application/json; charset=utf-8", "{\"ok\":true}".toByteArray(),
                    extraHeaders = "Set-Cookie: rh_session=; Path=/; Max-Age=0; HttpOnly; SameSite=Strict\r\n",
                )
            }

            (path.startsWith("/api/") || path.startsWith("/photo/")) && !signedIn ->
                sendJson(out, 401, JSONObject().put("error", "Please sign in with the TV's PIN."))

            // Phone remote: one button press, or open an app
            method == "POST" && path == "/api/remote" -> {
                val j = readJson(input, length)
                val key = j.optString("key")
                val app = j.optString("open")
                val problem = when {
                    app.isNotEmpty() -> Remote.open(ctx, app)
                    key in Remote.KEYS -> Remote.press(ctx, key)
                    else -> "Unknown button."
                }
                if (problem == null) sendJson(out, 200, JSONObject().put("ok", true))
                else sendJson(out, 409, JSONObject().put("error", problem))
            }

            method == "GET" && path == "/api/state" -> {
                val photos = JSONArray()
                PhotoStore.list().forEach { photos.put(it.name) }
                Sessions.renew(token)
                val body = JSONObject()
                        .put("photos", photos)
                        .put("name", Prefs.greetingName)
                        .put("seconds", Prefs.slideSeconds)
                        .put("idle", Prefs.idleSeconds)
                        .put("calDays", Prefs.calendarDays)
                        .put("calendars", calendarsJson())
                        .put("reminders", remindersJson())
                        .put("messages", messagesJson())
                        .put("locks", locksJson())
                        .put("weather", weatherJson())
                        .put("night", JSONObject().put("on", Prefs.nightOn).put("start", Prefs.nightStart).put("end", Prefs.nightEnd))
                        .put("security", securityJson())
                        .put("remote", JSONObject()
                            .put("ready", HomeWatchService.instance != null)
                            .put("arrowsEverywhere", android.os.Build.VERSION.SDK_INT >= 33))
                send(out, 200, "application/json; charset=utf-8", body.toString().toByteArray(), extraHeaders = sessionCookie(token))
            }

            method == "POST" && path == "/api/upload" -> {
                if (length <= 0 || length > MAX_UPLOAD) {
                    sendJson(out, 413, JSONObject().put("error", "That photo is too big (50 MB max)."))
                    return
                }
                val tmp = File.createTempFile("upload", ".bin", ctx.cacheDir)
                try {
                    FileOutputStream(tmp).use { copyExactly(input, it, length) }
                    val name = PhotoStore.import(tmp)
                    sendJson(out, 200, JSONObject().put("ok", true).put("name", name))
                } finally {
                    tmp.delete()
                }
            }

            method == "POST" && path.startsWith("/api/delete/") -> {
                val ok = PhotoStore.delete(path.removePrefix("/api/delete/"))
                sendJson(out, if (ok) 200 else 404, JSONObject().put("ok", ok))
            }

            method == "POST" && path == "/api/settings" -> {
                if (length > 10_000) throw IOException("Settings too large")
                val bytes = ByteArrayOutputStream()
                copyExactly(input, bytes, length)
                val j = JSONObject(bytes.toString("UTF-8"))
                if (j.has("name")) Prefs.greetingName = j.getString("name")
                if (j.has("seconds")) Prefs.slideSeconds = j.getInt("seconds")
                if (j.has("idle")) Prefs.idleSeconds = j.getInt("idle")
                if (j.has("nightOn")) Prefs.nightOn = j.getBoolean("nightOn")
                if (j.has("nightStart")) Prefs.nightStart = j.getString("nightStart")
                if (j.has("nightEnd")) Prefs.nightEnd = j.getString("nightEnd")
                if (j.has("calDays")) {
                    Prefs.calendarDays = j.getInt("calDays")
                    CalendarStore.rebuildSoon()
                }
                sendJson(out, 200, JSONObject().put("ok", true))
            }

            method == "POST" && path == "/api/calendar/add" -> {
                val j = readJson(input, length)
                val cal = CalendarStore.addCalendar(j.optString("url"))
                sendJson(out, 200, JSONObject().put("ok", true).put("id", cal.id))
            }

            method == "POST" && path.startsWith("/api/calendar/delete/") -> {
                val ok = CalendarStore.removeCalendar(path.removePrefix("/api/calendar/delete/"))
                sendJson(out, if (ok) 200 else 404, JSONObject().put("ok", ok))
            }

            method == "POST" && path == "/api/calendar/refresh" -> {
                CalendarStore.refreshNow()
                sendJson(out, 200, JSONObject().put("ok", true))
            }

            method == "POST" && path == "/api/reminder/add" -> {
                val j = readJson(input, length)
                val r = CalendarStore.addReminder(j.optString("text"), j.optString("when"), j.optString("repeat", "none"))
                sendJson(out, 200, JSONObject().put("ok", true).put("id", r.id))
            }

            method == "POST" && path.startsWith("/api/reminder/delete/") -> {
                val ok = CalendarStore.removeReminder(path.removePrefix("/api/reminder/delete/"))
                sendJson(out, if (ok) 200 else 404, JSONObject().put("ok", ok))
            }

            method == "POST" && path == "/api/message" -> {
                val j = readJson(input, length)
                MessageBoard.post(j.optString("from"), j.optString("text"))
                sendJson(out, 200, JSONObject().put("ok", true))
            }

            method == "POST" && path == "/api/weather" -> {
                val j = readJson(input, length)
                if (j.has("on")) Prefs.weatherOn = j.getBoolean("on")
                val place = j.optString("place").trim()
                if (place.isNotEmpty() && place != Prefs.weatherPlace) {
                    val (name, lat, lon) = WeatherStore.findPlace(place)
                    Prefs.weatherPlace = name
                    Prefs.weatherLat = lat
                    Prefs.weatherLon = lon
                }
                WeatherStore.refreshNow()
                sendJson(out, 200, JSONObject().put("ok", true).put("place", Prefs.weatherPlace))
            }

            // Kids lock: every change needs the parent PIN
            path.startsWith("/api/locks/") && method == "POST" -> {
                val j = readJson(input, length)
                val wait = LoginGuard.waitFor(client)
                if (wait > 0) {
                    sendJson(out, 429, JSONObject().put("error", "Too many wrong tries. Try again in ${wait / 60_000 + 1} minute(s)."))
                    return
                }
                if (!sameSecret(j.optString("parentPin").trim(), Prefs.parentPin)) {
                    LoginGuard.failed(client, "parent PIN")
                    sendJson(out, 403, JSONObject().put("error", "Wrong parent PIN."))
                    return
                }
                LoginGuard.succeeded(client)
                when (path) {
                    "/api/locks/save" -> {
                        val arr = j.optJSONArray("locked") ?: JSONArray()
                        Prefs.lockedApps = (0 until arr.length()).map { arr.getString(it) }.toSet()
                        if (j.has("count")) Prefs.mathCount = j.getInt("count")
                        if (j.has("level")) Prefs.mathLevel = j.getString("level")
                        if (j.has("minutes")) Prefs.unlockMinutes = j.getInt("minutes")
                        val newPin = j.optString("newParentPin").filter { it.isDigit() }
                        if (newPin.isNotEmpty()) {
                            if (newPin.length < 4) throw IllegalArgumentException("The new parent PIN needs at least 4 digits.")
                            if (newPin == Prefs.pin) throw IllegalArgumentException("Pick a parent PIN that's different from the TV's PIN.")
                            Prefs.parentPin = newPin
                            SecurityLog.add("Parent PIN changed from $client")
                        }
                    }
                    "/api/locks/unlock-all" -> Prefs.allUnlockedUntil = System.currentTimeMillis() + j.optInt("minutes", 60).coerceIn(5, 600) * 60_000L
                    "/api/locks/lock-now" -> Prefs.lockAllNow()
                    else -> {
                        send(out, 404, "text/plain", "Not found".toByteArray())
                        return
                    }
                }
                sendJson(out, 200, JSONObject().put("ok", true))
            }

            method == "POST" && path == "/api/security/scan" -> {
                NetworkAudit.scanNow()
                sendJson(out, 200, JSONObject().put("ok", true))
            }

            method == "POST" && path == "/api/security/known" -> {
                NetworkAudit.markAllKnown()
                sendJson(out, 200, JSONObject().put("ok", true))
            }

            method == "POST" && path == "/api/security/signout-all" -> {
                Sessions.endAll()
                SecurityLog.add("All phones signed out from $client")
                sendJson(out, 200, JSONObject().put("ok", true))
            }

            method == "GET" && path.startsWith("/photo/") -> {
                val f = PhotoStore.file(path.removePrefix("/photo/"))
                if (f == null) send(out, 404, "text/plain", "Not found".toByteArray())
                else send(out, 200, "image/jpeg", f.readBytes(), cache = true)
            }

            else -> send(out, 404, "text/plain", "Not found".toByteArray())
        }
    }

    private fun readJson(inp: InputStream, length: Long): JSONObject {
        if (length <= 0 || length > 20_000) throw IOException("Request too large")
        val bytes = ByteArrayOutputStream()
        copyExactly(inp, bytes, length)
        return JSONObject(bytes.toString("UTF-8"))
    }

    private fun calendarsJson(): JSONArray {
        val arr = JSONArray()
        for (c in CalendarStore.calendars()) {
            val st = CalendarStore.statusOf(c.id)
            arr.put(
                JSONObject()
                    .put("id", c.id)
                    .put("name", st?.name ?: "Calendar")
                    .put("link", c.url.substringAfter("://").substringBefore("/") + "/…")
                    .put("lastSync", st?.lastSync ?: 0L)
                    .put("events", st?.events ?: 0)
                    .put("error", st?.error ?: JSONObject.NULL)
            )
        }
        return arr
    }

    private fun securityJson(): JSONObject {
        val f = JSONArray()
        // A phone that's already signed in may see the TV PIN, so a parent locked
        // out of the TV's setup screen can still find it
        NetworkAudit.findings().forEach {
            f.put(JSONObject().put("level", it.level).put("title", it.title).put("advice", it.advice))
        }
        val d = JSONArray()
        NetworkAudit.devices().forEach {
            d.put(
                JSONObject().put("ip", it.ip).put("name", it.name ?: "").put("new", it.isNew)
                    .put("router", it.isRouter).put("tv", it.isThisTv)
                    .put("ports", JSONArray(it.ports.map { p -> NetworkAudit.describePort(p) }))
            )
        }
        val ev = JSONArray()
        SecurityLog.recent(15).forEach { ev.put(JSONObject().put("time", it.time).put("text", it.text)) }
        return JSONObject()
            .put("tvPin", Prefs.pin)
            .put("running", NetworkAudit.running)
            .put("progress", NetworkAudit.progress)
            .put("last", NetworkAudit.lastScan())
            .put("findings", f).put("devices", d).put("events", ev)
            .put("phones", Sessions.count())
    }

    private fun messagesJson(): JSONArray {
        val arr = JSONArray()
        MessageBoard.recent().take(10).forEach {
            arr.put(JSONObject().put("from", it.from).put("text", it.text).put("time", it.time))
        }
        return arr
    }

    private fun locksJson(): JSONObject {
        val pm = ctx.packageManager
        val apps = JSONArray()
        val launchable = android.content.Intent(android.content.Intent.ACTION_MAIN)
            .addCategory(android.content.Intent.CATEGORY_LEANBACK_LAUNCHER)
        pm.queryIntentActivities(launchable, 0)
            .map { it.activityInfo.packageName to it.loadLabel(pm).toString() }
            .filter { it.first != ctx.packageName && it.first !in Prefs.STOCK_LAUNCHERS }
            .distinctBy { it.first }
            .sortedBy { it.second.lowercase() }
            .forEach { (pkg, label) -> apps.put(JSONObject().put("id", pkg).put("name", label)) }
        val locked = JSONArray()
        Prefs.lockedApps.forEach { locked.put(it) }
        return JSONObject()
            .put("apps", apps)
            .put("locked", locked)
            .put("count", Prefs.mathCount)
            .put("level", Prefs.mathLevel)
            .put("minutes", Prefs.unlockMinutes)
            .put("ownParentPin", Prefs.hasOwnParentPin)
            .put("allUnlockedUntil", Prefs.allUnlockedUntil)
    }

    private fun weatherJson(): JSONObject {
        val w = WeatherStore.weather
        val o = JSONObject().put("on", Prefs.weatherOn).put("place", Prefs.weatherPlace)
        if (w != null) o.put("temp", w.temp).put("text", WeatherStore.describe(w.code, w.isDay).second)
        val alerts = JSONArray()
        WeatherStore.alerts.forEach { alerts.put(it.event) }
        o.put("alerts", alerts)
        WeatherStore.lastError?.let { o.put("error", it) }
        return o
    }

    private fun remindersJson(): JSONArray {
        val arr = JSONArray()
        for (r in CalendarStore.reminders()) {
            arr.put(JSONObject().put("id", r.id).put("text", r.text).put("when", r.whenIso ?: "").put("repeat", r.repeat))
        }
        return arr
    }

    private fun readHead(inp: InputStream): String? {
        val buf = ByteArrayOutputStream()
        var state = 0
        while (buf.size() < 16_384) {
            val b = inp.read()
            if (b < 0) return null
            buf.write(b)
            state = when {
                b == '\r'.code && (state == 0 || state == 2) -> state + 1
                b == '\n'.code && (state == 1 || state == 3) -> state + 1
                b == '\r'.code -> 1
                else -> 0
            }
            if (state == 4) return buf.toString("UTF-8")
        }
        return null
    }

    private fun copyExactly(inp: InputStream, out: OutputStream, length: Long) {
        val buf = ByteArray(64 * 1024)
        var left = length
        while (left > 0) {
            val n = inp.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
            if (n < 0) throw IOException("Upload was cut off. Try again.")
            out.write(buf, 0, n)
            left -= n
        }
    }

    private fun sendJson(out: OutputStream, code: Int, body: JSONObject) =
        send(out, code, "application/json; charset=utf-8", body.toString().toByteArray())

    private fun send(
        out: OutputStream, code: Int, type: String, body: ByteArray,
        cache: Boolean = false, page: Boolean = false, extraHeaders: String = "",
    ) {
        val reason = when (code) {
            200 -> "OK"
            400 -> "Bad Request"
            401 -> "Unauthorized"
            403 -> "Forbidden"
            404 -> "Not Found"
            413 -> "Payload Too Large"
            429 -> "Too Many Requests"
            else -> "Error"
        }
        val head = StringBuilder()
            .append("HTTP/1.1 ").append(code).append(' ').append(reason).append("\r\n")
            .append("Content-Type: ").append(type).append("\r\n")
            .append("Content-Length: ").append(body.size).append("\r\n")
            .append("Cache-Control: ").append(if (cache) "private, max-age=86400" else "no-store").append("\r\n")
            .append("X-Content-Type-Options: nosniff\r\n")
            .append("Referrer-Policy: no-referrer\r\n")
        if (page) {
            head.append("Content-Security-Policy: default-src 'self'; img-src 'self'; style-src 'self' 'unsafe-inline'; ")
                .append("script-src 'self' 'unsafe-inline'; connect-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'none'\r\n")
                .append("X-Frame-Options: DENY\r\n")
        }
        head.append(extraHeaders).append("Connection: close\r\n\r\n")
        out.write(head.toString().toByteArray())
        out.write(body)
        out.flush()
    }

    companion object {
        private const val TAG = "RagHouseWeb"
        private const val MAX_UPLOAD = 50L * 1024 * 1024
    }
}
