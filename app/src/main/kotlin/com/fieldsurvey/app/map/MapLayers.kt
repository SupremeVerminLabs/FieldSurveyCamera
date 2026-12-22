package com.fieldsurvey.app.map

import android.content.Context
import com.fieldsurvey.core.TerrainParams
import com.fieldsurvey.core.TerrainStyle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject

/** One entry in the layer manager. Ids: img:<dataset>, ter:<STYLE>, vec:<dataset>, srv:<photos|cones|targets|recon|markers|tracks>. */
data class LayerState(val id: String, val visible: Boolean, val opacity: Float)

data class MapConfig(
    /** Bottom to top. */
    val layers: List<LayerState>,
    val terrain: TerrainParams,
    /** Show only this project's photos and tracks (null = all). */
    val project: String?,
    val coneLengthM: Double,
    /** How the lidar layer is drawn: a [com.fieldsurvey.core.Usgs3dep.View] key. */
    val lidarView: String = com.fieldsurvey.core.Usgs3dep.View.MULTI.key,
    /** Lidar contour spacing: a [com.fieldsurvey.core.Usgs3dep.Contours] key. */
    val lidarContours: String = com.fieldsurvey.core.Usgs3dep.Contours.FT5.key,
)

/** Persisted layer manager state; reconciles with the datasets that exist (new datasets appear, deleted ones disappear). */
class MapLayerStore(context: Context) {
    private val prefs = context.getSharedPreferences("map_layers", Context.MODE_PRIVATE)
    private val _cfg = MutableStateFlow(load())
    val config: StateFlow<MapConfig> = _cfg

    companion object {
        /** Lidar hillshade from the USGS 3DEP elevation service. */
        const val LIDAR = "lidar:hillshade"
        /** Contour lines drawn from the same lidar. */
        const val LIDAR_CONTOURS = "lidar:contours"
        /** Where 1 m lidar has been flown (USGS 3DEP index), as a light fill. */
        const val LIDAR_COVERAGE = "lidar:coverage"
        const val OPENTOPO = "online:opentopo"
        const val HYDRO = "online:hydro"
        val SURVEY = listOf("srv:tracks", "srv:cones", "srv:photos", "srv:targets", "srv:recon", "srv:markers")
        fun label(id: String, datasets: List<DatasetInfo>): String = when {
            id == "base:usa" -> "Basic USA map (states, lakes, cities)"
            id == "base:detail" -> "Major roads and mountain peaks"
            id == "osm:streets" -> "Street map (OpenStreetMap; save areas for offline use)"
            id == "osm:overlay" -> "Roads and names over satellite (OpenStreetMap)"
            id == "online:topo" -> "Online topo map (USGS, US only; needs signal)"
            id == "online:imagery" -> "Online satellite imagery (USGS, US only; needs signal)"
            id == LIDAR -> "Lidar (USGS 3DEP, US only; needs signal unless saved)"
            id == LIDAR_CONTOURS -> "Lidar contour lines (USGS 3DEP; close in only)"
            id == LIDAR_COVERAGE -> "Where 1 m lidar exists (USGS 3DEP index; needs signal)"
            id == OPENTOPO -> "OpenTopoMap (contours and trails; needs signal)"
            id == HYDRO -> "Streams and lakes (USGS; needs signal)"
            id.startsWith("ter:") -> runCatching { TerrainStyle.valueOf(id.removePrefix("ter:")).label }.getOrDefault(id)
            id.startsWith("img:") || id.startsWith("vec:") -> datasets.firstOrNull { it.id == id.substring(4) }?.name ?: id
            else -> when (id) { "srv:tracks" -> "GPS tracks"; "srv:cones" -> "Photo view cones (estimated viewing geometry)"; "srv:photos" -> "Photo positions"; "srv:targets" -> "Estimated targets and points"; "srv:recon" -> "Reconciled positions (estimated from several photos)"; "srv:markers" -> "Markers"; else -> id }
        }
    }

