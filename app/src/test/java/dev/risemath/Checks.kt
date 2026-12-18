package dev.risemath

import dev.risemath.audio.AlarmOutput
import dev.risemath.audio.Playback
import dev.risemath.audio.PlaybackPlatform
import dev.risemath.audio.PlayingTrack
import dev.risemath.audio.gainFor
import dev.risemath.data.BookCodec
import dev.risemath.data.NoTrackSpace
import dev.risemath.data.TrackFiles
import dev.risemath.data.isTrack
import dev.risemath.data.localizeSounds
import dev.risemath.data.migrateLegacy
import dev.risemath.data.playbackSources
import dev.risemath.data.usedSounds
import dev.risemath.domain.ALL_MISSIONS
import dev.risemath.domain.Alarm
import dev.risemath.domain.Book
import dev.risemath.domain.Deferred
import dev.risemath.domain.EVERY_DAY
import dev.risemath.domain.EventType
import dev.risemath.domain.HISTORY_LIMIT
import dev.risemath.domain.Journal
import dev.risemath.domain.Kind
import dev.risemath.domain.MAX_LATENESS
import dev.risemath.domain.MINUTE
import dev.risemath.domain.Outcome
import dev.risemath.domain.OutputState
import dev.risemath.domain.SKIP_DATE
import dev.risemath.domain.Session
import dev.risemath.domain.TRIAL_IDLE
import dev.risemath.domain.Task
import dev.risemath.domain.WEEKDAYS
import dev.risemath.domain.WEEKEND
import dev.risemath.domain.WakeCheck
import dev.risemath.domain.arithmetic
import dev.risemath.domain.audioTime
import dev.risemath.domain.changeDay
import dev.risemath.domain.clockText
import dev.risemath.domain.countdown
import dev.risemath.domain.durationText
import dev.risemath.domain.forDate
import dev.risemath.domain.localTime
import dev.risemath.domain.maxStartSecond
import dev.risemath.domain.newAlarm
import dev.risemath.domain.newOn
import dev.risemath.domain.nextAlarm
import dev.risemath.domain.onDate
import dev.risemath.domain.pauseUntil
import dev.risemath.domain.paused
import dev.risemath.domain.skipNext
import dev.risemath.domain.upcomingExceptions
import dev.risemath.domain.week
import dev.risemath.domain.widgetInfo
import dev.risemath.domain.withDays
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.math.abs
import kotlin.random.Random

private fun ms(s: String) = ZonedDateTime.parse(s).toInstant().toEpochMilli()

private val zone = ZoneId.of("Europe/Moscow")
private val morning = ms("2026-12-18T07:00+03:00")

fun checkTimes() {
    for (minute in 0..1439) {
        val hour = (minute / 60).toString().padStart(2, '0')
        val remainder = (minute % 60).toString().padStart(2, '0')
        check(clockText(minute) == "$hour:$remainder")
        check(audioTime(minute) == "${minute / 60}:$remainder")
    }
    check(countdown(-10L) == "0:00" && countdown(0L) == "0:00")
    check(countdown(1L) == "0:01" && countdown(1_000L) == "0:01")
    check(countdown(1001L) == "0:02" && countdown(59_999L) == "1:00")
    check(countdown(60_001L) == "1:01" && countdown(90 * MINUTE) == "90:00")
    fun checkNext(now: String, minute: Int, expected: String, days: Int = 0) {
        val actual = nextAlarm(minute, ZonedDateTime.parse(now), days)
        check(actual == ms(expected)) { "$now → $actual instead of $expected" }
    }

    checkNext("2026-12-17T06:59:59+03:00", 420, "2026-12-17T07:00+03:00")
    checkNext("2026-12-17T07:00+03:00", 420, "2026-12-18T07:00+03:00")
    checkNext("2026-12-17T23:10+03:00", 420, "2026-12-18T07:00+03:00")
    checkNext("2026-12-31T23:59+03:00", 0, "2027-01-01T00:00+03:00")
    checkNext("2028-02-28T23:59Z", 120, "2028-02-29T02:00Z")
    checkNext("2026-03-29T01:00+01:00[Europe/Berlin]", 150, "2026-03-29T03:30+02:00")
    checkNext("2026-10-25T02:55+02:00[Europe/Berlin]", 150, "2026-10-25T02:30+01:00")
    checkNext("2026-12-18T07:00+03:00", 420, "2026-12-21T07:00+03:00", WEEKDAYS)
    checkNext("2026-12-17T07:00+03:00", 420, "2026-12-19T07:00+03:00", WEEKEND)
    checkNext("2026-12-18T07:01+03:00", 420, "2026-12-25T07:00+03:00", 16)
    val friday = Alarm(7, 420, WEEKDAYS, morning)
    val skipped = friday.afterFire(morning, zone)
    val before = localTime(morning - 3600000, zone)
    check(skipped.copy(sound = "piano").edited(skipped, before).at == skipped.at)
    check(skipped.copy(minute = 421).edited(skipped, before).at == morning + MINUTE)
    check(skipped.copy(id = 8).edited(skipped, before).at == morning)
    val fallBack = Alarm(1, 150, EVERY_DAY, ms("2026-10-25T02:30+02:00"))
    check(fallBack.afterFire(fallBack.at, ZoneId.of("Europe/Berlin")).at == ms("2026-10-26T02:30+01:00"))
    check(runCatching { nextAlarm(-1) }.isFailure)
    check(runCatching { nextAlarm(1440) }.isFailure)
    check(runCatching { nextAlarm(0, days = 128) }.isFailure)
    for (days in 1..127) for (offset in 0..6) {
        val now = localTime(morning, zone).plusDays(offset.toLong())
        val at = localTime(nextAlarm(420, now, days), zone)
        check(at > now && at.hour == 7 && at.minute == 0)
        check((1 shl (at.dayOfWeek.value - 1)) and days != 0)
        var day = now.plusDays(1)
        while (day < at) {
            check((1 shl (day.dayOfWeek.value - 1)) and days == 0)
            day = day.plusDays(1)
        }
    }
    check(clockText(0) == "00:00")
    check(clockText(1439) == "23:59")
    check(durationText(45 * MINUTE) == "45 мин")
    check(durationText(60 * MINUTE + 2000) == "1 ч 1 мин")
    check(durationText(24 * 60 * MINUTE) == "1 д")
}

// Independent integer evaluator with operator precedence for generated equations.
private class Evaluator(src: String) {
    private val chars = src.replace(" ", "")
    private var pos = 0

    private fun consume(c: Char): Boolean {
        if (chars.getOrNull(pos) != c) return false
        pos++
        return true
    }

    private fun atom(): Int {
        if (consume('(')) return add().also { check(consume(')')) }
        val start = pos
        while (chars.getOrNull(pos)?.isDigit() == true) pos++
        return chars.substring(start, pos).toInt()
    }

    private fun product(): Int {
        var value = atom()
        while (true) when {
            consume('×') -> value *= atom()
            consume('÷') -> {
                val n = atom()
                check(n != 0 && value % n == 0)
                value /= n
            }
            else -> return value
        }
    }

