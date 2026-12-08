package com.fieldsurvey.core

import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

data class TrackInfo(val name: String, val project: String? = null, val appLabel: String = "FieldSurveyCamera")

/** GPX 1.1, KML (+KMZ), GeoJSON and CSV writers for a recorded track. Raw samples only: no smoothing or filtering is applied to exported positions. */
object TrackExport {
    private val iso: DateTimeFormatter = DateTimeFormatter.ISO_INSTANT
    private fun t(ms: Long): String = iso.format(Instant.ofEpochMilli(ms))
    private fun esc(s: String): String = buildString { for (c in s) when (c) { '&' -> append("&amp;"); '<' -> append("&lt;"); '>' -> append("&gt;"); '"' -> append("&quot;"); '\'' -> append("&apos;"); else -> append(c) } }
    private fun n(v: Double?): String? = v?.takeIf { it.isFinite() }?.let { java.math.BigDecimal.valueOf(it).toPlainString() }
    private fun segments(d: TrackData): List<List<TrackPoint>> = d.points.sortedBy { it.timeMs }.groupBy { it.segment }.toSortedMap().values.toList()
    private fun jsonStr(s: String) = buildString { append('"'); for (c in s) when (c) { '"' -> append("\\\""); '\\' -> append("\\\\"); '\n' -> append("\\n"); '\r' -> append("\\r"); '\t' -> append("\\t"); else -> if (c < ' ') append("\\u%04x".format(c.code)) else append(c) }; append('"') }

    /** GPX: elevation is MSL only (the GPX convention). Samples without MSL carry the ellipsoidal height in an extension instead. */
    fun gpx(info: TrackInfo, d: TrackData): String = buildString {
        append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        append("<gpx version=\"1.1\" creator=\"${esc(info.appLabel)}\" xmlns=\"http://www.topografix.com/GPX/1/1\" xmlns:fsc=\"https://github.com/SupremeVerminLabs/FieldSurveyCamera/gpx\">\n")
        append("<metadata><name>${esc(info.name)}</name>")
        d.points.minByOrNull { it.timeMs }?.let { append("<time>${t(it.timeMs)}</time>") }
        append("</metadata>\n")
        for (w in d.waypoints) {
            append("<wpt lat=\"${w.lat}\" lon=\"${w.lon}\">")
            n(w.mslAltM)?.let { append("<ele>$it</ele>") }
            append("<time>${t(w.timeMs)}</time><name>${esc(w.name)}</name></wpt>\n")
        }
        append("<trk><name>${esc(info.name)}</name>")
        info.project?.takeIf { it.isNotBlank() }?.let { append("<desc>Project: ${esc(it)}</desc>") }
        append("\n")
        for (seg in segments(d)) {
            append("<trkseg>\n")
            for (p in seg) {
                append("<trkpt lat=\"${p.lat}\" lon=\"${p.lon}\">")
                n(p.mslAltM)?.let { append("<ele>$it</ele>") }
                append("<time>${t(p.timeMs)}</time>")
                val ext = buildString {
                    n(p.ellipsoidAltM)?.let { append("<fsc:ellipsoid_alt_m>$it</fsc:ellipsoid_alt_m>") }
                    n(p.hAccM)?.let { append("<fsc:h_acc_m>$it</fsc:h_acc_m>") }
                    n(p.vAccM)?.let { append("<fsc:v_acc_m>$it</fsc:v_acc_m>") }
                    n(p.speedMps)?.let { append("<fsc:speed_mps>$it</fsc:speed_mps>") }
                    n(p.bearingDeg)?.let { append("<fsc:bearing_deg>$it</fsc:bearing_deg>") }
                    p.fixAgeMs?.let { append("<fsc:fix_age_ms>$it</fsc:fix_age_ms>") }
                }
                if (ext.isNotEmpty()) append("<extensions>$ext</extensions>")
                append("</trkpt>\n")
            }
            append("</trkseg>\n")
        }
        append("</trk>\n</gpx>\n")
    }

