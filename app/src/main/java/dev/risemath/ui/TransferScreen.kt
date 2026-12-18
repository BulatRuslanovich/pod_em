package dev.risemath.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.view.Gravity
import android.widget.ProgressBar
import dev.risemath.MainActivity
import dev.risemath.Page
import dev.risemath.R
import dev.risemath.TransferStatus
import dev.risemath.data.isPickedSound
import dev.risemath.data.isTrack
import dev.risemath.domain.Book
import dev.risemath.domain.clockText
import dev.risemath.domain.dayText
import dev.risemath.domain.fullDate
import java.time.LocalDate

private const val OPEN_ARCHIVE = 71
private const val SAVE_ALARMS = 72
private const val SAVE_MUSIC = 73

@Suppress("DEPRECATION")
private fun MainActivity.archivePicker(request: Int) {
    val read = request == OPEN_ARCHIVE
    val intent = Intent(if (read) Intent.ACTION_OPEN_DOCUMENT else Intent.ACTION_CREATE_DOCUMENT)
        .addCategory(Intent.CATEGORY_OPENABLE)
    if (read) {
        intent.type = "*/*"
        intent.putExtra(
            Intent.EXTRA_MIME_TYPES,
            arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream"),
        )
    } else {
        intent.type = "application/zip"
        intent.putExtra(Intent.EXTRA_TITLE, "RiseMath-${LocalDate.now()}.zip")
    }
    try { startActivityForResult(intent, request) }
    catch (_: ActivityNotFoundException) { toast("На телефоне нет приложения для выбора файлов") }
}

fun MainActivity.pickedArchive(request: Int, uri: Uri?) {
    if (uri == null || uri.scheme != "content") return toast("Выбери файл через системное окно")
    when (request) {
        OPEN_ARCHIVE -> transfer.preview(uri)
        SAVE_ALARMS, SAVE_MUSIC -> transfer.export(uri, request == SAVE_MUSIC)
    }
}

fun MainActivity.cancelTransfer() {
    val operation = transfer.state
    confirm(
        "Прервать операцию?",
        "При сохранении в выбранной папке может остаться неполная копия.",
        "Прервать",
    ) { if (operation === transfer.state) transfer.clear() }
}

private fun Stack.status(icon: Int, heading: String, description: String, error: Boolean = false) {
    gap(22)
    row {
        gravity = Gravity.CENTER
        icon(icon, if (error) ERROR else SECONDARY, 38, 80).round(if (error) WARM else TINT, 40)
    }
    gap(20)
    text(heading, 22, INK, true, center = true)
    gap(12)
    text(description, 15, SOFT, center = true)
    gap(24)
}

private fun Stack.totals(count: Int, tracks: Int, replaced: Int) {
    card {
        row(h = 56) {
            text("Будильников", 16)
            space()
            text(count.toString(), 18, ACCENT, true)
        }
        line()
        row(h = 56) {
            text("Файлов музыки", 16)
            space()
            text(tracks.toString(), 18, ACCENT, true)
        }
    }
    if (replaced > 0) {
        gap(10)
        text("Будильников с заменой своей песни на системную мелодию — $replaced.", 14, ACCENT)
    }
    gap(18)
}

fun MainActivity.showTransfer(book: Book) {
    val state = transfer.state
    screen(header = bar("Перенос будильников"), centered = state is TransferStatus.Busy) {
        when (state) {
            TransferStatus.Idle -> {
                val rows = book.alarms.filter { it.quickMinutes == 0 }
                val tracks = rows.map { it.sound }.filter { it.isTrack() }.toSet().size
                title("Сохранить копию")
                if (rows.isEmpty()) {
                    text("Сначала сохрани хотя бы один обычный будильник.", 15, SOFT)
                } else {
                    card {
                        if (tracks > 0) {
                            option(
                                R.drawable.ic_note,
                                "Вместе с песнями",
                                "Будильников — ${rows.size}  ·  файлов музыки — $tracks",
                                ACCENT,
                            ) { archivePicker(SAVE_MUSIC) }
                            line(48)
                        }
                        option(
                            R.drawable.ic_alarm,
                            "Только настройки",
                            if (rows.any { it.sound.isPickedSound() }) "В копии свои песни заменятся системной мелодией"
                            else "Время, повторы, задания и параметры звонка",
                        ) { archivePicker(SAVE_ALARMS) }
                    }
                    gap(12)
                    text(
                        "ZIP сохраняется без пароля. В нём будут названия будильников и выбранные данные. Журнал и таймеры останутся на этом телефоне.",
                        14,
                        SOFT,
                    )
                }
                title("Восстановить из копии")
                card {
                    option(R.drawable.ic_folder, "Открыть файл ZIP", "Сначала проверь содержимое копии", ACCENT) {
                        archivePicker(OPEN_ARCHIVE)
                    }
                }
                gap(12)
                text(
                    "Текущие будильники сохранятся. Новые появятся выключенными. Одинаковые настройки повторно не добавляются.",
                    14,
                    SOFT,
                )
            }
            is TransferStatus.Busy -> {
                row {
                    gravity = Gravity.CENTER
                    put(ProgressBar(context), 52, 52)
                }
                gap(24)
                text(state.label, 20, INK, true, center = true)
                gap(28)
                button("Прервать", fill = CARD, ink = SOFT) { cancelTransfer() }
            }
            is TransferStatus.Ready -> {
                val items = state.backup.data.alarms
                title("В копии")
                totals(items.size, state.backup.tracks.size, state.backup.substituted)
                card {
                    items.take(5).forEachIndexed { index, a ->
                        if (index != 0) line()
                        row(h = 56) {
                            text(clockText(a.minute), 21, SECONDARY, true, 76, 44).fit(14, 21)
                            gap(8)
                            text(
                                a.title.ifBlank { a.date?.fullDate() ?: dayText(a.days) },
                                15,
                                INK,
                                w = 0,
                                h = 44,
                                weight = 1f,
                            )
                                .fit(11, 15)
                        }
                    }
                    if (items.size > 5) text("И ещё ${items.size - 5}", 14, DIM, h = 44)
                }
                gap(15)
                if (state.adding == 0) {
                    text("Все будильники из копии уже есть на телефоне.", 15, SOFT)
                } else {
                    text(
                        "Новых будильников — ${state.adding}. Они будут выключены, пока ты сам их не включишь.",
                        15,
                        SOFT,
                    )
                    gap(20)
                    button("Добавить будильники", R.drawable.ic_check) { transfer.applyCopy() }
                }
                gap(10)
                button(if (state.adding == 0) "Готово" else "Отмена", fill = CARD, ink = SOFT) { transfer.clear() }
            }
            is TransferStatus.Saved -> {
                status(
                    R.drawable.ic_check,
                    "Копия сохранена",
                    "На другом телефоне выбери «Открыть файл ZIP» в разделе переноса.",
                )
                totals(state.alarms, state.songs, state.replaced)
                button("Готово") { back() }
            }
            is TransferStatus.Restored -> {
                status(
                    R.drawable.ic_check,
                    "Добавлено будильников — ${state.added}",
                    "Проверь время и включи нужные будильники в списке.",
                )
                if (!state.scheduled) {
                    text("Проверь разрешение на точные будильники.", 15, ERROR)
                    gap(12)
                }
                button("К будильникам", R.drawable.ic_alarm) { go(Page.HOME) }
            }
            is TransferStatus.Failed -> {
                status(R.drawable.ic_folder, "Операция не завершена", state.message, true)
                button("Вернуться к переносу") { transfer.clear() }
            }
        }
    }
}
