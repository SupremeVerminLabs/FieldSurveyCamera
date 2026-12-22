package com.fieldsurvey.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.ByteArrayOutputStream
import java.math.BigDecimal
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.asin

internal fun plain(v: Double?): String? = if (v == null || v.isNaN() || v.isInfinite()) null else BigDecimal.valueOf(v).toPlainString()

/** Bearing used when a single value is needed: true (corrected) if declination was known, else magnetic (corrected). */
val CaptureRecord.displayBearingDeg: Double?
    get() = orientation.trueBearingCorrectedDeg ?: orientation.magneticBearingCorrectedDeg

object Geo {
    private const val R = 6_371_008.8
    /** Destination of a great-circle move on a sphere (adequate for a 10s-of-metres *visualisation* line). */
    fun destination(latDeg: Double, lonDeg: Double, bearingDeg: Double, distanceM: Double): Pair<Double, Double> {
        val phi1 = Math.toRadians(latDeg); val lam1 = Math.toRadians(lonDeg); val th = Math.toRadians(bearingDeg); val dl = distanceM / R
        val phi2 = asin(sin(phi1) * cos(dl) + cos(phi1) * sin(dl) * cos(th))
        val lam2 = lam1 + atan2(sin(th) * sin(dl) * cos(phi1), cos(dl) - sin(phi1) * sin(phi2))
        return Pair(Math.toDegrees(phi2), ((Math.toDegrees(lam2) + 540.0) % 360.0) - 180.0)
    }
}

object CsvExport {
    val COLUMNS = listOf(
        "capture_id", "photo_filename", "time_local_iso", "time_utc_iso", "timezone",
        "location_status", "location_fix_age_ms", "latitude", "longitude", "gps_altitude_m", "gps_altitude_msl_m", "gps_horizontal_accuracy_m", "gps_vertical_accuracy_m",
        "magnetic_bearing_raw_deg", "true_bearing_raw_deg", "magnetic_bearing_corrected_deg", "true_bearing_corrected_deg", "bearing_status", "declination_deg",
        "elevation_raw_deg", "elevation_corrected_deg", "roll_raw_deg", "roll_corrected_deg",
        "compass_accuracy", "sync_method", "timing_uncertainty_ms", "camera_id", "width_px", "height_px", "project", "title", "notes",
        // optional crosshair target ESTIMATE (empty when none was computed)
        "tags", "voice_note", "group", "group_angle_deg",
        "target_method", "target_latitude", "target_longitude", "target_altitude_msl_m", "target_range_m", "target_uncertainty_m",
        // lens and field of view (appended so existing column positions are unchanged); fov_method: calibrated/calculated/estimated/unknown
        "lens_type", "lens_selection", "physical_camera_id", "native_magnification", "digital_zoom", "effective_zoom", "equivalent_focal_mm",
        "hfov_deg", "vfov_deg", "fov_method",
        // survey info (appended, same reason)
        "photo_number", "surveyor", "organization", "job_number",
    )

    private fun esc(raw: String?): String {
        if (raw == null) return ""
        // Text starting with = + - @ (or tab/CR) runs as a formula in Excel and Sheets; a leading ' keeps it text. Numbers are left alone.
        val s = if (raw.isNotEmpty() && raw[0] in "=+-@\t\r" && raw.toDoubleOrNull() == null) "'$raw" else raw
        return if (s.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) "\"" + s.replace("\"", "\"\"") + "\"" else s
    }