    private fun add(): Int {
        var value = product()
        while (true) when {
            consume('+') -> value += product()
            consume('−') -> value -= product()
            else -> return value
        }
    }

    fun eval() = add().also { check(pos == chars.length) }
}

fun checkProblems() {
    val random = Random(42)
    for (level in 0..3) repeat(2500) {
        val task = arithmetic(level, random)
        val answer = task.answer.toInt()
        check(answer in 0..999)
        val parts = task.prompt.replace("?", task.answer).split('=')
        val expected = if (parts.size == 2) Evaluator(parts.last()).eval() else answer
        check(Evaluator(parts.first()).eval() == expected) { task }
        check(task.accepts(task.answer))
        check(!task.accepts((answer + 1).toString()) && !task.accepts(""))
        val memory = Alarm(1, level = level, missions = 2).task(0, random)
        check(memory.answer.toSet().size == 3 + level)
        check(memory.answer.all { it in '0'..'8' })
        check(memory.accepts(memory.answer.reversed()))
        check(!memory.accepts(memory.answer.take(2)))
        val words = Alarm(1, level = level, missions = 4).task(0, random)
        check(words.answer.split(' ').size >= level + 3)
        check(words.accepts(words.answer) && !words.accepts(words.answer.reversed()))
    }
}

private fun Book.solve(now: Long): Book {
    var book = this
    val current = checkNotNull(current)
    for (i in current.done until current.alarm.count) {
        val step = checkNotNull(book.current)
        check(step.done == i && step.alarm == current.alarm)
        check(book.answer("", now) == book)
        check(book.answer("wrong", now) == book)
        book = book.answer(step.task.answer, now)
        check(BookCodec.decode(BookCodec.encode(book)) == book)
    }
    return book
}

fun checkSessions() {
    check(ALL_MISSIONS == 127 && Integer.bitCount(ALL_MISSIONS) == Kind.values().size)
    for (level in 0..3) for (missions in 1..ALL_MISSIONS) for (count in Integer.bitCount(missions)..10) {
        val alarm = Alarm(13, level = level, count = count, missions = missions, at = morning)
        val book = Book().save(alarm)
        check(book.nextId == 14)
        check(book.due(morning - 1, zone) == book)
        val rehearsal = book.test(alarm)
        check(rehearsal.stopTest() == book)
        check(rehearsal.solve(morning - 1) == book)
        val real = rehearsal.due(morning, zone)
        check(real.current?.test == false && real.nextRing == null)
        check(real.test(alarm) == real && real.due(morning, zone) == real)
        check(real.stopTest() == real)
        check(real.solve(morning).current == null)
    }
    val a = Alarm(1, days = WEEKDAYS, at = morning, title = "Смена", count = 1)
    val b = Alarm(2, at = morning, title = "Врач", missions = 7)
    val both = Book().save(a).save(b).due(morning, zone)
    check(both.alarms.size == 2 && both.sessions.size == 2)
    check(both.nextRing == ms("2026-12-21T07:00+03:00"))
    check(both.solve(morning).current?.alarm == b)
    check(both.solve(morning).solve(morning).sessions.isEmpty())
    check(Book().save(a).delete(a.id).due(morning, zone).current == null)
    val missed = Book().save(a).save(b).due(morning + 61 * MINUTE, zone)
    check(missed.current == null && missed.nextRing == both.nextRing)
    check(
        Book().save(a).changeZone(ZonedDateTime.parse("2026-12-17T19:00+05:00")).nextRing ==
            ms("2026-12-18T07:00+05:00"),
    )
}

fun checkFollowUps() {
    val a = Alarm(1, at = morning, checkMinutes = 3, snooze = 5)
    val book = Book().save(a)
    check(book.test(a).solve(morning - 1).checks.isEmpty())
    val initial = book.due(morning, zone)
    val snoozed = initial.snooze(morning)
    check(snoozed.current == null && snoozed.nextRing == morning + 5 * MINUTE)
    check(snoozed.delete(1).nextRing == null)
    val resumed = snoozed.due(morning + 5 * MINUTE, zone)
    check(resumed.current?.deferred == true)
    check(resumed.snooze(morning + 5 * MINUTE) == resumed)
    check(BookCodec.decode(BookCodec.encode(snoozed)) == snoozed)
    val waiting = initial.solve(morning)
    val check = waiting.checks.single()
    check(check.starts == morning + 3 * MINUTE)
    check(waiting.nextRing == morning + 4 * MINUTE)
    check(waiting.confirm(1, check.starts, check.starts - 1) == waiting)
    check(waiting.confirm(1, check.starts, check.end) == waiting)
    check(waiting.confirm(1, check.starts - 1, check.starts) == waiting)
    check(waiting.confirm(1, check.starts, check.end - 1).nextRing == null)
    check(waiting.delete(1).nextRing == null)
    val again = waiting.due(check.end, zone)
    check(again.current?.alarm?.id == a.id && again.checks.isEmpty())
    check(again.solve(check.end).checks.size == 1)
    val other = Alarm(2, at = morning + MINUTE)
    check(waiting.save(other).nextRing == other.at)
    check(waiting.save(other).due(other.at, zone).solve(other.at).checks == waiting.checks)
}

fun checkPersistence() {
    check(migrateLegacy(emptyMap<String, Any>()) == Book())
    val legacy = mapOf("minute" to 530, "at" to morning, "count" to 5, "level" to 2)
    val migrated = migrateLegacy(legacy)
    check(migrated.alarms.single() == Alarm(1, 530, at = morning, count = 5, level = 2))
    val prefs = mapOf<String, Any>("minute" to 530, "at" to morning, "count" to 5, "level" to 2)
    check(migrateLegacy(prefs) == migrated)
    val interrupted = migrateLegacy(legacy + mapOf("question" to "5 × 7", "answer" to 35, "done" to 2))
    check(interrupted.current?.done == 2)
    check(interrupted.answer("35", morning).current?.done == 3)
    val custom = Alarm(
        2,
        days = WEEKEND,
        title = "Выходной 😴",
        sound = "content://media/1",
        soundName = "Первая песня",
        vibrate = false,
        volume = 65,
        fade = 120,
        checkMinutes = 5,
        snooze = 10,
    )
    val full = interrupted.save(custom)
    check(BookCodec.decode(BookCodec.encode(full)) == full)
    check(full.delete(2).nextId == 3)
}

fun checkSound() {
    check(gainFor(100, 0, 0, false) == 1f)
    check(gainFor(100, 0, 0, true) == 0.25f)
    for (volume in 5..100 step 5) for (duration in listOf(15, 30, 60, 120)) {
        var last = 0f
        for (elapsed in 0..duration * 1100 step 100) {
            val normal = gainFor(volume, duration, elapsed.toLong(), false)
            val quiet = gainFor(volume, duration, elapsed.toLong(), true)
            check(normal > 0 && normal >= last && normal <= volume / 100f)
            check(quiet == normal / 4f)
            last = normal
        }
        check(last == volume / 100f)
    }
}

