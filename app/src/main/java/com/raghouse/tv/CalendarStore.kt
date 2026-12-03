package com.raghouse.tv

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.time.DayOfWeek
import java.time.Duration
import java.time.OffsetDateTime
import java.time.temporal.ChronoUnit
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Something to show in the scrolling bar: a calendar event or one of your own reminders. */
data class TickerItem(
    val key: String,
    val title: String,
    val start: ZonedDateTime?, // null = a reminder with no time, always shown
    val end: ZonedDateTime?,
    val allDay: Boolean,
)

data class CalSource(val id: String, val url: String)
data class Reminder(val id: String, val text: String, val whenIso: String?, val repeat: String)
data class CalStatus(val name: String?, val lastSync: Long, val events: Int, val error: String?)

/**
 * Reads Google Calendar (or any calendar's private "iCal" link) and your own
 * reminders, and keeps a list of what's coming up for the scrolling bar.
 */
object CalendarStore {
    private const val TAG = "RagHouseCal"
    private const val SYNC_MINUTES = 15L

    private lateinit var appCtx: Context
    private lateinit var dir: File
    private val worker = Executors.newSingleThreadScheduledExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    private val status = HashMap<String, CalStatus>()

    @Volatile var upcoming: List<TickerItem> = emptyList()
        private set

    fun init(ctx: Context) {
        if (::appCtx.isInitialized) return
        appCtx = ctx.applicationContext
        dir = File(appCtx.filesDir, "calendars").apply { mkdirs() }
        worker.scheduleWithFixedDelay({ syncAll() }, 2, SYNC_MINUTES * 60, TimeUnit.SECONDS)
        // Rebuild the list every few minutes so "today" and "tomorrow" stay right
        worker.scheduleWithFixedDelay({ rebuild() }, 0, 5 * 60, TimeUnit.SECONDS)
    }

    fun addListener(l: () -> Unit) = listeners.add(l)
    fun removeListener(l: () -> Unit) = listeners.remove(l)

    // ---------------- Calendars ----------------

    fun calendars(): List<CalSource> = readArray("calendars").map { CalSource(it.getString("id"), it.getString("url")) }

    fun statusOf(id: String): CalStatus? = synchronized(status) { status[id] }

    fun addCalendar(raw: String): CalSource {
        var url = raw.trim()
        if (url.startsWith("webcal://", ignoreCase = true)) url = "https://" + url.substring(9)
        // https only: keeps the secret link private on the way to the TV, and stops the
        // TV from being pointed at other devices on your network
        require(url.startsWith("https://", ignoreCase = true)) { "That doesn't look like a calendar link. It should start with https://" }
        require(url.length < 2000) { "That link is too long." }
        require(calendars().none { it.url == url }) { "That calendar is already added." }
        val src = CalSource(UUID.randomUUID().toString().take(8), url)
        val arr = JSONArray(Prefs.prefs.getString("calendars", "[]"))
        arr.put(JSONObject().put("id", src.id).put("url", src.url))
        Prefs.prefs.edit().putString("calendars", arr.toString()).apply()
        worker.execute { syncAll() }
        return src
    }

    fun removeCalendar(id: String): Boolean {
        val keep = JSONArray()
        var found = false
        readArray("calendars").forEach { if (it.getString("id") == id) found = true else keep.put(it) }
        Prefs.prefs.edit().putString("calendars", keep.toString()).apply()
        File(dir, "$id.ics").delete()
        synchronized(status) { status.remove(id) }
        worker.execute { rebuild() }
        return found
    }

    fun refreshNow() = worker.execute { syncAll() }
    fun rebuildSoon() = worker.execute { rebuild() }

    private fun syncAll() {
        for (cal in calendars()) {
            try {
                val text = download(cal.url)
                require(text.contains("BEGIN:VCALENDAR")) { "The link didn't return a calendar. Use the \"Secret address in iCal format\"." }
                File(dir, "${cal.id}.ics").writeText(text)
                synchronized(status) { status[cal.id] = CalStatus(calName(text), System.currentTimeMillis(), 0, null) }
            } catch (e: Exception) {
                Log.w(TAG, "calendar sync failed", e)
                val old = synchronized(status) { status[cal.id] }
                synchronized(status) {
                    status[cal.id] = CalStatus(old?.name, old?.lastSync ?: 0L, old?.events ?: 0, e.message ?: "Couldn't reach the calendar")
                }
            }
        }
        rebuild()
    }

