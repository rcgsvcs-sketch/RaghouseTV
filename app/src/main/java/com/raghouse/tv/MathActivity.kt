package com.raghouse.tv

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.widget.Button
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.random.Random

/**
 * Asks a few math questions before a locked app opens.
 * A parent can type the parent PIN instead.
 */
class MathActivity : Activity() {

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var target: String
    private lateinit var appName: String
    private var parentOnly = false
    private var needed = 5
    private var solved = 0
    private var answer = 0

    private lateinit var title: TextView
    private lateinit var progress: TextView
    private lateinit var question: TextView
    private lateinit var feedback: TextView
    private lateinit var choicesRow: LinearLayout
    private lateinit var quizBox: LinearLayout
    private lateinit var pinBox: LinearLayout
    private lateinit var pinDots: TextView
    private lateinit var parentButton: Button
    private var pinTyped = ""

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Prefs.init(this)
        target = intent.getStringExtra(EXTRA_TARGET) ?: run { finish(); return }
        appName = intent.getStringExtra(EXTRA_LABEL) ?: labelFor(target)
        parentOnly = intent.getBooleanExtra(EXTRA_PARENT_ONLY, false)
        needed = Prefs.mathCount

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setBackgroundColor(Color.parseColor("#0B0F1A"))
            setPadding(dp(56), dp(44), dp(56), dp(30))
        }
        title = text("", 30f, bold = true).apply { gravity = Gravity.CENTER }
        root.addView(title)
        progress = text("", 18f, color = ACCENT).apply { gravity = Gravity.CENTER; setPadding(0, dp(8), 0, 0) }
        root.addView(progress)

        // Quiz
        quizBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
        question = text("", 72f, bold = true).apply { gravity = Gravity.CENTER; setPadding(0, dp(26), 0, dp(20)) }
        quizBox.addView(question)
        choicesRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        quizBox.addView(choicesRow)
        feedback = text("", 22f, bold = true).apply { gravity = Gravity.CENTER; setPadding(0, dp(18), 0, 0) }
        quizBox.addView(feedback)
        root.addView(quizBox, LinearLayout.LayoutParams(-1, 0, 1f))

        // Parent PIN pad
        pinBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; visibility = View.GONE }
        pinBox.addView(text("Parent PIN", 22f, bold = true).apply { setPadding(0, dp(18), 0, dp(6)) })
        pinDots = text("", 34f, bold = true, color = ACCENT).apply { setPadding(0, 0, 0, dp(10)) }
        pinBox.addView(pinDots)
        val grid = GridLayout(this).apply { columnCount = 3 }
        listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "Clear", "0", "OK").forEach { k ->
            grid.addView(button(k, wide = false) { onPinKey(k) }, GridLayout.LayoutParams().apply { setMargins(dp(6), dp(6), dp(6), dp(6)) })
        }
        pinBox.addView(grid)
        root.addView(pinBox, LinearLayout.LayoutParams(-1, 0, 1f))

        parentButton = button("Parent PIN", wide = true) { showPinPad(true) }
        root.addView(parentButton, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(8) })

        setContentView(root)

        if (parentOnly) {
            title.text = "A parent needs to open $appName"
            progress.text = "Type the parent PIN"
            parentButton.visibility = View.GONE
            showPinPad(true)
        } else {
            title.text = "Answer $needed question${if (needed == 1) "" else "s"} to open $appName"
            nextQuestion()
        }
    }

    // ---------------- Questions ----------------

    private fun nextQuestion() {
        progress.text = "Question ${solved + 1} of $needed"
        val (q, a) = makeQuestion(Prefs.mathLevel)
        answer = a
        question.text = "$q = ?"
        feedback.text = ""
        choicesRow.removeAllViews()
        val options = (setOf(a) + distractors(a)).shuffled()
        var first: View? = null
        for (o in options) {
            val b = button(o.toString(), wide = false, big = true) { pick(o, it) }
            choicesRow.addView(b, LinearLayout.LayoutParams(dp(150), dp(96)).apply { setMargins(dp(12), 0, dp(12), 0) })
            if (first == null) first = b
        }
        first?.requestFocus()
    }

    private fun pick(value: Int, v: View) {
        if (value == answer) {
            solved++
            feedback.setTextColor(GOOD)
            feedback.text = listOf("Nice!", "Correct!", "You got it!", "Great job!", "Yes!").random()
            setChoicesEnabled(false)
            if (solved >= needed) {
                handler.postDelayed({ done() }, 700)
            } else {
                handler.postDelayed({ nextQuestion() }, 700)
            }
        } else {
            feedback.setTextColor(BAD)
            feedback.text = "Not quite. Try again!"
            v.isEnabled = false
            v.alpha = 0.35f
            // move focus to a choice that's still available
            (0 until choicesRow.childCount).map { choicesRow.getChildAt(it) }.firstOrNull { it.isEnabled }?.requestFocus()
        }
    }

    private fun setChoicesEnabled(on: Boolean) {
        for (i in 0 until choicesRow.childCount) choicesRow.getChildAt(i).isEnabled = on
    }

    private fun makeQuestion(level: String): Pair<String, Int> {
        val r = Random
        return when (level) {
            "hard" -> when (r.nextInt(4)) {
                0 -> { val a = r.nextInt(10, 100); val b = r.nextInt(10, 100); "$a + $b" to a + b }
                1 -> { val a = r.nextInt(20, 100); val b = r.nextInt(1, a); "$a − $b" to a - b }
                2 -> { val a = r.nextInt(2, 13); val b = r.nextInt(2, 13); "$a × $b" to a * b }
                else -> { val b = r.nextInt(2, 13); val q = r.nextInt(2, 13); "${b * q} ÷ $b" to q }
            }
            "medium" -> when (r.nextInt(3)) {
                0 -> { val a = r.nextInt(2, 21); val b = r.nextInt(1, 21); "$a + $b" to a + b }
                1 -> { val a = r.nextInt(5, 21); val b = r.nextInt(1, a + 1); "$a − $b" to a - b }
                else -> { val a = r.nextInt(1, 6); val b = r.nextInt(1, 11); "$a × $b" to a * b }
            }
            else -> if (r.nextBoolean()) {
                val a = r.nextInt(0, 11); val b = r.nextInt(0, 11); "$a + $b" to a + b
            } else {
                val a = r.nextInt(1, 11); val b = r.nextInt(0, a + 1); "$a − $b" to a - b
            }
        }
    }

    private fun distractors(a: Int): Set<Int> {
        val out = LinkedHashSet<Int>()
        var guard = 0
        while (out.size < 3 && guard++ < 100) {
            val d = a + listOf(-10, -3, -2, -1, 1, 2, 3, 10).random()
            if (d >= 0 && d != a) out.add(d)
        }
        var extra = a + 4
        while (out.size < 3) { if (extra != a) out.add(extra); extra++ }
        return out
    }

    // ---------------- Parent PIN ----------------

    private fun showPinPad(show: Boolean) {
        pinTyped = ""
        pinDots.text = "– – – – – –"
        quizBox.visibility = if (show) View.GONE else View.VISIBLE
        pinBox.visibility = if (show) View.VISIBLE else View.GONE
        parentButton.text = if (show) "Back to the questions" else "Parent PIN"
        parentButton.setOnClickListener { showPinPad(!show) }
        if (parentOnly) parentButton.visibility = View.GONE
        if (show) {
            val grid = pinBox.getChildAt(2) as GridLayout
            grid.getChildAt(0).requestFocus()
            val which = if (Prefs.hasOwnParentPin) "your parent PIN" else "the 6-digit TV PIN (no parent PIN set yet; a signed-in phone shows it under Security)"
            progress.text = if (parentOnly) "Type $which, then OK" else "Parents: type $which, then OK"
        } else {
            progress.text = "Question ${solved + 1} of $needed"
            (0 until choicesRow.childCount).map { choicesRow.getChildAt(it) }.firstOrNull { it.isEnabled }?.requestFocus()
        }
    }

    private fun onPinKey(k: String) {
        when (k) {
            "Clear" -> pinTyped = ""
            "OK" -> {
                val wait = LoginGuard.waitFor(TV_PAD)
                if (wait > 0) {
                    pinTyped = ""
                    progress.setTextColor(BAD)
                    progress.text = "Too many wrong tries. Wait ${wait / 60_000 + 1} minute(s)."
                } else if (sameSecret(pinTyped, Prefs.parentPin)) {
                    LoginGuard.succeeded(TV_PAD)
                    done()
                } else {
                    pinTyped = ""
                    LoginGuard.failed(TV_PAD, "parent PIN on the TV")
                    progress.setTextColor(BAD)
                    progress.text = if (Prefs.hasOwnParentPin) "That PIN isn't right" else "Not right. Use the 6-digit TV PIN from Photos & setup"
                    handler.postDelayed({ progress.setTextColor(ACCENT) }, 1500)
                }
            }
            else -> if (pinTyped.length < 8) pinTyped += k
        }
        pinDots.text = if (pinTyped.isEmpty()) "– – – – – –" else "•".repeat(pinTyped.length)
    }

    // ---------------- Finish ----------------

    private fun done() {
        when (target) {
            TARGET_SETTINGS -> {
                // A parent opened Settings: don't ask again for 10 minutes
                Prefs.SETTINGS_PKGS.forEach { Prefs.unlock(it, 10) }
                try { startActivity(Intent(android.provider.Settings.ACTION_SETTINGS)) } catch (_: Exception) {}
                finish(); return
            }
            TARGET_SETUP -> {
                startActivity(Intent(this, SetupActivity::class.java))
                finish(); return
            }
            TARGET_SECURITY -> {
                startActivity(Intent(this, SecurityActivity::class.java))
                finish(); return
            }
            TARGET_STOCK -> {
                val stock = packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0)
                    .map { it.activityInfo.packageName }.firstOrNull { it in Prefs.STOCK_LAUNCHERS }
                if (stock != null) {
                    Prefs.bypassUntil = System.currentTimeMillis() + 10 * 60_000L
                    try {
                        startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).setPackage(stock).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    } catch (_: Exception) {}
                }
                finish(); return
            }
        }
        Prefs.unlock(target, if (parentOnly) 10 else Prefs.unlockMinutes)
        val launch = packageManager.getLeanbackLaunchIntentForPackage(target) ?: packageManager.getLaunchIntentForPackage(target)
        if (launch != null) startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        finish()
    }

    /** Backing out goes home, so the locked app isn't left open behind this screen. */
    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            if (pinBox.visibility == View.VISIBLE && !parentOnly) {
                showPinPad(false)
                return true
            }
            if (intent.getBooleanExtra(EXTRA_FROM_WATCH, false)) {
                startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
            }
            setResult(RESULT_CANCELED)
            finish()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    /** A different locked app was opened while this screen was up: start over for that one. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.getStringExtra(EXTRA_TARGET) != target) {
            setIntent(intent)
            recreate()
        }
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    private fun labelFor(pkg: String): String = try {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
    } catch (_: Exception) {
        "this app"
    }

    private fun text(s: String, size: Float, bold: Boolean = false, color: Int = Color.WHITE) =
        TextView(this).apply {
            text = s
            textSize = size
            setTextColor(color)
            typeface = Typeface.create("sans-serif", if (bold) Typeface.BOLD else Typeface.NORMAL)
        }

    private fun button(label: String, wide: Boolean, big: Boolean = false, onClick: (View) -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        textSize = if (big) 34f else 20f
        typeface = Typeface.create("sans-serif", Typeface.BOLD)
        setTextColor(Color.WHITE)
        setBackgroundResource(R.drawable.button_bg)
        if (!wide && !big) minWidth = dp(96)
        setPadding(dp(18), dp(8), dp(18), dp(8))
        isFocusable = true
        setOnClickListener { onClick(it) }
        setOnFocusChangeListener { v, has ->
            (v as Button).setTextColor(if (has) Color.parseColor("#0B0F1A") else Color.WHITE)
            v.animate().scaleX(if (has) 1.08f else 1f).scaleY(if (has) 1.08f else 1f).setDuration(120).start()
        }
    }

    companion object {
        const val EXTRA_TARGET = "target"
        const val EXTRA_LABEL = "label"
        const val EXTRA_PARENT_ONLY = "parentOnly"
        const val EXTRA_FROM_WATCH = "fromWatch"
        const val TARGET_SETTINGS = "tile:settings"
        const val TARGET_SETUP = "tile:setup"
        const val TARGET_STOCK = "tile:stock"
        const val TARGET_SECURITY = "tile:security"
        private const val TV_PAD = "the TV remote"
        private val ACCENT = Color.parseColor("#F5B942")
        private val GOOD = Color.parseColor("#7EE08A")
        private val BAD = Color.parseColor("#FF7A7A")
    }
}
