package dev.risemath.ui

import android.graphics.Outline
import android.graphics.Paint
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.BaseAdapter
import android.widget.ImageView
import android.widget.TextView
import dev.risemath.MainActivity
import dev.risemath.R
import dev.risemath.data.loadBook
import dev.risemath.domain.Book
import dev.risemath.domain.EventType
import dev.risemath.domain.Occurrence
import dev.risemath.domain.PlannedDay
import dev.risemath.domain.clockText
import dev.risemath.domain.fullDate
import dev.risemath.domain.localTime
import dev.risemath.domain.newOn
import dev.risemath.domain.shortDays
import dev.risemath.domain.taskText
import dev.risemath.domain.week
import dev.risemath.domain.weekTitle
import java.time.LocalDate
import java.time.ZonedDateTime

private fun eventCount(n: Int): String = when {
    n % 100 in 11..14 -> "$n событий"
    n % 10 == 1 -> "$n событие"
    n % 10 in 2..4 -> "$n события"
    else -> "$n событий"
}

private class Agenda(private val host: MainActivity) : BaseAdapter() {
    var entries: List<Occurrence> = emptyList()
        set(value) {
            field = value
            notifyDataSetChanged()
        }

    override fun getCount() = entries.size

    override fun getItem(position: Int) = entries[position]

    override fun getItemId(position: Int) = position.toLong()

    override fun getView(position: Int, convert: View?, parent: ViewGroup): View {
        val row = convert?.tag as? EventRow ?: EventRow(host)
        row.display(getItem(position))
        return row.root
    }
}

private class EventRow(private val host: MainActivity) {
    private lateinit var item: Occurrence
    private lateinit var time: TextView
    private lateinit var title: TextView
    private lateinit var detail: TextView
    private lateinit var icon: ImageView

    val root = Stack(host).apply {
        tag = this@EventRow
        row {
            round(CARD, 20)
            pads(15, 15)
            time = text("", 24, ACCENT, true, 76, 48, center = true)
            time.fit(17, 24)
            gap(13)
            column(0, WRAP, 1f) {
                title = text("", 16, INK, true).apply {
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }
                gap(5)
                detail = text("", 13, SOFT).apply {
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                }
            }
            gap(8)
            icon = icon(R.drawable.ic_next, SECONDARY, 19, 30)
            tap(radius = 20) {
                val book = host.loadBook()
                if (book.current != null) host.render()
                else when (item.type) {
                    EventType.CHECK -> host.toast(
                        if (item.alarm.mathCheck)
                            "После уведомления есть минута, чтобы решить пример"
                            else "После уведомления есть минута, чтобы подтвердить подъём",
                    )
                    EventType.SNOOZED -> host.toast("Отложенный звонок сработает в указанное время")
                    else -> {
                        if (item.alarm !in book.alarms) host.render()
                        else if (item.alarm.days != 0) host.occurrenceMenu(item)
                        else host.edit(item.alarm)
                    }
                }
            }
        }
        gap(10)
    }

    fun display(event: Occurrence) {
        item = event
        val t = localTime(event.at)
        val a = event.alarm
        val followUp = event.type == EventType.SNOOZED || event.type == EventType.CHECK
        val skipped = event.type == EventType.SKIPPED
        val changed = event.type == EventType.NORMAL && t.toLocalDate() in a.exceptions
        time.label(clockText(t.hour * 60 + t.minute))
        time.setTextColor(if (skipped) DIM else if (followUp) SECONDARY else ACCENT)
        time.paintFlags = if (skipped) time.paintFlags or Paint.STRIKE_THRU_TEXT_FLAG
            else time.paintFlags and Paint.STRIKE_THRU_TEXT_FLAG.inv()
        title.setTextColor(if (skipped) SOFT else INK)
        detail.setTextColor(if (skipped || changed) SECONDARY else SOFT)
        title.label(
            when (event.type) {
                EventType.SNOOZED -> "Отложено"
                EventType.CHECK -> if (a.mathCheck) "Проверка с примером" else "Проверка пробуждения"
                else -> a.caption
            },
        )
        detail.label(
            when (event.type) {
                EventType.SNOOZED, EventType.CHECK -> a.caption
                EventType.SKIPPED -> "Нажми, чтобы вернуть"
                else -> if (changed) "Перенос  ·  обычно " + clockText(a.minute)
                    else "${taskText(a.count)}  ·  ${a.soundName}"
            },
        )
        icon.setImageResource(
            when (event.type) {
                EventType.SNOOZED -> R.drawable.ic_snooze
                EventType.CHECK -> R.drawable.ic_sun
                EventType.SKIPPED -> R.drawable.ic_repeat
                else -> R.drawable.ic_next
            },
        )
    }
}

