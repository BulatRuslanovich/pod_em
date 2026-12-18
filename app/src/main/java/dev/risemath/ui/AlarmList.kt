package dev.risemath.ui

import android.text.TextUtils
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.ImageView
import android.widget.ListView
import android.widget.Switch
import android.widget.TextView
import dev.risemath.MainActivity
import dev.risemath.R
import dev.risemath.data.loadBook
import dev.risemath.domain.Alarm
import dev.risemath.domain.Book
import dev.risemath.domain.Deferred
import dev.risemath.domain.MINUTE
import dev.risemath.domain.changeLabel
import dev.risemath.domain.clockText
import dev.risemath.domain.countdown
import dev.risemath.domain.dayText
import dev.risemath.domain.fullDate
import dev.risemath.domain.localTime
import dev.risemath.domain.paused
import dev.risemath.domain.taskText
import dev.risemath.domain.upcomingExceptions
import dev.risemath.storeBook

// ListView keeps only the visible rows and a few reusable views. Stable alarm
// ids let the list hold its position when an alarm is enabled or skipped.
class AlarmList(private val host: MainActivity, book: Book) : BaseAdapter() {
    private var alarms = book.alarms
    private var order = alarms.indices.sortedBy { alarms[it].minute }
    private var deferred = book.deferred.associateBy { it.alarm.id }
    private var liveTimers = alarms.any { it.quickMinutes > 0 }
    private var lastMinute = -1L
    var list: ListView? = null

    override fun hasStableIds() = true

    override fun getCount() = alarms.size

    override fun getItem(position: Int) = alarms[order[position]]

    override fun getItemId(position: Int) = getItem(position).id.toLong()

    override fun getView(position: Int, convert: View?, parent: ViewGroup): View {
        val holder = convert?.tag as? AlarmCard ?: AlarmCard(host)
        val alarm = getItem(position)
        holder.bind(alarm, deferred[alarm.id])
        return holder.view
    }

    fun replace(book: Book) {
        val next = book.alarms
        val reordered = alarms.size != next.size || alarms.indices.any {
            alarms[it].id != next[it].id || alarms[it].minute != next[it].minute
        }
        alarms = next
        liveTimers = alarms.any { it.quickMinutes > 0 }
        deferred = book.deferred.associateBy { it.alarm.id }
        val visible = list
        if (reordered || visible == null) {
            if (reordered) order = alarms.indices.sortedBy { alarms[it].minute }
            notifyDataSetChanged()
            return
        }
        // A toggle or a pause preserves list order. Do not discard the active
        // switch animation or ask ListView to bind every row again.
        val start = visible.firstVisiblePosition - visible.headerViewsCount
        for (i in 0 until visible.childCount) {
            val row = visible.getChildAt(i)?.tag as? AlarmCard ?: continue
            val index = start + i
            if (index !in order.indices) continue
            val alarm = getItem(index)
            row.bind(alarm, deferred[alarm.id])
        }
    }

    fun tick(now: Long) {
        if (!liveTimers && deferred.isEmpty() && lastMinute == now / MINUTE) return
        val list = list ?: return
        for (i in 0 until list.childCount) {
            (list.getChildAt(i)?.tag as? AlarmCard)?.tick(now)
        }
        lastMinute = now / MINUTE
    }
}

