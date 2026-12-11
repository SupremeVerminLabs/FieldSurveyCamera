package com.fieldsurvey.core

import java.io.OutputStream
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
    /** Cover page with the site plot and an index table, for reports of more than one photo. */
    val includeCover: Boolean = true,
    /** Blank "Prepared by / Checked by" lines on each full sheet, for signing on paper. */
    val includeSignOff: Boolean = true,
    /** When the report was made, already formatted in the user's time zone, e.g. "2026-12-11 09:30". */
    val generatedLocal: String = "",
    /** e.g. "Field Survey Camera 1.4.0". */
    val appLabel: String = "Field Survey Camera",
)

/** Supplies each photo as an upright JPEG no larger than [maxPx] on its longest side; null when the file is missing. */
fun interface SurveyPhotoSource {
    fun uprightJpeg(record: CaptureRecord, maxPx: Int): ByteArray?
}

class SurveyReportCancelled : RuntimeException("Survey PDF cancelled")

/**
 * An engineering-style photo survey as a PDF: an optional cover page (job details and a plan of where each photo was taken),
 * an index table, then one sheet per photo (or 2 or 6 photos per page). Everything shown is from the photo's own record;
 * computed results are labelled ESTIMATED with their uncertainty.
 */
object SurveyReport {
    private const val M = 36.0                 // page margin
    private const val HEADER_H = 46.0
    private const val INK = 0x000000
    private const val GREY = 0x555555
    private const val LIGHT = 0xE6EAEE
    private const val PHOTO_BG = 0xF2F2F2
    private const val ACCENT = 0x1F3A5F
    private const val CONE = 0xF6C776
    private const val WARN = 0xB03A2E

    data class Plan(val coverPages: Int, val indexPages: Int, val photoPages: Int) {
        val total: Int get() = coverPages + indexPages + photoPages
    }

    /** Report order: oldest first (photo numbers follow time within a project). */
    fun order(records: List<CaptureRecord>): List<CaptureRecord> =
        records.sortedWith(compareBy<CaptureRecord>({ it.time.epochMs }, { it.originalFilename }))

    private fun indexRowsPerPage(o: SurveyReportOptions): Int = floor((bodyBottom(o) - bodyTop() - 18.0) / 13.0).toInt()

