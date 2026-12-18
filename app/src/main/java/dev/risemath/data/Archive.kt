package dev.risemath.data

import dev.risemath.domain.Book
import dev.risemath.domain.maxStartSecond
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.InterruptedIOException
import java.io.OutputStream
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

// Only metadata is read into RAM. Stored (uncompressed) audio is copied in
// chunks, checked against free space and named by its verified content digest.
const val MAX_EXPORTED_ROWS = 4096
private const val MAX_HEADER = 2 * 1024 * 1024
private const val MANIFEST = "risemath.txt"
private const val END = "complete"
private const val MAGIC = "RiseMath/1"

data class PortableAlarms(val data: Book, val substituted: Int) {
    val tracks: Set<String> get() = data.alarms.map { it.sound }.filter { it.isTrack() }.toSet()

    private fun validate(sounds: Set<String>) {
        val rows = data.alarms
        require(rows.size in 1..MAX_EXPORTED_ROWS && data.nextId == rows.size + 1)
        require(data.sessions.isEmpty() && data.checks.isEmpty() && data.deferred.isEmpty())
        require(data.templateId == null || data.templateId in 1..rows.size)
        require(substituted in 0..rows.size)
        for ((i, a) in rows.withIndex()) {
            require(a.id == i + 1 && a.at == 0L && a.quickMinutes == 0)
            require(a.title.length <= 48 && a.soundName.length <= 100)
            require(a.volume in 1..100 && a.fade in 0..120)
            require(a.sound in sounds || a.sound.isTrack())
            require(a.durationMs >= 0 && a.startSecond in 0..maxStartSecond(a.durationMs))
            require(a.sound.isTrack() || (a.startSecond == 0 && a.durationMs == 0))
            require(a.snooze in setOf(0, 5, 10, 15) && a.checkMinutes in setOf(0, 1, 3, 5, 10))
            require(a.exceptions.size <= 366)
            require((a.exceptions.keys + listOfNotNull(a.date, a.resumeOn)).all { it.year in 1970..9999 })
            Book().save(a) // Reuse the same constraints as the editor.
        }
    }

    // Merge only after confirmation, keeping the live book (including pending
    // sessions, wake checks and template) independent of the file contents.
    fun merge(existing: Book): Book {
        val alarms = existing.alarms.toMutableList()
        val known = alarms.associate { it.copy(id = 0, at = 0) to it.id }.toMutableMap()
        var id = existing.nextId
        var template = existing.templateId
        for (row in data.alarms) {
            val key = row.copy(id = 0, at = 0)
            val actual = known.getOrPut(key) {
                val newId = id++
                alarms.add(row.copy(id = newId, at = 0))
                newId
            }
            if (existing.alarms.isEmpty() && data.templateId == row.id) template = actual
        }
        return existing.copy(alarms = alarms, nextId = id, templateId = template)
    }

    fun write(output: OutputStream, source: TrackFiles, cancelled: () -> Boolean = { false }) {
        if (cancelled()) throw InterruptedIOException()
        val header = "$MAGIC\n$substituted\n${BookCodec.encode(data)}".toByteArray(Charsets.US_ASCII)
        require(header.size <= MAX_HEADER)
        ZipOutputStream(output.buffered()).use { zip ->
            zip.store(MANIFEST, header)
            val block = ByteArray(64 * 1024)
            for (key in tracks.sorted()) {
                val file = source.file(key)
                val checksum = source.checksum(key, cancelled)
                zip.putNextEntry(storedEntry(fileName(key), file.length(), checksum))
                file.inputStream().use { input ->
                    while (true) {
                        if (cancelled()) throw InterruptedIOException()
                        val n = input.read(block)
                        if (n < 0) break
                        zip.write(block, 0, n)
                    }
                }
                zip.closeEntry()
            }
            if (cancelled()) throw InterruptedIOException()
            zip.store(END, MAGIC.toByteArray())
        }
    }

    companion object {
        fun from(book: Book, includeMusic: Boolean, sounds: Set<String>): PortableAlarms {
            var template: Int? = null
            var replaced = 0
            val alarms = book.alarms.filter { it.quickMinutes == 0 }.mapIndexed { i, alarm ->
                val row = alarm.copy(id = i + 1, at = 0)
                if (alarm.id == book.templateId) template = row.id
                when {
                    row.sound in sounds -> row.copy(startSecond = 0, durationMs = 0)
                    includeMusic && row.sound.isTrack() -> row
                    else -> {
                        replaced++
                        row.copy(sound = "default", soundName = "Системная", startSecond = 0, durationMs = 0)
                    }
                }
            }
            val data = Book(alarms = alarms, nextId = alarms.size + 1, templateId = template)
            return PortableAlarms(data, replaced).also { it.validate(sounds) }
        }

        // The target must be an isolated staging folder, never live app data.
        fun read(
            input: InputStream,
            staging: TrackFiles,
            sounds: Set<String>,
            cancelled: () -> Boolean = { false },
            inspect: (File) -> Int,
        ): PortableAlarms {
            ZipInputStream(input.buffered()).use { zip ->
                if (cancelled()) throw InterruptedIOException()
                val header = zip.header(MANIFEST).toString(Charsets.US_ASCII).split('\n', limit = 3)
                require(header.size == 3 && header.first() == MAGIC)
                if (cancelled()) throw InterruptedIOException()
                val book = BookCodec.decode(header[2], portable = true)
                val data = PortableAlarms(book, header[1].toInt())
                data.validate(sounds)
                val lengths = mutableMapOf<String, Int>()
                for (key in data.tracks.sorted()) {
                    if (cancelled()) throw InterruptedIOException()
                    val entry = requireNotNull(zip.nextEntry)
                    require(entry.name == fileName(key) && entry.method == ZipEntry.STORED && entry.size > 0L)
                    val stored = staging.store(zip, cancelled) { require(it.length() == entry.size) }
                    require(stored == key)
                    zip.closeEntry()
                    if (cancelled()) throw InterruptedIOException()
                    lengths[key] = inspect(staging.file(key)).also { require(it > 0) }
                }
                require(zip.header(END).contentEquals(MAGIC.toByteArray()) && zip.nextEntry == null)
                if (cancelled()) throw InterruptedIOException()
                val rows = book.alarms.map { row ->
                    val duration = lengths[row.sound] ?: return@map row
                    row.copy(
                        durationMs = duration,
                        startSecond = row.startSecond.coerceAtMost(maxStartSecond(duration)),
                    )
                }
                return data.copy(data = book.copy(alarms = rows))
            }
        }

        private fun fileName(key: String) = "audio/" + key.substringAfter(':')

        private fun storedEntry(name: String, length: Long, checksum: Long) = ZipEntry(name).apply {
            method = ZipEntry.STORED
            size = length
            compressedSize = length
            crc = checksum
        }

        private fun ZipOutputStream.store(name: String, bytes: ByteArray) {
            putNextEntry(storedEntry(name, bytes.size.toLong(), CRC32().apply { update(bytes) }.value))
            write(bytes)
            closeEntry()
        }

        private fun ZipInputStream.header(name: String): ByteArray {
            val entry = requireNotNull(nextEntry)
            require(entry.name == name && entry.method == ZipEntry.STORED && entry.size in 1..MAX_HEADER.toLong())
            val bytes = ByteArrayOutputStream()
            val block = ByteArray(4096)
            while (true) {
                val n = read(block)
                if (n < 0) break
                require(bytes.size() + n <= MAX_HEADER)
                bytes.write(block, 0, n)
            }
            closeEntry()
            return bytes.toByteArray()
        }
    }
}
