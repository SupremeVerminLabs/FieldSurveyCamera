package com.fieldsurvey.app.map

import org.json.JSONArray
import org.json.JSONObject

/**
 * Style layers for the OpenStreetMap street map (OpenMapTiles schema, as served by OpenFreeMap). Two looks:
 *  - streets: a full map (water, woods, parks, buildings, every road class including dirt tracks and trails, names, peaks)
 *  - overlay: roads and names only, drawn over satellite imagery
 * Each has a day and a night palette (night is dark red on black, like the rest of the app in night mode).
 * No icons are used (they would need a sprite sheet); labels need the glyphs served by LocalTileServer.
 */
object OsmStyle {
    const val SOURCE = "s-osm"
    const val FONT = "Noto Sans Regular"; const val FONT_BOLD = "Noto Sans Bold"; const val FONT_ITALIC = "Noto Sans Italic"

    fun source(): JSONObject = JSONObject().put("type", "vector").put("tiles", JSONArray().put("${LocalTileServer.BASE}/osm/{z}/{x}/{y}.pbf"))
        .put("minzoom", 0).put("maxzoom", StreetMapStore.MAX_ZOOM).put("attribution", StreetMapStore.ATTRIBUTION)

    /** A JSON array from Kotlin values; nested lists become nested arrays (MapLibre expressions). */
    private fun e(vararg a: Any?): JSONArray = JSONArray().apply { a.forEach { put(conv(it)) } }
    private fun conv(v: Any?): Any? = when (v) { is List<*> -> JSONArray().apply { v.forEach { put(conv(it)) } }; is Array<*> -> JSONArray().apply { v.forEach { put(conv(it)) } }; else -> v }
    private fun get(k: String) = e("get", k)
    private fun cls(vararg c: String) = e("match", get("class"), JSONArray(c.toList()), true, false)
    private fun zoomRamp(vararg stops: Number): JSONArray { val a = e("interpolate", e("exponential", 1.5), e("zoom")); stops.forEach { a.put(it) }; return a }
    private fun notTunnelFilter(vararg c: String) = e("all", cls(*c), e("!=", get("brunnel"), "tunnel"))

    private class P(
        val water: String, val wood: String, val grass: String, val sand: String, val ice: String, val wetland: String,
        val residential: String, val industrial: String, val park: String, val building: String, val buildingLine: String,
        val boundary: String, val casing: String, val motorway: String, val trunk: String, val primary: String, val secondary: String,
        val minor: String, val track: String, val path: String, val rail: String, val text: String, val halo: String, val waterText: String, val peak: String,
    )
    private val DAY = P("#AAD3DF", "#CDE2B8", "#E2EDCF", "#F2E8C9", "#F7FBFF", "#D5E6D3", "#ECE7E1", "#E9E1DC", "#D3E8C0", "#DDD6CE", "#C9C0B5",
        "#9A8FA8", "#B5AA9C", "#F4A04A", "#F7BE5C", "#FCD88C", "#FFF0A8", "#FFFFFF", "#9C7A50", "#8B6B4A", "#9A9A9A", "#33302C", "#FFFFFF", "#3B6E8F", "#6B4E2E")
    private val NIGHT = P("#160000", "#2A0808", "#260707", "#2C0A0A", "#300C0C", "#220606", "#2E0A0A", "#2E0A0A", "#2C0909", "#3A0E0E", "#4A1414",
        "#7A2020", "#000000", "#D03434", "#B02C2C", "#962626", "#7E2020", "#5E1818", "#7A2222", "#6A1E1E", "#5A1A1A", "#FF7070", "#000000", "#C04848", "#FF8A80")

