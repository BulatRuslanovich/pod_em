package dev.risemath.audio

import dev.risemath.data.isTrack
import dev.risemath.data.playbackSources
import dev.risemath.domain.Alarm
import dev.risemath.domain.OutputState
import dev.risemath.domain.Session

fun gainFor(volume: Int, fadeSeconds: Int, elapsedMs: Long, quiet: Boolean): Float {
    val progress = if (fadeSeconds <= 0) 1f else
        (elapsedMs / (fadeSeconds * 1000f)).coerceIn(0f, 1f)
    val ceiling = volume.coerceIn(0, 100) / 100f
    return ceiling * (if (quiet) 0.25f else 1f) * (0.12f + progress * 0.88f)
}

data class AlarmOutput(val alarm: Alarm, val test: Boolean, val state: OutputState = OutputState.STARTING) {
    fun matches(session: Session) = alarm == session.alarm && test == session.test

    fun started(key: String) = copy(state = if (key == alarm.sound) OutputState.PLAYING else OutputState.BACKUP)

    fun message(muted: Boolean): String = when {
        state == OutputState.FAILED -> "Нет звука. Проверь другую мелодию"
        muted -> "Громкость будильника на нуле"
        state == OutputState.BACKUP -> "Включён запасной «Сигнал»"
        state == OutputState.PLAYING -> "Играет «${alarm.soundName}»"
        else -> "Открываю «${alarm.soundName}»…"
    }
}

interface PlayingTrack {
    // All callbacks enter the same event loop as the controller.
    fun play(ready: () -> Unit, error: () -> Unit)

    fun volume(percent: Int)

    fun attenuate(enabled: Boolean)

    fun close()
}

interface PlaybackPlatform {
    fun track(key: String, volume: Int, fade: Int, startSecond: Int): PlayingTrack

    fun focus(hold: Boolean)

    fun after(ms: Long, callback: () -> Unit): () -> Unit
}

// A readiness or error callback may belong to a track the user already replaced.
// Only the current instance may start a fallback, notify the UI or change focus.
class Playback(private val platform: PlaybackPlatform) {
    private var active: PlayingTrack? = null
    private var cancelTimeout: (() -> Unit)? = null
    private var cancelQuiet: (() -> Unit)? = null
    private var volume = 100

    fun soften() {
        val track = active ?: return
        cancelQuiet?.invoke()
        track.attenuate(true)
        cancelQuiet = platform.after(8000) {
            active?.attenuate(false)
            cancelQuiet = null
        }
    }

    fun start(
        alarm: Alarm,
        preview: Boolean = false,
        onStarted: (String) -> Unit = {},
        onFailure: () -> Unit = {},
    ) {
        stop()
        platform.focus(true)
        volume = alarm.volume
        val sources = playbackSources(alarm.sound, preview)

        fun attempt(index: Int) {
            val key = sources[index]
            val start = if (index == 0 && key.isTrack()) alarm.startSecond.coerceAtLeast(0) else 0
            val track = platform.track(key, volume, if (preview || index > 0) 0 else alarm.fade, start)
            active = track
            if (cancelQuiet != null) track.attenuate(true)
            fun fail() {
                if (active !== track) return
                if (index + 1 == sources.size) {
                    stop()
                    onFailure()
                } else {
                    cancelTimeout?.invoke()
                    active = null
                    track.close()
                    attempt(index + 1)
                }
            }

            cancelTimeout = platform.after(5000, ::fail)
            track.play(
                ready = {
                    if (active === track && cancelTimeout != null) {
                        cancelTimeout?.invoke()
                        cancelTimeout = null
                        onStarted(key)
                    }
                },
                error = ::fail,
            )
        }

        attempt(0)
    }

    fun volume(percent: Int) {
        volume = percent.coerceIn(0, 100)
        active?.volume(volume)
    }

    fun stop() {
        cancelQuiet?.invoke()
        cancelQuiet = null
        cancelTimeout?.invoke()
        cancelTimeout = null
        val track = active ?: return
        active = null
        track.close()
        platform.focus(false)
    }
}
