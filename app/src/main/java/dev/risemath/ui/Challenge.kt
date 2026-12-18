package dev.risemath.ui

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.TextView
import dev.risemath.MainActivity
import dev.risemath.R
import dev.risemath.RingService
import dev.risemath.audio.AlarmOutput
import dev.risemath.canSchedule
import dev.risemath.data.BookCodec
import dev.risemath.data.loadBook
import dev.risemath.domain.Book
import dev.risemath.domain.Kind
import dev.risemath.domain.MINUTE
import dev.risemath.domain.OutputState
import dev.risemath.domain.Session
import dev.risemath.domain.clockText
import dev.risemath.domain.localTime

class Challenge(private val host: MainActivity, initial: Session, val silent: Boolean, state: Bundle? = null) {
    var session = initial
        private set
    private var updateMath: (() -> Unit)? = null
    private val progress = mutableListOf<View>()
    private lateinit var count: TextView
    private lateinit var name: TextView
    private lateinit var puzzle: Stack
    private val compact = host.resources.configuration.screenHeightDp < 705
    private val callbacks = Handler(Looper.getMainLooper())
    private var closed = false
    private val task get() = session.task
    private val alarm = session.alarm
    // Keep an answer only while Android recreates this exact step. A concurrent
    // alarm must never inherit digits or selected cells from practice.
    private var restored = state?.takeIf {
        it.getBoolean("silent") == silent &&
            it.getString("step")?.let { step -> BookCodec.decode(step).current } == initial
    }
    private var saveInput: Bundle.() -> Unit = {}

    fun saveState() = Bundle().apply {
        putString("step", BookCodec.encode(Book(sessions = listOf(session))))
        putBoolean("silent", silent)
        saveInput()
    }

    // Keep the frame of a mixed series stable. Consecutive numeric questions
    // of the same kind can reuse their input controls as well.
    fun display(next: Session): Boolean {
        if (closed) return false
        if (next == session) return true
        if (next.alarm != alarm || session.test != next.test || session.deferred != next.deferred ||
            next.done != session.done + 1) return false
        val refresh = if (next.task.kind == task.kind) updateMath else null
        callbacks.removeCallbacksAndMessages(null)
        progress[session.done].round(SUCCESS, 3)
        session = next
        progress[session.done].round(ACCENT, 3)
        count.label("${session.done + 1} из ${alarm.count}")
        name.label(task.kind.title)
        if (refresh != null) refresh() else {
            updateMath = null
            saveInput = {}
            puzzle.removeAllViews()
            showPuzzle()
        }
        // A short or landscape screen may have been scrolled down to submit.
        (puzzle.parent?.parent as? android.widget.ScrollView)?.scrollTo(0, 0)
        return true
    }

    fun close() {
        closed = true
        callbacks.removeCallbacksAndMessages(null)
    }

    private fun submit(answer: String): Boolean {
        if (closed) return true
        if (silent) return host.practiceAnswer(session, answer)
        val old = host.loadBook()
        if (old.current != session) return true
        val updated = old.answer(answer, System.currentTimeMillis())
        if (old == updated) return false
        val message = when {
            updated.current != null -> null
            session.test -> "Проверка завершена"
            alarm.checkMinutes > 0 -> "Проверка пробуждения через ${alarm.checkMinutes} мин"
            else -> "Доброго утра!"
        }
        host.finishStep(updated, message)
        return true
    }

