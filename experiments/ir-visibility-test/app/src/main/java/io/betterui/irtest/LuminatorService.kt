package io.betterui.irtest

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent

/**
 * Lock screen luminator. When the screen wakes while the phone is locked, it shows a small
 * white square under the front camera at full window brightness, with the rest of the
 * overlay black, so Samsung's own face unlock can see a face in the dark.
 *
 * It contains no face matching and no unlock code. Samsung's face recognition does all of
 * that; this only adds light. It uses an accessibility overlay rather than a show-when-locked
 * activity because an activity would cover (occlude) the lock screen, and face unlock does
 * not run while the lock screen is covered.
 */
class LuminatorService : AccessibilityService() {

    private val ui = Handler(Looper.getMainLooper())
    private var overlay: View? = null

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            when (i.action) {
                Intent.ACTION_SCREEN_ON -> if (enabled(c) && locked()) show()
                Intent.ACTION_USER_PRESENT, Intent.ACTION_SCREEN_OFF -> hide()
            }
        }
    }

    override fun onServiceConnected() {
        registerReceiver(receiver, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_USER_PRESENT)
        })
    }

    override fun onDestroy() {
        hide()
        try { unregisterReceiver(receiver) } catch (_: Exception) {}
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
    override fun onInterrupt() = Unit

    private fun locked() = (getSystemService(KEYGUARD_SERVICE) as KeyguardManager).isKeyguardLocked

    private fun show() {
        if (overlay != null) return
        val wm = getSystemService(WINDOW_SERVICE) as WindowManager
        val side = (resources.displayMetrics.widthPixels * sizeFraction(this)).toInt()
        // Rest of the screen: 85% black, so the lock screen stays faintly visible but adds
        // almost no light. The square: pure white at full brightness.
        val root = android.widget.FrameLayout(this).apply { setBackgroundColor(Color.argb(217, 0, 0, 0)) }
        val square = View(this).apply {
            background = GradientDrawable().apply { setColor(Color.WHITE); cornerRadius = 56f }
        }
        root.addView(square, android.widget.FrameLayout.LayoutParams(side, side, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
            topMargin = 140
        })
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP
            // Full panel brightness while the luminator is up. Apps cannot force Samsung's
            // outdoor high-brightness boost; this is the normal manual maximum.
            screenBrightness = 1f
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        try {
            wm.addView(root, lp)
            overlay = root
            ui.postDelayed({ hide() }, timeoutMs(this))
        } catch (_: Exception) {
            overlay = null
        }
    }

    private fun hide() {
        ui.removeCallbacksAndMessages(null)
        val v = overlay ?: return
        overlay = null
        try { (getSystemService(WINDOW_SERVICE) as WindowManager).removeView(v) } catch (_: Exception) {}
    }

    companion object {
        private const val PREFS = "luminator"
        fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        fun enabled(c: Context) = prefs(c).getBoolean("enabled", true)
        fun setEnabled(c: Context, on: Boolean) = prefs(c).edit().putBoolean("enabled", on).apply()
        fun timeoutMs(c: Context) = prefs(c).getLong("timeout", 4000L)
        fun sizeFraction(c: Context) = prefs(c).getFloat("size", 0.5f)
    }
}
