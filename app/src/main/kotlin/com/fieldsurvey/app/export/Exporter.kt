package com.fieldsurvey.app.export

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import com.fieldsurvey.app.data.CaptureStorage
import com.fieldsurvey.core.CaptureNaming
import com.fieldsurvey.core.CaptureRecord
import com.fieldsurvey.core.CsvExport
import com.fieldsurvey.core.GeoJsonExport
import com.fieldsurvey.core.GeoOptions
import com.fieldsurvey.core.KmlExport
import com.fieldsurvey.core.KmlOptions
import com.fieldsurvey.core.SurveyPhotoSource
import com.fieldsurvey.core.SurveyReport
import com.fieldsurvey.core.SurveyReportExtras
import com.fieldsurvey.core.SurveyReportOptions
import java.io.File
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

enum class ExportKind(val label: String, val mime: String, val extension: String) {
    ORIGINAL("Original JPEG", "image/jpeg", "jpg"),
    OVERLAY("Overlay JPEG", "image/jpeg", "jpg"),
    JSON("JSON record", "application/json", "json"),
    CSV("CSV", "text/csv", "csv"),
    KML("KML", "application/vnd.google-earth.kml+xml", "kml"),
    GEOJSON("GeoJSON", "application/geo+json", "geojson"),
    ZIP("ZIP bundle", "application/zip", "zip"),
    KMZ("Google Earth KMZ (photos in 3D)", "application/vnd.google-earth.kmz", "kmz"),
}

/**
 * Builds export payloads. Text formats come from the unit-tested :core exporters. The ZIP is streamed (never held in memory)
 * so large batches of full-resolution photos cannot exhaust the heap.
 */
/** Kept free after a share copy, so captures (which check free space themselves) keep working. */
private const val SHARE_RESERVE_BYTES = 500L * 1024 * 1024

