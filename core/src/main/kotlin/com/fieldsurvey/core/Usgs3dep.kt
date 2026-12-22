package com.fieldsurvey.core

import java.util.Locale

/**
 * USGS 3D Elevation Program (3DEP) dynamic elevation service: pictures drawn on request from the best elevation USGS has.
 * Where an area was flown with lidar that is a 1 m bare-earth model (the service switches to it once a map pixel is 10 m or
 * finer, about map zoom 14); elsewhere it is the 1/3 arc-second model (about 10 m). United States only; public domain.
 */
object Usgs3dep {
    const val HOST = "elevation.nationalmap.gov"
    const val PATH = "/arcgis/rest/services/3DEPElevation/ImageServer/exportImage"
    /** Below this the picture is too coarse to help, and each request covers a huge area. */
    const val MIN_ZOOM = 5
    /** Finest zoom asked for: with 512 px pictures that is about half a metre per pixel at mid latitudes, finer than the 1 m lidar. */
    const val MAX_ZOOM = 17
    /** From about this zoom 1 m lidar shows where it exists. */
    const val LIDAR_FROM_ZOOM = 14
    /** Contours from 1 m lidar are only readable this close; further out they merge into a smear. */
    const val CONTOUR_MIN_ZOOM = 15
    /**
     * Pixels per side of each picture. The map draws a tile 256 units wide, which on a phone screen is about 700 real pixels,
     * so a 512 px picture looks twice as sharp as a 256 px one.
     */
    const val PIXELS = 512
    const val ATTRIBUTION = "USGS 3D Elevation Program (public domain)"

    /** USGS 3DEP elevation index: outlines of where each product exists (refreshed weekly by USGS). */
    const val INDEX_HOST = "index.nationalmap.gov"
    const val INDEX_PATH = "/arcgis/rest/services/3DEPElevationIndex/MapServer/"
    /** Store key of the coverage drawing: the "1 meter" DEM layer of the index, filled where 1 m lidar elevation exists. */
    const val COVERAGE_KEY = "cov"
    private const val COVERAGE_LAYER = 1
    /** The "1 Meter" query layer: one polygon per lidar project, with its name and publication date. */
    private const val PROJECT_LAYER = 18

    fun coverageUrl(z: Int, x: Int, y: Int): String? {
        if (z < MIN_ZOOM || z > MAX_ZOOM) return null
        val bbox = TileMath.bbox3857(z, x, y).joinToString(",") { String.format(Locale.ROOT, "%.3f", it) }
        return "https://$INDEX_HOST${INDEX_PATH}export?bbox=$bbox&bboxSR=3857&imageSR=3857&size=$PIXELS,$PIXELS&format=png32&transparent=true&layers=show:$COVERAGE_LAYER&f=image"
    }

    /** Which 1 m lidar projects cover a point (name and publication date); answered as JSON. */
    fun projectsUrl(lat: Double, lon: Double): String =
        "https://$INDEX_HOST${INDEX_PATH}$PROJECT_LAYER/query?geometry=" + String.format(Locale.ROOT, "%.6f,%.6f", lon, lat) +
            "&geometryType=esriGeometryPoint&inSR=4326&spatialRel=esriSpatialRelIntersects&outFields=project,pub_date&returnGeometry=false&f=json"

    data class LidarProject(val name: String, val published: String?) {
        /** "CA_SierraNevada_B22, published 2023" style line; the year is enough for a field decision. */
        val line: String get() = name + (published?.let { " (published ${it.take(4)})" } ?: "")
    }

