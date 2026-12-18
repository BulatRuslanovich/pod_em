package dev.risemath

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.random.Random

const val WEEKDAYS = 31
const val WEEKEND = 96
const val EVERY_DAY = 127
const val MINUTE = 60_000L
const val CHECK_WINDOW = MINUTE
const val MAX_LATENESS = 60 * MINUTE
const val TRIAL_IDLE = 2 * MINUTE
private const val LOCK_TRIAL_TITLE = "Проверка звонка"
val shortDays = listOf("Пн", "Вт", "Ср", "Чт", "Пт", "Сб", "Вс")

fun nextAlarm(
    minute: Int,
    now: ZonedDateTime = ZonedDateTime.now(),
    days: Int = 0,
    exceptions: Map<LocalDate, Int> = emptyMap(),
): Long {
    require(minute in 0..1439 && days in 0..EVERY_DAY)
    for (offset in 0L..(14L + exceptions.size * 7L)) {
        val date = now.toLocalDate().plusDays(offset)
        val day = 1 shl (date.dayOfWeek.value - 1)
        if (days != 0 && days and day == 0) continue
        val requested = exceptions[date] ?: minute
        if (requested == SKIP_DATE) continue
        val time = onDate(date, requested, now)
        if (time > 0) return time
    }
    error("Нет подходящей даты")
}

fun localTime(at: Long, zone: ZoneId = ZoneId.systemDefault()): ZonedDateTime =
    Instant.ofEpochMilli(at).atZone(zone)

// Alarm rows, time wheels and timers share the same fixed-width digits.
private val digits = Array(60) { it.toString().padStart(2, '0') }

fun twoDigits(n: Int) = digits.getOrNull(n) ?: n.toString().padStart(2, '0')

fun clockText(minute: Int) = twoDigits(minute / 60) + ":" + twoDigits(minute % 60)

fun countdown(ms: Long): String {
    val seconds = if (ms <= 0L) 0L else (ms - 1) / 1000 + 1
    return (seconds / 60).toString() + ":" + twoDigits((seconds % 60).toInt())
}

fun dayText(days: Int) = when (days) {
    0 -> "Один раз"
    EVERY_DAY -> "Каждый день"
    WEEKDAYS -> "По будням"
    WEEKEND -> "По выходным"
    else -> shortDays.filterIndexed { i, _ -> days and (1 shl i) != 0 }.joinToString(", ")
}

fun durationText(millis: Long): String {
    val total = (millis.coerceAtLeast(1) + MINUTE - 1) / MINUTE
    val days = total / 1440
    val hours = (total / 60) % 24
    val minutes = total % 60
    return listOfNotNull(
        if (days > 0) "$days д" else null,
        if (hours > 0) "$hours ч" else null,
        if (minutes > 0 && days == 0L) "$minutes мин" else null,
    ).joinToString(" ")
}

fun gainFor(volume: Int, fadeSeconds: Int, elapsedMs: Long, quiet: Boolean): Float {
    val progress = if (fadeSeconds <= 0) 1f else
        (elapsedMs / (fadeSeconds * 1000f)).coerceIn(0f, 1f)
    val ceiling = volume.coerceIn(0, 100) / 100f
    return ceiling * (if (quiet) 0.25f else 1f) * (0.12f + progress * 0.88f)
}

fun taskText(n: Int) = when (n) {
    1 -> "1 задание"
    2, 3, 4 -> "$n задания"
    else -> "$n заданий"
}

enum class Kind(val bit: Int, val title: String) {
    MATH(1, "Математика"),
    MEMORY(2, "Память"),
    WORDS(4, "Слова"),
    ORDER(8, "Порядок"),
    SERIES(16, "Числовой ряд"),
    SUM(32, "Сумма"),
    COMPARE(64, "Сравнение")
}

val ALL_MISSIONS = Kind.values().fold(0) { mask, kind -> mask or kind.bit }

data class Task(val kind: Kind, val prompt: String, val answer: String) {
    fun accepts(input: String): Boolean = when (kind) {
        Kind.MATH, Kind.SERIES -> input.toIntOrNull() == answer.toInt()
        Kind.MEMORY -> input.toList().sorted().joinToString("") == answer
        Kind.SUM -> input.split(' ').sorted() == answer.split(' ').sorted()
        Kind.WORDS, Kind.ORDER, Kind.COMPARE -> input == answer
    }
}

