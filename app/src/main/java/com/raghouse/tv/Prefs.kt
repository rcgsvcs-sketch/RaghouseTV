package com.raghouse.tv

import android.content.Context
import android.content.SharedPreferences
import java.net.Inet4Address
import java.net.NetworkInterface
import kotlin.random.Random

/** All saved settings for Rag House. */
object Prefs {
    private lateinit var sp: SharedPreferences

    /** Apps shown first until you pick your own order. */
    val DEFAULT_PINNED = listOf(
        "com.netflix.ninja",                  // Netflix
        "com.google.android.youtube.tv",      // YouTube
        "com.amazon.amazonvideo.livingroom",  // Prime Video
        "com.disney.disneyplus",              // Disney+
        "com.hulu.livingroomplus",            // Hulu
    )

    /** The built-in home screens Rag House stands in for. */
    val STOCK_LAUNCHERS = setOf(
        "com.google.android.apps.tv.launcherx", // Google TV
        "com.google.android.tvlauncher",        // Android TV
        "com.amazon.tv.launcher",               // Fire TV
    )

    const val PORT = 8080

    /** Settings and app-store screens; while the kids lock is on, these need the parent PIN. */
    val SETTINGS_PKGS = setOf(
        "com.android.tv.settings",          // Android / Google TV Settings
        "com.android.settings",
        "com.google.android.tv.settings",
        "com.android.vending",              // Play Store (installing and removing apps)
        "com.android.packageinstaller",
        "com.google.android.packageinstaller",
    )

    /** True when this Settings/Play Store screen needs the parent PIN right now. */
    fun needsParent(pkg: String): Boolean {
        if (lockedApps.isEmpty() || pkg !in SETTINGS_PKGS) return false
        if (System.currentTimeMillis() < allUnlockedUntil) return false
        return System.currentTimeMillis() >= sp.getLong("unlocked:$pkg", 0L)
    }

    fun init(ctx: Context) {
        if (::sp.isInitialized) return
        sp = ctx.applicationContext.getSharedPreferences("raghouse", Context.MODE_PRIVATE)
        if (!sp.contains("pin")) {
            // 6 digits from a secure random source
            val pin = String.format("%06d", java.security.SecureRandom().nextInt(1_000_000))
            sp.edit().putString("pin", pin).apply()
        }
    }

    val prefs: SharedPreferences get() = sp

    var greetingName: String
        get() = sp.getString("name", "Zboy") ?: ""
        set(v) = sp.edit().putString("name", v.trim().take(40)).apply()

    var slideSeconds: Int
        get() = sp.getInt("seconds", 10)
        set(v) = sp.edit().putInt("seconds", v.coerceIn(3, 300)).apply()

    /** Seconds without a button press before the menu hides. 0 = never. */
    var idleSeconds: Int
        get() = sp.getInt("idle", 60)
        set(v) = sp.edit().putInt("idle", v.coerceIn(0, 3600)).apply()

    /** How many days ahead the calendar bar shows (today counts as 1). */
    var calendarDays: Int
        get() = sp.getInt("calDays", 3)
        set(v) = sp.edit().putInt("calDays", v.coerceIn(1, 14)).apply()

    val pin: String get() = sp.getString("pin", "") ?: ""

    fun setPin(p: String) = sp.edit().putString("pin", p).apply()

    // ---------------- Kids math lock ----------------

    /** Apps that need math answers (or the parent PIN) before they open. */
    var lockedApps: Set<String>
        get() = (sp.getString("locked", "") ?: "").split(",").filter { it.isNotBlank() }.toSet()
        set(v) = sp.edit().putString("locked", v.joinToString(",")).apply()

    var mathCount: Int
        get() = sp.getInt("mathCount", 5)
        set(v) = sp.edit().putInt("mathCount", v.coerceIn(1, 20)).apply()

    /** "easy", "medium" or "hard" */
    var mathLevel: String
        get() = sp.getString("mathLevel", "easy") ?: "easy"
        set(v) = sp.edit().putString("mathLevel", if (v in setOf("easy", "medium", "hard")) v else "easy").apply()

    /** How long an app stays open after the questions are answered. */
    var unlockMinutes: Int
        get() = sp.getInt("unlockMin", 30)
        set(v) = sp.edit().putInt("unlockMin", v.coerceIn(5, 240)).apply()

