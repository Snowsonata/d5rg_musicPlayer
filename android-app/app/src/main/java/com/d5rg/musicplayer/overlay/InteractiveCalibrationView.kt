package com.d5rg.musicplayer.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import com.d5rg.musicplayer.calibration.CalibrationProfile

/**
 * Full-screen calibration overlay supporting:
 *   1. Visual 36-key / 21-key alignment preview (touch-passthrough)
 *   2. Universal 2-Point Quick Calibration (tap Low 1 C3, then tap High 7 B5)
 */
class InteractiveCalibrationView(context: Context) : View(context) {

    var profile: CalibrationProfile = CalibrationProfile.S25_PLUS_DEFAULT
        set(value) {
            field = value
            invalidate()
        }

    var captureMode: Boolean = false
        set(value) {
            field = value
            capturedFirst = null
            invalidate()
        }

    var onTwoPointsCaptured: ((low1X: Float, low1Y: Float, high7X: Float, high7Y: Float) -> Unit)? = null

    private var capturedFirst: PointF? = null

    private val dimPaint = Paint().apply {
        color = Color.argb(95, 8, 10, 16)
    }

    private val whitePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 4f
        color = Color.argb(220, 0, 235, 140)
    }

    private val blackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 4f
        color = Color.argb(230, 255, 196, 60)
    }

    private val anchorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 6f
        color = Color.argb(255, 76, 201, 240)
    }

    private val crossPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f
        color = Color.argb(235, 255, 78, 78)
    }

    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 24f
        textAlign = Paint.Align.CENTER
    }

    private val bannerBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(225, 20, 24, 34)
    }

    private val bannerBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f
        color = Color.parseColor("#E2C17A")
    }

    private val bannerTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FFE3A3")
        textSize = 36f
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        if (captureMode) {
            canvas.drawRect(0f, 0f, w, h, dimPaint)
            val prompt = if (capturedFirst == null) {
                "两点校准 (1/2)：请点击游戏左下角【低音 1̣ (C3)】圆心"
            } else {
                "两点校准 (2/2)：请点击游戏右上角【高音 7̇ (B5)】圆心"
            }
            val bw = (w * 0.62f).coerceAtLeast(520f)
            val rect = RectF((w - bw) / 2f, h * 0.08f, (w + bw) / 2f, h * 0.08f + 92f)
            canvas.drawRoundRect(rect, 22f, 22f, bannerBgPaint)
            canvas.drawRoundRect(rect, 22f, 22f, bannerBorderPaint)
            canvas.drawText(prompt, w / 2f, rect.centerY() + 13f, bannerTextPaint)

            capturedFirst?.let { pt ->
                canvas.drawCircle(pt.x, pt.y, h * 0.065f, anchorPaint)
                canvas.drawLine(pt.x - 18f, pt.y, pt.x + 18f, pt.y, crossPaint)
                canvas.drawLine(pt.x, pt.y - 18f, pt.x, pt.y + 18f, crossPaint)
                canvas.drawText("已标记 低音1 (C3)", pt.x, pt.y - h * 0.075f, labelPaint)
            }
            return
        }

        val whiteR = h * 0.064f
        val blackR = h * 0.040f
        for (k in profile.buildKeys()) {
            val cx = k.nx * w
            val cy = k.ny * h
            val r = if (k.isBlack) blackR else whiteR
            canvas.drawCircle(cx, cy, r, if (k.isBlack) blackPaint else whitePaint)
            canvas.drawLine(cx - 11f, cy, cx + 11f, cy, crossPaint)
            canvas.drawLine(cx, cy - 11f, cx, cy + 11f, crossPaint)
            canvas.drawText(k.note, cx, cy - r - 6f, labelPaint)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!captureMode) return false
        if (event.action == MotionEvent.ACTION_DOWN) {
            val w = width.toFloat().coerceAtLeast(1f)
            val h = height.toFloat().coerceAtLeast(1f)
            val first = capturedFirst
            if (first == null) {
                capturedFirst = PointF(event.x, event.y)
                invalidate()
            } else {
                val p1x = first.x / w
                val p1y = first.y / h
                val p2x = event.x / w
                val p2y = event.y / h
                captureMode = false
                onTwoPointsCaptured?.invoke(p1x, p1y, p2x, p2y)
            }
            return true
        }
        return true
    }
}
