package com.fieldsurvey.app.data

import android.content.Context
import com.fieldsurvey.core.CaptureNaming
import com.fieldsurvey.core.EmbeddedRecord
import com.fieldsurvey.core.SidecarScan
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.LocalDateTime

/**
 * App-private capture folder. Layout per capture: `<base>.jpg` (original), `<base>.json` (measurement record),
 * optional `<base>_HUD.jpg` (rendered overlay copy). The JSON sidecar and JPEG are the source of truth; there is no database.
 *
 * Write order (crash safety): JPEG bytes -> `<base>.jpg.part` (fsync) -> EXIF written in place on the part file ->
 * sidecar -> `<base>.json.part` (fsync) -> rename JPEG, then rename JSON. A crash at any point leaves either `.part`
 * files (ignored, reported by diagnostics) or an image without sidecar (reported; never given invented measurements).
 */
class CaptureStorage(context: Context) {
    val dir: File = File(context.filesDir, "captures").apply { mkdirs() }
    private val reserved = HashSet<String>()

    fun fileNames(): Set<String> = dir.list()?.toSet() ?: emptySet()

    /** Reserves a unique base name (thread-safe; two captures in the same second get `_02`). */
    @Synchronized
    fun reserveBase(local: LocalDateTime): String {
        val taken = SidecarScan.analyze(fileNames()).allBases + reserved
        val base = CaptureNaming.baseName(local, taken)
        reserved += base
        return base
    }

    /** Base names already used on disk or held by a capture in progress. */
    @Synchronized
    fun takenBases(): Set<String> = SidecarScan.analyze(fileNames()).allBases + reserved

    /** Holds [base] for an import; false if something else has it. Released by [finalizeCapture] or [discardPartial]. */
    @Synchronized
    fun tryReserve(base: String): Boolean = base !in takenBases() && reserved.add(base)

    /**
     * The photo as it leaves the app: the original with its current record inside, so one file is enough.
     * A photo that has no sidecar is copied as it is; nothing is invented for it.
     */
    fun writePortableJpeg(base: String, out: OutputStream) {
        val record = sidecar(base).takeIf { it.exists() }?.readBytes()
        original(base).inputStream().buffered().use { input ->
            if (record == null) input.copyTo(out) else EmbeddedRecord.write(input, out, record)
        }
    }

    @Synchronized
    /** Holds a base that has a leftover part file (so it is "taken" on disk) for recovery; false if a save holds it. */
    @Synchronized fun tryReserveForRecovery(base: String): Boolean = reserved.add(base)

    @Synchronized fun release(base: String) { reserved -= base }

    /** Bases held by a save in progress (never recovered from under it). */
    @Synchronized fun inUse(): Set<String> = reserved.toSet()

    fun file(name: String) = File(dir, name)
    fun original(base: String) = file(CaptureNaming.files(base).original)
    fun overlay(base: String) = file(CaptureNaming.files(base).overlay)
    fun sidecar(base: String) = file(CaptureNaming.files(base).sidecar)
    fun jpegPart(base: String) = file(CaptureNaming.files(base).original + ".part")
    fun jsonPart(base: String) = file(CaptureNaming.files(base).sidecar + ".part")

    fun writeJpegPart(base: String, bytes: ByteArray) {
        FileOutputStream(jpegPart(base)).use { it.write(bytes); it.fd.sync() }
    }

    /** Writes the sidecar atomically (used for new captures and for later edits/recalibration). */
    fun writeSidecarAtomic(base: String, json: String) {
        val part = jsonPart(base)
        FileOutputStream(part).use { it.write(json.toByteArray(Charsets.UTF_8)); it.fd.sync() }
        Files.move(part.toPath(), sidecar(base).toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    fun aiResult(base: String): File = file("${base}_AI.json")

    /** AI annotation next to a photo: same fsync + atomic-rename pattern as the sidecar. Returns true if it replaced one. */
    fun writeAiAtomic(base: String, json: String): Boolean {
        val target = aiResult(base); val replaced = target.exists()
        val part = file("${base}_AI.json.part")
        FileOutputStream(part).use { it.write(json.toByteArray(Charsets.UTF_8)); it.fd.sync() }
        Files.move(part.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        return replaced
    }

    /** Final step of a new capture: sidecar first to `.part`, then both renames. */
    fun finalizeCapture(base: String, json: String) {
        val part = jsonPart(base)
        FileOutputStream(part).use { it.write(json.toByteArray(Charsets.UTF_8)); it.fd.sync() }
        Files.move(jpegPart(base).toPath(), original(base).toPath(), StandardCopyOption.ATOMIC_MOVE)
        Files.move(part.toPath(), sidecar(base).toPath(), StandardCopyOption.ATOMIC_MOVE)
        release(base)
    }

    fun discardPartial(base: String) {
        jpegPart(base).delete(); jsonPart(base).delete(); release(base)
    }

    fun overlayPart(base: String) = file(CaptureNaming.files(base).overlay + ".part")

    /** Atomically publishes a finished overlay copy (`<base>_HUD.jpg.part` -> `<base>_HUD.jpg`). */
    fun commitOverlay(base: String) {
        Files.move(overlayPart(base).toPath(), overlay(base).toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    fun deleteCapture(base: String) {
        val n = CaptureNaming.files(base)
        listOf(n.original, n.overlay, n.sidecar, n.original + ".part", n.sidecar + ".part", n.overlay + ".part", voiceName(base), voiceName(base) + ".part", "${base}_AI.json", "${base}_AI.json.part").forEach { file(it).delete() }
    }

    fun freeBytes(): Long = dir.usableSpace

    fun voiceName(base: String) = "${base}_VOICE.m4a"
    fun voice(base: String): File = file(voiceName(base))
    fun voicePart(base: String): File = file(voiceName(base) + ".part")
}
