package dev.risemath

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.StatFs
import dev.risemath.audio.cleanSounds
import dev.risemath.audio.tones
import dev.risemath.audio.trackFiles
import dev.risemath.audio.verifyTrack
import dev.risemath.data.NoTrackSpace
import dev.risemath.data.PortableAlarms
import dev.risemath.data.TrackFiles
import dev.risemath.data.deviceStorage
import dev.risemath.data.loadBook
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.nio.file.Files
import java.util.concurrent.Executors

sealed class TransferStatus {
    object Idle : TransferStatus()

    data class Busy(val label: String) : TransferStatus()

    data class Ready(val backup: PortableAlarms, val directory: File, val adding: Int) : TransferStatus()

    data class Saved(val alarms: Int, val songs: Int, val replaced: Int) : TransferStatus()

    data class Restored(val added: Int, val scheduled: Boolean) : TransferStatus()

    data class Failed(val message: String) : TransferStatus()
}

private val transfers = Executors.newSingleThreadExecutor { Thread(it, "alarm-transfer") }

// Retained across configuration changes. Neither the worker nor the content
// resolver holds an Activity. A job completion can only affect its own request.
class Transfer(private val app: Context) {
    private val main = Handler(Looper.getMainLooper())
    private val builtin get() = tones.map { it.key }.toSet()
    private val stagingRoot get() = File(app.deviceStorage.cacheDir, "alarm-preview")
    @Volatile private var generation = 0L
    var state: TransferStatus = TransferStatus.Idle
        private set
    var listener: (() -> Unit)? = null
    val busy get() = state is TransferStatus.Busy

    fun clear() {
        generation++
        val folder = (state as? TransferStatus.Ready)?.directory
        if (folder != null) transfers.execute { folder.deleteRecursively() }
        state = TransferStatus.Idle
        listener?.invoke()
    }

    private fun begin(label: String): Long {
        val token = ++generation
        state = TransferStatus.Busy(label)
        listener?.invoke()
        return token
    }

    private fun post(token: Long, status: TransferStatus) {
        main.post {
            if (token != generation) {
                if (status is TransferStatus.Ready) transfers.execute { status.directory.deleteRecursively() }
            } else {
                state = status
                listener?.invoke()
            }
        }
    }

    private fun failure(t: Throwable, description: String) = TransferStatus.Failed(
        when (t) {
            is NoTrackSpace -> "Для проверки всех мелодий не хватает места на телефоне."
            is SecurityException -> "Нет доступа к файлу. Выбери документ или папку заново."
            else -> description
        },
    )

    fun export(uri: Uri, includeAudio: Boolean) {
        if (busy) return
        val snapshot = app.loadBook()
        val token = begin("Сохраняю будильники")
        transfers.execute {
            if (token != generation) return@execute
            val result = runCatching {
                val data = PortableAlarms.from(snapshot, includeAudio, builtin)
                if (token != generation) throw InterruptedIOException()
                val output = app.contentResolver.openOutputStream(uri, "wt") ?: throw IOException()
                output.use { data.write(it, app.trackFiles()) { token != generation } }
                TransferStatus.Saved(data.data.alarms.size, data.tracks.size, data.substituted)
            }.getOrElse { failure(
                it,
                "Не удалось записать копию. Проверь свободное место или сохрани настройки без песен.",
            ) }
            post(token, result)
        }
    }

    fun preview(uri: Uri) {
        if (busy) return
        val token = begin("Проверяю файл и мелодии")
        transfers.execute {
            if (token != generation) return@execute
            val result = runCatching {
                val root = stagingRoot
                if (!root.isDirectory && !root.mkdirs() && !root.isDirectory) throw IOException()
                // Recover a stale preview after process death. All jobs use the
                // same serial worker and a directory owned only by this feature.
                root.listFiles()?.filter { it.name.startsWith("copy-") }?.forEach { it.deleteRecursively() }
                val dir = Files.createTempDirectory(root.toPath(), "copy-").toFile()
                try {
                    val stage = TrackFiles(dir) { (StatFs(it.path).availableBytes - 2L * 1024 * 1024).coerceAtLeast(0L) }
                    if (token != generation) throw InterruptedIOException()
                    val input = app.contentResolver.openInputStream(uri) ?: throw IOException()
                    val data = input.use { PortableAlarms.read(
                        it,
                        stage,
                        builtin,
                        { token != generation },
                        ::verifyTrack,
                    ) }
                    val existing = app.loadBook()
                    val add = data.merge(existing).alarms.size - existing.alarms.size
                    TransferStatus.Ready(data, dir, add)
                } catch (t: Throwable) {
                    dir.deleteRecursively()
                    throw t
                }
            }.getOrElse { failure(
                it,
                "Не удалось проверить файл. Выбери целую ZIP-копию «Подъёма» с поддерживаемыми мелодиями.",
            ) }
            post(token, result)
        }
    }

    fun applyCopy() {
        val preview = state as? TransferStatus.Ready ?: return
        val token = begin("Добавляю будильники")
        transfers.execute {
            val installed = runCatching {
                val stage = TrackFiles(preview.directory)
                val dest = app.trackFiles()
                for (key in preview.backup.tracks) {
                    if (token != generation) throw InterruptedIOException()
                    dest.installVerified(key, stage)
                }
            }
            preview.directory.deleteRecursively()
            main.post {
                if (token != generation || installed.isFailure) {
                    app.cleanSounds()
                    if (token == generation) {
                        state = failure(
                            checkNotNull(installed.exceptionOrNull()),
                            "Не удалось сохранить мелодии. Расписание не изменено.",
                        )
                        listener?.invoke()
                    }
                    return@post
                }
                // Merge into the live queue, preserving alarms that fired while
                // MediaPlayer was validating the files on the worker thread.
                val current = app.loadBook()
                val merged = preview.backup.merge(current)
                val scheduled = if (merged == current) true else app.storeBook(merged)
                state = TransferStatus.Restored(merged.alarms.size - current.alarms.size, scheduled)
                listener?.invoke()
            }
        }
    }
}
