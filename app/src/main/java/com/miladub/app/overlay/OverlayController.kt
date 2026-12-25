package com.miladub.app.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.miladub.app.R
import kotlin.math.abs

/**
 * Two overlay windows on top of other apps:
 *  - a draggable round start/stop button
 *  - a subtitle bubble at the bottom (Persian + original line)
 * Requires the "Display over other apps" permission.
 */
class OverlayController(
    private val context: Context,
    private val onBubbleClick: () -> Unit
) {
    private val handler = Handler(Looper.getMainLooper())
    private val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val density = context.resources.displayMetrics.density

    private var bubble: TextView? = null
    private var subtitleWindow: FrameLayout? = null
    private var persianView: TextView? = null
    private var originalView: TextView? = null
    private var statusView: TextView? = null

    private var attached = false
    private var active = false
    private var hideRunnable: Runnable? = null

    private fun dp(v: Int): Int = (v * density).toInt()

    /** Returns false when the overlay permission is missing. */
    fun show(): Boolean {
        if (!Settings.canDrawOverlays(context)) return false
        handler.post {
            if (attached) return@post
            try {
                addBubble()
                addSubtitle()
                attached = true
                applyBubbleState()
            } catch (e: Exception) {
                Log.w(TAG, "Could not add overlay windows", e)
            }
        }
        return true
    }

    fun setActive(active: Boolean) {
        this.active = active
        handler.post { applyBubbleState() }
    }

    /** Shows Persian subtitle text and, below it, the original transcript. */
    fun showSubtitle(persian: String, original: String?, autoHideMs: Long = 10_000) {
        handler.post {
            val win = subtitleWindow ?: return@post
            hideRunnable?.let { handler.removeCallbacks(it) }
            statusView?.visibility = View.GONE
            persianView?.text = persian
            persianView?.visibility = View.VISIBLE
            val orig = original?.trim().orEmpty()
            if (orig.isNotEmpty() && orig != persian.trim()) {
                originalView?.text = orig
                originalView?.visibility = View.VISIBLE
            } else {
                originalView?.visibility = View.GONE
            }
            win.visibility = View.VISIBLE
            scheduleHide(autoHideMs)
        }
    }

    /** Shows an English status or warning message in the subtitle bubble. */
    fun showMessage(message: String, autoHideMs: Long = 6_000) {
        handler.post {
            val win = subtitleWindow ?: return@post
            hideRunnable?.let { handler.removeCallbacks(it) }
            persianView?.visibility = View.GONE
            originalView?.visibility = View.GONE
            statusView?.text = message
            statusView?.visibility = View.VISIBLE
            win.visibility = View.VISIBLE
            scheduleHide(autoHideMs)
        }
    }

    fun hideAll() {
        handler.post {
            hideRunnable?.let { handler.removeCallbacks(it) }
            hideRunnable = null
            bubble?.let { runCatching { wm.removeView(it) } }
            subtitleWindow?.let { runCatching { wm.removeView(it) } }
            bubble = null
            subtitleWindow = null
            persianView = null
            originalView = null
            statusView = null
            attached = false
        }
    }

    private fun scheduleHide(delayMs: Long) {
        val runnable = Runnable { subtitleWindow?.visibility = View.GONE }
        hideRunnable = runnable
        handler.postDelayed(runnable, delayMs)
    }

    private fun applyBubbleState() {
        val view = bubble ?: return
        view.text = if (active) "■" else "▶"
        view.setBackgroundResource(if (active) R.drawable.bg_bubble_active else R.drawable.bg_bubble_paused)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun addBubble() {
        val size = dp(58)
        val view = TextView(context).apply {
            gravity = Gravity.CENTER
            textSize = 20f
            setTextColor(Color.WHITE)
            elevation = dp(6).toFloat()
            contentDescription = "miladub start or stop button"
        }
        val lp = WindowManager.LayoutParams(
            size,
            size,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(12)
            y = dp(110)
        }

        val slop = ViewConfiguration.get(context).scaledTouchSlop
        var downRawX = 0f
        var downRawY = 0f
        var startX = 0
        var startY = 0
        var moving = false

        view.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startX = lp.x
                    startY = lp.y
                    moving = false
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (abs(dx) > slop || abs(dy) > slop) moving = true
                    if (moving) {
                        lp.x = (startX + dx.toInt()).coerceAtLeast(0)
                        lp.y = (startY + dy.toInt()).coerceAtLeast(0)
                        runCatching { wm.updateViewLayout(v, lp) }
                    }
                    true
                }

                MotionEvent.ACTION_UP -> {
                    if (!moving) {
                        handler.post { onBubbleClick() }
                    }
                    true
                }

                else -> true
            }
        }

        wm.addView(view, lp)
        bubble = view
    }

    private fun addSubtitle() {
        val outer = FrameLayout(context).apply {
            setPadding(dp(12), 0, dp(12), 0)
        }
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = dp(72)
        }

        val box = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setBackgroundResource(R.drawable.bg_subtitle)
            setPadding(dp(14), dp(10), dp(14), dp(10))
        }

        val persian = TextView(context).apply {
            setTextColor(Color.WHITE)
            textSize = 18f
            gravity = Gravity.CENTER
            textDirection = View.TEXT_DIRECTION_RTL
            maxLines = 4
            setTypeface(typeface, Typeface.BOLD)
        }
        val original = TextView(context).apply {
            setTextColor(Color.parseColor("#CCFFFFFF"))
            textSize = 12f
            gravity = Gravity.CENTER
            maxLines = 2
            setPadding(0, dp(4), 0, 0)
        }
        val status = TextView(context).apply {
            setTextColor(Color.WHITE)
            textSize = 14f
            gravity = Gravity.CENTER
            maxLines = 5
        }
        persian.visibility = View.GONE
        original.visibility = View.GONE
        status.visibility = View.GONE

        box.addView(persian)
        box.addView(original)
        box.addView(status)
        outer.addView(box, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT))
        outer.visibility = View.GONE

        wm.addView(outer, lp)
        subtitleWindow = outer
        persianView = persian
        originalView = original
        statusView = status
    }

    companion object {
        private const val TAG = "OverlayController"
    }
}
