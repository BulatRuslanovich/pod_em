package dev.risemath

import android.app.AlertDialog
import android.content.Context
import android.media.AudioManager
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.TextView

private const val LOG_ENABLED = "journal-enabled"
private const val LOG_ROWS = "journal-1"

val Context.journalEnabled get() = prefs.getBoolean(LOG_ENABLED, false)

// The service and activity update this small optional history on the same
// looper. SharedPreferences.apply queues the disk write. Turning off logging
// removes the rows and the in-memory copy in one operation.
private var cached: Journal? = null

private fun Context.journal(): Journal {
    if (!journalEnabled) return Journal()
    return cached ?: Journal.decode(prefs.getString(LOG_ROWS, null)).also { cached = it }
}

fun Context.resetJournal(enabled: Boolean) {
    cached = null
    prefs.edit().putBoolean(LOG_ENABLED, enabled).remove(LOG_ROWS).apply()
}

fun Context.record(change: (Journal) -> Journal) {
    if (!journalEnabled) return
    val current = journal()
    val next = change(current)
    if (next != current) {
        cached = next
        prefs.edit().putString(LOG_ROWS, next.encode()).apply()
    }
}

fun Context.systemAlarmPercent(): Int = runCatching {
    val audio = getSystemService(AudioManager::class.java)!!
    val n = audio.getStreamVolume(AudioManager.STREAM_ALARM)
    if (n == 0 || audio.isStreamMute(AudioManager.STREAM_ALARM)) 0 else
        (100 * n / audio.getStreamMaxVolume(AudioManager.STREAM_ALARM).coerceAtLeast(1)).coerceIn(1, 100)
}.getOrDefault(-1)

private fun RingEntry.label() = when (result) {
    Outcome.RINGING -> "Идёт звонок"
    Outcome.SOLVED -> "Решено"
    Outcome.SNOOZED -> "Отложено"
    Outcome.MISSED -> "Пропущено"
}

private fun RingEntry.summary() = when (result) {
    Outcome.MISSED -> "Сигнал опоздал больше чем на час"
    Outcome.SNOOZED -> "Ещё $snooze мин"
    Outcome.SOLVED -> taskText(count) + " за " + countdown(duration)
    Outcome.RINGING -> taskText(count)
}

private fun RingEntry.soundLabel() = when {
    systemVolume == 0 -> "Громкость на нуле"
    output == OutputState.FAILED -> "Звук не запустился"
    output == OutputState.BACKUP -> "Запасной сигнал"
    output == OutputState.PLAYING -> "Выбранная мелодия"
    else -> "Нет данных о звуке"
}

private fun RingEntry.stamp() = clockText(local.hour * 60 + local.minute)

private fun MainActivity.details(e: RingEntry) {
    val subtitle = buildList {
        add(e.local.toLocalDate().fullDate() + if (e.repeat) "  ·  Повторный звонок" else "")
        add(e.summary())
        if (e.result != Outcome.MISSED) {
            add(
                when (e.output) {
                    OutputState.PLAYING -> "Плеер запустил выбранную мелодию."
                    OutputState.BACKUP -> "Плеер переключился на запасной «Сигнал». Выбери мелодию заново."
                    OutputState.FAILED -> "Не удалось запустить звук. Проверь будильник кнопкой ▶."
                    OutputState.STARTING -> "Плеер не успел подтвердить запуск."
                },
            )
            if (e.systemVolume >= 0) add("Громкость будильников в телефоне  ·  ${e.systemVolume}%")
            add("Громкость этого сигнала  ·  ${e.alarmVolume}%")
        } else add("После такого опоздания приложение ждёт следующего звонка по расписанию.")
    }
    dialog(
        AlertDialog.Builder(this).setTitle(e.stamp() + "  ·  " + e.label())
            .setMessage(subtitle.joinToString("\n\n")).setPositiveButton("Закрыть", null).create(),
    )
}