    fun streets(night: Boolean, visible: Boolean, op: Double): List<JSONObject> {
        val p = if (night) NIGHT else DAY
        val v = if (visible) "visible" else "none"
        val out = ArrayList<JSONObject>()
        fun layer(id: String, type: String, srcLayer: String, filter: JSONArray?, paint: JSONObject, layout: JSONObject = JSONObject(), minzoom: Double? = null) {
            out += JSONObject().put("id", "osm-$id").put("type", type).put("source", SOURCE).put("source-layer", srcLayer).apply { filter?.let { put("filter", it) }; minzoom?.let { put("minzoom", it) } }
                .put("layout", layout.put("visibility", v)).put("paint", paint)
        }
        fun fill(colour: String, a: Double = 1.0) = JSONObject().put("fill-color", colour).put("fill-opacity", a * op)

        layer("wood", "fill", "landcover", cls("wood", "forest"), fill(p.wood))
        layer("grass", "fill", "landcover", cls("grass", "farmland", "meadow", "scrub"), fill(p.grass, 0.8))
        layer("sand", "fill", "landcover", cls("sand", "rock"), fill(p.sand, 0.8))
        layer("wetland", "fill", "landcover", cls("wetland"), fill(p.wetland))
        layer("ice", "fill", "landcover", cls("ice", "glacier"), fill(p.ice))
        layer("residential", "fill", "landuse", cls("residential", "suburb", "neighbourhood", "commercial", "retail"), fill(p.residential, 0.8), minzoom = 9.0)
        layer("industrial", "fill", "landuse", cls("industrial", "railway", "quarry"), fill(p.industrial, 0.8), minzoom = 9.0)
        layer("park", "fill", "park", null, fill(p.park, 0.8))
        layer("water", "fill", "water", null, fill(p.water))
        layer("river", "line", "waterway", e("!=", get("class"), "stream"), JSONObject().put("line-color", p.water).put("line-width", zoomRamp(8, 0.8, 14, 2.5, 18, 8)).put("line-opacity", op), minzoom = 8.0)
        layer("stream", "line", "waterway", cls("stream", "ditch", "drain"), JSONObject().put("line-color", p.water).put("line-width", zoomRamp(12, 0.6, 18, 3)).put("line-opacity", op), minzoom = 12.0)
        layer("building", "fill", "building", null, fill(p.building).put("fill-outline-color", p.buildingLine), minzoom = 14.0)
        layer("state-line", "line", "boundary", e("all", e("==", get("admin_level"), 4), e("!=", get("maritime"), 1)),
            JSONObject().put("line-color", p.boundary).put("line-width", zoomRamp(4, 0.8, 12, 2)).put("line-dasharray", e(3, 2)).put("line-opacity", op))
        layer("country-line", "line", "boundary", e("all", e("==", get("admin_level"), 2), e("!=", get("maritime"), 1)),
            JSONObject().put("line-color", p.boundary).put("line-width", zoomRamp(3, 1, 12, 3)).put("line-opacity", op))

        // roads: dirt tracks and trails first (dashed), then casings, then fills, biggest on top
        val round = { JSONObject().put("line-join", "round").put("line-cap", "round") }
        layer("path", "line", "transportation", cls("path"), JSONObject().put("line-color", p.path).put("line-width", zoomRamp(13, 0.8, 18, 2)).put("line-dasharray", e(2, 1.5)).put("line-opacity", op), minzoom = 13.0)
        layer("track", "line", "transportation", cls("track"), JSONObject().put("line-color", p.track).put("line-width", zoomRamp(11, 0.8, 18, 3)).put("line-dasharray", e(3, 1.5)).put("line-opacity", op), minzoom = 11.0)
        layer("rail", "line", "transportation", cls("rail", "transit"), JSONObject().put("line-color", p.rail).put("line-width", zoomRamp(10, 0.8, 18, 2.5)).put("line-opacity", op), minzoom = 10.0)
        val roads = listOf(
            Triple(arrayOf("service"), p.minor, Triple(14.0, 0.5, 6.0)),
            Triple(arrayOf("minor", "minor_construction"), p.minor, Triple(12.0, 0.6, 11.0)),
            Triple(arrayOf("tertiary", "tertiary_construction"), p.minor, Triple(10.0, 0.8, 13.0)),
            Triple(arrayOf("secondary", "secondary_construction"), p.secondary, Triple(8.0, 0.9, 15.0)),
            Triple(arrayOf("primary", "primary_construction"), p.primary, Triple(7.0, 1.0, 17.0)),
            Triple(arrayOf("trunk", "trunk_construction"), p.trunk, Triple(5.0, 1.1, 18.0)),
            Triple(arrayOf("motorway", "motorway_construction"), p.motorway, Triple(4.0, 1.2, 19.0)),
        )
        for ((c, _, w) in roads) layer("case-${c[0]}", "line", "transportation", notTunnelFilter(*c),
            JSONObject().put("line-color", p.casing).put("line-width", zoomRamp(w.first, w.second + 1.0, 18, w.third + 2.5)).put("line-opacity", op), round(), minzoom = w.first)
        for ((c, colour, w) in roads) layer("road-${c[0]}", "line", "transportation", notTunnelFilter(*c),
            JSONObject().put("line-color", colour).put("line-width", zoomRamp(w.first, w.second, 18, w.third)).put("line-opacity", op), round(), minzoom = w.first)
        layer("tunnel", "line", "transportation", e("all", e("==", get("brunnel"), "tunnel"), cls("motorway", "trunk", "primary", "secondary", "tertiary", "minor")),
            JSONObject().put("line-color", p.casing).put("line-width", zoomRamp(10, 0.8, 18, 6)).put("line-dasharray", e(2, 2)).put("line-opacity", op), minzoom = 10.0)

        out += labels("osm", p, v, op, overlay = false)
        return out
    }