    private fun defaults(): List<LayerState> = listOf(LayerState("base:usa", true, 1f), LayerState("base:detail", true, 1f), LayerState("osm:streets", true, 1f),
        LayerState("online:topo", false, 1f), LayerState(OPENTOPO, false, 1f), LayerState("online:imagery", false, 1f), LayerState(LIDAR, false, 0.55f),
        LayerState(LIDAR_CONTOURS, false, 1f), LayerState(LIDAR_COVERAGE, false, 0.35f), LayerState(HYDRO, false, 1f), LayerState("osm:overlay", false, 1f)) +
        TerrainStyle.values().map { LayerState("ter:${it.name}", it == TerrainStyle.HILLSHADE, if (it == TerrainStyle.HILLSHADE) 0.6f else 0.7f) } +
            SURVEY.map { LayerState(it, true, 1f) }

    private fun load(): MapConfig {
        val layers = runCatching { JSONArray(prefs.getString("layers", null) ?: "").let { a -> (0 until a.length()).map { val o = a.getJSONObject(it); LayerState(o.getString("id"), o.getBoolean("visible"), o.getDouble("opacity").toFloat()) } } }.getOrNull() ?: defaults()
        val t = runCatching { JSONObject(prefs.getString("terrain", null) ?: "") }.getOrNull()
        val tp = if (t == null) TerrainParams() else TerrainParams(t.optDouble("az", 315.0), t.optDouble("alt", 45.0), t.optDouble("ex", 1.0),
            contourM = t.optDouble("contour", Double.NaN).takeIf { !it.isNaN() }, reliefRadiusM = t.optDouble("reliefR", 15.0), reliefRangeM = t.optDouble("reliefRange", 1.0))
        return MapConfig(layers, tp, prefs.getString("project", null), prefs.getFloat("cone", 50f).toDouble(),
            com.fieldsurvey.core.Usgs3dep.View.of(prefs.getString("lidarView", null)).key, com.fieldsurvey.core.Usgs3dep.Contours.of(prefs.getString("lidarContours", null)).key)
    }

    private fun save(c: MapConfig) {
        prefs.edit().putString("layers", JSONArray(c.layers.map { JSONObject().put("id", it.id).put("visible", it.visible).put("opacity", it.opacity.toDouble()) }).toString())
            .putString("terrain", JSONObject().put("az", c.terrain.azimuthDeg).put("alt", c.terrain.altitudeDeg).put("ex", c.terrain.exaggeration)
                // Android's JSONObject refuses NaN: "auto" contours are stored as an absent key, which load() reads back as null
                .apply { c.terrain.contourM?.let { put("contour", it) } }.put("reliefR", c.terrain.reliefRadiusM).put("reliefRange", c.terrain.reliefRangeM).toString())
            .putString("project", c.project).putFloat("cone", c.coneLengthM.toFloat())
            .putString("lidarView", c.lidarView).putString("lidarContours", c.lidarContours).apply()
    }

    fun update(f: (MapConfig) -> MapConfig) {
        val n = f(_cfg.value); _cfg.value = n
        runCatching { save(n) }.onFailure { com.fieldsurvey.app.data.DiagnosticLog.add("Map layer settings not saved: ${it.message}") }   // never crash the map over a preference
    }

