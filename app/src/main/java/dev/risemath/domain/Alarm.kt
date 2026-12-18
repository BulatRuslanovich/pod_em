package dev.risemath.domain

import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.random.Random

private const val LOCK_TRIAL_TITLE = "Проверка звонка"

fun maxStartSecond(durationMs: Int) = (durationMs.coerceAtLeast(0) / 1000 - 2).coerceAtLeast(0)

data class Alarm(
    val id: Int,
    val minute: Int = 420,
    val days: Int = 0,
    val at: Long = 0,
    val title: String = "",
    val sound: String = "default",
    val soundName: String = "Системная",
    val volume: Int = 100,
    val fade: Int = 0,
    val vibrate: Boolean = true,
    val missions: Int = 1,
    val level: Int = 0,
    val count: Int = 3,
    val checkMinutes: Int = 0,
    val snooze: Int = 0,
    val startSecond: Int = 0,
    val durationMs: Int = 0,
    val quickMinutes: Int = 0,
    val date: LocalDate? = null,
    val resumeOn: LocalDate? = null,
    val exceptions: Map<LocalDate, Int> = emptyMap(),
    val mathCheck: Boolean = false,
) {
    val enabled get() = at > 0
    val kinds get() = Kind.values().filter { missions and it.bit != 0 }
    val caption get() = title.ifBlank { "Будильник" }
    val lockTrial get() = quickMinutes == 1 && title == LOCK_TRIAL_TITLE

    fun enable(now: ZonedDateTime = ZonedDateTime.now()): Alarm {
        if (date != null && days == 0)
            return copy(at = onDate(date, minute, now), resumeOn = null, exceptions = emptyMap())
        val resume = resumeOn?.takeIf { days != 0 && it > now.toLocalDate() }
        val from = resume?.atStartOfDay(now.zone)?.minusNanos(1) ?: now
        val changes = activeExceptions(now.toLocalDate())
        return copy(
            at = nextAlarm(minute, from, days, changes),
            resumeOn = resume,
            date = null,
            exceptions = changes,
        )
    }

    fun trialInOneMinute(newId: Int) = copy(
        id = newId,
        days = 0,
        at = 0,
        title = LOCK_TRIAL_TITLE,
        quickMinutes = 1,
        checkMinutes = 0,
        mathCheck = false,
        snooze = 0,
        date = null,
        resumeOn = null,
        exceptions = emptyMap(),
    )

    fun edited(original: Alarm?, now: ZonedDateTime = ZonedDateTime.now()): Alarm {
        if (quickMinutes > 0) {
            val t = now.plusMinutes(quickMinutes.toLong())
            return copy(
                at = t.toInstant().toEpochMilli(),
                minute = t.hour * 60 + t.minute,
                days = 0,
                date = null,
                resumeOn = null,
                exceptions = emptyMap(),
            )
        }
        if (original != null && original.quickMinutes == 0 && id == original.id && original.minute == minute && original.days == days &&
            original.date == date && original.resumeOn == resumeOn && original.exceptions == exceptions &&
            original.at > now.toInstant().toEpochMilli()) return copy(at = original.at)
        return enable(now)
    }

    fun afterFire(now: Long, zone: ZoneId): Alarm {
        if (days == 0) return copy(at = 0)
        // Do not ring twice on the same calendar date during a fall-back transition.
        val fired = localTime(at, zone).toLocalDate()
        val nextDate = fired.plusDays(1).atStartOfDay(zone)
        // An earlier one-day time must still take precedence over the regular
        // time if the schedule is refreshed before that regular time passes.
        val first = if ((exceptions[fired] ?: minute) < minute) fired else nextDate.toLocalDate()
        return copy(exceptions = activeExceptions(first)).enable(maxOf(localTime(now, zone), nextDate.minusNanos(1)))
    }

    fun task(index: Int, random: Random = Random.Default): Task {
        val selected = kinds
        return generateTask(selected[index % selected.size], level, random)
    }
}