    /**
     * [siteOf] gives a photo's mine site summary (from its feature). The mine_site column is added at the end only when at least one
     * photo has one, so other exports are byte-for-byte what they were.
     */
    fun write(records: List<CaptureRecord>, siteOf: (CaptureRecord) -> String? = { null }): String {
        val sites = records.map(siteOf)
        val withSite = sites.any { it != null }
        val sb = StringBuilder(); sb.append(COLUMNS.joinToString(",")).append(if (withSite) ",mine_site" else "").append("\r\n")
        for ((ri, r) in records.withIndex()) {
            val o = r.orientation; val l = r.location
            val cols: List<String?> = listOf(
                r.captureId, r.originalFilename, r.time.localIso, r.time.utcIso, r.time.timezoneId,
                l.status, l.fixAgeMs?.toString(), plain(l.latitude), plain(l.longitude), plain(l.altitudeM), plain(l.altitudeMslM), plain(l.horizontalAccuracyM), plain(l.verticalAccuracyM),
                plain(o.magneticBearingRawDeg), plain(o.trueBearingRawDeg), plain(o.magneticBearingCorrectedDeg), plain(o.trueBearingCorrectedDeg), o.bearingStatus.lowercase(), plain(o.declinationDeg),
                plain(o.elevationRawDeg), plain(o.elevationCorrectedDeg), plain(o.rollRawDeg), plain(o.rollCorrectedDeg),
                o.sensorAccuracyLabel, r.timing.syncMethod, plain(o.timingUncertaintyMs), r.camera.cameraId, r.image.widthPx.toString(), r.image.heightPx.toString(),
                r.user.project, r.user.title, r.user.notes,
                r.user.tags.joinToString(";").ifEmpty { null }, r.user.voiceNoteFile, r.user.group, plain(r.user.groupAngleDeg),
                r.target?.method?.name?.lowercase(), plain(r.target?.latitude), plain(r.target?.longitude), plain(r.target?.altitudeMslM),
                plain(r.target?.horizontalRangeM), plain(r.target?.uncertaintyM),
                r.camera.optics?.calculated?.lensType?.lowercase(), r.camera.optics?.requested?.selectionMode,
                r.camera.optics?.let { it.reported.activePhysicalCameraId ?: it.requested.physicalCameraId } ?: r.camera.physicalCameraId,
                plain(r.camera.optics?.calculated?.nativeMagnification), plain(r.camera.optics?.calculated?.digitalZoom),
                plain(r.camera.optics?.calculated?.effectiveMagnification), plain(r.camera.optics?.calculated?.equivalentFocalMm ?: r.camera.equivalentFocalMm),
                plain(r.camera.horizontalFovDeg), plain(r.camera.verticalFovDeg),
                (r.camera.optics?.calculated?.fov?.method?.name ?: if (r.camera.horizontalFovDeg != null) "ESTIMATED" else null)?.lowercase(),
                PhotoNumbers.label(r), r.user.surveyor, r.user.organization, r.user.jobNumber,
            )
            check(cols.size == COLUMNS.size)
            sb.append(cols.joinToString(",") { esc(it) })
            if (withSite) sb.append(',').append(esc(sites[ri]))
            sb.append("\r\n")
        }
        return sb.toString()
    }
}

data class KmlOptions(
    val includeDirection: Boolean = true, val directionLengthM: Double = 50.0, val documentName: String = "Field Survey Camera",
    /** Length of the drawn view-cone sides. */
    val coneLengthM: Double = 150.0,
    /** A photo's mine site summary (from its feature), written as mine_site data when present. */
    val siteOf: (CaptureRecord) -> String? = { null },
    /** When set (KMZ export), each photo also becomes a Google Earth PhotoOverlay viewed from where it was taken. */
    val photoHref: ((CaptureRecord) -> String)? = null,
)

/**
 * KML places each *photographer* at the recorded location. The optional line is a visualisation of the corrected TRUE
 * bearing only; it is not a measured distance to the photographed object and is omitted when true bearing is unknown.
 * Altitude is written into the coordinates but altitudeMode is clampToGround, because Android GPS altitude datum varies
 * and would otherwise float or bury the pin.
 */
object KmlExport {
    private fun esc(s: String): String = buildString {
        for (c in s) when (c) { '&' -> append("&amp;"); '<' -> append("&lt;"); '>' -> append("&gt;"); '"' -> append("&quot;"); '\'' -> append("&apos;"); else -> if (c >= ' ' || c == '\n' || c == '\t' || c == '\r') append(c) }
    }

    private fun data(name: String, v: String?) = if (v == null) "" else "<Data name=\"$name\"><value>${esc(v)}</value></Data>"

