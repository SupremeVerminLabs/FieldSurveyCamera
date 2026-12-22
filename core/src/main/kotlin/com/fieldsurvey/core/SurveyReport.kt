package com.fieldsurvey.core

import java.io.OutputStream
import java.time.ZoneOffset
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

enum class PdfPageSize(val widthPt: Double, val heightPt: Double, val label: String) {
    LETTER(612.0, 792.0, "Letter"), A4(595.28, 841.89, "A4"),
}

/** How many photos go on a page, and how large each photo is drawn (longest side, pixels) to keep the file small. */
enum class SurveyLayout(val perPage: Int, val photoMaxPx: Int, val label: String) {
    FULL(1, 1600, "One photo per page, full details"),
    COMPACT(2, 1200, "Two photos per page"),
    CONTACT(6, 700, "Six photos per page (contact sheet)"),
}

data class SurveyReportOptions(
    val title: String = "Site photo survey",
    val project: String? = null,
    val jobNumber: String? = null,
    val surveyor: String? = null,
    val organization: String? = null,
    val siteNote: String? = null,
    val coordMode: CoordMode = CoordMode.DECIMAL,
    val units: UnitSystem = UnitSystem.METRIC,
    val gradeMode: GradeMode = GradeMode.DEGREES,
    val northReference: NorthReference = NorthReference.TRUE,
    val pageSize: PdfPageSize = PdfPageSize.LETTER,
    val layout: SurveyLayout = SurveyLayout.FULL,
    /** Front matter for reports of more than one photo: title page, then the sections below, then the photo register. */
    val includeCover: Boolean = true,
    /** Blank "Prepared / Checked / Approved" lines for signing on paper: in the title page's document control box, or on a lone photo's sheet. */
    val includeSignOff: Boolean = true,
    /** A full-page site plan of every photo on a map (with the cover). */
    val includeSiteMap: Boolean = true,
    /** A page of charts and data-quality figures drawn from the photos' records (with the cover). */
    val includeDataCharts: Boolean = true,
    /** A closing page on how the values were measured and what they can and cannot support (with the cover). */
    val includeMethods: Boolean = true,
    /** When the report was made, already formatted in the user's time zone, e.g. "2026-12-11 09:30". */
    val generatedLocal: String = "",
    /** e.g. "Field Survey Camera 1.4.0". */
    val appLabel: String = "Field Survey Camera",
    /** Mine site lines for a feature id (opening, direction, size, hazards, access), shown under the photo's feature name. */
    val siteLines: (String) -> List<String> = { emptyList() },
)

/** Supplies each photo as an upright JPEG no larger than [maxPx] on its longest side; null when the file is missing. */
fun interface SurveyPhotoSource {
    fun uprightJpeg(record: CaptureRecord, maxPx: Int): ByteArray?
}

class SurveyReportCancelled : RuntimeException("Survey PDF cancelled")

/**
 * An engineering-style photo survey as a PDF. For several photos: a title page (job details, location map, key figures,
 * contents, document control), a site plan, a page of survey data charts, a photo register, one sheet per photo (or 2 or 6 to a
 * page), and a methods page. Everything shown comes from the photos' own records or from the map and elevation data on the
 * phone; computed results are labelled ESTIMATED with their uncertainty, and nothing missing is filled in.
 */
object SurveyReport {
    private const val M = 36.0                 // page margin
    private const val HEADER_H = 44.0
    private const val FOOTER_H = 28.0
    private const val INK = 0x1A1A1A
    private const val GREY = 0x555555
    private const val MUTED = 0x8A9099
    private const val RULE = 0xB8BEC6
    private const val LIGHT = 0xE9EDF2
    private const val PHOTO_BG = 0xF2F2F2
    private const val PAPER = 0xF3F1EA
    private const val ACCENT = 0x1F3A5F
    private const val CONE = 0xF6C776
    private const val CONE_EDGE = 0xC98A1C
    private const val WARN = 0xB03A2E
    private const val PHOTO_DOT = 0x1F3A5F
    private const val TRACK = SurveyCharts.SERIES_3
    private const val TARGET = 0xD03030

    /** Pages in order: front matter (title, site plan, data), the photo register, photo sheets, then the methods page. */
    data class Plan(
        val frontPages: Int, val indexPages: Int, val photoPages: Int, val backPages: Int = 0,
        val siteMap: Boolean = false, val dataPage: Boolean = false,
    ) {
        val total: Int get() = frontPages + indexPages + photoPages + backPages
    }

    /** Report order: oldest first (photo numbers follow time within a project). */
    fun order(records: List<CaptureRecord>): List<CaptureRecord> =
        records.sortedWith(compareBy<CaptureRecord>({ it.time.epochMs }, { it.originalFilename }))

    private fun indexRowsPerPage(o: SurveyReportOptions): Int = floor((bodyBottom(o) - bodyTop() - 52.0) / 13.0).toInt()

    fun plan(records: List<CaptureRecord>, o: SurveyReportOptions): Plan {
        val count = records.size
        val front = o.includeCover && count > 1
        val siteMap = front && o.includeSiteMap && records.any { latLon(it) != null }
        val data = front && o.includeDataCharts
        val index = if (front) ceil(count / indexRowsPerPage(o).toDouble()).toInt() else 0
        return Plan(
            (if (front) 1 else 0) + (if (siteMap) 1 else 0) + (if (data) 1 else 0), index,
            ceil(count / o.layout.perPage.toDouble()).toInt(), if (front && o.includeMethods) 1 else 0, siteMap, data,
        )
    }

    /** A file name like "Survey_Bottle-Hill_2026-12-06.pdf". */
    fun fileName(records: List<CaptureRecord>, o: SurveyReportOptions): String {
        val first = order(records).firstOrNull()
        val date = first?.time?.localIso?.take(10)?.takeIf { it.length == 10 } ?: "photos"
        val name = (o.project ?: first?.user?.project)?.trim().orEmpty()
            .replace(Regex("[^A-Za-z0-9._-]+"), "-").trim('-').take(40)
        val one = if (records.size == 1) first?.let { PhotoNumbers.label(it) }?.let { "_$it" } ?: "" else ""
        return "Survey" + (if (name.isEmpty()) "" else "_$name") + one + "_$date.pdf"
    }

    /** Everything a page needs besides its own records. */
    private class Ctx(val pdf: PdfWriter, val o: SurveyReportOptions, val all: List<CaptureRecord>, val extras: SurveyReportExtras, val plan: Plan) {
        var sheet = 0
        val basemapSources = LinkedHashSet<String>()
        fun next() = ++sheet
        val total get() = plan.total
    }

    /**
     * Writes the report to [out] (not closed). [progress] is called after each photo with (done, total); return false to cancel,
     * which throws [SurveyReportCancelled]. Returns the number of pages.
     */
    fun write(
        out: OutputStream, records0: List<CaptureRecord>, o: SurveyReportOptions, photos: SurveyPhotoSource,
        extras: SurveyReportExtras = SurveyReportExtras(),
        progress: (Int, Int) -> Boolean = { _, _ -> true },
    ): Int {
        require(records0.isNotEmpty()) { "no photos" }
        val records = order(records0)
        val plan = plan(records, o)
        val c = Ctx(PdfWriter(out), o, records, extras, plan)
        if (plan.frontPages > 0) {
            cover(c)
            if (plan.siteMap) sitePlan(c)
            if (plan.dataPage) dataPage(c)
            val per = indexRowsPerPage(o)
            records.chunked(per).forEachIndexed { i, chunk -> index(c, chunk, i * per) }
        }
        var done = 0
        for (group in records.chunked(o.layout.perPage)) {
            val imgs = group.map { r ->
                val img = photos.uprightJpeg(r, o.layout.photoMaxPx)?.let { b -> runCatching { c.pdf.addJpeg(b) }.getOrNull() }
                done++
                if (!progress(done, records.size)) throw SurveyReportCancelled()
                img
            }
            when (o.layout) {
                SurveyLayout.FULL -> fullSheet(c, group[0], imgs[0], signOff = o.includeSignOff && plan.frontPages == 0)
                SurveyLayout.COMPACT -> compactSheet(c, group, imgs)
                SurveyLayout.CONTACT -> contactSheet(c, group, imgs)
            }
        }
        if (plan.backPages > 0) methods(c)
        c.pdf.finish(title = reportTitle(records, o), author = o.surveyor?.takeIf { it.isNotBlank() }, creator = o.appLabel)
        return c.pdf.pageCount
    }

    private fun reportTitle(records: List<CaptureRecord>, o: SurveyReportOptions) =
        if (records.size == 1) "${o.title}: ${PhotoNumbers.displayName(records[0])}" else o.title

    // ---------------------------------------------------------------- page frame

    private fun bodyTop() = M + HEADER_H + 10.0
    private fun bodyBottom(o: SurveyReportOptions) = o.pageSize.heightPt - M - FOOTER_H - 8.0
    private fun contentWidth(o: SurveyReportOptions) = o.pageSize.widthPt - 2 * M

    private fun pick(option: String?, photo: String?) = option?.takeIf { it.isNotBlank() } ?: photo?.takeIf { it.isNotBlank() }
    private fun projectOf(o: SurveyReportOptions, r: CaptureRecord?) = pick(o.project, r?.user?.project)
    private fun jobOf(o: SurveyReportOptions, r: CaptureRecord?) = pick(o.jobNumber, r?.user?.jobNumber)
    private fun surveyorOf(o: SurveyReportOptions, r: CaptureRecord?) = pick(o.surveyor, r?.user?.surveyor)
    private fun orgOf(o: SurveyReportOptions, r: CaptureRecord?) = pick(o.organization, r?.user?.organization)

    private fun jobLine(o: SurveyReportOptions, r: CaptureRecord?): String =
        listOfNotNull(orgOf(o, r), projectOf(o, r)?.let { "Project $it" }, jobOf(o, r)?.let { "Job $it" }).joinToString("   ·   ")

    private fun beginPage(c: Ctx, title: String, sub: String, big: String, small: String): PdfPage {
        val p = c.pdf.beginPage(c.o.pageSize.widthPt, c.o.pageSize.heightPt)
        header(p, c.o, title, sub, big, small)
        return p
    }

    private fun header(p: PdfPage, o: SurveyReportOptions, title: String, sub: String, big: String, small: String) {
        val w = contentWidth(o)
        p.fill(ACCENT); p.rect(M, M, w, 3.5, fill = true, stroke = false)
        val bigW = if (big.isEmpty()) 0.0 else PdfText.width(big, 17.0, true) + 12
        val smallW = PdfText.width(small, 7.5)
        val leftW = w - max(bigW, smallW + 12)
        p.fill(ACCENT); fitText(p, M, M + 21, title, 14.0, leftW, bold = true)
        p.fill(GREY); fitText(p, M, M + 34, sub, 8.0, leftW)
        p.fill(INK); if (big.isNotEmpty()) p.textRight(M + w, M + 22, big, 17.0, bold = true)
        p.fill(GREY); p.textRight(M + w, M + 35, small, 7.5)
        p.stroke(ACCENT); p.lineWidth(0.8); p.line(M, M + HEADER_H, M + w, M + HEADER_H)
    }