    fun show() = with(host) {
        screen(
            centered = true,
            header = {
                icon(if (silent) R.drawable.ic_silent else R.drawable.sun, ACCENT, 32)
                gap(10)
                val title = when {
                    silent -> "Тренировка"
                    session.test -> "Пробный звонок"
                    else -> alarm.title.ifBlank { "Пора вставать" }
                }
                text(title, 18, INK, true, 0, 46, 1f).apply {
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                }
                gap(10)
                val time = text("", 19, ACCENT, true)
                var lastMinute = -1L
                tick = { now ->
                    if (now / MINUTE != lastMinute) {
                        val t = localTime(now)
                        lastMinute = now / MINUTE
                        time.label(clockText(t.hour * 60 + t.minute))
                    }
                    if (!silent && session.test) refreshPlayback()
                }
            },
            footer = {
                if (silent) {
                    button("Закончить тренировку", fill = CARD, ink = SOFT, height = if (compact) 48 else 56, w = FILL) {
                        stopPractice()
                    }
                } else if (session.test) {
                    button("Завершить пробу", fill = CARD, ink = SOFT, height = if (compact) 48 else 56, w = FILL) {
                        val book = loadBook()
                        if (book.current == session) finishStep(book.stopTest())
                    }
                } else if (alarm.snooze > 0 && !session.deferred && canSchedule) {
                    button("Отложить на ${alarm.snooze} мин", R.drawable.ic_snooze, CARD, SECONDARY, height = if (compact) 48 else 56, w = FILL) {
                        val old = loadBook()
                        if (old.current == session && canSchedule) {
                            val ok = finishStep(old.snooze(System.currentTimeMillis()), "Звонок отложен на ${alarm.snooze} мин")
                            if (ok && old.sessions.size == 1) moveTaskToBack(true)
                        }
                    }
                }
            },
        ) {
            if (!silent && session.test) {
                trialSound = text("", 14, SOFT, true, h = if (compact) 30 else 38, center = true).apply {
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
                }
            }
            gap(if (compact) 3 else 6)
            row {
                repeat(alarm.count) { i ->
                    if (i > 0) gap(5)
                    val bar = put(View(context), 0, if (compact) 4 else 6, 1f)
                    progress += bar
                    bar.round(
                        when {
                            i < session.done -> SUCCESS
                            i == session.done -> ACCENT
                            else -> LINE
                        },
                        3,
                    )
                }
            }
            gap(if (compact) 8 else 16)
            row {
                name = text(task.kind.title, 16, SECONDARY, true, 0, 24, 1f).apply {
                    fit(12, 16)
                    accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
                }
                gap(8)
                count = text("${session.done + 1} из ${alarm.count}", 15, SOFT)
            }
            puzzle = column {}
            showPuzzle()
            gap(if (compact) 4 else 12)
        }
    }

    private fun showPuzzle() {
        when (task.kind) {
            Kind.MATH, Kind.SERIES -> math(puzzle)
            Kind.MEMORY -> memory(puzzle)
            Kind.WORDS -> words(puzzle)
            Kind.ORDER -> order(puzzle)
            Kind.SUM -> sumGrid(puzzle)
            Kind.COMPARE -> compare(puzzle)
        }
        restored = null
    }

    private var trialSound: TextView? = null

    private fun refreshPlayback() {
        val line = trialSound ?: return
        val report = RingService.output?.takeIf { it.matches(session) } ?: AlarmOutput(alarm, true)
        val muted = host.audio.getStreamVolume(android.media.AudioManager.STREAM_ALARM) == 0
        val color = when {
            muted || report.state == OutputState.FAILED -> ERROR
            report.state == OutputState.BACKUP -> ACCENT
            report.state == OutputState.PLAYING -> SUCCESS
            else -> SOFT
        }
        if (line.currentTextColor != color) line.setTextColor(color)
        line.label(report.message(muted))
    }

    private fun hint(label: TextView, message: String, wrong: Boolean = false) {
        label.label(message)
        label.setTextColor(if (wrong) ERROR else SOFT)
        if (wrong && !silent && alarm.vibrate)
            label.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
    }

