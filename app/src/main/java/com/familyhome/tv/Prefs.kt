package com.familyhome.tv

import android.content.Context
import android.content.SharedPreferences
import java.net.Inet4Address
import java.net.NetworkInterface
import kotlin.random.Random

/** All saved settings for Family Home. */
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

    /** The built-in home screens Family Home stands in for. */
    val STOCK_LAUNCHERS = setOf(
        "com.google.android.apps.tv.launcherx", // Google TV
        "com.google.android.tvlauncher",        // Android TV
        "com.amazon.tv.launcher",               // Fire TV
    )

    const val PORT = 8080

    fun init(ctx: Context) {
        if (::sp.isInitialized) return
        sp = ctx.applicationContext.getSharedPreferences("familyhome", Context.MODE_PRIVATE)
        if (!sp.contains("pin")) {
            sp.edit().putString("pin", String.format("%04d", Random.nextInt(10000))).apply()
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

    val pin: String get() = sp.getString("pin", "0000") ?: "0000"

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