    private fun download(url: String): String {
        var target = URL(url)
        repeat(5) {
            val c = target.openConnection() as HttpURLConnection
            c.connectTimeout = 20_000
            c.readTimeout = 30_000
            c.instanceFollowRedirects = true
            c.setRequestProperty("User-Agent", "RagHouse/1.0")
            try {
                val code = c.responseCode
                if (code in 300..399) {
                    target = URL(target, c.getHeaderField("Location"))
                    return@repeat
                }
                if (code == 404 || code == 403 || code == 401) throw IllegalStateException("The calendar link was refused (error $code). Copy the secret address again.")
                if (code !in 200..299) throw IllegalStateException("Calendar server error $code")
                return c.inputStream.bufferedReader().use { it.readText() }
            } finally {
                c.disconnect()
            }
        }
        throw IllegalStateException("Too many redirects")
    }

    // ---------------- Your own reminders ----------------

    fun reminders(): List<Reminder> = readArray("reminders").map {
        Reminder(it.getString("id"), it.getString("text"), it.optString("when").ifBlank { null }, it.optString("repeat", "none"))
    }

    fun addReminder(text: String, whenLocal: String?, repeat: String): Reminder {
        val t = text.trim().take(120)
        require(t.isNotEmpty()) { "Type the reminder first." }
        val w = whenLocal?.trim()?.ifBlank { null }?.let { LocalDateTime.parse(it).toString() }
        val r = Reminder(UUID.randomUUID().toString().take(8), t, w, if (repeat in setOf("daily", "weekly")) repeat else "none")
        val arr = JSONArray(Prefs.prefs.getString("reminders", "[]"))
        arr.put(JSONObject().put("id", r.id).put("text", r.text).put("when", r.whenIso ?: "").put("repeat", r.repeat))
        Prefs.prefs.edit().putString("reminders", arr.toString()).apply()
        worker.execute { rebuild() }
        return r
    }

    fun removeReminder(id: String): Boolean {
        val keep = JSONArray()
        var found = false
        readArray("reminders").forEach { if (it.getString("id") == id) found = true else keep.put(it) }
        Prefs.prefs.edit().putString("reminders", keep.toString()).apply()
        worker.execute { rebuild() }
        return found
    }

    // ---------------- Building the list ----------------

    private fun rebuild() {
        try {
            val zone = ZoneId.systemDefault()
            val now = ZonedDateTime.now(zone)
            val from = now.toLocalDate().atStartOfDay(zone)
            val to = from.plusDays(Prefs.calendarDays.toLong())
            val items = ArrayList<TickerItem>()

            for (cal in calendars()) {
                val f = File(dir, "${cal.id}.ics")
                if (!f.exists()) continue
                val events = try {
                    Ics.parse(f.readText(), zone, from, to)
                } catch (e: Exception) {
                    Log.w(TAG, "calendar parse failed", e); emptyList()
                }
                synchronized(status) {
                    val old = status[cal.id]
                    status[cal.id] = CalStatus(old?.name, old?.lastSync ?: f.lastModified(), events.size, old?.error)
                }
                events.forEach { items.add(it.copy(key = "${cal.id}:${it.key}")) }
            }

            for (r in reminders()) {
                if (r.whenIso == null) {
                    items.add(TickerItem("r:${r.id}", r.text, null, null, false))
                    continue
                }
                var t = LocalDateTime.parse(r.whenIso).atZone(zone)
                val step: Duration? = when (r.repeat) {
                    "daily" -> Duration.ofDays(1)
                    "weekly" -> Duration.ofDays(7)
                    else -> null
                }
                if (step != null) {
                    var guard = 0
                    while (t.plusMinutes(30).isBefore(from) && guard++ < 5000) t = t.plusDays(step.toDays())
                }
                var guard = 0
                while (t.isBefore(to) && guard++ < 50) {
                    val end = t.plusMinutes(30)
                    if (end.isAfter(from)) items.add(TickerItem("r:${r.id}:${t.toEpochSecond()}", r.text, t, end, false))
                    if (step == null) break
                    t = t.plusDays(step.toDays())
                }
            }

            items.sortWith(compareBy<TickerItem> { it.start?.toEpochSecond() ?: Long.MIN_VALUE }.thenBy { if (it.allDay) 0 else 1 })
            upcoming = items
            main.post { listeners.forEach { it() } }
        } catch (e: Exception) {
            Log.w(TAG, "rebuild failed", e)
        }
    }

    private fun calName(text: String): String? =
        Regex("(?m)^X-WR-CALNAME:(.*)$").find(text)?.groupValues?.get(1)?.trim()?.let { Ics.unescape(it) }?.ifBlank { null }

