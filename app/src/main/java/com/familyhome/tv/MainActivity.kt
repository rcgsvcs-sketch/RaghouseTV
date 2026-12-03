package com.familyhome.tv

import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.KeyEvent
import android.view.View
import android.view.animation.LinearInterpolator
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.time.Duration
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Calendar
import java.util.Locale
import java.util.concurrent.Executors

class MainActivity : Activity() {

    private lateinit var photoA: ImageView
    private lateinit var photoB: ImageView
    private lateinit var ui: View
    private lateinit var shadeTop: View
    private lateinit var shadeBottom: View
    private lateinit var miniClock: View
    private lateinit var greeting: TextView
    private lateinit var toast: TextView
    private lateinit var appsList: RecyclerView
    private lateinit var ticker: View
    private lateinit var tickerText: TextView
    private lateinit var clockBlock: View
    private var lastTicker = ""
    private val alerted = HashSet<String>()
    private lateinit var adapter: AppsAdapter

    private val handler = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()

    private var photos: List<String> = emptyList()
    private var photoIndex = -1
    private var front: ImageView? = null
    private var zoomIn = true
    private var photoMode = false
    private var resumed = false

    private val slideTick = object : Runnable {
        override fun run() {
            nextPhoto()
            handler.postDelayed(this, Prefs.slideSeconds * 1000L)
        }
    }
    private val greetTick = object : Runnable {
        override fun run() {
            updateGreeting()
            updateTicker()
            handler.postDelayed(this, 30_000)
        }
    }
    private val idleTick = Runnable { enterPhotoMode() }
    private val hideToast = Runnable { toast.animate().alpha(0f).setDuration(300).start() }

