package dev.risemath.ui

import android.app.DatePickerDialog
import dev.risemath.MainActivity
import dev.risemath.Page
import dev.risemath.data.loadBook
import dev.risemath.domain.Alarm
import dev.risemath.domain.EventType
import dev.risemath.domain.Occurrence
import dev.risemath.domain.SKIP_DATE
import dev.risemath.domain.changeDay
import dev.risemath.domain.clockText
import dev.risemath.domain.forDate
import dev.risemath.domain.fullDate
import dev.risemath.domain.localTime
import dev.risemath.domain.onDate
import dev.risemath.domain.paused
import dev.risemath.storeBook
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

private fun MainActivity.pickDate(initial: LocalDate?, minimum: LocalDate, chosen: (LocalDate) -> Unit) {
    val first = maxOf(initial ?: minimum, minimum)
    val d = DatePickerDialog(
        this,
        { _, y, m, day ->
            val date = LocalDate.of(y, m + 1, day)
            if (date >= minimum) chosen(date)
        },
        first.year,
        first.monthValue - 1,
        first.dayOfMonth,
    )
    d.datePicker.minDate = minimum.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
    dialog(d)
}

fun MainActivity.chooseDate(refresh: () -> Unit) {
    fun applyDate(date: LocalDate?) {
        draft = draft.forDate(date)
        refresh()
    }

    val today = LocalDate.now()
    options(
        "Когда позвонить",
        listOf(
            "Ближайшее время" to { applyDate(null) },
            "Сегодня" to { applyDate(today) },
            "Завтра" to { applyDate(today.plusDays(1)) },
            "Выбрать дату" to { pickDate(draft.date, today, ::applyDate) },
        ),
    )
}

fun MainActivity.choosePause(alarm: Alarm, changed: (LocalDate?) -> Unit) {
    val now = ZonedDateTime.now()
    val first = if (alarm.enabled && alarm.at > now.toInstant().toEpochMilli()) alarm else alarm.enable(now)
    val next = localTime(first.at, now.zone).toLocalDate()
    val items = mutableListOf<Pair<String, () -> Unit>>()
    if (alarm.paused(now.toLocalDate())) items += "Снять паузу" to { changed(null) }
    items += "Пропустить ${next.fullDate()}" to { changed(next.plusDays(1)) }
    items += "Возобновить с даты…" to { chooseResumeDate(first, changed) }
    options("Пауза в расписании", items)
}

fun MainActivity.chooseResumeDate(alarm: Alarm, changed: (LocalDate?) -> Unit) {
    val tomorrow = LocalDate.now().plusDays(1)
    val first = alarm.resumeOn?.takeIf { it >= tomorrow } ?: localTime(alarm.at).toLocalDate().plusDays(1)
    pickDate(first, tomorrow) { changed(it) }
}

fun MainActivity.changePause(original: Alarm, resume: LocalDate?) {
    val book = loadBook()
    if (original !in book.alarms || book.current != null) return render()
    if (page == Page.EDIT) {
        if (draft.days == 0) return toast("Сначала выбери дни недели")
        draft = draft.copy(resumeOn = resume)
        render()
        return
    }
    val updated = original.copy(resumeOn = resume).enable()
    if (storeBook(book.save(updated))) {
        render()
        toast("Следующий звонок  ·  " + distanceText(updated.at))
    } else {
        storeBook(book, force = true)
        toast("Не удалось изменить расписание. Проверь разрешения")
    }
}

fun MainActivity.selectTemplate() {
    val book = loadBook()
    val saved = book.alarms.filter { it.quickMinutes == 0 }.sortedBy { it.minute }
    if (saved.isEmpty()) return toast("Сначала сохрани будильник, который станет шаблоном")
    choiceSheet(
        "Шаблон новых будильников",
        saved.size + 1,
        { index ->
            if (index == 0) "Стандартные настройки" else {
                val alarm = saved[index - 1]
                clockText(alarm.minute) + "   " + alarm.title.ifBlank { alarm.soundName }.take(22)
            }
        },
    ) { index ->
        val id = saved.getOrNull(index - 1)?.id
        val current = loadBook()
        if (id == null || current.alarms.any { it.id == id })
            storeBook(current.copy(templateId = id))
        render()
    }
}

// A one-day change belongs to the repeating alarm. It never creates a second
// independent alarm the user would have to find and cancel.
fun MainActivity.occurrenceMenu(item: Occurrence) {
    val alarm = item.alarm
    val date = localTime(item.at).toLocalDate()
    val wasSkipped = item.type == EventType.SKIPPED

    fun change(value: Int?) {
        val book = loadBook()
        if (alarm !in book.alarms || book.current != null) return render()
        val updated = alarm.changeDay(date, value)
        if (updated == null) {
            toast("Это время уже прошло или расписание изменилось")
            return render()
        }
        if (storeBook(book.save(updated))) {
            render()
            toast(
                date.fullDate() + if (value == SKIP_DATE) "  ·  звонок пропущен"
                    else "  ·  " + clockText(value ?: alarm.minute),
            )
        } else {
            storeBook(book, force = true)
            toast("Не удалось изменить расписание. Проверь разрешения")
            render()
        }
    }

    if (wasSkipped) return change(null)
    val actual = alarm.exceptions[date] ?: alarm.minute
    val choices = mutableListOf<Pair<String, () -> Unit>>()
    if (date in alarm.exceptions && onDate(date, alarm.minute, ZonedDateTime.now()) > 0L)
        choices += "Вернуть звонок в ${clockText(alarm.minute)}" to { change(null) }
    choices += "Изменить время на этот день" to {
        dialog(
            android.app.TimePickerDialog(
                this,
                { _, h, m -> change(60 * h + m) },
                actual / 60,
                actual % 60,
                true,
            ),
        )
    }
    choices += "Пропустить только этот день" to { change(SKIP_DATE) }
    choices += "Изменить весь будильник" to {
        val saved = loadBook()
        if (alarm in saved.alarms && saved.current == null) edit(alarm) else render()
    }
    options(date.fullDate() + "   ·   " + clockText(actual), choices)
}
