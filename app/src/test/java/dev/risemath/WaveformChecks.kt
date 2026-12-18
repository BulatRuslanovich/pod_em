package dev.risemath

import dev.risemath.audio.PcmEnvelope
import dev.risemath.audio.WAVE_LIMIT_MS
import dev.risemath.audio.Waveform
import dev.risemath.domain.maxStartSecond
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.random.Random

private fun pcm(n: Int) = ByteBuffer.allocate(n).order(ByteOrder.nativeOrder())

fun checkWaveforms() {
    val rate = 8000

    fun trace(seconds: Int = 12, sample: (Int) -> Int): Waveform {
        val scan = PcmEnvelope(rate, 2, seconds * 1000)
        val block = pcm(4 * rate)
        var before = 0
        repeat(seconds) { sec ->
            block.clear()
            for (i in 0 until rate) {
                val value = sample(sec * rate + i)
                block.putShort(value.toShort()).putShort((-value).toShort())
            }
            block.flip()
            scan.append16(block)
            check(scan.progress >= before)
            before = scan.progress
        }
        check(scan.full && scan.progress == 100)
        return scan.finish()
    }

    val silent = trace { 0 }
    check(silent.suggestion == null && silent.bars(80).all { it == 0f })
    val tick = trace { if (it == rate) 32767 else 0 }
    check(tick.suggestion == null)
    val wave = trace { if (it < 3 * rate) 0 else 20000 }
    check(wave.suggestion == 3 && wave.durationMs == 12000)
    check(wave.bars(12).contentEquals(FloatArray(12) { if (it < 3) 0f else 1f }))
    check(wave.secondAt(-0.2f, 12000) == 0 && wave.secondAt(0.5f, 12000) == 6)
    check(wave.secondAt(1.3f, 12000) == 10 && wave.secondAt(1f, 90000) == 12)
    check(trace { if (it < rate * 4) 300 else 22000 }.suggestion == 4)
    check(trace { if (it < rate * 4) 18000 else 22000 }.suggestion == 0)
    check(trace { if (it < rate * 10) 0 else 16000 }.suggestion == 10)
    check(trace { if (it < rate * 11) 0 else 16000 }.suggestion == null)
    check(trace { if (it < rate * 4) 100 else -32768 }.suggestion == 4)
    check(trace { 3 }.suggestion == null)
    val random = Random(702)
    for (hz in listOf(8000, 11025, 22050, 44100, 48000, 96000)) for (channels in listOf(1, 2, 6)) {
        // Odd-sized chunks intentionally split frames and 100 ms bins.
        val duration = 3100
        val s16 = PcmEnvelope(hz, channels, duration)
        val f32 = PcmEnvelope(hz, channels, duration)
        val a = pcm(8192)
        val b = pcm(16384)
        val target = duration * hz / 1000 * channels
        var position = 0
        while (position < target) {
            val size = random.nextInt(1, 4097)
            a.clear()
            b.clear()
            repeat(size) {
                val n = if (position < hz * channels) 0 else random.nextInt(-32768, 32768)
                a.putShort(n.toShort())
                b.putFloat(n / 32768f)
                position++
            }
            a.flip()
            b.flip()
            s16.append16(a.asReadOnlyBuffer())
            f32.appendFloat(b.asReadOnlyBuffer())
        }
        check(s16.full && f32.full)
        val first = s16.finish()
        val second = f32.finish()
        check(first.durationMs == duration && second.durationMs == duration)
        check(first.suggestion == 1 && second.suggestion == 1)
        val left = first.bars(97)
        val right = second.bars(97)
        check(left.indices.all { abs(left[it] - right[it]) < 0.0001f })
    }
    val invalid = PcmEnvelope(44100, 1, 30000)
    val block = pcm(16).putFloat(Float.NaN).putFloat(Float.POSITIVE_INFINITY).putFloat(4f).putFloat(-4f)
    block.flip()
    invalid.appendFloat(block)
    check(invalid.finish().bars(14).all { it.isFinite() && it in 0f..1f })
    check(runCatching { PcmEnvelope(0, 1, 5000) }.isFailure)
    check(runCatching { PcmEnvelope(44100, 0, 5000) }.isFailure)
    check(runCatching { PcmEnvelope(44100, 2, 5000).append16(pcm(3)) }.isFailure)
    check(runCatching { PcmEnvelope(44100, 2, 5000).finish() }.isFailure)
    val bounded = PcmEnvelope(8000, 1, Int.MAX_VALUE)
    val blank = pcm(16000)
    repeat(WAVE_LIMIT_MS/1000 + 2) { bounded.append16(blank) }
    check(bounded.full && bounded.finish().durationMs == WAVE_LIMIT_MS)
}

// Optional real PCM from the bundled Ogg and WAV tracks, decoded by FFmpeg.
fun checkWaveFiles(folder: File) {
    val tracks = folder.listFiles().orEmpty().filter { it.extension == "pcm" }
    check(tracks.size == 7)
    for (track in tracks) {
        val envelope = PcmEnvelope(32000, 1, WAVE_LIMIT_MS)
        val block = ByteArray(8192)
        track.inputStream().use { input ->
            while (true) {
                val n = input.read(block)
                if (n < 0) break
                envelope.append16(ByteBuffer.wrap(block, 0, n))
            }
        }
        val wave = envelope.finish()
        check(abs(wave.durationMs - track.length() / 64) <= 1)
        check(wave.bars(96).any { it > 0.8f })
        val offset = checkNotNull(wave.suggestion) { track.name }
        check(offset in 0..maxStartSecond(wave.durationMs))
    }
    println("OK — seven decoded tracks, waveform data and start suggestions")
}
