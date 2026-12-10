package com.fieldsurvey.core

import kotlin.math.atan2
import kotlin.math.hypot

/** Heading of the phone for a map (not the camera axis): the direction the top of the SCREEN points, projected on the ground. */
object MapHeading {
    /**
     * @param q device->world rotation (world X=East, Y=magnetic North, Z=Up)
     * @param displayRotationDeg 0/90/180/270 (Surface rotation): which device edge is "up" on screen
     * @return magnetic heading in degrees, or null when the screen-up axis is nearly vertical (phone held upright: use the camera axis instead)
     */
    fun magneticDeg(q: Quaternion, displayRotationDeg: Int): Double? {
        val m = q.normalized().toRotationMatrix()
        // device axes in world coordinates are the matrix columns
        val (dx, dy) = when (((displayRotationDeg % 360) + 360) % 360) {
            90 -> m[0] to m[3]          // +X
            180 -> -m[1] to -m[4]       // -Y
            270 -> -m[0] to -m[3]       // -X
            else -> m[1] to m[4]        // +Y
        }
        if (hypot(dx, dy) >= 0.35) return Angles.normalize360(Math.toDegrees(atan2(dx, dy)))
        // screen-up axis near vertical (phone upright): the camera's viewing direction (-Z) gives the heading
        val cx = -m[2]; val cy = -m[5]
        return if (hypot(cx, cy) >= 0.35) Angles.normalize360(Math.toDegrees(atan2(cx, cy))) else null
    }
}

data class MapPhoto(val id: String, val title: String, val lat: Double, val lon: Double, val trueBearingDeg: Double?, val hFovDeg: Double?, val hAccM: Double?, val project: String?)
data class MapPoint(val id: String, val name: String, val lat: Double, val lon: Double, val kind: String, val uncertaintyM: Double? = null)
data class MapLine(val id: String, val name: String, val segments: List<List<Pair<Double, Double>>>, val kind: String)

/** GeoJSON builders for everything the app draws on the map. Pure functions: unit-tested for valid JSON and geometry. */
object MapFeatures {
    private fun s(v: String?) = if (v == null) "null" else buildString { append('"'); for (ch in v) when (ch) { '"' -> append("\\\""); '\\' -> append("\\\\"); '\n' -> append("\\n"); else -> if (ch < ' ') append(' ') else append(ch) }; append('"') }
    private fun c(lat: Double, lon: Double) = "[$lon,$lat]"
    private fun fc(features: List<String>) = "{\"type\":\"FeatureCollection\",\"features\":[${features.joinToString(",")}]}"
    private fun f(geom: String, props: String) = "{\"type\":\"Feature\",\"geometry\":$geom,\"properties\":{$props}}"
    fun empty() = fc(emptyList())

    /** Circle of [radiusM] metres as a polygon ring (lat, lon). */
    fun circle(lat: Double, lon: Double, radiusM: Double, n: Int = 48): List<Pair<Double, Double>> =
        (0..n).map { i -> Geo.destination(lat, lon, 360.0 * (i % n) / n, radiusM) }

    private fun polygon(ring: List<Pair<Double, Double>>) = "{\"type\":\"Polygon\",\"coordinates\":[[${ring.joinToString(",") { c(it.first, it.second) }}]]}"

    /** Viewing wedge: apex at the camera, [lengthM] along the bearing, opened by the horizontal field of view. */
    fun wedge(lat: Double, lon: Double, bearing: Double, fovDeg: Double, lengthM: Double): List<Pair<Double, Double>> {
        val half = fovDeg / 2; val steps = 8
        val arc = (0..steps).map { i -> Geo.destination(lat, lon, bearing - half + fovDeg * i / steps, lengthM) }
        return listOf(lat to lon) + arc + listOf(lat to lon)
    }

    fun photos(ps: List<MapPhoto>) = fc(ps.map { p -> f("{\"type\":\"Point\",\"coordinates\":${c(p.lat, p.lon)}}", "\"id\":${s(p.id)},\"name\":${s(p.title)},\"kind\":\"photo\"") })

