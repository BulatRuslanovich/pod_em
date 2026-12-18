package dev.risemath

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Choreographer
import android.view.FrameMetrics
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.ListView
import android.widget.TextView
import dev.risemath.audio.alarmPlayer
import dev.risemath.audio.cleanSounds
import dev.risemath.audio.tones
import dev.risemath.audio.trackFiles
import dev.risemath.audio.verifyTrack
import dev.risemath.data.BOOK
import dev.risemath.data.BookCodec
import dev.risemath.data.isTrack
import dev.risemath.data.journalEnabled
import dev.risemath.data.loadBook
import dev.risemath.data.prefs
import dev.risemath.data.record
import dev.risemath.data.resetJournal
import dev.risemath.domain.ALL_MISSIONS
import dev.risemath.domain.Alarm
import dev.risemath.domain.Book
import dev.risemath.domain.Kind
import dev.risemath.domain.OutputState
import dev.risemath.domain.Session
import dev.risemath.domain.Task
import dev.risemath.domain.WakeCheck
import dev.risemath.domain.fullDate
import dev.risemath.ui.WaveView
import java.io.File
import java.time.LocalDate
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Standalone instrumentation. Built only for a separate, test-only package. */
class DeviceCheck : Instrumentation() {
    private lateinit var activity: MainActivity
    private val frames = mutableListOf<Long>()
    private var dropped = 0
    private var late = 0
    private val metrics = Window.OnFrameMetricsAvailableListener { _, data, skipped ->
        val nanos = data.getMetric(FrameMetrics.TOTAL_DURATION)
        if (nanos > 0) {
            frames.add(nanos)
            if (Build.VERSION.SDK_INT >= 31) {
                val deadline = data.getMetric(FrameMetrics.DEADLINE)
                if (deadline > 0 && nanos >= deadline) late++
            }
        }
        dropped += skipped
    }

    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        start()
    }

    override fun onStart() {
        val result = Bundle()
        val run = runCatching {
            check(targetContext.packageName == "dev.risemath.devicecheck")
            val intent = Intent(targetContext, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            activity = startActivitySync(intent) as MainActivity
            ui {
                activity.window.addOnFrameMetricsAvailableListener(metrics, Handler(Looper.getMainLooper()))
                activity.storeBook(Book())
                activity.resetJournal(false)
                activity.render()
            }
            await { activity.hasWindowFocus() }
            calendar()
            result.putString("calendar", "OK")
            journal()
            result.putString("history", "OK")
            controls()
            result.putString("controls", "OK")
            val song = sound()
            result.putString("audio", "OK")
            result.putString("waveform", "OK")
            review(song)
            result.putString("soundCheck", "OK")
            transfer(song)
            result.putString("transfer", "OK")
            tasks()
            mixedSeries()
            result.putString("missions", "OK")
            wakeQuestion()
            result.putString("wakeQuestion", "OK")
            choices()
            result.putString("choices", "OK")
            list()
            result.putString("scroll", "OK")
            ui {
                val ordered = frames.sorted()
                check(ordered.isNotEmpty()) { "No frames reported" }
                result.putInt("frames", ordered.size)
                result.putInt("droppedSamples", dropped)
                result.putDouble("medianMs", ordered[ordered.size / 2] / 1e6)
                result.putDouble("p95Ms", ordered[(ordered.size - 1) * 95 / 100] / 1e6)
                if (Build.VERSION.SDK_INT >= 31) result.putInt("missedDeadlines", late)
            }
        }
        if (::activity.isInitialized) runCatching {
            ui {
                activity.window.removeOnFrameMetricsAvailableListener(metrics)
                activity.music.leave()
                activity.transfer.clear()
                activity.storeBook(Book())
                activity.resetJournal(false)
                activity.cleanSounds()
                activity.finish()
            }
        }
        File(targetContext.cacheDir, "test-backup.zip").delete()
        run.exceptionOrNull()?.let { result.putString("failure", it.stackTraceToString().take(3000)) }
        finish(if (run.isSuccess) Activity.RESULT_OK else Activity.RESULT_CANCELED, result)
    }

    private fun <T> ui(call: () -> T): T {
        var result: Result<T>? = null
        runOnMainSync { result = runCatching(call) }
        return checkNotNull(result).getOrThrow()
    }

    private fun frame() {
        val next = CountDownLatch(1)
        ui { Choreographer.getInstance().postFrameCallback { next.countDown() } }
        check(next.await(4, TimeUnit.SECONDS)) { "Unlock the test display" }
        waitForIdleSync()
    }

    private fun await(condition: () -> Boolean) {
        val until = SystemClock.elapsedRealtime() + 15_000
        do {
            frame()
            if (ui(condition)) return
        } while (SystemClock.elapsedRealtime() < until)
        error("Timed out waiting for the screen")
    }

    private fun View.find(test: (View) -> Boolean): View? {
        if (visibility != View.VISIBLE) return null
        if (test(this)) return this
        if (this is ViewGroup) for (i in 0 until childCount) getChildAt(i).find(test)?.let { return it }
        return null
    }

    private val root get() = activity.window.decorView

    private fun button(label: String): View {
        var found = root.find { it.isClickable && it.contentDescription?.toString() == label }
            ?: checkNotNull(
                root.find {
                    it.contentDescription?.toString() == label || (it is TextView && it.text.toString() == label)
                },
            ) { "Missing control $label" }
        while (!found.isClickable) found = found.parent as View
        return found
    }

    private fun tap(label: String) {
        ui { check(button(label).performClick()) { "Cannot press $label" } }
        frame()
    }

    private fun calendar() {
        tap("План на неделю")
        val tomorrow = LocalDate.now().plusDays(1)
        tap(tomorrow.fullDate() + ", 0 событий")
        tap("Добавить на этот день")
        ui { check(activity.draft.date == tomorrow && activity.draft.days == 0) }
        tap("Назад")
        ui { check(activity.page == Page.WEEK && activity.selectedDay == tomorrow) }
        tap("Назад")
        ui { check(activity.page == Page.HOME && activity.loadBook() == Book()) }
    }

    private fun journal() {
        tap("Настройки")
        tap("Журнал звонков")
        ui { check(!activity.journalEnabled) }
        tap("Запоминать звонки")
        ui {
            check(activity.journalEnabled)
            val now = System.currentTimeMillis()
            val s = Session(Alarm(1))
            activity.record { it.start(s, now, 1000).sound(s, OutputState.BACKUP, 60).finish(
                s,
                false,
                now + 3000,
                4000,
            ) }
            activity.render()
        }
        frame()
        ui {
            check((root.find { it is ListView } as ListView).count == 2)
            activity.resetJournal(false)
            activity.record { it.start(Session(Alarm(1)), System.currentTimeMillis(), 0) }
            check(!activity.journalEnabled && !activity.prefs.contains("journal-1"))
            activity.render()
        }
        tap("Назад")
        ui { check(activity.page == Page.SETTINGS) }
        tap("Назад")
    }

    private fun recreateScreen() {
        val monitor = addMonitor(MainActivity::class.java.name, null, false)
        ui {
            activity.window.removeOnFrameMetricsAvailableListener(metrics)
            activity.recreate()
        }
        val next = waitForMonitorWithTimeout(monitor, 10000) as? MainActivity
        check(next != null && next !== activity) { "Activity did not restart" }
        activity = next
        await { activity.hasWindowFocus() }
        ui { activity.window.addOnFrameMetricsAvailableListener(metrics, Handler(Looper.getMainLooper())) }
    }

    private fun controls() {
        tap("Добавить будильник")
        val anchor = ui { button("Пн") }
        repeat(24) {
            tap("Пн")
            ui {
                check(button("Пн") === anchor)
                check(activity.draft.days == if (it % 2 == 0) 1 else 0)
            }
        }
        tap("Задания")
        tap("Память")
        tap("Порядок")
        tap("Эксперт")
        tap("Больше заданий")
        ui { check(activity.draft.missions == 11 && activity.draft.level == 3 && activity.draft.count == 4) }
        tap("Числовой ряд")
        val before = ui {
            check(activity.draft.missions == 27 && activity.draft.count == 4)
            activity.loadBook()
        }
        tap("Попробовать без звука")
        ui { check(activity.loadBook() == before && root.find { it is TextView && it.text == "Тренировка" } != null) }
        tap("0")
        tap("1")
        recreateScreen()
        ui { check(root.find { it is TextView && it.text == "01" } != null) }
        tap("Закончить тренировку")
        ui { check(activity.page == Page.TASKS && activity.loadBook() == before) }
        tap("Попробовать без звука")
        tap("0")
        tap("1")
        ui {
            // Inject an incoming session while the user is still in practice.
            // No service is started and no system alarm is scheduled.
            activity.storeBook(before.test(activity.draft.copy(volume = 0, vibrate = false)))
            activity.render()
            check(root.find { it is TextView && it.text == "01" } == null)
        }
        tap("Завершить пробу")
        ui { check(activity.page == Page.TASKS && activity.loadBook() == before) }
        tap("Готово")
    }

    private fun sound(): Alarm {
        ui {
            activity.draft = activity.draft.copy(volume = 0, vibrate = false)
            val songs = List(200) { n ->
                Alarm(2 + n, sound = "local:" + n.toString(16).padStart(64, '0'), soundName = "Песня $n")
            }
            activity.storeBook(Book(alarms = songs, nextId = 202))
        }
        tap("Мелодия")
        val list = ui { root.find { it is ListView } as ListView }
        ui {
            check(list.count == 202 + tones.size && list.childCount in 1..40)
            list.setSelectionFromTop(130, 0)
        }
        frame()
        ui {
            check(list.firstVisiblePosition == 130 && list.childCount in 1..40)
            list.setSelectionFromTop(list.count - tones.size + 1, 0)
        }
        frame()
        val icon = ui { button("Выбрать и послушать Рассвет") }
        tap("Рассвет")
        ui { check(activity.draft.sound == "piano" && icon.isAttachedToWindow) }
        tap("Пульс")
        ui {
            check(activity.draft.sound == "pulse" && icon.isAttachedToWindow)
            activity.music.stop()
            activity.music.picked(
                41,
                Intent().setData(Uri.parse("content://dev.risemath.devicecheck.audio/piano")),
            )
        }
        await { activity.music.job == null }
        val selected = ui {
            activity.music.stop()
            val alarm = activity.draft
            check(alarm.sound.isTrack() && alarm.durationMs > 5000 && alarm.soundName == "Morning")
            check(alarm.volume == 0)
            alarm
        }
        tap("Показать график")
        await { activity.music.selection.request == null }
        val wave = ui {
            check(activity.draft == selected)
            checkNotNull(activity.music.selection.waves[selected.sound])
        }
        check(wave.durationMs in 9800..11000 && wave.suggestion != null)
        tap("На секунду позже")
        ui { check(activity.draft.startSecond == 1) }
        recreateScreen()
        ui {
            check(activity.draft.startSecond == 1 && activity.music.selection.waves[selected.sound] === wave)
            val graph = checkNotNull(root.find { it is WaveView })
            check(graph.width > 0 && graph.height > 0)
            val now = SystemClock.uptimeMillis()
            for (event in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val touch = MotionEvent.obtain(now, now, event, graph.width / 2f, graph.height / 2f, 0)
                try { check(graph.dispatchTouchEvent(touch)) } finally { touch.recycle() }
            }
            check(activity.draft.startSecond == wave.secondAt(0.5f, selected.durationMs))
        }
        tap("С начала песни")
        tap("На секунду позже")
        tap("На секунду позже")
        val song = ui {
            activity.music.stop()
            check(activity.draft == selected.copy(startSecond = 2))
            activity.draft
        }
        val player = ui { alarmPlayer(activity) }
        try {
            val backup = "local:" + "0".repeat(64)
            for (key in listOf(song.sound) + tones.filter { it.raw != 0 }.map { it.key } + backup) {
                val response = CountDownLatch(1)
                var actual: String? = null
                ui {
                    player.start(
                        song.copy(sound = key),
                        onStarted = {
                            actual = it
                            response.countDown()
                        },
                        onFailure = { response.countDown() },
                    )
                }
                check(response.await(12, TimeUnit.SECONDS)) { "MediaPlayer timeout" }
                check(actual == if (key == backup) "chime" else key)
                ui { player.stop() }
            }
        } finally {
            ui { player.stop() }
        }
        tap("Готово")
        val source = song.copy(id = 1, title = "В поезд", volume = 70, at = 0)
        ui {
            activity.storeBook(Book().save(source))
            activity.go(Page.HOME)
        }
        return source
    }

    private fun review(song: Alarm) {
        val saved = ui { activity.loadBook() }
        ui { activity.edit(song) }
        tap("Проверка без звука")
        await { root.find { it is TextView && it.text == "Файл цел, мелодия открывается" } != null }
        ui {
            check(activity.loadBook() == saved && RingService.output == null && activity.draft == song)
        }
        tap("Назад")
        ui { activity.draft = song.copy(sound = "local:" + "0".repeat(64)) }
        tap("Проверка без звука")
        await { root.find { it is TextView && it.text == "Не удалось открыть мелодию" } != null }
        tap("Проверить ещё раз")
        tap("Назад")
        ui {
            check(activity.probe == null && activity.loadBook() == saved && RingService.output == null)
            activity.draft = song
        }
        tap("Назад")
        ui { check(activity.page == Page.HOME) }
    }

    private fun transfer(song: Alarm) {
        val uri = Uri.parse("content://dev.risemath.devicecheck.audio/backup")
        tap("Настройки")
        tap("Перенос будильников")
        ui { activity.transfer.export(uri, true) }
        await { !activity.transfer.busy }
        ui {
            check(activity.transfer.state == TransferStatus.Saved(1, 1, 0))
            activity.transfer.clear()
            activity.storeBook(Book())
        }
        // Simulate a fresh install with neither an alarm nor a private song.
        val destination = targetContext.trackFiles().file(song.sound)
        check(destination.delete())
        ui { activity.transfer.preview(uri) }
        await { !activity.transfer.busy }
        recreateScreen()
        ui {
            check(activity.page == Page.TRANSFER && activity.loadBook() == Book())
            check((activity.transfer.state as? TransferStatus.Ready)?.adding == 1)
        }
        check(!destination.exists())
        tap("Добавить будильники")
        await { !activity.transfer.busy }
        ui {
            check(activity.transfer.state == TransferStatus.Restored(1, true))
            check(activity.loadBook().alarms.single() == song)
            activity.transfer.clear()
            activity.transfer.preview(uri)
        }
        check(destination.isFile && verifyTrack(destination) == song.durationMs)
        await { !activity.transfer.busy }
        ui { check((activity.transfer.state as? TransferStatus.Ready)?.adding == 0) }
        tap("Готово")
        tap("Назад")
        tap("Назад")
        ui {
            check(activity.page == Page.HOME && activity.loadBook().alarms.single() == song)
            activity.storeBook(Book())
        }
    }

    private fun tasks() {
        val alarm = Alarm(1, count = 2, level = 3, volume = 0, vibrate = false)
        ui {
            activity.storeBook(Book().test(alarm))
            activity.render()
        }
        val keypad = ui { button("Проверить ответ") }
        repeat(2) { index ->
            val answer = ui {
                check(button("Проверить ответ") === keypad)
                val step = checkNotNull(activity.loadBook().current)
                check(step.done == index)
                step.task.answer
            }
            for (n in answer) tap(n.toString())
            tap("Проверить ответ")
        }
        val order = ui {
            check(activity.loadBook().current == null)
            val trial = Book().test(alarm.copy(missions = 8, count = 1))
            activity.storeBook(trial)
            activity.render()
            checkNotNull(trial.current).task.answer.split(' ')
        }
        for (n in order) tap(n)
        await { activity.loadBook().current == null }
        val series = ui {
            val trial = Book().test(alarm.copy(missions = 16, count = 1))
            activity.storeBook(trial)
            activity.render()
            checkNotNull(trial.current).task.answer
        }
        tap("Проверить ответ")
        ui { check(activity.loadBook().current?.task?.kind == Kind.SERIES) }
        for (n in series) tap(n.toString())
        tap("Проверить ответ")
        await { activity.loadBook().current == null }
        val sum = ui {
            val trial = Book().test(alarm.copy(missions = 32, count = 1))
            activity.storeBook(trial)
            activity.render()
            checkNotNull(trial.current).task.answer.split(" ")
        }
        tap(sum.first())
        tap(sum.first())
        ui { check(!button(sum.first()).isSelected) }
        for (n in sum.reversed()) tap(n)
        await { activity.loadBook().current == null }
    }

    private fun mixedSeries() {
        ui {
            val all = Alarm(
                501,
                missions = ALL_MISSIONS,
                count = Kind.values().size,
                level = 2,
                volume = 0,
                vibrate = false,
            )
            activity.storeBook(Book().test(all))
            activity.render()
        }
        frame()
        val footer = ui { button("Завершить пробу") }
        for ((i, kind) in Kind.values().withIndex()) {
            val task = ui {
                check(button("Завершить пробу") === footer)
                val step = checkNotNull(activity.loadBook().current)
                check(step.done == i && step.task.kind == kind)
                step.task
            }
            when (kind) {
                Kind.MATH, Kind.SERIES -> {
                    for (n in task.answer) tap(n.toString())
                    tap("Проверить ответ")
                }
                Kind.MEMORY -> {
                    await { root.find { it is TextView && it.text.toString() == "Повтори рисунок" } != null }
                    for (n in task.answer) tap("Клетка ${n.digitToInt() + 1}")
                }
                Kind.WORDS, Kind.ORDER, Kind.SUM -> for (value in task.answer.split(' ')) tap(value)
                Kind.COMPARE -> {
                    fun label(i: Int, s: Char): String {
                        val name = when (s) {
                            '<' -> "меньше"
                            '=' -> "равно"
                            else -> "больше"
                        }
                        return "Строка ${i + 1}, $name"
                    }

                    tap("Проверить знаки")
                    for ((row, sign) in task.answer.withIndex()) tap(label(row, sign))
                    tap(label(0, if (task.answer.first() == '>') '<' else '>'))
                    tap("Проверить знаки")
                    ui { check(activity.loadBook().current?.task == task) }
                    tap(label(0, task.answer.first()))
                    tap("Проверить знаки")
                }
            }
            await { activity.loadBook().current?.done != i }
        }
        ui { check(activity.loadBook().current == null && !footer.isAttachedToWindow) }
    }

    private fun wakeQuestion() {
        val now = System.currentTimeMillis()
        val alarm = Alarm(501, checkMinutes = 1, mathCheck = true, volume = 0, vibrate = false)
        val question = WakeCheck(alarm, now, Task(Kind.MATH, "(9 + 2) × 3", "33"))
        val waiting = Book(checks = listOf(question))
        ui {
            // Inject an already-open window in the test package without
            // calling storeBook(), so no real AlarmManager event is set.
            activity.prefs.edit().putString(BOOK, BookCodec.encode(waiting)).apply()
            activity.render()
            check(root.find { it is TextView && it.text == "Я встал" } == null)
            check(root.find { it is TextView && it.text == question.task!!.prompt } != null)
        }
        tap("4")
        tap("Проверить ответ")
        ui { check(activity.loadBook() == waiting && activity.checkDigits.isEmpty()) }
        tap("3")
        recreateScreen()
        ui { check(activity.loadBook() == waiting && activity.checkDigits == "3") }
        tap("3")
        tap("Проверить ответ")
        ui {
            check(activity.loadBook() == Book() && activity.checkDigits.isEmpty())
            check(activity.page == Page.HOME && RingService.output == null)
        }
    }

    private fun choices() {
        val requested = mutableSetOf<Int>()
        var selected = -1
        val dialog = ui {
            activity.choiceSheet(
                "Шаблоны",
                4096,
                {
                    requested.add(it)
                    "Будильник $it"
                },
            ) { selected = it }
        }
        await { dialog.window?.decorView?.hasWindowFocus() == true }
        val rows = ui {
            val menu = dialog.window!!.decorView
            check(menu.find { it is TextView && it.text == "Отмена" } != null)
            val list = menu.find { it is ListView } as ListView
            check(list.count == 4096 && list.childCount in 1..16 && requested.size < 32)
            list.setSelectionFromTop(3000, 0)
            list
        }
        frame()
        ui {
            check(rows.firstVisiblePosition == 3000 && requested.size < 64)
            val first = rows.getChildAt(0) as TextView
            check(first.text == "Будильник 3000")
            rows.performItemClick(first, 3000, 3000L)
            check(selected == 3000 && !dialog.isShowing)
        }
        await { activity.hasWindowFocus() }
    }

    private fun list() {
        ui {
            activity.storeBook(Book(alarms = List(200) { Alarm(it + 1, minute = it * 5) }, nextId = 201))
            activity.render()
        }
        frame()
        val list = ui { root.find { it is ListView } as ListView }
        ui { check(list.count == 201 && list.childCount in 1..40) }
        for (index in 10..130 step 5) {
            ui { list.setSelectionFromTop(index, 0) }
            frame()
        }
        ui {
            check(list.firstVisiblePosition == 130)
            val book = activity.loadBook()
            val row = list.getChildAt(0)
            activity.storeBook(book.save(book.alarms[129].copy(title = "На учёбу")))
            activity.render()
            check(list.getChildAt(0) === row)
            check(row.find { it is TextView && it.text.toString() == "На учёбу" } != null)
        }
        frame()
        ui {
            check(list.firstVisiblePosition == 130)
            activity.edit(activity.loadBook().alarms[129])
        }
        frame()
        tap("Назад")
        await { (root.find { it is ListView } as? ListView)?.firstVisiblePosition == 130 }
    }
}
