package com.fieldsurvey.app.data

import android.graphics.BitmapFactory
import androidx.exifinterface.media.ExifInterface
import com.fieldsurvey.app.BuildConfig
import com.fieldsurvey.core.AppInfo
import com.fieldsurvey.core.CaptureJson
import com.fieldsurvey.core.CaptureNaming
import com.fieldsurvey.core.LocationFix
import com.fieldsurvey.core.LocationPolicy
import com.fieldsurvey.core.PhotoRescue
import java.io.File
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Brings back photos that are on storage but missing from the gallery: a `<base>.jpg.part` left by a crash or a failed save
 * step, and a `<base>.jpg` with no record next to it. A complete record left half way (`<base>.json.part`) is used when it
 * reads; otherwise each gets a minimal record from the file itself (time from its name, size, and GPS from its EXIF when
 * present), tagged "recovered". Nothing is invented: direction, tilt and roll stay unavailable.
 */
class PhotoRecovery(private val storage: CaptureStorage, private val repository: CaptureRepository) {
    private val app = AppInfo(BuildConfig.APP_NAME, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE)

    private fun parts(): List<String> {
        val names = storage.fileNames()
        val now = System.currentTimeMillis()
        val done = com.fieldsurvey.core.SidecarScan.analyze(names).allBases
        return PhotoRescue.recoverableParts(names, storage.inUse(), { now - storage.file(it).lastModified() })
            .filter { it !in done }
    }

    private fun orphans(): List<String> = com.fieldsurvey.core.SidecarScan.analyze(storage.fileNames()).imagesWithoutSidecar
        .filter { it !in storage.inUse() && storage.original(it).isFile }

    /** How many photos [recoverAll] would bring back. */
    suspend fun count(): Int = withContext(Dispatchers.IO) { parts().size + orphans().size }

    /** @return (recovered, failed messages) */
    suspend fun recoverAll(): Pair<Int, List<String>> = withContext(Dispatchers.IO) {
        var n = 0; val failed = ArrayList<String>()
        for (base in parts()) {
            if (!storage.tryReserveForRecovery(base)) continue
            try {
                val json = halfWrittenRecord(base) ?: CaptureJson.encode(minimal(base, storage.jpegPart(base)))
                storage.finalizeCapture(base, json)
                n++
            } catch (e: Exception) {
                storage.release(base); failed += "$base: ${e.message ?: e.javaClass.simpleName}"
            }
        }
        for (base in orphans()) {
            try {
                storage.writeSidecarAtomic(base, CaptureJson.encode(minimal(base, storage.original(base))))
                n++
            } catch (e: Exception) { failed += "$base: ${e.message ?: e.javaClass.simpleName}" }
        }
        if (n > 0) { DiagnosticLog.add("Recovered $n photo(s)"); repository.refresh() }
        n to failed
    }

    /** The full record, if the save got as far as writing it before stopping. */
    private fun halfWrittenRecord(base: String): String? = runCatching {
        val text = storage.jsonPart(base).takeIf { it.isFile }?.readText(Charsets.UTF_8) ?: return null
        val r = CaptureJson.decode(text)
        text.takeIf { r.originalFilename == CaptureNaming.files(base).original }
    }.getOrNull()

    private fun minimal(base: String, f: File): com.fieldsurvey.core.CaptureRecord {
        val zone = ZoneId.systemDefault()
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }.also { BitmapFactory.decodeFile(f.path, it) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw java.io.IOException("the picture cannot be read (cut off?)")
        val exif = runCatching { ExifInterface(f.path) }.getOrNull()
        val orientation = exif?.getAttributeInt(ExifInterface.TAG_ORIENTATION, 1)?.takeIf { it in 1..8 } ?: 1
        val instant = PhotoRescue.timeOf(base, zone) ?: Instant.ofEpochMilli(f.lastModified())
        val latLon = exif?.latLong
        val location = if (latLon != null) {
            // the position the app wrote into the photo's EXIF when it was taken; its accuracy was not kept there
            val fix = LocationFix(latLon[0], latLon[1], null, null, null, "photo EXIF", 0L, instant.toEpochMilli())
            LocationPolicy.assess(fix, 0L)
        } else LocationPolicy.assess(null, 0L)
        return PhotoRescue.record(app, CaptureNaming.files(base).original, instant, zone, bounds.outWidth, bounds.outHeight, orientation, f.length(),
            "found later without its record", location)
    }
}