private class HistoryCard(private val host: MainActivity) {
    private lateinit var entry: RingEntry
    private lateinit var stamp: TextView
    private lateinit var date: TextView
    private lateinit var badge: TextView
    private lateinit var summary: TextView
    private lateinit var sound: TextView
    val view = Stack(host).apply {
        tag = this@HistoryCard
        column {
            round(CARD, 20)
            pads(16, 14)
            row {
                stamp = text("", 25, INK, true, 80, 36)
                stamp.fit(17, 25)
                gap(5)
                date = text("", 14, SOFT, false, 0, 36, 1f).apply { fit(11, 14) }
                gap(7)
                badge = text("", 13, SECONDARY, true, 96, 30, center = true).apply {
                    pads(6)
                    fit(10, 13)
                }
            }
            gap(6)
            summary = text("", 15, INK)
            sound = text("", 13, SOFT).apply { setPadding(0, context.dp(6), 0, 0) }
            tap(radius = 20) { host.details(entry) }
        }
        gap(10)
    }

    fun bind(value: RingEntry) {
        entry = value
        stamp.label(value.stamp())
        date.label(value.local.toLocalDate().shortDate())
        badge.label(value.label())
        badge.setTextColor(
            when (value.result) {
                Outcome.MISSED -> ERROR
                Outcome.SOLVED -> SUCCESS
                else -> SECONDARY
            },
        )
        badge.round(if (value.result == Outcome.MISSED) WARM else TINT, 14)
        summary.label((if (value.repeat) "Повтор  ·  " else "") + value.summary())
        sound.visibility = if (value.result == Outcome.MISSED) View.GONE else View.VISIBLE
        sound.label(value.soundLabel())
        sound.setTextColor(
            when {
                value.systemVolume == 0 || value.output == OutputState.FAILED -> ERROR
                value.output == OutputState.BACKUP -> ACCENT
                else -> SOFT
            },
        )
    }
}

private class HistoryRows(private val host: MainActivity, private val rows: List<RingEntry>) : BaseAdapter() {
    override fun getCount() = rows.size

    override fun getItem(position: Int) = rows[position]

    override fun getItemId(position: Int) = position.toLong()

    override fun getView(position: Int, convert: View?, parent: ViewGroup): View {
        val holder = convert?.tag as? HistoryCard ?: HistoryCard(host)
        holder.bind(getItem(position))
        return holder.view
    }
}

fun MainActivity.showHistory() {
    val enabled = journalEnabled
    val rows = journal().entries
    val action: (Stack.() -> Unit)? = if (rows.isEmpty()) null else ({
        iconButton(R.drawable.ic_dots, "Управление журналом", bg = CARD) {
            options(
                "Журнал звонков",
                listOf(
                    "Удалить все записи" to {
                        confirm("Очистить журнал?", "Будильники останутся в расписании.", "Удалить") {
                            resetJournal(true)
                            render()
                        }
                    },
                ),
            )
        }
    })
    screen(items = HistoryRows(this, rows), header = bar("Журнал звонков", action)) {
        gap(7)
        card {
            lateinit var setting: OptionViews
            setting = option(
                R.drawable.ic_history,
                "Запоминать звонки",
                "До $HISTORY_LIMIT записей на телефоне",
                toggle = enabled,
            ) {
                if (enabled && rows.isNotEmpty()) {
                    setting.check(true)
                    confirm("Выключить журнал?", "Записи удалятся. Расписание сохранится.", "Выключить") {
                        resetJournal(false)
                        render()
                    }
                } else {
                    resetJournal(!enabled)
                    render()
                }
            }
        }
        gap(14)
        text(
            "Здесь видны время, результат и состояние плеера. Названия песен и ответы не записываются.",
            14,
            SOFT,
        )
        if (rows.isNotEmpty()) title("Последние звонки")
        else {
            gap(44)
            row {
                gravity = android.view.Gravity.CENTER
                icon(R.drawable.ic_history, SECONDARY, 36, 78).round(TINT, 39)
            }
            gap(18)
            text(if (enabled) "Пока нет записей" else "Журнал выключен", 20, INK, true, center = true)
            gap(10)
            text(
                if (enabled) "Здесь появится следующий звонок по расписанию. Тренировки и пробы не учитываются."
                    else "Включи запись, чтобы проверить, как сработал будильник.",
                15,
                SOFT,
                center = true,
            )
            gap(16)
        }
    }
}