    /** A title block across the foot of every page, like a drawing sheet: organisation, project, job, surveyor, date, sheet. */
    private fun footer(p: PdfPage, c: Ctx, sheet: Int, extra: String? = null, r: CaptureRecord? = c.all.firstOrNull()) {
        val o = c.o; val w = contentWidth(o)
        val y = o.pageSize.heightPt - M - FOOTER_H
        val cells = listOf(
            "ORGANISATION" to (orgOf(o, r) ?: Units.NONE), "PROJECT" to (projectOf(o, r) ?: Units.NONE),
            "JOB No." to (jobOf(o, r) ?: Units.NONE), "SURVEYOR" to (surveyorOf(o, r) ?: Units.NONE),
            "REPORT DATE" to (o.generatedLocal.take(10).ifBlank { Units.NONE }), "SHEET" to "$sheet of ${c.total}",
        )
        val weights = listOf(0.22, 0.25, 0.13, 0.16, 0.12, 0.12)
        p.stroke(INK); p.lineWidth(0.75); p.rect(M, y, w, FOOTER_H)
        var x = M
        cells.forEachIndexed { i, (label, value) ->
            val cw = w * weights[i]
            if (i > 0) { p.stroke(INK); p.lineWidth(0.5); p.line(x, y, x, y + FOOTER_H) }
            p.fill(MUTED); p.text(x + 4, y + 8.5, label, 5.4, bold = true)
            p.fill(INK); fitText(p, x + 4, y + 21, value, 8.0, cw - 8, bold = i == cells.lastIndex)
            x += cw
        }
        val left = listOfNotNull(o.appLabel, o.generatedLocal.takeIf { it.isNotBlank() }?.let { "generated $it" }, extra).joinToString("   ·   ")
        p.fill(MUTED); fitText(p, M, y + FOOTER_H + 9, left, 6.2, w)
    }

    /** Text that shrinks (down to 6 pt) and then shortens to fit [maxW]. */
    private fun fitText(p: PdfPage, x: Double, y: Double, s: String, size: Double, maxW: Double, bold: Boolean = false) {
        var sz = size
        while (sz > 6.0 && PdfText.width(s, sz, bold) > maxW) sz -= 0.5
        p.text(x, y, PdfText.fit(s, sz, maxW, bold), sz, bold)
    }

    private fun boxTitle(p: PdfPage, x: Double, y: Double, w: Double, label: String) {
        p.fill(LIGHT); p.stroke(INK); p.lineWidth(0.75); p.rect(x, y, w, 13.0, fill = true, stroke = true)
        p.fill(INK); p.text(x + 4, y + 9.5, label, 7.5, bold = true)
    }

    /** A section heading: bold caps with a rule under it. Returns the y below. */
    private fun heading(p: PdfPage, x: Double, y: Double, w: Double, label: String): Double {
        p.fill(ACCENT); p.text(x, y + 9, label.uppercase(), 8.0, bold = true)
        p.stroke(ACCENT); p.lineWidth(0.6); p.line(x, y + 12.5, x + w, y + 12.5)
        return y + 20
    }

    private fun photo(p: PdfPage, img: PdfImage?, x: Double, y: Double, w: Double, h: Double) {
        p.fill(PHOTO_BG); p.stroke(INK); p.lineWidth(0.75); p.rect(x, y, w, h, fill = true, stroke = true)
        if (img == null) {
            p.fill(GREY); p.textCenter(x + w / 2, y + h / 2, "Photo file not available", 9.0)
            return
        }
        val pad = 3.0
        val s = min((w - 2 * pad) / img.widthPx, (h - 2 * pad) / img.heightPx)
        val dw = img.widthPx * s; val dh = img.heightPx * s
        p.image(img, x + (w - dw) / 2, y + (h - dh) / 2, dw, dh)
    }

    /** One "LABEL value" row; returns the next baseline. */
    private fun row(p: PdfPage, x: Double, y: Double, w: Double, label: String, value: String, labelW: Double = 52.0, size: Double = 8.0, warn: Boolean = false): Double {
        p.fill(GREY); p.text(x, y, label, 6.8, bold = true)
        p.fill(if (warn) WARN else INK); fitText(p, x + labelW, y, value, size, w - labelW)
        return y + size + 2.6
    }

    // ---------------------------------------------------------------- values from a record

    private fun localTime(r: CaptureRecord): String {
        val t = r.time.localIso
        return if (t.length >= 19) "${t.substring(0, 10)} ${t.substring(11, 19)}" else t
    }

    private fun flag(validity: String) = when (validity) { "STALE" -> " (stale)"; "ESTIMATED" -> " (est.)"; else -> "" }

    /** The bearing to show and which north it is from; true north falls back to magnetic. */
    fun bearing(r: CaptureRecord, ref: NorthReference): Pair<Double, String>? {
        val o = r.orientation
        return when (ref) {
            NorthReference.TRUE -> o.trueBearingCorrectedDeg?.let { it to "true N" } ?: o.magneticBearingCorrectedDeg?.let { it to "magnetic N" }
            NorthReference.MAGNETIC -> o.magneticBearingCorrectedDeg?.let { it to "magnetic N" }
        }
    }

    /** Map direction of view: always from true north (the map's up), or null when only magnetic is known. */
    private fun mapBearing(r: CaptureRecord): Double? = r.orientation.trueBearingCorrectedDeg

    private fun bearingText(r: CaptureRecord, o: SurveyReportOptions): String =
        bearing(r, o.northReference)?.let { (b, n) -> Units.formatBearing(b) + " " + Angles.cardinal16(b) + " ($n)" + flag(r.validity.bearing) } ?: Units.NONE

    fun position(r: CaptureRecord, mode: CoordMode): String? {
        val lat = r.location.latitude ?: return null; val lon = r.location.longitude ?: return null
        return CoordFormat.format(mode, lat, lon)
    }

    private fun latLon(r: CaptureRecord): Pair<Double, Double>? {
        val lat = r.location.latitude ?: return null; val lon = r.location.longitude ?: return null
        return lat to lon
    }

    private fun modeLabel(m: CoordMode) = when (m) {
        CoordMode.DECIMAL -> "Lat, lon"; CoordMode.DMS -> "D M S"; CoordMode.DDM -> "D M.m"
        CoordMode.UTM -> "UTM"; CoordMode.MGRS -> "MGRS"; CoordMode.MAIDENHEAD -> "Grid locator"
    }

    private fun altitude(r: CaptureRecord, u: UnitSystem): String {
        val l = r.location
        return when {
            l.altitudeMslM != null -> Units.formatLength(l.altitudeMslM, u) + " MSL" + (l.altitudeMslAccuracyM?.let { " ±" + Units.formatLength(it, u) } ?: "")
            l.altitudeM != null -> Units.formatLength(l.altitudeM, u) + " (ellipsoid)"
            else -> Units.NONE
        }
    }

    private fun accuracy(r: CaptureRecord, u: UnitSystem) = r.location.horizontalAccuracyM?.let { "±" + Units.lengthLabel(it, u) } ?: Units.NONE

    private fun fixText(r: CaptureRecord): String {
        val l = r.location
        val src = l.provider?.uppercase() ?: Units.NONE
        val age = l.fixAgeMs?.let { AgeFormat.short(it) + " old" }
        return if (l.isLastKnown) "LAST KNOWN, ${age ?: "age unknown"}" else listOfNotNull(src, age).joinToString(", ")
    }

    private fun exposure(r: CaptureRecord): String {
        val c = r.camera
        val t = c.exposureTimeS?.let { if (it >= 0.5) String.format(Locale.ROOT, "%.1f s", it) else "1/" + Math.round(1.0 / it) + " s" }
        return listOfNotNull(t, c.fNumber?.let { String.format(Locale.ROOT, "f/%.1f", it) }, c.iso?.let { "ISO $it" }).joinToString("  ").ifEmpty { Units.NONE }
    }

    private fun len(m: Double, u: UnitSystem) = Units.lengthLabel(m, u)

    /** Ground height under the photo from the phone's elevation data, with where it came from; null when no data covers it. */
    private fun ground(r: CaptureRecord, e: SurveyReportExtras): ElevationSample? {
        val (lat, lon) = latLon(r) ?: return null
        return e.terrain?.let { t -> runCatching { t.sample(lat, lon) }.getOrNull() }
    }

    /** Computed results, each marked ESTIMATED, plus anything that weakens the record. */
    fun resultLines(r: CaptureRecord, o: SurveyReportOptions): List<Pair<String, Boolean>> {
        val u = o.units
        val out = ArrayList<Pair<String, Boolean>>()
        r.target?.let { t ->
            out += "Target ESTIMATED (${t.method.name.lowercase().replace('_', ' ')}): ${CoordFormat.format(o.coordMode, t.latitude, t.longitude)} " +
                "±${len(t.uncertaintyM, u)}, ${len(t.horizontalRangeM, u)} away" + (t.altitudeMslM?.let { ", ${Units.formatLength(it, u)} MSL" } ?: "") to false
        }
        r.points.forEachIndexed { i, t ->
            out += "Point ${t.label ?: (i + 1).toString()} ESTIMATED: ${CoordFormat.format(o.coordMode, t.latitude, t.longitude)} ±${len(t.uncertaintyM, u)}, ${len(t.horizontalRangeM, u)} away" to false
        }
        r.heights.forEach { h ->
            out += "Height${h.label?.let { " of $it" } ?: ""} ESTIMATED: ${len(h.heightM, u)} ±${len(h.sigmaM, u)} at ${len(h.horizontalDistanceM, u)}" to false
        }
        r.twoSpotHeights.forEach { h ->
            val g = h.aboveGroundM?.let { "${len(it, u)} above ground" + (h.aboveGroundSigmaM?.let { s -> " ±${len(s, u)}" } ?: "") }
                ?: "${len(h.aboveEyeM, u)} above eye ±${len(h.aboveEyeSigmaM, u)}"
            out += "Height${h.label?.let { " of $it" } ?: ""} ESTIMATED from two spots: $g" + (if (h.rough) " (rough)" else "") to false
        }
        r.repeat?.let { x ->
            val parts = listOfNotNull(x.bearingDeltaDeg?.let { String.format(Locale.ROOT, "bearing %+.1f°", it) },
                x.elevationDeltaDeg?.let { String.format(Locale.ROOT, "elevation %+.1f°", it) },
                x.horizontalOffsetM?.let { "stood ${len(it, u)} away" })
            out += "Repeat of ${x.referenceFilename}: " + parts.joinToString(", ").ifEmpty { "no differences recorded" } to false
        }
        if (r.location.isMock == true) out += "Location came from a mock (simulated) source" to true
        if (r.location.isLastKnown) out += "Location is the phone's last known fix, not a fresh one" to true
        if (r.validity.bearing == "STALE") out += "Compass reading was stale when the photo was taken" to true
        if (r.calibration.modifiedAfterCapture) out += "Calibration was changed after this photo was taken" to true
        return out
    }

    private fun hasWarning(r: CaptureRecord, o: SurveyReportOptions) = resultLines(r, o).any { it.second }

    private fun photoLabel(r: CaptureRecord, all: List<CaptureRecord>) = PhotoNumbers.label(r) ?: "#${all.indexOf(r) + 1}"

