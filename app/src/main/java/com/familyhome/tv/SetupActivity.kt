package com.familyhome.tv

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter

/** Shows how to add photos from a phone, and turns on the Home button takeover. */
class SetupActivity : Activity() {
    private lateinit var homeStatus: TextView
    private lateinit var homeButton: Button
    private lateinit var addressText: TextView
    private lateinit var photoCount: TextView
    private lateinit var qr: ImageView

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Prefs.init(this)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0B0F1A"))
            setPadding(dp(56), dp(36), dp(56), dp(28))
        }
        root.addView(text("Family Home setup", 30f, bold = true))

        val columns = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(22), 0, 0)
        }
        root.addView(columns, LinearLayout.LayoutParams(-1, 0, 1f))

        // Left: photos from your phone
        val left = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        columns.addView(left, LinearLayout.LayoutParams(0, -1, 1f))
        left.addView(text("1. Add photos from your phone", 20f, bold = true, color = ACCENT))
        left.addView(text("Your phone must be on the same Wi-Fi as the TV. Scan this code with the phone camera, or type the address into the phone's browser.", 15f, color = SOFT).apply { setPadding(0, dp(8), dp(24), dp(12)) })
        val qrRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        qr = ImageView(this)
        qrRow.addView(qr, LinearLayout.LayoutParams(dp(150), dp(150)))
        val qrText = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), 0, 0, 0) }
        addressText = text("", 20f, bold = true)
        qrText.addView(addressText)
        qrText.addView(text("PIN:  ${Prefs.pin}", 26f, bold = true, color = ACCENT).apply { setPadding(0, dp(10), 0, 0) })
        photoCount = text("", 14f, color = SOFT).apply { setPadding(0, dp(10), 0, 0) }
        qrText.addView(photoCount)
        qrRow.addView(qrText)
        left.addView(qrRow)

        // Right: Home button takeover
        val right = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        columns.addView(right, LinearLayout.LayoutParams(0, -1, 1f))
        right.addView(text("2. Home button and kids lock", 20f, bold = true, color = ACCENT))
        right.addView(text("This makes the Home button, and turning on the TV, bring you here instead of the regular Google TV screen. It also makes the kids math lock work everywhere, even from search and voice.\n\nPress the button below, find \"Family Home: Home button and kids lock\" in the list, and turn it on.", 15f, color = SOFT).apply { setPadding(0, dp(8), 0, dp(14)) })
        homeStatus = text("", 17f, bold = true)
        right.addView(homeStatus)
        homeButton = button("Turn it on") { openAccessibilitySettings() }
        right.addView(homeButton, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(12) })

        val back = button("Back to Family Home") { finish() }
        root.addView(back, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(10) })

        setContentView(root)
        back.requestFocus()
    }

    override fun onResume() {
        super.onResume()
        val url = Prefs.uploadUrl()
        if (url == null) {
            addressText.text = "Connect the TV to Wi-Fi first"
            qr.setImageDrawable(null)
        } else {
            addressText.text = url
            qr.setImageBitmap(makeQr(url))
        }
        val n = PhotoStore.list().size
        photoCount.text = if (n == 0) "No family photos yet, so sample photos are showing." else "$n family photo${if (n == 1) "" else "s"} on the TV."

        val on = isHomeWatchOn()
        homeStatus.text = if (on) "✓  It's on" else "It's off"
        homeStatus.setTextColor(if (on) Color.parseColor("#7EE08A") else Color.WHITE)
        homeButton.text = if (on) "Open the setting again" else "Turn it on"
    }

    private fun isHomeWatchOn(): Boolean {
        val enabled = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
        val me = ComponentName(this, HomeWatchService::class.java)
        return enabled.split(':').any {
            ComponentName.unflattenFromString(it)?.let { c -> c == me } ?: false
        }
    }

    private fun openAccessibilitySettings() {
        try {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        } catch (_: Exception) {
            startActivity(Intent(Settings.ACTION_SETTINGS))
        }
    }

    private fun makeQr(url: String): Bitmap {
        val size = 300
        val m = QRCodeWriter().encode(url, BarcodeFormat.QR_CODE, size, size, mapOf(EncodeHintType.MARGIN to 1))
        val px = IntArray(size * size)
        for (y in 0 until size) for (x in 0 until size) px[y * size + x] = if (m[x, y]) Color.BLACK else Color.WHITE
        return Bitmap.createBitmap(px, size, size, Bitmap.Config.RGB_565)
    }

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
        setPadding(dp(22), dp(10), dp(22), dp(10))
        isFocusable = true
        setOnClickListener { onClick() }
        setOnFocusChangeListener { v, has -> (v as Button).setTextColor(if (has) Color.parseColor("#0B0F1A") else Color.WHITE) }
    }

    companion object {
        private val ACCENT = Color.parseColor("#F5B942")
        private val SOFT = Color.parseColor("#C0FFFFFF")
    }
}