fun checkWidget() {
    val alarm = Alarm(9, at = morning, checkMinutes = 3, snooze = 5, count = 1)
    val book = Book().save(alarm)
    check(!Book().widgetInfo(zone).active)
    check(book.widgetInfo(zone).time == "07:00")
    check(book.test(alarm).widgetInfo(zone) == book.widgetInfo(zone))
    val ringing = book.due(morning, zone)
    check(ringing.widgetInfo(zone).label == "Идёт звонок")
    val snoozed = ringing.snooze(morning)
    check(snoozed.widgetInfo(zone).time == "07:05")
    val waiting = ringing.solve(morning)
    check(waiting.widgetInfo(zone).time == "07:03")
    check(waiting.widgetInfo(zone).label == "Проверка")
    check(!waiting.confirm(9, morning + MINUTE * 3, morning + MINUTE * 3).widgetInfo(zone).active)
    check(book.save(alarm.copy(id = 10, at = morning - MINUTE)).widgetInfo(zone).time == "06:59")
}

fun checkYear() {
    // Simulate one calendar year including both DST changes, weekends, overlapping
    // appointments and a serialized process restart between each pair of alarms.
    val berlin = ZoneId.of("Europe/Berlin")
    val start = ZonedDateTime.of(2026, 1, 1, 0, 0, 0, 0, berlin)
    val end = start.plusYears(1).toInstant().toEpochMilli()
    var book = Book()
    val schedule = listOf(
        Alarm(1, 150, EVERY_DAY, count = 1),
        Alarm(2, 420, WEEKDAYS, count = 1, missions = 2),
        Alarm(3, 540, WEEKEND, count = 1, missions = 4),
        Alarm(4, 420, 1, count = 1),
    )
    for (alarm in schedule) book = book.save(alarm.enable(start))
    val dates = mutableSetOf<Pair<Int, java.time.LocalDate>>()
    var last = start.toInstant().toEpochMilli()
    while (true) {
        val at = checkNotNull(book.nextRing)
        if (at >= end) break
        check(at > last)
        last = at
        book = book.due(at, berlin)
        check(book.current != null)
        while (book.current != null) {
            val current = checkNotNull(book.current)
            val date = localTime(at, berlin).toLocalDate()
            check(dates.add(current.alarm.id to date))
            check(current.alarm.days and (1 shl (date.dayOfWeek.value - 1)) != 0)
            book = book.answer(current.task.answer, at)
        }
        book = BookCodec.decode(BookCodec.encode(book))
    }
    for (day in 0L until 365L) {
        val date = start.toLocalDate().plusDays(day)
        for (alarm in schedule) {
            val expected = alarm.days and (1 shl (date.dayOfWeek.value - 1)) != 0
            check(((alarm.id to date) in dates) == expected)
        }
    }
    check(dates.size == 782)
}

fun main(args: Array<String>) {
    checkWaveforms()
    checkWakeQuestions()
    args.firstOrNull()?.let { checkWaveFiles(java.io.File(it)) }
    checkTimes()
    checkProblems()
    checkSessions()
    checkFollowUps()
    checkPersistence()
    checkSound()
    checkTracks()
    checkPlayback()
    checkVersion22()
    checkVersion23()
    checkVersion24()
    checkExceptions()
    checkCalendar()
    checkCalendarWindows()
    checkOrder()
    checkSeries()
    checkSums()
    checkComparisons()
    checkQuick()
    checkTrialSafety()
    checkWidget()
    checkYear()
    checkJournal()
    checkArchive()
    println("OK — PCM analysis, 127 weekly schedules, 508 week previews, 508 exception schedules, date and pause, 10,000 equations, memory, words, 10000 order grids, 10000 series, 10000 sum grids, 10000 comparisons, 127 mission combinations, quick timers, snooze, checks, 1000 math wake checks, v1-v4 migration, audio levels, track import, 1000 track switches, fallback, cancellation, widget, 782 scheduled alarms across 2026, bounded ring journal, backup, restore, rejected archives")
}

fun checkTracks() {
    val directory = java.nio.file.Files.createTempDirectory("rise-track-test").toFile()
    try {
        val files = TrackFiles(directory)
        val data = Random(53).nextBytes(825_999)
        val original = java.io.File(directory, "my-original.ogg").apply { writeBytes(data) }
        val key = original.inputStream().use { source ->
            files.store(source) { check(it.readBytes().contentEquals(data)) }
        }
        check(key.isTrack() && key.length == 70)
        check(key == files.store(data.inputStream()) { })
        check(directory.listFiles()!!.size == 2)
        check(original.delete())
        check(files.file(key).readBytes().contentEquals(data))
        check(playbackSources(key, false) == listOf(key, "chime"))
        check(playbackSources(key, true) == listOf(key))
        check(playbackSources("piano", false).first() == "piano")
        check(playbackSources("chime", false) == listOf("chime"))
        for (invalid in listOf("../alarm", "local:../xx", "local:" + "a".repeat(63), key + "1", "default", "")) {
            check(runCatching { files.file(invalid) }.isFailure)
        }
        check(runCatching { files.store(byteArrayOf().inputStream()) {} }.isFailure)
        val almostFull = TrackFiles(directory) { data.size.toLong() - 1 }
        check(runCatching { almostFull.store(data.inputStream()) { } }.exceptionOrNull() is NoTrackSpace)
        check(runCatching { files.store(data.inputStream()) { error("Bad codec") } }.isFailure)
        var calls = 0
        check(runCatching { files.store(data.inputStream(), { ++calls == 5 }) {} }.isFailure)
        check(calls == 5)
        check(files.file(key).readBytes().contentEquals(data))
        check(directory.listFiles()!!.size == 1)
        val second = files.store(byteArrayOf(1, 2, 3).inputStream()) { }
        check(second != key)
        val old = Alarm(1, at = morning, sound = "content://music/10", snooze = 5, checkMinutes = 3)
        val book = Book().save(old)
        val mapping = mapOf(old.sound to key)
        val ringing = book.due(morning, zone)
        val custom = old.copy(sound = key)
        check(book.localizeSounds(mapping).alarms.single() == custom)
        val active = ringing.localizeSounds(mapping)
        check(active.current!!.alarm == custom)
        check(BookCodec.decode(BookCodec.encode(active)) == active)
        check(active.answer("wrong", morning) == active)
        check(active.delete(1).usedSounds() == setOf(key))
        val checking = ringing.solve(morning).localizeSounds(mapping).save(old.copy(sound = second, at = 0))
        check(checking.checks.single().alarm == custom)
        val later = ringing.snooze(morning).localizeSounds(mapping).save(old.copy(sound = second, at = 0))
        check(later.deferred.single().alarm == custom)
        check(checking.usedSounds() == setOf(key, second) && later.usedSounds() == checking.usedSounds())
        files.prune(checking.usedSounds())
        check(directory.listFiles()!!.size == 2)
        val confirmation = checking.checks.single()
        files.prune(checking.confirm(1, confirmation.starts, confirmation.starts).usedSounds())
        check(files.file(second).isFile && !files.file(key).exists())
        files.prune(emptySet(), 0)
        check(files.file(second).isFile)
        files.prune(emptySet())
        check(directory.listFiles()!!.isEmpty())
    } finally {
        directory.deleteRecursively()
    }
}