    /** The survey's clock offset from UTC (from the first photo), for time labels on charts. */
    private fun offsetMs(rs: List<CaptureRecord>): Long =
        rs.firstOrNull()?.time?.utcOffset?.let { runCatching { ZoneOffset.of(it).totalSeconds * 1000L }.getOrNull() } ?: 0L

    // ---------------------------------------------------------------- summary figures

    /** Figures about the whole survey, all from the records (none estimated). */
    data class Summary(
        val photos: Int, val positioned: Int, val firstMs: Long, val lastMs: Long,
        /** Size of the area holding the photo positions, east-west and north-south, metres. */
        val extentEwM: Double?, val extentNsM: Double?,
        val altMinM: Double?, val altMaxM: Double?, val altBasis: String?,
        val accMedianM: Double?, val accMaxM: Double?,
        val freshFixes: Int, val lastKnown: Int, val mock: Int, val withAccuracy: Int,
        val compass: Map<String, Int>, val staleBearings: Int, val calibrationChanged: Int,
        val withEstimates: Int, val satellitesMedian: Double?,
    )

    fun summary(rs: List<CaptureRecord>): Summary {
        val placed = rs.mapNotNull { latLon(it) }
        var ew: Double? = null; var ns: Double? = null
        if (placed.isNotEmpty()) {
            val lat0 = placed.map { it.first }.average()
            ew = (placed.maxOf { it.second } - placed.minOf { it.second }) * 111_320.0 * cos(Math.toRadians(lat0))
            ns = (placed.maxOf { it.first } - placed.minOf { it.first }) * 110_540.0
        }
        val msl = rs.mapNotNull { it.location.altitudeMslM }
        val ell = rs.mapNotNull { it.location.altitudeM }
        val (alts, basis) = when { msl.isNotEmpty() -> msl to "MSL"; ell.isNotEmpty() -> ell to "ellipsoid"; else -> emptyList<Double>() to null }
        val acc = rs.mapNotNull { it.location.horizontalAccuracyM }
        val compass = rs.groupingBy { it.orientation.sensorAccuracyLabel?.lowercase() ?: "not recorded" }.eachCount()
        return Summary(
            rs.size, placed.size, rs.minOf { it.time.epochMs }, rs.maxOf { it.time.epochMs }, ew, ns,
            alts.minOrNull(), alts.maxOrNull(), basis, SurveyCharts.median(acc), acc.maxOrNull(),
            rs.count { it.location.latitude != null && !it.location.isLastKnown }, rs.count { it.location.isLastKnown }, rs.count { it.location.isMock == true },
            acc.size, compass, rs.count { it.validity.bearing == "STALE" }, rs.count { it.calibration.modifiedAfterCapture },
            rs.count { it.target != null || it.points.isNotEmpty() || it.heights.isNotEmpty() || it.twoSpotHeights.isNotEmpty() },
            SurveyCharts.median(rs.mapNotNull { it.location.satellitesUsed?.toDouble() }),
        )
    }

    private fun durationText(ms: Long): String {
        val min = ms / 60_000
        return when { min < 1 -> "under 1 min"; min < 120 -> "$min min"; min < 48 * 60 -> String.format(Locale.ROOT, "%.1f h", min / 60.0); else -> "${min / 1440} days" }
    }

    private fun distText(m: Double, u: UnitSystem): String = if (u == UnitSystem.METRIC) {
        if (m >= 1000) String.format(Locale.ROOT, "%.2f km", m / 1000) else "${Math.round(m)} m"
    } else {
        val ft = Units.metersToFeet(m)
        if (ft >= 5280) String.format(Locale.ROOT, "%.2f mi", ft / 5280) else "${Math.round(ft)} ft"
    }

    // ---------------------------------------------------------------- maps

    private enum class MapKind { CONTEXT, SITE, PHOTO }

    /**
     * Draws a map in [f]: the basemap picture when the phone has one, otherwise plain paper; then tracks, accuracy circles,
     * view cones, estimates and photo labels; a lat/lon grid, north arrow and scale bar. Returns the basemap's source, or null.
     */
    private fun drawMap(p: PdfPage, c: Ctx, f: MapFrame, kind: MapKind, focus: CaptureRecord? = null, siteBox: DoubleArray? = null): String? {
        val o = c.o
        val base = c.extras.basemap?.let { b -> runCatching { b.render(f.request()) }.getOrNull() }
        val img = base?.let { runCatching { c.pdf.addJpeg(it.jpeg) }.getOrNull() }
        p.save(); p.clip(f.x, f.y, f.w, f.h)
        if (img != null) p.image(img, f.x, f.y, f.w, f.h) else { p.fill(PAPER); p.rect(f.x, f.y, f.w, f.h, fill = true, stroke = false) }
        val onImage = img != null
        grid(p, f, onImage, labels = false)

        // Tracks, with a white casing so they read on imagery.
        val ctx = kind == MapKind.CONTEXT
        for (t in c.extras.tracks) {
            val segs = t.points.sortedBy { it.timeMs }.groupBy { it.segment }.values
            for (casing in listOf(true, false)) for (seg in segs) {
                val pts = seg.map { f.toPage(it.lat, it.lon) }
                if (pts.size < 2) continue
                p.stroke(if (casing) 0xFFFFFF else TRACK)
                p.lineWidth(if (casing) (if (ctx) 2.6 else 3.2) else (if (ctx) 1.2 else 1.6))
                p.polyline(pts)
            }
        }

        if (siteBox != null) {
            val (x1, y1) = f.toPage(siteBox[2], siteBox[1]); val (x2, y2) = f.toPage(siteBox[0], siteBox[3])
            val pad = 6.0
            p.stroke(0xFFFFFF); p.lineWidth(2.6); p.rect(x1 - pad, y1 - pad, x2 - x1 + 2 * pad, y2 - y1 + 2 * pad)
            p.stroke(TARGET); p.lineWidth(1.2); p.rect(x1 - pad, y1 - pad, x2 - x1 + 2 * pad, y2 - y1 + 2 * pad)
        }

        val shown = c.all.filter { latLon(it) != null }
        val mpp = f.metresPerPt
        // GPS accuracy circles (68 %).
        if (!ctx) for (r in shown) {
            if (kind == MapKind.PHOTO && r !== focus) continue
            val acc = r.location.horizontalAccuracyM ?: continue
            val rad = acc / mpp
            if (rad < 2.5 || rad > max(f.w, f.h)) continue
            val (px, py) = f.toPage(r.location.latitude!!, r.location.longitude!!)
            p.save(); p.alpha(0.14); p.fill(SurveyCharts.SERIES_1); p.circle(px, py, rad, fill = true, stroke = false); p.restore()
            p.save(); p.alpha(0.7); p.stroke(SurveyCharts.SERIES_1); p.lineWidth(0.6); p.dash(2.0, 1.5); p.circle(px, py, rad); p.solid(); p.restore()
        }
        // View cones.
        if (!ctx) for (r in shown) {
            val b = mapBearing(r) ?: continue
            val (px, py) = f.toPage(r.location.latitude!!, r.location.longitude!!)
            val isFocus = r === focus
            val length = when {
                kind == MapKind.SITE -> 20.0
                isFocus -> r.target?.horizontalRangeM?.let { it / mpp }?.coerceIn(18.0, max(f.w, f.h) * 0.45) ?: (min(f.w, f.h) * 0.32)
                else -> 9.0
            }
            val half = (r.camera.horizontalFovDeg ?: 60.0) / 2
            val pts = ArrayList<Pair<Double, Double>>()
            pts += px to py
            var a = b - half
            while (a <= b + half + 0.01) { pts += at(px, py, a, length); a += 4.0 }
            pts += at(px, py, b + half, length)
            p.save(); p.alpha(if (isFocus || kind == MapKind.SITE) 0.6 else 0.45)
            p.fill(CONE); p.polyline(pts, close = true, fill = true, stroke = false); p.restore()
            p.stroke(CONE_EDGE); p.lineWidth(0.6)
            if (r.camera.horizontalFovDeg == null) p.dash(2.0, 1.5)
            p.polyline(pts, close = true); p.solid()
            if (kind == MapKind.PHOTO && isFocus) { val (ex, ey) = at(px, py, b, length); p.stroke(INK); p.lineWidth(0.9); p.line(px, py, ex, ey) }
        }
        // Estimates: target and tapped points with a dashed sight line from the camera.
        if (!ctx) for (r in shown) {
            if (kind == MapKind.PHOTO && r !== focus) continue
            val (px, py) = f.toPage(r.location.latitude!!, r.location.longitude!!)
            for (t in listOfNotNull(r.target) + r.points) {
                val (tx, ty) = f.toPage(t.latitude, t.longitude)
                if (!f.contains(tx, ty, 40.0)) continue
                p.stroke(TARGET); p.lineWidth(0.7); p.dash(2.5, 1.8); p.line(px, py, tx, ty); p.solid()
                cross(p, tx, ty, if (t === r.target) 3.6 else 2.6)
            }
        }
        // Photo positions and labels (focus last, on top).
        val dotR = when (kind) { MapKind.CONTEXT -> 1.8; MapKind.SITE -> 2.6; MapKind.PHOTO -> 2.2 }
        for (r in shown.sortedBy { if (it === focus) 1 else 0 }) {
            val (px, py) = f.toPage(r.location.latitude!!, r.location.longitude!!)
            val isFocus = r === focus
            val rad = if (isFocus) 3.4 else dotR
            p.fill(0xFFFFFF); p.circle(px, py, rad + 1.0, fill = true, stroke = false)
            p.fill(if (kind == MapKind.PHOTO && !isFocus) MUTED else PHOTO_DOT); p.circle(px, py, rad, fill = true, stroke = false)
            if (ctx || (kind == MapKind.PHOTO && !isFocus && shown.size > 12)) continue
            val b = mapBearing(r)
            val label = photoLabel(r, c.all).let { if (kind == MapKind.SITE) it.removePrefix("P-").trimStart('0').ifEmpty { it } else it }
            val (lx, ly) = at(px, py, (b ?: 0.0) + 180.0, if (kind == MapKind.SITE) 9.0 else 10.0)
            tag(p, lx, ly, label, if (kind == MapKind.SITE) 6.3 else 6.0, bold = isFocus || kind == MapKind.SITE)
        }
        p.restore()
        p.stroke(INK); p.lineWidth(0.8); p.rect(f.x, f.y, f.w, f.h)
        grid(p, f, onImage, labels = true)
        northArrow(p, f.x + f.w - 15, f.y + 8, kind == MapKind.PHOTO)
        scaleBar(p, f, o.units, kind == MapKind.PHOTO)
        if (img == null) {
            p.fill(MUTED)
            p.textCenter(f.x + f.w / 2, if (kind == MapKind.PHOTO) f.y + 22.0 else f.y + f.h - 30.0, "No map imagery on the phone for this area", if (kind == MapKind.PHOTO) 5.8 else 7.0)
            return null
        }
        return base.source.also { c.basemapSources += it }
    }

