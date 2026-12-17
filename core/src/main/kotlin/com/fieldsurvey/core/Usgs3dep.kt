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
        return null
    }
}
