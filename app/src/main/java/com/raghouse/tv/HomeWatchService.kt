package com.raghouse.tv

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.view.accessibility.AccessibilityEvent

/**
 * 1. When the regular Google TV home screen comes up (Home button, or turning
 *    the TV on), this opens Rag House in its place.
 * 2. When a locked app opens from anywhere (search, voice, the Google TV
 *    screen), this puts the math questions in front of it.
 * 3. Presses the phone remote's arrows, OK, Back and Home buttons.
 * It only looks at which app's screen opened; it reads nothing on the screen.
 */
class HomeWatchService : AccessibilityService() {
    companion object {
        /** Set while the service is on, so the phone remote can press buttons through it */
        @Volatile
        var instance: HomeWatchService? = null
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onUnbind(intent: Intent?): Boolean {
        if (instance === this) instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    private var lastHome = 0L
    private var lastGate = 0L
    private var lastGatePkg = ""

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null || event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString() ?: return
        if (pkg == packageName) return
        Prefs.init(this)
        val now = System.currentTimeMillis()

        if (pkg in Prefs.STOCK_LAUNCHERS) {
            if (now < Prefs.bypassUntil || now - lastHome < 1500) return
            lastHome = now
            open(Intent(this, MainActivity::class.java))
            return
        }

        // With the kids lock on, Settings and the Play Store need the parent PIN,
        // so the lock can't be turned off or Rag House removed from there
        if (Prefs.needsParent(pkg)) {
            if (pkg == lastGatePkg && now - lastGate < 3000) return
            lastGate = now
            lastGatePkg = pkg
            open(
                Intent(this, MathActivity::class.java)
                    .putExtra(MathActivity.EXTRA_TARGET, pkg)
                    .putExtra(MathActivity.EXTRA_LABEL, "Settings")
                    .putExtra(MathActivity.EXTRA_PARENT_ONLY, true)
                    .putExtra(MathActivity.EXTRA_FROM_WATCH, true)
            )
            return
        }

        if (Prefs.isLocked(pkg)) {
            if (pkg == lastGatePkg && now - lastGate < 3000) return
            lastGate = now
            lastGatePkg = pkg
            open(
                Intent(this, MathActivity::class.java)
                    .putExtra(MathActivity.EXTRA_TARGET, pkg)
                    .putExtra(MathActivity.EXTRA_FROM_WATCH, true)
            )
        }
    }

    private fun open(i: Intent) {
        try {
            startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
        } catch (_: Exception) {
        }
    }

    override fun onInterrupt() {}
}
