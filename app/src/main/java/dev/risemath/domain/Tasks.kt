package dev.risemath.domain

import kotlin.math.abs
import kotlin.random.Random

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

internal fun generateTask(kind: Kind, level: Int, random: Random): Task = when (kind) {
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
             else math("${maxOf(a, b)} − ${minOf(a, b)}", abs(a - b))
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
