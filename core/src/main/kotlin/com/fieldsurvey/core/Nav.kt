package com.fieldsurvey.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

// ---- geodesic -------------------------------------------------------------------------------------------------------
data class GeodesicResult(val distanceM: Double, val initialBearingDeg: Double, val finalBearingDeg: Double)

/** Vincenty's inverse formula on WGS84 (sub-millimetre; null if it fails to converge for near-antipodal points). */
object Geodesic {
    private const val A = 6_378_137.0
    private const val F = 1 / 298.257223563
    private const val B = A * (1 - F)

    fun inverse(lat1: Double, lon1: Double, lat2: Double, lon2: Double): GeodesicResult? {
        val l = Math.toRadians(lon2 - lon1)
        val u1 = atan((1 - F) * tan(Math.toRadians(lat1))); val u2 = atan((1 - F) * tan(Math.toRadians(lat2)))
        val sinU1 = sin(u1); val cosU1 = cos(u1); val sinU2 = sin(u2); val cosU2 = cos(u2)
        var lambda = l
        var iter = 0
        var sinSigma: Double; var cosSigma: Double; var sigma: Double; var cosSqAlpha: Double; var cos2SigmaM: Double
        var sinLambda: Double; var cosLambda: Double
        do {
            sinLambda = sin(lambda); cosLambda = cos(lambda)
            sinSigma = sqrt((cosU2 * sinLambda) * (cosU2 * sinLambda) + (cosU1 * sinU2 - sinU1 * cosU2 * cosLambda) * (cosU1 * sinU2 - sinU1 * cosU2 * cosLambda))
            if (sinSigma == 0.0) return GeodesicResult(0.0, 0.0, 0.0)
            cosSigma = sinU1 * sinU2 + cosU1 * cosU2 * cosLambda
            sigma = atan2(sinSigma, cosSigma)
            val sinAlpha = cosU1 * cosU2 * sinLambda / sinSigma
            cosSqAlpha = 1 - sinAlpha * sinAlpha
            cos2SigmaM = if (cosSqAlpha != 0.0) cosSigma - 2 * sinU1 * sinU2 / cosSqAlpha else 0.0
            val c = F / 16 * cosSqAlpha * (4 + F * (4 - 3 * cosSqAlpha))
            val prev = lambda
            lambda = l + (1 - c) * F * sinAlpha * (sigma + c * sinSigma * (cos2SigmaM + c * cosSigma * (-1 + 2 * cos2SigmaM * cos2SigmaM)))
            if (abs(lambda - prev) < 1e-12) break
        } while (++iter < 200)
        if (iter >= 200) return null
        val uSq = cosSqAlpha * (A * A - B * B) / (B * B)
        val bigA = 1 + uSq / 16384 * (4096 + uSq * (-768 + uSq * (320 - 175 * uSq)))
        val bigB = uSq / 1024 * (256 + uSq * (-128 + uSq * (74 - 47 * uSq)))
        val deltaSigma = bigB * sinSigma * (cos2SigmaM + bigB / 4 * (cosSigma * (-1 + 2 * cos2SigmaM * cos2SigmaM) -
            bigB / 6 * cos2SigmaM * (-3 + 4 * sinSigma * sinSigma) * (-3 + 4 * cos2SigmaM * cos2SigmaM)))
        val s = B * bigA * (sigma - deltaSigma)
        val a1 = atan2(cosU2 * sinLambda, cosU1 * sinU2 - sinU1 * cosU2 * cosLambda)
        val a2 = atan2(cosU1 * sinLambda, -sinU1 * cosU2 + cosU1 * sinU2 * cosLambda)
        return GeodesicResult(s, Angles.normalize360(Math.toDegrees(a1)), Angles.normalize360(Math.toDegrees(a2)))
    }
}

/** Point-to-point results for the nav calculator. Heights are metres above sea level when known. */
data class NavResult(val distanceM: Double, val bearingDeg: Double, val backBearingDeg: Double, val heightDiffM: Double?, val slopeDeg: Double?, val slopeDistanceM: Double?)

