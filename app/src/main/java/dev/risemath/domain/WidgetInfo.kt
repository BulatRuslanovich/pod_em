package dev.risemath.domain

import java.time.ZoneId

data class WidgetInfo(val label: String, val time: String, val detail: String, val active: Boolean)

fun Book.widgetInfo(zone: ZoneId = ZoneId.systemDefault()): WidgetInfo {
    val ringing = current?.takeUnless { it.test }
    if (ringing != null) {
        val slot = localTime(ringing.alarm.at, zone)
        val minute = if (ringing.alarm.at > 0) slot.hour * 60 + slot.minute else ringing.alarm.minute
        return WidgetInfo(
            if (ringing.deferred) "Повторный звонок" else "Идёт звонок",
            clockText(minute),
            "Открыть задания",
            true,
        )
    }
    val alarm = nearestAlarm
    val snooze = deferred.minByOrNull { it.at }
    val check = checks.minByOrNull { it.starts }
    val first = listOfNotNull(alarm?.at, snooze?.at, check?.starts).minOrNull()
        ?: return WidgetInfo("Подъём", "— : —", "Нет будильников", false)
    val date = localTime(first, zone)
    val day = shortDays[date.dayOfWeek.value - 1]
    val label = when (first) {
        snooze?.at -> "Отложено"
        check?.starts -> "Проверка"
        else -> "Ближайший звонок"
    }
    return WidgetInfo(
        label,
        clockText(date.hour * 60 + date.minute),
        "$day, ${date.toLocalDate().shortDate()}",
        true,
    )
}