private class TestVoice(val key: String, var level: Int, val fade: Int, val startSecond: Int) : PlayingTrack {
    lateinit var ready: () -> Unit
    lateinit var fail: () -> Unit
    var closed = false
    var quiet = false

    override fun play(ready: () -> Unit, error: () -> Unit) {
        this.ready = ready
        this.fail = error
    }

    override fun volume(percent: Int) {
        check(!closed)
        level = percent
    }

    override fun attenuate(enabled: Boolean) {
        check(!closed)
        quiet = enabled
    }

    override fun close() {
        check(!closed)
        closed = true
    }
}

private class TestSound : PlaybackPlatform {
    private data class Event(val at: Long, val action: () -> Unit)

    private var now = 0L
    private val pending = mutableListOf<Event>()
    var held = false
    val voices = mutableListOf<TestVoice>()
    val last get() = voices.last()

    override fun focus(hold: Boolean) {
        check(held != hold)
        held = hold
    }

    override fun track(key: String, volume: Int, fade: Int, startSecond: Int): PlayingTrack {
        check(held && voices.lastOrNull()?.closed != false)
        return TestVoice(key, volume, fade, startSecond).also(voices::add)
    }

    override fun after(ms: Long, callback: () -> Unit): () -> Unit {
        val event = Event(now + ms, callback)
        pending.add(event)
        return { pending.remove(event) }
    }

    fun advance(ms: Long) {
        val target = now + ms
        while (true) {
            val next = pending.minByOrNull { it.at } ?: break
            if (next.at > target) break
            now = next.at
            pending.remove(next)
            next.action()
        }
        now = target
    }

    fun idle() = !held && pending.isEmpty() && voices.all { it.closed }
}

fun checkPlayback() {
    val fake = TestSound()
    val player = Playback(fake)
    val a = Alarm(1, sound = "piano", soundName = "Рассвет", fade = 15, volume = 65)
    val report = AlarmOutput(a, test = true)
    check(report.matches(Session(a, test = true)) && !report.matches(Session(a)))
    check(!report.matches(Session(a.copy(id = 2), test = true)))
    check(report.message(false).contains(a.soundName))
    val playing = report.started(a.sound)
    check(playing.state == OutputState.PLAYING && playing.message(false).contains("Рассвет"))
    check(playing.message(true).contains("нуле"))
    check(report.copy(state = OutputState.FAILED).message(true).startsWith("Нет звука"))
    val started = mutableListOf<String>()
    var errors = 0

    fun play(alarm: Alarm, preview: Boolean = false) =
        player.start(alarm, preview, { started += it }, { errors++ })

    play(a, preview = true)
    check(fake.last.fade == 0 && fake.last.level == 65)
    fake.last.fail()
    check(errors == 1 && fake.idle() && started.isEmpty())

    play(a)
    val stuck = fake.last
    check(stuck.fade == 15)
    fake.advance(4999)
    check(!stuck.closed)
    player.volume(55)
    player.soften()
    fake.advance(1)
    val backup = fake.last
    check(stuck.closed && backup.key == "chime" && backup.fade == 0 && backup.level == 55 && backup.quiet)
    stuck.fail()
    stuck.ready()
    check(started.isEmpty() && fake.last == backup)
    backup.ready()
    backup.ready()
    check(started == listOf("chime"))
    check(report.started(started.single()).state == OutputState.BACKUP)
    check(report.started(started.single()).message(false).contains("запасной"))
    check(AlarmOutput(a.copy(sound = "chime"), false).started("chime").state == OutputState.PLAYING)
    fake.advance(7000)
    player.soften()
    fake.advance(7999)
    check(backup.quiet)
    fake.advance(1)
    check(!backup.quiet)
    player.stop()
    player.stop()
    check(fake.idle())

    play(a)
    fake.last.ready()
    fake.last.fail()
    check(fake.last.key == "chime")
    fake.advance(5000)
    check(errors == 2 && fake.idle())
    play(a.copy(sound = "chime"))
    fake.last.fail()
    check(errors == 3 && fake.idle())
    val marker = started.size
    repeat(1000) { i ->
        play(a.copy(sound = "song-$i"), true)
        fake.advance(37)
    }
    for (v in fake.voices.dropLast(1).shuffled(Random(81))) {
        v.fail()
        v.ready()
    }
    check(!fake.last.closed && started.size == marker && errors == 3)
    fake.last.ready()
    fake.advance(20_000)
    check(started.last() == "song-999" && fake.held && !fake.last.closed)
    player.soften()
    player.stop()
    fake.advance(15_000)
    fake.last.fail()
    check(errors == 3 && fake.idle())
}

fun checkVersion22() {
    // Produced by the 2.2 codec. Contains two schedules, a half-solved task,
    // a pending wake check and a snoozed alarm.
    val snapshot = "AAAAAQAAAAQAAAACAAAAAQAAAeUAAAAfAAABoxhcUAAADNCf0L7QtNGK0ZHQvAAFcGlhbm8ADtCg0LDRgdGB0LLQtdGCAAAAQQAAAB4BAAAABwAAAAIAAAAFAAAAAwAAAAoAAAACAAACWAAAAAAAAAAAAAAAAAAI0JTQtdC70LAAEWNvbnRlbnQ6Ly9tZWRpYS8xAA/QnNC+0Lkg0YLRgNC10LoAAABLAAAAAAAAAAABAAAAAQAAAAIAAAABAAAABQAAAAEAAAACAAACWAAAAAAAAAAAAAAAAAAI0JTQtdC70LAAEWNvbnRlbnQ6Ly9tZWRpYS8xAA/QnNC+0Lkg0YLRgNC10LoAAABLAAAAAAAAAAABAAAAAQAAAAIAAAABAAAABQAAAAAAAQAETUFUSAAGNiDDlyAzAAIxOAAAAAEAAAABAAAB5QAAAB8AAAGjGFxQAAAM0J/QvtC00YrRkdC8AAVwaWFubwAO0KDQsNGB0YHQstC10YIAAABBAAAAHgEAAAAHAAAAAgAAAAUAAAADAAAACgAAAYcnzaAAAAAAAQAAAAIAAAJYAAAAAAAAAAAAAAAAAAjQlNC10LvQsAARY29udGVudDovL21lZGlhLzEAD9Cc0L7QuSDRgtGA0LXQugAAAEsAAAAAAAAAAAEAAAABAAAAAgAAAAEAAAAFAAABhyfSM+A="
    val first = Alarm(
        1,
        485,
        WEEKDAYS,
        1800000000000L,
        "Подъём",
        "piano",
        "Рассвет",
        65,
        30,
        true,
        7,
        2,
        5,
        3,
        10,
    )
    val second = Alarm(2, 600, 0, 0, "Дела", "content://media/1", "Мой трек", 75, 0, false, 1, 1, 2, 1, 5)
    val ringing = Session(second, done = 1, task = Task(Kind.MATH, "6 × 3", "18"))
    val expected = Book(
        listOf(first, second),
        listOf(ringing),
        listOf(WakeCheck(first, 1680000000000L)),
        listOf(Deferred(second, 1680000300000L)),
        4,
    )
    check(BookCodec.decode(snapshot) == expected)
    check(BookCodec.decode(BookCodec.encode(expected)) == expected)
    val song = first.copy(startSecond = 67, durationMs = 196_670, sound = "local:" + "d".repeat(64))
    val updated = expected.save(song)
    check(BookCodec.decode(BookCodec.encode(updated)) == updated)
    check(updated.checks.single().alarm == first)
    val backend = TestSound()
    val player = Playback(backend)
    for (preview in listOf(true, false)) {
        player.start(song, preview)
        check(backend.last.startSecond == 67)
        check(backend.last.fade == if (preview) 0 else song.fade)
        backend.last.fail()
        if (!preview) check(backend.last.startSecond == 0 && backend.last.key == "chime")
        player.stop()
        check(backend.idle())
    }
    check(maxStartSecond(0) == 0 && maxStartSecond(-1) == 0 && maxStartSecond(1999) == 0)
    check(maxStartSecond(302_222) == 300)
    check(audioTime(0) == "0:00" && audioTime(125) == "2:05")
}