    fun build(records: List<CaptureRecord>, opt: KmlOptions = KmlOptions()): String {
        val points = StringBuilder(); val lines = StringBuilder(); val targets = StringBuilder(); val cones = StringBuilder(); val photos = StringBuilder()
        for (r in records) {
            val lat = r.location.latitude ?: continue; val lon = r.location.longitude ?: continue
            val o = r.orientation
            val name = PhotoNumbers.displayName(r)
            val coord = listOfNotNull(plain(lon), plain(lat), plain(r.location.altitudeM)).joinToString(",")
            points.append("<Placemark><name>${esc(name)}</name>")
            points.append("<description>${esc(listOfNotNull(r.user.notes, "Photo: ${r.originalFilename}", "Taken: ${r.time.localIso}").joinToString("\n"))}</description>")
            points.append("<TimeStamp><when>${esc(r.time.utcIso)}</when></TimeStamp><ExtendedData>")
            points.append(data("capture_id", r.captureId)).append(data("photo_filename", r.originalFilename))
            points.append(data("time_local", r.time.localIso)).append(data("time_utc", r.time.utcIso))
            points.append(data("magnetic_bearing_deg", plain(o.magneticBearingCorrectedDeg))).append(data("true_bearing_deg", plain(o.trueBearingCorrectedDeg)))
            points.append(data("bearing_status", o.bearingStatus.lowercase())).append(data("mine_site", opt.siteOf(r)))
            points.append(data("elevation_angle_deg", plain(o.elevationCorrectedDeg))).append(data("roll_deg", plain(o.rollCorrectedDeg)))
            points.append(data("gps_altitude_m", plain(r.location.altitudeM))).append(data("gps_horizontal_accuracy_m", plain(r.location.horizontalAccuracyM)))
            points.append(data("location_status", r.location.status)).append(data("location_fix_age_ms", r.location.fixAgeMs?.toString()))
            points.append(data("title", r.user.title)).append(data("notes", r.user.notes)).append(data("project", r.user.project))
            points.append(data("photo_number", PhotoNumbers.label(r))).append(data("surveyor", r.user.surveyor))
            points.append(data("organization", r.user.organization)).append(data("job_number", r.user.jobNumber))
            points.append("</ExtendedData><Point><altitudeMode>clampToGround</altitudeMode><coordinates>$coord</coordinates></Point></Placemark>\n")

            ViewGeometry.coneEdges(r)?.let { (left, right) ->
                val p1 = Geo.offset(lat, lon, left, opt.coneLengthM); val p2 = Geo.offset(lat, lon, r.orientation.trueBearingCorrectedDeg!!, opt.coneLengthM)
                val p3 = Geo.offset(lat, lon, right, opt.coneLengthM)
                cones.append("<Placemark><name>${esc(name)} (field of view ${plain(Math.round(r.camera.horizontalFovDeg!! * 10) / 10.0)}°)</name><styleUrl>#cone</styleUrl>")
                cones.append("<Polygon><tessellate>1</tessellate><altitudeMode>clampToGround</altitudeMode><outerBoundaryIs><LinearRing><coordinates>")
                cones.append(listOf(lat to lon, p1, p2, p3, lat to lon).joinToString(" ") { "${plain(it.second)},${plain(it.first)}" })
                cones.append("</coordinates></LinearRing></outerBoundaryIs></Polygon></Placemark>\n")
            }
            val href = opt.photoHref
            val h = r.camera.horizontalFovDeg; val vf = r.camera.verticalFovDeg; val tb = o.trueBearingCorrectedDeg; val el = o.elevationCorrectedDeg
            if (href != null && h != null && vf != null && tb != null && el != null) {
                val msl = r.location.altitudeMslM
                photos.append("<PhotoOverlay><name>${esc(name)}</name><Camera><longitude>${plain(lon)}</longitude><latitude>${plain(lat)}</latitude>")
                photos.append(if (msl != null) "<altitude>${plain(msl)}</altitude>" else "<altitude>1.6</altitude>")
                photos.append("<heading>${plain(tb)}</heading><tilt>${plain(90.0 + el)}</tilt><roll>${plain(-(o.rollCorrectedDeg ?: 0.0))}</roll>")
                photos.append(if (msl != null) "<altitudeMode>absolute</altitudeMode>" else "<altitudeMode>relativeToGround</altitudeMode>")
                photos.append("</Camera><Icon><href>${esc(href(r))}</href></Icon>")
                photos.append("<ViewVolume><leftFov>${plain(-h / 2)}</leftFov><rightFov>${plain(h / 2)}</rightFov><bottomFov>${plain(-vf / 2)}</bottomFov><topFov>${plain(vf / 2)}</topFov><near>20</near></ViewVolume>")
                photos.append("<Point><coordinates>${plain(lon)},${plain(lat)}</coordinates></Point><shape>rectangle</shape></PhotoOverlay>\n")
            }
            r.points.forEach { t ->
                targets.append("<Placemark><name>${esc((t.label ?: "point") + " in " + name)} (ESTIMATED)</name>")
                targets.append("<description>${esc("ESTIMATED from a point tapped on the photo (${t.method.name.lowercase().replace('_', ' ')}), ±${plain(Math.round(t.uncertaintyM).toDouble())} m. ${t.note}")}</description>")
                targets.append("<Point><altitudeMode>clampToGround</altitudeMode><coordinates>${plain(t.longitude)},${plain(t.latitude)}</coordinates></Point></Placemark>\n")
            }
            r.target?.let { t ->
                targets.append("<Placemark><name>${esc(name)} (ESTIMATED target)</name>")
                targets.append("<description>${esc("ESTIMATED position of what the crosshair pointed at (${t.method.name.lowercase().replace('_', ' ')}), ±${plain(Math.round(t.uncertaintyM).toDouble())} m, ${plain(Math.round(t.horizontalRangeM).toDouble())} m from the camera. ${t.note}")}</description>")
                targets.append("<ExtendedData>").append(data("capture_id", r.captureId)).append(data("method", t.method.name.lowercase()))
                    .append(data("uncertainty_m", plain(t.uncertaintyM))).append(data("range_m", plain(t.horizontalRangeM))).append(data("altitude_msl_m", plain(t.altitudeMslM)))
                targets.append("</ExtendedData><Point><altitudeMode>clampToGround</altitudeMode><coordinates>${plain(t.longitude)},${plain(t.latitude)}</coordinates></Point></Placemark>\n")
                targets.append("<Placemark><name>${esc(name)} (sight line to estimated target)</name><LineString><tessellate>1</tessellate><altitudeMode>clampToGround</altitudeMode>")
                targets.append("<coordinates>${plain(lon)},${plain(lat)} ${plain(t.longitude)},${plain(t.latitude)}</coordinates></LineString></Placemark>\n")
            }
            val trueB = o.trueBearingCorrectedDeg
            if (opt.includeDirection && trueB != null) {
                val (lat2, lon2) = Geo.destination(lat, lon, trueB, opt.directionLengthM)
                lines.append("<Placemark><name>${esc(name)} (view direction indicator)</name>")
                lines.append("<description>Orientation visualisation only: this is not a measured distance to the photographed object. The ${plain(opt.directionLengthM)} m length is arbitrary. Bearing ${plain(trueB)} deg true.</description>")
                lines.append("<LineString><tessellate>1</tessellate><altitudeMode>clampToGround</altitudeMode><coordinates>${plain(lon)},${plain(lat)} ${plain(lon2)},${plain(lat2)}</coordinates></LineString></Placemark>\n")
            }
        }
        return buildString {
            append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<kml xmlns=\"http://www.opengis.net/kml/2.2\"><Document>")
            append("<name>${esc(opt.documentName)}</name>")
            append("<description>Photographer locations as recorded by the device. Not the location of the photographed objects.</description>\n")
            append("<Folder><name>Photographer locations</name>\n").append(points).append("</Folder>\n")
            if (lines.isNotEmpty()) append("<Folder><name>View direction indicators (orientation only)</name>\n").append(lines).append("</Folder>\n")
            if (targets.isNotEmpty()) append("<Folder><name>Estimated targets (not measured)</name>\n").append(targets).append("</Folder>\n")
            if (cones.isNotEmpty()) append("<Style id=\"cone\"><LineStyle><color>ff4fd5ff</color><width>1.5</width></LineStyle><PolyStyle><color>404fd5ff</color></PolyStyle></Style>")
                .append("<Folder><name>View cones (horizontal field of view)</name>\n").append(cones).append("</Folder>\n")
            if (photos.isNotEmpty()) append("<Folder><name>Photos in 3D (Google Earth photo overlays)</name>\n").append(photos).append("</Folder>\n")
            append("</Document></kml>\n")
        }
    }
}

