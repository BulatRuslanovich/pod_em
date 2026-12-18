package dev.risemath.audio

import dev.risemath.R

data class Tone(val key: String, val label: String, val hint: String, val raw: Int = 0, val durationMs: Int = 0)

val tones = listOf(
    Tone("default", "Системная", "Как в настройках телефона"),
    Tone("piano", "Рассвет", "Мягкие клавиши", R.raw.piano),
    Tone("dew", "Капли", "Звонкие переливы", R.raw.dew),
    Tone("pulse", "Пульс", "Быстрый ритм", R.raw.pulse),
    Tone("shore", "Берег", "Калимба и тихие волны", R.raw.shore),
    Tone("grove", "Роща", "Птичьи трели", R.raw.grove),
    Tone("beacon", "Маяк", "Настойчивый электронный звонок", R.raw.beacon),
    Tone("chime", "Сигнал", "Короткий двойной звонок", R.raw.chime),
)
