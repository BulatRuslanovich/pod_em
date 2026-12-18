package dev.risemath

import dev.risemath.data.BookCodec
import dev.risemath.data.NoTrackSpace
import dev.risemath.data.PortableAlarms
import dev.risemath.data.TrackFiles
import dev.risemath.data.isPickedSound
import dev.risemath.domain.ALL_MISSIONS
import dev.risemath.domain.Alarm
import dev.risemath.domain.Book
import dev.risemath.domain.Deferred
import dev.risemath.domain.EVERY_DAY
import dev.risemath.domain.SKIP_DATE
import dev.risemath.domain.Session
import dev.risemath.domain.WakeCheck
import dev.risemath.domain.forDate
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InterruptedIOException
import java.nio.file.Files
import java.time.LocalDate
import java.util.Base64
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlin.random.Random

private fun portableZip(vararg contents: Pair<String, ByteArray>): ByteArray {
    val result = ByteArrayOutputStream()
    ZipOutputStream(result).use { zip ->
        for ((name, bytes) in contents) {
            zip.putNextEntry(
                ZipEntry(name).apply {
                    size = bytes.size.toLong()
                    crc = CRC32().apply { update(bytes) }.value
                    method = ZipEntry.STORED
                },
            )
            zip.write(bytes)
            zip.closeEntry()
        }
    }
    return result.toByteArray()
}