data class GeoOptions(val includeDirection: Boolean = false, val directionLengthM: Double = 50.0, val siteOf: (CaptureRecord) -> String? = { null })

object GeoJsonExport {
    private fun n(v: Double?): JsonElement { val p = plain(v) ?: return JsonNull; return JsonPrimitive(v) }
    private fun s(v: String?): JsonElement = if (v == null) JsonNull else JsonPrimitive(v)
    private fun obj(vararg p: Pair<String, JsonElement>) = JsonObject(linkedMapOf(*p))
    private val pretty = Json { prettyPrint = true }

    fun build(records: List<CaptureRecord>, opt: GeoOptions = GeoOptions()): String {
        val features = mutableListOf<JsonElement>(); val lines = mutableListOf<JsonElement>()
        for (r in records) {
            val lat = r.location.latitude; val lon = r.location.longitude; val o = r.orientation
            val geom: JsonElement = if (lat == null || lon == null) JsonNull else obj(
                "type" to JsonPrimitive("Point"),
                "coordinates" to JsonArray(listOfNotNull(JsonPrimitive(lon), JsonPrimitive(lat), r.location.altitudeM?.takeIf { it.isFinite() }?.let { JsonPrimitive(it) })))
            features += obj("type" to JsonPrimitive("Feature"), "geometry" to geom, "properties" to obj(
                "capture_id" to s(r.captureId), "photo_filename" to s(r.originalFilename), "time_local" to s(r.time.localIso), "time_utc" to s(r.time.utcIso),
                "magnetic_bearing_deg" to n(o.magneticBearingCorrectedDeg), "true_bearing_deg" to n(o.trueBearingCorrectedDeg), "bearing_status" to s(o.bearingStatus.lowercase()),
                "elevation_angle_deg" to n(o.elevationCorrectedDeg), "roll_deg" to n(o.rollCorrectedDeg),
                "gps_altitude_m" to n(r.location.altitudeM), "gps_horizontal_accuracy_m" to n(r.location.horizontalAccuracyM),
                "location_status" to s(r.location.status), "location_fix_age_ms" to (r.location.fixAgeMs?.let { JsonPrimitive(it) } ?: JsonNull),
                "title" to s(r.user.title), "notes" to s(r.user.notes), "project" to s(r.user.project),
                "target_method" to s(r.target?.method?.name?.lowercase()), "target_latitude" to n(r.target?.latitude), "target_longitude" to n(r.target?.longitude),
                "target_altitude_msl_m" to n(r.target?.altitudeMslM), "target_range_m" to n(r.target?.horizontalRangeM), "target_uncertainty_m" to n(r.target?.uncertaintyM),
                "target_status" to s(r.target?.let { "estimated" }),
                "photo_number" to s(PhotoNumbers.label(r)), "surveyor" to s(r.user.surveyor), "organization" to s(r.user.organization), "job_number" to s(r.user.jobNumber)
            ).let { p -> opt.siteOf(r)?.let { JsonObject(p + ("mine_site" to JsonPrimitive(it))) } ?: p })
            val trueB = o.trueBearingCorrectedDeg
            if (opt.includeDirection && lat != null && lon != null && trueB != null) {
                val (lat2, lon2) = Geo.destination(lat, lon, trueB, opt.directionLengthM)
                lines += obj("type" to JsonPrimitive("Feature"),
                    "geometry" to obj("type" to JsonPrimitive("LineString"), "coordinates" to JsonArray(listOf(JsonArray(listOf(JsonPrimitive(lon), JsonPrimitive(lat))), JsonArray(listOf(JsonPrimitive(lon2), JsonPrimitive(lat2)))))),
                    "properties" to obj("kind" to JsonPrimitive("view_direction_indicator"), "capture_id" to s(r.captureId), "is_measured_distance" to JsonPrimitive(false),
                        "indicator_length_m" to JsonPrimitive(opt.directionLengthM), "true_bearing_deg" to JsonPrimitive(trueB),
                        "note" to JsonPrimitive("Orientation visualisation only; not a measured distance to the photographed object.")))
            }
        }
        return pretty.encodeToString(JsonElement.serializer(), obj("type" to JsonPrimitive("FeatureCollection"), "features" to JsonArray(features + lines)))
    }
}

