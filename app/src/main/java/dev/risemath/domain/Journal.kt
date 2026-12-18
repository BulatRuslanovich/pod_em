package dev.risemath.domain

import java.time.ZoneId
import java.time.ZoneOffset

enum class OutputState { STARTING, PLAYING, BACKUP, FAILED }

const val HISTORY_LIMIT = 30

enum class Outcome { RINGING, SOLVED, SNOOZED, MISSED }

// No labels, document keys, questions or answers. Keep the UTC offset at the
// time of a ring so a trip does not move past entries to a different day.
data class RingEntry(
    val id: Int,
    val at: Long,
    val offset: Int,
    val started: Long,
    val count: Int,
    val repeat: Boolean,
    val alarmVolume: Int,
    val systemVolume: Int = -1,
    val output: OutputState = OutputState.STARTING,
    val result: Outcome = Outcome.RINGING,
    val duration: Long = 0L,
    val snooze: Int = 0,
) {
    val local get() = localTime(at, ZoneOffset.ofTotalSeconds(offset))

    fun encoded() = listOf(
        id,
        at,
        offset,
        started,
        count,
        if (repeat) 1 else 0,
        alarmVolume,
        systemVolume,
        output.name,
        result.name,
        duration,
        snooze,
    ).joinToString("|")

    companion object {
        fun decode(line: String): RingEntry {
            val p = line.split('|')
            require(p.size == 12 && p[5] in setOf("0", "1"))
            val entry = RingEntry(
                p[0].toInt(),
                p[1].toLong(),
                p[2].toInt(),
                p[3].toLong(),
                p[4].toInt(),
                p[5] == "1",
                p[6].toInt(),
                p[7].toInt(),
                OutputState.valueOf(p[8]),
                Outcome.valueOf(p[9]),
                p[10].toLong(),
                p[11].toInt(),
            )
            require(entry.id > 0 && entry.at > 0 && entry.offset in -64800..64800 && entry.count in 1..10)
            require(entry.alarmVolume in 0..100 && entry.systemVolume in -1..100)
            require(entry.duration >= 0 && entry.snooze in 0..15)
            return entry
        }
    }
}

data class Journal(val entries: List<RingEntry> = emptyList()) {
    private fun add(entry: RingEntry) = Journal((listOf(entry) + entries).take(HISTORY_LIMIT))

    // Restarting the service after Android reclaimed a process must not count
    // a second wake-up. Only the front of the queue actually plays audio.
    fun start(step: Session, now: Long, elapsed: Long, zone: ZoneId = ZoneId.systemDefault()): Journal {
        val a = step.alarm
        if (step.test || entries.any { it.id == a.id && it.result == Outcome.RINGING }) return this
        return add(
            RingEntry(
                a.id,
                now,
                localTime(now, zone).offset.totalSeconds,
                elapsed,
                a.count,
                step.deferred,
                a.volume,
            ),
        )
    }

    private fun update(step: Session, transform: (RingEntry) -> RingEntry): Journal {
        if (step.test) return this
        val index = entries.indexOfFirst { it.id == step.alarm.id && it.result == Outcome.RINGING }
        if (index < 0) return this
        val rows = entries.toMutableList()
        rows[index] = transform(rows[index])
        return Journal(rows)
    }

    fun sound(step: Session, output: OutputState, percent: Int) = update(step) {
        it.copy(output = output, systemVolume = percent.coerceIn(-1, 100))
    }

    fun finish(step: Session, postponed: Boolean, now: Long, elapsed: Long) = update(step) {
        // Elapsed time survives wall clock corrections, but resets on reboot.
        val duration = if (elapsed >= it.started) elapsed - it.started else now - it.at
        it.copy(
            result = if (postponed) Outcome.SNOOZED else Outcome.SOLVED,
            duration = duration.coerceAtLeast(0L),
            snooze = if (postponed) step.alarm.snooze else 0,
        )
    }

    // Only count reminders the scheduling engine deliberately discarded. A
    // slightly late ring still plays and is recorded at its actual start.
    fun missed(book: Book, now: Long, zone: ZoneId = ZoneId.systemDefault()): Journal {
        val missed = mutableListOf<RingEntry>()

        fun candidate(a: Alarm, whenDue: Long, repeat: Boolean) {
            if (whenDue <= 0L || now - whenDue <= MAX_LATENESS) return
            missed += RingEntry(
                a.id,
                whenDue,
                localTime(whenDue, zone).offset.totalSeconds,
                0,
                a.count,
                repeat,
                a.volume,
                result = Outcome.MISSED,
            )
        }

        for (a in book.alarms) candidate(a, a.at, false)
        for (d in book.deferred) candidate(d.alarm, d.at, true)
        for (c in book.checks) candidate(c.alarm, c.end, true)
        if (missed.isEmpty()) return this
        return Journal(
            (entries + missed).distinctBy { it.id to it.at }
                .sortedByDescending { it.at }.take(HISTORY_LIMIT),
        )
    }

    fun encode(): String = entries.joinToString("\n") { it.encoded() }

    companion object {
        fun decode(text: String?): Journal {
            if (text.isNullOrEmpty()) return Journal()
            // Isolate a malformed optional row from all other rows and alarms.
            return Journal(
                text.lineSequence().take(HISTORY_LIMIT).mapNotNull {
                    runCatching { RingEntry.decode(it) }.getOrNull()
                }.toList(),
            )
        }
    }
}
