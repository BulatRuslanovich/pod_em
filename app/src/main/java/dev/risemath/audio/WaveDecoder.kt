package dev.risemath.audio

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.nio.ByteBuffer
import java.util.concurrent.Executors

// One optional analysis at a time, never on a playback or import queue.
private val analysis = Executors.newSingleThreadExecutor { Thread(it, "alarm-waveform") }

class WaveRequest(app: Context, val key: String, durationMs: Int) {
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var cancelled = false
    private var listener: (() -> Unit)? = null
    var percent = 0
        private set
    var result: Result<Waveform>? = null
        private set

    init {
        analysis.execute {
            if (cancelled) return@execute
            val wave = runCatching {
                Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
                var last = 0
                decodeWaveform(app.trackFiles().file(key), durationMs, { cancelled }) { n ->
                    if (n - last >= 5) {
                        last = n
                        main.post {
                            if (!cancelled) {
                                percent = n
                                listener?.invoke()
                            }
                        }
                    }
                }
            }
            main.post {
                if (!cancelled) {
                    result = wave
                    listener?.invoke()
                }
            }
        }
    }

    fun listen(update: (() -> Unit)?) {
        listener = update
        if (update != null) update()
    }

    fun cancel() {
        cancelled = true
        listener = null
    }
}

// MediaExtractor reads the private copy, never a remote document provider.
// Decode without an audio sink. Only small RMS bins are kept between buffers.
internal fun decodeWaveform(
    file: File,
    durationMs: Int,
    cancelled: () -> Boolean,
    progress: (Int) -> Unit,
): Waveform {
    val end = SystemClock.elapsedRealtime() + 60_000

    fun checkActive() {
        if (cancelled()) throw InterruptedIOException()
        if (SystemClock.elapsedRealtime() > end) throw IOException("Audio analysis timed out")
    }

    checkActive()
    val extractor = MediaExtractor()
    try {
        file.inputStream().use { extractor.setDataSource(it.fd) }
        val index = (0 until extractor.trackCount).firstOrNull {
            extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
        } ?: throw IOException("No audio track")
        extractor.selectTrack(index)
        val format = extractor.getTrackFormat(index)
        val mime = requireNotNull(format.getString(MediaFormat.KEY_MIME))
        var scan: PcmEnvelope? = null
        var encoding = AudioFormat.ENCODING_PCM_16BIT

        fun configure(pcm: MediaFormat) {
            val rate = pcm.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            val channels = pcm.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            val current = scan
            if (current == null) scan = PcmEnvelope(rate, channels, durationMs)
            else require(current.matches(rate, channels))
            encoding = if (pcm.containsKey(MediaFormat.KEY_PCM_ENCODING)) pcm.getInteger(MediaFormat.KEY_PCM_ENCODING)
                else AudioFormat.ENCODING_PCM_16BIT
        }

        fun consume(buffer: ByteBuffer) {
            val envelope = checkNotNull(scan)
            when (encoding) {
                AudioFormat.ENCODING_PCM_16BIT -> envelope.append16(buffer)
                AudioFormat.ENCODING_PCM_FLOAT -> envelope.appendFloat(buffer)
                else -> throw IOException("Unsupported PCM encoding")
            }
            progress(envelope.progress)
        }

        if (mime == MediaFormat.MIMETYPE_AUDIO_RAW) {
            configure(format)
            val block = ByteBuffer.allocateDirect(256 * 1024)
            while (scan?.full != true) {
                checkActive()
                block.clear()
                val size = extractor.readSampleData(block, 0)
                if (size < 0) break
                block.position(0)
                block.limit(size)
                consume(block)
                if (!extractor.advance()) break
            }
        } else {
            val codec = MediaCodec.createDecoderByType(mime)
            try {
                codec.configure(format, null, null, 0)
                codec.start()
                var eof = false
                val info = MediaCodec.BufferInfo()
                while (scan?.full != true) {
                    checkActive()
                    var fed = false
                    if (!eof) {
                        val input = codec.dequeueInputBuffer(0)
                        if (input >= 0) {
                            val data = checkNotNull(codec.getInputBuffer(input))
                            data.clear()
                            val size = extractor.readSampleData(data, 0)
                            if (size < 0) {
                                codec.queueInputBuffer(input, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                eof = true
                            } else {
                                codec.queueInputBuffer(input, 0, size, extractor.sampleTime, 0)
                                extractor.advance()
                            }
                            fed = true
                        }
                    }
                    val out = codec.dequeueOutputBuffer(info, if (fed) 0 else 10_000)
                    if (out == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) configure(codec.outputFormat)
                    if (out < 0) continue
                    try {
                        if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                            if (scan == null) configure(codec.outputFormat)
                            val data = checkNotNull(codec.getOutputBuffer(out))
                            data.limit(info.offset + info.size)
                            data.position(info.offset)
                            consume(data)
                        }
                    } finally {
                        codec.releaseOutputBuffer(out, false)
                    }
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                }
            } finally {
                codec.release()
            }
        }
        checkActive()
        val wave = checkNotNull(scan).finish()
        if (wave.durationMs < 2000) throw IOException("Not enough decoded data")
        return wave
    } finally {
        extractor.release()
    }
}
