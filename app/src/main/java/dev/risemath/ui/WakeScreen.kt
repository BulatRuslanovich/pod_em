package dev.risemath.ui

import android.view.Gravity
import android.view.View
import dev.risemath.MainActivity
import dev.risemath.R
import dev.risemath.data.loadBook
import dev.risemath.domain.WakeCheck
import dev.risemath.domain.countdown
import dev.risemath.storeBook

// The timeout alarm stays armed until the same still-open check is solved.
// A delivery from the notification, another screen or a past check cannot
// discard a newer one. Waiting and typing never starts the ringing service.
fun MainActivity.showCheckScreen(check: WakeCheck) {
    fun confirmWake(answer: String? = null): Boolean {
        val now = System.currentTimeMillis()
        val old = loadBook()
        if (old.current != null || old.openCheck(now) != check) {
            render()
            return true
        }
        val updated = old.confirm(check.alarm.id, check.starts, now, answer)
        if (updated == old) return false
        val scheduled = storeBook(updated)
        if (!scheduled) toast("Проверь разрешение на точные будильники")
        else if (updated.openCheck(now) == null) toast("Доброго утра!")
        render()
        return true
    }

    val task = check.task
    if (task == null) {
        screen(centered = true) {
            row {
                gravity = Gravity.CENTER
                icon(R.drawable.ic_sun, ACCENT, 52, 94).round(WARM, 47)
            }
            gap(28)
            text("Ты уже проснулся?", 28, INK, true, center = true)
            gap(14)
            text("Подтверди, что встал, иначе будильник зазвонит снова.", 17, SOFT, center = true)
            gap(18)
            val time = text("", 52, SECONDARY, true, h = 82, center = true)
            tick = { now -> time.label(countdown(check.end - now)) }
            gap(25)
            button("Я встал", R.drawable.ic_check) { confirmWake() }
        }
        return
    }

    val compact = resources.configuration.screenHeightDp < 705
    screen(
        centered = true,
        header = {
            icon(R.drawable.ic_sun, ACCENT, 28)
            gap(10)
            text("Проверка пробуждения", 18, INK, true, 0, 46, 1f).fit(12, 18)
            gap(10)
            val time = text("", 22, SECONDARY, true)
            tick = { now ->
                val left = check.end - now
                time.label(countdown(left))
                val color = if (left <= 10_000) ERROR else SECONDARY
                if (time.currentTextColor != color) time.setTextColor(color)
            }
        },
    ) {
        text("Реши пример до конца отсчёта, иначе будильник зазвонит снова.", 15, SOFT, center = true)
        text(task.prompt, 44, INK, true, h = if (compact) 68 else 98, center = true).fit(16, 44)
        val field = text(
            checkDigits.ifEmpty { "?" },
            34,
            ACCENT,
            true,
            h = if (compact) 50 else 64,
            center = true,
        ).apply {
            round(CARD, 20)
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        val instruction = if ('?' in task.prompt) "Какое число пропущено?" else "Введи ответ и нажми галочку"
        val help = text(instruction, 15, SOFT, h = if (compact) 40 else 52, center = true).apply {
            fit(11, 15)
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        numberKeys(compact) { key ->
            when (key) {
                '=' -> {
                    if (confirmWake(checkDigits)) return@numberKeys
                    help.label(if (checkDigits.isEmpty()) "Сначала введи ответ" else "Попробуй ещё раз")
                    help.setTextColor(ERROR)
                    checkDigits = ""
                }
                '<' -> checkDigits = checkDigits.dropLast(1)
                else -> if (checkDigits.length < 3) {
                    checkDigits += key
                    help.label(instruction)
                    help.setTextColor(SOFT)
                }
            }
            field.label(checkDigits.ifEmpty { "?" })
        }
        gap(8)
    }
}