fun checkQuick() {
    val berlin = ZoneId.of("Europe/Berlin")
    val now = localTime(morning - 4 * MINUTE, zone)
    val regular = Alarm(
        1,
        days = WEEKDAYS,
        at = morning,
        sound = "local:" + "1".repeat(64),
        soundName = "Песня",
        volume = 60,
        fade = 15,
        missions = 15,
        count = 4,
        startSecond = 20,
        durationMs = 90_000,
        checkMinutes = 3,
        snooze = 5,
    )
    val original = Book().save(regular)
    val trial = regular.trialInOneMinute(original.nextId).edited(null, now)
    check(trial.at == morning - 3 * MINUTE && trial.quickMinutes == 1)
    check(trial.sound == regular.sound && trial.startSecond == 20 && trial.fade == 15 && trial.volume == 60)
    check(trial.level == regular.level && trial.missions == 15 && trial.count == 4)
    check(trial.days == 0 && trial.snooze == 0 && trial.checkMinutes == 0)
    val scheduled = original.save(trial)
    check(scheduled.delete(trial.id).nextRing == morning)
    val during = scheduled.due(trial.at, zone)
    check(during.current?.test == false && during.current?.alarm == trial)
    check(during.alarms == original.alarms && during.nextRing == morning)
    val completed = during.solve(trial.at + 15_000)
    check(completed.alarms == original.alarms && completed.checks.isEmpty() && completed.nextRing == morning)
    val collision = original.save(trial.copy(at = morning)).due(morning, zone)
    check(collision.sessions.size == 2 && collision.current?.alarm == regular)
    val before = listOf(
        "2026-03-29T01:58:58.741+01:00[Europe/Berlin]",
        "2026-10-25T02:58:58.332+02:00[Europe/Berlin]",
        "2026-12-31T23:59:59.321+01:00[Europe/Berlin]",
    )
    for (stamp in before) for (minutes in listOf(1, 5, 10, 15, 20, 30, 45, 60, 90)) {
        val start = ZonedDateTime.parse(stamp)
        val quick = Alarm(7, quickMinutes = minutes, count = 1).edited(null, start)
        val target = start.toInstant().toEpochMilli() + minutes * MINUTE
        check(quick.at == target)
        val expected = localTime(target, berlin)
        check(quick.minute == expected.hour * 60 + expected.minute)
        val book = Book().save(quick)
        check(BookCodec.decode(BookCodec.encode(book)) == book)
        val afterFlight = book.changeZone(start.withZoneSameInstant(zone))
        check(afterFlight.nextRing == target)
        check(afterFlight.widgetInfo(zone).time == clockText(afterFlight.alarms.single().minute))
        check(book.due(target - 1, berlin) == book)
        val ring = book.due(target, berlin)
        check(ring.alarms.isEmpty() && ring.current?.alarm == quick)
        check(ring.solve(target) == Book(nextId = 8))
        check(book.due(target + 61 * MINUTE, berlin) == Book(nextId = 8))
    }
}

fun checkOrder() {
    val random = Random(87)
    for (level in 0..3) repeat(2500) {
        val task = Alarm(2, missions = 8, level = level).task(0, random)
        val shown = task.prompt.split(' ').map(String::toInt)
        val sorted = if (level == 3) shown.sortedDescending() else shown.sorted()
        check(task.kind == Kind.ORDER && shown.size == if (level == 0) 6 else 9)
        check(shown.distinct().size == shown.size && shown != sorted)
        check(task.accepts(sorted.joinToString(" ")))
        check(!task.accepts(task.prompt))
    }
}

fun checkCalendar() {
    val now = ZonedDateTime.parse("2026-12-18T07:15:33+03:00[Europe/Moscow]")
    val today = now.toLocalDate()
    val tomorrow = today.plusDays(1)
    val friday = today.plusWeeks(1)
    val regular = Alarm(
        1,
        days = WEEKDAYS,
        title = "Ранний подъём",
        missions = 7,
        level = 2,
        sound = "piano",
        fade = 30,
        checkMinutes = 3,
        snooze = 5,
    ).enable(now)
    check(regular.at == ms("2026-12-21T07:00+03:00"))
    val single = Alarm(2, 500).forDate(friday).enable(now)
    check(single.at == ms("2026-12-25T08:20+03:00"))
    check(single.afterFire(single.at, zone) == single.copy(at = 0))
    check(!single.forDate(today.minusDays(1)).enable(now).enabled)
    check(!single.copy(minute = 435).forDate(today).enable(now).enabled)
    check(single.copy(minute = 436).forDate(today).enable(now).at == ms("2026-12-18T07:16+03:00"))
    check(single.forDate(tomorrow).edited(single, now).at == ms("2026-12-19T08:20+03:00"))
    check(single.withDays(WEEKEND).date == null)
    val skipped = regular.skipNext(now)
    check(skipped.paused(today) && skipped.at == ms("2026-12-22T07:00+03:00"))
    check(skipped.copy(sound = "dew").edited(skipped, now).at == skipped.at)
    check(skipped.copy(resumeOn = null).edited(skipped, now) == regular)
    check(skipped.withDays(0).resumeOn == null)
    val paused = regular.pauseUntil(friday.plusDays(1), now)
    check(paused.at == ms("2026-12-28T07:00+03:00"))
    check(paused.afterFire(paused.at, zone).resumeOn == null)
    val book = Book().save(paused).save(single).copy(templateId = 1)
    check(BookCodec.decode(BookCodec.encode(book)) == book)
    check(book.newAlarm() == regular.copy(id = 3, title = "", days = 0, at = 0))
    check(book.delete(1).newAlarm() == Alarm(3))
    check(book.newOn(today.minusDays(1), now) == null)
    check(book.newOn(today, now)?.minute == 440)
    check(book.newOn(today, now.withHour(23).withMinute(59)) == null)
    check(book.newOn(friday, now)?.date == friday)
    val east = now.withZoneSameInstant(ZoneId.of("Asia/Tokyo"))
    val moved = book.changeZone(east)
    check(moved.alarms[0].at == ms("2026-12-28T07:00+09:00"))
    check(moved.alarms[1].at == ms("2026-12-25T08:20+09:00"))
    check(!Book().save(single.forDate(today).enable(now)).changeZone(east).alarms[0].enabled)
    check(book.week(now).all { it.events.isEmpty() })
    val monday = regular.at
    val plan = Book().save(regular).save(single.forDate(tomorrow).enable(now))
        .copy(
            deferred = listOf(Deferred(single, monday + 10 * MINUTE)),
            checks = listOf(WakeCheck(regular, monday + 2 * MINUTE)),
        ).week(now)
    check(plan.size == 7 && plan.first().day == today && plan.last().day == today.plusDays(6))
    check(plan[1].events.single().at == ms("2026-12-19T08:20+03:00"))
    check(plan[3].events.map { it.type } == listOf(EventType.NORMAL, EventType.CHECK, EventType.SNOOZED))
    check(plan.sumOf { it.events.size } == 7)
    val berlin = ZoneId.of("Europe/Berlin")
    val spring = ZonedDateTime.of(2026, 3, 27, 8, 0, 0, 0, berlin)
    val fall = ZonedDateTime.of(2026, 10, 23, 8, 0, 0, 0, berlin)
    for (anchor in listOf(spring, fall, now, now.plusDays(11))) for (mask in 1..127) {
        val daily = Alarm(1, 150, mask, count = 1).enable(anchor)
        var replay = Book().save(daily)
        val week = replay.week(anchor)
        val expected = week.flatMap { it.events }.map { it.at }
        val fired = mutableListOf<Long>()
        val end = anchor.toLocalDate().plusDays(7).atStartOfDay(anchor.zone).toInstant().toEpochMilli()
        while (replay.nextRing!! < end) {
            val at = replay.nextRing!!
            fired.add(at)
            replay = replay.due(at, anchor.zone).solve(at)
        }
        check(fired == expected && week.all { it.events.size <= 1 }) { "$mask $anchor" }
    }
}

