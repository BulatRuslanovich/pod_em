package dev.risemath

import android.graphics.Outline
import android.media.AudioManager
import android.view.View
import android.view.ViewOutlineProvider
import java.time.ZonedDateTime

fun dayName(at: Long, now: Long): String {
    val date = localTime(at).toLocalDate()
    val today = localTime(now).toLocalDate()
    return when (date) {
        today -> "Сегодня"
        today.plusDays(1) -> "Завтра"
        else -> shortDays[date.dayOfWeek.value - 1] + ", " + date.shortDate() +
            if (date.year == today.year) "" else " " + date.year
    }
}

fun distanceText(at: Long, now: Long = System.currentTimeMillis()) =
    dayName(at, now) + "  ·  через " + durationText(at - now)

fun Alarm.symbol() = when (missions) {
    1 -> R.drawable.ic_math
    2 -> R.drawable.ic_memory
    4 -> R.drawable.ic_words
    8 -> R.drawable.ic_order
    16 -> R.drawable.ic_series
    32 -> R.drawable.ic_sum
    64 -> R.drawable.ic_compare
    else -> R.drawable.ic_spark
}

private fun MainActivity.quickAlarm(book: Book) {
    options(
        "Звонок через…",
        listOf(1, 5, 10, 15, 20, 30, 45, 60, 90).map { mins ->
            val whenAt = ZonedDateTime.now().plusMinutes(mins.toLong())
            val minute = whenAt.hour * 60 + whenAt.minute
            val label = "${durationText(mins * MINUTE)}    ·    ${clockText(minute)}"
            label to {
                val current = loadBook()
                if (current == book) {
                    val source = current.alarms.firstOrNull { it.id == current.templateId }
                        ?: current.alarms.firstOrNull() ?: current.newAlarm()
                    activate(
                        source.copy(
                            id = current.nextId,
                            minute = minute,
                            days = 0,
                            at = 0,
                            title = "Быстрый звонок",
                            date = null,
                            resumeOn = null,
                            exceptions = emptyMap(),
                            quickMinutes = mins,
                            level = 0,
                            count = 1,
                            missions = 1,
                            checkMinutes = 0,
                            mathCheck = false,
                            snooze = 0,
                        ),
                    )
                } else render()
            }
        },
    )
}