private val phrases = listOf(
    listOf(
        "Доброе утро мир",
        "Солнце уже встало",
        "Кофе почти готов",
        "Начинается новый день",
        "Время открыть глаза",
        "Город просыпается медленно",
        "Тёплый ветер дует",
    ),
    listOf(
        "Свет проникает сквозь шторы",
        "Каждое утро приносит радость",
        "Пора начинать новый день",
        "Завтрак ждёт на кухне",
        "Сегодня всё получится легко",
        "Свежий воздух бодрит лучше",
    ),
    listOf(
        "Первые лучи освещают сонный город",
        "Я начну утро со стакана воды",
        "Даже маленький шаг меняет многое",
        "За окном уже светит солнце",
        "Сегодня отличный день для прогулки",
    ),
    listOf(
        "Первый луч солнца коснулся края крыши",
        "Каждое большое путешествие начинается с маленького шага",
        "Тёплый свет уже заполнил всю комнату",
        "Сегодня я найду время для любимых дел",
        "По утрам особенно приятно слушать пение птиц",
    ),
)

fun arithmetic(level: Int, random: Random = Random.Default): Task {
    fun n(low: Int, high: Int) = random.nextInt(low, high + 1)
    fun math(question: String, answer: Int) = Task(Kind.MATH, question, answer.toString())

    val a = n(2, 9)
    val b = n(2, 9)
    val c = n(2, 9)
    val x = n(12, 59)
    val y = n(11, 40)
    return when (level) {
        0 -> if (random.nextBoolean()) math("$a + $b", a + b)
             else math("${maxOf(a, b)} − ${minOf(a, b)}", kotlin.math.abs(a - b))
        1 -> when (n(0, 3)) {
            0 -> math("$x + $y", x + y)
            1 -> math("${x + y} − $y", x)
            2 -> math("$a × $b", a * b)
            else -> math("${a * b} ÷ $a", b)
        }
        2 -> when (n(0, 7)) {
            0 -> math("$x × $a", x * a)
            1 -> math("($a + $b) × $c", (a + b) * c)
            2 -> math("$x + $a × $b", x + a * b)
            3 -> math("? + $y = ${x + y}", x)
            4 -> math("${a * b} ÷ ? = $a", b)
            5 -> math("$x − ? = ${x - c}", c)
            6 -> math("$x + ${b * c} ÷ $c", x + b)
            else -> math("$a × ? + $b = ${a * c + b}", c)
        }
        else -> when (n(0, 8)) {
            0 -> math("(? + $a) × $b = ${(a + c) * b}", c)
            1 -> math("${a * x + y} − $a × ? = $y", x)
            2 -> math("($x + $y) × $a", (x + y) * a)
            3 -> math("(${x * b + a} − $a) ÷ $b", x)
            4 -> math("$x × $a + $y", x * a + y)
            5 -> math("$y + ? ÷ $a = ${y + b}", a * b)
            6 -> math("($x − ?) × $a = ${(x - c) * a}", c)
            7 -> math("? ÷ $a + $b = ${x + b}", x * a)
            else -> math("${b * a} ÷ $b + ${c * x} ÷ $c", a + x)
        }
    }
}

private fun series(level: Int, random: Random): Task {
    val first = random.nextInt(1, if (level == 2) 8 else 16)
    val step = random.nextInt(2, 9)
    val factor = random.nextInt(2, 4)
    val increment = random.nextInt(1, 5)
    val numbers = when (level) {
        0 -> List(5) { first + step * it }
        1 -> List(5) { first + step * (4 - it) }
        2 -> generateSequence(first) { it * factor }.take(5).toList()
        else -> List(6) { first + step * it + increment * it * (it - 1) / 2 }
    }
    val missing = if (level == 0) 4 else random.nextInt(1, numbers.size)
    val prompt = numbers.mapIndexed { i, number -> if (i == missing) "?" else number.toString() }
    return Task(Kind.SERIES, prompt.joinToString(" "), numbers[missing].toString())
}

private fun numberOrder(level: Int, random: Random): Task {
    val count = if (level == 0) 6 else 9
    val pool = when (level) {
        0, 1 -> 1..count
        2 -> 1..50
        else -> 10..99
    }
    val numbers = pool.shuffled(random).take(count)
    val answer = if (level == 3) numbers.sortedDescending() else numbers.sorted()
    val shown = if (numbers == answer) numbers.reversed() else numbers
    return Task(Kind.ORDER, shown.joinToString(" "), answer.joinToString(" "))
}

