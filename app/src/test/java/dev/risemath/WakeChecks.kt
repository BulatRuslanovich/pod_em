package dev.risemath

import dev.risemath.data.BookCodec
import dev.risemath.domain.Alarm
import dev.risemath.domain.Book
import dev.risemath.domain.Deferred
import dev.risemath.domain.EVERY_DAY
import dev.risemath.domain.Kind
import dev.risemath.domain.MINUTE
import dev.risemath.domain.SKIP_DATE
import dev.risemath.domain.Session
import dev.risemath.domain.Task
import dev.risemath.domain.WakeCheck
import dev.risemath.domain.newAlarm
import java.time.LocalDate
import java.time.ZoneOffset

private const val OLD_BACKUP = "AAAABAAAAAIAAAABAAAAAQAAAAEAAAGTAAAAfwAAAAAAAAAAAAzQktGB0YLQsNGC0YwAB2RlZmF1bHQAEtCh0LjRgdGC0LXQvNC9" +
    "0LDRjwAAAGQAAAAAAQAAAEEAAAAAAAAABAAAAAMAAAAAAAAAAAAAAAAAAAAAgAAAAAAAAACAAAAAAAAAAAAAAAEAAAAAAABS+///" +
    "//8AAAAAAAAAAAAAAAA="
private const val OLD_BOOK = "AAAABAAAAAIAAAABAAAAAQAAAAEAAAGTAAAAfwAAAAAAAAAAAAzQktGB0YLQsNGC0YwAB2RlZmF1bHQAEtCh0LjRgdGC0LXQvNC9" +
    "0LDRjwAAAGQAAAAAAQAAAEEAAAAAAAAABAAAAAMAAAAAAAAAAAAAAAAAAAAAgAAAAAAAAACAAAAAAAAAAAAAAAEAAAAAAABS+///" +
    "//8AAAABAAAAAQAAAZMAAAB/AAAAAAAAAAAADNCS0YHRgtCw0YLRjAAHZGVmYXVsdAAS0KHQuNGB0YLQtdC80L3QsNGPAAAAZAAA" +
    "AAABAAAAQQAAAAAAAAAEAAAAAwAAAAAAAAAAAAAAAAAAAACAAAAAAAAAAIAAAAAAAAAAAAAAAQAAAAAAAFL7/////wAAAAAAAAAH" +
    "Q09NUEFSRQAQMiArIDN8NAo3ICsgN3wxNAACPj0AAAABAAAAAQAAAZMAAAB/AAAAAAAAAAAADNCS0YHRgtCw0YLRjAAHZGVmYXVs" +
    "dAAS0KHQuNGB0YLQtdC80L3QsNGPAAAAZAAAAAABAAAAQQAAAAAAAAAEAAAAAwAAAAAAAAAAAAAAAAAAAACAAAAAAAAAAIAAAAAA" +
    "AAAAAAAAAQAAAAAAAFL7/////wAAAbpg0zgAAAAAAQAAAAEAAAGTAAAAfwAAAAAAAAAAAAzQktGB0YLQsNGC0YwAB2RlZmF1bHQA" +
    "EtCh0LjRgdGC0LXQvNC90LDRjwAAAGQAAAAAAQAAAEEAAAAAAAAABAAAAAMAAAAAAAAAAAAAAAAAAAAAgAAAAAAAAACAAAAAAAAA" +
    "AAAAAAEAAAAAAABS+/////8AAAG6YNM4AA=="