fun MainActivity.showHome(initial: Book) {
    var book = initial
    val rows = AlarmList(this, initial)
    var next = book.nearestAlarm
    var target = listOfNotNull(next?.at, book.deferred.minOfOrNull { it.at }).minOrNull()
    val updates = mutableListOf<(Long) -> Unit>()
    val failed = prefs.getString("failed_audio", null)
    val issue = book.alarms.firstOrNull { it.sound == failed }
    var lastMinute = -1L
    lateinit var hero: Stack
    lateinit var symbol: android.widget.ImageView
    lateinit var headline: android.widget.TextView
    lateinit var time: android.widget.TextView
    lateinit var detail: android.widget.TextView
    lateinit var warning: Stack
    lateinit var warningText: android.widget.TextView
    var active: Boolean? = null

    fun updateClock(now: Long) {
        val rapid = next?.takeIf { it.quickMinutes > 0 && it.at == target }
        if (lastMinute == now / MINUTE && rapid == null) return
        lastMinute = now / MINUTE
        val t = localTime(target ?: now)
        time.label(clockText(t.hour * 60 + t.minute))
        detail.label(
            if (rapid != null) "Через " + countdown(rapid.at - now)
            else target?.let { distanceText(it, now) } ?: when {
                book.checks.isNotEmpty() -> "Ожидается проверка"
                book.alarms.isEmpty() -> "Нет будильников"
                else -> "Будильники выключены"
            },
        )
    }

    fun display() {
        val on = target != null
        if (active != on) {
            active = on
            hero.setBackgroundResource(skin.art(on))
            symbol.setImageResource(if (on) R.drawable.ic_alarm else R.drawable.ic_clock)
            headline.label(if (on) "Ближайший звонок" else "Сейчас")
        }
        hero.contentDescription = next?.takeIf { target == it.at }?.let {
            val firing = localTime(it.at)
            "Изменить ближайший будильник, " + clockText(firing.hour * 60 + firing.minute)
        }
        val problem = when {
            audio.getStreamVolume(AudioManager.STREAM_ALARM) == 0 -> "Громкость будильника на нуле"
            on && !canSchedule -> "Нужен доступ к точным сигналам"
            on && !hasNotifications -> "Включи уведомления будильника"
            on && !canPopUp -> "Разреши показ поверх блокировки"
            else -> null
        }
        warning.visibility = if (problem == null) View.GONE else View.VISIBLE
        if (problem != null) warningText.label(problem)
        lastMinute = -1L
        updateClock(System.currentTimeMillis())
    }

    screen(
        items = rows,
        header = {
            icon(R.drawable.sun, ACCENT, 32)
            gap(9)
            text("Подъём", 25, INK, true, 0, 48, 1f).fit(18, 25)
            iconButton(R.drawable.ic_calendar, "План на неделю", bg = CARD) {
                selectedDay = java.time.LocalDate.now()
                go(Page.WEEK)
            }
            gap(7)
            iconButton(R.drawable.ic_timer, "Быстрый будильник", bg = CARD) { quickAlarm(book) }
            gap(9)
            iconButton(R.drawable.ic_sliders, "Настройки", bg = CARD) { go(Page.SETTINGS) }
        },
        footer = {
            button("Добавить будильник", R.drawable.ic_plus, w = FILL) { edit(book.newAlarm()) }
        },
    ) {
        gap(6)
        hero = column {
            clipToOutline = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(v: View, o: Outline) {
                    o.setRoundRect(0, 0, v.width, v.height, context.dp(26).toFloat())
                }
            }
            pads(20, 19)
            row(h = 23) {
                symbol = icon(R.drawable.ic_alarm, 0xffffc79b.toInt(), 17)
                gap(7)
                headline = text("", 14, android.graphics.Color.WHITE, w = 0, h = 23, weight = 1f).apply {
                    setPadding(0, 0, dp(79), 0)
                    fit(11, 14)
                }
            }
            time = text("", 53, android.graphics.Color.WHITE, true, h = 70).apply {
                setPadding(0, 0, dp(84), 0)
                letterSpacing = -0.035f
                fit(30, 53)
            }
            detail = text("", 14, android.graphics.Color.WHITE, h = 26).apply {
                setPadding(0, 0, dp(71), 0)
                fit(10, 14)
            }
            tap(radius = 26) {
                val nearest = next
                if (nearest != null && target == nearest.at) edit(nearest)
                else if (target == null) edit(book.newAlarm())
            }
        }
        for (check in book.checks) {
            gap(12)
            row {
                round(TINT, 18)
                pads(15, 15)
                icon(if (check.task != null) R.drawable.ic_math else R.drawable.ic_sun, ACCENT)
                gap(12)
                text(
                    if (check.task != null) "Пример для проверки" else "Проверка пробуждения",
                    15,
                    INK,
                    true,
                    0,
                    WRAP,
                    1f,
                )
                gap(8)
                val timer = text("", 16, SECONDARY, true)
                updates += { now -> timer.label(countdown(check.starts - now)) }
            }
        }
        warning = column {
            gap(12)
            row {
                round(WARM, 17)
                pads(14, 14)
                icon(R.drawable.ic_bell, ACCENT, 20)
                gap(10)
                warningText = text("", 14, ACCENT, false, 0, WRAP, 1f)
                icon(R.drawable.ic_next, ACCENT, 16)
                tap { go(Page.SETTINGS) }
            }
        }
        if (issue != null) {
            gap(12)
            row {
                round(WARM, 17)
                pads(14, 14)
                icon(R.drawable.ic_note, ACCENT, 20)
                gap(10)
                text(
                    "Не удалось открыть «${issue.soundName}». Выбери мелодию заново",
                    14,
                    ACCENT,
                    false,
                    0,
                    WRAP,
                    1f,
                )
                icon(R.drawable.ic_next, ACCENT, 16)
                tap { edit(issue) }
            }
        }
        gap(23)
        row {
            text(if (book.alarms.isEmpty()) "Быстрый старт" else "Будильники", 20, INK, true)
            gap(10)
            if (book.alarms.isNotEmpty())
                text(book.alarms.size.toString(), 13, SECONDARY, true, 28, 26, center = true).round(TINT, 13)
        }
        gap(13)
        if (book.alarms.isEmpty()) {
            card {
                option(R.drawable.ic_sun, "По будням", "07:00  ·  Пн – Пт", ACCENT) {
                    edit(book.newAlarm().copy(minute = 420, days = WEEKDAYS))
                }
                line(48)
                option(R.drawable.ic_snooze, "По выходным", "09:00  ·  Сб, Вс") {
                    edit(book.newAlarm().copy(minute = 540, days = WEEKEND))
                }
            }
            gap(12)
            text("Выбери шаблон или создай свой будильник", 14, DIM, center = true)
            gap(14)
        }
    }
    display()
    tick = { now ->
        updateClock(now)
        updates.forEach { it(now) }
        rows.tick(now)
    }
    updateHome = { newer ->
        val warningKey = prefs.getString("failed_audio", null)
        if (newer.alarms.size != book.alarms.size || newer.checks != book.checks ||
            newer.alarms.firstOrNull { it.sound == warningKey } != issue) false
        else {
            book = newer
            next = book.nearestAlarm
            target = listOfNotNull(next?.at, book.deferred.minOfOrNull { it.at }).minOrNull()
            rows.replace(book)
            display()
            true
        }
    }
}