    /** Projects from a [projectsUrl] answer, newest first; null if the answer is not a query result. */
    fun parseProjects(json: String): List<LidarProject>? {
        val o = runCatching { kotlinx.serialization.json.Json.parseToJsonElement(json) as? kotlinx.serialization.json.JsonObject }.getOrNull() ?: return null
        val feats = o["features"] as? kotlinx.serialization.json.JsonArray ?: return null
        return feats.mapNotNull { f ->
            val a = (f as? kotlinx.serialization.json.JsonObject)?.get("attributes") as? kotlinx.serialization.json.JsonObject ?: return@mapNotNull null
            fun s(k: String) = (a[k] as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.takeIf { it.isNotEmpty() }
            val name = s("project") ?: return@mapNotNull null
            LidarProject(name, s("pub_date"))
        }.distinct().sortedByDescending { it.published ?: "" }
    }

    /** How the lidar is drawn: each is one of the service's own drawing styles. [key] goes in file paths and saved settings. */
    enum class View(val key: String, val label: String, val rasterFunction: String) {
        MULTI("multi", "Hillshade, lit from all sides", "Hillshade Multidirectional"),
        GRAY("gray", "Hillshade, lit from the north-west", "Hillshade Gray"),
        TINTED("tinted", "Hillshade coloured by height", "Hillshade Elevation Tinted"),
        SLOPE("slope", "Slope steepness", "Slope Map"),
        ASPECT("aspect", "Which way slopes face", "Aspect Map");

        companion object { fun of(key: String?): View = values().firstOrNull { it.key == key } ?: MULTI }
    }

    /** Contour lines drawn from the same elevation, at the intervals the service offers. */
    enum class Contours(val key: String, val label: String, val rasterFunction: String) {
        FT2("c2", "every 2 ft", "Preset 2ft Contour Interval"),
        FT5("c5", "every 5 ft", "Preset 5ft Contour Interval"),
        FT10("c10", "every 10 ft", "Preset 10ft Contour Interval");

        companion object { fun of(key: String?): Contours = values().firstOrNull { it.key == key } ?: FT5 }
    }

    /** One download of raw lidar heights for a box: a GeoTIFF in a UTM zone the phone's elevation reader supports. */
    data class HeightsRequest(val url: String, val widthPx: Int, val heightPx: Int, val cellM: Double, val epsg: Int, val widthM: Double, val heightM: Double) {
        /** Rough download size (32-bit heights, deflate about halves them). */
        val approxBytes: Long get() = widthPx.toLong() * heightPx * 2
    }

    /** Longest side of a heights download; 3,000 px of 4-byte heights is about 36 MB before compression. */
    const val HEIGHTS_MAX_PX = 3000

    /**
     * The request for raw elevation (metres, NAVD88 where USGS has it) over a box (south, west, north, east): 1 m cells when the
     * box fits [maxPx] cells across, coarser otherwise. WGS84 UTM of the box centre (USGS reprojects for us), so the phone imports
     * it like any GeoTIFF elevation file. Null for a box that is empty or spans more than one UTM zone's usable width.
     */
    fun heightsRequest(s: Double, w: Double, n: Double, e: Double, maxPx: Int = HEIGHTS_MAX_PX): HeightsRequest? {
        if (!(n > s && e > w) || e - w > 6.0 || n - s > 6.0) return null
        val lat = (s + n) / 2; val lon = (w + e) / 2
        if (lat < -80 || lat > 84) return null
        val zone = (((lon + 180) / 6).toInt() % 60) + 1
        val epsg = (if (lat >= 0) 32600 else 32700) + zone
        val crs = Crs.fromEpsg(epsg) ?: return null
        val corners = listOf(s to w, s to e, n to w, n to e).map { crs.fromLatLon(it.first, it.second) }
        val x0 = corners.minOf { it.first }; val x1 = corners.maxOf { it.first }
        val y0 = corners.minOf { it.second }; val y1 = corners.maxOf { it.second }
        val wM = x1 - x0; val hM = y1 - y0
        val cell = maxOf(1.0, maxOf(wM, hM) / maxPx)
        val wp = maxOf(1, Math.ceil(wM / cell).toInt()); val hp = maxOf(1, Math.ceil(hM / cell).toInt())
        val bbox = String.format(Locale.ROOT, "%.1f,%.1f,%.1f,%.1f", x0, y0, x0 + wp * cell, y0 + hp * cell)
        val url = "https://$HOST$PATH?bbox=$bbox&bboxSR=$epsg&imageSR=$epsg&size=$wp,$hp&format=tiff&pixelType=F32" +
            "&noData=-9999&noDataInterpretation=esriNoDataMatchAny&interpolation=RSP_BilinearInterpolation&compression=LZ77" +
            "&renderingRule=${rule("None")}&f=image"
        return HeightsRequest(url, wp, hp, cell, epsg, wM, hM)
    }

    /** {"rasterFunction":"<name>"} written out URL-encoded, so MapLibre and URL parsers never see braces or spaces. */
    fun rule(rasterFunction: String): String =
        java.net.URLEncoder.encode("{\"rasterFunction\":\"$rasterFunction\"}", "UTF-8").replace("+", "%20")

    /** Address of one picture for the map tile z/x/y drawn with [rasterFunction], or null outside the zooms used. */
    fun url(z: Int, x: Int, y: Int, rasterFunction: String, minZoom: Int = MIN_ZOOM): String? {
        if (z < minZoom || z > MAX_ZOOM) return null
        val b = TileMath.bbox3857(z, x, y)
        val bbox = b.joinToString(",") { String.format(Locale.ROOT, "%.3f", it) }
        // png32 keeps see-through parts see-through (contours draw only the lines)
        return "https://$HOST$PATH?bbox=$bbox&bboxSR=3857&imageSR=3857&size=$PIXELS,$PIXELS&format=png32&renderingRule=${rule(rasterFunction)}&f=image"
    }

    fun hillshadeUrl(z: Int, x: Int, y: Int): String? = url(z, x, y, View.MULTI.rasterFunction)

    /** Picture address for a store key: a [View] key, or a [Contours] key (contours only from [CONTOUR_MIN_ZOOM]). Null for an unknown key. */
    fun urlFor(key: String, z: Int, x: Int, y: Int): String? {
        View.values().firstOrNull { it.key == key }?.let { return url(z, x, y, it.rasterFunction) }
        Contours.values().firstOrNull { it.key == key }?.let { return url(z, x, y, it.rasterFunction, CONTOUR_MIN_ZOOM) }
        if (key == COVERAGE_KEY) return coverageUrl(z, x, y)
        return null
    }
}
