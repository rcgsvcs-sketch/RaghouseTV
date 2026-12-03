package com.familyhome.tv

import android.os.Handler
import android.os.Looper
import android.util.Log
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.LocalDate
import java.time.ZonedDateTime
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

data class DayForecast(val date: LocalDate, val code: Int, val high: Int, val low: Int, val rainChance: Int)
data class Weather(val temp: Int, val code: Int, val isDay: Boolean, val days: List<DayForecast>, val time: Long)
data class WeatherAlert(val id: String, val event: String, val headline: String, val severity: String, val ends: ZonedDateTime?)

/**
 * Weather from Open-Meteo and official warnings from the National Weather Service.
 * Both are free and need no account.
 */
object WeatherStore {
    private const val TAG = "FamilyHomeWx"
    private val worker = Executors.newSingleThreadScheduledExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    private var started = false

    @Volatile var weather: Weather? = null
        private set
    @Volatile var alerts: List<WeatherAlert> = emptyList()
        private set
    @Volatile var lastError: String? = null
        private set

    fun start() {
        if (started) return
        started = true
        worker.scheduleWithFixedDelay({ fetchWeather() }, 1, 15 * 60, TimeUnit.SECONDS)
        worker.scheduleWithFixedDelay({ fetchAlerts() }, 3, 5 * 60, TimeUnit.SECONDS)
    }

    fun addListener(l: () -> Unit) = listeners.add(l)
    fun removeListener(l: () -> Unit) = listeners.remove(l)
    fun refreshNow() = worker.execute { fetchWeather(); fetchAlerts() }

    private fun changed() = main.post { listeners.forEach { it() } }

    private fun fetchWeather() {
        if (!Prefs.weatherOn) return
        try {
            val url = "https://api.open-meteo.com/v1/forecast?latitude=${Prefs.weatherLat}&longitude=${Prefs.weatherLon}" +
                "&current=temperature_2m,weather_code,is_day" +
                "&daily=weather_code,temperature_2m_max,temperature_2m_min,precipitation_probability_max" +
                "&temperature_unit=fahrenheit&timezone=auto&forecast_days=4"
            val j = JSONObject(get(url))
            val cur = j.getJSONObject("current")
            val d = j.getJSONObject("daily")
            val dates = d.getJSONArray("time")
            val days = (0 until dates.length()).map { i ->
                DayForecast(
                    LocalDate.parse(dates.getString(i)),
                    d.getJSONArray("weather_code").optInt(i),
                    Math.round(d.getJSONArray("temperature_2m_max").optDouble(i)).toInt(),
                    Math.round(d.getJSONArray("temperature_2m_min").optDouble(i)).toInt(),
                    d.getJSONArray("precipitation_probability_max").optInt(i, 0),
                )
            }
            weather = Weather(
                Math.round(cur.getDouble("temperature_2m")).toInt(),
                cur.getInt("weather_code"),
                cur.optInt("is_day", 1) == 1,
                days,
                System.currentTimeMillis(),
            )
            lastError = null
            changed()
        } catch (e: Exception) {
            Log.w(TAG, "weather failed", e)
            lastError = "Couldn't get the weather right now."
        }
    }

    private fun fetchAlerts() {
        if (!Prefs.weatherOn) {
            if (alerts.isNotEmpty()) { alerts = emptyList(); changed() }
            return
        }
        try {
            val url = String.format(Locale.US, "https://api.weather.gov/alerts/active?point=%.4f,%.4f", Prefs.weatherLat, Prefs.weatherLon)
            val j = JSONObject(get(url, nws = true))
            val feats = j.optJSONArray("features")
            val list = ArrayList<WeatherAlert>()
            if (feats != null) for (i in 0 until feats.length()) {
                val p = feats.getJSONObject(i).getJSONObject("properties")
                if (p.optString("status") != "Actual") continue
                val endText = p.optString("ends").ifBlank { p.optString("expires") }
                val ends = runCatching { ZonedDateTime.parse(endText) }.getOrNull()
                list.add(
                    WeatherAlert(
                        p.optString("id").ifBlank { p.optString("event") + endText },
                        p.optString("event", "Weather alert"),
                        p.optString("headline"),
                        p.optString("severity"),
                        ends,
                    )
                )
            }
            // Most serious first
            val rank = mapOf("Extreme" to 0, "Severe" to 1, "Moderate" to 2, "Minor" to 3)
            val sorted = list.sortedBy { rank[it.severity] ?: 4 }
            if (sorted != alerts) {
                alerts = sorted
                changed()
            }
        } catch (e: Exception) {
            Log.w(TAG, "alerts failed", e)
        }
    }