    private fun readArray(key: String): List<JSONObject> {
        val arr = try {
            JSONArray(Prefs.prefs.getString(key, "[]"))
        } catch (_: Exception) {
            JSONArray()
        }
        return (0 until arr.length()).map { arr.getJSONObject(it) }
    }
}

/** A small reader for calendar (.ics) files, including repeating events. */
object Ics {
    private val DATE = DateTimeFormatter.ofPattern("yyyyMMdd")
    private val LOCAL = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss")
    private val UTC = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmssX")

    private class Prop(val params: Map<String, String>, val value: String)

    fun parse(text: String, zone: ZoneId, from: ZonedDateTime, to: ZonedDateTime): List<TickerItem> {
        val lines = text.replace("\r\n", "\n").replace("\n ", "").replace("\n\t", "").split("\n")
        val events = ArrayList<Map<String, List<Prop>>>()
        var cur: HashMap<String, MutableList<Prop>>? = null
        for (line in lines) {
            when {
                line == "BEGIN:VEVENT" -> cur = HashMap()
                line == "END:VEVENT" -> { cur?.let { events.add(it) }; cur = null }
                cur != null -> {
                    val colon = colonIndex(line)
                    if (colon <= 0) continue
                    val left = line.substring(0, colon)
                    val parts = left.split(";")
                    val params = parts.drop(1).mapNotNull {
                        val i = it.indexOf('=')
                        if (i > 0) it.substring(0, i).uppercase() to it.substring(i + 1).trim('"') else null
                    }.toMap()
                    cur.getOrPut(parts[0].uppercase()) { ArrayList() }.add(Prop(params, line.substring(colon + 1)))
                }
            }
        }

        // Single changed copies of a repeating event replace that one occurrence
        val overridden = HashSet<String>()
        for (e in events) {
            val rid = e["RECURRENCE-ID"]?.firstOrNull() ?: continue
            val uid = e["UID"]?.firstOrNull()?.value ?: continue
            val t = parseTime(rid, zone) ?: continue
            overridden.add("$uid|${t.first.toEpochSecond()}")
        }

        val out = ArrayList<TickerItem>()
        for (e in events) {
            if (e["STATUS"]?.firstOrNull()?.value.equals("CANCELLED", true)) continue
            val startProp = e["DTSTART"]?.firstOrNull() ?: continue
            val (start, allDay) = parseTime(startProp, zone) ?: continue
            val title = unescape(e["SUMMARY"]?.firstOrNull()?.value ?: "Busy").ifBlank { "Busy" }
            val uid = e["UID"]?.firstOrNull()?.value ?: title
            val length = e["DTEND"]?.firstOrNull()?.let { parseTime(it, zone)?.first }?.let { Duration.between(start, it) }
                ?: e["DURATION"]?.firstOrNull()?.let { runCatching { Duration.parse(it.value) }.getOrNull() }
                ?: if (allDay) Duration.ofDays(1) else Duration.ZERO
            val isOverride = e.containsKey("RECURRENCE-ID")
            val rrule = if (isOverride) null else e["RRULE"]?.firstOrNull()?.value
            val exdates = HashSet<Long>()
            e["EXDATE"]?.forEach { p ->
                p.value.split(",").forEach { v ->
                    parseTime(Prop(p.params, v), zone)?.let { exdates.add(it.first.toEpochSecond()) }
                }
            }

            val starts = if (rrule == null) listOf(start) else expand(start, rrule, from, to)
            for (s in starts) {
                val key = s.toEpochSecond()
                if (key in exdates) continue
                if (!isOverride && rrule != null && "$uid|$key" in overridden) continue
                val end = s.plus(length)
                val ends = if (length.isZero) s.plusMinutes(1) else end
                if (ends.isAfter(from) && s.isBefore(to)) {
                    out.add(TickerItem("$uid|$key", title, s, end, allDay))
                }
            }
        }
        return out
    }