    private fun cross(p: PdfPage, x: Double, y: Double, r: Double) {
        p.fill(0xFFFFFF); p.circle(x, y, r + 1.4, fill = true, stroke = false)
        p.stroke(TARGET); p.lineWidth(1.1); p.circle(x, y, r)
        p.line(x - r - 1.5, y, x + r + 1.5, y); p.line(x, y - r - 1.5, x, y + r + 1.5)
    }

    /** A small white label with a thin border, readable on any background. */
    private fun tag(p: PdfPage, cx: Double, cy: Double, s: String, size: Double, bold: Boolean = false) {
        val w = PdfText.width(s, size, bold) + 3.4
        p.fill(0xFFFFFF); p.stroke(0x666666); p.lineWidth(0.35); p.rect(cx - w / 2, cy - size * 0.62, w, size * 1.24, fill = true, stroke = true)
        p.fill(INK); p.textCenter(cx, cy + size * 0.36, s, size, bold)
    }

    /** Lat/lon grid: faint lines inside the map, or (with [labels]) tick labels in small white boxes along the top and left edges. */
    private fun grid(p: PdfPage, f: MapFrame, onImage: Boolean, labels: Boolean) {
        val (latTop, lonLeft) = f.latLonAt(f.x, f.y)
        val (latBottom, lonRight) = f.latLonAt(f.x + f.w, f.y + f.h)
        val step = MapFrame.gridStep(max(lonRight - lonLeft, latTop - latBottom), 4)
        val d = MapFrame.gridDecimals(step)
        fun fmt(v: Double, pos: Char, neg: Char) = String.format(Locale.ROOT, "%.${d}f°", abs(v)) + (if (v >= 0) pos else neg)
        fun gridLine(x1: Double, y1: Double, x2: Double, y2: Double) {
            p.save(); p.alpha(if (onImage) 0.45 else 1.0); p.stroke(if (onImage) 0xFFFFFF else 0xD9D4C5); p.lineWidth(0.4); p.line(x1, y1, x2, y2); p.restore()
        }
        var lon = ceil(lonLeft / step) * step
        while (lon < lonRight) {
            val (gx, _) = f.toPage(latTop, lon)
            if (labels) { if (gx > f.x + 22 && gx < f.x + f.w - 40) tag(p, gx, f.y + 6, fmt(lon, 'E', 'W'), 5.3) }
            else gridLine(gx, f.y, gx, f.y + f.h)
            lon += step
        }
        var lat = ceil(latBottom / step) * step
        while (lat < latTop) {
            val (_, gy) = f.toPage(lat, lonLeft)
            if (labels) { if (gy > f.y + 16 && gy < f.y + f.h - 22) { val s = fmt(lat, 'N', 'S'); tag(p, f.x + PdfText.width(s, 5.3) / 2 + 4, gy, s, 5.3) } }
            else gridLine(f.x, gy, f.x + f.w, gy)
            lat += step
        }
    }

    private fun northArrow(p: PdfPage, nx: Double, ny: Double, small: Boolean) {
        val k = if (small) 0.75 else 1.0
        p.fill(0xFFFFFF); p.stroke(0x666666); p.lineWidth(0.35); p.circle(nx, ny + 11 * k, 11 * k, fill = true, stroke = true)
        p.fill(INK); p.polyline(listOf(nx to (ny + 2 * k), (nx - 4.5 * k) to (ny + 15 * k), nx to (ny + 11.5 * k)), close = true, fill = true, stroke = false)
        p.stroke(INK); p.lineWidth(0.5); p.fill(0xFFFFFF)
        p.polyline(listOf(nx to (ny + 2 * k), (nx + 4.5 * k) to (ny + 15 * k), nx to (ny + 11.5 * k)), close = true, fill = true, stroke = true)
        p.fill(INK); p.textCenter(nx, ny + 21.5 * k, "N", 5.8 * k + 0.6, bold = true)
    }

    /** Alternating black and white scale bar on a white backing, with the distance it spans. */
    private fun scaleBar(p: PdfPage, f: MapFrame, u: UnitSystem, small: Boolean) {
        val metric = u == UnitSystem.METRIC
        val unitM = if (metric) 1.0 else 0.3048
        val target = (f.w * if (small) 0.38 else 0.26) * f.metresPerPt / unitM
        var len = niceLength(target)
        var unit = if (metric) "m" else "ft"
        var shown = len
        if (metric && len >= 1000) { unit = "km"; shown = len / 1000 } else if (!metric && len >= 5280) { len = niceLength(target / 5280) * 5280; unit = "mi"; shown = len / 5280 }
        val barW = len * unitM / f.metresPerPt
        val bx = f.x + 8; val by = f.y + f.h - (if (small) 8.0 else 11.0)
        val label = (if (shown >= 1) String.format(Locale.ROOT, "%,.0f", shown) else String.format(Locale.ROOT, "%.1f", shown)) + " $unit"
        val size = if (small) 5.5 else 6.5
        p.fill(0xFFFFFF); p.stroke(0x666666); p.lineWidth(0.35)
        p.rect(bx - 4, by - 9, barW + PdfText.width(label, size) + 14, 14.0, fill = true, stroke = true)
        val segs = 4
        for (i in 0 until segs) {
            p.fill(if (i % 2 == 0) INK else 0xFFFFFF); p.stroke(INK); p.lineWidth(0.5)
            p.rect(bx + barW * i / segs, by - 3.5, barW / segs, 3.5, fill = true, stroke = true)
        }
        p.fill(INK); p.text(bx + barW + 4, by + 0.5, label, size)
    }

    /** Point at [bearing] degrees clockwise from up, distance [r] from (cx, cy). */
    private fun at(cx: Double, cy: Double, bearing: Double, r: Double): Pair<Double, Double> {
        val a = Math.toRadians(bearing)
        return (cx + r * sin(a)) to (cy - r * cos(a))
    }

    /** Rounds down to 1, 2 or 5 times a power of ten. */
    fun niceLength(v: Double): Double {
        if (v <= 0) return 1.0
        val e = 10.0.pow(floor(log10(v)))
        val f = v / e
        return e * when { f >= 5 -> 5.0; f >= 2 -> 2.0; else -> 1.0 }
    }

    private fun mapPoints(c: Ctx, withTracks: Boolean): List<Pair<Double, Double>> =
        c.all.mapNotNull { latLon(it) } + (if (withTracks) c.extras.tracks.flatMap { t -> t.points.map { it.lat to it.lon } } else emptyList())

    // ---------------------------------------------------------------- title page

    private fun cover(c: Ctx) {
        val o = c.o; val rs = c.all; val first = rs.first(); val last = rs.last()
        val p = c.pdf.beginPage(o.pageSize.widthPt, o.pageSize.heightPt)
        val sheet = c.next()
        val w = contentWidth(o)
        p.fill(ACCENT); p.rect(M, M, w, 6.0, fill = true, stroke = false)
        var y = M + 30
        orgOf(o, first)?.let { p.fill(GREY); fitText(p, M, y, it.uppercase(), 9.5, w, bold = true); y += 10 }
        val titleLines = PdfText.wrap(o.title, 24.0, w, bold = true, maxLines = 2)
        y += 18
        p.fill(ACCENT); titleLines.forEach { p.text(M, y, it, 24.0, bold = true); y += 27 }
        val d1 = localTime(first).take(10); val d2 = localTime(last).take(10)
        val subtitle = listOfNotNull(projectOf(o, first), "Photographic survey record, " + (if (d1 == d2) d1 else "$d1 to $d2")).joinToString("   ·   ")
        p.fill(GREY); fitText(p, M, y - 6, subtitle, 10.5, w); y += 10
        p.stroke(ACCENT); p.lineWidth(0.8); p.line(M, y, M + w, y); y += 12

        // Job details beside a location map.
        val nums = rs.mapNotNull { PhotoNumbers.label(it) }
        val s = summary(rs)
        val fields = listOf(
            "PROJECT" to (projectOf(o, first) ?: Units.NONE),
            "JOB / REFERENCE" to (jobOf(o, first) ?: Units.NONE),
            "ORGANISATION" to (orgOf(o, first) ?: Units.NONE),
            "SURVEYOR" to (surveyorOf(o, first) ?: Units.NONE),
            (if (d1 == d2) "SURVEY DATE" else "SURVEY DATES") to (if (d1 == d2) d1 else "$d1 to $d2"),
            "REPORT DATE" to (o.generatedLocal.ifBlank { Units.NONE }),
            "PHOTOGRAPHS" to ("${rs.size}" + if (nums.isNotEmpty()) "  (${nums.first()} to ${nums.last()})" else ""),
            "COORDINATES" to "${modeLabel(o.coordMode)}, WGS84",
            "BEARINGS" to (if (o.northReference == NorthReference.TRUE) "Degrees from true north" else "Degrees from magnetic north"),
            "UNITS" to if (o.units == UnitSystem.METRIC) "Metres" else "Feet",
        )
        val leftW = w * 0.50; val rowH = 23.0
        val tableH = fields.size * rowH
        fields.forEachIndexed { i, (k, v) ->
            val yy = y + i * rowH
            p.fill(MUTED); p.text(M, yy + 15, k, 6.2, bold = true)
            p.fill(INK); fitText(p, M + 82, yy + 15, v, 9.5, leftW - 88)
            p.stroke(0xD5DAE0); p.lineWidth(0.4); p.line(M, yy + rowH, M + leftW - 6, yy + rowH)
        }
        val mapX = M + leftW + 8; val mapW = w - leftW - 8
        val pts = mapPoints(c, true)
        p.fill(MUTED); p.text(mapX, y + 7, "LOCATION", 6.2, bold = true)
        if (pts.isNotEmpty()) {
            val site = c.all.mapNotNull { latLon(it) }.ifEmpty { pts }
            val box = doubleArrayOf(site.minOf { it.first }, site.minOf { it.second }, site.maxOf { it.first }, site.maxOf { it.second })
            val siteSpan = max(s.extentEwM ?: 0.0, s.extentNsM ?: 0.0)
            val f = MapFrame.fit(mapX, y + 11, mapW, tableH - 11, pts, max(1200.0, siteSpan * 4), margin = 0.25, maxZoom = 17)
            val src = drawMap(p, c, f, MapKind.CONTEXT, siteBox = box)
            p.fill(MUTED); fitText(p, mapX, y + tableH + 8, "Red box: survey area." + (src?.let { "  Map: $it" } ?: ""), 6.0, mapW)
        } else {
            p.fill(PAPER); p.rect(mapX, y + 11, mapW, tableH - 11, fill = true, stroke = false)
            p.fill(MUTED); p.textCenter(mapX + mapW / 2, y + tableH / 2, "No photo positions were recorded", 8.0)
        }
        y += tableH + 20

        // Key figures.
        val u = o.units
        val trackLen = c.extras.tracks.sumOf { TrackStatsCalc.compute(it.points).distanceM }
        val tiles = listOfNotNull(
            "${rs.size}" to "photographs",
            "${s.positioned} of ${rs.size}" to "with a position",
            durationText(s.lastMs - s.firstMs) to "time on site",
            (if (s.extentEwM != null) "${distText(s.extentEwM, u)} x ${distText(s.extentNsM ?: 0.0, u)}" else Units.NONE) to "area covered (E-W x N-S)",
            (s.accMedianM?.let { "±" + Units.lengthLabel(it, u) } ?: Units.NONE) to "median GPS accuracy",
            (if (s.altMinM != null && s.altMaxM != null) "${Units.formatLength(s.altMinM, u)} to ${Units.formatLength(s.altMaxM, u)}" else Units.NONE) to
                "altitude range" + (s.altBasis?.let { " ($it)" } ?: ""),
            if (trackLen > 0) distText(trackLen, u) to "GPS track walked" else null,
        ).take(6)
        val tileW = (w - (tiles.size - 1) * 6) / tiles.size
        tiles.forEachIndexed { i, (v, label) ->
            val x = M + i * (tileW + 6)
            p.fill(0xF4F6F8); p.rect(x, y, tileW, 40.0, fill = true, stroke = false)
            p.fill(ACCENT); p.rect(x, y, 2.0, 40.0, fill = true, stroke = false)
            p.fill(INK); fitText(p, x + 7, y + 18, v, 12.0, tileW - 10, bold = true)
            p.fill(GREY); fitText(p, x + 7, y + 31, label, 6.6, tileW - 10)
        }
        y += 52

        // Contents and site note side by side.
        val bottom = bodyBottom(o)
        val signH = if (o.includeSignOff) 84.0 else 0.0
        val colW = (w - 12) / 2
        var cy = heading(p, M, y, colW, "Contents")
        for ((name, range) in contents(c)) {
            p.fill(INK); p.text(M, cy + 8, name, 8.5)
            p.fill(GREY); p.textRight(M + colW, cy + 8, range, 8.0)
            p.stroke(0xC5CBD3); p.lineWidth(0.4); p.dash(1.0, 1.5)
            p.line(M + PdfText.width(name, 8.5) + 4, cy + 8, M + colW - PdfText.width(range, 8.0) - 4, cy + 8); p.solid()
            cy += 13
        }
        val nx = M + colW + 12
        var ny = heading(p, nx, y, colW, "Site note")
        val note = o.siteNote?.takeIf { it.isNotBlank() }
        val noteRoom = max(1, floor((bottom - signH - 10 - ny) / 10.5).toInt())
        if (note != null) PdfText.wrap(note, 8.5, colW, maxLines = noteRoom).forEach { p.fill(INK); p.text(nx, ny + 8, it, 8.5); ny += 10.5 }
        else { p.fill(MUTED); p.text(nx, ny + 8, "None given.", 8.0) }

        if (o.includeSignOff) documentControl(p, o, first, bottom - signH + 6, w)
        footer(p, c, sheet)
        p.end()
    }

