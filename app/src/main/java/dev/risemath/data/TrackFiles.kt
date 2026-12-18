package dev.risemath.data

import dev.risemath.domain.Alarm
import dev.risemath.domain.Book
import dev.risemath.domain.MINUTE
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.security.MessageDigest
import java.util.zip.CRC32

private const val TRACK_PREFIX = "local:"
private val hashName = Regex("[0-9a-f]{64}")

fun String.isTrack() = startsWith(TRACK_PREFIX) && hashName.matches(substring(TRACK_PREFIX.length))

fun String.isPickedSound() = isTrack() || startsWith("content:")

internal fun MessageDigest.trackKey() = buildString {
    val alphabet = "0123456789abcdef"
    append(TRACK_PREFIX)
    for (b in digest()) {
        append(alphabet[(b.toInt() ushr 4) and 15])
        append(alphabet[b.toInt() and 15])
    }
}

// Use the same key for previews, trials and real alarms. A failed trial must be
// audible too. In a music picker, report the error rather than previewing a substitute.
fun playbackSources(key: String, preview: Boolean): List<String> =
    if (preview || key == "chime") listOf(key) else listOf(key, "chime")

// A file can be shared by multiple alarms or a pending repeat even after the
// source alarm is changed. Keep it until the last reference is gone.
fun Book.usedSounds(): Set<String> = buildSet {
    alarms.forEach { add(it.sound) }
    sessions.forEach { add(it.alarm.sound) }
    deferred.forEach { add(it.alarm.sound) }
    checks.forEach { add(it.alarm.sound) }
}

fun Book.localizeSounds(keys: Map<String, String>): Book {
    fun convert(a: Alarm): Alarm {
        val key = keys[a.sound] ?: return a
        if (!a.sound.startsWith("content:") || !key.isTrack()) return a
        return a.copy(sound = key)
    }

    return copy(
        alarms = alarms.map(::convert),
        sessions = sessions.map { it.copy(alarm = convert(it.alarm)) },
        checks = checks.map { it.copy(alarm = convert(it.alarm)) },
        deferred = deferred.map { it.copy(alarm = convert(it.alarm)) },
    )
}

class TrackFiles(
    private val folder: File,
    private val storageBudget: (File) -> Long = { Long.MAX_VALUE },
) {
    fun file(key: String): File {
        require(key.isTrack())
        return File(folder, key.substring(TRACK_PREFIX.length))
    }

    // The preflight check and ZIP writer verify every byte, including the
    // part after the decoder's initial probe. Never run this on the UI thread.
    fun checksum(key: String, cancelled: () -> Boolean = { false }): Long {
        val source = file(key)
        if (source.length() == 0L) throw IOException("Missing track")
        val crc = CRC32()
        val digest = MessageDigest.getInstance("SHA-256")
        source.inputStream().use { input ->
            val block = ByteArray(64 * 1024)
            while (true) {
                if (cancelled()) throw InterruptedIOException()
                val n = input.read(block)
                if (n < 0) break
                crc.update(block, 0, n)
                digest.update(block, 0, n)
            }
        }
        if (digest.trackKey() != key) throw IOException("Damaged track")
        return crc.value
    }

    // Only make a track visible after it can actually be opened by the decoder.
    // The .part file and the final name live on the same filesystem.
    fun store(
        input: InputStream,
        cancelled: () -> Boolean = { false },
        validate: (File) -> Unit,
    ): String {
        if (!folder.isDirectory && !folder.mkdirs() && !folder.isDirectory) throw IOException("Storage unavailable")
        val tmp = File.createTempFile("import-", ".part", folder)

        fun checkActive() {
            if (cancelled()) throw InterruptedIOException("Cancelled")
        }

        try {
            val digest = MessageDigest.getInstance("SHA-256")
            tmp.outputStream().use { output ->
                val buffer = ByteArray(64 * 1024)
                var remaining = storageBudget(folder)
                while (true) {
                    checkActive()
                    val n = input.read(buffer)
                    if (n < 0) break
                    if (n == 0) throw IOException("Unreadable track")
                    // Some document providers give no length. Bound the stream to
                    // the capacity reported at import time, also for unknown sizes.
                    if (remaining < n) throw NoTrackSpace()
                    remaining -= n
                    digest.update(buffer, 0, n)
                    output.write(buffer, 0, n)
                }
                checkActive()
                if (output.channel.size() == 0L) throw IOException("Empty track")
                output.fd.sync()
            }
            validate(tmp)
            checkActive()
            val key = digest.trackKey()
            if (!tmp.renameTo(file(key))) throw IOException("Cannot store track")
            return key
        } finally {
            tmp.delete()
        }
    }

    fun installVerified(key: String, source: TrackFiles) {
        val staged = source.file(key)
        val target = file(key)
        require(staged.isFile)
        if (!folder.isDirectory && !folder.mkdirs() && !folder.isDirectory) throw IOException("Storage unavailable")
        if (staged.renameTo(target)) return
        // Android can assign different filesystem quotas to cache and files.
        staged.inputStream().use { require(store(it) { } == key) }
    }

    fun prune(keep: Set<String>, olderThan: Long = Long.MAX_VALUE) {
        for (f in folder.listFiles().orEmpty()) {
            if (hashName.matches(f.name) && TRACK_PREFIX + f.name !in keep &&
                f.lastModified() < olderThan) f.delete()
            if (f.name.startsWith("import-") && f.name.endsWith(".part") &&
                System.currentTimeMillis() - f.lastModified() > 24L * 60 * MINUTE) f.delete()
        }
    }
}

class NoTrackSpace : IOException()
