package com.raghouse.tv

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Build
import android.os.SystemClock
import android.view.KeyEvent

/**
 * The phone remote. The phone page sends a button name and this presses it on the stick.
 *
 * - Arrows, OK, Back and Home go through the "Home button and kids lock"
 *   accessibility service, which is allowed to press them in any app.
 * - Play/pause, rewind and fast-forward go to whatever app is playing.
 * - Volume changes the stick's volume. With the TV's CEC setting on, most TVs follow it.
 */
object Remote {
    private val NAV = mapOf(
        // Android 13+ only
        "up" to AccessibilityService.GLOBAL_ACTION_DPAD_UP,
        "down" to AccessibilityService.GLOBAL_ACTION_DPAD_DOWN,
        "left" to AccessibilityService.GLOBAL_ACTION_DPAD_LEFT,
        "right" to AccessibilityService.GLOBAL_ACTION_DPAD_RIGHT,
        "ok" to AccessibilityService.GLOBAL_ACTION_DPAD_CENTER,
    )
    private val NAV_KEYS = mapOf(
        "up" to KeyEvent.KEYCODE_DPAD_UP,
        "down" to KeyEvent.KEYCODE_DPAD_DOWN,
        "left" to KeyEvent.KEYCODE_DPAD_LEFT,
        "right" to KeyEvent.KEYCODE_DPAD_RIGHT,
        "ok" to KeyEvent.KEYCODE_DPAD_CENTER,
    )
    private val MEDIA = mapOf(
        "playpause" to KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
        "rewind" to KeyEvent.KEYCODE_MEDIA_REWIND,
        "forward" to KeyEvent.KEYCODE_MEDIA_FAST_FORWARD,
    )

    val KEYS = NAV.keys + MEDIA.keys + setOf("back", "home", "volup", "voldown", "mute")

    /** Presses one button. Returns null when it worked, or a short message for the phone. */
    fun press(ctx: Context, key: String): String? {
        val svc = HomeWatchService.instance
        when (key) {
            "back", "home" -> {
                svc ?: return NEEDS_SERVICE
                svc.performGlobalAction(
                    if (key == "back") AccessibilityService.GLOBAL_ACTION_BACK else AccessibilityService.GLOBAL_ACTION_HOME
                )
                return null
            }
            in NAV -> {
                // Rag House itself is on screen: press the key right in it (works on any Android version)
                val home = MainActivity.current
                if (home != null && home.hasWindowFocus()) {
                    val code = NAV_KEYS.getValue(key)
                    home.runOnUiThread {
                        home.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
                        home.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
                    }
                    return null
                }
                svc ?: return NEEDS_SERVICE
                if (Build.VERSION.SDK_INT < 33) {
                    return "The arrows only work inside Rag House on this stick's Android version. Use the TV remote inside other apps."
                }
                svc.performGlobalAction(NAV.getValue(key))
                return null
            }
            in MEDIA -> {
                val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                val code = MEDIA.getValue(key)
                val t = SystemClock.uptimeMillis()
                am.dispatchMediaKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_DOWN, code, 0))
                am.dispatchMediaKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_UP, code, 0))
                return null
            }
            "volup", "voldown", "mute" -> {
                val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                val dir = when (key) {
                    "volup" -> AudioManager.ADJUST_RAISE
                    "voldown" -> AudioManager.ADJUST_LOWER
                    else -> AudioManager.ADJUST_TOGGLE_MUTE
                }
                am.adjustSuggestedStreamVolume(dir, AudioManager.STREAM_MUSIC, AudioManager.FLAG_SHOW_UI)
                return null
            }
        }
        return "Unknown button."
    }

    /** Opens an app on the TV. Locked apps still ask their math questions first. */
    fun open(ctx: Context, pkg: String): String? {
        val launch = ctx.packageManager.getLeanbackLaunchIntentForPackage(pkg)
            ?: ctx.packageManager.getLaunchIntentForPackage(pkg)
            ?: return "That app isn't on the TV."
        val intent = if (Prefs.isLocked(pkg)) {
            Intent(ctx, MathActivity::class.java).putExtra(MathActivity.EXTRA_TARGET, pkg)
        } else {
            launch
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        // Android only lets an app open screens from the background through its
        // accessibility service, so use it when it's on.
        val starter: Context = HomeWatchService.instance ?: MainActivity.current ?: ctx
        return try {
            starter.startActivity(intent)
            null
        } catch (_: Exception) {
            "Couldn't open that app."
        }
    }

    private const val NEEDS_SERVICE =
        "Turn on \"Home button and kids lock\" on the TV (Rag House → Photos & setup) so the phone can press this button."
}
