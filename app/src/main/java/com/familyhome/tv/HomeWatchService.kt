package com.familyhome.tv

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.view.accessibility.AccessibilityEvent

/**
 * When the regular Google TV home screen comes up (Home button, or turning the
 * TV on), this opens Family Home in its place. It only looks at which app's
 * screen opened; it reads nothing on the screen.
 */
class HomeWatchService : AccessibilityService() {
    private var lastOpen = 0L

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null || event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString() ?: return
        if (pkg !in Prefs.STOCK_LAUNCHERS) return
        Prefs.init(this)
        val now = System.currentTimeMillis()
        if (now < Prefs.bypassUntil || now - lastOpen < 1500) return
        lastOpen = now
        val open = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
        try {
            startActivity(open)
        } catch (_: Exception) {
        }
    }

    override fun onInterrupt() {}
}
