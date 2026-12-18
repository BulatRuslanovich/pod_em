package dev.risemath

import android.content.Context
import android.content.Intent
import android.media.MediaPlayer
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.StatFs
import android.os.storage.StorageManager
import android.provider.OpenableColumns
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors
import kotlin.concurrent.thread

// Alarm files must be available before the first unlock after a reboot.
// noBackupFilesDir is private to the application, including on device transfer.
fun Context.trackFiles() = TrackFiles(File(deviceStorage.noBackupFilesDir, "alarm-tracks")) { folder ->
    runCatching {
        val storage = getSystemService(StorageManager::class.java)!!
        storage.getAllocatableBytes(storage.getUuidForPath(folder))
    }.getOrElse { StatFs(folder.path).availableBytes }
}

internal fun MediaPlayer.openFile(file: File) {
    file.inputStream().use { setDataSource(it.fd) }
}

internal fun verifyTrack(file: File): Int = inspectAudio { openFile(file) }

// Use the very same URI, private file or resource descriptor as the ringing
// service. No playback, wake lock, vibration or request for audio focus here.
internal fun verifySound(app: Context, key: String): Int = inspectAudio { openSound(app, key) }

private inline fun inspectAudio(source: MediaPlayer.() -> Unit): Int {
    val player = MediaPlayer()
    try {
        player.source()
        player.prepare()
        val duration = player.duration
        val tracks = runCatching { player.trackInfo }.getOrNull()
        if (duration <= 0 || (tracks != null && tracks.isNotEmpty() &&
                tracks.none { it.trackType == MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_AUDIO }))
            throw IOException("No playable audio")
        return duration
    } finally {
        player.release()
    }
}

private fun Context.copyTrack(uri: Uri, cancelled: () -> Boolean): Tone {
    require(uri.scheme == "content")
    val stream = contentResolver.openInputStream(uri) ?: throw IOException("Missing document")
    var duration = 0
    val key = stream.use { source -> trackFiles().store(source, cancelled) { duration = verifyTrack(it) } }
    return Tone(key, "", "В приложении", durationMs = duration)
}

private val main = Handler(Looper.getMainLooper())

// This job owns only an application context. The screen attaches a listener
// while it is visible, including across orientation changes.
class TrackImport(app: Context, uri: Uri, fromFile: Boolean) {
    @Volatile private var cancelled = false
    private var result: Result<Tone>? = null
    private var listener: ((Result<Tone>) -> Unit)? = null

    init {
        thread(name = "alarm-import") {
            val value = runCatching {
                val local = app.copyTrack(uri) { cancelled }
                val name = runCatching {
                    app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                        ?.use { cursor ->
                            if (cursor.moveToFirst()) cursor.getString(0)?.substringBeforeLast('.') else null
                        }
                }.getOrNull()?.trim()?.take(100)
                local.copy(label = name.orEmpty().ifBlank { if (fromFile) "Мой файл" else "Мелодия телефона" })
            }
            main.post {
                if (!cancelled) {
                    result = value
                    listener?.invoke(value)
                }
            }
        }
    }

    fun listen(deliver: ((Result<Tone>) -> Unit)?) {
        listener = deliver
        if (deliver != null) result?.let(deliver)
    }

    fun cancel() {
        cancelled = true
        listener = null
    }
}

// Older versions may have a local track but no duration yet.
fun Context.readDuration(key: String, result: (Int) -> Unit) {
    val app = applicationContext
    thread(name = "alarm-duration") {
        val duration = runCatching { verifyTrack(app.trackFiles().file(key)) }.getOrNull() ?: return@thread
        main.post { result(duration) }
    }
}

// One queue serializes housekeeping. In particular, pruning must not remove a
// new file before a migration has updated the saved key.
private val maintenance = Executors.newSingleThreadExecutor { Thread(it, "alarm-storage") }

fun Context.cleanSounds() {
    val requestedAt = System.currentTimeMillis()
    val app = applicationContext
    maintenance.execute {
        val keep = app.loadBook().usedSounds()
        runCatching { app.trackFiles().prune(keep, requestedAt) }
        val resolver = app.contentResolver
        val grants = runCatching { resolver.persistedUriPermissions }.getOrNull() ?: return@execute
        for (access in grants) {
            if (access.isReadPermission && access.uri.toString() !in keep) {
                runCatching { resolver.releasePersistableUriPermission(
                    access.uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION,
                ) }
            }
        }
    }
}

// Version 2.0 and 2.1 stored document URIs. Leave an inaccessible URI intact
// and offer to pick it again. Only update a still-current book on the UI thread.
fun MainActivity.upgradeSounds() {
    val app = applicationContext
    val keys = loadBook().usedSounds().filter { it.startsWith("content:") }
    if (keys.isEmpty()) return
    maintenance.execute {
        val copied = mutableMapOf<String, String>()
        for (key in keys) {
            val local = runCatching { app.copyTrack(Uri.parse(key)) { false } }.getOrNull()
            if (local != null) copied[key] = local.key
        }
        main.post {
            if (isDestroyed || isFinishing || page != Page.HOME) return@post
            val book = loadBook()
            if (book.current != null) return@post
            val updated = book.localizeSounds(copied)
            if (updated != book) storeBook(updated)
            if (updated.usedSounds().any { it in keys && it !in copied })
                toast("Нет доступа к старой мелодии. Выбери файл заново")
            cleanSounds()
        }
    }
}
