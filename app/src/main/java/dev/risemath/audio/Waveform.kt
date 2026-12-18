package dev.risemath.audio

import dev.risemath.domain.maxStartSecond
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt
import kotlin.math.sqrt

const val WAVE_LIMIT_MS = 600_000
private const val BINS_PER_SECOND = 10
private const val MIN_RMS = 0.003f

/** A bounded summary of decoded audio. Suggestions are never applied automatically. */
class Waveform internal constructor(val durationMs: Int, private val levels: FloatArray) {
    val suggestion: Int? = findStart()

    // Compare 2-second windows, the shortest allowed remaining playback.
    // Prefer the first sustained section near the loudest. An isolated click
    // or a silent first half-second should not qualify as a good start.
    private fun findStart(): Int? {
        val width = 2 * BINS_PER_SECOND
        if (levels.size < width) return null
        val scores = FloatArray(minOf(maxStartSecond(durationMs), (levels.size - width) / BINS_PER_SECOND) + 1)
        var best = 0f
        for (second in scores.indices) {
            val first = second * BINS_PER_SECOND
            var sum = 0f
            var audible = 0
            var onset = 0
            for (i in first until first + width) {
                val value = levels[i]
                if (value >= MIN_RMS) {
                    audible++
                    if (i - first < 5) onset++
                    sum += sqrt(value)
                }
            }
            if (audible >= 12 && onset >= 3) {
                scores[second] = sum
                best = maxOf(best, sum)
            }
        }
        if (best == 0f) return null
        return scores.indexOfFirst { it >= best * 0.85f }
    }

    // One aggregation per layout width, never per frame or slider movement.
    fun bars(count: Int): FloatArray {
        require(count in 1..2048)
        val peak = maxOf(levels.maxOrNull() ?: 0f, MIN_RMS)
        return FloatArray(count) { i ->
            val start = i * levels.size / count
            val end = maxOf(start + 1, (i + 1) * levels.size / count)
            var top = 0f
            for (j in start until end) top = maxOf(top, levels[j])
            sqrt(top / peak)
        }
    }

    fun secondAt(fraction: Float, fullDurationMs: Int): Int {
        val max = minOf(durationMs / 1000, maxStartSecond(fullDurationMs))
        return (fraction.coerceIn(0f, 1f) * durationMs / 1000f).roundToInt().coerceIn(0, max)
    }
}

// Root mean square over all channels. Squaring each sample separately avoids
// losing stereo audio with opposite left/right polarities. Read only the
// current codec buffer, and retain at most 6000 floats for an entire song.
class PcmEnvelope(private val rate: Int, private val channels: Int, limitMs: Int) {
    init {
        require(rate in 8000..384000 && channels in 1..16 && limitMs > 0)
    }
    private val limit = minOf(limitMs, WAVE_LIMIT_MS)
    private val bins = FloatArray((limit + 99) / 100)
    private val samplesPerSecond = rate * channels
    private val total = limit.toLong() * rate / 1000 * channels
    private var samples = 0L
    private var bin = 0
    private var energy = 0.0
    private var accumulated = 0
    private val shortBlock = ShortArray(4096)
    private val floatBlock = FloatArray(4096)
    val full get() = samples >= total
    val progress get() = (samples * 100 / total).toInt()

    fun matches(sampleRate: Int, channelCount: Int) = rate == sampleRate && channels == channelCount

    // A non-integral number of frames per 100 ms at 11025 Hz must not
    // accumulate drift at the right edge of the graph.
    private fun take(available: Int): Int {
        val end = minOf(total, (bin + 1L) * rate / BINS_PER_SECOND * channels)
        return minOf(available.toLong(), end - samples).toInt()
    }

    private fun add(count: Int, squareSum: Double) {
        accumulated += count
        samples += count
        energy += squareSum
        if (full || samples == (bin + 1L) * rate / BINS_PER_SECOND * channels) flush()
    }

    private fun flush() {
        if (accumulated == 0) return
        bins[bin++] = sqrt(energy / accumulated).toFloat().coerceIn(0f, 1f)
        energy = 0.0
        accumulated = 0
    }

    fun append16(pcm: ByteBuffer) {
        require(pcm.remaining() % 2 == 0)
        val input = pcm.order(ByteOrder.nativeOrder()).asShortBuffer()
        while (input.hasRemaining() && !full) {
            val count = take(minOf(input.remaining(), shortBlock.size))
            input.get(shortBlock, 0, count)
            var sum = 0L
            for (i in 0 until count) {
                val v = shortBlock[i].toInt()
                sum += v * v
            }
            add(count, sum / (32768.0 * 32768.0))
        }
    }

    fun appendFloat(pcm: ByteBuffer) {
        require(pcm.remaining() % 4 == 0)
        val input = pcm.order(ByteOrder.nativeOrder()).asFloatBuffer()
        while (input.hasRemaining() && !full) {
            val count = take(minOf(input.remaining(), floatBlock.size))
            input.get(floatBlock, 0, count)
            var sum = 0.0
            for (i in 0 until count) {
                val v = floatBlock[i]
                if (v.isFinite()) {
                    val value = v.coerceIn(-1f, 1f)
                    sum += value * value
                }
            }
            add(count, sum)
        }
    }

    fun finish(): Waveform {
        require(samples > 0)
        flush()
        val duration = (samples * 1000 + samplesPerSecond / 2) / samplesPerSecond
        return Waveform(duration.toInt(), bins.copyOf(bin))
    }
}
