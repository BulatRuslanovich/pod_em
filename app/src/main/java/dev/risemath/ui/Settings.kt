package dev.risemath.ui

import android.graphics.Outline
import android.view.View
import android.view.ViewOutlineProvider
import dev.risemath.MainActivity
import dev.risemath.Page
import dev.risemath.R
import dev.risemath.data.journalEnabled
import dev.risemath.data.loadBook
import dev.risemath.data.prefs
import dev.risemath.domain.clockText
import dev.risemath.pinWidget
import dev.risemath.refreshWidgets

fun MainActivity.showSettings() {
    screen(header = bar("Настройки")) {
        title("Оформление")
        row {
            Skin.values().forEachIndexed { index, style ->
                if (index > 0) gap(8)
                val selected = skin == style
                column(0, WRAP, 1f) {
                    round(if (selected) SECONDARY else CARD, 19)
                    pads(3, 3)
                    val art = put(android.widget.ImageView(context), FILL, 63)
                    art.scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
                    art.setImageResource(style.dawn)
                    art.clipToOutline = true
                    art.outlineProvider = object : ViewOutlineProvider() {
                        override fun getOutline(v: View, o: Outline) {
                            o.setRoundRect(0, 0, v.width, v.height, dp(16).toFloat())
                        }
                    }
                    text(style.title, 15, if (selected) BG else INK, true, h = 40, center = true).fit(12, 15)
                    isSelected = selected
                    tap(style.title) {
                        if (skin != style) {
                            prefs.edit().putString("skin", style.name).apply()
                            refreshWidgets()
                            recreate()
                        }
                    }
                }
            }
        }
        gap(14)
        card {
            option(
                R.drawable.ic_memory,
                "Виджет на рабочем столе",
                "Время звонка и быстрый доступ к новому будильнику",
            ) { pinWidget() }
        }
        title("Новые будильники")
        val book = loadBook()
        val template = book.alarms.firstOrNull { it.id == book.templateId }
        val templateLabel = if (template == null) "Стандартные настройки"
            else clockText(template.minute) + "  ·  " + template.caption
        card {
            option(R.drawable.ic_alarm, "Шаблон", templateLabel) { selectTemplate() }
        }
        gap(8)
        text(
            "Новые будильники получат время, звук, задания, отсрочку и проверку пробуждения из шаблона. Название и дни выбираются отдельно.",
            14,
            SOFT,
        )
        systemVolume(this)
        title("Во время звонка")
        card {
            var soften = prefs.getBoolean("soften", false)
            lateinit var quiet: OptionViews
            quiet = option(
                R.drawable.ic_volume,
                "Тише при решении",
                "Через 8 секунд без касаний громкость вернётся",
                ACCENT,
                soften,
            ) {
                soften = !soften
                prefs.edit().putBoolean("soften", soften).apply()
                quiet.check(soften)
            }
        }
        title("Данные")
        card {
            option(
                R.drawable.ic_history,
                "Журнал звонков",
                if (journalEnabled) "Последние звонки и проверка звука" else "Запись выключена",
            ) { go(Page.HISTORY) }
            line(48)
            option(
                R.drawable.ic_folder,
                "Перенос будильников",
                "Сохранить в ZIP или восстановить из файла",
                ACCENT,
            ) { go(Page.TRANSFER) }
        }
        permissionsCard(this, includeWakeCheck = true)
        gap(30)
        text("Подъём   ·   2.7", 14, SECONDARY, true, center = true)
        gap(7)
        text("Без рекламы и подписок. Данные на устройстве.", 13, SOFT, center = true)
    }
}