fun checkVersion23() {
    val text = "AAAAAgAAAAYAAAACAAAABAAAAaQAAAAfAAABoxhcUAAADNCU0L7RgNC+0LPQsABGbG9jYWw6YWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYQAO0KDQsNGB0YHQstC10YIAAABQAAAAHgEAAAAPAAAAAgAAAAUAAAAFAAAACgAAAE4AAwY4AAAAAAAAAAUAAAGkAAAAAAAAAZwcOKQAAB3Qn9GA0L7QstC10YDQutCwINC30LLQvtC90LrQsABGbG9jYWw6YWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYQAO0KDQsNGB0YHQstC10YIAAABQAAAAHgEAAAAPAAAAAgAAAAUAAAAAAAAAAAAAAE4AAwY4AAAAAQAAAAEAAAAEAAABpAAAAB8AAAGjGFxQAAAM0JTQvtGA0L7Qs9CwAEZsb2NhbDphYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhAA7QoNCw0YHRgdCy0LXRggAAAFAAAAAeAQAAAA8AAAACAAAABQAAAAUAAAAKAAAATgADBjgAAAAAAAAAAAADAAVPUkRFUgALNiAxIDQgMiAzIDUACzEgMiAzIDQgNSA2AAAAAQAAAAQAAAGkAAAAHwAAAaMYXFAAAAzQlNC+0YDQvtCz0LAARmxvY2FsOmFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWEADtCg0LDRgdGB0LLQtdGCAAAAUAAAAB4BAAAADwAAAAIAAAAFAAAABQAAAAoAAABOAAMGOAAAAAAAAAGJe9mEAAAAAAEAAAAEAAABpAAAAB8AAAGjGFxQAAAM0JTQvtGA0L7Qs9CwAEZsb2NhbDphYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhYWFhAA7QoNCw0YHRgdCy0LXRggAAAFAAAAAeAQAAAA8AAAACAAAABQAAAAUAAAAKAAAATgADBjgAAAAAAAABi8/laAA="
    val old = Alarm(
        4,
        420,
        WEEKDAYS,
        1800000000000L,
        "Дорога",
        "local:" + "a".repeat(64),
        "Рассвет",
        80,
        30,
        true,
        15,
        2,
        5,
        5,
        10,
        78,
        198_200,
    )
    val quick = old.trialInOneMinute(5).copy(at = 1770000000000L)
    val session = Session(old, done = 3, task = Task(Kind.ORDER, "6 1 4 2 3 5", "1 2 3 4 5 6"))
    val expected = Book(
        listOf(old, quick),
        listOf(session),
        listOf(WakeCheck(old, 1690000000000L)),
        listOf(Deferred(old, 1700000000000L)),
        6,
    )
    check(BookCodec.decode(text) == expected)
    check(BookCodec.decode(BookCodec.encode(expected)) == expected)
}

fun checkSeries() {
    val random = Random(197)
    for (level in 0..3) repeat(2500) {
        val task = Alarm(3, missions = 16, level = level).task(0, random)
        check(task.kind == Kind.SERIES && task.prompt.count { it == '?' } == 1)
        val numbers = task.prompt.replace("?", task.answer).split(' ').map(String::toInt)
        check(numbers.size == if (level == 3) 6 else 5)
        check(numbers.all { it in 1..999 } && numbers.distinct().size == numbers.size)
        val gaps = numbers.zipWithNext { a, b -> b - a }
        when (level) {
            0 -> check(gaps.toSet().size == 1 && gaps.first() > 0)
            1 -> check(gaps.toSet().size == 1 && gaps.first() < 0)
            2 -> check(listOf(2, 3).any { m -> numbers.zipWithNext().all { (a, b) -> a * m == b } })
            3 -> {
                val second = gaps.zipWithNext { a, b -> b - a }
                check(second.toSet().size == 1 && second.first() > 0)
            }
        }
        check(task.accepts(task.answer) && !task.accepts((task.answer.toInt() + 1).toString()))
    }
}

