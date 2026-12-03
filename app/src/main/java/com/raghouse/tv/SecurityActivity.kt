package com.raghouse.tv

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** The TV's Network Check screen: problems found, devices on the Wi-Fi, and recent security events. */
class SecurityActivity : Activity() {
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var status: TextView
    private lateinit var list: LinearLayout
    private lateinit var scanButton: Button
    private val timeFmt = SimpleDateFormat("EEE h:mm a", Locale.US)

    private val changed: () -> Unit = { render() }
    private val tick = object : Runnable {
        override fun run() {
            if (NetworkAudit.running) {
                status.text = "Checking your network…  ${NetworkAudit.progress}%"
                handler.postDelayed(this, 1000)
            }
        }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Prefs.init(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0B0F1A"))
            setPadding(dp(56), dp(32), dp(56), dp(20))
        }
        root.addView(text("🛡  Network check", 30f, bold = true))
        status = text("", 15f, color = SOFT).apply { setPadding(0, dp(6), 0, dp(12)) }
        root.addView(status)

        val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        scanButton = button("Check now") { NetworkAudit.scanNow(); handler.postDelayed({ render() }, 300) }
        buttons.addView(scanButton)
        buttons.addView(button("Mark all devices as known") { NetworkAudit.markAllKnown() }, lp(12))
        buttons.addView(button("Back") { finish() }, lp(12))
        root.addView(buttons)

        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(14), 0, dp(20)) }
        val scroll = ScrollView(this).apply { isFillViewport = true; addView(list) }
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(text("Rag House only looks at your own home network. It doesn't change anything on other devices.", 12f, color = DIM))

        setContentView(root)
        scanButton.requestFocus()
    }

    override fun onResume() {
        super.onResume()
        NetworkAudit.addListener(changed)
        render()
        if (NetworkAudit.lastScan() == 0L && !NetworkAudit.running) NetworkAudit.scanNow()
    }

    override fun onPause() {
        NetworkAudit.removeListener(changed)
        handler.removeCallbacksAndMessages(null)
        super.onPause()
    }

    private fun render() {
        val last = NetworkAudit.lastScan()
        if (NetworkAudit.running) {
            handler.removeCallbacks(tick)
            handler.post(tick)
        } else {
            status.text = if (last == 0L) "Not checked yet." else
                "Last checked ${timeFmt.format(Date(last))}  ·  checks again automatically around 3 AM"
        }
        scanButton.isEnabled = !NetworkAudit.running
        scanButton.alpha = if (NetworkAudit.running) 0.5f else 1f

        list.removeAllViews()
        val findings = NetworkAudit.findings()
        if (findings.isNotEmpty()) {
            list.addView(header("What we found"))
            findings.forEach { f -> list.addView(row(dotColor(f.level), f.title, f.advice)) }
        }
        val devices = NetworkAudit.devices()
        if (devices.isNotEmpty()) {
            list.addView(header("Devices on your Wi-Fi (${devices.size})"))
            devices.forEach { d ->
                val tags = buildList {
                    if (d.isThisTv) add("this TV")
                    if (d.isRouter) add("router")
                    if (d.isNew) add("NEW")
                }.joinToString(" · ")
                val title = (d.name ?: "Unknown device") + "   " + d.ip + if (tags.isNotEmpty()) "   [$tags]" else ""
                val ports = if (d.ports.isEmpty()) "No open doors found" else "Open: " + d.ports.joinToString(", ") { NetworkAudit.describePort(it) }
                list.addView(row(if (d.isNew) ORANGE else Color.parseColor("#5B6B8C"), title, ports))
            }
        }
        val events = SecurityLog.recent(10)
        if (events.isNotEmpty()) {
            list.addView(header("Recent security events"))
            events.forEach { e -> list.addView(row(Color.parseColor("#5B6B8C"), e.text, timeFmt.format(Date(e.time)))) }
        }
    }

    private fun dotColor(level: String) = when (level) {
        "high" -> RED
        "medium" -> ORANGE
        "low" -> Color.parseColor("#E8D35A")
        else -> GREEN
    }

    private fun header(s: String) = text(s, 18f, bold = true, color = ACCENT).apply { setPadding(0, dp(16), 0, dp(6)) }

    /** One focusable line, so the remote can scroll through the list. */
    private fun row(dot: Int, title: String, detail: String): View {
        val r = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(8))
            isFocusable = true
            background = GradientDrawable().apply { cornerRadius = dp(10).toFloat(); setColor(Color.TRANSPARENT) }
            setOnFocusChangeListener { v, has ->
                (v.background as GradientDrawable).setColor(if (has) Color.parseColor("#26324D") else Color.TRANSPARENT)
            }
        }
        val d = View(this).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(dot) }
        }
        r.addView(d, LinearLayout.LayoutParams(dp(12), dp(12)).apply { marginEnd = dp(14) })
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(text(title, 16f, bold = true))
        col.addView(text(detail, 13f, color = SOFT))
        r.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
        return r
    }

    private fun lp(start: Int) = LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(start) }

    private fun text(s: String, size: Float, bold: Boolean = false, color: Int = Color.WHITE) =
        TextView(this).apply {
            text = s
            textSize = size
            setTextColor(color)
            typeface = Typeface.create("sans-serif", if (bold) Typeface.BOLD else Typeface.NORMAL)
        }

    private fun button(label: String, onClick: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        textSize = 16f
        setTextColor(Color.WHITE)
        setBackgroundResource(R.drawable.button_bg)
        setPadding(dp(20), dp(8), dp(20), dp(8))
        isFocusable = true
        setOnClickListener { onClick() }
        setOnFocusChangeListener { v, has -> (v as Button).setTextColor(if (has) Color.parseColor("#0B0F1A") else Color.WHITE) }
    }

    companion object {
        private val ACCENT = Color.parseColor("#F5B942")
        private val SOFT = Color.parseColor("#C0FFFFFF")
        private val DIM = Color.parseColor("#80FFFFFF")
        private val RED = Color.parseColor("#FF5C5C")
        private val ORANGE = Color.parseColor("#FFA14A")
        private val GREEN = Color.parseColor("#7EE08A")
    }
}
