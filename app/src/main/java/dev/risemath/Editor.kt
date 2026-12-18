package dev.risemath

import android.app.AlertDialog
import android.app.TimePickerDialog
import android.text.InputFilter
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView

private fun MainActivity.pickTime() {
    dialog(
        TimePickerDialog(
            this,
            { _, h, m ->
                draft = draft.copy(minute = h * 60 + m)
                render()
            },
            draft.minute / 60,
            draft.minute % 60,
            true,
        ),
    )
}

private fun MainActivity.rename(changed: () -> Unit) {
    val input = EditText(this).apply {
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        maxLines = 1
        filters = arrayOf(InputFilter.LengthFilter(48))
        hint = "Например, на учёбу"
        setText(draft.title)
        setSelection(text.length)
    }
    val container = Stack(this).apply {
        pads(22, 8)
        put(input, FILL, 54)
    }
    val d = AlertDialog.Builder(this).setTitle("Название").setView(container)
        .setNegativeButton("Отмена", null)
        .setPositiveButton("Готово") { _, _ ->
            draft = draft.copy(title = input.text.toString().trim())
            changed()
        }.create()
    d.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
    dialog(d)
    input.requestFocus()
}

private fun MainActivity.timeControl(box: Stack, original: Alarm?) = with(box) {
    val frame = put(FrameLayout(context), FILL, 156)
    val wheel = Stack(context, true).apply {
        gravity = Gravity.CENTER
        put(
            TimeWheel(
                context,
                24,
                draft.minute / 60,
                { hour ->
                    draft = draft.copy(minute = hour * 60 + draft.minute % 60)
                    tick?.invoke(System.currentTimeMillis())
                },
                ::pickTime,
            ),
            91,
            FILL,
        )
        text(":", 38, ACCENT, true, 21, 65, center = true)
        put(
            TimeWheel(
                context,
                60,
                draft.minute % 60,
                { minute ->
                    draft = draft.copy(minute = draft.minute / 60 * 60 + minute)
                    tick?.invoke(System.currentTimeMillis())
                },
                ::pickTime,
            ),
            91,
            FILL,
        )
    }
    frame.addView(
        Stack(context).apply { round(CARD, 20) },
        FrameLayout.LayoutParams(FILL, dp(64), Gravity.CENTER),
    )
    frame.addView(wheel, FrameLayout.LayoutParams(FILL, FILL))
    frame.addView(
        Stack(context).apply {
            iconButton(R.drawable.ic_pen, "Ввести время", SECONDARY, size = 19) { pickTime() }
        },
        FrameLayout.LayoutParams(dp(46), dp(46), Gravity.CENTER_VERTICAL or Gravity.END),
    )
    val subtitle = text("", 14, ACCENT, h = 30, center = true).apply { fit(11, 14) }
    var lastMinute = -1L
    var lastSelection: Alarm? = null
    tick = { now ->
        if (now / MINUTE != lastMinute || lastSelection != draft) {
            lastSelection = draft
            lastMinute = now / MINUTE
            val result = draft.edited(original, localTime(now))
            subtitle.setTextColor(if (result.enabled) ACCENT else ERROR)
            val date = if (result.enabled && result.exceptions.isNotEmpty()) localTime(result.at).toLocalDate() else null
            val slot = date?.let { result.exceptions[it] }
            subtitle.label(
                when {
                    !result.enabled -> "Выбери другое время или дату"
                    slot != null && slot >= 0 -> dayName(result.at, now) + " в " + clockText(slot) + "  ·  разовый перенос"
                    else -> distanceText(result.at, now)
                },
            )
        }
    }
}

private fun MainActivity.chooseDays(refresh: () -> Unit) {
    options(
        "Повторять",
        listOf(EVERY_DAY, WEEKDAYS, WEEKEND, 0).map { days ->
            dayText(days) to {
                draft = draft.withDays(days)
                refresh()
            }
        },
    )
}

private fun MainActivity.chooseInterval(check: Boolean, changed: () -> Unit) {
    val choices = if (check) listOf(0, 1, 3, 5, 10) else listOf(0, 5, 10, 15)
    options(
        if (check) "Проверка пробуждения" else "Отложить один раз",
        choices.map { n ->
            (if (n == 0) "Выключено" else if (check) "Через $n мин" else "На $n мин") to {
                draft = if (check) draft.copy(checkMinutes = n, mathCheck = n > 0 && draft.mathCheck)
                    else draft.copy(snooze = n)
                changed()
            }
        },
    )
}