fun checkJournal() {
    val now = ms("2026-12-18T07:30:00+03:00")
    val time = 10 * MINUTE
    val zone = ZoneId.of("Europe/Moscow")
    val alarm = Alarm(
        4,
        title = "private-label",
        sound = "content://private-uri",
        soundName = "private-song",
        at = now,
        count = 3,
        volume = 65,
        snooze = 5,
    )
    val session = Session(alarm)
    val trial = session.copy(test = true)
    val empty = Journal()
    check(empty.start(trial, now, time) == empty)
    val first = empty.start(session, now, time, zone)
    check(first.entries.single().local.hour == 7)
    check(first.start(session.copy(done = 1), now + 5000, time + 5000) == first)
    check(first.sound(trial, OutputState.BACKUP, 0) == first)
    check(first.finish(trial, false, now + 100, time + 100) == first)
    val sound = first.sound(session, OutputState.PLAYING, 60).sound(session, OutputState.BACKUP, 0)
    val snoozed = sound.finish(session, true, now + 7000, time + 7000)
    val entry = snoozed.entries.single()
    check(entry.output == OutputState.BACKUP && entry.systemVolume == 0 && entry.alarmVolume == 65)
    check(entry.result == Outcome.SNOOZED && entry.snooze == 5 && entry.duration == 7000L)
    check(snoozed.sound(session, OutputState.PLAYING, 75) == snoozed)
    val other = session.copy(deferred = true)
    val resumed = snoozed.start(other, now + 5 * MINUTE, time + 5 * MINUTE, zone)
        .sound(other, OutputState.PLAYING, 75)
        .finish(other, false, now - 7 * MINUTE, time + 5 * MINUTE + 14500)
    check(resumed.entries.size == 2 && resumed.entries.first().repeat)
    check(resumed.entries.first().duration == 14500L && resumed.entries.first().result == Outcome.SOLVED)
    val restarted = first.finish(session, false, now + 12000, 3000)
    check(restarted.entries.single().duration == 12000L)
    val late = Book(
        alarms = listOf(alarm, alarm.copy(id = 5, at = 0)),
        checks = listOf(WakeCheck(alarm.copy(id = 9), now - 2 * MINUTE)),
        deferred = listOf(Deferred(alarm.copy(id = 6), now - 500)),
    )
    check(empty.missed(late, now + MAX_LATENESS, zone).entries.map { it.id } == listOf(6, 9))
    val missed = empty.missed(late, now + MAX_LATENESS + 1, zone)
    check(missed.entries.map { it.id } == listOf(4, 6, 9))
    check(missed.entries.all { it.result == Outcome.MISSED })
    check(missed == missed.missed(late, now + MAX_LATENESS + 1, zone))
    val text = resumed.encode()
    check("private" !in text && "content:" !in text)
    check(Journal.decode(text) == resumed && Journal.decode("bad\n" + text) == resumed)
    check(Journal.decode("") == empty && Journal.decode(null) == empty)
    var events = resumed
    repeat(200) { n ->
        val s = Session(alarm.copy(id = 100 + n, count = 1))
        events = events.start(s, now + n * MINUTE, time + n * MINUTE, zone)
            .sound(s, if (n % 2 == 0) OutputState.PLAYING else OutputState.FAILED, n % 101)
            .finish(s, false, now + n * MINUTE + 5000, time + n * MINUTE + 5000)
        check(events.entries.size <= HISTORY_LIMIT && Journal.decode(events.encode()) == events)
    }
    check(events.entries.map { it.id } == (299 downTo 270).toList())
}

fun checkVersion24() {
    val old = "AAAAAwAAAAgAAAAGAAAAAgAAAAYAAAISAAAAHwAAAaVsaDQAAArQkdGD0LTQvdC4AAVwaWFubwAO0KDQsNGB0YHQstC10YIAAABkAAAAAAEAAAARAAAAAAAAAAMAAAAAAAAAAAAAAAAAAAAAAAAAAIAAAAAAAAAAAAAAAAAAUZQAAAAFAAADzwAAAAAAAAGlqAL+AAAO0KDQsNC30L7QstGL0LkAB2RlZmF1bHQAEtCh0LjRgdGC0LXQvNC90LDRjwAAAGQAAAAAAQAAABAAAAAAAAAAAwAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAUZiAAAAAAAAAAAAAAAEAAAAGAAACEgAAAB8AAAGlbGg0AAAK0JHRg9C00L3QuAAFcGlhbm8ADtCg0LDRgdGB0LLQtdGCAAAAZAAAAAABAAAAEQAAAAAAAAADAAAAAAAAAAAAAAAAAAAAAAAAAACAAAAAAAAAAAAAAAAAAFGUAAAAAAABAAZTRVJJRVMACTMgNSA3IDkgPwACMTEAAAAAAAAAAA=="
    val weekday = Alarm(
        6,
        minute = 530,
        days = WEEKDAYS,
        at = 1810000000000L,
        title = "Будни",
        sound = "piano",
        soundName = "Рассвет",
        missions = 17,
        count = 3,
        resumeOn = java.time.LocalDate.of(2027, 3, 7),
    )
    val personal = Alarm(
        5,
        minute = 975,
        at = 1811000000000L,
        title = "Разовый",
        missions = 16,
        date = java.time.LocalDate.of(2027, 3, 11),
    )
    val trial = Session(weekday, done = 1, task = Task(Kind.SERIES, "3 5 7 9 ?", "11"))
    val expected = Book(listOf(weekday, personal), listOf(trial), nextId = 8, templateId = 6)
    check(BookCodec.decode(old) == expected)
    check(BookCodec.decode(BookCodec.encode(expected)) == expected)
}

fun checkExceptions() {
    val now = ZonedDateTime.of(2026, 12, 18, 6, 15, 0, 0, zone)
    val friday = now.toLocalDate()
    val monday = friday.plusDays(3)
    val tuesday = friday.plusDays(4)
    val a = Alarm(1, 420, WEEKDAYS, count = 1).enable(now)
    val later = a.changeDay(monday, 580, now)!!
    check(later.at == a.at && later.enable(now) == later)
    val skipped = later.changeDay(friday, SKIP_DATE, now)!!
    check(skipped.at == ms("2026-12-21T09:40+03:00"))
    val book = Book(templateId = 1).save(skipped)
    val week = book.week(now)
    check(week[0].events.isEmpty() && week[0].skipped.single().alarm == skipped)
    check(week[3].events.single().at == skipped.at)
    check(week[4].events.single().at == ms("2026-12-22T07:00+03:00"))
    check(book.newAlarm().exceptions.isEmpty() && skipped.trialInOneMinute(2).exceptions.isEmpty())
    check(skipped.forDate(monday).exceptions.isEmpty() && skipped.withDays(0).exceptions.isEmpty())
    check(skipped.withDays(1).enable(now).exceptions == mapOf(monday to 580))
    check(book == BookCodec.decode(BookCodec.encode(book)))
    check(book.due(ms("2026-12-21T07:00+03:00"), zone) == book)
    val fired = book.due(skipped.at, zone)
    check(fired.widgetInfo(zone).time == "09:40")
    check(fired.current?.alarm == skipped && fired.alarms.single().exceptions.isEmpty())
    check(fired.nextRing == ms("2026-12-22T07:00+03:00"))
    check(skipped.changeDay(friday, null, now) == later)
    check(skipped.changeDay(friday, 370, now) == null)
    val earlier = skipped.changeDay(friday, 380, now)!!
    check(earlier.at == ms("2026-12-18T06:20+03:00"))
    val afterEarly = earlier.afterFire(earlier.at, zone)
    check(afterEarly.at == skipped.at && afterEarly.enable(now.plusMinutes(8)).at == skipped.at)
    check(friday !in afterEarly.upcomingExceptions(now.plusMinutes(8)))
    check(earlier.changeDay(friday, 420, now) == later)
    check(earlier.changeDay(friday, 421, now.plusMinutes(6)) == null)
    check(skipped.changeDay(monday, null, now)!!.at == ms("2026-12-21T07:00+03:00"))
    check(skipped.changeDay(monday, SKIP_DATE, now)!!.at == ms("2026-12-22T07:00+03:00"))
    check(skipped.changeDay(tuesday, 495, now)!!.at == skipped.at)
    check(later.changeDay(friday.plusDays(1), 525, now) == null)
    check(later.changeDay(friday.minusDays(1), 525, now) == null)
    check(later.copy(at = 0).changeDay(monday, 525, now) == null)
    check(later.pauseUntil(monday, now).changeDay(friday, 420, now) == null)
    check(later.changeDay(friday, -5, now) == null && later.changeDay(monday, 1440, now) == null)
    val elsewhere = book.changeZone(now.withZoneSameInstant(ZoneId.of("Asia/Tokyo")))
    check(elsewhere.nextRing == ms("2026-12-21T09:40+09:00"))
    var weekly = a.copy(days = 16).enable(now)
    repeat(10) { i -> weekly = weekly.changeDay(friday.plusWeeks(i.toLong()), SKIP_DATE, now)!! }
    check(weekly.at == onDate(friday.plusWeeks(10), 420, now))

    // Independent chronological expectation for every weekly mask, including
    // both daylight-saving transitions, a half-hour timezone and New Year.
    val anchors = listOf(
        now.plusDays(10),
        ZonedDateTime.of(2026, 3, 26, 0, 0, 0, 0, ZoneId.of("Europe/Berlin")),
        ZonedDateTime.of(2026, 10, 22, 0, 0, 0, 0, ZoneId.of("Europe/Berlin")),
        ZonedDateTime.of(2026, 10, 1, 0, 0, 0, 0, ZoneId.of("Australia/Lord_Howe")),
    )
    val random = Random(53)
    for (anchor in anchors) for (mask in 1..127) {
        val today = anchor.toLocalDate()
        var alarm = Alarm(1, minute = 510, days = mask, count = 1).enable(anchor)
        val expected = mutableListOf<Long>()
        repeat(7) { i ->
            val day = today.plusDays(i.toLong())
            if (mask and (1 shl (day.dayOfWeek.value - 1)) == 0) return@repeat
            val minute = when (random.nextInt(5)) {
                0 -> SKIP_DATE
                1 -> 510
                2 -> if (i == 0 && anchor.hour >= 2) 660 else 140
                else -> random.nextInt(540, 1439)
            }
            alarm = checkNotNull(alarm.changeDay(day, minute, anchor))
            if (minute != SKIP_DATE) expected += day.atStartOfDay().plusMinutes(minute.toLong())
                .atZone(anchor.zone).toInstant().toEpochMilli()
        }
        var run = Book().save(alarm)
        val plan = run.week(anchor)
        check(plan.flatMap { it.events }.map { it.at } == expected) { "weekly exceptions $mask $anchor" }
        check(plan.sumOf { it.skipped.size } == alarm.exceptions.values.count { it == SKIP_DATE })
        for (time in expected) {
            check(run.nextRing == time)
            run = run.due(time, anchor.zone).solve(time)
        }
        check(run.nextRing!! >= today.plusDays(7).atStartOfDay(anchor.zone).toInstant().toEpochMilli())
    }
}