    /** Looks up a place name like "Lakeland, FL". Returns a display name, latitude and longitude. */
    fun findPlace(query: String): Triple<String, Double, Double> {
        val parts = query.split(",").map { it.trim() }.filter { it.isNotEmpty() }
        require(parts.isNotEmpty()) { "Type a city, like Lakeland, FL" }
        val city = parts[0]
        val state = parts.getOrNull(1)?.let { STATES[it.uppercase()] ?: it }
        val url = "https://geocoding-api.open-meteo.com/v1/search?count=10&language=en&format=json&name=" +
            URLEncoder.encode(city, "UTF-8")
        val res = JSONObject(get(url)).optJSONArray("results")
        require(res != null && res.length() > 0) { "Couldn't find \"$city\". Check the spelling." }
        var best: JSONObject? = null
        for (i in 0 until res.length()) {
            val r = res.getJSONObject(i)
            if (r.optString("country_code") != "US") continue
            if (state == null || r.optString("admin1").equals(state, true)) { best = r; break }
        }
        val pick = best ?: res.getJSONObject(0)
        val stateAbbr = STATES.entries.firstOrNull { it.value.equals(pick.optString("admin1"), true) }?.key
        val name = pick.getString("name") + (stateAbbr?.let { ", $it" } ?: pick.optString("admin1").let { if (it.isBlank()) "" else ", $it" })
        return Triple(name, pick.getDouble("latitude"), pick.getDouble("longitude"))
    }

    private fun get(url: String, nws: Boolean = false): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15_000
        c.readTimeout = 20_000
        // The Weather Service asks every app to identify itself
        c.setRequestProperty("User-Agent", "FamilyHome-TV/1.0 (home screen app)")
        if (nws) c.setRequestProperty("Accept", "application/geo+json")
        try {
            if (c.responseCode !in 200..299) throw IllegalStateException("Weather server error ${c.responseCode}")
            return c.inputStream.bufferedReader().use { it.readText() }
        } finally {
            c.disconnect()
        }
    }

    /** Emoji and words for Open-Meteo's weather codes. */
    fun describe(code: Int, isDay: Boolean = true): Pair<String, String> = when (code) {
        0 -> (if (isDay) "☀️" else "🌙") to "Clear"
        1 -> (if (isDay) "🌤️" else "🌙") to "Mostly clear"
        2 -> "⛅" to "Partly cloudy"
        3 -> "☁️" to "Cloudy"
        45, 48 -> "🌫️" to "Foggy"
        51, 53, 55, 56, 57 -> "🌦️" to "Drizzle"
        61, 63, 66 -> "🌧️" to "Rain"
        65, 67 -> "🌧️" to "Heavy rain"
        71, 73, 75, 77, 85, 86 -> "🌨️" to "Snow"
        80, 81 -> "🌦️" to "Showers"
        82 -> "🌧️" to "Heavy showers"
        95 -> "⛈️" to "Thunderstorms"
        96, 99 -> "⛈️" to "Storms with hail"
        else -> "🌡️" to ""
    }

    private val STATES = mapOf(
        "AL" to "Alabama", "AK" to "Alaska", "AZ" to "Arizona", "AR" to "Arkansas", "CA" to "California",
        "CO" to "Colorado", "CT" to "Connecticut", "DE" to "Delaware", "FL" to "Florida", "GA" to "Georgia",
        "HI" to "Hawaii", "ID" to "Idaho", "IL" to "Illinois", "IN" to "Indiana", "IA" to "Iowa",
        "KS" to "Kansas", "KY" to "Kentucky", "LA" to "Louisiana", "ME" to "Maine", "MD" to "Maryland",
        "MA" to "Massachusetts", "MI" to "Michigan", "MN" to "Minnesota", "MS" to "Mississippi", "MO" to "Missouri",
        "MT" to "Montana", "NE" to "Nebraska", "NV" to "Nevada", "NH" to "New Hampshire", "NJ" to "New Jersey",
        "NM" to "New Mexico", "NY" to "New York", "NC" to "North Carolina", "ND" to "North Dakota", "OH" to "Ohio",
        "OK" to "Oklahoma", "OR" to "Oregon", "PA" to "Pennsylvania", "RI" to "Rhode Island", "SC" to "South Carolina",
        "SD" to "South Dakota", "TN" to "Tennessee", "TX" to "Texas", "UT" to "Utah", "VT" to "Vermont",
        "VA" to "Virginia", "WA" to "Washington", "WV" to "West Virginia", "WI" to "Wisconsin", "WY" to "Wyoming",
        "DC" to "District of Columbia", "PR" to "Puerto Rico",
    )
}
