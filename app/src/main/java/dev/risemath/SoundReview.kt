package dev.risemath

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.widget.SeekBar
import java.util.concurrent.Executors

private val inspections = Executors.newFixedThreadPool(2) { Thread(it, "alarm-inspect") }

sealed class ProbeResult {
    data class Opened(val durationMs: Int) : ProbeResult()

    object Unavailable : ProbeResult()

    object Slow : ProbeResult()
}

// A delayed result must never reach another draft. A slow document provider
// may continue to block in prepare(), but the worker holds no screen reference
// after cancellation or timeout. This pool is separate from all real players.
class SoundProbe(app: Context, key: String, onResult: (ProbeResult) -> Unit) {
    private val main = Handler(Looper.getMainLooper())
    private var listener: ((ProbeResult) -> Unit)? = onResult
    @Volatile private var closed = false
    private val deadline = Runnable { complete(ProbeResult.Slow) }

    init {
        main.postDelayed(deadline, 8000)
        inspections.execute {
            if (closed) return@execute
            val result = runCatching {
                if (key.isTrack()) app.trackFiles().checksum(key) { closed }
                if (closed) return@execute
                ProbeResult.Opened(verifySound(app, key))
            }.getOrElse { ProbeResult.Unavailable }
            if (!closed) main.post { complete(result) }
        }
    }

    private fun complete(result: ProbeResult) {
        val deliver = listener ?: return
        close()
        deliver(result)
    }

    fun close() {
        closed = true
        main.removeCallbacks(deadline)
        listener = null
    }
}

// Shared by Settings and the silent test. A hardware volume key or Android's
// own slider can change the stream without generating a SeekBar event here.
fun MainActivity.systemVolume(box: Stack) = with(box) {
    val stream = AudioManager.STREAM_ALARM
    val maximum = audio.getStreamMaxVolume(stream).coerceAtLeast(1)
    val fixed = audio.isVolumeFixed
    title("Системная громкость")
    card {
        val subtitle = text("", 16, h = 46)
        val volume = put(SeekBar(context), FILL, 48)
        volume.contentDescription = "Громкость всех будильников телефона"
        volume.max = maximum
        volume.isEnabled = !fixed
        var shown = -1

        fun sync(moving: Boolean = false) {
            val current = audio.getStreamVolume(stream)
            val actual = if (current == 0 || audio.isStreamMute(stream)) 0 else current
            if (!moving && !volume.isPressed && volume.progress != current) volume.progress = current
            if (shown != actual) {
                shown = actual
                subtitle.label(
                    if (actual == 0) "Звук будильников выключен"
                        else getString(R.string.system_level, actual * 100 / maximum),
                )
                subtitle.setTextColor(if (actual == 0) ERROR else INK)
            }
        }

        sync()
        tick = { if (!volume.isPressed) sync() }
        volume.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(view: SeekBar, n: Int, user: Boolean) {
                if (!user || fixed) return
                try { audio.setStreamVolume(stream, n, 0) }
                catch (_: SecurityException) { toast("Измени громкость кнопками телефона") }
                sync(moving = true)
            }

            override fun onStartTrackingTouch(view: SeekBar) {}

            override fun onStopTrackingTouch(view: SeekBar) {
                view.post { sync() }
            }
        })
        text(
            if (fixed) "На этом устройстве громкость фиксирована." else
                "Меняет громкость всех будильников на телефоне.",
            14,
            SOFT,
        )
        gap(12)
    }
}