    /** Section names and their sheet numbers, from the page plan. */
    private fun contents(c: Ctx): List<Pair<String, String>> {
        val pl = c.plan
        fun range(a: Int, n: Int) = if (n <= 1) "Sheet $a" else "Sheets $a to ${a + n - 1}"
        var s = 2
        val out = ArrayList<Pair<String, String>>()
        if (pl.siteMap) { out += "Site plan" to range(s, 1); s++ }
        if (pl.dataPage) { out += "Survey data and quality" to range(s, 1); s++ }
        if (pl.indexPages > 0) { out += "Photo register" to range(s, pl.indexPages); s += pl.indexPages }
        out += "Photo sheets" to range(s, pl.photoPages); s += pl.photoPages
        if (pl.backPages > 0) out += "Methods and notes" to range(s, 1)
        return out
    }

    private fun documentControl(p: PdfPage, o: SurveyReportOptions, r: CaptureRecord, y: Double, w: Double) {
        heading(p, M, y, w, "Document control")
        val top = y + 20
        val cols = listOf("ROLE" to 0.18, "NAME" to 0.34, "SIGNATURE" to 0.30, "DATE" to 0.18)
        val rowH = 18.0
        p.fill(LIGHT); p.rect(M, top, w, 12.0, fill = true, stroke = false)
        var x = M
        for ((h, f) in cols) { p.fill(GREY); p.text(x + 4, top + 8.5, h, 5.8, bold = true); x += w * f }
        listOf("Prepared by" to surveyorOf(o, r), "Checked by" to null, "Approved by" to null).forEachIndexed { i, (role, name) ->
            val yy = top + 12 + i * rowH
            p.fill(INK); p.text(M + 4, yy + 12, role, 8.0)
            name?.let { p.fill(INK); fitText(p, M + w * 0.18 + 4, yy + 12, it, 8.5, w * 0.34 - 8) }
            p.stroke(RULE); p.lineWidth(0.5); p.line(M, yy + rowH, M + w, yy + rowH)
        }
        x = M
        for ((_, f) in cols.dropLast(1)) { x += w * f; p.stroke(RULE); p.lineWidth(0.4); p.line(x, top, x, top + 12 + 3 * rowH) }
        p.stroke(INK); p.lineWidth(0.6); p.rect(M, top, w, 12 + 3 * rowH)
    }

    // ---------------------------------------------------------------- site plan

    private fun sitePlan(c: Ctx) {
        val o = c.o; val w = contentWidth(o)
        val p = beginPage(c, o.title, jobLine(o, c.all.first()), "Site plan", "${c.all.count { latLon(it) != null }} photo positions")
        val sheet = c.next()
        val top = bodyTop(); val legendH = 64.0
        val h = bodyBottom(o) - top - legendH
        val f = MapFrame.fit(M, top, w, h, mapPoints(c, true), 40.0, margin = 0.08)
        val src = drawMap(p, c, f, MapKind.SITE)

        // Legend and map notes.
        var ly = top + h + 14
        var lx = M
        fun item(label: String, draw: (Double, Double) -> Unit) {
            draw(lx, ly - 2.5); p.fill(INK); p.text(lx + 13, ly, label, 7.0); lx += 13 + PdfText.width(label, 7.0) + 16
        }
        item("Photo position and number") { x, yy -> p.fill(0xFFFFFF); p.circle(x + 4, yy, 3.6, fill = true, stroke = false); p.fill(PHOTO_DOT); p.circle(x + 4, yy, 2.6, fill = true, stroke = false) }
        item("Direction and field of view") { x, yy ->
            p.fill(CONE); p.stroke(CONE_EDGE); p.lineWidth(0.5)
            p.polyline(listOf(x to yy, (x + 10) to (yy - 4), (x + 10) to (yy + 4)), close = true, fill = true, stroke = true)
        }
        item("GPS accuracy (68%)") { x, yy -> p.stroke(SurveyCharts.SERIES_1); p.lineWidth(0.6); p.dash(2.0, 1.5); p.circle(x + 4, yy, 4.0); p.solid() }
        if (c.extras.tracks.isNotEmpty()) item("GPS track") { x, yy -> p.stroke(TRACK); p.lineWidth(1.6); p.line(x, yy, x + 10, yy) }
        if (c.all.any { it.target != null || it.points.isNotEmpty() }) item("Estimated target or point") { x, yy -> cross(p, x + 4, yy, 2.8) }
        ly += 13
        val missing = c.all.count { latLon(it) == null }
        val notes = listOfNotNull(
            "Map background: " + (src ?: "none; the phone has no imagery or elevation data stored for this area, so positions are drawn on a plain grid") + ".",
            "Positions are WGS84 latitude and longitude, drawn in Web Mercator (north up); grid lines are in degrees. Directions are shown from true north.",
            String.format(Locale.ROOT, "Scale about 1:%,d when printed at 100%% on %s paper; use the scale bar at any other size.", Math.round(f.scaleDenominator / 10.0) * 10, o.pageSize.label),
            if (missing > 0) "$missing photo${if (missing == 1) "" else "s"} with no recorded position not shown." else null,
            if (c.all.any { latLon(it) != null && mapBearing(it) == null }) "Photos with no true-north bearing are shown without a direction." else null,
        )
        for (n in notes) { if (ly > bodyBottom(o) + 4) break; p.fill(GREY); fitText(p, M, ly, n, 6.8, w); ly += 9.5 }
        footer(p, c, sheet)
        p.end()
    }

    // ---------------------------------------------------------------- survey data page