    /** Roads and names only, for drawing over satellite imagery. */
    fun overlay(night: Boolean, visible: Boolean, op: Double): List<JSONObject> {
        val v = if (visible) "visible" else "none"
        val major = if (night) "#D03434" else "#FFD54F"; val minor = if (night) "#8A2424" else "#FFFFFF"; val dirt = if (night) "#7A2222" else "#FFCC80"
        val p = if (night) NIGHT else P("#9FD3F0", "", "", "", "", "", "", "", "", "", "", "#FFFFFF", "#000000", major, major, major, minor, minor, dirt, dirt, "#DDDDDD", "#FFFFFF", "#000000", "#9FD3F0", "#FFFFFF")
        val out = ArrayList<JSONObject>()
        fun line(id: String, filter: JSONArray, colour: String, width: JSONArray, minzoom: Double, dash: JSONArray? = null, a: Double = 0.9) {
            out += JSONObject().put("id", "osmo-$id").put("type", "line").put("source", SOURCE).put("source-layer", "transportation").put("filter", filter).put("minzoom", minzoom)
                .put("layout", JSONObject().put("visibility", v).put("line-join", "round").put("line-cap", "round"))
                .put("paint", JSONObject().put("line-color", colour).put("line-width", width).put("line-opacity", a * op).apply { dash?.let { put("line-dasharray", it) } })
        }
        line("track", cls("track", "path"), dirt, zoomRamp(12, 0.8, 18, 2.5), 12.0, e(3, 1.5), 0.85)
        line("minor", cls("minor", "service", "tertiary"), minor, zoomRamp(12, 0.6, 18, 4), 12.0, a = 0.7)
        line("major", cls("motorway", "trunk", "primary", "secondary"), major, zoomRamp(6, 0.8, 18, 6), 6.0)
        out += labels("osmo", p, v, op, overlay = true)
        return out
    }

    private fun labels(prefix: String, p: P, v: String, op: Double, overlay: Boolean): List<JSONObject> {
        val out = ArrayList<JSONObject>()
        val haloW = if (overlay) 2.0 else 1.5
        fun sym(id: String, srcLayer: String, filter: JSONArray?, layout: JSONObject, colour: String, minzoom: Double? = null) {
            out += JSONObject().put("id", "$prefix-$id").put("type", "symbol").put("source", SOURCE).put("source-layer", srcLayer).apply { filter?.let { put("filter", it) }; minzoom?.let { put("minzoom", it) } }
                .put("layout", layout.put("visibility", v))
                .put("paint", JSONObject().put("text-color", colour).put("text-halo-color", p.halo).put("text-halo-width", haloW).put("text-opacity", op))
        }
        val name = e("coalesce", get("name:latin"), get("name"))
        // road names follow the road; highways show their route number
        val roadText = e("case", e("all", e("has", "ref"), cls("motorway", "trunk")), get("ref"), e("coalesce", get("name:latin"), get("name"), get("ref")))
        sym("road-name", "transportation_name", null, JSONObject().put("symbol-placement", "line").put("text-field", roadText).put("text-font", e(FONT))
            .put("text-size", zoomRamp(10, 10, 18, 15)).put("text-max-angle", 30).put("symbol-spacing", 300), p.text, 10.0)
        sym("water-name-line", "water_name", e("==", e("geometry-type"), "LineString"), JSONObject().put("symbol-placement", "line").put("text-field", name).put("text-font", e(FONT_ITALIC)).put("text-size", 12), p.waterText, 9.0)
        sym("water-name", "water_name", e("==", e("geometry-type"), "Point"), JSONObject().put("text-field", name).put("text-font", e(FONT_ITALIC)).put("text-size", 12).put("text-max-width", 8), p.waterText)
        // peaks: a small dot and the name with height in feet (OpenStreetMap height, not a survey value)
        out += JSONObject().put("id", "$prefix-peak-dot").put("type", "circle").put("source", SOURCE).put("source-layer", "mountain_peak").put("minzoom", 10.0)
            .put("layout", JSONObject().put("visibility", v)).put("paint", JSONObject().put("circle-color", p.peak).put("circle-radius", 3).put("circle-stroke-color", p.halo).put("circle-stroke-width", 1).put("circle-opacity", op).put("circle-stroke-opacity", op))
        sym("peak", "mountain_peak", null, JSONObject().put("text-field", e("case", e("has", "ele_ft"), e("concat", name, "\n", e("to-string", get("ele_ft")), " ft"), name))
            .put("text-font", e(FONT)).put("text-size", 11).put("text-anchor", "top").put("text-offset", e(0, 0.5)).put("text-max-width", 9), p.peak, 10.0)
        // places, biggest first so they win when labels collide
        val placeSize = e("match", get("class"), e("city"), 16, e("town"), 14, e("village"), 12.5, e("suburb", "neighbourhood", "quarter"), 11.5, 11)
        sym("place", "place", cls("city", "town", "village", "hamlet", "suburb", "neighbourhood", "quarter", "locality", "isolated_dwelling"),
            JSONObject().put("text-field", name).put("text-font", e("match", get("class"), e("city", "town"), e("literal", e(FONT_BOLD)), e("literal", e(FONT))))
                .put("text-size", placeSize).put("text-max-width", 8).put("symbol-sort-key", e("match", get("class"), e("city"), 0, e("town"), 1, e("village"), 2, 3)), p.text)
        return out
    }
}