fun MainActivity.lockScreenTrial(source: Alarm) {
    val scheduled = loadBook().scheduledTrial
    if (scheduled != null) {
        confirm("Отменить проверку?", "Остальные будильники продолжат работать.", "Отменить проверку") {
            val book = loadBook()
            if (book.scheduledTrial == scheduled && book.current == null) {
                if (!storeBook(book.delete(scheduled.id))) {
                    storeBook(book, force = true)
                    toast("Не удалось изменить расписание. Проверь разрешения")
                } else toast("Проверка отменена")
            }
            render()
        }
        return
    }
    confirm(
        "Проверить при блокировке?",
        "Через минуту прозвучит «${source.soundName}». Заблокируй экран после запуска. Для отключения реши задания. Основное расписание сохранится.",
        "Запустить",
    ) {
        val current = loadBook()
        val trial = current.lockTrialFor(source)
        if (trial != null && (page == Page.EDIT && draft == source || source in current.alarms)) activate(trial)
        else render()
    }
}

fun MainActivity.alarmMenu(alarm: Alarm) {
    val items = mutableListOf<Pair<String, () -> Unit>>()
    if (alarm.enabled && alarm.days != 0 && (page != Page.EDIT || draft.days != 0)) {
        val edited = if (page == Page.EDIT) draft.edited(alarm) else alarm
        if (edited.paused()) items += "Снять паузу" to { changePause(alarm, null) }
        items += "Пропустить ближайший звонок" to { changePause(alarm, edited.skipNext().resumeOn) }
        items += "Возобновить с даты…" to { chooseResumeDate(edited) { changePause(alarm, it) } }
    }
    if (page == Page.HOME && alarm.quickMinutes == 0) {
        val title = if (loadBook().scheduledTrial == null) "Проверить через минуту" else "Отменить проверку"
        items += title to { lockScreenTrial(alarm) }
    }
    items += "Создать копию" to {
        val source = if (page == Page.EDIT) draft else alarm
        edit(source.copy(id = loadBook().nextId, at = 0, quickMinutes = 0, exceptions = emptyMap()))
    }
    items += "Удалить будильник" to {
        confirm("Удалить будильник?", "${alarm.caption}  ·  ${clockText(alarm.minute)}", "Удалить") {
            storeBook(loadBook().delete(alarm.id))
            closeEditor()
        }
    }
    options(clockText(alarm.minute), items)
}

fun MainActivity.showSettings() {
    screen(header = bar("Настройки")) {
        title("Оформление")
        row {
            Skin.values().forEachIndexed { index, style ->
                if (index > 0) gap(8)
                val selected = skin == style
                column(0, WRAP, 1f) {
                    round(if (selected) SECONDARY else CARD, 19)
                    pads(3, 3)
                    val art = put(android.widget.ImageView(context), FILL, 63)
                    art.scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
                    art.setImageResource(style.dawn)
                    art.clipToOutline = true
                    art.outlineProvider = object : ViewOutlineProvider() {
                        override fun getOutline(v: View, o: Outline) {
                            o.setRoundRect(0, 0, v.width, v.height, dp(16).toFloat())
                        }
                    }
                    text(style.title, 15, if (selected) BG else INK, true, h = 40, center = true).fit(12, 15)
                    isSelected = selected
                    tap(style.title) {
                        if (skin != style) {
                            prefs.edit().putString("skin", style.name).apply()
                            refreshWidgets()
                            recreate()
                        }
                    }
                }
            }
        }
        gap(14)
        card {
            option(
                R.drawable.ic_memory,
                "Виджет на рабочем столе",
                "Время звонка и быстрый доступ к новому будильнику",
            ) { pinWidget() }
        }
        title("Новые будильники")
        val book = loadBook()
        val template = book.alarms.firstOrNull { it.id == book.templateId }
        val templateLabel = if (template == null) "Стандартные настройки"
            else clockText(template.minute) + "  ·  " + template.caption
        card {
            option(R.drawable.ic_alarm, "Шаблон", templateLabel) { selectTemplate() }
        }
        gap(8)
        text(
            "Новые будильники получат время, звук, задания, отсрочку и проверку пробуждения из шаблона. Название и дни выбираются отдельно.",
            14,
            SOFT,
        )
        systemVolume(this)
        title("Во время звонка")
        card {
            var soften = prefs.getBoolean("soften", false)
            lateinit var quiet: OptionViews
            quiet = option(
                R.drawable.ic_volume,
                "Тише при решении",
                "Через 8 секунд без касаний громкость вернётся",
                ACCENT,
                soften,
            ) {
                soften = !soften
                prefs.edit().putBoolean("soften", soften).apply()
                quiet.check(soften)
            }
        }
        title("Данные")
        card {
            option(
                R.drawable.ic_history,
                "Журнал звонков",
                if (journalEnabled) "Последние звонки и проверка звука" else "Запись выключена",
            ) { go(Page.HISTORY) }
            line(48)
            option(
                R.drawable.ic_folder,
                "Перенос будильников",
                "Сохранить в ZIP или восстановить из файла",
                ACCENT,
            ) { go(Page.TRANSFER) }
        }
        permissionsCard(this, includeWakeCheck = true)
        gap(30)
        text("Подъём   ·   2.7", 14, SECONDARY, true, center = true)
        gap(7)
        text("Без рекламы и подписок. Данные на устройстве.", 13, SOFT, center = true)
    }
}
