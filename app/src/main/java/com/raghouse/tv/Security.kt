package com.raghouse.tv

import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.CopyOnWriteArrayList

/** Compares secrets in constant time, so how long a check takes gives nothing away. */
fun sameSecret(a: String?, b: String?): Boolean {
    if (a == null || b == null) return false
    return MessageDigest.isEqual(a.toByteArray(), b.toByteArray())
}

/**
 * Phones that typed the right PIN get a random sign-in token, kept in a
 * cookie the page's own scripts can't read. The PIN itself is never stored on the phone.
 */
object Sessions {
    /** A phone stays signed in this long after its last visit */
    const val DAYS = 365L
    private val random = SecureRandom()

    private fun load(): JSONObject = try {
        JSONObject(Prefs.prefs.getString("sessions", "{}") ?: "{}")
    } catch (_: Exception) {
        JSONObject()
    }

    @Synchronized
    fun create(): String {
        val bytes = ByteArray(32).also { random.nextBytes(it) }
        val token = bytes.joinToString("") { "%02x".format(it) }
        val all = load()
        val now = System.currentTimeMillis()
        // Drop expired ones and keep at most 20 phones signed in
        val keep = JSONObject()
        all.keys().asSequence()
            .map { it to all.optLong(it) }
            .filter { it.second > now }
            .sortedByDescending { it.second }
            .take(19)
            .forEach { keep.put(it.first, it.second) }
        keep.put(hash(token), now + DAYS * 86_400_000L)
        Prefs.prefs.edit().putString("sessions", keep.toString()).apply()
        return token
    }

    fun valid(token: String?): Boolean {
        if (token.isNullOrBlank() || token.length != 64) return false
        val expires = load().optLong(hash(token), 0L)
        return expires > System.currentTimeMillis()
    }

    /** Each visit pushes the sign-in out again, so a phone in use never gets asked twice. */
    @Synchronized
    fun renew(token: String?) {
        if (token.isNullOrBlank()) return
        val all = load()
        val key = hash(token)
        val now = System.currentTimeMillis()
        if (all.optLong(key, 0L) <= now) return
        // Only rewrite when it's more than a day old, to keep storage writes rare
        if (all.optLong(key) - now < (DAYS - 1) * 86_400_000L) {
            all.put(key, now + DAYS * 86_400_000L)
            Prefs.prefs.edit().putString("sessions", all.toString()).apply()
        }
    }

    @Synchronized
    fun end(token: String?) {
        if (token == null) return
        val all = load()
        all.remove(hash(token))
        Prefs.prefs.edit().putString("sessions", all.toString()).apply()
    }

    /** Signs every phone out (also happens when the PIN changes). */
    fun endAll() = Prefs.prefs.edit().putString("sessions", "{}").apply()

    fun count(): Int {
        val all = load()
        val now = System.currentTimeMillis()
        return all.keys().asSequence().count { all.optLong(it) > now }
    }

    // Only a fingerprint of each token is saved on the TV
    private fun hash(token: String): String =
        MessageDigest.getInstance("SHA-256").digest(token.toByteArray()).joinToString("") { "%02x".format(it) }

    fun newPin(): String {
        val pin = String.format("%06d", random.nextInt(1_000_000))
        Prefs.setPin(pin)
        endAll()
        return pin
    }
}

/**
 * Stops PIN guessing. After 5 wrong tries a phone is locked out for 5 minutes,
 * doubling each time (up to an hour). Lots of wrong tries from anywhere locks
 * the sign-in for everyone for 10 minutes.
 */
object LoginGuard {
    private class Entry(var fails: Int = 0, var lockouts: Int = 0, var lockedUntil: Long = 0)

    private val byAddress = HashMap<String, Entry>()
    private val recentFails = ArrayDeque<Long>()
    private var globalLockUntil = 0L

    /** Milliseconds left before this address may try again, or 0. */
    @Synchronized
    fun waitFor(address: String): Long {
        val now = System.currentTimeMillis()
        val e = byAddress[address]
        val mine = if (e != null && e.lockedUntil > now) e.lockedUntil - now else 0L
        val all = if (globalLockUntil > now) globalLockUntil - now else 0L
        return maxOf(mine, all)
    }

    @Synchronized
    fun failed(address: String, what: String) {
        val now = System.currentTimeMillis()
        val e = byAddress.getOrPut(address) { Entry() }
        e.fails++
        SecurityLog.add("Wrong $what from $address")
        if (e.fails >= 5) {
            e.lockouts++
            val minutes = minOf(5L shl (e.lockouts - 1), 60L)
            e.lockedUntil = now + minutes * 60_000L
            e.fails = 0
            SecurityLog.add("Locked out $address for $minutes minutes after 5 wrong tries", alert = true)
        }
        recentFails.addLast(now)
        while (recentFails.isNotEmpty() && recentFails.first() < now - 10 * 60_000L) recentFails.removeFirst()
        if (recentFails.size >= 20 && globalLockUntil < now) {
            globalLockUntil = now + 10 * 60_000L
            SecurityLog.add("Too many wrong PIN tries. Sign-in paused for 10 minutes.", alert = true)
        }
    }

    @Synchronized
    fun succeeded(address: String) {
        byAddress.remove(address)
    }
}

/** A short list of security events, shown on the TV's Network Check screen and the phone page. */
object SecurityLog {
    data class Event(val time: Long, val text: String)

    private val main = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArrayList<(String) -> Unit>()

    fun addListener(l: (String) -> Unit) = listeners.add(l)
    fun removeListener(l: (String) -> Unit) = listeners.remove(l)

    @Synchronized
    fun add(text: String, alert: Boolean = false) {
        val arr = try {
            JSONArray(Prefs.prefs.getString("secLog", "[]"))
        } catch (_: Exception) {
            JSONArray()
        }
        val out = JSONArray().put(JSONObject().put("t", System.currentTimeMillis()).put("m", text))
        for (i in 0 until minOf(arr.length(), 49)) out.put(arr.get(i))
        Prefs.prefs.edit().putString("secLog", out.toString()).apply()
        if (alert) main.post { listeners.forEach { it(text) } }
    }

    fun recent(n: Int = 20): List<Event> {
        val arr = try {
            JSONArray(Prefs.prefs.getString("secLog", "[]"))
        } catch (_: Exception) {
            JSONArray()
        }
        return (0 until minOf(arr.length(), n)).map {
            val o = arr.getJSONObject(it)
            Event(o.getLong("t"), o.getString("m"))
        }
    }
}
