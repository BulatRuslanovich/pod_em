package dev.risemath

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.DecelerateInterpolator
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.NumberPicker
import android.widget.Space
import android.widget.Switch
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

const val FILL = -1
const val WRAP = -2

fun Context.dp(n: Int) = if (n < 0) n else (n * resources.displayMetrics.density).roundToInt()

fun View.pads(x: Int, y: Int = 0) = setPadding(context.dp(x), context.dp(y), context.dp(x), context.dp(y))

fun Context.shape(color: Int, radius: Int = 18) = GradientDrawable().apply {
    cornerRadius = dp(radius).toFloat()
    setColor(color)
}

fun View.round(color: Int, radius: Int = 18) {
    background = context.shape(color, radius)
}

fun View.tap(description: String? = null, radius: Int = 18, action: () -> Unit) {
    if (description != null) contentDescription = description
    isFocusable = true
    foreground = RippleDrawable(
        ColorStateList.valueOf(if (skin == Skin.LIGHT) 0x22111122 else 0x33FFFFFF),
        null,
        context.shape(Color.WHITE, radius),
    )
    setOnClickListener { action() }
    accessibilityDelegate = object : View.AccessibilityDelegate() {
        override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(host, info)
            info.className = Button::class.java.name
        }
    }
}

fun TextView.fit(min: Int, max: Int) {
    maxLines = 1
    setAutoSizeTextTypeUniformWithConfiguration(min, max, 1, TypedValue.COMPLEX_UNIT_SP)
}

fun TextView.label(value: String) {
    if (text.toString() != value) text = value
}

fun TextView.mark(selected: Boolean, weekend: Boolean = false, radius: Int = 15) {
    if (isSelected == selected && background != null) return
    isSelected = selected
    setTextColor(if (selected) BG else if (weekend) ACCENT else SOFT)
    round(if (selected) SECONDARY else INSET, radius)
}

class OptionViews(val info: TextView?, private val switch: Switch?, private val action: () -> Unit) {
    fun check(on: Boolean) {
        if (switch == null || on == switch.isChecked) return
        switch.setOnCheckedChangeListener(null)
        switch.isChecked = on
        switch.setOnCheckedChangeListener { _, _ -> action() }
    }
}

class Stack @JvmOverloads constructor(context: Context, horizontal: Boolean = false) : LinearLayout(context) {
    init {
        orientation = if (horizontal) HORIZONTAL else VERTICAL
        gravity = if (horizontal) Gravity.CENTER_VERTICAL else Gravity.START
        isBaselineAligned = false
    }

    private val defaultWidth get() = if (orientation == HORIZONTAL) WRAP else FILL

    fun <T : View> put(child: T, w: Int = defaultWidth, h: Int = WRAP, weight: Float = 0f): T {
        addView(child, LayoutParams(context.dp(w), context.dp(h), weight))
        return child
    }

    fun row(w: Int = defaultWidth, h: Int = WRAP, weight: Float = 0f, body: Stack.() -> Unit) =
        put(Stack(context, true).apply(body), w, h, weight)

    fun column(w: Int = defaultWidth, h: Int = WRAP, weight: Float = 0f, body: Stack.() -> Unit) =
        put(Stack(context).apply(body), w, h, weight)

    fun gap(size: Int) {
        if (orientation == HORIZONTAL) put(Space(context), size, 1)
        else put(Space(context), 1, size)
    }

    fun space() {
        put(Space(context), 0, 0, 1f)
    }

    fun line(inset: Int = 0) {
        val divider = View(context)
        divider.setBackgroundColor(LINE)
        addView(
            divider,
            LayoutParams(FILL, maxOf(1, context.dp(1) / 2)).apply {
                marginStart = context.dp(inset)
            },
        )
    }