private fun sumPuzzle(level: Int, random: Random): Task {
    val range = when (level) {
        0 -> 1..12
        1 -> 2..30
        2 -> 2..35
        else -> 11..79
    }
    val cells = range.shuffled(random).take(if (level == 0) 6 else 9)
    // Store one bit per chosen cell. Mark a total as ambiguous if another
    // combination reaches it. The two extremes are always unique.
    val combinations = IntArray(3 * range.last + 1)

    fun offer(total: Int, bits: Int) {
        combinations[total] = if (combinations[total] == 0) bits else -1
    }

    for (i in cells.indices) for (j in i + 1 until cells.size) {
        val total = cells[i] + cells[j]
        val pair = (1 shl i) or (1 shl j)
        if (level < 2) offer(total, pair)
        else for (k in j + 1 until cells.size) offer(total + cells[k], pair or (1 shl k))
    }
    val unique = combinations.indices.filter { combinations[it] > 0 }
    val options = if (unique.size > 4) unique.subList(1, unique.lastIndex) else unique
    val goal = options.random(random)
    val solution = cells.filterIndexed { i, _ -> combinations[goal] and (1 shl i) != 0 }
    return Task(Kind.SUM, "$goal " + cells.joinToString(" "), solution.sorted().joinToString(" "))
}

// Keep the values close so that guessing by the length of an expression is
// unreliable. Build both sides from integers. Every division is exact.
private fun comparison(level: Int, random: Random): Task {
    fun n(low: Int, high: Int) = random.nextInt(low, high + 1)

    fun sum(value: Int): String {
        val offset = n(2, minOf(value - 1, 25))
        return if (random.nextBoolean()) "${value - offset} + $offset" else "${value + offset} − $offset"
    }

    val count = if (level == 0) 2 else 3
    val pairs = mutableListOf<String>()
    val signs = StringBuilder()
    repeat(count) { i ->
        val a = n(3, 9)
        val b = n(3, 9)
        val c = n(2, 8)
        val (left, value) = when (level) {
            0 -> sum(a + b) to a + b
            1 -> {
                val value = n(16, 68)
                sum(value) to value
            }
            2 -> if (random.nextBoolean()) "$a × $b" to a * b
                else "${(a + b) * c} ÷ $c" to a + b
            else -> if (random.nextBoolean()) "($a + $b) × $c" to (a + b) * c
                else "$a + $b × $c" to a + b * c
        }
        var direction = n(-1, 1)
        if (i == count - 1 && signs.all { it == "<=>"[direction + 1] })
            direction = (direction + 1 + n(1, 2)) % 3 - 1
        val other = value - direction * n(1, if (level < 3) 3 else 7)
        val right = when (level) {
            0 -> other.toString()
            1, 2 -> sum(other)
            else -> {
                val factor = n(3, 9)
                val base = other / factor + 1
                "$base × $factor − ${base * factor - other}"
            }
        }
        // Different forms of the same equation are more useful than x = x.
        val shown = if (right == left || "$left|$right" in pairs)
            "${other + 27 + i} − ${27 + i}" else right
        pairs += "$left|$shown"
        signs.append("<=>"[direction + 1])
    }
    return Task(Kind.COMPARE, pairs.joinToString("\n"), signs.toString())
}

fun maxStartSecond(durationMs: Int) = (durationMs.coerceAtLeast(0) / 1000 - 2).coerceAtLeast(0)

fun audioTime(seconds: Int): String {
    val n = seconds.coerceAtLeast(0)
    return (n / 60).toString() + ":" + twoDigits(n % 60)
}