object NavCalc {
    fun between(lat1: Double, lon1: Double, h1: Double?, lat2: Double, lon2: Double, h2: Double?): NavResult {
        val g = Geodesic.inverse(lat1, lon1, lat2, lon2)
        val (d, b, back) = if (g != null) Triple(g.distanceM, g.initialBearingDeg, Angles.normalize360(g.finalBearingDeg + 180))
            else Geo.distanceBearing(lat1, lon1, lat2, lon2).let { Triple(it.first, it.second, Angles.normalize360(it.second + 180)) }
        val dh = if (h1 != null && h2 != null) h2 - h1 else null
        return NavResult(d, b, back, dh, dh?.let { Math.toDegrees(atan2(it, d)) }, dh?.let { sqrt(d * d + it * it) })
    }
}

// ---- markers ---------------------------------------------------------------------------------------------------------
/**
 * [source] is the group a marker belongs to (an imported file, "manual", a photo); [tag] is an optional location type such as "shaft" or "portal".
 * A find marker (made from a point tapped on a photo, see [FindItAgain]) also keeps where it came from: [uncertaintyM] is the estimate's 1-sigma
 * horizontal radius (ESTIMATED), [photoId] the capture it was tapped in and [pixelU]/[pixelV] the tapped spot in that upright image (-1..1).
 */
data class Marker(
    val id: String, val name: String, val latitude: Double, val longitude: Double, val altitudeMslM: Double?, val note: String?, val source: String,
    val tag: String? = null,
    val uncertaintyM: Double? = null, val photoId: String? = null, val pixelU: Double? = null, val pixelV: Double? = null,
) {
    val isFind: Boolean get() = photoId != null
}

data class KmlPin(val name: String, val latitude: Double, val longitude: Double, val altitudeM: Double?, val note: String?, val tag: String? = null)