fun checkArchive() {
    val root = Files.createTempDirectory("rise-archive-check").toFile()
    try {
        val sounds = setOf("default", "shore", "piano")
        val source = TrackFiles(File(root, "songs"))
        val live = TrackFiles(File(root, "live"))
        val stage = TrackFiles(File(root, "staging"))
        val audio = Random(378).nextBytes(257_916)
        val song = source.store(audio.inputStream()) { }
        check(source.checksum(song) == CRC32().apply { update(audio) }.value)
        check(runCatching { source.checksum(song) { true } }.exceptionOrNull() is InterruptedIOException)
        check(runCatching { live.checksum(song) }.isFailure)
        val day = LocalDate.of(2028, 2, 29)
        val first = Alarm(
            12,
            432,
            EVERY_DAY,
            1900000000000L,
            "Подъём ☀",
            song,
            "Музыка",
            85,
            30,
            true,
            ALL_MISSIONS,
            2,
            8,
            5,
            10,
            25,
            82_000,
            resumeOn = day.minusDays(2),
            mathCheck = true,
            exceptions = mapOf(day to 456, day.plusDays(2) to SKIP_DATE),
        )
        val second = first.forDate(day).copy(id = 15, startSecond = 37, title = "В поезд")
        val builtin = Alarm(20, sound = "shore", soundName = "Берег")
        val legacy = Alarm(25, sound = "content://documents/private", soundName = "Private")
        val probe = first.trialInOneMinute(26)
        val data = Book(
            listOf(first, second, builtin, legacy, probe),
            sessions = listOf(Session(first)),
            checks = listOf(WakeCheck(first, 1900000000000L)),
            deferred = listOf(Deferred(second, 1900000000001L)),
            nextId = 27,
            templateId = 15,
        )

        fun save(copy: PortableAlarms, stop: () -> Boolean = { false }): ByteArray {
            val output = ByteArrayOutputStream()
            copy.write(output, source, stop)
            return output.toByteArray()
        }

        fun read(
            bytes: ByteArray,
            folder: TrackFiles = stage,
            stop: () -> Boolean = { false },
            inspect: (File) -> Int = { 82_000 },
        ) =
            PortableAlarms.read(bytes.inputStream(), folder, sounds, stop, inspect)

        val full = PortableAlarms.from(data, true, sounds)
        val rows = full.data.alarms
        check(rows.size == 4 && rows.all { !it.enabled && it.quickMinutes == 0 })
        check(full.data.sessions.isEmpty() && full.data.checks.isEmpty() && full.data.deferred.isEmpty())
        check(full.data.templateId == 2 && full.data.nextId == 5 && full.tracks == setOf(song))
        check(rows[0] == first.copy(id = 1, at = 0L))
        check(rows[1] == second.copy(id = 2, at = 0L))
        check(rows[2].sound == "shore" && rows[3].sound == "default" && full.substituted == 1)
        val bytes = save(full)
        val files = mutableMapOf<String, ByteArray>()
        ZipInputStream(bytes.inputStream()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                files[entry.name] = zip.readBytes()
            }
        }
        val name = "audio/" + song.substringAfter(':')
        check(files.keys == setOf("risemath.txt", name, "complete"))
        check(files.getValue(name).contentEquals(audio))
        var verified = 0
        val restored = read(bytes) {
            check(it.readBytes().contentEquals(audio))
            verified++
            82_000
        }
        check(verified == 1 && restored == full)
        check(!live.file(song).exists())
        live.installVerified(song, stage)
        check(live.file(song).readBytes().contentEquals(audio))
        check(restored.merge(Book()) == full.data)
        val previous = Book(
            listOf(first),
            data.sessions,
            data.checks,
            data.deferred,
            nextId = 42,
            templateId = first.id,
        )
        val merged = restored.merge(previous)
        check(merged.alarms.size == 4 && merged.alarms.first() == first)
        check(merged.alarms.drop(1).map { it.id } == listOf(42, 43, 44))
        check(merged.alarms.drop(1).none { it.enabled })
        check(merged.nextRing == previous.nextRing && merged.templateId == previous.templateId)
        check(merged.sessions == previous.sessions && merged.checks == previous.checks && merged.deferred == previous.deferred)
        check(restored.merge(merged) == merged)
        val smaller = read(bytes) { 10_000 }
        check(smaller.data.alarms.take(2).all { it.startSecond == 8 && it.durationMs == 10_000 })
        val plain = PortableAlarms.from(data, false, sounds)
        check(plain.tracks.isEmpty() && plain.substituted == 3 && read(save(plain)) == plain)
        check(plain.data.alarms.none { it.sound.isPickedSound() || it.soundName == "Private" })
        check(plain.data.alarms.take(2).all { it.startSecond == 0 && it.durationMs == 0 && it.sound == "default" })
        check(save(plain).size < 4096)

        fun rejected(input: ByteArray) = check(runCatching { read(input) }.isFailure)

        rejected(byteArrayOf(1, 2, 3))
        rejected(bytes.copyOf(bytes.size / 2))
        rejected(bytes.copyOf().apply { this[size/2] = (this[size/2].toInt() xor 1).toByte() })
        val meta = "risemath.txt" to files.getValue("risemath.txt")
        val end = "complete" to files.getValue("complete")
        rejected(portableZip(meta, end))
        var damagedReachedDecoder = false
        val damaged = portableZip(meta, name to audio.reversedArray(), end)
        check(
            runCatching { read(damaged) {
                damagedReachedDecoder = true
                1000
            } }.isFailure,
        )
        check(!damagedReachedDecoder)
        rejected(portableZip(meta, "../escape" to audio, end))
        rejected(portableZip(meta, name to audio))
        rejected(portableZip(meta, name to audio, end, "extra" to byteArrayOf(0)))
        check(!File(root, "escape").exists())
        fun badEncoded(encoded: String) = rejected(
            portableZip(
                "risemath.txt" to "RiseMath/1\n0\n$encoded".toByteArray(),
                end,
            ),
        )

        fun invalid(a: Alarm) = badEncoded(BookCodec.encode(Book(listOf(a), nextId = 2)))

        invalid(Alarm(1, at = 1))
        invalid(Alarm(1, count = 0))
        invalid(Alarm(1, missions = 128))
        invalid(Alarm(1, volume = 0))
        invalid(Alarm(1, mathCheck = true))
        invalid(Alarm(1, minute = 1440))
        invalid(Alarm(1, sound = "file:///private"))
        invalid(Alarm(1, sound = "content://external/music"))
        invalid(Alarm(1, date = LocalDate.MAX))
        invalid(Alarm(1, days = 1, exceptions = mapOf(day to 400)))
        badEncoded(BookCodec.encode(plain.data.copy(sessions = data.sessions)))
        badEncoded(BookCodec.encode(plain.data.copy(checks = data.checks)))
        badEncoded(BookCodec.encode(plain.data.copy(deferred = data.deferred)))
        val huge = Base64.getDecoder().decode(BookCodec.encode(plain.data))
        huge[12] = 127
        badEncoded(Base64.getEncoder().encodeToString(huge))
        check(runCatching { read(bytes) { 0 } }.isFailure)
        val fullDisk = TrackFiles(File(root, "no-room")) { 8192 }
        check(runCatching { read(bytes, fullDisk) }.exceptionOrNull() is NoTrackSpace)
        var calls = 0
        check(runCatching { read(bytes, stop = { ++calls == 6 }) }.exceptionOrNull() is InterruptedIOException)
        check(runCatching { read(bytes, stop = { true }) }.exceptionOrNull() is InterruptedIOException)
        check(runCatching { save(full) { true } }.isFailure)
        source.file(song).writeBytes(byteArrayOf(1, 2, 3))
        check(runCatching { source.checksum(song) }.isFailure)
        check(runCatching { save(full) }.isFailure)
        check(live.file(song).readBytes().contentEquals(audio))
    } finally {
        root.deleteRecursively()
    }
}