    fun plan(count: Int, o: SurveyReportOptions): Plan {
        val cover = o.includeCover && count > 1
        val index = if (cover) ceil(count / indexRowsPerPage(o).toDouble()).toInt() else 0
        return Plan(if (cover) 1 else 0, index, ceil(count / o.layout.perPage.toDouble()).toInt())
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

    /**
     * Writes the report to [out] (not closed). [progress] is called after each photo with (done, total); return false to cancel,
     * which throws [SurveyReportCancelled]. Returns the number of pages.
     */
    fun write(
        out: OutputStream, records0: List<CaptureRecord>, o: SurveyReportOptions, photos: SurveyPhotoSource,
        progress: (Int, Int) -> Boolean = { _, _ -> true },
    ): Int {
        require(records0.isNotEmpty()) { "no photos" }
        val records = order(records0)
        val plan = plan(records.size, o)
        val pdf = PdfWriter(out)
        var sheet = 0
        fun next(): Int = ++sheet
        if (plan.coverPages > 0) {
            cover(pdf, records, o, next(), plan.total)
            val per = indexRowsPerPage(o)
            records.chunked(per).forEachIndexed { i, chunk -> index(pdf, chunk, i * per, records.size, o, next(), plan.total) }
        }
        var done = 0
        for (group in records.chunked(o.layout.perPage)) {
            val imgs = group.map { r ->
                val img = photos.uprightJpeg(r, o.layout.photoMaxPx)?.let { b -> runCatching { pdf.addJpeg(b) }.getOrNull() }
                done++
                if (!progress(done, records.size)) throw SurveyReportCancelled()
                img
            }
            val page = pdf.beginPage(o.pageSize.widthPt, o.pageSize.heightPt)
            val n = next()
            when (o.layout) {
                SurveyLayout.FULL -> fullSheet(page, group[0], imgs[0], o, n, plan.total)
                SurveyLayout.COMPACT -> compactSheet(page, group, imgs, o, n, plan.total)
                SurveyLayout.CONTACT -> contactSheet(page, group, imgs, o, n, plan.total)
            }
            page.end()
        }
        pdf.finish(title = reportTitle(records, o), author = o.surveyor?.takeIf { it.isNotBlank() }, creator = o.appLabel)
        return pdf.pageCount
    }

    private fun reportTitle(records: List<CaptureRecord>, o: SurveyReportOptions) =
        if (records.size == 1) "${o.title}: ${PhotoNumbers.displayName(records[0])}" else o.title

    // ---------------------------------------------------------------- shared pieces

    private fun bodyTop() = M + HEADER_H + 8.0
    private fun bodyBottom(o: SurveyReportOptions) = o.pageSize.heightPt - M - 4.0
    private fun contentWidth(o: SurveyReportOptions) = o.pageSize.widthPt - 2 * M

    private fun jobLine(o: SurveyReportOptions, r: CaptureRecord?): String {
        val project = o.project?.takeIf { it.isNotBlank() } ?: r?.user?.project?.takeIf { it.isNotBlank() }
        val job = o.jobNumber?.takeIf { it.isNotBlank() } ?: r?.user?.jobNumber
        val who = o.surveyor?.takeIf { it.isNotBlank() } ?: r?.user?.surveyor
        val org = o.organization?.takeIf { it.isNotBlank() } ?: r?.user?.organization
        return listOfNotNull(project?.let { "Project $it" }, job?.let { "Job $it" },
            who?.let { "Surveyor $it" + (org?.let { o2 -> " ($o2)" } ?: "") } ?: org).joinToString("   ·   ")
    }

    private fun header(p: PdfPage, o: SurveyReportOptions, title: String, sub: String, big: String, small: String) {
        val w = contentWidth(o)
        p.stroke(INK); p.lineWidth(1.0)
        p.fill(ACCENT); p.rect(M, M, 5.0, HEADER_H, fill = true, stroke = false)
        p.rect(M, M, w, HEADER_H)
        val bigW = if (big.isEmpty()) 0.0 else PdfText.width(big, 18.0, true) + 12
        val smallW = PdfText.width(small, 8.0)
        val leftW = w - 16 - max(bigW, smallW + 12)
        p.fill(ACCENT); fitText(p, M + 12, M + 19, title, 13.0, leftW, bold = true)
        p.fill(GREY); fitText(p, M + 12, M + 35, sub, 8.5, leftW)
        p.fill(INK); if (big.isNotEmpty()) p.textRight(M + w - 8, M + 22, big, 18.0, bold = true)
        p.fill(GREY); p.textRight(M + w - 8, M + 37, small, 8.0)
    }

    private fun footer(p: PdfPage, o: SurveyReportOptions, sheet: Int, total: Int, extra: String? = null) {
        val y = o.pageSize.heightPt - M + 14
        p.stroke(0xAAAAAA); p.lineWidth(0.5); p.line(M, y - 9, M + contentWidth(o), y - 9)
        val left = listOfNotNull(o.appLabel, o.generatedLocal.takeIf { it.isNotBlank() }?.let { "generated $it" }, extra).joinToString("   ·   ")
        p.fill(GREY); fitText(p, M, y, left, 7.0, contentWidth(o) - 90)
        p.fill(INK); p.textRight(M + contentWidth(o), y, "Sheet $sheet of $total", 7.5, bold = true)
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

    private fun bearingText(r: CaptureRecord, o: SurveyReportOptions): String =
        bearing(r, o.northReference)?.let { (b, n) -> Units.formatBearing(b) + " " + Angles.cardinal16(b) + " ($n)" + flag(r.validity.bearing) } ?: Units.NONE

    fun position(r: CaptureRecord, mode: CoordMode): String? {
        val lat = r.location.latitude ?: return null; val lon = r.location.longitude ?: return null
        return CoordFormat.format(mode, lat, lon)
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

    // ---------------------------------------------------------------- full sheet

    private fun fullSheet(p: PdfPage, r: CaptureRecord, img: PdfImage?, o: SurveyReportOptions, sheet: Int, total: Int) {
        val w = contentWidth(o)
        header(p, o, o.title, jobLine(o, r), PhotoNumbers.label(r) ?: "", localTime(r))
        var y = bodyTop()
        val bottom = bodyBottom(o) - if (o.includeSignOff) 34.0 else 0.0
        val photoH = min(345.0, (bottom - y) * 0.52)
        photo(p, img, M, y, w, photoH)
        y += photoH + 13
        p.fill(INK); fitText(p, M, y, r.user.title?.takeIf { it.isNotBlank() } ?: r.originalFilename, 10.5, w * 0.62, bold = true)
        p.fill(GREY); p.textRight(M + w, y, "Facing " + bearingText(r, o).substringBefore(" (") + ", elevation " + Units.formatElevation(r.orientation.elevationCorrectedDeg, o.gradeMode), 9.0)
        y += 7

        // Three data boxes.
        val gap = 6.0; val colW = (w - 2 * gap) / 3; val boxH = 116.0
        val l = r.location; val or = r.orientation; val u = o.units
        val cols = listOf(
            "LOCATION (WGS84)" to buildList {
                val pos = position(r, CoordMode.DECIMAL)
                add(Triple("Lat, lon", pos ?: "not recorded", pos == null))
                if (o.coordMode != CoordMode.DECIMAL) position(r, o.coordMode)?.let { add(Triple(modeLabel(o.coordMode), it, false)) }
                add(Triple("Accuracy", accuracy(r, u), false))
                add(Triple("Altitude", altitude(r, u), false))
                add(Triple("Fix", fixText(r), l.isLastKnown))
                if (l.satellitesUsed != null) add(Triple("Satellites", "${l.satellitesUsed} used" + (l.satellitesInView?.let { " of $it" } ?: ""), false))
                if (l.isMock == true) add(Triple("Source", "MOCK location", true))
            },
            "DIRECTION" to buildList {
                add(Triple("Bearing", bearingText(r, o), r.validity.bearing == "STALE"))
                add(Triple("Magnetic", Units.formatBearing(or.magneticBearingCorrectedDeg), false))
                add(Triple("Declination", or.declinationDeg?.let { String.format(Locale.ROOT, "%+.1f°", it) } ?: Units.NONE, false))
                add(Triple("Elevation", Units.formatElevation(or.elevationCorrectedDeg, o.gradeMode) + flag(r.validity.elevation), false))
                add(Triple("Roll", Units.formatElevation(or.rollCorrectedDeg, GradeMode.DEGREES) + flag(r.validity.roll), false))
                add(Triple("Compass", or.sensorAccuracyLabel?.lowercase() ?: Units.NONE, or.sensorAccuracyLabel?.uppercase()?.let { it == "LOW" || it == "UNRELIABLE" } == true))
                val k = r.calibration.offsetsAtCapture
                add(Triple("Calibration", if (k.isIdentity) "none applied" else String.format(Locale.ROOT, "hdg %+.1f°, elev %+.1f°", k.headingDeg, k.elevationDeg), r.calibration.modifiedAfterCapture))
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

        // Notes and results beside the plan and side views.
        val diagW = 220.0; val notesW = w - diagW - gap; val lowH = bottom - y
        p.stroke(INK); p.lineWidth(0.75); p.rect(M, y, notesW, lowH)
        boxTitle(p, M, y, notesW, "NOTES AND RESULTS")
        notes(p, r, o, M + 4, y + 24, notesW - 8, y + lowH - 4)
        val dx = M + notesW + gap
        p.stroke(INK); p.rect(dx, y, diagW, lowH)
        boxTitle(p, dx, y, diagW, "PLAN AND SIDE VIEW")
        planView(p, r, o, dx + 58, y + 13 + (lowH - 13) / 2 + 2, min(42.0, (lowH - 13) / 2 - 16))
        sideView(p, r, o, dx + 118, y + 22, diagW - 124, lowH - 30)

        if (o.includeSignOff) signOff(p, o, r, bottom + 8)
        footer(p, o, sheet, total, "photo ${r.captureId.take(8)}")
    }

    private fun notes(p: PdfPage, r: CaptureRecord, o: SurveyReportOptions, x: Double, y0: Double, w: Double, yMax: Double) {
        var y = y0
        val lh = 10.2
        val lines = ArrayList<Pair<String, Int>>()      // text, colour
        r.user.notes?.takeIf { it.isNotBlank() }?.let { n -> PdfText.wrap(n, 8.3, w).forEach { lines += it to INK } }
        if (r.user.tags.isNotEmpty()) lines += "Tags: " + r.user.tags.joinToString(", ") to GREY
        r.user.featureName?.let { lines += "Feature: $it" to GREY }
        val results = resultLines(r, o)
        if (lines.isEmpty() && results.isEmpty()) lines += "No notes." to GREY
        for ((t, warn) in results) PdfText.wrap(t, 8.3, w).forEach { lines += it to (if (warn) WARN else ACCENT) }
        val room = floor((yMax - y0) / lh).toInt().coerceAtLeast(1)
        val shown = if (lines.size > room) lines.take(room - 1) + ("... more in the photo's record in the app" to GREY) else lines
        for ((t, c) in shown) { p.fill(c); p.text(x, y, t, 8.3); y += lh }
    }

    /** Point at [bearing] degrees clockwise from up, distance [r] from (cx, cy). */
    private fun at(cx: Double, cy: Double, bearing: Double, r: Double): Pair<Double, Double> {
        val a = Math.toRadians(bearing)
        return (cx + r * sin(a)) to (cy - r * cos(a))
    }

    private fun planView(p: PdfPage, r: CaptureRecord, o: SurveyReportOptions, cx: Double, cy: Double, rad: Double) {
        p.stroke(0x999999); p.lineWidth(0.5); p.circle(cx, cy, rad)
        for (d in 0 until 360 step 30) {
            val (x1, y1) = at(cx, cy, d.toDouble(), rad); val (x2, y2) = at(cx, cy, d.toDouble(), rad - if (d % 90 == 0) 6 else 3)
            p.line(x1, y1, x2, y2)
        }
        p.fill(INK)
        p.textCenter(cx, cy - rad - 4, "N", 8.0, bold = true)
        p.textCenter(cx, cy + rad + 10, "S", 7.0); p.text(cx + rad + 3, cy + 2.5, "E", 7.0); p.textRight(cx - rad - 3, cy + 2.5, "W", 7.0)
        val b = bearing(r, o.northReference)
        if (b == null) { p.fill(GREY); p.textCenter(cx, cy + 3, "no bearing", 7.0); return }
        val half = (r.camera.horizontalFovDeg ?: 60.0) / 2
        val pts = ArrayList<Pair<Double, Double>>()
        pts += cx to cy
        var a = b.first - half
        while (a <= b.first + half + 0.01) { pts += at(cx, cy, a, rad * 0.92); a += 5.0 }
        pts += at(cx, cy, b.first + half, rad * 0.92)
        p.fill(CONE); p.stroke(0xC98A1C); p.lineWidth(0.5)
        if (r.camera.horizontalFovDeg == null) p.dash(2.0, 2.0)
        p.polyline(pts, close = true, fill = true, stroke = true); p.solid()
        val (ex, ey) = at(cx, cy, b.first, rad)
        p.stroke(INK); p.lineWidth(1.0); p.line(cx, cy, ex, ey)
        p.fill(INK); p.circle(cx, cy, 2.0, fill = true, stroke = false)
        r.target?.let { t ->
            val tr = rad * 0.75
            val (tx, ty) = at(cx, cy, b.first, tr)
            p.fill(WARN); p.circle(tx, ty, 2.2, fill = true, stroke = false)
        }
        p.fill(GREY); p.textCenter(cx, cy + rad + 19, Units.formatBearing(b.first) + " " + b.second, 6.5)
    }

    private fun sideView(p: PdfPage, r: CaptureRecord, o: SurveyReportOptions, x: Double, y: Double, w: Double, h: Double) {
        val cy = y + h / 2; val cx = x + 6
        val e = r.orientation.elevationCorrectedDeg
        if (e == null) {
            p.stroke(0x999999); p.lineWidth(0.5); p.dash(3.0, 2.0); p.line(x, cy, x + w, cy); p.solid()
            p.fill(GREY); p.textCenter(x + w / 2, cy + 12, "no elevation", 7.0); return
        }
        val len = w - 12
        fun ray(deg: Double) = (cx + len * cos(Math.toRadians(deg))) to (cy - len * sin(Math.toRadians(deg)))
        r.camera.verticalFovDeg?.let { v ->
            val pts = ArrayList<Pair<Double, Double>>()
            pts += cx to cy
            var a = e - v / 2
            while (a <= e + v / 2 + 0.01) { pts += ray(a.coerceIn(-89.0, 89.0)); a += 4.0 }
            p.fill(CONE); p.stroke(0xC98A1C); p.lineWidth(0.5); p.polyline(pts, close = true, fill = true, stroke = true)
        }
        p.stroke(0x777777); p.lineWidth(0.5); p.dash(3.0, 2.0); p.line(x, cy, x + w, cy); p.solid()
        p.fill(GREY); p.text(cx + 2, cy + 8, "level", 6.0)
        val (ex, ey) = ray(e.coerceIn(-89.0, 89.0))
        p.stroke(INK); p.lineWidth(1.0); p.line(cx, cy, ex, ey)
        p.fill(INK); p.circle(cx, cy, 2.0, fill = true, stroke = false)
        p.fill(GREY); p.textCenter(x + w / 2, y + h - 2, "elevation " + Units.formatElevation(e, o.gradeMode), 6.5)
    }

    private fun signOff(p: PdfPage, o: SurveyReportOptions, r: CaptureRecord, y: Double) {
        val w = contentWidth(o)
        val name = o.surveyor?.takeIf { it.isNotBlank() } ?: r.user.surveyor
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

    private fun compactSheet(p: PdfPage, group: List<CaptureRecord>, imgs: List<PdfImage?>, o: SurveyReportOptions, sheet: Int, total: Int) {
        val w = contentWidth(o)
        header(p, o, o.title, jobLine(o, group[0]), group.mapNotNull { PhotoNumbers.label(it) }.let { if (it.size > 1) "${it.first()} and ${it.last()}" else it.firstOrNull() ?: "" }, localTime(group[0]).take(10))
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
        footer(p, o, sheet, total)
    }

    private fun contactSheet(p: PdfPage, group: List<CaptureRecord>, imgs: List<PdfImage?>, o: SurveyReportOptions, sheet: Int, total: Int) {
        val w = contentWidth(o)
        val labels = group.mapNotNull { PhotoNumbers.label(it) }
        header(p, o, o.title, jobLine(o, group[0]), if (labels.size > 1) "${labels.first()} to ${labels.last()}" else labels.firstOrNull() ?: "", localTime(group[0]).take(10))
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
        footer(p, o, sheet, total)
    }

    // ---------------------------------------------------------------- cover and index

    private fun cover(pdf: PdfWriter, records: List<CaptureRecord>, o: SurveyReportOptions, sheet: Int, total: Int) {
        val p = pdf.beginPage(o.pageSize.widthPt, o.pageSize.heightPt)
        val w = contentWidth(o)
        val first = records.first(); val last = records.last()
        header(p, o, o.title, jobLine(o, first), "${records.size} photos", "Cover and site plan")
        var y = bodyTop() + 6
        val d1 = localTime(first).take(10); val d2 = localTime(last).take(10)
        val nums = records.mapNotNull { PhotoNumbers.label(it) }
        val fields = listOfNotNull(
            "Project" to (o.project?.takeIf { it.isNotBlank() } ?: first.user.project ?: Units.NONE),
            "Job or reference" to (o.jobNumber?.takeIf { it.isNotBlank() } ?: first.user.jobNumber ?: Units.NONE),
            "Surveyor" to (o.surveyor?.takeIf { it.isNotBlank() } ?: first.user.surveyor ?: Units.NONE),
            "Organisation" to (o.organization?.takeIf { it.isNotBlank() } ?: first.user.organization ?: Units.NONE),
            "Dates" to (if (d1 == d2) d1 else "$d1 to $d2"),
            "Photos" to ("${records.size}" + if (nums.isNotEmpty()) "  (${nums.first()} to ${nums.last()})" else ""),
            "Coordinates" to "${modeLabel(o.coordMode)}, WGS84",
            "Bearings" to (if (o.northReference == NorthReference.TRUE) "from true north" else "from magnetic north") + ", degrees clockwise",
            "Units" to if (o.units == UnitSystem.METRIC) "metres" else "feet",
        )
        val colW = w / 2
        fields.forEachIndexed { i, (k, v) ->
            val x = M + (i % 2) * colW; val yy = y + (i / 2) * 15.0
            p.fill(GREY); p.text(x, yy, k, 7.0, bold = true)
            p.fill(INK); fitText(p, x + 80, yy, v, 9.0, colW - 88)
        }
        y += ((fields.size + 1) / 2) * 15.0 + 2
        o.siteNote?.takeIf { it.isNotBlank() }?.let { note ->
            val lines = PdfText.wrap(note, 8.5, w - 8, maxLines = 6)
            p.stroke(INK); p.lineWidth(0.75); p.rect(M, y, w, 17.0 + lines.size * 10.5)
            boxTitle(p, M, y, w, "SITE NOTE")
            p.fill(INK); lines.forEachIndexed { i, s -> p.text(M + 4, y + 24 + i * 10.5, s, 8.5) }
            y += 17.0 + lines.size * 10.5 + 8
        }
        val bottom = bodyBottom(o)
        p.stroke(INK); p.lineWidth(0.75); p.rect(M, y, w, bottom - y)
        boxTitle(p, M, y, w, "WHERE EACH PHOTO WAS TAKEN (plan, north up)")
        sitePlot(p, records, o, M, y + 13, w, bottom - y - 13)
        footer(p, o, sheet, total)
        p.end()
    }

    /** Rounds down to 1, 2 or 5 times a power of ten. */
    fun niceLength(v: Double): Double {
        if (v <= 0) return 1.0
        val e = 10.0.pow(floor(log10(v)))
        val f = v / e
        return e * when { f >= 5 -> 5.0; f >= 2 -> 2.0; else -> 1.0 }
    }

    private fun sitePlot(p: PdfPage, records: List<CaptureRecord>, o: SurveyReportOptions, x: Double, y: Double, w: Double, h: Double) {
        val placed = records.filter { it.location.latitude != null && it.location.longitude != null }
        val missing = records.size - placed.size
        if (placed.isEmpty()) { p.fill(GREY); p.textCenter(x + w / 2, y + h / 2, "No photo positions were recorded.", 9.0); return }
        val lat0 = placed.map { it.location.latitude!! }.average(); val lon0 = placed.map { it.location.longitude!! }.average()
        val kx = 111_320.0 * cos(Math.toRadians(lat0)); val ky = 110_540.0
        val pts = placed.map { ((it.location.longitude!! - lon0) * kx) to ((it.location.latitude!! - lat0) * ky) }
        val minX = pts.minOf { it.first }; val maxX = pts.maxOf { it.first }
        val minY = pts.minOf { it.second }; val maxY = pts.maxOf { it.second }
        // Plot area: clear of the north arrow (top right) and the scale bar (bottom).
        val ax = x + 28; val aw = w - 28 - 52; val ay = y + 26; val ah = h - 26 - 34
        val minSpan = 20.0                                  // never zoom in further than 20 m across
        val scale = min(aw / max(maxX - minX, minSpan), ah / max(maxY - minY, minSpan))
        val cxM = (minX + maxX) / 2; val cyM = (minY + maxY) / 2
        val ox = ax + aw / 2; val oy = ay + ah / 2
        fun toPage(px: Double, py: Double) = (ox + (px - cxM) * scale) to (oy - (py - cyM) * scale)

        placed.forEachIndexed { i, r ->
            val (px, py) = toPage(pts[i].first, pts[i].second)
            val b = bearing(r, o.northReference)?.first
            if (b != null) {
                val (ex, ey) = at(px, py, b, 18.0)
                p.stroke(0xC98A1C); p.lineWidth(1.2); p.line(px, py, ex, ey)
            }
            p.fill(ACCENT); p.circle(px, py, 2.6, fill = true, stroke = false)
            // Number on the side away from the direction line.
            val label = r.user.photoNumber?.toString() ?: "#${records.indexOf(r) + 1}"
            val (lx, ly) = at(px, py, (b ?: 0.0) + 180.0, 9.0)
            p.fill(INK); p.textCenter(lx, ly + 2.5, label, 7.0, bold = true)
        }
        // North arrow.
        val nx = x + w - 22; val ny = y + 16
        p.fill(INK); p.polyline(listOf(nx to ny, (nx - 5) to (ny + 14), nx to (ny + 10), (nx + 5) to (ny + 14)), close = true, fill = true, stroke = false)
        p.textCenter(nx, ny + 24, "N", 8.0, bold = true)
        // Scale bar.
        val metric = o.units == UnitSystem.METRIC
        val unitM = if (metric) 1.0 else 0.3048
        val target = (w * 0.25) / scale / unitM
        val len = niceLength(target)
        val barW = len * unitM * scale
        val bx = x + 10; val by = y + h - 10
        p.stroke(INK); p.lineWidth(1.0); p.line(bx, by, bx + barW, by)
        p.line(bx, by - 3, bx, by + 1); p.line(bx + barW, by - 3, bx + barW, by + 1)
        p.fill(INK); p.text(bx + barW + 5, by + 2.5, String.format(Locale.ROOT, if (len >= 1) "%.0f %s" else "%.1f %s", len, if (metric) "m" else "ft"), 7.0)
        val note = listOfNotNull("Dots are photo numbers; lines show the direction each photo faces",
            if (missing > 0) "$missing photo${if (missing == 1) "" else "s"} with no position not shown" else null).joinToString(". ") + "."
        p.fill(GREY); p.textRight(x + w - 8, by + 2.5, note, 6.5)
    }

    private fun index(pdf: PdfWriter, chunk: List<CaptureRecord>, start: Int, count: Int, o: SurveyReportOptions, sheet: Int, total: Int) {
        val p = pdf.beginPage(o.pageSize.widthPt, o.pageSize.heightPt)
        val w = contentWidth(o)
        header(p, o, o.title, jobLine(o, chunk.first()), "Index", "Photos ${start + 1} to ${start + chunk.size} of $count")
        val cols = listOf("No" to 44.0, "Taken" to 80.0, "Position (${modeLabel(o.coordMode)})" to 146.0, "±" to 34.0, "Bearing" to 56.0, "Elev." to 40.0)
        val titleW = w - cols.sumOf { it.second }
        val all = cols + ("Title" to titleW)
        var y = bodyTop()
        p.fill(LIGHT); p.stroke(INK); p.lineWidth(0.75); p.rect(M, y, w, 15.0, fill = true, stroke = true)
        var cx = M
        p.fill(INK); for ((h, cw) in all) { fitText(p, cx + 3, y + 10.5, h, 7.5, cw - 5, bold = true); cx += cw }
        y += 15.0
        chunk.forEachIndexed { i, r ->
            if (i % 2 == 1) { p.fill(0xF5F7F9); p.rect(M, y, w, 13.0, fill = true, stroke = false) }
            val cells = listOf(PhotoNumbers.label(r) ?: "#${start + i + 1}", localTime(r).take(16), position(r, o.coordMode) ?: Units.NONE,
                r.location.horizontalAccuracyM?.let { Units.formatLength(it, o.units) } ?: Units.NONE,
                bearing(r, o.northReference)?.let { Units.formatBearing(it.first) } ?: Units.NONE,
                Units.formatElevation(r.orientation.elevationCorrectedDeg, o.gradeMode),
                r.user.title?.takeIf { it.isNotBlank() } ?: r.originalFilename)
            cx = M
            p.fill(INK)
            cells.forEachIndexed { k, s -> fitText(p, cx + 3, y + 9.3, s, 7.5, all[k].second - 5, bold = k == 0); cx += all[k].second }
            y += 13.0
        }
        p.stroke(0xAAAAAA); p.lineWidth(0.5); p.line(M, y, M + w, y)
        if (o.northReference == NorthReference.TRUE && chunk.any { it.orientation.trueBearingCorrectedDeg == null && it.orientation.magneticBearingCorrectedDeg != null }) {
            p.fill(GREY); p.text(M, y + 10, "Some bearings are from magnetic north because true north was not available for those photos.", 7.0)
        }
        footer(p, o, sheet, total)
        p.end()
    }
}