    private fun dataPage(c: Ctx) {
        val o = c.o; val w = contentWidth(o); val rs = c.all; val u = o.units
        val p = beginPage(c, o.title, jobLine(o, rs.first()), "Survey data", "From the photos' own records")
        val sheet = c.next()
        val s = summary(rs)
        val top = bodyTop()
        val usable = bodyBottom(o) - top
        val off = offsetMs(rs)
        val k = if (u == UnitSystem.METRIC) 1.0 else Units.metersToFeet(1.0)
        val unit = if (u == UnitSystem.METRIC) "m" else "ft"

        // 1. Elevation through the survey: photo GPS altitude (with its accuracy), ground from the elevation data, track altitude.
        val chart1H = usable * 0.34
        val msl = s.altBasis != "ellipsoid"
        val ts = rs.map { it.time.epochMs } + c.extras.tracks.flatMap { t -> t.points.map { it.timeMs } }
        val tRange = ts.min().toDouble() to ts.max().toDouble()
        val photoAlt = rs.mapNotNull { r ->
            val alt = if (msl) r.location.altitudeMslM else r.location.altitudeM
            alt?.let { Triple(r.time.epochMs.toDouble(), it * k, (if (msl) r.location.altitudeMslAccuracyM else r.location.verticalAccuracyM)?.times(k)) }
        }
        val groundPts = if (msl) rs.mapNotNull { r -> ground(r, c.extras)?.let { r.time.epochMs.toDouble() to it.elevationM * k } } else emptyList()
        val trackSeries = c.extras.tracks.mapNotNull { t ->
            val sorted = t.points.sortedBy { it.timeMs }.filter { (if (msl) it.mslAltM else it.ellipsoidAltM) != null }
            if (sorted.size < 2) null else SurveyCharts.Series(
                t.name, TRACK, sorted.map { tp -> tp.timeMs.toDouble() to (if (msl) tp.mslAltM!! else tp.ellipsoidAltM!!) * k }, line = true, marker = false,
                breaks = sorted.indices.filter { it > 0 && sorted[it].segment != sorted[it - 1].segment }.toSet(),
            )
        }
        val series = trackSeries + listOfNotNull(
            if (groundPts.isNotEmpty()) SurveyCharts.Series("Ground", SurveyCharts.SERIES_2, groundPts, line = false, marker = true) else null,
            if (photoAlt.isNotEmpty()) SurveyCharts.Series("Photo", SurveyCharts.SERIES_1, photoAlt.map { it.first to it.second }, line = false, marker = true, errors = photoAlt.map { it.third }) else null,
        )
        val (ticks, fmt) = SurveyCharts.timeTicks(tRange.first.toLong(), tRange.second.toLong(), off)
        var area = SurveyCharts.titled(p, SurveyCharts.Rect(M, top, w, chart1H), "Elevation through the survey",
            "local time (UTC${rs.first().time.utcOffset})")
        SurveyCharts.xyChart(p, area, series, tRange, ticks.map { it.toDouble() }, { fmt(it.toLong()) },
            "$unit " + (if (msl) "above sea level" else "above the WGS84 ellipsoid"), "No photo recorded an altitude")
        val legend = listOfNotNull(
            if (photoAlt.isNotEmpty()) Triple("Photo GPS altitude" + (if (photoAlt.any { it.third != null }) " (bars: its stated accuracy)" else ""), SurveyCharts.SERIES_1, false) else null,
            if (groundPts.isNotEmpty()) Triple("Ground height from the phone's elevation data", SurveyCharts.SERIES_2, false) else null,
            if (trackSeries.isNotEmpty()) Triple("GPS track altitude", TRACK, true) else null,
        )
        if (legend.size > 1) SurveyCharts.legend(p, M + 38, top + chart1H + 9, legend)
        else if (legend.isNotEmpty()) { p.fill(GREY); p.text(M + 38, top + chart1H + 9, legend[0].first, 6.5) }

        // 2. GPS accuracy by photo (left) and direction of view (right).
        val row2Top = top + chart1H + 22
        val row2H = usable * 0.30
        val leftW = w * 0.62
        val good = 5.0; val fair = 15.0
        val accColor = { m: Double -> when { m <= good -> SurveyCharts.GOOD; m <= fair -> SurveyCharts.WARNING; else -> SurveyCharts.CRITICAL } }
        val byPhoto = rs.size <= 60
        area = SurveyCharts.titled(p, SurveyCharts.Rect(M, row2Top, leftW, row2H), "GPS horizontal accuracy",
            if (byPhoto) "68% radius, by photo number" else "photos in each accuracy band")
        if (byPhoto) {
            SurveyCharts.barChart(p, area, rs.map { r ->
                SurveyCharts.Bar(photoLabel(r, rs).removePrefix("P-").trimStart('0').ifEmpty { "0" }, r.location.horizontalAccuracyM?.times(k),
                    r.location.horizontalAccuracyM?.let(accColor) ?: MUTED)
            }, unit)
        } else {
            val bands = listOf(0.0 to 2.0, 2.0 to 5.0, 5.0 to 10.0, 10.0 to 15.0, 15.0 to 25.0, 25.0 to 50.0, 50.0 to Double.MAX_VALUE)
            SurveyCharts.barChart(p, area, bands.map { (a, b) ->
                val n = rs.count { r -> r.location.horizontalAccuracyM?.let { it >= a && it < b } == true }
                val label = if (b == Double.MAX_VALUE) "over ${Units.formatLength(a, u)}" else "${Math.round(a * k)}-${Units.formatLength(b, u)}"
                SurveyCharts.Bar(label, n.toDouble(), accColor(if (b == Double.MAX_VALUE) a + 1 else (a + b) / 2))
            }, "photos")
        }
        val bandText = listOf(
            "within ${Units.formatLength(good, u)}" to SurveyCharts.GOOD,
            "${Units.formatLength(good, u)} to ${Units.formatLength(fair, u)}" to SurveyCharts.WARNING,
            "over ${Units.formatLength(fair, u)}" to SurveyCharts.CRITICAL,
        )
        SurveyCharts.legend(p, M + 34, row2Top + row2H + 9, bandText.map { Triple(it.first, it.second, false) } +
            (if (s.withAccuracy < rs.size) listOf(Triple("not recorded", MUTED, false)) else emptyList()))

        val rx = M + leftW + 14; val rw = w - leftW - 14
        SurveyCharts.titled(p, SurveyCharts.Rect(rx, row2Top, rw, row2H), "Direction of view", "photos per 22.5° sector")
        val bearings = rs.mapNotNull { mapBearing(it) }
        if (bearings.isNotEmpty()) {
            val rad = min(rw / 2 - 16, (row2H - 16) / 2 - 12)
            SurveyCharts.rose(p, rx + rw / 2, row2Top + 16 + (row2H - 16) / 2, rad, bearings, SurveyCharts.SERIES_1)
            p.fill(GREY); p.textCenter(rx + rw / 2, row2Top + row2H + 9, "${bearings.size} of ${rs.size} photos, from true north", 6.5)
        } else { p.fill(MUTED); p.textCenter(rx + rw / 2, row2Top + row2H / 2, "No true-north bearings recorded", 7.5) }

        // 3. Data quality table (left) and supporting data (right).
        val row3Top = row2Top + row2H + 24
        val q = ArrayList<Triple<String, String, Boolean>>()
        q += Triple("Photos with a fresh GPS fix", "${s.freshFixes} of ${rs.size}", s.freshFixes < rs.size)
        if (s.lastKnown > 0) q += Triple("Position is the phone's last known fix", "${s.lastKnown}", true)
        if (s.mock > 0) q += Triple("Position from a mock (simulated) source", "${s.mock}", true)
        q += Triple("Median / worst GPS accuracy",
            (s.accMedianM?.let { "±" + Units.lengthLabel(it, u) } ?: Units.NONE) + " / " + (s.accMaxM?.let { "±" + Units.lengthLabel(it, u) } ?: Units.NONE),
            (s.accMaxM ?: 0.0) > fair)
        s.satellitesMedian?.let { q += Triple("Median satellites used", String.format(Locale.ROOT, "%.0f", it), false) }
        q += Triple("Compass accuracy at capture",
            listOf("high", "medium", "low", "unreliable", "not recorded").mapNotNull { k2 -> s.compass[k2]?.let { "$it $k2" } }.joinToString(", ").ifEmpty { Units.NONE },
            (s.compass["low"] ?: 0) + (s.compass["unreliable"] ?: 0) > 0)
        if (s.staleBearings > 0) q += Triple("Compass reading stale at capture", "${s.staleBearings}", true)
        if (s.calibrationChanged > 0) q += Triple("Calibration changed after capture", "${s.calibrationChanged}", true)
        q += Triple("Photos with estimated targets, points or heights", "${s.withEstimates}", false)
        val tableW = w * 0.56
        var ty = heading(p, M, row3Top, tableW, "Data quality")
        for ((label, value, warn) in q) {
            if (ty > bodyBottom(o) - 6) break
            p.fill(INK); fitText(p, M, ty + 7, label, 7.6, tableW * 0.6)
            p.fill(if (warn) WARN else INK); p.textRight(M + tableW, ty + 7, PdfText.fit(value, 7.6, tableW * 0.4, true), 7.6, bold = true)
            p.stroke(0xE1E5EA); p.lineWidth(0.4); p.line(M, ty + 10.5, M + tableW, ty + 10.5)
            ty += 12.2
        }
        val sx = M + tableW + 14; val sw = w - tableW - 14
        var sy = heading(p, sx, row3Top, sw, if (c.extras.tracks.isNotEmpty()) "GPS track and ground data" else "Supporting data")
        val info = ArrayList<Pair<String, String>>()
        for (t in c.extras.tracks.take(2)) {
            val st = TrackStatsCalc.compute(t.points)
            info += "Track" to t.name
            info += "Distance" to distText(st.distanceM, u)
            info += "Recorded" to "${durationText(st.recordedMs)}, ${st.pointCount} fixes"
            if (st.elevationGainM != null) info += "Climb / descent" to "${Units.formatLength(st.elevationGainM, u)} / ${Units.formatLength(st.elevationLossM ?: 0.0, u)}"
            st.hAccMedianM?.let { info += "Median accuracy" to "±" + Units.lengthLabel(it, u) }
        }
        val grounds = rs.mapNotNull { ground(it, c.extras) }
        if (grounds.isNotEmpty()) {
            info += "Ground heights" to "${grounds.size} of ${rs.size} photos"
            grounds.map { it.source }.distinctBy { it.id }.take(2).forEach { src -> info += "Elevation data" to "${src.label}, ${src.surface.label}" }
        } else info += "Ground heights" to "no elevation data covers the photos"
        if (c.extras.tracks.isEmpty()) info += "GPS track" to "none recorded during the survey"
        for ((k2, v) in info) {
            if (sy > bodyBottom(o) - 6) break
            p.fill(GREY); p.text(sx, sy + 7, k2, 6.8, bold = true)
            p.fill(INK); fitText(p, sx + 70, sy + 7, v, 7.6, sw - 70)
            sy += 11.5
        }
        footer(p, c, sheet)
        p.end()
    }

    // ---------------------------------------------------------------- photo register

    private fun index(c: Ctx, chunk: List<CaptureRecord>, start: Int) {
        val o = c.o; val count = c.all.size
        val w = contentWidth(o)
        val p = beginPage(c, o.title, jobLine(o, chunk.first()), "Photo register", "Photos ${start + 1} to ${start + chunk.size} of $count")
        val sheet = c.next()
        val unit = if (o.units == UnitSystem.METRIC) "m" else "ft"
        val cols = listOf("No." to 40.0, "Taken" to 70.0, "Position (${modeLabel(o.coordMode)})" to 122.0, "± $unit" to 28.0, "Alt. $unit" to 34.0,
            "Bearing" to 40.0, "Elev." to 34.0, "Sheet" to 28.0)
        val titleW = w - cols.sumOf { it.second } - 12
        val all = cols + ("Title" to titleW) + ("" to 12.0)
        var y = bodyTop()
        p.fill(ACCENT); p.rect(M, y, w, 15.0, fill = true, stroke = false)
        var cx = M
        p.fill(0xFFFFFF); for ((h, cw) in all) { fitText(p, cx + 3, y + 10.5, h, 7.2, cw - 5, bold = true); cx += cw }
        y += 15.0
        val firstPhotoSheet = c.plan.frontPages + c.plan.indexPages + 1
        fun m(v: Double) = String.format(Locale.ROOT, "%.0f", if (o.units == UnitSystem.METRIC) v else Units.metersToFeet(v))
        chunk.forEachIndexed { i, r ->
            if (i % 2 == 1) { p.fill(0xF4F6F8); p.rect(M, y, w, 13.0, fill = true, stroke = false) }
            val n = start + i
            val alt = r.location.altitudeMslM ?: r.location.altitudeM
            val cells = listOf(photoLabel(r, c.all), localTime(r).take(16), position(r, o.coordMode) ?: Units.NONE,
                r.location.horizontalAccuracyM?.let { m(it) } ?: Units.NONE,
                alt?.let { m(it) + if (r.location.altitudeMslM == null) "*" else "" } ?: Units.NONE,
                bearing(r, o.northReference)?.let { Units.formatBearing(it.first) } ?: Units.NONE,
                Units.formatElevation(r.orientation.elevationCorrectedDeg, o.gradeMode),
                "${firstPhotoSheet + n / o.layout.perPage}",
                r.user.title?.takeIf { it.isNotBlank() } ?: r.originalFilename)
            cx = M
            cells.forEachIndexed { k, s -> p.fill(INK); fitText(p, cx + 3, y + 9.3, s, 7.3, all[k].second - 5, bold = k == 0); cx += all[k].second }
            if (hasWarning(r, o)) { p.fill(WARN); p.textCenter(cx + 6, y + 9.5, "!", 8.0, bold = true) }
            y += 13.0
        }
        p.stroke(RULE); p.lineWidth(0.5); p.line(M, y, M + w, y)
        val notes = listOfNotNull(
            "Accuracy is the phone's 68% horizontal radius. Altitude is above mean sea level; * marks a height above the WGS84 ellipsoid instead.",
            "! marks a photo whose record has a warning (last-known or mock position, stale compass, or calibration changed); see its sheet.",
            if (o.northReference == NorthReference.TRUE && chunk.any { it.orientation.trueBearingCorrectedDeg == null && it.orientation.magneticBearingCorrectedDeg != null })
                "Some bearings are from magnetic north because true north was not available for those photos." else null,
        )
        notes.forEachIndexed { i, n -> p.fill(GREY); fitText(p, M, y + 10 + i * 9.5, n, 6.8, w) }
        footer(p, c, sheet)
        p.end()
    }

