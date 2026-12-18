package dev.risemath.domain

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

const val WEEKDAYS = 31
const val WEEKEND = 96
const val EVERY_DAY = 127
const val MINUTE = 60_000L

fun nextAlarm(
    minute: Int,
    now: ZonedDateTime = ZonedDateTime.now(),
    days: Int = 0,
    exceptions: Map<LocalDate, Int> = emptyMap(),
): Long {
    require(minute in 0..1439 && days in 0..EVERY_DAY)
    for (offset in 0L..(14L + exceptions.size * 7L)) {
        val date = now.toLocalDate().plusDays(offset)
        val day = 1 shl (date.dayOfWeek.value - 1)
        if (days != 0 && days and day == 0) continue
        val requested = exceptions[date] ?: minute
        if (requested == SKIP_DATE) continue
        val time = onDate(date, requested, now)
        if (time > 0) return time
    }
    error("Нет подходящей даты")
}

fun localTime(at: Long, zone: ZoneId = ZoneId.systemDefault()): ZonedDateTime =
    Instant.ofEpochMilli(at).atZone(zone)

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