fun MainActivity.showWeek(book: Book) {
    val now = ZonedDateTime.now()
    val days = book.week(now)
    val today = now.toLocalDate()
    if (days.none { it.day == selectedDay }) selectedDay = today
    val entries = Agenda(this)
    val buttons = mutableListOf<(LocalDate) -> Unit>()
    lateinit var dayTitle: TextView
    lateinit var count: TextView
    lateinit var empty: Stack

    fun select(day: PlannedDay) {
        selectedDay = day.day
        buttons.forEach { it(day.day) }
        dayTitle.label(day.day.weekTitle())
        count.label(eventCount(day.events.size))
        count.visibility = if (day.events.isEmpty()) View.GONE else View.VISIBLE
        empty.visibility = if (day.events.isEmpty() && day.skipped.isEmpty()) View.VISIBLE else View.GONE
        entries.entries = day.events + day.skipped
    }

    screen(
        items = entries,
        header = bar("План на неделю"),
        footer = {
            button("Добавить на этот день", R.drawable.ic_plus, w = FILL) {
                val current = loadBook()
                val alarm = current.newOn(selectedDay, ZonedDateTime.now())
                when {
                    current.current != null -> render()
                    alarm == null -> toast("Этот день уже заканчивается. Выбери следующий")
                    else -> edit(alarm)
                }
            }
        },
    ) {
        gap(8)
        row {
            days.forEachIndexed { index, day ->
                if (index > 0) gap(4)
                val date = day.day
                column(0, 87, 1f) {
                    gravity = Gravity.CENTER
                    val caption = text(
                        shortDays[date.dayOfWeek.value - 1],
                        13,
                        SOFT,
                        true,
                        h = 20,
                        center = true,
                    )
                    caption.fit(10, 13)
                    val number = text(date.dayOfMonth.toString(), 20, INK, true, h = 33, center = true)
                    number.fit(13, 20)
                    gap(5)
                    val dot = put(View(context), 6, 6)
                    dot.visibility = if (day.events.isEmpty() && day.skipped.isEmpty()) View.INVISIBLE else View.VISIBLE
                    val prefix = if (index == 0) "Сегодня, " else ""
                    val note = if (day.skipped.isNotEmpty()) ", есть пропуски" else ""
                    tap(prefix + date.fullDate(today) + ", " + eventCount(day.events.size) + note, 18) { select(day) }
                    var marked: Boolean? = null
                    buttons += { active ->
                        val selected = active == date
                        if (marked != selected) {
                            marked = selected
                            isSelected = selected
                            round(if (selected) ACCENT else CARD, 18)
                            caption.setTextColor(if (selected) BG else if (index == 0) ACCENT else SOFT)
                            number.setTextColor(if (selected) BG else if (date.dayOfWeek.value > 5) SECONDARY else INK)
                            dot.round(if (selected) BG else if (day.events.isEmpty()) DIM else ACCENT, 3)
                        }
                    }
                }
            }
        }
        gap(19)
        row(h = 44) {
            dayTitle = text("", 20, INK, true, 0, 42, 1f)
            dayTitle.fit(13, 20)
            gap(8)
            count = text("", 13, SECONDARY, true)
        }
        gap(9)
        empty = column {
            setBackgroundResource(skin.art(false))
            clipToOutline = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(v: View, o: Outline) {
                    o.setRoundRect(0, 0, v.width, v.height, context.dp(24).toFloat())
                }
            }
            pads(19, 26)
            icon(R.drawable.ic_calendar, 0xffffc79b.toInt(), 25)
            gap(14)
            text("Свободный день", 21, android.graphics.Color.WHITE, true, h = 30).apply {
                setPadding(0, 0, dp(79), 0)
                fit(12, 21)
            }
            gap(4)
            text("Звонков пока нет", 14, android.graphics.Color.WHITE, h = 22).apply {
                setPadding(0, 0, dp(75), 0)
                fit(10, 14)
            }
        }
        select(days.first { it.day == selectedDay })
    }
    val pendingUndo = days.first().skipped.minOfOrNull { it.at }
    tick = { current ->
        val local = localTime(current)
        if (local.toLocalDate() != today || local.zone != now.zone ||
            (pendingUndo != null && pendingUndo <= current)) render()
    }
}
