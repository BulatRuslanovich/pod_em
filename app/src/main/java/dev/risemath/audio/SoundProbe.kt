package dev.risemath.audio

import android.content.Context
import android.os.Handler
import android.os.Looper
import dev.risemath.data.isTrack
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
