package com.familyhome.tv

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

data class FamilyMessage(val id: String, val from: String, val text: String, val time: Long)

/** Notes sent from a phone that pop up big on the TV. */
object MessageBoard {
    private lateinit var appCtx: Context
    private val main = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArrayList<(FamilyMessage) -> Unit>()

    /** The newest message nobody has closed on the TV yet. */
    @Volatile var unread: FamilyMessage? = null

    /** True while the Family Home screen is showing (it then shows the big card itself). */
    @Volatile var homeVisible = false

    fun init(ctx: Context) {
        appCtx = ctx.applicationContext
    }

    fun addListener(l: (FamilyMessage) -> Unit) = listeners.add(l)
    fun removeListener(l: (FamilyMessage) -> Unit) = listeners.remove(l)

    fun recent(): List<FamilyMessage> {
        val arr = try {
            JSONArray(Prefs.prefs.getString("messages", "[]"))
        } catch (_: Exception) {
            JSONArray()
        }
        return (0 until arr.length()).map {
            val o = arr.getJSONObject(it)
            FamilyMessage(o.getString("id"), o.optString("from"), o.getString("text"), o.getLong("time"))
        }
    }

    fun post(from: String, text: String): FamilyMessage {
        val t = text.trim().take(200)
        require(t.isNotEmpty()) { "Type a message first." }
        val m = FamilyMessage(UUID.randomUUID().toString().take(8), from.trim().take(30), t, System.currentTimeMillis())
        val list = (listOf(m) + recent()).take(20)
        val arr = JSONArray()
        list.forEach { arr.put(JSONObject().put("id", it.id).put("from", it.from).put("text", it.text).put("time", it.time)) }
        Prefs.prefs.edit().putString("messages", arr.toString()).apply()
        unread = m
        main.post {
            listeners.forEach { it(m) }
            // Watching something else? Show a short notice over it.
            if (!homeVisible) {
                val who = if (m.from.isBlank()) "Family message" else "Message from ${m.from}"
                Toast.makeText(appCtx, "$who: ${m.text}", Toast.LENGTH_LONG).show()
            }
        }
        return m
    }

    fun markRead(id: String) {
        if (unread?.id == id) unread = null
    }
}