    /** Parent PIN; when it's not set, the TV's PIN is used. */
    var parentPin: String
        get() = (sp.getString("parentPin", "") ?: "").ifBlank { pin }
        set(v) = sp.edit().putString("parentPin", v.filter { it.isDigit() }.take(8)).apply()

    val hasOwnParentPin: Boolean get() = !(sp.getString("parentPin", "") ?: "").isBlank()

    var allUnlockedUntil: Long
        get() = sp.getLong("allUnlocked", 0L)
        set(v) = sp.edit().putLong("allUnlocked", v).apply()

    fun isLocked(pkg: String): Boolean {
        if (pkg !in lockedApps) return false
        val now = System.currentTimeMillis()
        if (now < allUnlockedUntil) return false
        return now >= sp.getLong("unlocked:$pkg", 0L)
    }

    fun unlock(pkg: String, minutes: Int = unlockMinutes) =
        sp.edit().putLong("unlocked:$pkg", System.currentTimeMillis() + minutes * 60_000L).apply()

    fun lockAllNow() {
        val e = sp.edit()
        sp.all.keys.filter { it.startsWith("unlocked:") }.forEach { e.remove(it) }
        e.putLong("allUnlocked", 0L).apply()
    }

    val anyLocks: Boolean get() = lockedApps.isNotEmpty()

    // ---------------- Weather ----------------

    var weatherOn: Boolean
        get() = sp.getBoolean("weatherOn", true)
        set(v) = sp.edit().putBoolean("weatherOn", v).apply()

    var weatherPlace: String
        get() = sp.getString("wxName", "Auburndale, FL") ?: "Auburndale, FL"
        set(v) = sp.edit().putString("wxName", v).apply()

    var weatherLat: Double
        get() = sp.getString("wxLat", "28.0653")?.toDoubleOrNull() ?: 28.0653
        set(v) = sp.edit().putString("wxLat", v.toString()).apply()

    var weatherLon: Double
        get() = sp.getString("wxLon", "-81.7887")?.toDoubleOrNull() ?: -81.7887
        set(v) = sp.edit().putString("wxLon", v.toString()).apply()

    // ---------------- Night mode ----------------

    var nightOn: Boolean
        get() = sp.getBoolean("nightOn", true)
        set(v) = sp.edit().putBoolean("nightOn", v).apply()

    /** "HH:mm", 24-hour */
    var nightStart: String
        get() = sp.getString("nightStart", "22:00") ?: "22:00"
        set(v) = sp.edit().putString("nightStart", cleanTime(v, "22:00")).apply()

    var nightEnd: String
        get() = sp.getString("nightEnd", "06:00") ?: "06:00"
        set(v) = sp.edit().putString("nightEnd", cleanTime(v, "06:00")).apply()

    fun isNight(now: java.time.LocalTime = java.time.LocalTime.now()): Boolean {
        if (!nightOn) return false
        val start = java.time.LocalTime.parse(nightStart)
        val end = java.time.LocalTime.parse(nightEnd)
        return if (start <= end) now >= start && now < end else now >= start || now < end
    }

    private fun cleanTime(v: String, fallback: String): String =
        try { java.time.LocalTime.parse(v.trim()).toString().take(5) } catch (_: Exception) { fallback }

    var pinned: List<String>
        get() = (sp.getString("pinned", null) ?: DEFAULT_PINNED.joinToString(","))
            .split(",").filter { it.isNotBlank() }
        set(v) = sp.edit().putString("pinned", v.joinToString(",")).apply()

    /** While this time hasn't passed, the Home button opens the normal Google TV screen. */
    var bypassUntil: Long
        get() = sp.getLong("bypassUntil", 0L)
        set(v) = sp.edit().putLong("bypassUntil", v).apply()

    /** The TV's address on the home Wi-Fi, e.g. 192.168.1.23 */
    fun localIp(): String? {
        try {
            val all = NetworkInterface.getNetworkInterfaces() ?: return null
            for (ni in all.toList()) {
                if (!ni.isUp || ni.isLoopback) continue
                for (addr in ni.inetAddresses.toList()) {
                    if (addr is Inet4Address && addr.isSiteLocalAddress) return addr.hostAddress
                }
            }
        } catch (_: Exception) {
        }
        return null
    }

    fun uploadUrl(): String? = localIp()?.let { "http://$it:$PORT" }
}
