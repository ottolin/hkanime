package com.gimy.settings

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.webkit.WebView
import android.widget.FrameLayout
import com.gimy.settings.SettingsTheme.dp

/**
 * A movable, D-pad controlled on-screen touch cursor.
 *
 * Overlays the entire dialog [overlay] so Android TV remote users can move the
 * cursor over both the [webView] (e.g. Cloudflare verification checkbox) and
 * the dialog action buttons (such as "Save Cookies" and "Close"), and tap any
 * of them with OK / DPAD_CENTER by dispatching a touchscreen touch sequence
 * to [touchTarget].
 */
internal class TvTouchCursor(
    private val context: Context,
    private val overlay: FrameLayout,
    private val touchTarget: View,      // must share the same coordinate space as [overlay]
    private val webView: WebView,       // used for initial centering inside the WebView area
    private val onStateChanged: ((Boolean) -> Unit)? = null
) {
    var isActive = false
        private set

    private val cursorSize = 28.dp(context)
    private val stepSlow = 12.dp(context)
    private val stepFast = 32.dp(context)

    private var hasPositioned = false
    private var x = 0f
    private var y = 0f

    private val cursorView: View = View(context).apply {
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.parseColor("#9922C55E"))
            setStroke(2.dp(context), Color.WHITE)
        }
        layoutParams = FrameLayout.LayoutParams(cursorSize, cursorSize)
        elevation = 100f
        isClickable = false
        isFocusable = false
        visibility = View.GONE
    }

    init {
        overlay.addView(cursorView)
    }

    fun toggle() {
        if (isActive) hide() else show()
    }

    fun show() {
        isActive = true
        cursorView.visibility = View.VISIBLE
        cursorView.bringToFront()
        if (overlay.width > 0 && overlay.height > 0) {
            ensureInitialPosition()
            applyPosition()
        } else {
            overlay.post {
                if (isActive) {
                    ensureInitialPosition()
                    applyPosition()
                }
            }
        }
        overlay.invalidate()
        onStateChanged?.invoke(true)
    }

    fun hide() {
        if (!isActive) return
        isActive = false
        cursorView.visibility = View.GONE
        onStateChanged?.invoke(false)
    }

    private fun ensureInitialPosition() {
        if (hasPositioned || overlay.width <= 0 || overlay.height <= 0) return

        // Start centered over the WebView if laid out; otherwise center of the overlay
        if (webView.width > 0 && webView.height > 0) {
            val overlayLoc = IntArray(2)
            val webLoc = IntArray(2)
            overlay.getLocationInWindow(overlayLoc)
            webView.getLocationInWindow(webLoc)
            val relX = (webLoc[0] - overlayLoc[0]).toFloat()
            val relY = (webLoc[1] - overlayLoc[1]).toFloat()
            x = relX + (webView.width - cursorSize) / 2f
            y = relY + (webView.height - cursorSize) / 2f
        } else {
            x = (overlay.width - cursorSize) / 2f
            y = (overlay.height - cursorSize) / 2f
        }
        hasPositioned = true
    }

    private fun applyPosition() {
        if (overlay.width <= 0 || overlay.height <= 0) return
        val maxX = (overlay.width - cursorSize).coerceAtLeast(0).toFloat()
        val maxY = (overlay.height - cursorSize).coerceAtLeast(0).toFloat()
        x = x.coerceIn(0f, maxX)
        y = y.coerceIn(0f, maxY)
        cursorView.translationX = x
        cursorView.translationY = y
    }

    /** Returns true if the event was handled (i.e. should be consumed and not propagate). */
    fun onKeyEvent(event: KeyEvent): Boolean {
        if (!isActive) return false
        if (event.keyCode !in HANDLED_KEYS) return false

        // Consume both DOWN and UP for handled keys so the dialog never
        // performs competing focus navigation while cursor mode is active.
        if (event.action != KeyEvent.ACTION_DOWN) return true

        ensureInitialPosition()
        val step = if (event.repeatCount > 2) stepFast else stepSlow

        when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> {
                y -= step
                applyPosition()
            }
            KeyEvent.KEYCODE_DPAD_DOWN -> {
                y += step
                applyPosition()
            }
            KeyEvent.KEYCODE_DPAD_LEFT -> {
                x -= step
                applyPosition()
            }
            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                x += step
                applyPosition()
            }
            KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_NUMPAD_ENTER,
            KeyEvent.KEYCODE_BUTTON_A -> performTap()
        }
        return true
    }

    private fun performTap() {
        ensureInitialPosition()
        val tapX = x + cursorSize / 2f
        val tapY = y + cursorSize / 2f
        val downTime = SystemClock.uptimeMillis()

        cursorView.animate().scaleX(0.65f).scaleY(0.65f).setDuration(60)
            .withEndAction { cursorView.animate().scaleX(1f).scaleY(1f).setDuration(90).start() }
            .start()

        val props = arrayOf(
            MotionEvent.PointerProperties().apply {
                id = 0
                toolType = MotionEvent.TOOL_TYPE_FINGER
            }
        )
        val coords = arrayOf(
            MotionEvent.PointerCoords().apply {
                this.x = tapX
                this.y = tapY
                pressure = 1f
                size = 1f
            }
        )

        val down = MotionEvent.obtain(
            downTime,
            downTime,
            MotionEvent.ACTION_DOWN,
            1,
            props,
            coords,
            0,
            0,
            1f,
            1f,
            0,
            0,
            InputDevice.SOURCE_TOUCHSCREEN,
            0
        )
        touchTarget.dispatchTouchEvent(down)
        down.recycle()

        touchTarget.postDelayed({
            val upTime = SystemClock.uptimeMillis()
            val up = MotionEvent.obtain(
                downTime,
                upTime,
                MotionEvent.ACTION_UP,
                1,
                props,
                coords,
                0,
                0,
                1f,
                1f,
                0,
                0,
                InputDevice.SOURCE_TOUCHSCREEN,
                0
            )
            touchTarget.dispatchTouchEvent(up)
            up.recycle()
        }, 60L)
    }

    fun destroy() {
        isActive = false
        overlay.removeView(cursorView)
    }

    companion object {
        private val HANDLED_KEYS = setOf(
            KeyEvent.KEYCODE_DPAD_UP,
            KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_DPAD_LEFT,
            KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_NUMPAD_ENTER,
            KeyEvent.KEYCODE_BUTTON_A
        )
    }
}