fun checkWakeQuestions() {
    // Captured from 2.6. Both ordinary alarms and a partially solved session
    // retain the old confirmation behavior, without a new question.
    val moment = 1900000000000L
    val original = Alarm(
        1,
        minute = 403,
        days = EVERY_DAY,
        title = "Встать",
        checkMinutes = 3,
        missions = 65,
        count = 4,
        exceptions = mapOf(LocalDate.of(2028, 2, 29) to SKIP_DATE),
    )
    val rows = Book().save(original).copy(templateId = 1)
    val session = Session(original, task = Task(Kind.COMPARE, "2 + 3|4\n7 + 7|14", ">="))
    val old = rows.copy(
        sessions = listOf(session),
        checks = listOf(WakeCheck(original, moment)),
        deferred = listOf(Deferred(original, moment)),
    )
    check(BookCodec.decode(OLD_BOOK) == old && BookCodec.encode(old) == OLD_BOOK)
    check(BookCodec.decode(OLD_BACKUP, portable = true) == rows && BookCodec.encode(rows) == OLD_BACKUP)
    check(old.confirm(1, moment, moment).checks.isEmpty())

    val strict = original.copy(at = moment, mathCheck = true, count = 1, missions = 1, snooze = 5)
    check(Book().save(strict).copy(templateId = 1).newAlarm().mathCheck)
    check(!strict.trialInOneMinute(2).mathCheck)
    check(runCatching { Book().save(strict.copy(checkMinutes = 0)) }.isFailure)
    check(runCatching { Book().save(strict.copy(quickMinutes = 5)) }.isFailure)
    check(runCatching { WakeCheck(strict, moment, null) }.isFailure)
    for (level in 0..3) repeat(250) {
        val a = strict.copy(level = level)
        val active = Book().save(a).due(moment, ZoneOffset.UTC)
        val step = checkNotNull(active.current)
        val waiting = active.answer(step.task.answer, moment)
        val reminder = waiting.checks.single()
        val problem = checkNotNull(reminder.task)
        val start = reminder.starts
        val end = reminder.end
        val answer = problem.answer
        check(problem.kind == Kind.MATH && answer.toInt() in 0..999)
        check(start == moment + MINUTE * 3 && end == start + MINUTE && waiting.nextRing == end)
        check(waiting.openCheck(start - 1) == null && waiting.openCheck(start) == reminder)
        check(waiting.openCheck(end - 1) == reminder && waiting.openCheck(end) == null)
        check(BookCodec.decode(BookCodec.encode(waiting)) == waiting)
        check(waiting.confirm(1, start, start) == waiting)
        check(waiting.confirm(1, start, start, "") == waiting)
        check(waiting.confirm(1, start, start, (answer.toInt() + 1).toString()) == waiting)
        check(waiting.confirm(2, start, start, answer) == waiting)
        check(waiting.confirm(1, start + 1, start, answer) == waiting)
        check(waiting.confirm(1, start, start - 1, answer) == waiting)
        check(waiting.confirm(1, start, end, answer) == waiting)
        val done = waiting.confirm(1, start, end - 1, answer)
        check(done.checks.isEmpty() && done.nextRing!! > end)
        check(done.due(end, ZoneOffset.UTC).current == null)
        val expired = waiting.due(end, ZoneOffset.UTC)
        check(expired.current?.deferred == true && expired.current?.alarm == a)
        check(expired.snooze(end) == expired)
        val another = expired.answer(checkNotNull(expired.current).task.answer, end).checks.single()
        check(another.task != null && another.starts > end)
    }

    val earlier = WakeCheck(strict, moment)
    val later = WakeCheck(strict.copy(id = 2), moment + 100)
    val both = Book(checks = listOf(later, earlier))
    check(both.openCheck(moment + 200) == earlier)
    check(both.confirm(1, moment, moment + 200, earlier.task!!.answer).openCheck(moment + 200) == later)
    // The source may have been removed or edited before a deferred ring.
    for (snapshot in listOf(
        both,
        Book(sessions = listOf(Session(strict))),
        Book(deferred = listOf(Deferred(strict, moment))),
        Book().save(strict),
    )) {
        check(BookCodec.decode(BookCodec.encode(snapshot)) == snapshot)
    }
    val silentTrial = Book().test(strict)
    check(silentTrial.answer(silentTrial.current!!.task.answer, moment).checks.isEmpty())
}
