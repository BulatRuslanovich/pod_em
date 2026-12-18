package dev.risemath.ui

import android.widget.ImageView
import android.widget.TextView
import dev.risemath.MainActivity
import dev.risemath.R
import dev.risemath.domain.Kind
import dev.risemath.domain.taskText

private val mathExamples = listOf("7 + 5", "42 ÷ 6", "(6 + 4) × 3", "(? + 5) × 4 = 32")
internal val difficultyLabels = listOf("Легко", "Средне", "Сложно", "Эксперт")

fun MainActivity.showTasks() {
    screen(
        header = bar("Задания"),
        footer = {
            iconButton(R.drawable.ic_play, "Пробный звонок", SECONDARY, INSET, 23, 56) { activate(draft, true) }
            gap(10)
            button("Готово", R.drawable.ic_check, w = 0, weight = 1f) { back() }
        },
    ) {
        gap(8)
        button("Попробовать без звука", R.drawable.ic_silent, TINT, SECONDARY, 52) {
            startPractice()
        }
        gap(14)
        text("Выбери одно или несколько заданий. В серии они будут чередоваться.", 15, SOFT)
        gap(16)
        val choices = mutableMapOf<Kind, OptionViews>()
        val buttons = mutableListOf<TextView>()
        lateinit var count: TextView
        lateinit var plus: ImageView
        lateinit var minus: ImageView

        fun hint(kind: Kind) = when (kind) {
            Kind.MATH -> mathExamples[draft.level]
            Kind.MEMORY -> "Запомни рисунок  ·  ${draft.level + 3}/9"
            Kind.WORDS -> "Собери фразу из слов"
            Kind.SUM -> if (draft.level < 2) "Набери сумму из двух чисел" else "Набери сумму из трёх чисел"
            Kind.COMPARE -> listOf(
                "7 + 4  ?  12",
                "31 − 8  ?  10 + 13",
                "6 × 7  ?  45 − 2",
                "(5 + 6) × 3  ?  5 × 7 − 3",
            )[draft.level]
            Kind.SERIES -> listOf(
                "3, 6, 9, 12, ?",
                "34, 29, ?, 19, 14",
                "2, 6, ?, 54, 162",
                "3, 5, 9, 15, ?, 33",
            )[draft.level]
            Kind.ORDER -> when (draft.level) {
                0 -> "Числа от 1 до 6 по порядку"
                1 -> "Числа от 1 до 9 по порядку"
                2 -> "9 чисел по возрастанию"
                else -> "9 чисел по убыванию"
            }
        }

        fun refreshTasks() {
            choices.forEach { (kind, row) ->
                row.check(draft.missions and kind.bit != 0)
                row.info?.label(hint(kind))
            }
            buttons.forEachIndexed { index, button -> button.mark(index == draft.level) }
            count.label(taskText(draft.count))
            minus.setColorFilter(if (draft.count > Integer.bitCount(draft.missions)) SECONDARY else DIM)
            plus.setColorFilter(if (draft.count < 10) SECONDARY else DIM)
        }

        card {
            for (kind in Kind.values()) {
                if (kind != Kind.MATH) line(48)
                choices[kind] = option(
                    draft.copy(missions = kind.bit).symbol(),
                    kind.title,
                    hint(kind),
                    toggle = kind in draft.kinds,
                ) {
                    val mask = draft.missions xor kind.bit
                    if (mask == 0) toast("Оставь хотя бы одно задание")
                    else draft = draft.copy(missions = mask, count = maxOf(draft.count, Integer.bitCount(mask)))
                    refreshTasks()
                }
            }
        }
        title("Сложность")
        row {
            difficultyLabels.forEachIndexed { index, label ->
                if (index > 0) gap(5)
                buttons += choice(label, draft.level == index) {
                    draft = draft.copy(level = index)
                    refreshTasks()
                }
            }
        }
        title("Длина серии")
        card {
            row(h = 68) {
                minus = iconButton(R.drawable.ic_minus, "Меньше заданий", SECONDARY, INSET) {
                    if (draft.count > Integer.bitCount(draft.missions)) {
                        draft = draft.copy(count = draft.count - 1)
                        refreshTasks()
                    } else toast("Минимум по одному заданию каждого вида")
                }
                count = text(taskText(draft.count), 19, INK, true, 0, 48, 1f, true)
                count.fit(14, 19)
                plus = iconButton(R.drawable.ic_plus, "Больше заданий", SECONDARY, INSET) {
                    if (draft.count < 10) {
                        draft = draft.copy(count = draft.count + 1)
                        refreshTasks()
                    } else toast("Максимум 10 заданий")
                }
            }
        }
        refreshTasks()
        gap(14)
        text("Сигнал выключится после всей серии. Ошибка не сбросит уже решённые задания.", 14, SOFT)
    }
}
