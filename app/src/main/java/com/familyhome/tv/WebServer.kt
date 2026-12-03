package com.familyhome.tv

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
import java.net.URLDecoder
import java.util.concurrent.Executors
import kotlin.concurrent.thread

/**
 * A small web page the TV serves on your home Wi-Fi, so you can add photos
 * and change settings from your phone. Every change needs the PIN shown on the TV.
 */
class WebServer(private val ctx: Context) {
    private val pool = Executors.newFixedThreadPool(4)
    @Volatile private var running = false

    fun start() {
        if (running) return
        running = true
        thread(name = "familyhome-web", isDaemon = true) {
            while (running) {
                try {
                    ServerSocket().use { ss ->
                        ss.reuseAddress = true
                        ss.bind(InetSocketAddress(Prefs.PORT))
                        while (running) {
                            val s = ss.accept()
                            pool.execute { handle(s) }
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
            s.soTimeout = 60_000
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
                val query = parseQuery(target.substringAfter('?', ""))
                val length = headers["content-length"]?.toLongOrNull() ?: 0L
                val pinOk = (headers["x-pin"] ?: query["pin"]) == Prefs.pin
                route(method, path, length, pinOk, input, out)
            } catch (e: Exception) {
                Log.w(TAG, "request failed", e)
                try {
                    sendJson(out, 500, JSONObject().put("error", e.message ?: "Something went wrong"))
                } catch (_: Exception) {
                }
            }
            try { out.flush() } catch (_: Exception) {}
        }
    }

    private fun route(method: String, path: String, length: Long, pinOk: Boolean, input: InputStream, out: OutputStream) {
        when {
            method == "GET" && (path == "/" || path == "/index.html") ->
                send(out, 200, "text/html; charset=utf-8", ctx.assets.open("index.html").use { it.readBytes() })

            (path.startsWith("/api/") || path.startsWith("/photo/")) && !pinOk ->
                sendJson(out, 401, JSONObject().put("error", "Wrong PIN. Use the PIN shown on the TV's setup screen."))

            method == "GET" && path == "/api/state" -> {
                val photos = JSONArray()
                PhotoStore.list().forEach { photos.put(it.name) }
                sendJson(
                    out, 200, JSONObject()
                        .put("photos", photos)
                        .put("name", Prefs.greetingName)
                        .put("seconds", Prefs.slideSeconds)
                        .put("idle", Prefs.idleSeconds)
                        .put("calDays", Prefs.calendarDays)
                        .put("calendars", calendarsJson())
                        .put("reminders", remindersJson())
                )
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

    private fun parseQuery(q: String): Map<String, String> =
        q.split("&").filter { it.contains("=") }.associate {
            val k = it.substringBefore("=")
            val v = it.substringAfter("=")
            URLDecoder.decode(k, "UTF-8") to URLDecoder.decode(v, "UTF-8")
        }

    private fun sendJson(out: OutputStream, code: Int, body: JSONObject) =
        send(out, code, "application/json; charset=utf-8", body.toString().toByteArray())

    private fun send(out: OutputStream, code: Int, type: String, body: ByteArray, cache: Boolean = false) {
        val reason = when (code) {
            200 -> "OK"
            401 -> "Unauthorized"
            404 -> "Not Found"
            413 -> "Payload Too Large"
            else -> "Error"
        }
        val head = StringBuilder()
            .append("HTTP/1.1 ").append(code).append(' ').append(reason).append("\r\n")
            .append("Content-Type: ").append(type).append("\r\n")
            .append("Content-Length: ").append(body.size).append("\r\n")
            .append("Cache-Control: ").append(if (cache) "max-age=86400" else "no-store").append("\r\n")
            .append("Connection: close\r\n\r\n")
        out.write(head.toString().toByteArray())
        out.write(body)
        out.flush()
    }

    companion object {
        private const val TAG = "FamilyHomeWeb"
        private const val MAX_UPLOAD = 50L * 1024 * 1024
    }
}