    private val calendarChanged: () -> Unit = { updateTicker() }
    private val photosChanged: () -> Unit = {
        reloadPhotos()
        if (resumed) restartSlideshow()
    }
    private val prefsChanged = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == "name") updateGreeting()
        if (key == "seconds" && resumed) restartSlideshow()
        if (key == "idle") resetIdle()
    }
    private val packagesChanged = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) = loadApps()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Prefs.init(this)
        setContentView(R.layout.activity_main)

        photoA = findViewById(R.id.photoA)
        photoB = findViewById(R.id.photoB)
        ui = findViewById(R.id.ui)
        shadeTop = findViewById(R.id.shadeTop)
        shadeBottom = findViewById(R.id.shadeBottom)
        miniClock = findViewById(R.id.miniClock)
        greeting = findViewById(R.id.greeting)
        toast = findViewById(R.id.toast)
        appsList = findViewById(R.id.apps)
        ticker = findViewById(R.id.ticker)
        tickerText = findViewById(R.id.tickerText)
        clockBlock = findViewById(R.id.clockBlock)

        adapter = AppsAdapter(::openTile, ::toggleFront)
        appsList.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        appsList.adapter = adapter
        appsList.itemAnimator = null
        appsList.setItemViewCacheSize(30)

        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addDataScheme("package")
        }
        ContextCompat.registerReceiver(this, packagesChanged, filter, ContextCompat.RECEIVER_EXPORTED)
        PhotoStore.addListener(photosChanged)
        CalendarStore.addListener(calendarChanged)
        Prefs.prefs.registerOnSharedPreferenceChangeListener(prefsChanged)

        reloadPhotos()
        loadApps()
    }

    override fun onDestroy() {
        PhotoStore.removeListener(photosChanged)
        CalendarStore.removeListener(calendarChanged)
        Prefs.prefs.unregisterOnSharedPreferenceChangeListener(prefsChanged)
        try { unregisterReceiver(packagesChanged) } catch (_: Exception) {}
        handler.removeCallbacksAndMessages(null)
        worker.shutdownNow()
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        Prefs.bypassUntil = 0L
        exitPhotoMode(animate = false)
        updateGreeting()
        updateTicker()
        handler.removeCallbacks(greetTick)
        handler.postDelayed(greetTick, 30_000)
        restartSlideshow()
        resetIdle()
        loadApps()
    }

    override fun onPause() {
        resumed = false
        handler.removeCallbacks(slideTick)
        handler.removeCallbacks(idleTick)
        handler.removeCallbacks(greetTick)
        super.onPause()
    }

    /** Home pressed while already here: wake up and jump to the first tile. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        exitPhotoMode()
        appsList.scrollToPosition(0)
        focusFirstTile()
    }

    // ---------------- Greeting ----------------

    private fun updateGreeting() {
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val part = when {
            hour < 12 -> "morning"
            hour < 17 -> "afternoon"
            else -> "evening"
        }
        val name = Prefs.greetingName
        greeting.text = if (name.isBlank()) "Good $part" else "Good $part, $name"
    }

    // ---------------- Calendar bar ----------------

    private val timeFmt = DateTimeFormatter.ofPattern("h:mm a", Locale.US)
    private val dayFmt = DateTimeFormatter.ofPattern("EEE", Locale.US)

    private fun updateTicker() {
        val now = ZonedDateTime.now(ZoneId.systemDefault())
        val items = CalendarStore.upcoming.filter { item ->
            val end = item.end
            end == null || end.isAfter(now)
        }
        val dp = resources.displayMetrics.density
        val lp = clockBlock.layoutParams as android.widget.FrameLayout.LayoutParams
        if (items.isEmpty()) {
            ticker.visibility = View.GONE
            lp.topMargin = (30 * dp).toInt()
            clockBlock.layoutParams = lp
            lastTicker = ""
            return
        }
        ticker.visibility = View.VISIBLE
        lp.topMargin = (62 * dp).toInt()
        clockBlock.layoutParams = lp

        val gold = getColor(R.color.accent)
        val soft = 0xB3FFFFFF.toInt()
        val sb = SpannableStringBuilder()
        items.take(15).forEachIndexed { i, item ->
            if (i > 0) sb.append("        •        ")
            val label = whenLabel(item, now)
            if (label.isNotEmpty()) {
                val a = sb.length
                sb.append(label)
                sb.setSpan(ForegroundColorSpan(soft), a, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                sb.setSpan(StyleSpan(Typeface.BOLD), a, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                sb.append("   ")
            }
            val t = sb.length
            sb.append(item.title)
            val start = item.start
            val soon = start != null && !item.allDay && start.isBefore(now.plusMinutes(60))
            if (soon) sb.setSpan(ForegroundColorSpan(gold), t, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        val plain = sb.toString() + items.count { e -> !e.allDay && e.start?.isBefore(now.plusMinutes(60)) == true }
        if (plain != lastTicker) {
            lastTicker = plain
            tickerText.text = sb
            tickerText.isSelected = true // starts the scrolling
        }

        // Pop-up about 15 minutes before a timed event
        for (item in items) {
            val start = item.start ?: continue
            if (item.allDay) continue
            val mins = Duration.between(now, start).toMinutes()
            if (mins in 0..15 && alerted.add(item.key)) {
                val inText = if (mins <= 1) "Starting now" else "In $mins minutes"
                showToast("$inText:  ${item.title}  (${start.format(timeFmt)})", 20_000)
            }
        }
    }

    private fun whenLabel(item: TickerItem, now: ZonedDateTime): String {
        val start = item.start ?: return ""
        val today = now.toLocalDate()
        val day = when (start.toLocalDate()) {
            today -> "Today"
            today.plusDays(1) -> "Tomorrow"
            else -> start.format(dayFmt)
        }
        if (item.allDay) return day
        val end = item.end
        if (!start.isAfter(now) && end != null && end.isAfter(now)) return "Now"
        return "$day ${start.format(timeFmt)}"
    }

    // ---------------- Photos ----------------

    private fun reloadPhotos() {
        val mine = PhotoStore.list().map { it.path }
        photos = if (mine.isNotEmpty()) {
            mine.shuffled()
        } else {
            (assets.list("samples") ?: emptyArray()).map { "asset:samples/$it" }
        }
        photoIndex = -1
    }

    private fun restartSlideshow() {
        handler.removeCallbacks(slideTick)
        if (front == null || photos.size > 1) {
            handler.post(slideTick)
        }
    }

    private fun nextPhoto() {
        if (photos.isEmpty()) return
        photoIndex = (photoIndex + 1) % photos.size
        val source = photos[photoIndex]
        worker.execute {
            val bmp = loadPhoto(source)
            handler.post { if (bmp != null && !isDestroyed) showPhoto(bmp) }
        }
    }

    private fun loadPhoto(source: String): Bitmap? = try {
        if (source.startsWith("asset:")) {
            assets.open(source.removePrefix("asset:")).use { BitmapFactory.decodeStream(it) }
        } else {
            BitmapFactory.decodeFile(source)
        }
    } catch (_: Throwable) {
        null
    }

    private fun showPhoto(bmp: Bitmap) {
        val incoming = if (front === photoA) photoB else photoA
        val outgoing = front
        (incoming.tag as? ObjectAnimator)?.cancel()
        incoming.animate().cancel()
        incoming.setImageBitmap(bmp)
        incoming.alpha = 0f

        val (from, to) = if (zoomIn) 1f to 1.08f else 1.08f to 1f
        zoomIn = !zoomIn
        incoming.scaleX = from
        incoming.scaleY = from
        val zoom = ObjectAnimator.ofPropertyValuesHolder(
            incoming,
            PropertyValuesHolder.ofFloat(View.SCALE_X, from, to),
            PropertyValuesHolder.ofFloat(View.SCALE_Y, from, to),
        ).apply {
            duration = Prefs.slideSeconds * 1000L + 3000
            interpolator = LinearInterpolator()
            start()
        }
        incoming.tag = zoom
        incoming.animate().alpha(1f).setDuration(1800).start()

        outgoing?.let { old ->
            old.animate().alpha(0f).setDuration(1800).withEndAction {
                if (front !== old) {
                    (old.tag as? ObjectAnimator)?.cancel()
                    old.setImageDrawable(null)
                }
            }.start()
        }
        front = incoming
    }

    // ---------------- Apps ----------------

    private fun loadApps() {
        worker.execute {
            val list = queryApps()
            handler.post {
                if (isDestroyed) return@post
                val hadFocus = appsList.hasFocus()
                adapter.submit(list)
                if (!hadFocus && !photoMode) focusFirstTile()
            }
        }
    }

    private fun queryApps(): List<AppEntry> {
        val pm = packageManager
        val launchable = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER)
        val found = pm.queryIntentActivities(launchable, 0)
            .filter { it.activityInfo.packageName != packageName && it.activityInfo.packageName !in Prefs.STOCK_LAUNCHERS }
            .distinctBy { it.activityInfo.packageName }
            .map { ri ->
                val info = ri.activityInfo
                val banner = try {
                    info.loadBanner(pm) ?: info.applicationInfo.loadBanner(pm)
                } catch (_: Throwable) {
                    null
                }
                AppEntry(
                    id = info.packageName,
                    label = ri.loadLabel(pm).toString(),
                    kind = TileKind.APP,
                    banner = banner,
                    icon = if (banner == null) ri.loadIcon(pm) else null,
                )
            }

        val pinned = Prefs.pinned
        val sorted = found.sortedWith(
            compareBy<AppEntry> { pinned.indexOf(it.id).let { i -> if (i < 0) Int.MAX_VALUE else i } }
                .thenBy { it.label.lowercase() }
        )

        val extras = mutableListOf(
            AppEntry("tile:setup", "Photos & setup", TileKind.SETUP, banner = getDrawable(R.drawable.tile_setup)),
            AppEntry("tile:settings", "TV settings", TileKind.SETTINGS, banner = getDrawable(R.drawable.tile_settings)),
        )
        stockLauncher()?.let {
            extras.add(AppEntry("tile:stock", "Google TV home", TileKind.STOCK_HOME, banner = getDrawable(R.drawable.tile_home)))
        }
        return sorted + extras
    }

    private fun stockLauncher(): String? {
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        return packageManager.queryIntentActivities(home, 0)
            .map { it.activityInfo.packageName }
            .firstOrNull { it in Prefs.STOCK_LAUNCHERS }
    }

    private fun openTile(item: AppEntry) {
        try {
            when (item.kind) {
                TileKind.APP -> {
                    val launch = packageManager.getLeanbackLaunchIntentForPackage(item.id)
                        ?: packageManager.getLaunchIntentForPackage(item.id)
                    if (launch == null) {
                        showToast("Couldn't open ${item.label}")
                    } else {
                        startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }
                }
                TileKind.SETUP -> startActivity(Intent(this, SetupActivity::class.java))
                TileKind.SETTINGS -> startActivity(Intent(Settings.ACTION_SETTINGS))
                TileKind.STOCK_HOME -> {
                    val pkg = stockLauncher() ?: return
                    Prefs.bypassUntil = System.currentTimeMillis() + 10 * 60_000L
                    startActivity(
                        Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).setPackage(pkg)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                    showToast("Google TV home for the next 10 minutes")
                }
            }
        } catch (e: Exception) {
            showToast("Couldn't open ${item.label}")
        }
    }

    /** Hold OK on a tile to move it to the front (or back to its normal spot). */
    private fun toggleFront(item: AppEntry) {
        if (item.kind != TileKind.APP) return
        val list = Prefs.pinned.toMutableList()
        if (list.firstOrNull() == item.id) {
            list.remove(item.id)
            showToast("${item.label} moved back")
        } else {
            list.remove(item.id)
            list.add(0, item.id)
            showToast("${item.label} moved to the front")
        }
        Prefs.pinned = list
        loadApps()
        appsList.post { appsList.scrollToPosition(0); focusFirstTile() }
    }

    private fun focusFirstTile() {
        appsList.post {
            val first = appsList.findViewHolderForAdapterPosition(0)?.itemView
            if (first != null) first.requestFocus() else appsList.requestFocus()
        }
    }

    // ---------------- Photos-only mode ----------------

    private fun resetIdle() {
        handler.removeCallbacks(idleTick)
        val secs = Prefs.idleSeconds
        if (secs > 0 && resumed) handler.postDelayed(idleTick, secs * 1000L)
    }

    private fun enterPhotoMode() {
        if (photoMode) return
        photoMode = true
        fade(ui, 0f); fade(shadeTop, 0f); fade(shadeBottom, 0.35f); fade(miniClock, 1f)
    }

    private fun exitPhotoMode(animate: Boolean = true) {
        if (!photoMode) return
        photoMode = false
        if (animate) {
            fade(ui, 1f); fade(shadeTop, 1f); fade(shadeBottom, 1f); fade(miniClock, 0f)
        } else {
            ui.alpha = 1f; shadeTop.alpha = 1f; shadeBottom.alpha = 1f; miniClock.alpha = 0f
        }
        if (!appsList.hasFocus()) focusFirstTile()
        resetIdle()
    }

    private fun fade(v: View, to: Float) = v.animate().alpha(to).setDuration(600).start()

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            if (photoMode) {
                // Any button just wakes the screen
                if (event.repeatCount == 0) exitPhotoMode()
                return true
            }
            resetIdle()
            if (event.keyCode == KeyEvent.KEYCODE_BACK) {
                enterPhotoMode()
                return true
            }
        } else if (event.action == KeyEvent.ACTION_UP && event.keyCode == KeyEvent.KEYCODE_BACK) {
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    // ---------------- Messages ----------------

    private fun showToast(text: String, millis: Long = 3500) {
        toast.text = text
        toast.animate().alpha(1f).setDuration(200).start()
        handler.removeCallbacks(hideToast)
        handler.postDelayed(hideToast, millis)
    }
}
