package dev.risemath.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Bundle
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.DecelerateInterpolator
import android.widget.NumberPicker
import dev.risemath.domain.twoDigits
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

// A fixed-height wheel with live snapping and a standard time dialog as a
// keyboard and accessibility alternative. Each wheel controls just one field.
class TimeWheel(
    context: Context,
    private val count: Int,
    initial: Int,
    private val onValue: (Int) -> Unit,
    private val onCenter: () -> Unit,
) : View(context) {
    constructor(context: Context) : this(context, 24, 0, {}, {})

    private var value = initial
    private var offset = 0f
    private var down = 0f
    private var last = 0f
    private var moved = false
    private val step = context.dp(58).toFloat()
    private val maxSize = context.dp(50).toFloat()
    private val threshold = ViewConfiguration.get(context).scaledTouchSlop
    private var animation: ValueAnimator? = null
    private var velocity: VelocityTracker? = null
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        fontFeatureSettings = "tnum"
    }

    init {
        isClickable = true
        isFocusable = true
        describe()
    }

    private fun describe() {
        contentDescription = if (count == 24) "Часы, $value" else "Минуты, $value"
    }

    override fun onDraw(canvas: Canvas) {
        for (i in -2..2) {
            val dy = i * step + offset
            val progress = (abs(dy) / step).coerceIn(0f, 1f)
            if (abs(dy) > height * 0.6f) continue
            paint.textSize = min(width * 0.64f, maxSize) * (1f - 0.46f * progress)
            paint.color = Color.argb(
                (255 - progress * 130).roundToInt(),
                Color.red(INK),
                Color.green(INK),
                Color.blue(INK),
            )
            val n = (value + i + count) % count
            val baseline = height / 2f + dy - (paint.ascent() + paint.descent()) / 2f
            canvas.drawText(twoDigits(n), width / 2f, baseline, paint)
        }
    }

    private fun move(delta: Float) {
        offset += delta
        val by = (offset / step).roundToInt()
        if (by != 0) {
            offset -= step * by
            value = Math.floorMod(value - by, count)
            describe()
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            onValue(value)
        }
        invalidate()
    }

    private fun settle(distance: Int) {
        animation?.cancel()
        var lastPosition = 0f
        animation = ValueAnimator.ofFloat(0f, distance * step - offset).apply {
            duration = 155L + abs(distance) * 23L
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                val pos = it.animatedValue as Float
                move(pos - lastPosition)
                lastPosition = pos
            }
            start()
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                animation?.cancel()
                parent.requestDisallowInterceptTouchEvent(true)
                velocity?.recycle()
                velocity = VelocityTracker.obtain()
                velocity?.addMovement(event)
                down = event.y
                last = down
                moved = false
            }
            MotionEvent.ACTION_MOVE -> {
                velocity?.addMovement(event)
                if (abs(event.y - down) > threshold) moved = true
                if (moved) move(event.y - last)
                last = event.y
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                velocity?.addMovement(event)
                velocity?.computeCurrentVelocity(1000)
                val speed = velocity?.yVelocity ?: 0f
                velocity?.recycle()
                velocity = null
                parent.requestDisallowInterceptTouchEvent(false)
                when {
                    event.actionMasked == MotionEvent.ACTION_CANCEL -> settle(0)
                    moved -> settle((speed / step / 8).roundToInt().coerceIn(-9, 9))
                    down < height / 2f - step / 2 -> settle(1)
                    down > height / 2f + step / 2 -> settle(-1)
                    else -> performClick()
                }
            }
        }
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        onCenter()
        return true
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = NumberPicker::class.java.name
        info.isScrollable = true
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
    }

    override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
        when (action) {
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> settle(-1)
            AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> settle(1)
            else -> return super.performAccessibilityAction(action, arguments)
        }
        return true
    }

    override fun onDetachedFromWindow() {
        animation?.cancel()
        velocity?.recycle()
        velocity = null
        super.onDetachedFromWindow()
    }
}