class Exporter(
    private val context: Context, private val storage: CaptureStorage, private val jsonCompanion: () -> Boolean = { false },
    /** A photo's mine site summary from its feature (metric), for CSV, KML and GeoJSON; null when it has none. */
    private val siteOf: (CaptureRecord) -> String? = { null },
) {

    fun baseOf(r: CaptureRecord) = CaptureNaming.baseOf(r.originalFilename) ?: r.originalFilename.substringBeforeLast('.')

    fun fileFor(kind: ExportKind, r: CaptureRecord): File? = when (kind) {
        ExportKind.ORIGINAL -> storage.original(baseOf(r))
        ExportKind.OVERLAY -> storage.overlay(baseOf(r))
        ExportKind.JSON -> storage.sidecar(baseOf(r))
        else -> null
    }?.takeIf { it.exists() }

    /** Writes one photo file for export. Originals get the record embedded; the others are copied as they are. */
    private fun writeFile(kind: ExportKind, r: CaptureRecord, f: File, out: OutputStream) {
        if (kind == ExportKind.ORIGINAL) storage.writePortableJpeg(baseOf(r), out) else f.inputStream().use { it.copyTo(out) }
    }

    fun csv(records: List<CaptureRecord>): ByteArray = CsvExport.write(records, siteOf).toByteArray(Charsets.UTF_8)
    fun kml(records: List<CaptureRecord>, includeDirection: Boolean = true): ByteArray =
        KmlExport.build(records, KmlOptions(includeDirection = includeDirection, siteOf = siteOf)).toByteArray(Charsets.UTF_8)
    fun geojson(records: List<CaptureRecord>, includeDirection: Boolean = false): ByteArray =
        GeoJsonExport.build(records, GeoOptions(includeDirection = includeDirection, siteOf = siteOf)).toByteArray(Charsets.UTF_8)

    /** Bundle: originals with their records inside, separate .json sidecars if switched on, overlay copies (if any) and the three table/map formats. Entry names are our own safe filenames. */
    fun writeZip(records: List<CaptureRecord>, out: OutputStream, includeOverlays: Boolean) {
        ZipOutputStream(out.buffered()).use { zip ->
            fun addBytes(name: String, bytes: ByteArray) { zip.putNextEntry(ZipEntry(name)); zip.write(bytes); zip.closeEntry() }
            fun addFile(name: String, f: File) { zip.putNextEntry(ZipEntry(name)); f.inputStream().use { it.copyTo(zip) }; zip.closeEntry() }
            for (r in records) {
                fileFor(ExportKind.ORIGINAL, r)?.let { zip.putNextEntry(ZipEntry(it.name)); writeFile(ExportKind.ORIGINAL, r, it, zip); zip.closeEntry() }
                if (jsonCompanion()) fileFor(ExportKind.JSON, r)?.let { addFile(it.name, it) }
                if (includeOverlays) fileFor(ExportKind.OVERLAY, r)?.let { addFile(it.name, it) }
                r.user.voiceNoteFile?.let { storage.voice(baseOf(r)).takeIf { f -> f.exists() } }?.let { addFile(it.name, it) }
                File(storage.dir, "${baseOf(r)}_AI.json").takeIf { it.exists() }?.let { addFile(it.name, it) }
            }
            addBytes("captures.csv", csv(records))
            addBytes("captures.kml", kml(records))
            addBytes("captures.geojson", geojson(records))
        }
    }

    /**
     * Google Earth bundle: doc.kml with view cones and a PhotoOverlay per photo (seen from where it was taken), plus
     * 2048-px copies of the photos (originals would make Google Earth slow). The originals are not modified.
     */
    fun writeKmz(records: List<CaptureRecord>, out: OutputStream) {
        ZipOutputStream(out.buffered()).use { zip ->
            val kml = KmlExport.build(records, KmlOptions(photoHref = { "files/${it.originalFilename}" }, siteOf = siteOf)).toByteArray(Charsets.UTF_8)
            zip.putNextEntry(ZipEntry("doc.kml")); zip.write(kml); zip.closeEntry()
            for (r in records) {
                val f = storage.original(baseOf(r)).takeIf { it.exists() } ?: continue
                val bmp = com.fieldsurvey.app.ui.ImageLoading.decodeUpright(f, r.image.exifOrientation, 2048) ?: continue
                zip.putNextEntry(ZipEntry("files/${r.originalFilename}"))
                bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 85, zip); zip.closeEntry(); bmp.recycle()
            }
        }
    }

    fun suggestedName(kind: ExportKind, records: List<CaptureRecord>): String = when {
        records.size == 1 && kind in setOf(ExportKind.ORIGINAL, ExportKind.JSON) -> fileFor(kind, records[0])?.name ?: "capture.${kind.extension}"
        records.size == 1 && kind == ExportKind.OVERLAY -> CaptureNaming.files(baseOf(records[0])).overlay
        else -> "FieldSurvey_${java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss"))}.${kind.extension}"
    }

    /** Copies a file into cache/share and returns a content:// Uri for an ACTION_SEND intent. */
    private fun cacheShare(name: String, writer: (OutputStream) -> Unit): Uri {
        val dir = File(context.cacheDir, "share").apply { mkdirs() }
        val f = File(dir, name)
        f.outputStream().use(writer)
        return FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", f)
    }

    /** Share-sheet intent for one in-memory file (marker KML, test report ZIP). The copy lives in cache/share and is cleared on next launch. */
    fun shareBytesIntent(name: String, mime: String, bytes: ByteArray, chooserTitle: String): Intent {
        val uri = cacheShare(name) { it.write(bytes) }
        return Intent.createChooser(
            Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uri).setType(mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), chooserTitle,
        )
    }

    /**
     * Sharing copies the files into the cache first. On a nearly full phone a big share would fill storage part way and then
     * block new captures, so it is refused up front with a plain reason. Saving to a folder streams and needs no copy.
     */
    private fun checkShareSpace(kind: ExportKind, records: List<CaptureRecord>, includeOverlays: Boolean) {
        val need = when (kind) {
            ExportKind.ORIGINAL, ExportKind.OVERLAY, ExportKind.JSON -> records.sumOf { r -> fileFor(kind, r)?.length() ?: 0L }
            ExportKind.ZIP -> records.sumOf { r -> storage.original(baseOf(r)).length() + if (includeOverlays) storage.overlay(baseOf(r)).length() else 0L }
            else -> 0L
        }
        if (need == 0L) return
        val dir = File(context.cacheDir, "share").apply { mkdirs() }
        val free = dir.usableSpace
        if (need + SHARE_RESERVE_BYTES > free) {
            throw java.io.IOException("not enough free space to copy ${need / 1_000_000} MB for sharing (${free / 1_000_000} MB free). Use Save to folder instead, which needs no copy, or share fewer photos")
        }
    }

    fun clearShareCache() { File(context.cacheDir, "share").deleteRecursively() }

    fun shareIntent(kind: ExportKind, records: List<CaptureRecord>, includeOverlays: Boolean): Intent {
        checkShareSpace(kind, records, includeOverlays)
        val uris: List<Uri> = when (kind) {
            ExportKind.ORIGINAL, ExportKind.OVERLAY, ExportKind.JSON -> records.mapNotNull { r ->
                fileFor(kind, r)?.let { f -> cacheShare(f.name) { out -> writeFile(kind, r, f, out) } }
            }
            ExportKind.CSV -> listOf(cacheShare(suggestedName(kind, records)) { it.write(csv(records)) })
            ExportKind.KML -> listOf(cacheShare(suggestedName(kind, records)) { it.write(kml(records)) })
            ExportKind.GEOJSON -> listOf(cacheShare(suggestedName(kind, records)) { it.write(geojson(records)) })
            ExportKind.ZIP -> listOf(cacheShare(suggestedName(kind, records)) { writeZip(records, it, includeOverlays) })
            ExportKind.KMZ -> listOf(cacheShare(suggestedName(kind, records)) { writeKmz(records, it) })
        }
        require(uris.isNotEmpty()) { "Nothing to share: the selected files do not exist" }
        val intent = if (uris.size == 1) Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris[0])
        else Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
        return Intent.createChooser(
            intent.setType(if (uris.size == 1) kind.mime else "*/*").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Share ${kind.label}",
        )
    }

    private val pdfPhotos = SurveyPdfPhotos.from { r -> storage.original(baseOf(r)).takeIf { it.exists() } }

    /** Survey PDF into cache/share, as a share-sheet intent. A cancelled or failed report leaves no file behind. */
    fun surveyPdfShareIntent(records: List<CaptureRecord>, o: SurveyReportOptions, progress: (Int, Int) -> Boolean, extras: SurveyReportExtras = SurveyReportExtras()): Intent {
        val dir = File(context.cacheDir, "share").apply { mkdirs() }
        val f = File(dir, SurveyReport.fileName(records, o))
        try {
            f.outputStream().buffered().use { SurveyReport.write(it, records, o, pdfPhotos, extras, progress = progress) }
        } catch (e: Throwable) { f.delete(); throw e }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", f)
        return Intent.createChooser(
            Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uri).setType("application/pdf").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Share survey PDF",
        )
    }

    /** Survey PDF to a SAF document (from CreateDocument). Returns the page count. */
    fun writeSurveyPdf(uri: Uri, records: List<CaptureRecord>, o: SurveyReportOptions, progress: (Int, Int) -> Boolean, extras: SurveyReportExtras = SurveyReportExtras()): Int {
        val out = context.contentResolver.openOutputStream(uri, "wt") ?: throw java.io.IOException("Could not open the destination")
        return out.buffered().use { SurveyReport.write(it, records, o, pdfPhotos, extras, progress = progress) }
    }

    /** Writes a single payload to a SAF document Uri (from CreateDocument). */
    /** Writes arbitrary bytes to a SAF destination. */
    fun writeBytes(uri: Uri, bytes: ByteArray) {
        (context.contentResolver.openOutputStream(uri, "wt") ?: throw java.io.IOException("Could not open the destination")).use { it.write(bytes) }
    }

    fun writeToUri(uri: Uri, kind: ExportKind, records: List<CaptureRecord>, includeOverlays: Boolean) {
        val out = context.contentResolver.openOutputStream(uri, "wt") ?: throw java.io.IOException("Could not open the destination")
        out.use {
            when (kind) {
                ExportKind.ORIGINAL, ExportKind.OVERLAY, ExportKind.JSON ->
                    writeFile(kind, records.first(), fileFor(kind, records.first()) ?: throw java.io.IOException("File does not exist"), it)
                ExportKind.CSV -> it.write(csv(records))
                ExportKind.KML -> it.write(kml(records))
                ExportKind.GEOJSON -> it.write(geojson(records))
                ExportKind.ZIP -> writeZip(records, it, includeOverlays)
                ExportKind.KMZ -> writeKmz(records, it)
            }
        }
    }
}

/** Photos for the survey PDF: each original turned upright and shrunk to the layout's size, as a JPEG (keeps the PDF small). */
object SurveyPdfPhotos {
    fun from(fileOf: (CaptureRecord) -> File?): SurveyPhotoSource = object : SurveyPhotoSource {
        override fun uprightJpeg(record: CaptureRecord, maxPx: Int): ByteArray? {
            val f = fileOf(record) ?: return null
            val decoded = com.fieldsurvey.app.ui.ImageLoading.decodeUpright(f, record.image.exifOrientation, maxPx) ?: return null
            val k = maxPx.toDouble() / maxOf(decoded.width, decoded.height)
            val bmp = if (k < 1.0) android.graphics.Bitmap.createScaledBitmap(decoded, (decoded.width * k).toInt().coerceAtLeast(1), (decoded.height * k).toInt().coerceAtLeast(1), true)
                .also { if (it !== decoded) decoded.recycle() } else decoded
            return try {
                java.io.ByteArrayOutputStream().also { bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 82, it) }.toByteArray()
            } finally { bmp.recycle() }
        }
    }
}
