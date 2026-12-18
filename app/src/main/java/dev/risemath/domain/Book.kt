package dev.risemath.domain

import java.time.ZoneId
import java.time.ZonedDateTime

const val CHECK_WINDOW = MINUTE
const val MAX_LATENESS = 60 * MINUTE
const val TRIAL_IDLE = 2 * MINUTE

data class Session(
    val alarm: Alarm,
    val test: Boolean = false,
    val deferred: Boolean = false,
    val done: Int = 0,
    val task: Task = alarm.task(done),
) {
    fun advance(): Session? {
        if (done + 1 >= alarm.count) return null
        var next = alarm.task(done + 1)
        while (next == task) next = alarm.task(done + 1)
        return copy(done = done + 1, task = next)
    }
}

data class WakeCheck(
    val alarm: Alarm,
    val starts: Long,
    val task: Task? = if (alarm.mathCheck) arithmetic(alarm.level) else null,
) {
    init {
        require((task != null) == alarm.mathCheck && (task == null || task.kind == Kind.MATH))
    }
    val end get() = starts + CHECK_WINDOW

    fun open(now: Long) = now in starts until end

    fun accepts(answer: String?) = if (task == null) answer == null else answer != null && task.accepts(answer)
}

data class Deferred(val alarm: Alarm, val at: Long)

data class Book(
    val alarms: List<Alarm> = emptyList(),
    val sessions: List<Session> = emptyList(),
    val checks: List<WakeCheck> = emptyList(),
    val deferred: List<Deferred> = emptyList(),
    val nextId: Int = 1,
    val templateId: Int? = null,
) {
    val current get() = sessions.firstOrNull()
    val scheduledTrial get() = alarms.firstOrNull { it.enabled && it.lockTrial }

    fun lockTrialFor(source: Alarm): Alarm? {
        if (scheduledTrial != null || current != null) return null
        // A new, unsaved draft may already own the next free id.
        return source.trialInOneMinute(maxOf(nextId, source.id + 1))
    }

    val nearestAlarm: Alarm?
        get() {
            var nearest: Alarm? = null
            for (alarm in alarms) if (alarm.enabled && (nearest == null || alarm.at < nearest.at)) nearest = alarm
            return nearest
        }

    val nextRing: Long?
        get() {
            var at = nearestAlarm?.at
            for (check in checks) if (at == null || check.end < at) at = check.end
            for (later in deferred) if (at == null || later.at < at) at = later.at
            return at
        }

    fun save(alarm: Alarm): Book {
        require(alarm.id > 0 && alarm.level in 0..3 && alarm.missions in 1..ALL_MISSIONS)
        require(alarm.count in alarm.kinds.size..10)
        require(alarm.minute in 0..1439 && alarm.days in 0..EVERY_DAY)
        require(alarm.date == null || (alarm.days == 0 && alarm.quickMinutes == 0))
        require(alarm.resumeOn == null || alarm.days != 0)
        require(!alarm.mathCheck || alarm.checkMinutes > 0 && alarm.quickMinutes == 0)
        require(alarm.exceptions.all { (day, slot) -> alarm.repeatsOn(day) && slot in SKIP_DATE..1439 })
        val rows = if (alarms.any { it.id == alarm.id })
            alarms.map { if (it.id == alarm.id) alarm else it }
        else alarms + alarm
        return copy(alarms = rows, nextId = maxOf(nextId, alarm.id + 1))
    }

    fun delete(id: Int) = copy(
        alarms = alarms.filterNot { it.id == id },
        checks = checks.filterNot { it.alarm.id == id },
        deferred = deferred.filterNot { it.alarm.id == id },
        templateId = templateId?.takeUnless { it == id },
    )

    fun test(alarm: Alarm) =
        if (current != null) this else copy(sessions = listOf(Session(alarm, test = true)))

    fun stopTest() = if (current?.test == true) copy(sessions = sessions.drop(1)) else this

    fun stopIdleTest(idleMs: Long) = if (idleMs >= TRIAL_IDLE) stopTest() else this

    fun answer(input: String, now: Long): Book {
        val session = current ?: return this
        if (!session.task.accepts(input)) return this
        val next = session.advance()
        if (next != null) return copy(sessions = listOf(next) + sessions.drop(1))
        val alarm = session.alarm
        val future = if (!session.test && alarm.checkMinutes > 0)
            checks.filterNot { it.alarm.id == alarm.id } + WakeCheck(alarm, now + alarm.checkMinutes * MINUTE)
        else checks
        return copy(sessions = sessions.drop(1), checks = future)
    }

    fun snooze(now: Long): Book {
        val s = current ?: return this
        if (s.test || s.deferred || s.alarm.snooze <= 0) return this
        val delay = Deferred(s.alarm, now + s.alarm.snooze * MINUTE)
        return copy(sessions = sessions.drop(1), deferred = deferred + delay)
    }

    fun confirm(id: Int, starts: Long, now: Long, answer: String? = null) =
        copy(
            checks = checks.filterNot {
                it.alarm.id == id && it.starts == starts && it.open(now) && it.accepts(answer)
            },
        )

    fun openCheck(now: Long): WakeCheck? {
        var first: WakeCheck? = null
        for (check in checks) {
            if (check.open(now) && (first == null || check.end < first.end)) first = check
        }
        return first
    }

    fun due(now: Long, zone: ZoneId = ZoneId.systemDefault()): Book {
        val ready = mutableListOf<Session>()
        val rows = alarms.mapNotNull { alarm ->
            if (!alarm.enabled || alarm.at > now) alarm else {
                if (now - alarm.at <= MAX_LATENESS) ready += Session(alarm)
                if (alarm.quickMinutes > 0) null else alarm.afterFire(now, zone)
            }
        }
        for (item in deferred)
            if (now - item.at in 0..MAX_LATENESS) ready += Session(item.alarm, deferred = true)
        for (check in checks)
            if (now - check.end in 0..MAX_LATENESS) ready += Session(check.alarm, deferred = true)
        val queue = if (ready.isEmpty()) sessions else
            (sessions.filterNot { it.test } + ready).distinctBy { it.alarm.id }
        return copy(
            alarms = rows,
            sessions = queue,
            checks = checks.filter { it.end > now && ready.none { s -> s.alarm.id == it.alarm.id } },
            deferred = deferred.filter { it.at > now && ready.none { s -> s.alarm.id == it.alarm.id } },
        )
    }

    fun changeZone(now: ZonedDateTime): Book = copy(
        alarms = alarms.map { alarm ->
            when {
                !alarm.enabled -> alarm
                alarm.quickMinutes == 0 -> alarm.enable(now)
                else -> {
                    val local = localTime(alarm.at, now.zone)
                    alarm.copy(minute = local.hour * 60 + local.minute)
                }
            }
        },
    )
}