    /** Adds layers for new datasets (imagery at the bottom, vectors under the survey layers) and drops layers of deleted ones. */
    fun reconcile(datasets: List<DatasetInfo>) = update { c ->
        val ids = datasets.map { (if (it.kind == DatasetKind.IMAGERY) "img:" else if (it.kind == DatasetKind.VECTOR) "vec:" else "dem:") + it.id }.toSet()
        var l0 = c.layers
        if (l0.none { it.id == "base:usa" }) l0 = listOf(LayerState("base:usa", true, 1f)) + l0      // older saved layouts: add the built-in map at the bottom
        if (l0.none { it.id == "base:detail" }) { val i = l0.indexOfFirst { it.id == "base:usa" }; l0 = l0.take(i + 1) + LayerState("base:detail", true, 1f) + l0.drop(i + 1) }   // saved layouts from before roads and peaks existed
        // saved layouts from before the online basemap: add it just above the built-in map (topo on, imagery off)
        for ((oid, on) in listOf("online:topo" to true, "online:imagery" to false)) if (l0.none { it.id == oid }) {
            val i = l0.indexOfLast { it.id == "base:detail" || it.id == "online:topo" }.takeIf { it >= 0 } ?: l0.indexOfFirst { it.id == "base:usa" }
            l0 = l0.take(i + 1) + LayerState(oid, on, 1f) + l0.drop(i + 1)
        }
        // saved layouts from before the street map: it goes just under the online layers and becomes the map you see (the USGS topo
        // is switched off, since it would cover it); the roads-over-satellite layer goes just above the satellite layer, on when satellite is
        if (l0.none { it.id == "osm:streets" }) {
            val i = l0.indexOfFirst { it.id.startsWith("online:") }.takeIf { it >= 0 } ?: (l0.indexOfLast { it.id.startsWith("base:") } + 1)
            l0 = (l0.take(i) + LayerState("osm:streets", true, 1f) + l0.drop(i)).map { if (it.id == "online:topo") it.copy(visible = false) else it }
        }
        if (l0.none { it.id == "osm:overlay" }) {
            val i = l0.indexOfFirst { it.id == "online:imagery" }; val on = i >= 0 && l0[i].visible
            l0 = if (i < 0) l0 + LayerState("osm:overlay", false, 1f) else l0.take(i + 1) + LayerState("osm:overlay", on, 1f) + l0.drop(i + 1)
        }
        // saved layouts from before the lidar hillshade: it goes just under the roads-over-satellite names (off)
        if (l0.none { it.id == LIDAR }) {
            val i = l0.indexOfFirst { it.id == "osm:overlay" }.takeIf { it >= 0 } ?: (l0.indexOfLast { it.id.startsWith("online:") || it.id == "osm:streets" || it.id.startsWith("base:") } + 1)
            l0 = l0.take(i) + LayerState(LIDAR, false, 0.55f) + l0.drop(i)
        }
        // saved layouts from before OpenTopoMap, lidar contours and the streams overlay: each goes in next to its neighbour (off)
        for ((nid, after) in listOf(OPENTOPO to "online:topo", LIDAR_CONTOURS to LIDAR, HYDRO to LIDAR_CONTOURS)) if (l0.none { it.id == nid }) {
            val i = l0.indexOfFirst { it.id == after }
            l0 = if (i < 0) l0 + LayerState(nid, false, 1f) else l0.take(i + 1) + LayerState(nid, false, 1f) + l0.drop(i + 1)
        }
        // saved layouts from before the lidar coverage outline: just above the contours, light (off)
        if (l0.none { it.id == LIDAR_COVERAGE }) {
            val i = l0.indexOfFirst { it.id == LIDAR_CONTOURS }
            l0 = if (i < 0) l0 + LayerState(LIDAR_COVERAGE, false, 0.35f) else l0.take(i + 1) + LayerState(LIDAR_COVERAGE, false, 0.35f) + l0.drop(i + 1)
        }
        // saved layouts from before reconciled positions: add the layer just above the estimated targets
        if (l0.none { it.id == "srv:recon" }) { val i = l0.indexOfFirst { it.id == "srv:targets" }; l0 = if (i < 0) l0 + LayerState("srv:recon", true, 1f) else l0.take(i + 1) + LayerState("srv:recon", true, 1f) + l0.drop(i + 1) }
        var l = l0.filter { !(it.id.startsWith("img:") || it.id.startsWith("vec:")) || it.id in ids }
        for (d in datasets) when (d.kind) {
            DatasetKind.IMAGERY -> if (l.none { it.id == "img:${d.id}" }) {
                // imported imagery goes just above the built-in, street and online maps, under the roads-over-satellite names (list order is bottom first), else the opaque built-in land would hide it
                val i = l.indexOfLast { it.id.startsWith("base:") || it.id.startsWith("online:") || it.id == "osm:streets" } + 1
                l = l.take(i) + LayerState("img:${d.id}", true, 1f) + l.drop(i)
            }
            DatasetKind.VECTOR -> if (l.none { it.id == "vec:${d.id}" }) { val i = l.indexOfFirst { it.id.startsWith("srv:") }.let { if (it < 0) l.size else it }; l = l.take(i) + LayerState("vec:${d.id}", true, 1f) + l.drop(i) }
            DatasetKind.DEM -> {}
        }
        c.copy(layers = l)
    }

    fun set(id: String, visible: Boolean? = null, opacity: Float? = null) = update { c -> c.copy(layers = c.layers.map { if (it.id == id) it.copy(visible = visible ?: it.visible, opacity = opacity ?: it.opacity) else it }) }

