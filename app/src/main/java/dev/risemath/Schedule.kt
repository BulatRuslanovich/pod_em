package dev.risemath

import java.time.LocalDate
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

private val ru = Locale.forLanguageTag("ru")
private val shortStamp = DateTimeFormatter.ofPattern("d MMM", ru)
private val fullStamp = DateTimeFormatter.ofPattern("d MMMM", ru)
private val longStamp = DateTimeFormatter.ofPattern("d MMMM yyyy", ru)
private val weekStamp = DateTimeFormatter.ofPattern("EEEE, d MMMM", ru)

fun LocalDate.shortDate() = format(shortStamp).removeSuffix(".")

fun LocalDate.fullDate(today: LocalDate = LocalDate.now()) =
    format(if (year == today.year) fullStamp else longStamp)

fun LocalDate.weekTitle() = format(weekStamp).replaceFirstChar { it.titlecase(ru) }

// Resolve the local time on the requested calendar date. A fall-back day may
// still have a second occurrence. Never silently move a dated alarm to tomorrow.
fun onDate(date: LocalDate, minute: Int, now: ZonedDateTime): Long {
    require(minute in 0..1439)
    val time = date.atStartOfDay().plusMinutes(minute.toLong()).atZone(now.zone)
    if (time.toLocalDate() != date) return 0L
    val candidate = if (time > now) time else time.withLaterOffsetAtOverlap()
    return if (candidate > now) candidate.toInstant().toEpochMilli() else 0L
}

fun Alarm.paused(today: LocalDate = LocalDate.now()) =
    days != 0 && resumeOn?.isAfter(today) == true

const val SKIP_DATE = -1

fun Alarm.repeatsOn(day: LocalDate) = days and (1 shl (day.dayOfWeek.value - 1)) != 0

fun Alarm.activeExceptions(today: LocalDate): Map<LocalDate, Int> {
    if (days == 0 || exceptions.isEmpty()) return emptyMap()
    return exceptions.filter { (day, slot) -> day >= today && repeatsOn(day) && slot != minute }
}

fun Alarm.upcomingExceptions(now: ZonedDateTime = ZonedDateTime.now()): Map<LocalDate, Int> {
    if (exceptions.isEmpty()) return emptyMap()
    return activeExceptions(now.toLocalDate()).filter { (day, slot) ->
        day > now.toLocalDate() || onDate(day, if (slot == SKIP_DATE) minute else slot, now) > 0
    }.toSortedMap()
}

fun changeLabel(day: LocalDate, slot: Int) =
    day.shortDate() + "  ·  " + if (slot == SKIP_DATE) "пропуск" else "звонок в " + clockText(slot)

// Only days with a repeating event can be changed. Do not recalculate an
// earlier, unaffected event, especially on a daylight-saving overlap.
fun Alarm.changeDay(day: LocalDate, slot: Int?, now: ZonedDateTime = ZonedDateTime.now()): Alarm? {
    val today = now.toLocalDate()
    if (!enabled || at <= now.toInstant().toEpochMilli() || !repeatsOn(day) || day < today ||
        (resumeOn != null && day < resumeOn)) return null
    val old = exceptions[day] ?: minute
    val new = slot ?: minute
    if (new !in SKIP_DATE..1439) return null
    val before = if (old == SKIP_DATE) 0L else onDate(day, old, now)
    if (old != SKIP_DATE && before < at) return null
    val after = if (new == SKIP_DATE) 0L else onDate(day, new, now)
    if (new != SKIP_DATE && after == 0L) return null
    val current = activeExceptions(today)
    val changed = if (new == minute) current - day else current + (day to new)
    val first = when {
        before == at && new == SKIP_DATE -> nextAlarm(
            minute,
            day.plusDays(1).atStartOfDay(now.zone).minusNanos(1),
            days,
            changed,
        )
        before == at -> after
        after > 0L -> minOf(at, after)
        else -> at
    }
    return copy(at = first, exceptions = changed)
}

fun Alarm.pauseUntil(firstDay: LocalDate, now: ZonedDateTime = ZonedDateTime.now()): Alarm {
    require(days != 0)
    return copy(resumeOn = firstDay, date = null).enable(now)
}

fun Alarm.skipNext(now: ZonedDateTime = ZonedDateTime.now()): Alarm {
    require(enabled && days != 0)
    return pauseUntil(localTime(at, now.zone).toLocalDate().plusDays(1), now)
}

fun Alarm.withDays(mask: Int) = copy(
    days = mask,
    date = if (mask == 0) date else null,
    resumeOn = if (mask == 0) null else resumeOn,
    exceptions = if (mask == 0) emptyMap() else exceptions,
)

fun Alarm.forDate(day: LocalDate?) = copy(
    days = 0,
    date = day,
    resumeOn = null,
    quickMinutes = 0,
    exceptions = emptyMap(),
)

fun Book.newAlarm(): Alarm {
    val source = alarms.firstOrNull { it.id == templateId && it.quickMinutes == 0 } ?: return Alarm(nextId)
    return source.copy(
        id = nextId,
        at = 0,
        title = "",
        days = 0,
        date = null,
        resumeOn = null,
        exceptions = emptyMap(),
    )
}

fun Book.newOn(day: LocalDate, now: ZonedDateTime): Alarm? {
    if (day < now.toLocalDate()) return null
    val draft = newAlarm().forDate(day)
    if (draft.enable(now).enabled) return draft
    // Pick a convenient future five-minute mark when today's default has passed.
    val next = (now.hour * 60 + now.minute) / 5 * 5 + 5
    val slot = next.coerceAtMost(1439)
    return draft.copy(minute = slot).takeIf { it.enable(now).enabled }
}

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