fun MainActivity.showEditor(book: Book) {
    val existing = book.alarms.find { it.id == draft.id }
    val more: (Stack.() -> Unit)? = if (existing != null) ({
        iconButton(R.drawable.ic_dots, "Скопировать или удалить", bg = CARD) { alarmMenu(existing) }
    }) else null
    screen(
        header = bar(if (existing == null) "Новый будильник" else "Будильник", more),
        footer = {
            iconButton(R.drawable.ic_play, "Пробный звонок", SECONDARY, INSET, 23, 56) { activate(draft, true) }
            gap(10)
            button(
                if (existing?.enabled == false) "Сохранить и включить" else "Сохранить",
                R.drawable.ic_check,
                w = 0,
                weight = 1f,
            ) { activate(draft) }
        },
    ) {
        timeControl(this, existing)
        gap(13)
        card {
            val buttons = mutableListOf<TextView>()
            lateinit var days: TextView
            lateinit var calendarLabel: TextView
            lateinit var calendarValue: TextView
            lateinit var custom: Stack
            lateinit var reset: TextView

            fun refreshDays() {
                buttons.forEachIndexed { index, day ->
                    day.mark(draft.days and (1 shl index) != 0, index > 4, 22)
                }
                days.label(dayText(draft.days))
                calendarLabel.label(if (draft.days == 0) "Дата" else "Пауза")
                calendarValue.label(
                    when {
                        draft.days == 0 -> draft.date?.fullDate() ?: "Ближайшее время"
                        draft.paused() -> "Звонить с " + draft.resumeOn!!.fullDate()
                        else -> "Без паузы"
                    },
                )
                val count = draft.upcomingExceptions().size
                custom.visibility = if (count > 0) View.VISIBLE else View.GONE
                reset.label("Изменения по датам  ·  $count")
                tick?.invoke(System.currentTimeMillis())
            }

            row(h = 46) {
                text("Повтор", 16, INK, true)
                gap(8)
                days = text(dayText(draft.days), 14, SECONDARY, w = 0, h = 44, weight = 1f).apply {
                    gravity = Gravity.END or Gravity.CENTER_VERTICAL
                    fit(11, 14)
                }
                gap(5)
                icon(R.drawable.ic_next, SECONDARY, 16)
                tap("Выбрать дни повтора") { chooseDays(::refreshDays) }
            }
            row {
                for (i in 0..6) {
                    if (i > 0) gap(4)
                    val bit = 1 shl i
                    val selected = draft.days and bit != 0
                    buttons += choice(shortDays[i], selected, 42) {
                        draft = draft.withDays(draft.days xor bit)
                        refreshDays()
                    }.apply {
                        round(if (selected) SECONDARY else INSET, 22)
                        if (!selected && i > 4) setTextColor(ACCENT)
                    }
                }
            }
            gap(9)
            line()
            row(h = 48) {
                icon(R.drawable.ic_calendar, SECONDARY, 19)
                gap(9)
                calendarLabel = text("", 15, INK, true)
                gap(8)
                calendarValue = text("", 14, SECONDARY, w = 0, h = 44, weight = 1f).apply {
                    gravity = Gravity.END or Gravity.CENTER_VERTICAL
                    fit(10, 14)
                }
                gap(5)
                icon(R.drawable.ic_next, SECONDARY, 16)
                tap {
                    if (draft.days == 0) chooseDate(::refreshDays)
                    else choosePause(draft.edited(existing)) {
                        draft = draft.copy(resumeOn = it)
                        refreshDays()
                    }
                }
            }
            custom = column {
                line()
                row(h = 48) {
                    icon(R.drawable.ic_clock, ACCENT, 19)
                    gap(9)
                    reset = text("", 15, ACCENT, true, 0, 44, 1f).apply { fit(11, 15) }
                    icon(R.drawable.ic_next, SECONDARY, 16)
                    tap {
                        val entries = draft.upcomingExceptions()
                        if (entries.isEmpty()) refreshDays() else {
                            options(
                                "Вернуть обычное время",
                                entries.map { (day, slot) ->
                                    changeLabel(day, slot) to {
                                        draft = draft.copy(exceptions = draft.exceptions - day)
                                        refreshDays()
                                    }
                                },
                            )
                        }
                    }
                }
            }
            refreshDays()
        }
        gap(14)
        card {
            val start = if (draft.startSecond > 0) "  ·  с ${audioTime(draft.startSecond)}" else ""
            option(R.drawable.ic_note, "Мелодия", "${draft.soundName}  ·  ${draft.volume}%$start", ACCENT) { go(Page.SOUND) }
            line(49)
            val tasks = if (draft.kinds.size == 1) draft.kinds.first().title else "Микс"
            option(draft.symbol(), "Задания", "$tasks  ·  ${taskText(draft.count)}") { go(Page.TASKS) }
            line(49)
            lateinit var name: OptionViews
            name = option(R.drawable.ic_pen, "Название", draft.title.ifBlank { "Без названия" }) {
                rename { name.info?.label(draft.title.ifBlank { "Без названия" }) }
            }
        }
        gap(14)
        lateinit var description: TextView
        lateinit var mode: Stack
        lateinit var math: OptionViews

        fun refreshCheck() {
            val visible = if (draft.checkMinutes > 0) View.VISIBLE else View.GONE
            mode.visibility = visible
            math.check(draft.mathCheck)
            description.visibility = visible
            description.label(
                if (draft.mathCheck)
                    "Когда придёт уведомление, открой приложение и реши один пример за минуту. Иначе будильник зазвонит снова."
                    else "Нажми «Я встал» в течение минуты после уведомления. Иначе будильник зазвонит снова.",
            )
        }

        card {
            lateinit var check: OptionViews
            lateinit var later: OptionViews

            fun checkText() = if (draft.checkMinutes == 0) "Выключена" else "Через ${draft.checkMinutes} мин после решения"
            fun laterText() = if (draft.snooze == 0) "Нельзя" else "Один раз на ${draft.snooze} мин"

            check = option(R.drawable.ic_sun, "Проверка пробуждения", checkText(), ACCENT) {
                chooseInterval(true) {
                    check.info?.label(checkText())
                    refreshCheck()
                }
            }
            mode = column {
                line(49)
                math = option(
                    R.drawable.ic_math,
                    "Пример вместо кнопки",
                    "Один пример  ·  ${levels[draft.level]}",
                    toggle = draft.mathCheck,
                ) {
                    draft = draft.copy(mathCheck = !draft.mathCheck)
                    refreshCheck()
                }
            }
            line(49)
            later = option(R.drawable.ic_snooze, "Отложить", laterText()) {
                chooseInterval(false) { later.info?.label(laterText()) }
            }
        }
        description = text("", 14, SOFT).apply { setPadding(0, context.dp(10), 0, 0) }
        refreshCheck()
        gap(14)
        val pending = book.scheduledTrial
        card {
            option(
                R.drawable.ic_shield,
                "Проверка без звука",
                "Мелодия, системная громкость и разрешения",
            ) { go(Page.SOUND_REVIEW) }
        }
        gap(10)
        button(
            if (pending == null) "Проверить через минуту" else "Отменить проверку",
            if (pending == null) R.drawable.ic_timer else R.drawable.ic_stop,
            TINT,
            SECONDARY,
            52,
        ) { lockScreenTrial(draft) }
        gap(9)
        text(
            if (pending == null) "Заблокируй экран после запуска. Для пробы прямо сейчас нажми ▶ внизу."
                else "Проверка уже запланирована. Закрой экран, чтобы проверить звонок при блокировке.",
            13,
            DIM,
            center = true,
        )
        if (existing != null) {
            text("Удалить будильник", 16, ERROR, h = 52, center = true).tap {
                confirm(
                    "Удалить будильник?",
                    "${existing.caption}  ·  ${clockText(existing.minute)}",
                    "Удалить",
                ) {
                    storeBook(loadBook().delete(existing.id))
                    closeEditor()
                }
            }
        }
    }
}