    // ---------------------------------------------------------------- full sheet

    private fun fullSheet(c: Ctx, r: CaptureRecord, img: PdfImage?, signOff: Boolean) {
        val o = c.o; val w = contentWidth(o)
        val p = beginPage(c, o.title, jobLine(o, r), PhotoNumbers.label(r) ?: "", localTime(r))
        val sheet = c.next()
        var y = bodyTop()
        val bottom = bodyBottom(o) - if (signOff) 34.0 else 0.0
        val photoH = min(330.0, (bottom - y) * 0.5)
        photo(p, img, M, y, w, photoH)
        y += photoH + 13
        p.fill(INK); fitText(p, M, y, r.user.title?.takeIf { it.isNotBlank() } ?: r.originalFilename, 10.5, w * 0.58, bold = true)
        val facing = (bearing(r, o.northReference)?.let { (b, n) -> "Facing " + Units.formatBearing(b) + " " + Angles.cardinal16(b) + " ($n)" } ?: "No bearing") +
            ", elevation " + Units.formatElevation(r.orientation.elevationCorrectedDeg, o.gradeMode)
        p.fill(GREY); p.textRight(M + w, y, PdfText.fit(facing, 9.0, w * 0.42), 9.0)
        y += 7

        // Three data boxes.
        val gap = 6.0; val colW = (w - 2 * gap) / 3; val boxH = 116.0
        val l = r.location; val or = r.orientation; val u = o.units
        val g = ground(r, c.extras)
        val cols = listOf(
            "LOCATION (WGS84)" to buildList {
                val pos = position(r, CoordMode.DECIMAL)
                add(Triple("Lat, lon", pos ?: "not recorded", pos == null))
                if (o.coordMode != CoordMode.DECIMAL) position(r, o.coordMode)?.let { add(Triple(modeLabel(o.coordMode), it, false)) }
                add(Triple("Accuracy", accuracy(r, u), false))
                add(Triple("Altitude", altitude(r, u), false))
                g?.let { add(Triple("Ground", Units.formatLength(it.elevationM, u) + " (" + it.source.label + ")", false)) }
                add(Triple("Fix", fixText(r), l.isLastKnown))
                if (l.satellitesUsed != null) add(Triple("Satellites", "${l.satellitesUsed} used" + (l.satellitesInView?.let { " of $it" } ?: ""), false))
                if (l.isMock == true) add(Triple("Source", "MOCK location", true))
            },
            "DIRECTION" to buildList {
                add(Triple("Bearing", bearingText(r, o), r.validity.bearing == "STALE"))
                add(Triple("Magnetic", or.magneticBearingCorrectedDeg?.let { Units.formatBearing(it) } ?: Units.NONE, false))
                add(Triple("Declination", or.declinationDeg?.let { String.format(Locale.ROOT, "%+.1f°", it) } ?: Units.NONE, false))
                add(Triple("Elevation", Units.formatElevation(or.elevationCorrectedDeg, o.gradeMode) + flag(r.validity.elevation), false))
                add(Triple("Roll", Units.formatElevation(or.rollCorrectedDeg, GradeMode.DEGREES) + flag(r.validity.roll), false))
                add(Triple("Compass", or.sensorAccuracyLabel?.lowercase() ?: Units.NONE,
                    or.sensorAccuracyLabel?.uppercase()?.let { it == "LOW" || it == "UNRELIABLE" } == true))
                val k = r.calibration.offsetsAtCapture
                add(Triple("Calibration", if (k.isIdentity) "none applied" else String.format(Locale.ROOT, "hdg %+.1f°, elev %+.1f°", k.headingDeg, k.elevationDeg),
                    r.calibration.modifiedAfterCapture))
            },
            "CAMERA AND TIME" to buildList {
                add(Triple("Taken", localTime(r), false))
                add(Triple("Time zone", "UTC${r.time.utcOffset} ${r.time.timezoneId}", false))
                add(Triple("Lens", OverlayLayout.lensLine(r)?.removePrefix("Lens ") ?: (r.camera.focalLengthMm?.let { String.format(Locale.ROOT, "%.1f mm", it) } ?: Units.NONE), false))
                add(Triple("Exposure", exposure(r), false))
                add(Triple("Image", "${r.image.uprightWidthPx} x ${r.image.uprightHeightPx} px", false))
                add(Triple("Phone", r.device?.label ?: Units.NONE, false))
                add(Triple("File", r.originalFilename, false))
            },
        )
        cols.forEachIndexed { i, (title, rows) ->
            val x = M + i * (colW + gap)
            p.stroke(INK); p.lineWidth(0.75); p.rect(x, y, colW, boxH)
            boxTitle(p, x, y, colW, title)
            var ry = y + 24.0
            for ((label, value, warn) in rows) {
                if (ry > y + boxH - 3) break
                ry = row(p, x + 4, ry, colW - 8, label, value, labelW = 46.0, size = 7.8, warn = warn)
            }
        }
        y += boxH + gap

        // Notes | location map | orientation diagrams.
        val lowH = bottom - y
        val mapS = min(lowH, w * 0.33)
        val diagW = 150.0
        val notesW = w - mapS - diagW - 2 * gap
        p.stroke(INK); p.lineWidth(0.75); p.rect(M, y, notesW, lowH)
        boxTitle(p, M, y, notesW, "NOTES AND RESULTS")
        notes(p, r, o, M + 4, y + 24, notesW - 8, y + lowH - 4)
        val mx = M + notesW + gap
        val here = latLon(r)
        if (here != null) {
            val near = (listOfNotNull(r.target) + r.points).filter { abs(it.horizontalRangeM) < 3000 }.map { it.latitude to it.longitude }
            val span = max(70.0, (l.horizontalAccuracyM ?: 0.0) * 4)
            val f = MapFrame.fit(mx, y + 13, mapS, lowH - 13, listOf(here) + near, span, margin = 0.18, dpi = 200.0)
            drawMap(p, c, f, MapKind.PHOTO, focus = r)
        } else {
            p.fill(PAPER); p.rect(mx, y + 13, mapS, lowH - 13, fill = true, stroke = false)
            p.stroke(INK); p.lineWidth(0.75); p.rect(mx, y, mapS, lowH)
            p.fill(MUTED); p.textCenter(mx + mapS / 2, y + lowH / 2 + 6, "No position recorded", 7.5)
        }
        boxTitle(p, mx, y, mapS, "LOCATION MAP")
        val dx = mx + mapS + gap
        p.stroke(INK); p.lineWidth(0.75); p.rect(dx, y, diagW, lowH)
        boxTitle(p, dx, y, diagW, "PLAN AND SIDE VIEW")
        val half = (lowH - 13) / 2
        planView(p, r, o, dx + diagW / 2, y + 13 + half / 2 + 2, min(30.0, half / 2 - 12))
        sideView(p, r, o, dx + 10, y + 13 + half + 4, diagW - 20, half - 14)

        if (signOff) signOffLines(p, o, r, bottom + 8)
        footer(p, c, sheet, "photo ${r.captureId.take(8)}", r)
        p.end()
    }

    private fun notes(p: PdfPage, r: CaptureRecord, o: SurveyReportOptions, x: Double, y0: Double, w: Double, yMax: Double) {
        var y = y0
        val lh = 10.2
        val lines = ArrayList<Pair<String, Int>>()      // text, colour
        r.user.notes?.takeIf { it.isNotBlank() }?.let { n -> PdfText.wrap(n, 8.3, w).forEach { lines += it to INK } }
        if (r.user.tags.isNotEmpty()) PdfText.wrap("Tags: " + r.user.tags.joinToString(", "), 8.3, w).forEach { lines += it to GREY }
        r.user.featureName?.let { PdfText.wrap("Feature: $it", 8.3, w).forEach { s -> lines += s to GREY } }
        r.user.featureId?.let { id -> o.siteLines(id).forEach { t -> PdfText.wrap(t, 8.3, w).forEach { s -> lines += s to (if (t.startsWith("Hazards")) WARN else INK) } } }
        val results = resultLines(r, o)
        if (lines.isEmpty() && results.isEmpty()) lines += "No notes." to GREY
        for ((t, warn) in results) PdfText.wrap(t, 8.3, w).forEach { lines += it to (if (warn) WARN else ACCENT) }
        val room = floor((yMax - y0) / lh).toInt().coerceAtLeast(1)
        val shown = if (lines.size > room) lines.take(room - 1) + ("... more in the photo's record" to GREY) else lines
        for ((t, c) in shown) { p.fill(c); p.text(x, y, PdfText.fit(t, 8.3, w), 8.3); y += lh }
    }

    private fun planView(p: PdfPage, r: CaptureRecord, o: SurveyReportOptions, cx: Double, cy: Double, rad: Double) {
        p.stroke(0x999999); p.lineWidth(0.5); p.circle(cx, cy, rad)
        for (d in 0 until 360 step 30) {
            val (x1, y1) = at(cx, cy, d.toDouble(), rad); val (x2, y2) = at(cx, cy, d.toDouble(), rad - if (d % 90 == 0) 6 else 3)
            p.line(x1, y1, x2, y2)
        }
        p.fill(INK)
        p.textCenter(cx, cy - rad - 3, "N", 7.5, bold = true)
        p.textCenter(cx, cy + rad + 8, "S", 6.5); p.text(cx + rad + 3, cy + 2.5, "E", 6.5); p.textRight(cx - rad - 3, cy + 2.5, "W", 6.5)
        val b = bearing(r, o.northReference)
        if (b == null) { p.fill(GREY); p.textCenter(cx, cy + 3, "no bearing", 7.0); return }
        val half = (r.camera.horizontalFovDeg ?: 60.0) / 2
        val pts = ArrayList<Pair<Double, Double>>()
        pts += cx to cy
        var a = b.first - half
        while (a <= b.first + half + 0.01) { pts += at(cx, cy, a, rad * 0.92); a += 5.0 }
        pts += at(cx, cy, b.first + half, rad * 0.92)
        p.fill(CONE); p.stroke(CONE_EDGE); p.lineWidth(0.5)
        if (r.camera.horizontalFovDeg == null) p.dash(2.0, 2.0)
        p.polyline(pts, close = true, fill = true, stroke = true); p.solid()
        val (ex, ey) = at(cx, cy, b.first, rad)
        p.stroke(INK); p.lineWidth(1.0); p.line(cx, cy, ex, ey)
        p.fill(INK); p.circle(cx, cy, 2.0, fill = true, stroke = false)
        p.fill(GREY); p.textCenter(cx, cy + rad + 17, Units.formatBearing(b.first) + " " + b.second, 6.3)
    }