fun MainActivity.permissionsCard(box: Stack, includeWakeCheck: Boolean) = with(box) {
    title("Разрешения")
    card {
        fun access(icon: Int, label: String, allowed: Boolean, ok: String, action: () -> Unit) {
            val item = option(
                icon,
                label,
                if (allowed) ok else "Нужно разрешить",
                if (allowed) SECONDARY else ACCENT,
                action = action,
            )
            if (!allowed) item.info?.setTextColor(ERROR)
        }

        access(R.drawable.ic_bell, "Уведомления", hasNotifications, "Включены") {
            notificationSettings(RING_CHANNEL)
        }
        if (includeWakeCheck) {
            line(48)
            access(
                R.drawable.ic_sun,
                "Проверка пробуждения",
                notifications.areNotificationsEnabled() && notifications.getNotificationChannel(CHECK_CHANNEL)?.importance != 0,
                "Уведомления включены",
            ) { notificationSettings(CHECK_CHANNEL) }
        }
        line(48)
        access(R.drawable.ic_alarm, "Точные будильники", canSchedule, "Разрешены") {
            if (!canSchedule) settings(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM) else settings()
        }
        if (Build.VERSION.SDK_INT >= 34) {
            line(48)
            val allowed = canPopUp
            val access = option(
                R.drawable.ic_shield,
                "Поверх блокировки",
                if (allowed) "Полноэкранный звонок" else "Открывать через уведомление",
            ) {
                settings(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT)
            }
            if (!allowed) access.info?.setTextColor(ACCENT)
        }
    }
}

fun MainActivity.showSoundReview() {
    val alarm = draft
    screen(
        header = bar("Проверка без звука"),
        footer = {
            button("Проба со звуком", R.drawable.ic_play, w = FILL) { activate(alarm, true) }
        },
    ) {
        gap(8)
        card {
            val start = if (alarm.startSecond == 0) "" else "  ·  с " + audioTime(alarm.startSecond)
            option(
                R.drawable.ic_note,
                alarm.soundName,
                "Громкость звонка ${alarm.volume}%$start",
                ACCENT,
            ) { go(Page.SOUND) }
            line()
            val status = text("Проверяю мелодию…", 16, SECONDARY, true)
            status.pads(0, 12)
            status.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            val detail = text("Звук и вибрация не включатся.", 14, SOFT)
            val again = text("Проверить ещё раз", 15, ACCENT, true, h = 48)
            again.visibility = View.GONE
            fun startCheck() {
                probe?.close()
                status.label("Проверяю мелодию…")
                status.setTextColor(SECONDARY)
                detail.label("Звук и вибрация не включатся.")
                again.visibility = View.GONE
                probe = SoundProbe(applicationContext, alarm.sound) { result ->
                    status.setTextColor(if (result is ProbeResult.Opened) SUCCESS else ERROR)
                    when (result) {
                        is ProbeResult.Opened -> {
                            status.label(if (alarm.sound.isTrack()) "Файл цел, мелодия открывается" else "Мелодия открывается")
                            val length = audioTime(result.durationMs / 1000)
                            detail.label(
                                if (alarm.startSecond > maxStartSecond(result.durationMs))
                                    "Длина трека $length. Проверь выбранное начало песни."
                                    else "Длина трека $length. Чтобы проверить громкость на слух, запусти пробу внизу.",
                            )
                        }
                        ProbeResult.Slow -> {
                            status.label("Проверка заняла больше 8 секунд")
                            detail.label("Попробуй ещё раз или выбери встроенный звук.")
                        }
                        ProbeResult.Unavailable -> {
                            status.label("Не удалось открыть мелодию")
                            detail.label("Нажми на название трека и выбери другую мелодию.")
                        }
                    }
                    if (result !is ProbeResult.Opened) again.visibility = View.VISIBLE
                }
            }

            again.tap { startCheck() }
            gap(12)
            startCheck()
        }
        systemVolume(this)
        val mode = runCatching { notifications.currentInterruptionFilter }.getOrNull()
        if (mode == NotificationManager.INTERRUPTION_FILTER_NONE || mode == NotificationManager.INTERRUPTION_FILTER_PRIORITY) {
            gap(12)
            card {
                option(
                    R.drawable.ic_silent,
                    "Включён режим «Не беспокоить»",
                    "Проверь, разрешены ли будильники",
                    ACCENT,
                ) {
                    runCatching { startActivity(Intent(Settings.ACTION_SOUND_SETTINGS)) }
                        .onFailure { toast("Открой настройки звука телефона") }
                }
            }
        }
        permissionsCard(this, alarm.checkMinutes > 0)
        gap(15)
        text(
            "Здесь можно проверить звук и разрешения. Чтобы проверить запуск на заблокированном экране, вернись в редактор и выбери «Проверить через минуту».",
            14,
            SOFT,
        )
    }
}
