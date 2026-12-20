package com.example.voicebrainlive.agent

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.max
import kotlin.math.min

/**
 * Target highlighted on screen in Teach Mode without performing a tap.
 */
data class TeachTarget(
    val x: Float,
    val y: Float,
    val radiusPx: Float = 72f,
    val burmeseLabel: String,
    val targetElementText: String = "",
    val autoDismissMs: Long = 8_000L
)

/**
 * Click-through overlay controller that draws a pulsing circle, directional arrow,
 * and Burmese instruction pill at the target screen coordinates.
 */
object TeachModeOverlayController {
    private const val TAG = "TeachModeOverlay"

    private val mainHandler = Handler(Looper.getMainLooper())
    private val _activeTarget = MutableStateFlow<TeachTarget?>(null)
    val activeTarget: StateFlow<TeachTarget?> = _activeTarget.asStateFlow()

    @Volatile
    private var overlayView: View? = null

    @Volatile
    private var windowManager: WindowManager? = null

    private var dismissRunnable: Runnable? = null

    /** Test seam so unit tests can verify exact coordinates and Burmese label without WindowManager. */
    internal var overlayPresenter: ((Context, TeachTarget) -> Boolean)? = null

    fun isShowing(): Boolean = _activeTarget.value != null

    fun show(context: Context, target: TeachTarget): Boolean {
        val appCtx = context.applicationContext
        val presenter = overlayPresenter
        if (presenter != null) {
            val ok = presenter(appCtx, target)
            if (ok) {
                _activeTarget.value = target
                scheduleAutoDismiss(target.autoDismissMs)
            }
            return ok
        }

        if (!Settings.canDrawOverlays(appCtx)) {
            return false
        }

        _activeTarget.value = target
        mainHandler.post {
            attachOverlayOnMain(appCtx, target)
        }
        scheduleAutoDismiss(target.autoDismissMs)
        return true
    }

    fun dismiss() {
        cancelAutoDismiss()
        _activeTarget.value = null
        if (Looper.myLooper() == Looper.getMainLooper()) {
            removeOverlayOnMain()
        } else {
            mainHandler.post { removeOverlayOnMain() }
        }
    }

    private fun scheduleAutoDismiss(autoDismissMs: Long) {
        cancelAutoDismiss()
        if (autoDismissMs <= 0L) return
        val runnable = Runnable { dismiss() }
        dismissRunnable = runnable
        mainHandler.postDelayed(runnable, autoDismissMs)
    }

    private fun cancelAutoDismiss() {
        dismissRunnable?.let { mainHandler.removeCallbacks(it) }
        dismissRunnable = null
    }

    private fun attachOverlayOnMain(context: Context, target: TeachTarget) {
        removeOverlayOnMain()
        try {
            val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
            windowManager = wm
            val view = TeachOverlayView(context, target)
            val windowType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            }
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                windowType,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
            }
            overlayView = view
            wm.addView(view, params)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to attach teach overlay: ${e.message}")
            overlayView = null
            _activeTarget.value = null
        }
    }

    private fun removeOverlayOnMain() {
        val currentView = overlayView ?: return
        try {
            windowManager?.removeViewImmediate(currentView)
        } catch (_: Exception) {
            try {
                windowManager?.removeView(currentView)
            } catch (_: Exception) {
            }
        } finally {
            overlayView = null
        }
    }

    private class TeachOverlayView(
        context: Context,
        private val target: TeachTarget
    ) : View(context) {

        private val density = resources.displayMetrics.density
        private val outerRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 4f * density
            color = Color.parseColor("#FACC15")
        }
        private val innerRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 3f * density
            color = Color.parseColor("#38BDF8")
        }
        private val haloFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.parseColor("#2638BDF8")
        }
        private val pillFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.parseColor("#E60A1124")
        }
        private val pillBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2f * density
            color = Color.parseColor("#38BDF8")
        }
        private val arrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 3.5f * density
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            color = Color.parseColor("#FACC15")
        }
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 14f * density
            isFakeBoldText = true
        }

        private var pulsePhase = 0f
        private val pulseRunnable = object : Runnable {
            override fun run() {
                pulsePhase = (pulsePhase + 0.08f) % 1f
                invalidate()
                postDelayed(this, 32L)
            }
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            post(pulseRunnable)
        }

        override fun onDetachedFromWindow() {
            removeCallbacks(pulseRunnable)
            super.onDetachedFromWindow()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat().coerceAtLeast(1f)
            val h = height.toFloat().coerceAtLeast(1f)
            val r = target.radiusPx.coerceAtLeast(36f * density)
            val cx = target.x.coerceIn(r, w - r)
            val cy = target.y.coerceIn(r, h - r)

            // Pulsing outer halo + crisp inner cyan ring
            val pulseRadius = r * (1.0f + 0.25f * pulsePhase)
            outerRingPaint.alpha = ((1.0f - pulsePhase) * 230).toInt().coerceIn(50, 230)
            canvas.drawCircle(cx, cy, r, haloFillPaint)
            canvas.drawCircle(cx, cy, pulseRadius, outerRingPaint)
            canvas.drawCircle(cx, cy, r * 0.78f, innerRingPaint)

            // Burmese label pill positioned above or below the target circle
            val label = target.burmeseLabel.ifBlank { "ဒီနေရာကို နှိပ်ပါ" }
            val padH = 14f * density
            val padV = 9f * density
            val maxPillWidth = w - 24f * density
            val rawTextWidth = textPaint.measureText(label)
            val pillWidth = min(rawTextWidth + padH * 2f, maxPillWidth)
            val fm = textPaint.fontMetrics
            val textHeight = fm.descent - fm.ascent
            val pillHeight = textHeight + padV * 2f
            val gap = 22f * density

            val placeAbove = cy - r - gap - pillHeight >= 24f * density
            val pillTop = if (placeAbove) {
                cy - r - gap - pillHeight
            } else {
                min(cy + r + gap, h - pillHeight - 24f * density)
            }
            val pillLeft = (cx - pillWidth / 2f).coerceIn(12f * density, max(12f * density, w - pillWidth - 12f * density))
            val pillRect = RectF(pillLeft, pillTop, pillLeft + pillWidth, pillTop + pillHeight)
            val corner = 16f * density

            canvas.drawRoundRect(pillRect, corner, corner, pillFillPaint)
            canvas.drawRoundRect(pillRect, corner, corner, pillBorderPaint)

            val textX = pillRect.left + padH
            val textY = pillRect.top + padV - fm.ascent
            canvas.drawText(label, textX, textY, textPaint)

            // Short arrow from pill toward the target circle
            val arrowStartY = if (placeAbove) pillRect.bottom + 2f * density else pillRect.top - 2f * density
            val arrowEndY = if (placeAbove) cy - r - 4f * density else cy + r + 4f * density
            val arrowPath = Path().apply {
                moveTo(cx, arrowStartY)
                lineTo(cx, arrowEndY)
            }
            canvas.drawPath(arrowPath, arrowPaint)
            val headDir = if (placeAbove) -1f else 1f
            val headLen = 8f * density
            canvas.drawLine(cx, arrowEndY, cx - headLen, arrowEndY + headDir * headLen, arrowPaint)
            canvas.drawLine(cx, arrowEndY, cx + headLen, arrowEndY + headDir * headLen, arrowPaint)
        }
    }
}
