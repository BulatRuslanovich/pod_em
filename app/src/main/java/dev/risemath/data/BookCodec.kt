package dev.risemath.data

import dev.risemath.domain.Alarm
import dev.risemath.domain.Book
import dev.risemath.domain.Deferred
import dev.risemath.domain.Kind
import dev.risemath.domain.SKIP_DATE
import dev.risemath.domain.Session
import dev.risemath.domain.Task
import dev.risemath.domain.WakeCheck
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.time.LocalDate
import java.util.Base64

// One atomic preference keeps the alarm list, active sessions and follow-ups consistent.
// The leading format version is independent of the APK version.
object BookCodec {
    private fun DataOutputStream.alarm(a: Alarm, version: Int) {
        writeInt(a.id)
        writeInt(a.minute)
        writeInt(a.days)
        writeLong(a.at)
        writeUTF(a.title)
        writeUTF(a.sound)
        writeUTF(a.soundName)
        writeInt(a.volume)
        writeInt(a.fade)
        writeBoolean(a.vibrate)
        writeInt(a.missions)
        writeInt(a.level)
        writeInt(a.count)
        writeInt(a.checkMinutes)
        writeInt(a.snooze)
        writeInt(a.startSecond)
        writeInt(a.durationMs)
        writeInt(a.quickMinutes)
        writeLong(a.date?.toEpochDay() ?: Long.MIN_VALUE)
        writeLong(a.resumeOn?.toEpochDay() ?: Long.MIN_VALUE)
        writeInt(a.exceptions.size)
        for ((day, minute) in a.exceptions) {
            writeLong(day.toEpochDay())
            writeInt(minute)
        }
        if (version >= 5) writeBoolean(a.mathCheck)
    }

    private fun DataInputStream.date() = readLong().takeUnless { it == Long.MIN_VALUE }?.let(LocalDate::ofEpochDay)

    private fun DataInputStream.alarm(version: Int, portable: Boolean = false) = Alarm(
        id = readInt(),
        minute = readInt(),
        days = readInt(),
        at = readLong(),
        title = readUTF(),
        sound = readUTF(),
        soundName = readUTF(),
        volume = readInt(),
        fade = readInt(),
        vibrate = readBoolean(),
        missions = readInt(),
        level = readInt(),
        count = readInt(),
        checkMinutes = readInt(),
        snooze = readInt(),
        startSecond = if (version >= 2) readInt() else 0,
        durationMs = if (version >= 2) readInt() else 0,
        quickMinutes = if (version >= 2) readInt() else 0,
        date = if (version >= 3) date() else null,
        resumeOn = if (version >= 3) date() else null,
        exceptions = if (version >= 4) {
            val n = readInt()
            require(n >= 0 && n <= available() / 12)
            if (portable) require(n <= 366)
            if (n == 0) emptyMap() else buildMap {
                repeat(n) { put(LocalDate.ofEpochDay(readLong()), readInt().also { require(it in SKIP_DATE..1439) }) }
            }
        } else emptyMap(),
        mathCheck = version >= 5 && readBoolean(),
    )

    fun encode(book: Book): String {
        val bytes = ByteArrayOutputStream()
        // Keep ordinary backups readable by 2.6. A pending question travels
        // with its check, so a restart never changes a problem in progress.
        val version = if (book.alarms.any { it.mathCheck } || book.sessions.any { it.alarm.mathCheck } ||
            book.checks.any { it.alarm.mathCheck } || book.deferred.any { it.alarm.mathCheck }) 5 else 4
        DataOutputStream(bytes).use { out ->
            out.writeInt(version)
            out.writeInt(book.nextId)
            out.writeInt(book.templateId ?: 0)
            out.writeInt(book.alarms.size)
            for (alarm in book.alarms) out.alarm(alarm, version)
            out.writeInt(book.sessions.size)
            for (s in book.sessions) with(out) {
                alarm(s.alarm, version)
                writeBoolean(s.test)
                writeBoolean(s.deferred)
                writeInt(s.done)
                writeUTF(s.task.kind.name)
                writeUTF(s.task.prompt)
                writeUTF(s.task.answer)
            }
            out.writeInt(book.checks.size)
            for (check in book.checks) {
                out.alarm(check.alarm, version)
                out.writeLong(check.starts)
                check.task?.let { task ->
                    out.writeUTF(task.prompt)
                    out.writeUTF(task.answer)
                }
            }
            out.writeInt(book.deferred.size)
            for (defer in book.deferred) {
                out.alarm(defer.alarm, version)
                out.writeLong(defer.at)
            }
        }
        return Base64.getEncoder().encodeToString(bytes.toByteArray())
    }

    fun decode(encoded: String, portable: Boolean = false): Book {
        val bytes = Base64.getDecoder().decode(encoded)
        return DataInputStream(ByteArrayInputStream(bytes)).use { input ->
            with(input) {
                val version = readInt()
                require(version in 1..5)
                val nextId = readInt()
                val template = if (version >= 3) readInt().takeIf { it > 0 } else null
                val count = readInt()
                if (portable) require(version >= 4 && count in 1..MAX_EXPORTED_ROWS)
                val alarms = List(count) { alarm(version, portable) }
                // A portable backup has no active or pending alarms. Check
                // counts before allocating lists from an untrusted file.
                if (portable) {
                    repeat(3) { require(readInt() == 0) }
                    require(available() == 0)
                    return Book(alarms = alarms, nextId = nextId, templateId = template)
                }
                val sessions = List(readInt()) {
                    Session(
                        alarm(version),
                        readBoolean(),
                        readBoolean(),
                        readInt(),
                        Task(Kind.valueOf(readUTF()), readUTF(), readUTF()),
                    )
                }
                val checks = List(readInt()) {
                    val a = alarm(version)
                    val at = readLong()
                    WakeCheck(a, at, if (a.mathCheck) Task(Kind.MATH, readUTF(), readUTF()) else null)
                }
                val deferred = List(readInt()) { Deferred(alarm(version), readLong()) }
                Book(alarms, sessions, checks, deferred, nextId, template)
            }
        }
    }
}

fun migrateLegacy(values: Map<String, *>): Book {
    if (values.keys.none { it in setOf("minute", "level", "count", "at", "question") }) return Book()
    val alarm = Alarm(
        1,
        minute = (values["minute"] as? Number)?.toInt() ?: 420,
        at = (values["at"] as? Number)?.toLong() ?: 0L,
        level = (values["level"] as? Number)?.toInt() ?: 0,
        count = (values["count"] as? Number)?.toInt() ?: 3,
    )
    val session = (values["question"] as? String)?.let { question ->
        Session(
            alarm,
            test = values["test"] == true,
            done = (values["done"] as? Number)?.toInt() ?: 0,
            task = Task(Kind.MATH, question, ((values["answer"] as? Number)?.toInt() ?: 0).toString()),
        )
    }
    return Book(alarms = listOf(alarm), sessions = listOfNotNull(session), nextId = 2)
}
