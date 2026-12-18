package dev.risemath

import dev.risemath.domain.Alarm
import dev.risemath.domain.Book
import dev.risemath.domain.Deferred
import dev.risemath.domain.EVERY_DAY
import dev.risemath.domain.SKIP_DATE
import dev.risemath.domain.localTime
import dev.risemath.domain.week
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.random.Random

// Compare the fast calendar view with the real advancement used by FIRE.
// Include transitions right at the end of day seven and half-hour changes.
fun checkCalendarWindows() {
    val epoch = Instant.parse("2026-01-01T00:00:00Z")
    val zones = ZoneId.getAvailableZoneIds().sorted()
    val random = Random(53)
    var windows = 0

    fun replay(now: ZonedDateTime, alarm: Alarm) {
        val today = now.toLocalDate()
        val end = today.plusDays(7).atStartOfDay(now.zone).toInstant().toEpochMilli()
        val current = now.toInstant().toEpochMilli()
        val book = Book().save(alarm)
        val week = book.week(now)
        val expected = mutableListOf<Long>()
        var candidate = alarm
        while (candidate.enabled && candidate.at < end) {
            if (candidate.at >= current) expected.add(candidate.at)
            candidate = candidate.afterFire(maxOf(current - 1, candidate.at), now.zone)
            check(expected.size <= 7)
        }
        check(week.flatMap { it.events }.map { it.at } == expected) { "Calendar diverged at $now" }
        for (day in week) for (event in day.events + day.skipped) {
            check(localTime(event.at, now.zone).toLocalDate() == day.day)
            check(event.at in current until end)
        }
        windows++
    }

    for (name in zones) {
        val zone = ZoneId.of(name)
        val anchor = (zone.rules.nextTransition(epoch)?.instant ?: epoch).atZone(zone)
        for (now in listOf(
            anchor.minusDays(7).plusMinutes(30),
            anchor.minusDays(3),
            anchor.minusMinutes(1),
            anchor,
            anchor.plusMinutes(1),
        )) {
            for (minute in intArrayOf(0, 130, 1439, random.nextInt(1440))) {
                val clock = Alarm(1, minute = minute, days = EVERY_DAY)
                val changes = mapOf(
                    now.toLocalDate().plusDays(1) to SKIP_DATE,
                    now.toLocalDate().plusDays(2) to random.nextInt(1440),
                )
                replay(now, clock.copy(exceptions = changes).enable(now.minusHours(30)))
            }
        }
    }
    // A precise timer keeps sub-minute resolution even across a repeated hour.
    val fall = ZonedDateTime.parse("2026-10-25T02:58:43+02:00[Europe/Berlin]")
    replay(fall, Alarm(1, quickMinutes = 4).edited(null, fall))
    val sample = Book(
        listOf(Alarm(1), Alarm(2, at = 30), Alarm(3, at = 30), Alarm(4, at = 60)),
        deferred = listOf(Deferred(Alarm(5), 10)),
    )
    check(sample.nearestAlarm?.id == 2 && sample.nextRing == 10L)
    check(Book().nearestAlarm == null && Book().nextRing == null)
    println("OK — $windows calendar windows across ${zones.size} time zones")
}
