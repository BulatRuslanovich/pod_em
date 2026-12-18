package dev.risemath.domain

import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

val shortDays = listOf("Пн", "Вт", "Ср", "Чт", "Пт", "Сб", "Вс")

private val ru = Locale.forLanguageTag("ru")
private val shortStamp = DateTimeFormatter.ofPattern("d MMM", ru)
private val fullStamp = DateTimeFormatter.ofPattern("d MMMM", ru)
private val longStamp = DateTimeFormatter.ofPattern("d MMMM yyyy", ru)
private val weekStamp = DateTimeFormatter.ofPattern("EEEE, d MMMM", ru)

fun LocalDate.shortDate() = format(shortStamp).removeSuffix(".")

fun LocalDate.fullDate(today: LocalDate = LocalDate.now()) =
    format(if (year == today.year) fullStamp else longStamp)

fun LocalDate.weekTitle() = format(weekStamp).replaceFirstChar { it.titlecase(ru) }

// Alarm rows, time wheels and timers share the same fixed-width digits.
private val digits = Array(60) { it.toString().padStart(2, '0') }

fun twoDigits(n: Int) = digits.getOrNull(n) ?: n.toString().padStart(2, '0')

fun clockText(minute: Int) = twoDigits(minute / 60) + ":" + twoDigits(minute % 60)

fun countdown(ms: Long): String {
    val seconds = if (ms <= 0L) 0L else (ms - 1) / 1000 + 1
    return (seconds / 60).toString() + ":" + twoDigits((seconds % 60).toInt())
}

fun dayText(days: Int) = when (days) {
    0 -> "Один раз"
    EVERY_DAY -> "Каждый день"
    WEEKDAYS -> "По будням"
    WEEKEND -> "По выходным"
    else -> shortDays.filterIndexed { i, _ -> days and (1 shl i) != 0 }.joinToString(", ")
}

fun durationText(millis: Long): String {
    val total = (millis.coerceAtLeast(1) + MINUTE - 1) / MINUTE
    val days = total / 1440
    val hours = (total / 60) % 24
    val minutes = total % 60
    return listOfNotNull(
        if (days > 0) "$days д" else null,
        if (hours > 0) "$hours ч" else null,
        if (minutes > 0 && days == 0L) "$minutes мин" else null,
    ).joinToString(" ")
}

fun taskText(n: Int) = when (n) {
    1 -> "1 задание"
    2, 3, 4 -> "$n задания"
    else -> "$n заданий"
}

fun audioTime(seconds: Int): String {
    val n = seconds.coerceAtLeast(0)
    return (n / 60).toString() + ":" + twoDigits(n % 60)
}
