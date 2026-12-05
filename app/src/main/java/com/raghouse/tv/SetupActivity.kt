package com.raghouse.tv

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
    private lateinit var pinText: TextView
    private lateinit var phonesText: TextView
    private lateinit var googleStatus: TextView
    private lateinit var googleButton: Button
    @Volatile private var working = false
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private var shownUrl: String? = null

    /** Right after the TV turns on, Wi-Fi may not be connected yet: keep checking until it is. */
    private val addressCheck = object : Runnable {
        override fun run() {
            showAddress()
            if (shownUrl == null) handler.postDelayed(this, 2000)
        }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Prefs.init(this)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0B0F1A"))
            setPadding(dp(56), dp(36), dp(56), dp(28))
        }
        root.addView(text("Rag House setup", 30f, bold = true))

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
        pinText = text("", 26f, bold = true, color = ACCENT).apply { setPadding(0, dp(10), 0, 0) }
        qrText.addView(pinText)
        photoCount = text("", 14f, color = SOFT).apply { setPadding(0, dp(10), 0, 0) }
        qrText.addView(photoCount)
        phonesText = text("", 14f, color = SOFT).apply { setPadding(0, dp(4), 0, 0) }
        qrText.addView(phonesText)
        qrRow.addView(qrText)
        left.addView(qrRow)
        val secRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(14), 0, 0) }
        secRow.addView(button("New PIN") {
            Sessions.newPin()
            SecurityLog.add("TV PIN changed on the TV; all phones signed out")
            onResume()
        })
        secRow.addView(button("Sign out all phones") {
            Sessions.endAll()
            SecurityLog.add("All phones signed out from the TV")
            onResume()
        }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(12) })
        left.addView(secRow)

        // Right: Home button takeover
        val right = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        // Scrolls if the TV's screen is too short for everything on the right
        val rightScroll = android.widget.ScrollView(this).apply { isFillViewport = false; addView(right) }
        columns.addView(rightScroll, LinearLayout.LayoutParams(0, -1, 1f))
        right.addView(text("2. Home button and kids lock", 20f, bold = true, color = ACCENT))
        right.addView(text("This makes the Home button, and turning on the TV, bring you here instead of the regular Google TV screen. It also makes the kids math lock work everywhere, even from search and voice.\n\nPress the button below, find \"Rag House: Home button and kids lock\" in the list, and turn it on.", 15f, color = SOFT).apply { setPadding(0, dp(8), 0, dp(14)) })
        homeStatus = text("", 17f, bold = true)
        right.addView(homeStatus)
        homeButton = button("Turn it on") { turnOnHomeWatch() }
        right.addView(homeButton, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(12) })

        // Turn Google TV's own home screen off, so the TV starts straight on Rag House
        right.addView(text("3. Skip Google TV completely", 20f, bold = true, color = ACCENT).apply { setPadding(0, dp(26), 0, 0) })
        googleStatus = text("", 15f, color = SOFT).apply { setPadding(0, dp(8), dp(12), dp(10)) }
        right.addView(googleStatus)
        googleButton = button("Turn off Google TV home") { toggleGoogleHome() }
        right.addView(googleButton, LinearLayout.LayoutParams(-2, -2))

        val back = button("Back to Rag House") { finish() }
        root.addView(back, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(10) })

        setContentView(root)
        back.requestFocus()
    }

    override fun onResume() {
        super.onResume()
        shownUrl = null
        handler.removeCallbacks(addressCheck)
        handler.post(addressCheck)
        pinText.text = "PIN:  ${Prefs.pin}"
        val phones = Sessions.count()
        phonesText.text = if (phones == 0) "No phones signed in." else "$phones phone${if (phones == 1) "" else "s"} signed in."
        val n = PhotoStore.list().size
        photoCount.text = if (n == 0) "No family photos yet, so sample photos are showing." else "$n family photo${if (n == 1) "" else "s"} on the TV."

        val on = isHomeWatchOn()
        homeStatus.text = if (on) "✓  It's on" else "It's off"
        homeStatus.setTextColor(if (on) Color.parseColor("#7EE08A") else Color.WHITE)
        if (!on && !working) homeStatus.text = if (debuggingOn())
            "It's off. USB debugging is on, so press Turn it on and Rag House switches it on for you."
        else
            "It's off. If the switch keeps flipping back off (Android blocks it for apps from Downloader), turn on USB debugging in Developer options, then press Turn it on again."
        homeButton.text = if (on) "Open the setting again" else "Turn it on"
        if (!working) showGoogleHomeState()
    }

    override fun onPause() {
        handler.removeCallbacks(addressCheck)
        super.onPause()
    }

    private fun showAddress() {
        val url = Prefs.uploadUrl()
        if (url == shownUrl && url != null) return
        if (url == null) {
            addressText.text = "Waiting for Wi-Fi…"
            qr.setImageDrawable(null)
        } else {
            addressText.text = url
            qr.setImageBitmap(makeQr(url))
        }
        shownUrl = url
    }

    // ---------------- Google TV home on/off ----------------

    private fun googleHomeOn(): Boolean = try {
        packageManager.getApplicationInfo(GOOGLE_HOME, android.content.pm.PackageManager.MATCH_DISABLED_COMPONENTS).enabled
    } catch (_: Exception) {
        false // not on this device
    }

    private fun googleHomeInstalled(): Boolean = try {
        packageManager.getApplicationInfo(GOOGLE_HOME, android.content.pm.PackageManager.MATCH_DISABLED_COMPONENTS); true
    } catch (_: Exception) {
        false
    }

    private fun debuggingOn(): Boolean =
        Settings.Global.getInt(contentResolver, Settings.Global.ADB_ENABLED, 0) == 1

    private fun showGoogleHomeState() {
        googleStatus.setTextColor(SOFT)
        when {
            !googleHomeInstalled() -> {
                googleStatus.text = "This TV doesn't have the Google TV home screen, so there's nothing to turn off."
                googleButton.visibility = android.view.View.GONE
            }
            !googleHomeOn() -> {
                googleStatus.text = "✓  Google TV home is off. The TV starts straight on Rag House, with no Google screens or ads."
                googleStatus.setTextColor(Color.parseColor("#7EE08A"))
                googleButton.text = "Turn Google TV home back on"
            }
            else -> {
                googleStatus.text = "Turns off Google's home screen and its ads, so the TV starts straight on Rag House. " +
                    "First turn on USB debugging: Settings → System → Developer options. Rag House turns it back off when it's done."
                googleButton.text = "Turn off Google TV home"
            }
        }
    }

    private fun toggleGoogleHome() {
        if (working) return
        val turnOff = googleHomeOn()
        if (!debuggingOn()) {
            googleStatus.setTextColor(Color.WHITE)
            googleStatus.text = "USB debugging is off. Opening Developer options: turn on USB debugging, then come back and press the button again.\n" +
                "No Developer options? Go to Settings → System → About and press OK on \"Android TV OS build\" 7 times."
            try {
                startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))
            } catch (_: Exception) {
                try { startActivity(Intent(Settings.ACTION_SETTINGS)) } catch (_: Exception) {}
            }
            return
        }
        working = true
        googleButton.isEnabled = false
        googleStatus.setTextColor(Color.WHITE)
        googleStatus.text = "Connecting…"
        val cmds = if (turnOff) listOf(
            "cmd package set-home-activity $packageName/.MainActivity",
            "pm disable-user --user 0 $GOOGLE_HOME",
            "pm list packages $GOOGLE_SETUP | grep -q $GOOGLE_SETUP && pm disable-user --user 0 $GOOGLE_SETUP",
            "settings put global adb_enabled 0",
        ) else listOf(
            "pm enable $GOOGLE_HOME",
            "pm list packages $GOOGLE_SETUP | grep -q $GOOGLE_SETUP && pm enable $GOOGLE_SETUP",
            "settings put global adb_enabled 0",
        )
        Thread {
            val error = try {
                LocalAdb(this).run(cmds) {
                    runOnUiThread {
                        googleStatus.text = "On the TV: check \"Always allow from this computer\" and press OK on \"Allow USB debugging?\""
                    }
                }
                null
            } catch (e: LocalAdb.Problem) {
                e.message
            } catch (e: Exception) {
                // The last command turns debugging off and drops the connection; that's expected
                if (googleHomeOn() != turnOff) null else "Something went wrong (${e.javaClass.simpleName}). Try again."
            }
            runOnUiThread {
                working = false
                googleButton.isEnabled = true
                if (error == null && googleHomeOn() != turnOff) {
                    SecurityLog.add(if (turnOff) "Google TV home turned off" else "Google TV home turned back on")
                    showGoogleHomeState()
                    googleStatus.text = if (turnOff)
                        "✓  Done. Google TV home is off, and USB debugging is off again. Turn the TV off and on: it starts on Rag House."
                    else
                        "✓  Done. Google TV home is back on, and USB debugging is off again."
                } else {
                    googleStatus.setTextColor(Color.parseColor("#FF8A80"))
                    googleStatus.text = error ?: "It didn't take. Make sure USB debugging is on and try again."
                }
            }
        }.start()
    }

    private fun isHomeWatchOn(): Boolean {
        val enabled = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
        val me = ComponentName(this, HomeWatchService::class.java)
        return enabled.split(':').any {
            ComponentName.unflattenFromString(it)?.let { c -> c == me } ?: false
        }
    }

    /**
     * Android blocks this switch for apps installed from Downloader ("restricted setting"),
     * so it flips straight back off. With USB debugging on, Rag House turns it on itself.
     */
    private fun turnOnHomeWatch() {
        if (isHomeWatchOn() || !debuggingOn()) {
            openAccessibilitySettings()
            return
        }
        if (working) return
        working = true
        homeButton.isEnabled = false
        homeStatus.setTextColor(Color.WHITE)
        homeStatus.text = "Connecting…"
        val me = ComponentName(this, HomeWatchService::class.java).flattenToString()
        val current = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            ?.split(':')?.filter { it.isNotBlank() && it != me && it != "null" } ?: emptyList()
        val list = (current + me).joinToString(":")
        val cmds = listOf(
            "appops set $packageName ACCESS_RESTRICTED_SETTINGS allow",
            "settings put secure enabled_accessibility_services '$list'",
            "settings put secure accessibility_enabled 1",
            "settings put global adb_enabled 0",
        )
        Thread {
            val error = try {
                LocalAdb(this).run(cmds) {
                    runOnUiThread {
                        homeStatus.text = "On the TV: check \"Always allow from this computer\" and press OK on \"Allow USB debugging?\""
                    }
                }
                null
            } catch (e: LocalAdb.Problem) {
                e.message
            } catch (e: Exception) {
                null // the last command turns debugging off and drops the connection
            }
            Thread.sleep(800)
            runOnUiThread {
                working = false
                homeButton.isEnabled = true
                onResume()
                if (isHomeWatchOn()) {
                    SecurityLog.add("Home button and kids lock turned on with USB debugging")
                    homeStatus.text = "✓  It's on, and USB debugging is off again. The phone remote's arrows, OK, Back and Home work now."
                } else {
                    homeStatus.setTextColor(Color.parseColor("#FF8A80"))
                    homeStatus.text = error ?: "It didn't take. Make sure USB debugging is on and try again."
                }
            }
        }.start()
    }

    private fun openAccessibilitySettings() {
        // Only a parent can reach this screen while the kids lock is on
        Prefs.SETTINGS_PKGS.forEach { Prefs.unlock(it, 10) }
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
        const val GOOGLE_HOME = "com.google.android.apps.tv.launcherx"
        const val GOOGLE_SETUP = "com.google.android.tungsten.setupwraith"
        private val ACCENT = Color.parseColor("#F5B942")
        private val SOFT = Color.parseColor("#C0FFFFFF")
    }
}