private val examples = listOf("7 + 5", "42 ÷ 6", "(6 + 4) × 3", "(? + 5) × 4 = 32")
private val levels = listOf("Легко", "Средне", "Сложно", "Эксперт")

fun MainActivity.showTasks() {
    screen(
        header = bar("Задания"),
        footer = {
            iconButton(R.drawable.ic_play, "Пробный звонок", SECONDARY, INSET, 23, 56) { activate(draft, true) }
            gap(10)
            button("Готово", R.drawable.ic_check, w = 0, weight = 1f) { back() }
        },
    ) {
        gap(8)
        button("Попробовать без звука", R.drawable.ic_silent, TINT, SECONDARY, 52) {
            startPractice()
        }
        gap(14)
        text("Выбери одно или несколько заданий. В серии они будут чередоваться.", 15, SOFT)
        gap(16)
        val choices = mutableMapOf<Kind, OptionViews>()
        val buttons = mutableListOf<TextView>()
        lateinit var count: TextView
        lateinit var plus: ImageView
        lateinit var minus: ImageView

        fun hint(kind: Kind) = when (kind) {
            Kind.MATH -> examples[draft.level]
            Kind.MEMORY -> "Запомни рисунок  ·  ${draft.level + 3}/9"
            Kind.WORDS -> "Собери фразу из слов"
            Kind.SUM -> if (draft.level < 2) "Набери сумму из двух чисел" else "Набери сумму из трёх чисел"
            Kind.COMPARE -> listOf(
                "7 + 4  ?  12",
                "31 − 8  ?  10 + 13",
                "6 × 7  ?  45 − 2",
                "(5 + 6) × 3  ?  5 × 7 − 3",
            )[draft.level]
            Kind.SERIES -> listOf(
                "3, 6, 9, 12, ?",
                "34, 29, ?, 19, 14",
                "2, 6, ?, 54, 162",
                "3, 5, 9, 15, ?, 33",
            )[draft.level]
            Kind.ORDER -> when (draft.level) {
                0 -> "Числа от 1 до 6 по порядку"
                1 -> "Числа от 1 до 9 по порядку"
                2 -> "9 чисел по возрастанию"
                else -> "9 чисел по убыванию"
            }
        }

        fun refreshTasks() {
            choices.forEach { (kind, row) ->
                row.check(draft.missions and kind.bit != 0)
                row.info?.label(hint(kind))
            }
            buttons.forEachIndexed { index, button -> button.mark(index == draft.level) }
            count.label(taskText(draft.count))
            minus.setColorFilter(if (draft.count > Integer.bitCount(draft.missions)) SECONDARY else DIM)
            plus.setColorFilter(if (draft.count < 10) SECONDARY else DIM)
        }

        card {
            for (kind in Kind.values()) {
                if (kind != Kind.MATH) line(48)
                choices[kind] = option(
                    draft.copy(missions = kind.bit).symbol(),
                    kind.title,
                    hint(kind),
                    toggle = kind in draft.kinds,
                ) {
                    val mask = draft.missions xor kind.bit
                    if (mask == 0) toast("Оставь хотя бы одно задание")
                    else draft = draft.copy(missions = mask, count = maxOf(draft.count, Integer.bitCount(mask)))
                    refreshTasks()
                }
            }
        }
        title("Сложность")
        row {
            levels.forEachIndexed { index, label ->
                if (index > 0) gap(5)
                buttons += choice(label, draft.level == index) {
                    draft = draft.copy(level = index)
                    refreshTasks()
                }
            }
        }
        title("Длина серии")
        card {
            row(h = 68) {
                minus = iconButton(R.drawable.ic_minus, "Меньше заданий", SECONDARY, INSET) {
                    if (draft.count > Integer.bitCount(draft.missions)) {
                        draft = draft.copy(count = draft.count - 1)
                        refreshTasks()
                    } else toast("Минимум по одному заданию каждого вида")
                }
                count = text(taskText(draft.count), 19, INK, true, 0, 48, 1f, true)
                count.fit(14, 19)
                plus = iconButton(R.drawable.ic_plus, "Больше заданий", SECONDARY, INSET) {
                    if (draft.count < 10) {
                        draft = draft.copy(count = draft.count + 1)
                        refreshTasks()
                    } else toast("Максимум 10 заданий")
                }
            }
        }
        refreshTasks()
        gap(14)
        text("Сигнал выключится после всей серии. Ошибка не сбросит уже решённые задания.", 14, SOFT)
    }
}