    private fun expand(start: ZonedDateTime, rule: String, from: ZonedDateTime, to: ZonedDateTime): List<ZonedDateTime> {
        val r = rule.split(";").mapNotNull {
            val i = it.indexOf('=')
            if (i > 0) it.substring(0, i).uppercase() to it.substring(i + 1) else null
        }.toMap()
        val freq = r["FREQ"] ?: return listOf(start)
        val interval = r["INTERVAL"]?.toIntOrNull()?.coerceAtLeast(1) ?: 1
        val count = r["COUNT"]?.toIntOrNull()
        val until = r["UNTIL"]?.let { parseTime(Prop(emptyMap(), it), start.zone)?.first }
        val limit = if (until != null && until.isBefore(to)) until else to
        val byDay = r["BYDAY"]?.split(",")?.filter { it.isNotBlank() } ?: emptyList()

        val out = ArrayList<ZonedDateTime>()
        var made = 0
        fun take(t: ZonedDateTime): Boolean {
            if (t.isBefore(start)) return true
            if (t.isAfter(limit)) return false
            if (count != null && made >= count) return false
            made++
            out.add(t)
            return true
        }

        // Jump close to today for old repeating events (only safe without COUNT)
        var step = 0L
        if (count == null && start.isBefore(from)) {
            val unit = when (freq) {
                "DAILY" -> ChronoUnit.DAYS
                "WEEKLY" -> ChronoUnit.WEEKS
                "MONTHLY" -> ChronoUnit.MONTHS
                else -> ChronoUnit.YEARS
            }
            step = (unit.between(start, from) / interval - 1).coerceAtLeast(0)
        }
        val lastStep = step + 3000
        loop@ while (step < lastStep) {
            when (freq) {
                "DAILY" -> if (!take(start.plusDays(step * interval))) break@loop
                "WEEKLY" -> {
                    val weekStart = start.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).plusWeeks(step * interval)
                    val days = if (byDay.isEmpty()) listOf(start.dayOfWeek) else byDay.mapNotNull { dayOf(it.takeLast(2)) }.sorted()
                    for (d in days) if (!take(weekStart.plusDays((d.value - 1).toLong()))) break@loop
                }
                "MONTHLY" -> {
                    val month = start.withDayOfMonth(1).plusMonths(step * interval)
                    if (byDay.isEmpty()) {
                        if (start.dayOfMonth <= month.toLocalDate().lengthOfMonth()) {
                            if (!take(month.withDayOfMonth(start.dayOfMonth))) break@loop
                        } else if (month.isAfter(limit)) break@loop
                    } else {
                        val picks = byDay.mapNotNull { nthWeekday(month, it) }.sorted()
                        if (picks.isEmpty() && month.isAfter(limit)) break@loop
                        for (p in picks) if (!take(p)) break@loop
                    }
                }
                "YEARLY" -> if (!take(start.plusYears(step * interval))) break@loop
                else -> { take(start); break@loop }
            }
            step++
        }
        return out
    }

    private fun nthWeekday(month: ZonedDateTime, code: String): ZonedDateTime? {
        val day = dayOf(code.takeLast(2)) ?: return null
        val n = code.dropLast(2).toIntOrNull() ?: 1
        val adj = TemporalAdjusters.dayOfWeekInMonth(n, day)
        val d = month.with(adj)
        return if (d.month == month.month) d else null
    }

    private fun dayOf(code: String): DayOfWeek? = when (code.uppercase()) {
        "MO" -> DayOfWeek.MONDAY
        "TU" -> DayOfWeek.TUESDAY
        "WE" -> DayOfWeek.WEDNESDAY
        "TH" -> DayOfWeek.THURSDAY
        "FR" -> DayOfWeek.FRIDAY
        "SA" -> DayOfWeek.SATURDAY
        "SU" -> DayOfWeek.SUNDAY
        else -> null
    }

    /** Returns the time and whether it's an all-day date. */
    private fun parseTime(p: Prop, zone: ZoneId): Pair<ZonedDateTime, Boolean>? = try {
        val v = p.value.trim()
        when {
            p.params["VALUE"] == "DATE" || v.length == 8 -> LocalDate.parse(v.take(8), DATE).atStartOfDay(zone) to true
            v.endsWith("Z") -> OffsetDateTime.parse(v, UTC).atZoneSameInstant(zone) to false
            else -> {
                val tz = p.params["TZID"]?.let { runCatching { ZoneId.of(it) }.getOrNull() } ?: zone
                LocalDateTime.parse(v.take(15), LOCAL).atZone(tz).withZoneSameInstant(zone) to false
            }
        }
    } catch (_: Exception) {
        null
    }

    private fun colonIndex(line: String): Int {
        var quoted = false
        for (i in line.indices) {
            val c = line[i]
            if (c == '"') quoted = !quoted
            if (c == ':' && !quoted) return i
        }
        return -1
    }

    fun unescape(s: String) = s.replace("\\n", " ").replace("\\N", " ").replace("\\,", ",").replace("\\;", ";").replace("\\\\", "\\").trim()
}