    fun move(id: String, up: Boolean) = update { c ->
        val l = c.layers.toMutableList(); val i = l.indexOfFirst { it.id == id }; val j = if (up) i + 1 else i - 1
        if (i < 0 || j < 0 || j >= l.size) c else { java.util.Collections.swap(l, i, j); c.copy(layers = l) }
    }

    private var soloOpacity: Map<String, Float> = emptyMap()
    private val _soloBefore = MutableStateFlow<Map<String, Boolean>?>(null)
    /** Which layers were on before one was shown on its own (null when nothing is shown on its own). Kept until the app closes. */
    val soloBefore: StateFlow<Map<String, Boolean>?> = _soloBefore

    /** Shows only this layer, fully opaque, and remembers what was on (and each layer's opacity) so [restoreSolo] can put it back. */
    fun solo(id: String) = update { c ->
        val vis = c.layers.associate { it.id to it.visible }
        if (_soloBefore.value == null) { _soloBefore.value = vis; soloOpacity = c.layers.associate { it.id to it.opacity } }   // a second solo still goes back to the set before the first
        val only = com.fieldsurvey.core.LayerSolo.only(vis, id)
        c.copy(layers = c.layers.map { s -> if (s.id == id) s.copy(visible = true, opacity = 1f) else s.copy(visible = only[s.id] ?: s.visible) })
    }

    /** Puts back the layers that were on before [solo]. */
    fun restoreSolo() {
        val before = _soloBefore.value ?: return
        update { c ->
            val back = com.fieldsurvey.core.LayerSolo.restore(c.layers.associate { it.id to it.visible }, before)
            c.copy(layers = c.layers.map { s -> s.copy(visible = back[s.id] ?: s.visible, opacity = soloOpacity[s.id] ?: s.opacity) })
        }
        _soloBefore.value = null
    }

    /** Quick presets: which raster layers are on. Vector and survey layers are left as they are. */
    fun quick(mode: String) = update { c -> c.copy(layers = c.layers.map { s ->
        val img = s.id.startsWith("img:"); val ter = s.id.removePrefix("ter:")
        when (mode) {
            // backgrounds: only the street map and the two USGS layers swap, so imported data stays as it was
            "streets" -> when (s.id) { "osm:streets" -> s.copy(visible = true, opacity = 1f); "online:imagery", "online:topo", OPENTOPO, "osm:overlay" -> s.copy(visible = false); else -> s }
            "satellite" -> when (s.id) { "online:imagery" -> s.copy(visible = true, opacity = 1f); "osm:overlay" -> s.copy(visible = true); "online:topo", OPENTOPO -> s.copy(visible = false); else -> s }
            "topo" -> when (s.id) { "online:imagery", "osm:overlay", OPENTOPO -> s.copy(visible = false); "online:topo" -> s.copy(visible = true, opacity = 1f); else -> s }
            "opentopo" -> when (s.id) { "online:imagery", "osm:overlay", "online:topo" -> s.copy(visible = false); OPENTOPO -> s.copy(visible = true, opacity = 1f); else -> s }
            // lidar hillshade over whatever background is showing, see-through enough to keep it readable
            "lidar" -> if (s.id == LIDAR) s.copy(visible = true, opacity = 0.6f) else s
            "imagery" -> if (img) s.copy(visible = true) else if (s.id.startsWith("ter:")) s.copy(visible = false) else s
            "hillshade" -> if (img) s.copy(visible = false) else if (s.id.startsWith("ter:")) s.copy(visible = ter == TerrainStyle.MULTI_HILLSHADE.name, opacity = 1f) else s
            "terrain" -> if (img) s.copy(visible = false) else if (s.id.startsWith("ter:")) s.copy(visible = ter == TerrainStyle.ELEVATION.name || ter == TerrainStyle.HILLSHADE.name || ter == TerrainStyle.CONTOURS.name,
                opacity = if (ter == TerrainStyle.HILLSHADE.name) 0.5f else s.opacity) else s
            "combined" -> if (img) s.copy(visible = true) else if (s.id.startsWith("ter:")) s.copy(visible = ter == TerrainStyle.HILLSHADE.name || ter == TerrainStyle.CONTOURS.name,
                opacity = if (ter == TerrainStyle.HILLSHADE.name) 0.45f else s.opacity) else s
            else -> s
        }
    }) }
}
