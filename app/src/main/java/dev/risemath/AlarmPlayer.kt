package dev.risemath

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import java.util.concurrent.Executors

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

private val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM)
    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
private val focusQueue = Executors.newSingleThreadExecutor { Thread(it, "alarm-focus") }

// Getting a new HandlerThread's looper can block the caller until it starts.
// Queue the first commands without waiting, then reuse the looper across taps.
// A slow external provider cannot hold up an app-private song or the backup.
private class AudioQueue(name: String) : HandlerThread(name) {
    private val waiting = mutableListOf<Runnable>()
    lateinit var handler: Handler
        private set

    override fun onLooperPrepared() {
        synchronized(waiting) {
            handler = Handler(checkNotNull(Looper.myLooper()))
            waiting.forEach { handler.post(it) }
            waiting.clear()
        }
    }

    fun submit(action: () -> Unit) {
        synchronized(waiting) {
            val command = Runnable(action)
            if (::handler.isInitialized) handler.post(command) else waiting.add(command)
        }
    }
}

private val localQueue by lazy { AudioQueue("alarm-local").apply { start() } }
private val providerQueue by lazy { AudioQueue("alarm-provider").apply { start() } }
private val chimeQueue by lazy { AudioQueue("alarm-backup").apply { start() } }

internal fun MediaPlayer.openSound(app: Context, key: String) {
    val raw = tones.firstOrNull { it.key == key }?.raw ?: 0
    when {
        raw != 0 -> app.resources.openRawResourceFd(raw).use {
            setDataSource(it.fileDescriptor, it.startOffset, it.length)
        }
        key.isTrack() -> openFile(app.trackFiles().file(key))
        key == "default" -> setDataSource(app, RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM))
        else -> {
            val uri = Uri.parse(key)
            require(uri.scheme == "content")
            setDataSource(app, uri)
        }
    }
}

// MediaPlayer callbacks, volume changes and release all run on the same looper
// as its constructor. The main thread only decides which attempt is current.
fun alarmPlayer(context: Context) = Playback(AndroidPlayback(context.applicationContext))

private class AndroidPlayback(private val app: Context) : PlaybackPlatform {
    private val main = Handler(Looper.getMainLooper())
    private val audio = app.getSystemService(AudioManager::class.java)!!
    // Distinct listeners give the picker and the service independent focus tokens.
    private val focusChanges = object : AudioManager.OnAudioFocusChangeListener {
        override fun onAudioFocusChange(change: Int) = Unit
    }
    private val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        .setAudioAttributes(attributes).setOnAudioFocusChangeListener(focusChanges, main).build()

    override fun focus(hold: Boolean) {
        focusQueue.execute {
            runCatching {
                if (hold) audio.requestAudioFocus(request) else audio.abandonAudioFocusRequest(request)
            }
        }
    }

    override fun after(ms: Long, callback: () -> Unit): () -> Unit {
        val call = Runnable { callback() }
        main.postDelayed(call, ms)
        return { main.removeCallbacks(call) }
    }

    override fun track(key: String, volume: Int, fade: Int, startSecond: Int): PlayingTrack =
        Track(key, volume, fade, startSecond)

    private inner class Track(val key: String, var volume: Int, val fade: Int, val startSecond: Int) : PlayingTrack {
        private val queue = when {
            key == "chime" -> chimeQueue
            key == "default" || key.startsWith("content:") -> providerQueue
            else -> localQueue
        }
        private var player: MediaPlayer? = null
        private var quiet = false
        private val nextStep = Runnable { ramp() }
        private var startTime = 0L
        private var probe: Runnable? = null
        private var afterSeek: Runnable? = null
        @Volatile private var closed = false

        override fun play(ready: () -> Unit, error: () -> Unit) {
            fun failed() {
                if (!closed) main.post { error() }
            }

            // start() returning is not evidence that the decoder started playing.
            // Poll off the UI thread, bounded by Playback's per-source timeout.
            fun confirm(sound: MediaPlayer) {
                if (closed) return
                try {
                    if (sound.isPlaying) {
                        probe = null
                        main.post { if (!closed) ready() }
                    } else {
                        probe = Runnable { confirm(sound) }.also { queue.handler.postDelayed(it, 120) }
                    }
                } catch (_: Exception) { failed() }
            }

            queue.submit {
                if (closed) return@submit
                try {
                    val sound = MediaPlayer()
                    player = sound
                    sound.setAudioAttributes(attributes)
                    sound.setWakeMode(app, PowerManager.PARTIAL_WAKE_LOCK)
                    sound.setOnErrorListener { _, _, _ ->
                        failed()
                        true
                    }
                    sound.setOnInfoListener { _, code, _ ->
                        if (code == MediaPlayer.MEDIA_INFO_AUDIO_NOT_PLAYING) failed()
                        false
                    }
                    sound.setOnPreparedListener {
                        if (closed) return@setOnPreparedListener
                        try {
                            val skip = startSecond.coerceIn(0, maxStartSecond(sound.duration)) * 1000L
                            sound.isLooping = skip == 0L
                            fun begin() {
                                if (closed) return
                                try {
                                    val initial = startTime == 0L
                                    if (initial) startTime = SystemClock.elapsedRealtime()
                                    ramp()
                                    sound.start()
                                    if (initial) confirm(sound)
                                } catch (_: Exception) { failed() }
                            }

                            if (skip > 0L) {
                                // The seek is asynchronous. Let it finish before the first
                                // note and each loop. Some codecs never report a seek.
                                fun resume() {
                                    val pending = afterSeek ?: return
                                    queue.handler.removeCallbacks(pending)
                                    afterSeek = null
                                    begin()
                                }

                                fun restart() {
                                    if (closed) return
                                    afterSeek = Runnable { resume() }.also { queue.handler.postDelayed(it, 1200) }
                                    try { sound.seekTo(skip, MediaPlayer.SEEK_CLOSEST) }
                                    catch (_: Exception) { resume() }
                                }

                                sound.setOnSeekCompleteListener { resume() }
                                sound.setOnCompletionListener { restart() }
                                restart()
                            } else begin()
                        } catch (_: Exception) {
                            failed()
                        }
                    }
                    sound.openSound(app, key)
                    if (!closed) sound.prepareAsync()
                } catch (_: Exception) {
                    failed()
                }
            }
        }

        private fun ramp() {
            if (closed) return
            val elapsed = SystemClock.elapsedRealtime() - startTime
            val level = gainFor(volume, fade, elapsed, quiet)
            runCatching { player?.setVolume(level, level) }
            queue.handler.removeCallbacks(nextStep)
            if (elapsed < fade * 1000L) queue.handler.postDelayed(nextStep, 150)
        }

        override fun attenuate(enabled: Boolean) {
            queue.submit {
                quiet = enabled
                if (startTime > 0) ramp()
            }
        }

        override fun volume(percent: Int) {
            queue.submit {
                volume = percent
                if (startTime > 0) ramp()
            }
        }

        override fun close() {
            if (closed) return
            closed = true
            queue.submit {
                queue.handler.removeCallbacks(nextStep)
                probe?.let { queue.handler.removeCallbacks(it) }
                afterSeek?.let { queue.handler.removeCallbacks(it) }
                afterSeek = null
                probe = null
                runCatching { player?.release() }
                player = null
            }
        }
    }
}