    private fun math(root: Stack) = with(root) {
        var input = restored?.getString("input").orEmpty()
        saveInput = { putString("input", input) }
        fun instruction() = if ('?' in task.prompt) "Какое число пропущено?" else "Введи ответ и нажми галочку"

        val sequence = task.kind == Kind.SERIES
        val drawPrompt: () -> Unit
        if (sequence) {
            val cells = mutableListOf<TextView>()
            row(h = if (compact) 66 else 98) {
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
                repeat(task.prompt.split(' ').size) { i ->
                    if (i > 0) gap(5)
                    cells += text("", 24, INK, true, 0, if (compact) 49 else 60, 1f, true).apply {
                        pads(3)
                        fit(12, 24)
                    }
                }
            }
            drawPrompt = {
                task.prompt.split(' ').forEachIndexed { index, number ->
                    val empty = number == "?"
                    cells[index].apply {
                        label(number)
                        round(if (empty) SECONDARY else INSET, 14)
                        setTextColor(if (empty) BG else INK)
                        contentDescription = if (empty) "Пропуск" else number
                    }
                }
            }
        } else {
            val prompt = text("", 47, INK, true, h = if (compact) 66 else 98, center = true)
            prompt.fit(18, 47)
            prompt.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            drawPrompt = { prompt.label(task.prompt) }
        }
        drawPrompt()
        val field = text(input.ifEmpty { "?" }, 35, ACCENT, true, h = if (compact) 50 else 67, center = true).apply {
            round(CARD, 20)
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        val feedback = text(instruction(), 15, SOFT, h = if (compact) 39 else 51, center = true).apply {
            fit(11, 15)
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        updateMath = {
            input = ""
            field.label("?")
            drawPrompt()
            hint(feedback, instruction())
        }
        fun tapKey(key: Char) {
            when (key) {
                '<' -> input = input.dropLast(1)
                '=' -> {
                    if (submit(input)) return
                    val clue = when {
                        input.isEmpty() -> "Сначала введи ответ"
                        !sequence -> "Попробуй ещё раз"
                        alarm.level == 0 -> "Каждый раз прибавляй одно число"
                        alarm.level == 1 -> "Шаг уменьшения одинаковый"
                        alarm.level == 2 -> "Множитель одинаковый"
                        else -> "Разница растёт на одно и то же число"
                    }
                    hint(feedback, clue, true)
                    input = ""
                    if (android.animation.ValueAnimator.areAnimatorsEnabled()) {
                        android.animation.ObjectAnimator.ofFloat(
                            field,
                            View.TRANSLATION_X,
                            0f,
                            -9f,
                            9f,
                            -5f,
                            0f,
                        ).apply {
                            duration = 190
                            start()
                        }
                    }
                }
                else -> if (input.length < 3) {
                    input += key
                    hint(feedback, instruction())
                }
            }
            field.text = input.ifEmpty { "?" }
        }

        numberKeys(compact, ::tapKey)
    }

    private fun memory(root: Stack) = with(root) {
        val expected = task.answer
        val selected = mutableSetOf<Int>()
        var showing = true
        var hideAt = 0L
        val cells = mutableListOf<TextView>()
        val instructions = text("Запомни клетки", 24, INK, true, h = if (compact) 49 else 72, center = true)
        val feedback = text("", 15, SOFT, h = if (compact) 30 else 35, center = true).apply {
            fit(11, 15)
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        val timer = put(View(context), FILL, 3).apply { round(SECONDARY, 2) }
        saveInput = {
            putLong("hideAt", hideAt)
            if (!showing || selected.size == expected.length) putIntArray("selected", selected.toIntArray())
        }
        fun reset() {
            selected.clear()
            cells.forEachIndexed { index, cell ->
                cell.round(INSET, 19)
                cell.text = ""
                cell.contentDescription = "Клетка ${index + 1}"
                cell.isSelected = false
            }
        }

        fun hide() {
            reset()
            timer.animate().cancel()
            timer.visibility = View.INVISIBLE
            showing = false
            hideAt = 0
            instructions.text = "Повтори рисунок"
            hint(feedback, "Отметь клетки в любом порядке")
        }

        fun reveal(ms: Long = 2500L) {
            if (closed) return
            reset()
            showing = true
            hideAt = SystemClock.elapsedRealtime() + ms
            timer.visibility = View.VISIBLE
            timer.pivotX = 0f
            timer.scaleX = ms / 2500f
            if (android.animation.ValueAnimator.areAnimatorsEnabled()) {
                timer.animate().scaleX(0f).setDuration(ms).setInterpolator(android.view.animation.LinearInterpolator()).start()
            }
            instructions.text = "Запомни клетки"
            hint(feedback, "Скоро они погаснут")
            for (n in expected) {
                val cell = cells[n.digitToInt()]
                cell.round(SECONDARY, 19)
                cell.text = "●"
                cell.contentDescription = "Клетка ${n.digitToInt() + 1}, запомни"
            }
            callbacks.postDelayed({ hide() }, ms)
        }

        fun choose(index: Int) {
            if (showing || index in selected) return
            if (index.toString() !in expected) {
                showing = true
                cells[index].round(ERROR, 19)
                cells[index].text = "×"
                hint(feedback, "Попробуй ещё раз", true)
                callbacks.postDelayed({ reveal() }, 700)
                return
            }
            selected.add(index)
            cells[index].round(SUCCESS, 19)
            cells[index].text = "✓"
            cells[index].isSelected = true
            hint(feedback, "${selected.size} из ${expected.length}")
            if (selected.size == expected.length) {
                showing = true
                callbacks.postDelayed({ submit(selected.joinToString("")) }, 160)
            }
        }

        val side = minOf(
            106,
            (resources.configuration.screenWidthDp - 66) / 3,
            (resources.configuration.screenHeightDp - (if (compact) 395 else 430)) / 3,
        ).coerceAtLeast(51)
        gap(if (compact) 8 else 14)
        repeat(3) { y ->
            row {
                gravity = Gravity.CENTER
                repeat(3) { x ->
                    if (x != 0) gap(10)
                    val index = y * 3 + x
                    cells += text("", 27, BG, true, side, side, center = true).apply {
                        tap("Клетка ${index + 1}", 19) { choose(index) }
                    }
                }
            }
            gap(if (compact) 6 else 10)
        }
        gap(5)
        button("Показать ещё раз", R.drawable.ic_repeat, CARD, SECONDARY, height = if (compact) 48 else 56) {
            if (!showing) reveal()
        }
        val picked = restored?.getIntArray("selected")
        val deadline = restored?.getLong("hideAt") ?: 0L
        val left = (deadline - SystemClock.elapsedRealtime()).coerceIn(0L, 2500L)
        if (picked != null || deadline > 0 && left == 0L) {
            hide()
            picked?.forEach(::choose)
        } else reveal(if (deadline > 0) left else 2500L)
    }

    private fun order(root: Stack) = with(root) {
        val shown = task.prompt.split(' ')
        val expected = task.answer.split(' ')
        val picked = mutableListOf<String>()
        saveInput = { putInt("ordered", picked.size) }
        val completed = restored?.getInt("ordered") ?: 0
        val buttons = mutableMapOf<String, TextView>()
        val descending = expected.first().toInt() > expected.last().toInt()
        val title = if (descending) "По убыванию" else "По возрастанию"
        val rule = if (descending) "От большего числа к меньшему" else "От меньшего числа к большему"
        text(title, 24, INK, true, h = if (compact) 54 else 78, center = true)
        val feedback = text(rule, 15, SOFT, h = if (compact) 44 else 55, center = true).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            fit(12, 15)
        }
        val columns = 3
        val rows = shown.chunked(columns)
        val side = minOf(
            106,
            (resources.configuration.screenWidthDp - 66) / columns,
            (resources.configuration.screenHeightDp - (if (compact) 325 else 385)) / rows.size,
        ).coerceAtLeast(51)

        fun choose(cell: TextView, number: String) {
            if (number in picked || picked.size == expected.size) return
            if (number != expected[picked.size]) {
                hint(feedback, if (picked.isEmpty()) rule else "После ${picked.last()} идёт другое число", true)
                return
            }
            picked += number
            cell.round(TINT, 19)
            cell.setTextColor(SUCCESS)
            cell.label("✓")
            cell.isSelected = true
            cell.contentDescription = "$number, выбрано"
            hint(feedback, "${picked.size} из ${expected.size}")
            if (picked.size == expected.size) callbacks.postDelayed({ submit(picked.joinToString(" ")) }, 150)
        }

        for (line in rows) {
            row {
                gravity = Gravity.CENTER
                for ((i, number) in line.withIndex()) {
                    if (i > 0) gap(10)
                    buttons[number] = text(number, 26, INK, true, side, side, center = true).apply {
                        round(INSET, 19)
                        fit(16, 26)
                        tap(number, 19) { choose(this, number) }
                    }
                }
            }
            gap(if (compact) 7 else 10)
        }
        for (number in expected.take(completed)) choose(buttons.getValue(number), number)
    }

    private fun sumGrid(root: Stack) = with(root) {
        val numbers = task.prompt.split(' ').map(String::toInt)
        val goal = numbers.first()
        val rows = numbers.drop(1).chunked(3)
        val needed = task.answer.count { it == ' ' } + 1
        val picked = linkedSetOf<Int>()
        val buttons = mutableMapOf<Int, TextView>()
        val side = minOf(
            101,
            (resources.configuration.screenWidthDp - 66) / 3,
            (resources.configuration.screenHeightDp - (if (compact) 348 else 425)) / rows.size,
        ).coerceAtLeast(51)
        val instruction = if (needed == 2) "Выбери два числа" else "Выбери три числа"
        var checking = false
        text("Набери $goal", 29, INK, true, h = if (compact) 48 else 68, center = true).fit(18, 29)
        val sum = text("", 23, ACCENT, true, h = if (compact) 49 else 60, center = true).apply {
            round(CARD, 18)
            fit(14, 23)
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        val feedback = text(instruction, 15, SOFT, h = if (compact) 39 else 51, center = true).apply {
            fit(11, 15)
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }

        fun refresh() {
            val slots = picked.map(Int::toString) + List(needed - picked.size) { "?" }
            sum.label(slots.joinToString("  +  ") + "  =  $goal")
            for ((n, button) in buttons) button.mark(n in picked, radius = 19)
        }

        fun choose(n: Int) {
            if (checking) return
            if (!picked.add(n)) picked.remove(n)
            refresh()
            if (picked.size < needed) {
                hint(feedback, if (picked.isEmpty()) instruction else "Нажми повторно, чтобы снять выбор")
                return
            }
            val answer = picked.joinToString(" ")
            checking = true
            if (task.accepts(answer)) {
                sum.setTextColor(SUCCESS)
                hint(feedback, "Верно")
                callbacks.postDelayed({ submit(answer) }, 180)
            } else {
                sum.setTextColor(ERROR)
                sum.label(picked.joinToString("  +  ") + "  =  " + picked.sum())
                hint(feedback, "Нужна сумма $goal. Попробуй ещё раз", true)
                callbacks.postDelayed(
                    {
                        picked.clear()
                        checking = false
                        sum.setTextColor(ACCENT)
                        hint(feedback, instruction)
                        refresh()
                    },
                    900,
                )
            }
        }

        saveInput = {
            if (!checking || task.accepts(picked.joinToString(" "))) putIntArray("sum", picked.toIntArray())
        }
        for (line in rows) {
            row {
                gravity = Gravity.CENTER
                for ((i, n) in line.withIndex()) {
                    if (i > 0) gap(10)
                    buttons[n] = text(n.toString(), 26, SOFT, true, side, side, center = true).apply {
                        fit(16, 26)
                        tap(n.toString(), 19) { choose(n) }
                    }
                }
            }
            gap(if (compact) 7 else 10)
        }
        refresh()
        restored?.getIntArray("sum")?.forEach(::choose)
    }

    private fun compare(root: Stack) = with(root) {
        val rows = task.prompt.lines()
        val choices = "<=>"
        val names = listOf("меньше", "равно", "больше")
        val saved = restored?.getString("signs")?.takeIf { it.length == rows.size }
        val selected = CharArray(rows.size) { i -> saved?.get(i)?.takeIf { it in choices } ?: '?' }
        saveInput = { putString("signs", selected.concatToString()) }
        val instruction = "Расставь знаки между выражениями"
        val feedback = text(instruction, 15, SOFT, h = if (compact) 34 else 46, center = true).apply {
            fit(12, 15)
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        val shown = mutableListOf<TextView>()

        fun refresh(index: Int = -1) {
            shown.forEachIndexed { i, label ->
                label.label(selected[i].toString())
                label.setTextColor(
                    when {
                        i == index -> ERROR
                        selected[i] == '?' -> DIM
                        else -> ACCENT
                    },
                )
            }
        }

        for ((i, pair) in rows.withIndex()) {
            val sides = pair.split('|')
            val buttons = mutableListOf<TextView>()
            column {
                round(CARD, 20)
                pads(10, if (compact) 5 else 9)
                row(h = if (compact) 38 else 46) {
                    text(sides[0], 22, INK, true, 0, FILL, 1f, true).fit(12, 22)
                    shown += text("?", 24, DIM, true, 32, FILL, center = true)
                    text(sides[1], 22, INK, true, 0, FILL, 1f, true).fit(12, 22)
                }
                row {
                    for ((j, sign) in choices.withIndex()) {
                        if (j != 0) gap(8)
                        buttons += text(sign.toString(), 22, SOFT, true, 0, 48, 1f, true).apply {
                            mark(selected[i] == sign)
                            tap("Строка ${i + 1}, ${names[j]}", 15) {
                                selected[i] = sign
                                buttons.forEachIndexed { k, v -> v.mark(k == j) }
                                refresh()
                                hint(feedback, instruction)
                            }
                        }
                    }
                }
            }
            gap(if (compact) 7 else 12)
        }
        refresh()
        button("Проверить знаки", R.drawable.ic_check, height = if (compact) 50 else 56) {
            val missing = selected.indexOf('?')
            if (missing >= 0) {
                refresh(missing)
                hint(feedback, "Выбери знак в строке ${missing + 1}")
            } else if (!submit(selected.concatToString())) {
                val wrong = selected.indices.first { selected[it] != task.answer[it] }
                refresh(wrong)
                hint(feedback, "Проверь знак в строке ${wrong + 1}", true)
            }
        }
    }

    private fun words(root: Stack) = with(root) {
        val words = task.answer.split(' ')
        var choices = restored?.getIntArray("words")?.toList() ?: words.indices.shuffled()
        if (choices == words.indices.toList()) choices = choices.reversed()
        val picked = mutableListOf<Int>()
        saveInput = {
            putIntArray("words", choices.toIntArray())
            putIntArray("picked", picked.toIntArray())
        }
        val chips = mutableMapOf<Int, TextView>()
        gap(22)
        text("Собери фразу", 24, INK, true, center = true)
        gap(15)
        val phrase = text(task.answer, 20, ACCENT, true, center = true).apply {
            round(CARD, 22)
            minHeight = context.dp(100)
            pads(15, 16)
        }
        val feedback = text("Нажимай на слова по порядку", 14, SOFT, h = 55, center = true)

        fun refresh() {
            for ((i, chip) in chips) {
                val done = i in picked
                chip.round(if (done) TINT else INSET, 16)
                chip.setTextColor(if (done) SECONDARY else INK)
                chip.text = if (done) "✓  ${words[i]}" else words[i]
                chip.isSelected = done
            }
        }

        fun choose(i: Int) {
            if (i in picked) return
            if (words[i] != words[picked.size]) {
                hint(feedback, "Сейчас нужно слово «${words[picked.size]}»", true)
                return
            }
            picked += i
            refresh()
            val answer = picked.joinToString(" ") { words[it] }
            hint(feedback, "${picked.size} из ${words.size}")
            if (picked.size == words.size) {
                phrase.setTextColor(SUCCESS)
                callbacks.postDelayed({ submit(answer) }, 180)
            }
        }

        for (pair in choices.chunked(2)) {
            row {
                for ((j, index) in pair.withIndex()) {
                    if (j != 0) gap(9)
                    chips[index] = text(words[index], 17, INK, true, 0, 58, 1f, true).apply {
                        pads(6)
                        fit(12, 17)
                        tap { choose(index) }
                    }
                }
                if (pair.size == 1) {
                    gap(9)
                    space()
                }
            }
            gap(10)
        }
        refresh()
        restored?.getIntArray("picked")?.forEach(::choose)
    }
}

fun Stack.numberKeys(compact: Boolean, tapKey: (Char) -> Unit) {
    val keyHeight = if (compact) 49 else 64
    for (keys in listOf("123", "456", "789", "<0=")) {
        row {
            for ((i, key) in keys.withIndex()) {
                if (i > 0) gap(9)
                val description = when (key) {
                    '<' -> "Стереть цифру"
                    '=' -> "Проверить ответ"
                    else -> key.toString()
                }
                row(0, keyHeight, 1f) {
                    round(if (key == '=') ACCENT else CARD, 19)
                    gravity = Gravity.CENTER
                    when (key) {
                        '<' -> icon(R.drawable.ic_erase, SECONDARY, 28)
                        '=' -> icon(R.drawable.ic_check, BG, 31)
                        else -> text(key.toString(), 26, INK, true)
                    }
                    tap(description, 19) { tapKey(key) }
                }
            }
        }
        if (keys != "<0=") gap(if (compact) 6 else 9)
    }
}