    /** KML: lines are clamped to the ground (no altitude), so the mixed ellipsoid/MSL datum question never distorts Google Earth. */
    fun kml(info: TrackInfo, d: TrackData): String = buildString {
        append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<kml xmlns=\"http://www.opengis.net/kml/2.2\"><Document>\n")
        append("<name>${esc(info.name)}</name>\n")
        append("<Style id=\"trk\"><LineStyle><color>ff0080ff</color><width>3</width></LineStyle></Style>\n")
        segments(d).forEachIndexed { i, seg ->
            if (seg.size < 2) return@forEachIndexed
            append("<Placemark><name>${esc(info.name)} (segment ${i + 1})</name><styleUrl>#trk</styleUrl><LineString><tessellate>1</tessellate><altitudeMode>clampToGround</altitudeMode><coordinates>")
            append(seg.joinToString(" ") { "${it.lon},${it.lat}" })
            append("</coordinates></LineString></Placemark>\n")
        }
        d.points.minByOrNull { it.timeMs }?.let { append("<Placemark><name>Start</name><TimeStamp><when>${t(it.timeMs)}</when></TimeStamp><Point><coordinates>${it.lon},${it.lat}</coordinates></Point></Placemark>\n") }
        d.points.maxByOrNull { it.timeMs }?.let { append("<Placemark><name>End</name><TimeStamp><when>${t(it.timeMs)}</when></TimeStamp><Point><coordinates>${it.lon},${it.lat}</coordinates></Point></Placemark>\n") }
        for (w in d.waypoints) append("<Placemark><name>${esc(w.name)}</name><TimeStamp><when>${t(w.timeMs)}</when></TimeStamp><Point><coordinates>${w.lon},${w.lat}</coordinates></Point></Placemark>\n")
        append("</Document></kml>\n")
    }

    fun kmz(info: TrackInfo, d: TrackData): ByteArray = ZipBuilder().also { it.add("doc.kml", kml(info, d).toByteArray(Charsets.UTF_8)) }.build()

    /** GeoJSON: one MultiLineString (a line per segment, [lon, lat, MSL when every sample has it]) plus a Point per waypoint. */
    fun geoJson(info: TrackInfo, d: TrackData): String = buildString {
        val segs = segments(d).filter { it.size >= 2 }
        val withZ = d.points.isNotEmpty() && d.points.all { it.mslAltM != null }
        fun coord(p: TrackPoint) = "[${p.lon},${p.lat}${if (withZ) ",${n(p.mslAltM)}" else ""}]"
        append("{\"type\":\"FeatureCollection\",\"features\":[")
        append("{\"type\":\"Feature\",\"geometry\":{\"type\":\"MultiLineString\",\"coordinates\":[")
        append(segs.joinToString(",") { s -> "[" + s.joinToString(",") { coord(it) } + "]" })
        append("]},\"properties\":{\"name\":${jsonStr(info.name)},\"project\":${info.project?.let { jsonStr(it) } ?: "null"},\"altitude\":${if (withZ) "\"msl_m\"" else "null"}}}")
        for (w in d.waypoints) append(",{\"type\":\"Feature\",\"geometry\":{\"type\":\"Point\",\"coordinates\":[${w.lon},${w.lat}]},\"properties\":{\"name\":${jsonStr(w.name)},\"time_utc\":\"${t(w.timeMs)}\"}}")
        append("]}\n")
    }

    fun csv(d: TrackData): String = buildString {
        append("time_utc,segment,latitude,longitude,ellipsoid_alt_m,msl_alt_m,h_acc_m,v_acc_m,speed_mps,bearing_deg,fix_age_ms\n")
        for (p in d.points.sortedBy { it.timeMs }) {
            append(listOf(t(p.timeMs), p.segment.toString(), p.lat.toString(), p.lon.toString(), n(p.ellipsoidAltM) ?: "", n(p.mslAltM) ?: "", n(p.hAccM) ?: "",
                n(p.vAccM) ?: "", n(p.speedMps) ?: "", n(p.bearingDeg) ?: "", p.fixAgeMs?.toString() ?: "").joinToString(","))
            append('\n')
        }
    }
}