/** In-memory ZIP writer with name validation (no silent renames: filename pairing must survive export). */
class ZipBuilder {
    private class Item(val name: String, val data: ByteArray, val compress: Boolean, val epochMs: Long?)
    private val items = LinkedHashMap<String, Item>()

    fun add(name: String, data: ByteArray, compress: Boolean = true, epochMs: Long? = null) {
        require(name.isNotEmpty() && !name.startsWith("/") && !name.contains('\\') && name.split('/').none { it == ".." || it.isEmpty() }) { "Unsafe or empty zip entry name: '$name'" }
        require(name !in items) { "Duplicate zip entry: '$name'" }
        items[name] = Item(name, data, compress, epochMs)
    }

    fun build(): ByteArray {
        val bos = ByteArrayOutputStream()
        ZipOutputStream(bos).use { zos ->
            for (it in items.values) {
                val e = ZipEntry(it.name)
                if (it.epochMs != null) e.time = it.epochMs
                if (!it.compress) {
                    val crc = CRC32().also { c -> c.update(it.data) }
                    e.method = ZipEntry.STORED; e.size = it.data.size.toLong(); e.compressedSize = it.data.size.toLong(); e.crc = crc.value
                }
                zos.putNextEntry(e); zos.write(it.data); zos.closeEntry()
            }
        }
        return bos.toByteArray()
    }
}