    /** FOV cones only for photos with a TRUE bearing and a known field of view (nothing is drawn from a guessed direction). */
    fun cones(ps: List<MapPhoto>, lengthM: Double) = fc(ps.mapNotNull { p ->
        val b = p.trueBearingDeg ?: return@mapNotNull null; val fov = p.hFovDeg ?: return@mapNotNull null
        f(polygon(wedge(p.lat, p.lon, b, fov, lengthM)), "\"id\":${s(p.id)},\"kind\":\"cone\"")
    })

    fun points(ps: List<MapPoint>) = fc(ps.map { p -> f("{\"type\":\"Point\",\"coordinates\":${c(p.lat, p.lon)}}", "\"id\":${s(p.id)},\"name\":${s(p.name)},\"kind\":${s(p.kind)}") })

    /** Uncertainty discs for estimated points. */
    fun uncertainty(ps: List<MapPoint>) = fc(ps.mapNotNull { p -> val u = p.uncertaintyM?.takeIf { it > 0 } ?: return@mapNotNull null
        f(polygon(circle(p.lat, p.lon, u)), "\"id\":${s(p.id)},\"kind\":\"uncertainty\"") })

    fun lines(ls: List<MapLine>) = fc(ls.flatMap { l -> l.segments.filter { it.size >= 2 }.map { seg ->
        f("{\"type\":\"LineString\",\"coordinates\":[${seg.joinToString(",") { c(it.first, it.second) }}]}", "\"id\":${s(l.id)},\"name\":${s(l.name)},\"kind\":${s(l.kind)}") } })

    /**
     * Current position: dot, accuracy disc and (if known) a heading wedge.
     * With [headingSigmaDeg] the wedge is the heading's own uncertainty (heading +/- sigma, an estimate) with a thin axis line along the heading itself;
     * without it the wedge is the old fixed 40 degree arrow, which says nothing about how well the heading is known.
     */
    fun position(lat: Double, lon: Double, accM: Double?, headingDeg: Double?, stale: Boolean, headingSigmaDeg: Double? = null): String {
        val out = ArrayList<String>()
        accM?.takeIf { it > 0 }?.let { out += f(polygon(circle(lat, lon, it)), "\"kind\":\"accuracy\"") }
        headingDeg?.let {
            val len = maxOf(15.0, (accM ?: 10.0) * 1.5)
            val sigma = headingSigmaDeg?.takeIf { sg -> sg.isFinite() && sg > 0.0 }
            out += f(polygon(wedge(lat, lon, it, if (sigma != null) minOf(2 * sigma, 180.0) else 40.0, len)), "\"kind\":\"heading\"")
            if (sigma != null) {
                val tip = Geo.destination(lat, lon, it, len)
                out += f("{\"type\":\"LineString\",\"coordinates\":[${c(lat, lon)},${c(tip.first, tip.second)}]}", "\"kind\":\"headingaxis\"")
            }
        }
        out += f("{\"type\":\"Point\",\"coordinates\":${c(lat, lon)}}", "\"kind\":\"${if (stale) "stale" else "me"}\"")
        return fc(out)
    }

    fun measure(pts: List<Pair<Double, Double>>): String {
        val out = ArrayList<String>()
        if (pts.size >= 2) out += f("{\"type\":\"LineString\",\"coordinates\":[${pts.joinToString(",") { c(it.first, it.second) }}]}", "\"kind\":\"measure\"")
        pts.forEach { out += f("{\"type\":\"Point\",\"coordinates\":${c(it.first, it.second)}}", "\"kind\":\"measure\"") }
        return fc(out)
    }

    /** Total and per-leg length of a measured polyline (metres). */
    fun lengthM(pts: List<Pair<Double, Double>>): Double = pts.zipWithNext().sumOf { (a, b) -> Geo.distanceBearing(a.first, a.second, b.first, b.second).first }
}