    fun text(
        value: String,
        size: Int = 16,
        color: Int = INK,
        bold: Boolean = false,
        w: Int = defaultWidth,
        h: Int = WRAP,
        weight: Float = 0f,
        center: Boolean = false,
    ) = put(
        TextView(context).apply {
            text = value
            setTextColor(color)
            textSize = size.toFloat()
            includeFontPadding = false
            typeface = Typeface.create(
                if (bold) "sans-serif" else "sans-serif-medium",
                if (bold) Typeface.BOLD else Typeface.NORMAL,
            )
            gravity = if (center) Gravity.CENTER else Gravity.CENTER_VERTICAL or Gravity.START
        },
        w,
        h,
        weight,
    )

    fun icon(res: Int, color: Int = INK, size: Int = 22, box: Int = size): ImageView =
        put(
            ImageView(context).apply {
                setImageResource(res)
                setColorFilter(color)
                val pad = context.dp((box - size) / 2)
                setPadding(pad, pad, pad, pad)
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            },
            box,
            box,
        )

    fun iconButton(
        res: Int,
        name: String,
        color: Int = INK,
        bg: Int = 0,
        size: Int = 22,
        box: Int = 46,
        onClick: () -> Unit,
    ) = icon(res, color, size, box).apply {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        if (bg != 0) round(bg, box / 2)
        tap(name, box / 2, onClick)
    }

    fun button(
        name: String,
        symbol: Int = 0,
        fill: Int = ACCENT,
        ink: Int = BG,
        height: Int = 56,
        w: Int = defaultWidth,
        weight: Float = 0f,
        onClick: () -> Unit,
    ) = row(w, height, weight) {
        gravity = Gravity.CENTER
        round(fill, 19)
        pads(8)
        if (symbol != 0) {
            icon(symbol, ink, 21)
            gap(7)
        }
        text(name, 16, ink, bold = true, center = true, w = WRAP, h = FILL).fit(12, 16)
        tap(name, 19, onClick)
    }

    fun choice(name: String, selected: Boolean, height: Int = 46, onClick: () -> Unit): TextView =
        text(name, 15, if (selected) BG else SOFT, true, 0, height, 1f, true).apply {
            round(if (selected) SECONDARY else INSET, 15)
            fit(11, 15)
            isSelected = selected
            tap(name, 15, onClick)
        }

    fun toggle(checked: Boolean, name: String, change: (Boolean) -> Unit): Switch {
        val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())

        fun colors(on: Int, off: Int) = ColorStateList(states, intArrayOf(on, off))

        return put(
            Switch(context).apply {
                showText = false
                isChecked = checked
                contentDescription = name
                switchMinWidth = context.dp(52)
                splitTrack = false
                trackDrawable = context.shape(INK, 19).apply { setSize(context.dp(52), context.dp(30)) }
                trackTintList = colors(ACCENT, 0xff47475f.toInt())
                thumbDrawable = InsetDrawable(
                    context.shape(INK, 15).apply {
                        setSize(context.dp(24), context.dp(24))
                    },
                    context.dp(3),
                )
                thumbTintList = colors(BG, Color.WHITE)
                background = null
                setOnCheckedChangeListener { _, on -> change(on) }
            },
            54,
            48,
        )
    }

    fun title(value: String) {
        gap(22)
        text(value, 16, INK, true)
        gap(12)
    }

    fun card(block: Stack.() -> Unit) = column {
        round(CARD, 23)
        pads(16, 5)
        block()
    }

    fun option(
        symbol: Int,
        title: String,
        summary: String = "",
        color: Int = SECONDARY,
        toggle: Boolean? = null,
        action: () -> Unit,
    ): OptionViews {
        var info: TextView? = null
        var control: Switch? = null
        row {
            minimumHeight = context.dp(65)
            icon(symbol, color, 21, 36).round(if (color == ACCENT) WARM else TINT, 12)
            gap(13)
            column(0, WRAP, 1f) {
                pads(0, 11)
                text(title, 16)
                if (summary.isNotEmpty()) {
                    gap(4)
                    info = text(summary, 14, SOFT).apply {
                        maxLines = 2
                        ellipsize = android.text.TextUtils.TruncateAt.END
                    }
                }
            }
            gap(8)
            if (toggle == null) icon(R.drawable.ic_next, DIM, 18)
            else control = toggle(toggle, title) { action() }
            tap(action = action)
        }
        return OptionViews(info, control, action)
    }
}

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
