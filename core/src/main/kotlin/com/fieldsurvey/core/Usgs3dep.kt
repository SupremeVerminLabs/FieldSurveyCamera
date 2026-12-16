package com.fieldsurvey.core

import java.util.Locale

/**
 * USGS 3D Elevation Program (3DEP) dynamic elevation service: a hillshade drawn on request from the best elevation USGS has.
 * Where an area was flown with lidar that is a 1 m bare-earth model (the service switches to it once a map pixel is 10 m or
 * finer, about map zoom 14); elsewhere it is the 1/3 arc-second model (about 10 m). United States only; public domain.
 */
object Usgs3dep {
    const val HOST = "elevation.nationalmap.gov"
    const val PATH = "/arcgis/rest/services/3DEPElevation/ImageServer/exportImage"
    /** Below this the hillshade is too coarse to help, and each request covers a huge area. */
    const val MIN_ZOOM = 5
    /** Finest zoom asked for (about 1 m per pixel at mid latitudes); the map magnifies beyond it. */
    const val MAX_ZOOM = 17
    /** From about this zoom 1 m lidar shows where it exists. */
    const val LIDAR_FROM_ZOOM = 14
    const val ATTRIBUTION = "USGS 3D Elevation Program (public domain)"

    /** Server-side drawing style, written out URL-encoded: {"rasterFunction":"Hillshade Multidirectional"} */
    private const val HILLSHADE = "%7B%22rasterFunction%22%3A%22Hillshade%20Multidirectional%22%7D"

    /** Address of one 256 px hillshade tile, or null outside the zooms used. */
    fun hillshadeUrl(z: Int, x: Int, y: Int): String? {
        if (z < MIN_ZOOM || z > MAX_ZOOM) return null
        val b = TileMath.bbox3857(z, x, y)
        val bbox = b.joinToString(",") { String.format(Locale.ROOT, "%.3f", it) }
        return "https://$HOST$PATH?bbox=$bbox&bboxSR=3857&imageSR=3857&size=256,256&format=png&renderingRule=$HILLSHADE&f=image"
    }
}
