package dev.risemath.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import dev.risemath.audio.Waveform
import kotlin.math.abs

// The standard SeekBar above remains the keyboard and accessibility control.
// A vertical gesture belongs to the scrolling song list.
class WaveView(context: Context) : View(context) {
    var preview: (Int) -> Unit = {}
    var select: (Int) -> Unit = {}
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private val unit = context.dp(5).coerceAtLeast(1)
    private val margin = context.dp(5)
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var levels = FloatArray(0)
    private var wave: Waveform? = null
    private var seconds = 0
    private var duration = 0
    private var drag: Int? = null
    private var startX = 0f
    private var startY = 0f
    private var scrolling = false
    private var chosen = 0
    private val extent get() = (width - 2 * margin).coerceAtLeast(1)

    init {
        isClickable = true
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun display(data: Waveform?, fullMs: Int, at: Int) {
        if (wave === data && duration == fullMs && seconds == at) return
        val changed = wave !== data
        wave = data
        duration = fullMs
        seconds = at
        if (changed) {
            drag = null
            updateBars()
        }
        invalidate()
    }

    private fun updateBars() {
        levels = wave?.bars((extent / unit).coerceIn(1, 200)) ?: FloatArray(0)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        updateBars()
    }

    override fun onDraw(canvas: Canvas) {
        val data = wave ?: return
        val step = extent.toFloat() / levels.size
        val cursor = margin + (drag ?: seconds) * 1000f / data.durationMs * extent
        val center = height / 2f
        paint.strokeWidth = step * 0.58f
        for (i in levels.indices) {
            val x = margin + (i + 0.5f) * step
            paint.color = if (x < cursor) DIM else SECONDARY
            val h = maxOf(0.5f, levels[i] * center * 0.72f)
            canvas.drawLine(x, center - h, x, center + h, paint)
        }
        if (cursor <= width - margin) {
            paint.color = ACCENT
            paint.strokeWidth = context.dp(2).toFloat()
            canvas.drawLine(cursor, margin.toFloat(), cursor, (height - margin).toFloat(), paint)
            canvas.drawCircle(cursor, margin.toFloat(), margin * 0.8f, paint)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val data = wave ?: return false
        val target = data.secondAt((event.x - margin) / extent, duration)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                startX = event.x
                startY = event.y
                scrolling = false
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = abs(event.x - startX)
                val dy = abs(event.y - startY)
                if (drag == null && dy > slop && dy >= dx) scrolling = true
                if (!scrolling && (drag != null || dx > slop) && drag != target) {
                    parent.requestDisallowInterceptTouchEvent(true)
                    drag = target
                    preview(target)
                    invalidate()
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                parent.requestDisallowInterceptTouchEvent(false)
                drag = null
                if (event.actionMasked == MotionEvent.ACTION_UP && !scrolling) {
                    chosen = target
                    performClick()
                } else preview(seconds)
                invalidate()
            }
        }
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        select(chosen)
        return true
    }
}
