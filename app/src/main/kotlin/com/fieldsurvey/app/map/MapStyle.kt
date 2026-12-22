package com.fieldsurvey.app.map

import com.fieldsurvey.core.TerrainStyle
import org.json.JSONArray
import org.json.JSONObject

/**
 * Builds the MapLibre style JSON (spec v8) from the layer manager. Only the street map draws text (its glyphs come through
 * LocalTileServer and are kept on the phone); other names are drawn by the app over the map. No sprites are used.
 * Data sources start empty and are filled by the screen.
 */
object MapStyle {
    /** GeoJSON sources the screen fills after the style loads. */
    val DATA_SOURCES = listOf("photos", "cones", "targets", "uncertainty", "recon", "markers", "tracks", "livetrack", "position", "measure", "selection")

    /** Layer ids the screen can tap on, by kind. */
    val TAPPABLE = mutableListOf("photos-c", "targets-c", "markers-c")

    fun build(cfg: MapConfig, datasets: List<DatasetInfo>, server: LocalTileServer, store: DatasetStore, night: Boolean): String {
        val sources = JSONObject(); val layers = JSONArray()
        fun vis(on: Boolean) = JSONObject().put("visibility", if (on) "visible" else "none")
        val tappable = mutableListOf("photos-c", "targets-c", "markers-c")
        // with the street map on (by day) the built-in map underneath uses the street map's light colours, so areas with no street tiles still match
        val light = !night && cfg.layers.any { it.id == "osm:streets" && it.visible }
        layers.put(JSONObject().put("id", "bg").put("type", "background").put("paint", JSONObject().put("background-color", if (night) "#140000" else if (light) "#ECE7E1" else "#1E2328")))

        for (st in cfg.layers) {
            val id = st.id; val op = st.opacity.toDouble()
            when {
                id == "base:usa" -> {
                    // built-in basic map (Natural Earth, public domain): land, states, lakes, cities. Names are drawn by the app.
                    sources.put("s-base", JSONObject().put("type", "geojson").put("data", "${LocalTileServer.BASE}/base/usa.geojson"))
                    fun k(vararg kinds: String) = JSONArray(listOf("match", JSONArray(listOf("get", "kind")), JSONArray(kinds.toList()), true, false))
                    val land = if (night) "#2A0A0A" else if (light) "#ECE7E1" else "#2E353D"; val state = if (night) "#3A0E0E" else if (light) "#EFEAE4" else "#353D46"
                    val line = if (night) "#7A2020" else if (light) "#9A8FA8" else "#7D8A99"; val water = if (night) "#100000" else if (light) "#AAD3DF" else "#1A2A3A"
                    layers.put(JSONObject().put("id", "base-land").put("type", "fill").put("source", "s-base").put("filter", k("country", "usa")).put("layout", vis(st.visible)).put("paint", JSONObject().put("fill-color", land).put("fill-opacity", op)))
                    layers.put(JSONObject().put("id", "base-state").put("type", "fill").put("source", "s-base").put("filter", k("state")).put("layout", vis(st.visible)).put("paint", JSONObject().put("fill-color", state).put("fill-opacity", op)))
                    layers.put(JSONObject().put("id", "base-lake").put("type", "fill").put("source", "s-base").put("filter", k("lake")).put("layout", vis(st.visible)).put("paint", JSONObject().put("fill-color", water).put("fill-opacity", op)))
                    layers.put(JSONObject().put("id", "base-state-l").put("type", "line").put("source", "s-base").put("filter", k("state")).put("layout", vis(st.visible)).put("paint", JSONObject().put("line-color", line).put("line-width", 1).put("line-opacity", op)))
                    layers.put(JSONObject().put("id", "base-country-l").put("type", "line").put("source", "s-base").put("filter", k("country", "usa")).put("layout", vis(st.visible)).put("paint", JSONObject().put("line-color", line).put("line-width", 2).put("line-opacity", op)))
                    layers.put(JSONObject().put("id", "base-city").put("type", "circle").put("source", "s-base").put("filter", k("city")).put("minzoom", 4.5).put("layout", vis(st.visible))
                        .put("paint", JSONObject().put("circle-color", if (night) "#FF5252" else if (light) "#33302C" else "#ECEFF1").put("circle-radius", 3).put("circle-opacity", op)))
                }
                id == "base:detail" -> {
                    // major roads (interstates, US and state highways) and named peaks from Natural Earth (public domain). Route numbers and peak names are drawn by the app.
                    sources.put("s-roads", JSONObject().put("type", "geojson").put("data", "${LocalTileServer.BASE}/base/roads.geojson"))
                    sources.put("s-peaks", JSONObject().put("type", "geojson").put("data", "${LocalTileServer.BASE}/base/peaks.geojson"))
                    fun cls(c: String) = JSONArray(listOf("==", JSONArray(listOf("get", "cls")), c))
                    fun width(a: Double, b: Double) = JSONArray(listOf("interpolate", JSONArray(listOf("linear")), JSONArray(listOf("zoom")), 4, a, 10, b, 14, b * 2))
                    val roadStyles = listOf(
                        Triple("other", if (night) "#4A1414" else if (light) "#C9C0B5" else "#5A6672", Triple(7.5, 0.6, 1.2)),
                        Triple("state", if (night) "#6A1A1A" else if (light) "#C9C0B5" else "#7B8794", Triple(7.0, 0.8, 1.6)),
                        Triple("us", if (night) "#8A2424" else if (light) "#E8C27A" else "#A9B4C0", Triple(6.0, 1.0, 2.0)),
                        Triple("interstate", if (night) "#C03030" else if (light) "#F4A04A" else "#FFB74D", Triple(4.5, 1.2, 2.6)),
                    )
                    for ((c, colour, w) in roadStyles) {
                        layers.put(JSONObject().put("id", "base-road-$c").put("type", "line").put("source", "s-roads").put("filter", cls(c)).put("minzoom", w.first)
                            .put("layout", JSONObject().put("visibility", if (st.visible) "visible" else "none").put("line-join", "round").put("line-cap", "round"))
                            .put("paint", JSONObject().put("line-color", colour).put("line-width", width(w.second, w.third)).put("line-opacity", op)))
                    }
                    layers.put(JSONObject().put("id", "base-peak").put("type", "circle").put("source", "s-peaks").put("minzoom", 4.5).put("layout", vis(st.visible))
                        .put("paint", JSONObject().put("circle-color", if (night) "#FF8A80" else "#FFCC80").put("circle-radius", 3.5).put("circle-stroke-color", "#000000").put("circle-stroke-width", 1).put("circle-opacity", op).put("circle-stroke-opacity", op)))
                }
                id == "osm:streets" || id == "osm:overlay" -> {
                    // OpenStreetMap street map (OpenFreeMap tiles): saved areas work offline, elsewhere it needs signal
                    if (!sources.has(OsmStyle.SOURCE)) sources.put(OsmStyle.SOURCE, OsmStyle.source())
                    (if (id == "osm:streets") OsmStyle.streets(night, st.visible, op) else OsmStyle.overlay(night, st.visible, op)).forEach { layers.put(it) }
                }
                id == "online:topo" || id == "online:imagery" || id == MapLayerStore.HYDRO -> {
                    // live USGS National Map tiles (public domain). If the phone has no signal the tiles simply fail and the built-in map below shows through.
                    val svc = when (id) { "online:topo" -> LocalTileServer.USGS_TOPO; MapLayerStore.HYDRO -> LocalTileServer.USGS_HYDRO; else -> LocalTileServer.USGS_IMAGERY }
                    sources.put("s-$id", JSONObject().put("type", "raster").put("tiles", JSONArray().put("${LocalTileServer.ONLINE_BASE}/$svc/MapServer/tile/{z}/{y}/{x}")).put("tileSize", 256)
                        .put("minzoom", 0).put("maxzoom", 16).put("attribution", when (id) { "online:imagery" -> "USDA, USGS The National Map: Orthoimagery (public domain)"; MapLayerStore.HYDRO -> "USGS The National Map: National Hydrography Dataset (public domain)"; else -> "USGS The National Map (public domain)" }))
                    layers.put(JSONObject().put("id", id).put("type", "raster").put("source", "s-$id").put("layout", vis(st.visible)).put("paint", JSONObject().put("raster-opacity", op)))
                }
                id == MapLayerStore.OPENTOPO -> {
                    // OpenTopoMap, live from its own server (CC-BY-SA); no signal: tiles fail and the map below shows through
                    sources.put("s-$id", JSONObject().put("type", "raster").put("tiles", JSONArray().put(LocalTileServer.OPENTOPO_TILES)).put("tileSize", 256)
                        .put("minzoom", 0).put("maxzoom", 17).put("attribution", LocalTileServer.OPENTOPO_ATTRIBUTION))
                    layers.put(JSONObject().put("id", id).put("type", "raster").put("source", "s-$id").put("layout", vis(st.visible)).put("paint", JSONObject().put("raster-opacity", op)))
                }
                id == MapLayerStore.LIDAR_COVERAGE -> {
                    // where 1 m lidar exists, from the USGS 3DEP index (kept once looked at, like the lidar pictures)
                    sources.put("s-$id", JSONObject().put("type", "raster").put("tiles", JSONArray().put("${LocalTileServer.BASE}/lidar/${com.fieldsurvey.core.Usgs3dep.COVERAGE_KEY}/{z}/{x}/{y}.png")).put("tileSize", 256)
                        .put("minzoom", com.fieldsurvey.core.Usgs3dep.MIN_ZOOM).put("maxzoom", com.fieldsurvey.core.Usgs3dep.MAX_ZOOM).put("attribution", com.fieldsurvey.core.Usgs3dep.ATTRIBUTION))
                    layers.put(JSONObject().put("id", id).put("type", "raster").put("source", "s-$id").put("layout", vis(st.visible)).put("paint", JSONObject().put("raster-opacity", op)))
                }
                id == MapLayerStore.LIDAR || id == MapLayerStore.LIDAR_CONTOURS -> {
                    // lidar from USGS 3DEP, fetched by the phone's own tile server (saved areas first, then what was looked at); no signal and not saved: the map below shows through.
                    // The drawing is part of the address, so changing it loads fresh pictures and each drawing keeps its own.
                    val contours = id == MapLayerStore.LIDAR_CONTOURS
                    val key = if (contours) com.fieldsurvey.core.Usgs3dep.Contours.of(cfg.lidarContours).key else com.fieldsurvey.core.Usgs3dep.View.of(cfg.lidarView).key
                    sources.put("s-$id", JSONObject().put("type", "raster").put("tiles", JSONArray().put("${LocalTileServer.BASE}/lidar/$key/{z}/{x}/{y}.png")).put("tileSize", 256)
                        .put("minzoom", if (contours) com.fieldsurvey.core.Usgs3dep.CONTOUR_MIN_ZOOM else com.fieldsurvey.core.Usgs3dep.MIN_ZOOM)
                        .put("maxzoom", com.fieldsurvey.core.Usgs3dep.MAX_ZOOM).put("attribution", com.fieldsurvey.core.Usgs3dep.ATTRIBUTION))
                    layers.put(JSONObject().put("id", id).put("type", "raster").put("source", "s-$id").put("layout", vis(st.visible)).put("paint", JSONObject().put("raster-opacity", op)))
                }
                id.startsWith("img:") -> {
                    val d = datasets.firstOrNull { it.id == id.substring(4) && it.enabled } ?: continue
                    val src = JSONObject().put("type", "raster").put("tiles", JSONArray().put("${LocalTileServer.BASE}/mbt/${d.id}/{z}/{x}/{y}")).put("tileSize", 256)
                        .put("minzoom", d.minZoom ?: 0).put("maxzoom", d.maxZoom ?: 18)
                    d.bounds?.let { b -> src.put("bounds", JSONArray(listOf(b[1], b[0], b[3], b[2]))) }
                    d.attribution?.let { src.put("attribution", it) }
                    sources.put("s-$id", src)
                    layers.put(JSONObject().put("id", id).put("type", "raster").put("source", "s-$id").put("layout", vis(st.visible)).put("paint", JSONObject().put("raster-opacity", op)))
                }
                id.startsWith("ter:") -> {
                    val style = runCatching { TerrainStyle.valueOf(id.removePrefix("ter:")) }.getOrNull() ?: continue
                    val dems = datasets.filter { it.kind == DatasetKind.DEM && it.enabled && it.bounds != null }
                    if (dems.isEmpty() && !st.visible) continue
                    var p = cfg.terrain
                    if (style == TerrainStyle.ELEVATION) p = p.copy(minM = datasets.filter { it.kind == DatasetKind.DEM && it.enabled }.mapNotNull { it.minM }.minOrNull(), maxM = datasets.filter { it.kind == DatasetKind.DEM && it.enabled }.mapNotNull { it.maxM }.maxOrNull())
                    server.setParams(style, p)
                    val key = server.key(style, p)
                    // maxzoom = native zoom of the finest DEM: beyond it MapLibre only magnifies (no invented detail)
                    val maxZ = dems.mapNotNull { it.maxZoom }.maxOrNull() ?: 14
                    val src = JSONObject().put("type", "raster").put("tiles", JSONArray().put("${LocalTileServer.BASE}/ter/${style.name}/$key/{z}/{x}/{y}.png")).put("tileSize", 256)
                        .put("minzoom", 0).put("maxzoom", maxZ)
                    if (dems.isNotEmpty()) src.put("bounds", JSONArray(listOf(dems.minOf { it.bounds!![1] }, dems.minOf { it.bounds!![0] }, dems.maxOf { it.bounds!![3] }, dems.maxOf { it.bounds!![2] })))
                    sources.put("s-$id", src)
                    layers.put(JSONObject().put("id", id).put("type", "raster").put("source", "s-$id").put("layout", vis(st.visible))
                        .put("paint", JSONObject().put("raster-opacity", op).put("raster-fade-duration", 0)))
                }
                id.startsWith("vec:") -> {
                    val d = datasets.firstOrNull { it.id == id.substring(4) && it.enabled } ?: continue
                    val data = runCatching { JSONObject(store.features(d.id)) }.getOrElse {
                        com.fieldsurvey.app.data.DiagnosticLog.add("Imported layer ${d.name} could not be read: ${it.message}"); continue
                    }
                    sources.put("s-$id", JSONObject().put("type", "geojson").put("data", data))
                    store.overlays(d.id).forEachIndexed { i, o ->
                        sources.put("s-$id-o$i", JSONObject().put("type", "image").put("url", "${LocalTileServer.BASE}/img/${d.id}/${o.file}").put("coordinates", JSONArray(o.corners.map { JSONArray(it) })))
                        layers.put(JSONObject().put("id", "$id-o$i").put("type", "raster").put("source", "s-$id-o$i").put("layout", vis(st.visible)).put("paint", JSONObject().put("raster-opacity", op)))
                    }
                    fun get(k: String, dflt: Any) = JSONArray(listOf("coalesce", JSONArray(listOf("get", k)), dflt))
                    layers.put(JSONObject().put("id", "$id-f").put("type", "fill").put("source", "s-$id").put("filter", JSONArray(listOf("==", JSONArray(listOf("get", "kind")), "polygon"))).put("layout", vis(st.visible))
                        .put("paint", JSONObject().put("fill-color", get("fill", "#00E5FF")).put("fill-opacity", JSONArray(listOf("*", op, get("fillOpacity", 0.25))))))
                    layers.put(JSONObject().put("id", "$id-l").put("type", "line").put("source", "s-$id").put("filter", JSONArray(listOf("!=", JSONArray(listOf("get", "kind")), "point"))).put("layout", vis(st.visible))
                        .put("paint", JSONObject().put("line-color", get("stroke", "#00E5FF")).put("line-width", get("width", 2.5)).put("line-opacity", op)))
                    layers.put(JSONObject().put("id", "$id-c").put("type", "circle").put("source", "s-$id").put("filter", JSONArray(listOf("==", JSONArray(listOf("get", "kind")), "point"))).put("layout", vis(st.visible))
                        .put("paint", JSONObject().put("circle-color", get("stroke", "#00E5FF")).put("circle-radius", 6).put("circle-stroke-color", "#000000").put("circle-stroke-width", 1.5).put("circle-opacity", op).put("circle-stroke-opacity", op)))
                    tappable += listOf("$id-c", "$id-l", "$id-f")
                }
                id == "srv:tracks" -> {
                    line(layers, "tracks", "#FFA000", 3.0, st, op); line(layers, "livetrack", "#FF1744", 4.0, st, op)
                }
                id == "srv:cones" -> {
                    layers.put(JSONObject().put("id", "cones-f").put("type", "fill").put("source", "cones").put("layout", vis(st.visible)).put("paint", JSONObject().put("fill-color", "#40C4FF").put("fill-opacity", 0.18 * op)))
                    layers.put(JSONObject().put("id", "cones-l").put("type", "line").put("source", "cones").put("layout", vis(st.visible)).put("paint", JSONObject().put("line-color", "#40C4FF").put("line-width", 1).put("line-opacity", 0.8 * op)))
                }
                id == "srv:photos" -> circle(layers, "photos", "#2979FF", "#FFFFFF", 6.0, st, op)
                id == "srv:targets" -> {
                    layers.put(JSONObject().put("id", "uncertainty-f").put("type", "fill").put("source", "uncertainty").put("layout", vis(st.visible)).put("paint", JSONObject().put("fill-color", "#FF9100").put("fill-opacity", 0.15 * op)))
                    // estimated locations: hollow orange rings, never the same look as a measured camera position
                    layers.put(JSONObject().put("id", "targets-c").put("type", "circle").put("source", "targets").put("layout", vis(st.visible))
                        .put("paint", JSONObject().put("circle-color", "rgba(0,0,0,0)").put("circle-radius", 7).put("circle-stroke-color", JSONArray(listOf("match", JSONArray(listOf("get", "kind")), "point", "#E040FB", "#FF9100"))).put("circle-stroke-width", 3).put("circle-stroke-opacity", op)))
                }
                id == "srv:recon" -> {
                    // estimated from several photos: magenta, grey when an input photo has changed since (stale). Never the look of a measured point.
                    fun kind(k: String) = JSONArray(listOf("==", JSONArray(listOf("get", "kind")), k))
                    val colour = JSONArray(listOf("case", JSONArray(listOf("==", JSONArray(listOf("get", "stale")), true)), "#9E9E9E", "#E040FB"))
                    val dash = JSONArray(listOf(2, 2))
                    layers.put(JSONObject().put("id", "recon-ellipse-f").put("type", "fill").put("source", "recon").put("filter", kind("recon-ellipse")).put("layout", vis(st.visible)).put("paint", JSONObject().put("fill-color", colour).put("fill-opacity", 0.14 * op)))
                    layers.put(JSONObject().put("id", "recon-ellipse-l").put("type", "line").put("source", "recon").put("filter", kind("recon-ellipse")).put("layout", vis(st.visible)).put("paint", JSONObject().put("line-color", colour).put("line-width", 2).put("line-opacity", op)))
                    layers.put(JSONObject().put("id", "recon-wedge-f").put("type", "fill").put("source", "recon").put("filter", kind("recon-wedge")).put("layout", vis(st.visible)).put("paint", JSONObject().put("fill-color", colour).put("fill-opacity", 0.10 * op)))
                    layers.put(JSONObject().put("id", "recon-excluded-l").put("type", "line").put("source", "recon").put("filter", kind("recon-excluded")).put("layout", vis(st.visible)).put("paint", JSONObject().put("line-color", "#9E9E9E").put("line-width", 1.5).put("line-dasharray", dash).put("line-opacity", op)))
                    // a line that misses the combined fix by more than twice what was expected is drawn dashed
                    layers.put(JSONObject().put("id", "recon-line-l").put("type", "line").put("source", "recon").put("filter", JSONArray(listOf("all", kind("recon-line"), JSONArray(listOf("!=", JSONArray(listOf("get", "miss")), true))))).put("layout", vis(st.visible)).put("paint", JSONObject().put("line-color", colour).put("line-width", 1.5).put("line-opacity", op)))
                    layers.put(JSONObject().put("id", "recon-miss-l").put("type", "line").put("source", "recon").put("filter", JSONArray(listOf("all", kind("recon-line"), JSONArray(listOf("==", JSONArray(listOf("get", "miss")), true))))).put("layout", vis(st.visible)).put("paint", JSONObject().put("line-color", "#FFB300").put("line-width", 2).put("line-dasharray", dash).put("line-opacity", op)))
                    layers.put(JSONObject().put("id", "recon-fix-c").put("type", "circle").put("source", "recon").put("filter", kind("recon-fix")).put("layout", vis(st.visible))
                        .put("paint", JSONObject().put("circle-color", "rgba(0,0,0,0)").put("circle-radius", 6).put("circle-stroke-color", colour).put("circle-stroke-width", 3).put("circle-stroke-opacity", op)))
                }
                id == "srv:markers" -> circle(layers, "markers", "#FF1744", "#FFFFFF", 7.0, st, op)
            }
        }
        // always on top: measuring, selection, current position
        line(layers, "measure", "#FFEA00", 3.0, null, 1.0)
        layers.put(JSONObject().put("id", "measure-c").put("type", "circle").put("source", "measure").put("filter", JSONArray(listOf("==", JSONArray(listOf("geometry-type")), "Point"))).put("paint", JSONObject().put("circle-color", "#FFEA00").put("circle-radius", 5)))
        layers.put(JSONObject().put("id", "selection-c").put("type", "circle").put("source", "selection").put("paint", JSONObject().put("circle-color", "rgba(0,0,0,0)").put("circle-radius", 13).put("circle-stroke-color", "#FFFFFF").put("circle-stroke-width", 3)))
        layers.put(JSONObject().put("id", "pos-acc").put("type", "fill").put("source", "position").put("filter", JSONArray(listOf("==", JSONArray(listOf("get", "kind")), "accuracy"))).put("paint", JSONObject().put("fill-color", "#00B0FF").put("fill-opacity", 0.15)))
        layers.put(JSONObject().put("id", "pos-head").put("type", "fill").put("source", "position").put("filter", JSONArray(listOf("==", JSONArray(listOf("get", "kind")), "heading"))).put("paint", JSONObject().put("fill-color", "#00B0FF").put("fill-opacity", 0.45)))
        layers.put(JSONObject().put("id", "pos-axis").put("type", "line").put("source", "position").put("filter", JSONArray(listOf("==", JSONArray(listOf("get", "kind")), "headingaxis"))).put("paint", JSONObject().put("line-color", "#FFFFFF").put("line-width", 1.5).put("line-opacity", 0.9)))
        layers.put(JSONObject().put("id", "pos-dot").put("type", "circle").put("source", "position").put("filter", JSONArray(listOf("match", JSONArray(listOf("get", "kind")), JSONArray(listOf("me", "stale")), true, false))).put("paint",
            JSONObject().put("circle-color", JSONArray(listOf("match", JSONArray(listOf("get", "kind")), "stale", "#9E9E9E", "#00B0FF"))).put("circle-radius", 7).put("circle-stroke-color", "#FFFFFF").put("circle-stroke-width", 2.5)))

        // night: the map's own drawings and imported layers go red, pictures go grey and dim (the base and street maps have their own night colours)
        if (night) for (i in 0 until layers.length()) {
            val l = layers.getJSONObject(i); val src = l.optString("source")
            if (l.optString("type") == "raster" || src in DATA_SOURCES || src.startsWith("s-vec:")) NightColours.layer(l)
        }
        for (s in DATA_SOURCES) if (!sources.has(s)) sources.put(s, JSONObject().put("type", "geojson").put("data", JSONObject().put("type", "FeatureCollection").put("features", JSONArray())))
        TAPPABLE.clear(); TAPPABLE += tappable
        return JSONObject().put("version", 8).put("name", "FieldSurvey offline").put("glyphs", "${LocalTileServer.BASE}/fonts/{fontstack}/{range}.pbf").put("sources", sources).put("layers", layers).toString()
    }

    private fun line(layers: JSONArray, src: String, colour: String, w: Double, st: LayerState?, op: Double) {
        layers.put(JSONObject().put("id", "$src-l").put("type", "line").put("source", src).put("layout", JSONObject().put("visibility", if (st?.visible != false) "visible" else "none").put("line-join", "round").put("line-cap", "round"))
            .put("paint", JSONObject().put("line-color", colour).put("line-width", w).put("line-opacity", op)))
    }

    private fun circle(layers: JSONArray, src: String, colour: String, stroke: String, r: Double, st: LayerState, op: Double) {
        layers.put(JSONObject().put("id", "$src-c").put("type", "circle").put("source", src).put("layout", JSONObject().put("visibility", if (st.visible) "visible" else "none"))
            .put("paint", JSONObject().put("circle-color", colour).put("circle-radius", r).put("circle-stroke-color", stroke).put("circle-stroke-width", 2).put("circle-opacity", op).put("circle-stroke-opacity", op)))
    }
}
