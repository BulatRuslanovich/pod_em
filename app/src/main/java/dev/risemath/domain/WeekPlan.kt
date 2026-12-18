package dev.risemath.domain

import java.time.LocalDate
import java.time.ZonedDateTime

enum class EventType { NORMAL, QUICK, SNOOZED, CHECK, SKIPPED }

data class Occurrence(val at: Long, val alarm: Alarm, val type: EventType)

data class PlannedDay(
    val day: LocalDate,
    val events: List<Occurrence>,
    val skipped: List<Occurrence> = emptyList(),
)

private val chronological = Comparator<Occurrence> { a, b -> a.at.compareTo(b.at) }

// Keep the exact scheduled occurrence (including seconds, snooze and DST
// overlap), then visit each later local date once. Calendar previews never
// need a full copy of the alarm or an evolving queue for each future day.
fun Book.week(now: ZonedDateTime): List<PlannedDay> {
    val today = now.toLocalDate()
    val from = now.toInstant().toEpochMilli()
    val days = Array(7) { today.plusDays(it.toLong()) }
    val start = LongArray(8) { today.plusDays(it.toLong()).atStartOfDay(now.zone).toInstant().toEpochMilli() }
    val end = start.last()
    val events = Array(7) { mutableListOf<Occurrence>() }
    val skipped = Array(7) { mutableListOf<Occurrence>() }
    val transition = now.zone.rules.nextTransition(java.time.Instant.ofEpochMilli(start.first() - 1))
    // A gap from 23:00 straight to midnight happens exactly at "end"
    // but removes an hour from the seventh date in this window.
    val fixed = transition == null || transition.instant.toEpochMilli() > end
    val before = if (fixed) null else localTime(from - 1, now.zone)

    fun dayOf(at: Long): Int {
        if (at < start[0]) return -1
        for (i in days.indices) if (at < start[i + 1]) return i
        return days.size
    }

    for (alarm in alarms) {
        if (!alarm.enabled) continue
        for ((day, slot) in alarm.exceptions) {
            if (slot != SKIP_DATE || day < today || day > days.last() || !alarm.repeatsOn(day) ||
                alarm.resumeOn?.isAfter(day) == true) continue
            val base = onDate(day, alarm.minute, now)
            if (base > 0) skipped[days.indexOf(day)].add(Occurrence(base, alarm, EventType.SKIPPED))
        }
        if (alarm.at >= end) continue
        val first = dayOf(alarm.at)
        if (alarm.at >= from) {
            events[first].add(
                Occurrence(
                    alarm.at,
                    alarm,
                    if (alarm.quickMinutes > 0) EventType.QUICK else EventType.NORMAL,
                ),
            )
        }
        if (alarm.days == 0) continue
        for (i in first + 1 until days.size) {
            val day = days[i]
            if (!alarm.repeatsOn(day) || alarm.resumeOn?.isAfter(day) == true) continue
            val slot = alarm.exceptions[day] ?: alarm.minute
            if (slot == SKIP_DATE) continue
            // A week with a timezone transition uses exactly the same gap
            // and repeated-time rules as the real scheduling engine.
            val at = if (before == null) start[i] + slot * MINUTE else onDate(day, slot, before)
            if (at > 0L && at >= from && at < start[i + 1])
                events[i].add(Occurrence(at, alarm, EventType.NORMAL))
        }
    }
    for (later in deferred) if (later.at in from until end)
        events[dayOf(later.at)].add(Occurrence(later.at, later.alarm, EventType.SNOOZED))
    for (check in checks) if (check.starts in from until end)
        events[dayOf(check.starts)].add(Occurrence(check.starts, check.alarm, EventType.CHECK))
    return List(7) { i ->
        events[i].sortWith(chronological)
        skipped[i].sortWith(chronological)
        PlannedDay(days[i], events[i], skipped[i])
    }
}