    private fun sideView(p: PdfPage, r: CaptureRecord, o: SurveyReportOptions, x: Double, y: Double, w: Double, h: Double) {
        val cy = y + h / 2; val cx = x + 6
        val e = r.orientation.elevationCorrectedDeg
        if (e == null) {
            p.stroke(0x999999); p.lineWidth(0.5); p.dash(3.0, 2.0); p.line(x, cy, x + w, cy); p.solid()
            p.fill(GREY); p.textCenter(x + w / 2, cy + 12, "no elevation", 7.0); return
        }
        val len = min(w - 12, h * 1.2)
        fun ray(deg: Double) = (cx + len * cos(Math.toRadians(deg))) to (cy - len * sin(Math.toRadians(deg)))
        p.save(); p.clip(x, y, w, h)
        r.camera.verticalFovDeg?.let { v ->
            val pts = ArrayList<Pair<Double, Double>>()
            pts += cx to cy
            var a = e - v / 2
            while (a <= e + v / 2 + 0.01) { pts += ray(a.coerceIn(-89.0, 89.0)); a += 4.0 }
            p.fill(CONE); p.stroke(CONE_EDGE); p.lineWidth(0.5); p.polyline(pts, close = true, fill = true, stroke = true)
        }
        p.stroke(0x777777); p.lineWidth(0.5); p.dash(3.0, 2.0); p.line(x, cy, x + w, cy); p.solid()
        val (ex, ey) = ray(e.coerceIn(-89.0, 89.0))
        p.stroke(INK); p.lineWidth(1.0); p.line(cx, cy, ex, ey)
        p.restore()
        p.fill(INK); p.circle(cx, cy, 2.0, fill = true, stroke = false)
        p.fill(GREY); p.textRight(x + w, cy - 2.5, "level", 6.0)
        p.fill(GREY); p.textCenter(x + w / 2, y + h + 8, "elevation " + Units.formatElevation(e, o.gradeMode), 6.3)
    }

    private fun signOffLines(p: PdfPage, o: SurveyReportOptions, r: CaptureRecord, y: Double) {
        val w = contentWidth(o)
        val name = surveyorOf(o, r)
        val colW = w / 2
        p.stroke(0x777777); p.lineWidth(0.5)
        listOf("Prepared by" to name, "Checked by" to null).forEachIndexed { i, (label, who) ->
            val x = M + i * colW
            p.fill(GREY); p.text(x, y + 8, label, 7.0, bold = true)
            if (who != null) { p.fill(INK); fitText(p, x + 48, y + 8, who, 8.0, colW - 170) }
            p.fill(GREY); p.text(x, y + 22, "Signature", 6.5); p.line(x + 48, y + 23, x + colW - 110, y + 23)
            p.text(x + colW - 100, y + 22, "Date", 6.5); p.line(x + colW - 80, y + 23, x + colW - 12, y + 23)
        }
    }

    // ---------------------------------------------------------------- compact and contact sheets

    private fun compactSheet(c: Ctx, group: List<CaptureRecord>, imgs: List<PdfImage?>) {
        val o = c.o; val w = contentWidth(o)
        val labels = group.mapNotNull { PhotoNumbers.label(it) }
        val p = beginPage(c, o.title, jobLine(o, group[0]), if (labels.size > 1) "${labels.first()}, ${labels.last()}" else labels.firstOrNull() ?: "", localTime(group[0]).take(10))
        val sheet = c.next()
        val top = bodyTop(); val gap = 10.0
        val cellH = (bodyBottom(o) - top - gap) / 2
        group.forEachIndexed { i, r ->
            val y = top + i * (cellH + gap)
            p.fill(LIGHT); p.stroke(INK); p.lineWidth(0.75); p.rect(M, y, w, 16.0, fill = true, stroke = true)
            p.fill(INK); fitText(p, M + 5, y + 11.5, PhotoNumbers.displayName(r), 9.5, w * 0.7, bold = true)
            p.fill(GREY); p.textRight(M + w - 5, y + 11.5, localTime(r), 8.0)
            val photoW = w * 0.58; val ph = cellH - 22
            photo(p, imgs[i], M, y + 20, photoW, ph)
            val x = M + photoW + 8; val cw = w - photoW - 8
            var ry = y + 32.0
            val u = o.units
            val rows = buildList {
                add(Triple("Lat, lon", position(r, CoordMode.DECIMAL) ?: "not recorded", r.location.latitude == null))
                if (o.coordMode != CoordMode.DECIMAL) position(r, o.coordMode)?.let { add(Triple(modeLabel(o.coordMode), it, false)) }
                add(Triple("Accuracy", accuracy(r, u) + if (r.location.isLastKnown) " (last known)" else "", r.location.isLastKnown))
                add(Triple("Altitude", altitude(r, u), false))
                add(Triple("Bearing", bearingText(r, o), r.validity.bearing == "STALE"))
                add(Triple("Elevation", Units.formatElevation(r.orientation.elevationCorrectedDeg, o.gradeMode), false))
                add(Triple("Lens", OverlayLayout.lensLine(r)?.removePrefix("Lens ") ?: Units.NONE, false))
            }
            for ((label, value, warn) in rows) ry = row(p, x, ry, cw, label, value, labelW = 46.0, size = 8.0, warn = warn)
            ry += 4
            val text = listOfNotNull(r.user.notes?.takeIf { it.isNotBlank() }) + resultLines(r, o).map { it.first }
            val room = floor((y + 20 + ph - ry) / 10.0).toInt()
            if (room > 0 && text.isNotEmpty()) {
                val lines = PdfText.wrap(text.joinToString("\n"), 8.0, cw, maxLines = room)
                p.fill(INK); lines.forEach { p.text(x, ry, it, 8.0); ry += 10.0 }
            }
        }
        footer(p, c, sheet)
        p.end()
    }

    private fun contactSheet(c: Ctx, group: List<CaptureRecord>, imgs: List<PdfImage?>) {
        val o = c.o; val w = contentWidth(o)
        val labels = group.mapNotNull { PhotoNumbers.label(it) }
        val p = beginPage(c, o.title, jobLine(o, group[0]), if (labels.size > 1) "${labels.first()} to ${labels.last()}" else labels.firstOrNull() ?: "", localTime(group[0]).take(10))
        val sheet = c.next()
        val top = bodyTop(); val gap = 10.0
        val cellW = (w - gap) / 2; val cellH = (bodyBottom(o) - top - 2 * gap) / 3
        group.forEachIndexed { i, r ->
            val x = M + (i % 2) * (cellW + gap); val y = top + (i / 2) * (cellH + gap)
            val ph = cellH - 40
            photo(p, imgs[i], x, y, cellW, ph)
            var ty = y + ph + 11
            p.fill(INK); fitText(p, x, ty, PhotoNumbers.displayName(r), 8.5, cellW, bold = true); ty += 10
            p.fill(GREY)
            fitText(p, x, ty, localTime(r) + "   " + bearingText(r, o).substringBefore(" (") + "   " + Units.formatElevation(r.orientation.elevationCorrectedDeg, o.gradeMode), 7.5, cellW); ty += 9.5
            fitText(p, x, ty, (position(r, o.coordMode) ?: "no position") + "   " + accuracy(r, o.units), 7.5, cellW)
        }
        footer(p, c, sheet)
        p.end()
    }

    // ---------------------------------------------------------------- methods and notes

    private fun methods(c: Ctx) {
        val o = c.o; val w = contentWidth(o); val rs = c.all
        val p = beginPage(c, o.title, jobLine(o, rs.first()), "Methods and notes", "How the values in this report were obtained")
        val sheet = c.next()
        val providers = rs.mapNotNull { it.location.provider?.lowercase() }.distinct()
        val sensors = rs.mapNotNull { it.orientation.sensorType }.distinct().map { it.removePrefix("TYPE_").lowercase().replace('_', ' ') + " sensor" }
        val decl = rs.mapNotNull { it.orientation.declinationSource }.distinct().map { if (it == "GeomagneticField") "the phone's built-in world magnetic model" else it }
        val phones = rs.mapNotNull { it.device?.label }.distinct()
        val apps = rs.map { "${it.app.name} ${it.app.version}" }.distinct()
        val grounds = rs.mapNotNull { ground(it, c.extras)?.source }.distinctBy { it.id }
        val sections = listOfNotNull(
            "Photographs" to "Each photograph was taken with ${apps.joinToString(", ")}" + (if (phones.isNotEmpty()) " on ${phones.joinToString(", ")}" else "") +
                ". The measurements on each sheet come from the record the app saved with that photograph when it was taken; the photo id in each sheet's footer identifies that record. Photographs in this report are reduced in size; the original files are unchanged.",
            "Positions" to "Positions are latitude and longitude on the WGS84 datum, as reported by the phone's location service" +
                (if (providers.isNotEmpty()) " (provider: ${providers.joinToString(", ")})" else "") +
                ". The accuracy shown is the phone's own estimate: the radius within which the true position lies with about 68% confidence. Heights marked MSL are above mean sea level as provided by the phone; heights marked ellipsoid are above the WGS84 ellipsoid and can differ from sea-level heights by tens of metres.",
            "Directions" to "Bearings and the camera's elevation angle come from the phone's orientation sensors" + (if (sensors.isNotEmpty()) " (${sensors.joinToString(", ")})" else "") +
                ", corrected by any calibration offsets shown on the sheet. True bearings add the magnetic declination recorded with each photo" + (if (decl.isNotEmpty()) " (source: ${decl.joinToString(", ")})" else "") +
                ". Phone compasses are affected by nearby steel, vehicles and electrical equipment; the compass accuracy reported by the phone is listed on every sheet.",
            "Estimates" to "Targets, tapped points and heights are calculations from the measured angles, the position and (where available) elevation data. They are labelled ESTIMATED with their uncertainty and are not measurements.",
            "Maps" to "Maps are drawn in Web Mercator with north up; scales are correct near the centre of each map. " +
                (if (c.basemapSources.isNotEmpty()) "Map backgrounds: ${c.basemapSources.joinToString("; ")}. Map imagery may be older than the survey."
                else "No map imagery was stored on the phone for this area, so maps show positions on a plain grid."),
            if (grounds.isNotEmpty()) "Ground heights" to "Ground heights under the photos come from elevation data stored on the phone: " +
                grounds.joinToString("; ") { "${it.label} (${it.surface.label}, ${String.format(Locale.ROOT, "%.0f", it.resolutionM)} m grid, ${it.verticalInfo})" } + "." else null,
            if (c.extras.tracks.isNotEmpty()) "GPS tracks" to "Tracks are the GPS fixes the app recorded while the survey was under way, shown as recorded; pauses are drawn as breaks." else null,
            "Limitations" to "This is a photographic record made with a phone's own sensors. Positions, directions and heights carry the uncertainties stated with them. It is not a boundary, cadastral or engineering survey, and it should not be used where those are required.",
        )
        var y = bodyTop()
        for ((title, text) in sections) {
            if (y > bodyBottom(o) - 40) break
            y = heading(p, M, y, w, title)
            for (line in PdfText.wrap(text, 8.6, w)) { p.fill(INK); p.text(M, y + 4, line, 8.6); y += 11.2 }
            y += 10
        }
        footer(p, c, sheet)
        p.end()
    }
}