fun checkSums() {
    val random = Random(327)
    for (level in 0..3) repeat(2500) {
        val task = Alarm(5, level = level, missions = 32).task(0, random)
        val numbers = task.prompt.split(' ').map(String::toInt)
        val target = numbers.first()
        val cells = numbers.drop(1)
        val count = if (level < 2) 2 else 3
        check(task.kind == Kind.SUM)
        check(cells.size == if (level == 0) 6 else 9)
        check(cells.toSet().size == cells.size && cells.all { it in 1..79 })
        // Enumerate all subsets independently of the generator's pair/triple loops.
        var solutions = 0
        for (subset in 0 until (1 shl cells.size)) {
            if (Integer.bitCount(subset) != count) continue
            var total = 0
            for (i in cells.indices) if (subset and (1 shl i) != 0) total += cells[i]
            if (total == target) {
                val answer = cells.filterIndexed { i, _ -> subset and (1 shl i) != 0 }
                check(task.accepts(answer.joinToString(" ")))
                check(task.accepts(answer.reversed().joinToString(" ")))
                solutions++
            }
        }
        check(solutions == 1)
        val picked = task.answer.split(" ")
        check(!task.accepts("") && !task.accepts(target.toString()))
        check(!task.accepts(picked.dropLast(1).joinToString(" ")))
        check(!task.accepts(picked.first() + " " + picked.first()))
    }
}

fun checkComparisons() {
    val random = Random(1977)
    for (level in 0..3) {
        val eachSign = mutableSetOf<Char>()
        repeat(2500) {
            val task = Alarm(5, level = level, missions = 64).task(0, random)
            val rows = task.prompt.lines()
            check(task.kind == Kind.COMPARE && rows.size == if (level == 0) 2 else 3)
            check(rows.distinct().size == rows.size)
            val answer = rows.map { row ->
                val parts = row.split('|')
                check(parts.size == 2 && parts[0] != parts[1])
                val left = Evaluator(parts[0]).eval()
                val right = Evaluator(parts[1]).eval()
                check(left > 0 && right > 0 && abs(left - right) <= 7)
                when {
                    left < right -> '<'
                    left == right -> '='
                    else -> '>'
                }
            }.joinToString("")
            check(answer.toSet().size >= 2 && task.accepts(answer))
            check(!task.accepts("") && !task.accepts(answer.dropLast(1)))
            for (i in answer.indices) for (sign in "<=>?") {
                val attempt = answer.replaceRange(i, i + 1, sign.toString())
                check(task.accepts(attempt) == (sign == answer[i]))
            }
            eachSign.addAll(answer.toList())
        }
        check(eachSign == "<=>".toSet())
    }
}

fun checkTrialSafety() {
    val now = ZonedDateTime.of(2026, 12, 18, 12, 3, 43, 0, zone)
    val book = Book().save(Alarm(1, days = WEEKDAYS, minute = 810).enable(now))
    val draft = book.newAlarm().copy(
        sound = "piano",
        soundName = "Рассвет",
        count = 2,
        missions = 33,
        checkMinutes = 3,
        snooze = 10,
        title = "Не сохранено",
    )
    val probe = checkNotNull(book.lockTrialFor(draft)).edited(null, now)
    check(probe.id != draft.id && probe.id != book.alarms.first().id && probe.lockTrial)
    check(probe.sound == draft.sound && probe.missions == draft.missions && probe.count == 2)
    check(probe.snooze == 0 && probe.checkMinutes == 0 && probe.days == 0)
    val scheduled = book.save(probe)
    check(scheduled.scheduledTrial == probe && scheduled.lockTrialFor(draft) == null)
    val both = scheduled.save(draft.enable(now))
    check(both.alarms.size == 3 && both.delete(probe.id).alarms.size == 2)
    check(scheduled.delete(probe.id).alarms == book.alarms)
    val immediate = scheduled.test(draft)
    check(immediate.lockTrialFor(draft) == null)
    check(immediate.stopIdleTest(TRIAL_IDLE - 1) == immediate)
    check(immediate.stopIdleTest(TRIAL_IDLE) == scheduled)
    val actual = immediate.due(probe.at, zone)
    check(actual.current?.test == false && actual.scheduledTrial == null)
    check(actual.stopTest() == actual && actual.stopIdleTest(1000 * MINUTE) == actual)
    check(actual.solve(probe.at).alarms == book.alarms)
    val normal = book.due(book.nextRing!!, zone)
    check(normal.current != null && normal.stopIdleTest(1000 * MINUTE) == normal)
}