data class Alarm(
    val id: Int,
    val minute: Int = 420,
    val days: Int = 0,
    val at: Long = 0,
    val title: String = "",
    val sound: String = "default",
    val soundName: String = "Системная",
    val volume: Int = 100,
    val fade: Int = 0,
    val vibrate: Boolean = true,
    val missions: Int = 1,
    val level: Int = 0,
    val count: Int = 3,
    val checkMinutes: Int = 0,
    val snooze: Int = 0,
    val startSecond: Int = 0,
    val durationMs: Int = 0,
    val quickMinutes: Int = 0,
    val date: LocalDate? = null,
    val resumeOn: LocalDate? = null,
    val exceptions: Map<LocalDate, Int> = emptyMap(),
    val mathCheck: Boolean = false,
) {
    val enabled get() = at > 0
    val kinds get() = Kind.values().filter { missions and it.bit != 0 }
    val caption get() = title.ifBlank { "Будильник" }
    val lockTrial get() = quickMinutes == 1 && title == LOCK_TRIAL_TITLE

    fun enable(now: ZonedDateTime = ZonedDateTime.now()): Alarm {
        if (date != null && days == 0)
            return copy(at = onDate(date, minute, now), resumeOn = null, exceptions = emptyMap())
        val resume = resumeOn?.takeIf { days != 0 && it > now.toLocalDate() }
        val from = resume?.atStartOfDay(now.zone)?.minusNanos(1) ?: now
        val changes = activeExceptions(now.toLocalDate())
        return copy(
            at = nextAlarm(minute, from, days, changes),
            resumeOn = resume,
            date = null,
            exceptions = changes,
        )
    }

    fun trialInOneMinute(newId: Int) = copy(
        id = newId,
        days = 0,
        at = 0,
        title = LOCK_TRIAL_TITLE,
        quickMinutes = 1,
        checkMinutes = 0,
        mathCheck = false,
        snooze = 0,
        date = null,
        resumeOn = null,
        exceptions = emptyMap(),
    )

    fun edited(original: Alarm?, now: ZonedDateTime = ZonedDateTime.now()): Alarm {
        if (quickMinutes > 0) {
            val t = now.plusMinutes(quickMinutes.toLong())
            return copy(
                at = t.toInstant().toEpochMilli(),
                minute = t.hour * 60 + t.minute,
                days = 0,
                date = null,
                resumeOn = null,
                exceptions = emptyMap(),
            )
        }
        if (original != null && original.quickMinutes == 0 && id == original.id && original.minute == minute && original.days == days &&
            original.date == date && original.resumeOn == resumeOn && original.exceptions == exceptions &&
            original.at > now.toInstant().toEpochMilli()) return copy(at = original.at)
        return enable(now)
    }

    fun afterFire(now: Long, zone: ZoneId): Alarm {
        if (days == 0) return copy(at = 0)
        // Do not ring twice on the same calendar date during a fall-back transition.
        val fired = localTime(at, zone).toLocalDate()
        val nextDate = fired.plusDays(1).atStartOfDay(zone)
        // An earlier one-day time must still take precedence over the regular
        // time if the schedule is refreshed before that regular time passes.
        val first = if ((exceptions[fired] ?: minute) < minute) fired else nextDate.toLocalDate()
        return copy(exceptions = activeExceptions(first)).enable(maxOf(localTime(now, zone), nextDate.minusNanos(1)))
    }

    fun task(index: Int, random: Random = Random.Default): Task {
        val selected = kinds
        return when (selected[index % selected.size]) {
            Kind.MATH -> arithmetic(level, random)
            Kind.MEMORY -> Task(
                Kind.MEMORY,
                "Запомни клетки",
                (0..8).shuffled(random).take(3 + level).sorted().joinToString(""),
            )
            Kind.WORDS -> Task(Kind.WORDS, "Собери фразу", phrases[level].random(random))
            Kind.ORDER -> numberOrder(level, random)
            Kind.SERIES -> series(level, random)
            Kind.SUM -> sumPuzzle(level, random)
            Kind.COMPARE -> comparison(level, random)
        }
    }
}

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

data class WidgetInfo(val label: String, val time: String, val detail: String, val active: Boolean)

fun Book.widgetInfo(zone: ZoneId = ZoneId.systemDefault()): WidgetInfo {
    val ringing = current?.takeUnless { it.test }
    if (ringing != null) {
        val slot = localTime(ringing.alarm.at, zone)
        val minute = if (ringing.alarm.at > 0) slot.hour * 60 + slot.minute else ringing.alarm.minute
        return WidgetInfo(
            if (ringing.deferred) "Повторный звонок" else "Идёт звонок",
            clockText(minute),
            "Открыть задания",
            true,
        )
    }
    val alarm = nearestAlarm
    val snooze = deferred.minByOrNull { it.at }
    val check = checks.minByOrNull { it.starts }
    val first = listOfNotNull(alarm?.at, snooze?.at, check?.starts).minOrNull()
        ?: return WidgetInfo("Подъём", "— : —", "Нет будильников", false)
    val date = localTime(first, zone)
    val day = shortDays[date.dayOfWeek.value - 1]
    val label = when (first) {
        snooze?.at -> "Отложено"
        check?.starts -> "Проверка"
        else -> "Ближайший звонок"
    }
    return WidgetInfo(
        label,
        clockText(date.hour * 60 + date.minute),
        "$day, ${date.toLocalDate().shortDate()}",
        true,
    )
}