/** Point placemarks from KML (e.g. a Google My Maps export). Lines and polygons are ignored. */
object KmlPins {
    private val PLACEMARK = Regex("""<Placemark\b[^>]*>(.*?)</Placemark>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
    private fun tag(xml: String, name: String) = Regex("""<$name\b[^>]*>(.*?)</$name>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)).find(xml)?.groupValues?.get(1)

    private fun text(s: String?): String? {
        if (s == null) return null
        var t = s.trim()
        t = Regex("""<!\[CDATA\[(.*?)]]>""", RegexOption.DOT_MATCHES_ALL).replace(t) { it.groupValues[1] }
        t = Regex("""<[^>]+>""").replace(t, "")
        t = Regex("""&#(x?)([0-9a-fA-F]+);""").replace(t) { m -> m.groupValues[2].toIntOrNull(if (m.groupValues[1].isEmpty()) 10 else 16)?.let { String(Character.toChars(it)) } ?: m.value }
        t = t.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&")
        return t.trim().ifEmpty { null }
    }

    private val TOKEN = Regex("""<Folder\b[^>]*>|</Folder>|<Placemark\b[^>]*>.*?</Placemark>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
    private val BOUNDARY = Regex("""<Placemark|<Folder|</Folder""", RegexOption.IGNORE_CASE)

    /** Placemarks in document order; the name of the innermost enclosing Folder (a My Maps layer) becomes the pin's tag. */
    fun parse(xml: String): List<KmlPin> {
        val out = ArrayList<KmlPin>()
        val folders = ArrayList<String?>()
        for (t in TOKEN.findAll(xml)) {
            val v = t.value
            when {
                v.startsWith("</", true) -> if (folders.isNotEmpty()) folders.removeAt(folders.size - 1)
                v.startsWith("<Folder", true) -> {
                    val rest = xml.substring(t.range.last + 1)
                    val head = rest.substring(0, BOUNDARY.find(rest)?.range?.first ?: rest.length)
                    folders.add(text(tag(head, "name")))
                }
                else -> placemark(t.groupValues[0], folders.lastOrNull { it != null })?.let { out.add(it) }
            }
        }
        return out
    }

    private fun placemark(whole: String, folderTag: String?): KmlPin? {
        val body = PLACEMARK.find(whole)?.groupValues?.get(1) ?: return null
        val point = tag(body, "Point") ?: return null
        val c = tag(point, "coordinates")?.trim()?.split(Regex("\\s+"))?.firstOrNull()?.split(',') ?: return null
        val lon = c.getOrNull(0)?.toDoubleOrNull() ?: return null
        val lat = c.getOrNull(1)?.toDoubleOrNull() ?: return null
        val raw = c.getOrNull(2)?.toDoubleOrNull()
        // KML default is clampToGround (value ignored). Only "absolute" is a height above sea level; relative heights need the
        // ground elevation, which is unknown here, so they are kept as a note rather than mislabelled as MSL.
        val mode = (tag(point, "altitudeMode") ?: tag(point, "gx:altitudeMode") ?: tag(body, "altitudeMode") ?: "clampToGround").trim()
        val alt = if (mode.equals("absolute", true)) raw else null
        val relNote = if (raw != null && raw != 0.0 && mode.startsWith("relativeTo", true)) "height ${raw} m $mode (not used as altitude)" else null
        val desc = text(tag(body, "description"))
        return KmlPin(text(tag(body, "name")) ?: "Pin", lat, lon, alt, listOfNotNull(desc, relNote).joinToString("\n").ifEmpty { null }, folderTag)
    }
}

object MarkerJson {
    fun encode(ms: List<Marker>): String = JsonArray(ms.map { m ->
        JsonObject(linkedMapOf("id" to JsonPrimitive(m.id), "name" to JsonPrimitive(m.name), "latitude" to JsonPrimitive(m.latitude),
            "longitude" to JsonPrimitive(m.longitude), "altitude_msl_m" to (m.altitudeMslM?.let { JsonPrimitive(it) } ?: JsonNull),
            "note" to (m.note?.let { JsonPrimitive(it) } ?: JsonNull), "source" to JsonPrimitive(m.source),
            "tag" to (m.tag?.let { JsonPrimitive(it) } ?: JsonNull)).apply {
                // find-marker fields only when present, so ordinary markers are written exactly as before
                m.uncertaintyM?.takeIf { it.isFinite() }?.let { put("uncertainty_m", JsonPrimitive(it)) }
                m.photoId?.let { put("photo_id", JsonPrimitive(it)) }
                m.pixelU?.takeIf { it.isFinite() }?.let { put("pixel_u", JsonPrimitive(it)) }
                m.pixelV?.takeIf { it.isFinite() }?.let { put("pixel_v", JsonPrimitive(it)) }
            })
    }).toString()

    fun decode(s: String): List<Marker> = (Json.parseToJsonElement(s) as? JsonArray)?.mapNotNull { e ->
        val o = e as? JsonObject ?: return@mapNotNull null
        fun str(k: String) = (o[k] as? JsonPrimitive)?.contentOrNull
        val lat = str("latitude")?.toDoubleOrNull() ?: return@mapNotNull null; val lon = str("longitude")?.toDoubleOrNull() ?: return@mapNotNull null
        fun num(k: String) = str(k)?.toDoubleOrNull()?.takeIf { it.isFinite() }
        Marker(str("id") ?: "", str("name") ?: "Marker", lat, lon, str("altitude_msl_m")?.toDoubleOrNull(), str("note"), str("source") ?: "manual", str("tag")?.ifBlank { null },
            uncertaintyM = num("uncertainty_m")?.takeIf { it > 0 }, photoId = str("photo_id")?.ifBlank { null }, pixelU = num("pixel_u"), pixelV = num("pixel_v"))
    } ?: emptyList()

    fun toKml(ms: List<Marker>): String = buildString {
        fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<kml xmlns=\"http://www.opengis.net/kml/2.2\"><Document><name>Field Survey markers</name>\n")
        fun pm(m: Marker) {
            append("<Placemark><name>${esc(m.name)}</name>")
            m.note?.let { append("<description>${esc(it)}</description>") }
            append("<Point>")
            if (m.altitudeMslM != null) append("<altitudeMode>absolute</altitudeMode>")
            append("<coordinates>${m.longitude},${m.latitude}${m.altitudeMslM?.let { ",$it" } ?: ""}</coordinates></Point></Placemark>\n")
        }
        ms.filter { it.tag == null }.forEach { pm(it) }
        // a tag round-trips as a Folder named after it (which is also how Google My Maps layers import)
        ms.filter { it.tag != null }.groupBy { it.tag!! }.forEach { (t, list) -> append("<Folder><name>${esc(t)}</name>\n"); list.forEach { pm(it) }; append("</Folder>\n") }
        append("</Document></kml>\n")
    }
}

data class LookAngle(val distanceM: Double, val bearingDeg: Double, val elevationDeg: Double?)

object MarkerMath {
    /** Distance, true bearing and (when both heights are known) apparent elevation angle with curvature and refraction. */
    fun lookAngle(lat: Double, lon: Double, altMsl: Double?, lat2: Double, lon2: Double, alt2: Double?): LookAngle {
        val g = Geodesic.inverse(lat, lon, lat2, lon2)
        val (d, b) = if (g != null) g.distanceM to g.initialBearingDeg else Geo.distanceBearing(lat, lon, lat2, lon2)
        val e = if (altMsl != null && alt2 != null && d > 0.5) {
            val drop = d * d * (1 - TargetEstimator.REFRACTION_K) / (2 * TargetEstimator.EARTH_RADIUS_M)
            Math.toDegrees(atan((alt2 - altMsl - drop) / d))
        } else null
        return LookAngle(d, b, e)
    }
}

// ---- guided orbit capture ------------------------------------------------------------------------------------------
/** Capture stops in degrees around a target. [signed] = fixed directions; otherwise magnitudes, direction set by the first move. */
data class OrbitPlan(val name: String, val stops: List<Double>, val signed: Boolean) {
    companion object {
        val THREE_ANGLE = OrbitPlan("3 angles (−30°, 0, +30°)", listOf(0.0, 30.0, -30.0), signed = true)
        fun orbit(spanDeg: Double, stepDeg: Double) = OrbitPlan("Orbit ${spanDeg.toInt()}° every ${stepDeg.toInt()}°",
            generateSequence(0.0) { it + stepDeg }.takeWhile { it <= spanDeg + 1e-9 }.toList(), signed = false)
    }
}

/**
 * Tracks how far the photographer has walked around a locked target, from the change in the TRUE bearing to it (the
 * camera keeps the target in the crosshair, so the bearing change equals the angle walked around the target).
 */
class OrbitTracker(val plan: OrbitPlan, lockedBearingDeg: Double, private val toleranceDeg: Double = 1.5) {
    private var lastRaw = lockedBearingDeg
    var angleDeg = 0.0; private set
    private var direction = 0
    private var index = 0
    val done: Boolean get() = index >= plan.stops.size
    val capturedCount: Int get() = index

    fun update(bearingDeg: Double): Double {
        var d = (bearingDeg - lastRaw) % 360.0
        if (d > 180) d -= 360; if (d <= -180) d += 360
        angleDeg += d; lastRaw = bearingDeg
        if (direction == 0 && abs(angleDeg) > 3.0) direction = if (angleDeg > 0) 1 else -1
        return angleDeg
    }

    fun nextStop(): Double? {
        val s = plan.stops.getOrNull(index) ?: return null
        return if (plan.signed || s == 0.0) s else s * (if (direction == 0) 1 else direction)
    }

    /** Updates with [bearingDeg] and says whether the photographer is at the next stop. */
    fun ready(bearingDeg: Double): Boolean {
        update(bearingDeg)
        val s = nextStop() ?: return false
        if (!plan.signed && s != 0.0 && direction == 0) return false
        return abs(angleDeg - s) <= toleranceDeg
    }

    fun captured() { if (!done) index++ }
}

/** Whether the camera is being held still: bearing and elevation spread over the last samples below [maxSpreadDeg]. */
object Steady {
    fun isSteady(samples: List<Pair<Double, Double>>, maxSpreadDeg: Double = 0.6, minSamples: Int = 4): Boolean {
        if (samples.size < minSamples) return false
        val ref = samples.first().first
        val bs = samples.map { s -> var d = (s.first - ref) % 360.0; if (d > 180) d -= 360; if (d < -180) d += 360; d }
        val es = samples.map { it.second }
        return bs.max() - bs.min() <= maxSpreadDeg && es.max() - es.min() <= maxSpreadDeg
    }
}