private class AlarmCard(private val host: MainActivity) {
    private var data: Alarm? = null
    private var deferred: Deferred? = null
    private lateinit var title: TextView
    private lateinit var time: TextView
    private lateinit var switch: Switch
    private lateinit var dates: TextView
    private lateinit var symbol: ImageView
    private lateinit var tasks: TextView
    private lateinit var sound: TextView
    private lateinit var check: ImageView
    private lateinit var wait: TextView
    private var lastChangeMinute = -1L
    private var lastDateMinute = -1L
    val view = Stack(host).apply {
        tag = this@AlarmCard
        column {
            round(CARD, 23)
            pads(18, 16)
            title = text("", 15, ACCENT, true).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, 0, 0, context.dp(5))
            }
            row {
                time = text("", 37, INK, true, 0, 49, 1f).apply {
                    letterSpacing = -0.025f
                    fit(24, 37)
                }
                switch = toggle(false, "") { }
            }
            gap(1)
            dates = text("", 15, SECONDARY)
            gap(13)
            row {
                symbol = icon(R.drawable.ic_math, SOFT, 16)
                gap(6)
                tasks = text("", 13, SOFT)
                gap(11)
                put(View(context).apply { setBackgroundColor(LINE) }, 1, 14)
                gap(11)
                icon(R.drawable.ic_note, SOFT, 16)
                gap(6)
                sound = text("", 13, SOFT, w = 0, weight = 1f).apply {
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }
                check = icon(R.drawable.ic_sun, ACCENT, 17).apply {
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
                    contentDescription = "Проверка пробуждения включена"
                }
            }
            wait = text("", 14, ACCENT, true).apply { setPadding(0, context.dp(8), 0, 0) }
            tap(radius = 23) { data?.let(host::edit) }
            setOnLongClickListener {
                data?.let { host.alarmMenu(it) }
                true
            }
        }
        gap(12)
    }

    fun bind(alarm: Alarm, later: Deferred?) {
        if (alarm == data && later == deferred) {
            if (switch.isChecked != alarm.enabled) syncSwitch(alarm)
            tick(System.currentTimeMillis())
            return
        }
        data = alarm
        deferred = later
        lastChangeMinute = -1L
        lastDateMinute = -1L
        val enabled = alarm.enabled
        title.visibility = if (alarm.title.isNotBlank()) View.VISIBLE else View.GONE
        title.label(alarm.title)
        title.setTextColor(if (enabled) ACCENT else SOFT)
        time.label(clockText(alarm.minute))
        time.setTextColor(if (enabled || later != null) INK else SOFT)
        syncSwitch(alarm)
        dates.setTextColor(if (enabled) SECONDARY else DIM)
        if (!enabled) dates.label(alarm.date?.fullDate() ?: dayText(alarm.days))
        symbol.setImageResource(alarm.symbol())
        tasks.label(taskText(alarm.count))
        sound.label(alarm.soundName)
        check.visibility = if (alarm.checkMinutes > 0) View.VISIBLE else View.GONE
        if (alarm.checkMinutes > 0) {
            check.contentDescription = if (alarm.mathCheck) "Проверка пробуждения с примером"
                else "Проверка пробуждения включена"
        }
        wait.visibility = if (later != null) View.VISIBLE else View.GONE
        tick(System.currentTimeMillis())
    }

    private fun syncSwitch(alarm: Alarm) {
        switch.setOnCheckedChangeListener(null)
        switch.isChecked = alarm.enabled
        switch.contentDescription = "${alarm.caption}, ${clockText(alarm.minute)}"
        switch.setOnCheckedChangeListener { _, on ->
            val book = host.loadBook()
            if (book.current != null || book.alarms.none { it == alarm }) host.render()
            else if (on) host.activate(alarm)
            else {
                host.storeBook(
                    if (alarm.quickMinutes > 0) book.delete(alarm.id)
                        else book.save(alarm.copy(at = 0, resumeOn = null)),
                )
                host.render()
            }
        }
    }

    fun tick(now: Long) {
        val alarm = data ?: return
        if (alarm.quickMinutes > 0 && alarm.enabled)
            dates.label("Через " + countdown(alarm.at - now))
        else if (alarm.enabled && lastDateMinute != now / MINUTE) {
            lastDateMinute = now / MINUTE
            dates.label(
                when {
                    alarm.days == 0 -> dayName(alarm.at, now)
                    alarm.resumeOn != null && alarm.paused(localTime(now).toLocalDate()) ->
                        "Пауза  ·  звонок " + localTime(alarm.at).toLocalDate().fullDate()
                    else -> dayText(alarm.days)
                },
            )
        }
        deferred?.let { wait.label(host.getString(R.string.deferred, countdown(it.at - now))) }
        if (deferred == null && alarm.exceptions.isNotEmpty() && lastChangeMinute != now / MINUTE) {
            lastChangeMinute = now / MINUTE
            val changes = alarm.upcomingExceptions(localTime(now))
            val first = changes.entries.firstOrNull()
            wait.visibility = if (first == null) View.GONE else View.VISIBLE
            if (first != null) wait.label(
                changeLabel(first.key, first.value) +
                    if (changes.size == 1) "" else "  ·  ещё ${changes.size - 1}",
            )
        }
    }
}