data class ScanResult(
    val complete: List<String>, val imagesWithoutSidecar: List<String>, val sidecarsWithoutImage: List<String>,
    val overlaysWithoutOriginal: List<String>, val partialFiles: List<String>, val allBases: Set<String>,
)

/** Classifies a folder listing into complete pairs and recoverable orphans (used for startup consistency checks). */
object SidecarScan {
    fun analyze(fileNames: Collection<String>): ScanResult {
        val images = sortedSetOf<String>(); val sidecars = sortedSetOf<String>(); val overlays = sortedSetOf<String>(); val partial = sortedSetOf<String>()
        for (name in fileNames) {
            val low = name.lowercase()
            if (low.endsWith(".part") || low.endsWith(".tmp")) { partial += name; continue }
            val base = CaptureNaming.baseOf(name) ?: continue
            when {
                low.endsWith(".json") -> sidecars += base
                low.contains("_hud.") -> overlays += base
                else -> images += base
            }
        }
        return ScanResult(
            complete = images.intersect(sidecars).sorted(),
            imagesWithoutSidecar = (images - sidecars).sorted(),
            sidecarsWithoutImage = (sidecars - images).sorted(),
            overlaysWithoutOriginal = (overlays - images).sorted(),
            partialFiles = partial.toList(),
            allBases = (images + sidecars + overlays).toSet(),
        )
    }
}

object CaptureSearch {
    /** Whitespace-separated tokens are ANDed. `dir:ESE` matches the 8- or 16-point cardinal of the display bearing. */
    fun matches(r: CaptureRecord, query: String): Boolean {
        val tokens = query.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return true
        val hay = (listOfNotNull(r.user.title, r.user.notes, r.user.project, r.originalFilename, r.captureId, r.time.localIso, r.time.utcIso,
            PhotoNumbers.label(r), r.user.surveyor, r.user.jobNumber) + r.user.tags).joinToString("\n").lowercase()
        val b = r.displayBearingDeg
        return tokens.all { t ->
            if (t.startsWith("tag:")) r.user.tags.any { it.equals(t.removePrefix("tag:"), ignoreCase = true) }
            else if (t.startsWith("dir:")) {
                val want = t.removePrefix("dir:").uppercase()
                b != null && (Angles.cardinal8(b) == want || Angles.cardinal16(b) == want)
            } else hay.contains(t)
        }
    }
}

object CaptureSort {
    val timeDescending: Comparator<CaptureRecord> = compareByDescending { it.time.epochMs }
    val timeAscending: Comparator<CaptureRecord> = compareBy { it.time.epochMs }
    val bearingAscending: Comparator<CaptureRecord> = compareBy(nullsLast<Double>()) { it.displayBearingDeg }
}
