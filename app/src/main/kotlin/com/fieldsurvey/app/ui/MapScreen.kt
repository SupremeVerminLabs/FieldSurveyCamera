package com.fieldsurvey.app.ui

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.stateDescription
import com.fieldsurvey.app.R as FscRes
import androidx.compose.ui.res.painterResource
import androidx.compose.foundation.layout.safeDrawingPadding
import android.graphics.Paint
import android.graphics.PointF
import android.os.SystemClock
import android.view.Surface
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.fieldsurvey.app.AppContainer
import com.fieldsurvey.app.map.DatasetKind
import com.fieldsurvey.app.map.LocalTileServer
import com.fieldsurvey.app.map.MapLayerStore
import com.fieldsurvey.app.map.MapStyle
import com.fieldsurvey.app.sensors.LocationSource
import com.fieldsurvey.app.track.RecStatus
import com.fieldsurvey.app.track.TrackState
import com.fieldsurvey.core.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.module.http.HttpRequestUtil
import org.maplibre.android.style.sources.GeoJsonSource
import java.util.Locale
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow

private enum class FollowMode(val label: String) { FREE("Free"), FOLLOW("Follow"), HEADING("Heading up") }
private enum class MapTool { NONE, MEASURE, PROFILE }
private data class Selection(val kind: String, val id: String, val name: String, val lat: Double, val lon: Double)
/** [priority]: 0 = always drawn first; roads (1) and peaks (2) are skipped if they would sit on top of a label already drawn. */
private data class Label(val text: String, val lat: Double, val lon: Double, val colour: Int, val minZoom: Double = 13.0, val maxZoom: Double = 99.0, val priority: Int = 0)

/** Distances in the user's unit system (m/km or ft/mi). */
internal fun fmtLen(m: Double, u: UnitSystem): String = if (u == UnitSystem.METRIC) {
    if (m < 1000) String.format(Locale.ROOT, "%.1f m", m) else String.format(Locale.ROOT, "%.3f km", m / 1000)
} else { val ft = Units.metersToFeet(m); if (ft < 5280) String.format(Locale.ROOT, "%.0f ft", ft) else String.format(Locale.ROOT, "%.2f mi", ft / 5280) }

internal fun fmtElev(m: Double, u: UnitSystem): String = if (u == UnitSystem.METRIC) String.format(Locale.ROOT, "%.1f m", m) else String.format(Locale.ROOT, "%.0f ft", Units.metersToFeet(m))

private var mapLibreReady = false
private fun ensureMapLibre(c: AppContainer, ctx: android.content.Context) {
    if (mapLibreReady) return
    MapLibre.getInstance(ctx.applicationContext)
    MapLibre.setConnected(true)                                // every tile is local: never pause requests for "no network"
    HttpRequestUtil.setOkHttpClient(c.tileServer.client)        // all requests go to the on-device tile server
    mapLibreReady = true
}

@Composable
fun MapScreen(c: AppContainer, onBack: () -> Unit, onCamera: () -> Unit, onOpenPhoto: (String) -> Unit, onOfflineData: () -> Unit, onTracks: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current.density
    ensureMapLibre(c, ctx)

    val cfg by c.mapLayers.config.collectAsStateWithLifecycle()
    val datasets by c.datasets.datasets.collectAsStateWithLifecycle()
    val terrainVersion by c.datasets.terrainVersion.collectAsStateWithLifecycle()
    val settings by c.settings.state.collectAsStateWithLifecycle()
    val snap by c.repository.state.collectAsStateWithLifecycle()
    val markers by c.markers.markers.collectAsStateWithLifecycle()
    val featureList by c.features.features.collectAsStateWithLifecycle()
    val rec by TrackState.state.collectAsStateWithLifecycle()
    val units = settings.unitSystem

    var map by remember { mutableStateOf<MapLibreMap?>(null) }
    var style by remember { mutableStateOf<Style?>(null) }
    var follow by remember { mutableStateOf(FollowMode.FOLLOW) }
    var tool by remember { mutableStateOf(MapTool.NONE) }
    var measure by remember { mutableStateOf(listOf<Pair<Double, Double>>()) }
    var profilePts by remember { mutableStateOf(listOf<Pair<Double, Double>>()) }
    var profile by remember { mutableStateOf<TerrainProfile?>(null) }
    var selection by remember { mutableStateOf<Selection?>(null) }
    var centre by remember { mutableStateOf<LatLng?>(null) }
    var centreElev by remember { mutableStateOf<String?>(null) }
    var camTick by remember { mutableIntStateOf(0) }
    var layersOpen by remember { mutableStateOf(false) }
    var searchOpen by remember { mutableStateOf(false) }
    var panelOpen by remember { mutableStateOf(true) }
    var status by remember { mutableStateOf<String?>(null) }
    var initialCameraDone by remember { mutableStateOf(false) }
    var heading by remember { mutableStateOf<Double?>(null) }
    var headingSigma by remember { mutableStateOf<Double?>(null) }
    val travelHeading = remember { TravelHeading() }                     // heading-up: GPS course while moving, compass when stopped
    var headingUpSource by remember { mutableStateOf(TravelHeading.Source.NONE) }       // default compass uncertainty for the sensor's reported accuracy level
    var mapReady by remember { mutableStateOf(false) }
    var trackJson by remember { mutableStateOf(MapFeatures.empty()) }
    var liveJson by remember { mutableStateOf(MapFeatures.empty()) }

    LaunchedEffect(datasets) { runCatching { c.mapLayers.reconcile(datasets) }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it; com.fieldsurvey.app.data.DiagnosticLog.add("Map layers: ${it.message}") } }

    // ---- survey data as GeoJSON (project filter applies to photos and tracks) ----
    val records = remember(snap, cfg.project) { snap.records.filter { cfg.project == null || it.user.project == cfg.project } }
    val photos = remember(records) { records.mapNotNull { r -> val la = r.location.latitude ?: return@mapNotNull null; val lo = r.location.longitude ?: return@mapNotNull null
        MapPhoto(r.captureId, r.user.title ?: r.originalFilename, la, lo, r.orientation.trueBearingCorrectedDeg, r.camera.horizontalFovDeg, r.location.horizontalAccuracyM, r.user.project) } }
    val estPoints = remember(records) { records.flatMap { r -> val n = r.user.title ?: r.originalFilename
        listOfNotNull(r.target?.let { MapPoint(r.captureId, "$n (target est.)", it.latitude, it.longitude, "target", it.uncertaintyM) }) +
            r.points.mapIndexed { i, p -> MapPoint("${r.captureId}#$i", "${p.label ?: "point"} in $n", p.latitude, p.longitude, "point", p.uncertaintyM) } } }
    // saved multi-photo estimates, each checked against the photos as they are now (grey on the map when stale)
    val recons = remember(featureList, snap) { featureList.flatMap { f -> if (f.estimates.isEmpty()) emptyList() else { val ph = Features.photosOf(f.id, snap.records)
        f.estimates.map { e -> MapRecon(e.id, f.name, e.estimate, ReconcileStale.check(e, ph).isStale) } } } }
    val markerPts = remember(markers) { markers.map { MapPoint(it.id, it.name, it.latitude, it.longitude, "marker") } }
    LaunchedEffect(cfg.project, rec.status) {
        trackJson = withContext(Dispatchers.IO) {
            MapFeatures.lines(c.tracks.list().filter { (cfg.project == null || it.project == cfg.project) && it.id != rec.trackId }.map { m ->
                val d = c.tracks.load(m.id)
                MapLine(m.id, m.name, d.points.sortedBy { it.timeMs }.groupBy { it.segment }.values.map { seg -> seg.map { it.lat to it.lon } }, "track")
            })
        }
    }
    LaunchedEffect(rec.trackId) {
        val id = rec.trackId ?: run { liveJson = MapFeatures.empty(); return@LaunchedEffect }
        while (true) {
            liveJson = withContext(Dispatchers.IO) { val d = c.tracks.load(id); MapFeatures.lines(listOf(MapLine(id, "recording", d.points.groupBy { it.segment }.values.map { s -> s.map { it.lat to it.lon } }, "live"))) }
            delay(5000)
        }
    }

    // ---- MapView with lifecycle ----
    val mapView = remember { MapView(ctx).apply { onCreate(null) } }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val obs = LifecycleEventObserver { _, e -> when (e) {
            Lifecycle.Event.ON_START -> mapView.onStart(); Lifecycle.Event.ON_RESUME -> mapView.onResume()
            Lifecycle.Event.ON_PAUSE -> mapView.onPause(); Lifecycle.Event.ON_STOP -> mapView.onStop(); else -> {}
        } }
        lifecycle.addObserver(obs)
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) mapView.onStart()
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) mapView.onResume()
        onDispose { lifecycle.removeObserver(obs); mapView.onPause(); mapView.onStop(); mapView.onDestroy() }
    }

    val mainHandler = remember { android.os.Handler(android.os.Looper.getMainLooper()) }
    fun setSource(id: String, json: String) {
        val st = style ?: return
        val apply = { runCatching { st.getSourceAs<GeoJsonSource>(id)?.setGeoJson(json) }; Unit }
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) apply() else mainHandler.post { apply() }
    }

    fun selectAt(ll: LatLng) {
        val m = map ?: return
        val screen = m.projection.toScreenLocation(ll)
        val box = 24 * density
        val hits = m.queryRenderedFeatures(android.graphics.RectF(screen.x - box, screen.y - box, screen.x + box, screen.y + box), *MapStyle.TAPPABLE.toTypedArray())
        val f = hits.firstOrNull()
        selection = f?.let { ft ->
            val id = runCatching { ft.getStringProperty("id") }.getOrNull() ?: return@let null
            val kind = runCatching { ft.getStringProperty("kind") }.getOrNull() ?: "feature"
            val name = runCatching { ft.getStringProperty("name") }.getOrNull() ?: kind
            val p = when (kind) {
                "photo" -> photos.firstOrNull { it.id == id }?.let { it.lat to it.lon }
                "marker" -> markerPts.firstOrNull { it.id == id }?.let { it.lat to it.lon }
                "target", "point" -> estPoints.firstOrNull { it.id == id }?.let { it.lat to it.lon }
                else -> null
            } ?: (ll.latitude to ll.longitude)
            Selection(kind, id, name, p.first, p.second)
        }
        setSource("selection", selection?.let { s -> MapFeatures.points(listOf(MapPoint(s.id, s.name, s.lat, s.lon, "sel"))) } ?: MapFeatures.empty())
        panelOpen = true
    }

    LaunchedEffect(mapView) {
        mapView.getMapAsync { m ->
            map = m; UiTestHooks.map = m
            m.uiSettings.isCompassEnabled = true
            m.uiSettings.isLogoEnabled = false
            m.uiSettings.isAttributionEnabled = true
            m.uiSettings.setCompassMargins(0, (96 * density).toInt(), (12 * density).toInt(), 0)
            m.addOnCameraMoveStartedListener { reason -> if (reason == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE) follow = FollowMode.FREE }
            m.addOnCameraMoveListener { camTick++ }
            m.addOnCameraIdleListener { camTick++; centre = m.cameraPosition.target }
            m.addOnMapClickListener { ll ->
                when (tool) {
                    MapTool.MEASURE -> measure = measure + (ll.latitude to ll.longitude)
                    MapTool.PROFILE -> profilePts = (if (profilePts.size >= 2) emptyList() else profilePts) + (ll.latitude to ll.longitude)
                    MapTool.NONE -> selectAt(ll)
                }
                true
            }
        }
    }

    // night: MapLibre's own compass is hidden (the app's north control stays) and its attribution button turns dim red
    LaunchedEffect(map, settings.nightMode) {
        val m = map ?: return@LaunchedEffect
        m.uiSettings.isCompassEnabled = !settings.nightMode
        m.uiSettings.setAttributionTintColor(if (settings.nightMode) 0xFFB02020.toInt() else org.maplibre.android.utils.ColorUtils.getPrimaryColor(mapView.context))
    }

    // ---- (re)build the style whenever layers or datasets change ----
    LaunchedEffect(map, cfg, datasets, terrainVersion, settings.nightMode) {
        val m = map ?: return@LaunchedEffect
        val json = runCatching { withContext(Dispatchers.IO) { MapStyle.build(cfg, datasets, c.tileServer, c.datasets, settings.nightMode) } }.getOrElse {
            // a restart of this effect (layers changed while building, or leaving the screen) cancels the build: that is not a failure, and the next run builds the style
            if (it is kotlinx.coroutines.CancellationException) throw it
            com.fieldsurvey.app.data.DiagnosticLog.add("Map style failed: ${it.javaClass.simpleName}: ${it.message}"); status = "Map layers could not be built: ${it.message}"; return@LaunchedEffect
        }
        // MapLibre must be called on the UI thread
        withContext(Dispatchers.Main) { m.setStyle(Style.Builder().fromJson(json)) { st -> style = st; mapReady = true; if (status?.startsWith("Map layers could not be built") == true) status = null } }
    }
    // push data into the (new) style
    LaunchedEffect(style, photos, cfg.coneLengthM) { setSource("photos", MapFeatures.photos(photos)); setSource("cones", MapFeatures.cones(photos, cfg.coneLengthM)) }
    // find markers draw their 95% search circle, the same circle the camera shows on the ground
    val findCircles = remember(markers) { markers.filter { it.isFind }.map { MapPoint(it.id, it.name, it.latitude, it.longitude, "marker", com.fieldsurvey.core.FindItAgain.searchRadius95M(it.uncertaintyM)) } }
    LaunchedEffect(style, estPoints, findCircles) { setSource("targets", MapFeatures.points(estPoints)); setSource("uncertainty", MapFeatures.uncertainty(estPoints + findCircles)) }
    LaunchedEffect(style, recons) { setSource("recon", MapFeatures.reconciled(recons)) }
    LaunchedEffect(style, markerPts) { setSource("markers", MapFeatures.points(markerPts)) }
    LaunchedEffect(style, trackJson) { setSource("tracks", trackJson) }
    LaunchedEffect(style, liveJson) { setSource("livetrack", liveJson) }
    LaunchedEffect(style, measure) { setSource("measure", MapFeatures.measure(measure)) }
    LaunchedEffect(style, profilePts) {
        setSource("measure", MapFeatures.measure(profilePts))
        profile = null
        if (profilePts.size == 2) {
            val (a, b) = profilePts
            profile = withContext(Dispatchers.Default) { TerrainProfiles.profile(c.datasets.terrain(), a.first, a.second, b.first, b.second) }
            panelOpen = true
        }
    }

    // ---- position, heading and follow, 4 times a second ----
    LaunchedEffect(style) {
        while (true) {
            val a = LocationPolicy.assess(c.location.latest, SystemClock.elapsedRealtimeNanos())
            val f = a.fix
            val rot = ((ctx.display?.rotation ?: Surface.ROTATION_0) * 90)
            val sample = c.orientation.latest()
            val q = sample?.quaternion
            headingSigma = sample?.let { OrientationWedge.halfWidthDeg(CompassAccuracy.fromAndroid(it.accuracy)) }
            val mag = q?.let { MapHeading.magneticDeg(it, rot) }?.let { c.settings.current.calibration.correctHeading(it) }
            heading = Declination.trueBearing(mag, LocationSource.declinationDeg(f, System.currentTimeMillis()))
            if (f != null) {
                setSource("position", MapFeatures.position(f.latitude, f.longitude, f.horizontalAccuracyM, heading, a.isLastKnown, if (heading != null) headingSigma else null))
                val m = map
                if (m != null && !initialCameraDone) withContext(Dispatchers.Main) { m.moveCamera(CameraUpdateFactory.newLatLngZoom(LatLng(f.latitude, f.longitude), 15.0)); initialCameraDone = true }
                if (m != null && follow != FollowMode.FREE) {
                    val up = if (follow == FollowMode.HEADING) {
                        val mo = c.location.motion
                        val ageMs = mo?.let { (SystemClock.elapsedRealtimeNanos() - it.elapsedRealtimeNs) / 1_000_000 } ?: Long.MAX_VALUE
                        travelHeading.update(mo?.speedMps, mo?.courseDeg, ageMs, heading, SystemClock.elapsedRealtime()).also { headingUpSource = travelHeading.source }
                    } else null
                    val cp = CameraPosition.Builder().target(LatLng(f.latitude, f.longitude)).bearing(up ?: m.cameraPosition.bearing).build()
                    withContext(Dispatchers.Main) { m.easeCamera(CameraUpdateFactory.newCameraPosition(cp), 250) }
                }
            }
            delay(250)
        }
    }
    // tests only: open at a fixed place and zoom, not following GPS
    LaunchedEffect(map) {
        val m = map ?: return@LaunchedEffect
        val st = UiTestHooks.mapStart ?: return@LaunchedEffect
        follow = FollowMode.FREE; initialCameraDone = true
        m.moveCamera(CameraUpdateFactory.newLatLngZoom(LatLng(st.first, st.second), st.third))
    }
    // first view without GPS: everything we have
    LaunchedEffect(map, photos, datasets) {
        val m = map ?: return@LaunchedEffect
        delay(1500)
        if (initialCameraDone) return@LaunchedEffect
        val pts = photos.map { it.lat to it.lon } + markerPts.map { it.lat to it.lon } + datasets.mapNotNull { d -> d.bounds?.let { listOf(it[0] to it[1], it[2] to it[3]) } }.flatten()
        withContext(Dispatchers.Main) { if (pts.isNotEmpty()) zoomTo(m, pts, density) else m.moveCamera(CameraUpdateFactory.newLatLngZoom(LatLng(39.5, -98.35), 3.0)) }   // whole USA
        initialCameraDone = true
    }

    // ---- elevation and slope at the map centre (background) ----
    LaunchedEffect(centre, terrainVersion, units) {
        val ce = centre ?: return@LaunchedEffect
        centreElev = withContext(Dispatchers.Default) {
            val t = c.datasets.terrain()
            val s = t.sample(ce.latitude, ce.longitude) ?: return@withContext if (t.layers.isEmpty()) "No terrain imported" else "No terrain data here"
            val step = maxOf(1.0, s.source.resolutionM)
            val (n1, _) = Geo.destination(ce.latitude, ce.longitude, 0.0, step); val (_, e1) = Geo.destination(ce.latitude, ce.longitude, 90.0, step)
            val zn = t.sample(n1, ce.longitude)?.elevationM; val ze = t.sample(ce.latitude, e1)?.elevationM
            val slope = if (zn != null && ze != null) TerrainRender.slopeDeg((ze - s.elevationM) / step, (zn - s.elevationM) / step) else null
            "${fmtElev(s.elevationM, units)} · ${s.source.verticalInfo}" + (slope?.let { String.format(Locale.ROOT, " · slope %.0f°", it) } ?: "") +
                "\n${s.source.label}: ${String.format(Locale.ROOT, "%.1f", s.source.resolutionM)} m, ${s.source.surface.label}"
        }
    }

    // built-in map names: states at country scale, cities (largest first) once zoomed in
    val baseLabels by produceState(emptyList<Label>()) {
        value = withContext(Dispatchers.IO) { runCatchingCancellable {
            val fs = org.json.JSONObject(ctx.assets.open("basemap/usa.geojson").bufferedReader().readText()).getJSONArray("features")
            val out = ArrayList<Label>()
            for (i in 0 until fs.length()) { val p = fs.getJSONObject(i).getJSONObject("properties")
                when (p.getString("kind")) {
                    "state" -> out += Label(p.getString("name"), p.getDouble("lat"), p.getDouble("lon"), 0xFFB0BEC5.toInt(), 3.5, 8.0)
                    "city" -> { val g = fs.getJSONObject(i).getJSONObject("geometry").getJSONArray("coordinates"); val pop = p.optInt("pop")
                        out += Label(p.getString("name"), g.getDouble(1), g.getDouble(0), 0xFFECEFF1.toInt(), if (pop > 1_000_000) 5.0 else if (pop > 300_000) 6.0 else 7.0) }
                } }
            out.sortedBy { it.minZoom }
        }.getOrDefault(emptyList()) }
    }
    val baseOn = cfg.layers.any { it.id == "base:usa" && it.visible }
    // major road numbers (one label per route segment, at its middle) and peak names with elevation; loaded only once the layer is on
    val detailOn = cfg.layers.any { it.id == "base:detail" && it.visible }
    val detailLabels by produceState(emptyList<Label>(), detailOn, units) {
        value = if (!detailOn) emptyList() else withContext(Dispatchers.IO) { runCatchingCancellable {
            val out = ArrayList<Label>()
            val roads = org.json.JSONObject(ctx.assets.open("basemap/roads.geojson").bufferedReader().readText()).getJSONArray("features")
            for (i in 0 until roads.length()) {
                val f = roads.getJSONObject(i); val p = f.getJSONObject("properties"); val name = p.optString("name")
                if (name.isEmpty()) continue
                val g = f.getJSONObject("geometry"); var line = g.getJSONArray("coordinates")
                if (g.getString("type") == "MultiLineString") { var best = line.getJSONArray(0); for (k in 1 until line.length()) if (line.getJSONArray(k).length() > best.length()) best = line.getJSONArray(k); line = best }
                val mid = line.getJSONArray(line.length() / 2)
                val colour = when (p.optString("cls")) { "interstate" -> 0xFFFFB74D; "us" -> 0xFFCFD8DC; else -> 0xFF90A4AE }.toInt()
                out += Label(name, mid.getDouble(1), mid.getDouble(0), colour, p.optDouble("lz", 9.0), 99.0, 1)
            }
            val peaks = org.json.JSONObject(ctx.assets.open("basemap/peaks.geojson").bufferedReader().readText()).getJSONArray("features")
            for (i in 0 until peaks.length()) {
                val f = peaks.getJSONObject(i); val p = f.getJSONObject("properties"); val g = f.getJSONObject("geometry").getJSONArray("coordinates")
                val elev = p.getDouble("elev"); val e = if (units == UnitSystem.METRIC) "${elev.toInt()} m" else "${Units.metersToFeet(elev).toInt()} ft"
                out += Label("▲ ${p.getString("name")} $e", g.getDouble(1), g.getDouble(0), 0xFFFFCC80.toInt(), p.optDouble("z", 6.5), 99.0, 2)
            }
            out.sortedBy { it.minZoom }
        }.getOrDefault(emptyList()) }
    }

    // ---- labels drawn by the app (no online glyphs) ----
    // the street map names places and roads itself; the app's own names come back where it has no tiles (no signal, area not saved)
    val streetsMissing by c.tileServer.streetsMissing.collectAsStateWithLifecycle()
    val streetNames = cfg.layers.any { it.id == "osm:streets" && it.visible } && !streetsMissing
    val labels = remember(markerPts, photos, datasets, layersOpen, baseLabels, baseOn, detailLabels, streetNames) {
        val vec = datasets.filter { it.kind == DatasetKind.VECTOR && it.enabled && cfg.layers.any { l -> l.id == "vec:${it.id}" && l.visible } }
            .flatMap { d -> c.datasets.names(d.id).filter { it.isPoint }.map { Label(it.name, it.lat, it.lon, 0xFF00E5FF.toInt()) } }
        markerPts.map { Label(it.name, it.lat, it.lon, 0xFFFF8A80.toInt()) } + vec + (if (baseOn && !streetNames) baseLabels else emptyList()) + (if (streetNames) emptyList() else detailLabels)
    }

    Box(Modifier.fillMaxSize().background(if (HudColors.night) Color(0xFF140000) else HudColors.lookBase)) {
        AndroidView({ mapView }, Modifier.fillMaxSize().testTag("map_view"))
        if (mapReady) Box(Modifier.size(1.dp).testTag("map_ready"))

        // labels + centre cross + scale bar
        Canvas(Modifier.fillMaxSize()) {
            if (camTick < 0) return@Canvas          // reading camTick redraws the labels whenever the camera moves
            val m = map ?: return@Canvas
            val z = m.cameraPosition.zoom
            run {
                val paint = Paint().apply { textSize = 12 * density; isAntiAlias = true; setShadowLayer(3f, 0f, 0f, android.graphics.Color.BLACK) }
                var drawn = 0
                val placed = ArrayList<android.graphics.RectF>()
                for (l in labels) {
                    if (drawn > 80) break
                    if (z < l.minZoom || z > l.maxZoom) continue
                    val p = m.projection.toScreenLocation(LatLng(l.lat, l.lon))
                    if (p.x < 0 || p.y < 0 || p.x > size.width || p.y > size.height) continue
                    val x = p.x + 9 * density; val y = p.y - 6 * density
                    if (l.priority > 0) {
                        // road numbers and peaks never overprint another label (the same route repeats along its length)
                        val r = android.graphics.RectF(x, y - paint.textSize, x + paint.measureText(l.text), y + 4 * density)
                        if (placed.any { android.graphics.RectF.intersects(it, r) }) continue
                        placed += r
                    } else placed += android.graphics.RectF(x, y - paint.textSize, x + paint.measureText(l.text), y + 4 * density)
                    paint.color = if (HudColors.night) com.fieldsurvey.app.map.NightColours.argb(l.colour) else l.colour
                    drawContext.canvas.nativeCanvas.drawText(l.text, x, y, paint); drawn++
                }
            }
            val cx = size.width / 2; val cy = size.height / 2; val r = 9 * density
            drawLine(HudColors.OnPanel, Offset(cx - r, cy), Offset(cx + r, cy), 2f); drawLine(HudColors.OnPanel, Offset(cx, cy - r), Offset(cx, cy + r), 2f)
        }
        ScaleBar(map, camTick, units, Modifier.align(Alignment.BottomStart).padding(start = 12.dp, bottom = if (panelOpen) 210.dp else 70.dp))

        // top bar
        Column(Modifier.align(Alignment.TopStart).fillMaxWidth().safeDrawingPadding().padding(6.dp)) {
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(LocalSurveyLook.current.corners.dp)).background(LocalSurveyLook.current.panel), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) { Icon(painterResource(FscRes.drawable.fsc_back), "Back", tint = HudColors.OnPanel) }
                Box(Modifier.weight(1f)) { ProjectPicker(snap.records.mapNotNull { it.user.project }.distinct().sorted(), cfg.project) { p -> c.mapLayers.update { it.copy(project = p) } } }
                IconButton({ searchOpen = !searchOpen }) { Icon(painterResource(FscRes.drawable.fsc_search), "Search", tint = if (searchOpen) HudColors.Accent else HudColors.OnPanel) }
                IconButton({ layersOpen = !layersOpen }, modifier = Modifier.testTag("map_layers")) { Icon(painterResource(FscRes.drawable.fsc_layers), "Layers", tint = HudColors.OnPanel) }
            }
            if (searchOpen) SearchBox(c, photos, markerPts, datasets, { centre }, onPlace = { p ->
                // a city or other place: snap the map to it, the whole town when the service gives its outline
                searchOpen = false; follow = FollowMode.FREE
                val b = p.bbox
                map?.let { m ->
                    if (b != null && p.kind != "house" && p.kind != "street")
                        m.animateCamera(CameraUpdateFactory.newLatLngBounds(LatLngBounds.Builder().include(LatLng(b[0], b[1])).include(LatLng(b[2], b[3])).build(), (48 * density).toInt()))
                    else m.animateCamera(CameraUpdateFactory.newLatLngZoom(LatLng(p.lat, p.lon), p.zoom))
                }
                val id = "place:" + p.lat + "," + p.lon
                selection = Selection("place", id, p.name, p.lat, p.lon); setSource("selection", MapFeatures.points(listOf(MapPoint(id, p.name, p.lat, p.lon, "sel")))); panelOpen = true
            }) { name, lat, lon, kind, id ->
                searchOpen = false; follow = FollowMode.FREE
                map?.animateCamera(CameraUpdateFactory.newLatLngZoom(LatLng(lat, lon), maxOf(16.0, map?.cameraPosition?.zoom ?: 16.0)))
                selection = Selection(kind, id, name, lat, lon); setSource("selection", MapFeatures.points(listOf(MapPoint(id, name, lat, lon, "sel")))); panelOpen = true
            }
            if (follow != FollowMode.FREE || tool != MapTool.NONE) Text(listOfNotNull(if (follow == FollowMode.HEADING && headingUpSource.label.isNotEmpty()) "${follow.label} (${headingUpSource.label})" else if (follow != FollowMode.FREE) follow.label else null,
                when (tool) { MapTool.MEASURE -> "Measuring: tap points"; MapTool.PROFILE -> "Profile: tap start, then end"; else -> null }).joinToString(" · "),
                color = HudColors.OnPanel, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp).clip(RoundedCornerShape(8.dp)).background(Color(0xAA000000)).padding(horizontal = 8.dp, vertical = 3.dp))
        }

        // right-hand tools
        // kept clear of the notch / navigation bar in landscape, and between the top bar and the bottom row; scrolls if a short
        // landscape screen can't fit all six
        Column(Modifier.align(Alignment.CenterEnd).safeDrawingPadding().padding(end = 6.dp, top = 60.dp, bottom = 64.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            MapButton(when (follow) { FollowMode.FREE -> FscRes.drawable.fsc_center; FollowMode.FOLLOW -> FscRes.drawable.fsc_follow; FollowMode.HEADING -> FscRes.drawable.fsc_heading }, follow != FollowMode.FREE,
                label = "Map follow mode: " + follow.label) {
                follow = FollowMode.values()[(follow.ordinal + 1) % FollowMode.values().size]
                if (follow == FollowMode.FOLLOW) map?.let { m -> m.easeCamera(CameraUpdateFactory.bearingTo(0.0), 300) }
            }
            MapButton(FscRes.drawable.fsc_north, false, label = "Point the map north") { map?.easeCamera(CameraUpdateFactory.newCameraPosition(CameraPosition.Builder().bearing(0.0).tilt(0.0).build()), 300); if (follow == FollowMode.HEADING) follow = FollowMode.FOLLOW }
            MapButton(FscRes.drawable.fsc_pin, false, label = "Add a marker at the map centre") {
                val ce = map?.cameraPosition?.target ?: return@MapButton
                scope.launch {
                    val alt = withContext(Dispatchers.Default) { c.datasets.terrain().sample(ce.latitude, ce.longitude)?.elevationM }
                    val mk = c.markers.add("Marker ${markers.size + 1}", ce.latitude, ce.longitude, alt, "Added on the map", "map")
                    status = "Added \"${mk.name}\" at the map centre" + (alt?.let { " (ground ${fmtElev(it, units)} from terrain)" } ?: "")
                }
            }
            MapButton(FscRes.drawable.fsc_measure, tool == MapTool.MEASURE, label = "Measure distance") { tool = if (tool == MapTool.MEASURE) MapTool.NONE else MapTool.MEASURE; measure = emptyList(); profilePts = emptyList(); panelOpen = true }
            MapButton(FscRes.drawable.fsc_profile, tool == MapTool.PROFILE, label = "Elevation profile") { tool = if (tool == MapTool.PROFILE) MapTool.NONE else MapTool.PROFILE; measure = emptyList(); profilePts = emptyList(); panelOpen = true }
            MapButton(FscRes.drawable.fsc_fit, false, label = "Zoom to this survey") {
                val m = map ?: return@MapButton
                val pts = photos.map { it.lat to it.lon } + estPoints.map { it.lat to it.lon } + (if (cfg.project == null) markerPts.map { it.lat to it.lon } else emptyList())
                if (pts.isEmpty()) status = "Nothing to zoom to in ${cfg.project ?: "this survey"} yet" else { follow = FollowMode.FREE; zoomTo(m, pts, density) }
            }
        }

        // bottom: record + camera + info panel
        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().safeDrawingPadding()) {
            Row(Modifier.padding(6.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                MapButton(when (rec.status) {
                    RecStatus.RECORDING -> FscRes.drawable.fsc_record
                    RecStatus.PAUSED -> FscRes.drawable.fsc_pause
                    else -> FscRes.drawable.fsc_track
                }, rec.status != RecStatus.IDLE, text = when (rec.status) {
                    RecStatus.RECORDING -> "REC"
                    RecStatus.PAUSED -> "Paused"
                    else -> "Track"
                }, onClick = onTracks)
                MapButton(FscRes.drawable.fsc_camera, false, text = "Camera", onClick = onCamera)
                MapButton(if (panelOpen) FscRes.drawable.fsc_down else FscRes.drawable.fsc_up, false, label = if (panelOpen) "Hide info panel" else "Show info panel") { panelOpen = !panelOpen }
            }
            if (panelOpen) InfoPanel(c, centre, centreElev, heading, headingSigma, units, settings.coordinateMode, selection, tool, measure, profile, status,
                onOpenPhoto = onOpenPhoto, onUndo = { if (tool == MapTool.MEASURE) measure = measure.dropLast(1) else profilePts = emptyList() },
                onClearSel = { selection = null; setSource("selection", MapFeatures.empty()) })
        }

        if (layersOpen) LayerSheet(c, cfg, datasets, onClose = { layersOpen = false }, onOfflineData = onOfflineData,
            visibleBox = { map?.projection?.visibleRegion?.latLngBounds?.let { b -> doubleArrayOf(b.latitudeSouth, b.longitudeWest, b.latitudeNorth, b.longitudeEast) } })
    }
}

private fun zoomTo(m: MapLibreMap, pts: List<Pair<Double, Double>>, density: Float) {
    val distinct = pts.distinct()
    if (distinct.size == 1) { m.animateCamera(CameraUpdateFactory.newLatLngZoom(LatLng(distinct[0].first, distinct[0].second), 16.0)); return }
    val b = LatLngBounds.Builder().includes(distinct.map { LatLng(it.first, it.second) }).build()
    m.animateCamera(CameraUpdateFactory.newLatLngBounds(b, (64 * density).toInt()))
}

@Composable
private fun MapButton(drawable: Int, active: Boolean, text: String? = null, label: String? = null, onClick: () -> Unit) {
    val look = LocalSurveyLook.current
    val shape = RoundedCornerShape(look.corners.dp)
    val tint = if (active) HudColors.OnMapActive else if (look == SurveyLook.Engineering) look.highlight else HudColors.OnPanel
    Row(Modifier.then(if (text != null) Modifier.heightIn(min = 48.dp) else Modifier.size(48.dp))
        .clip(shape).background(if (active) HudColors.MapActive else look.panel)
        .clickable(role = Role.Button, onClick = onClick)
        .semantics(mergeDescendants = true) {
            label?.let { contentDescription = it }
            if (active) stateDescription = "On"
        }
        .padding(horizontal = if (text == null) 0.dp else 12.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically) {
        Icon(painterResource(drawable), null, Modifier.size(22.dp), tint = tint)
        if (text != null) Text(text, color = tint, fontSize = 15.sp)
    }
}

@Composable
private fun ScaleBar(map: MapLibreMap?, tick: Int, units: UnitSystem, modifier: Modifier) {
    val m = map ?: return
    if (tick < 0) return
    val density = LocalDensity.current.density
    val lat = m.cameraPosition.target?.latitude ?: return
    val mpp = m.projection.getMetersPerPixelAtLatitude(lat) / density        // metres per dp
    val maxDp = 110.0
    val (len, label) = if (units == UnitSystem.METRIC) {
        val nice = niceNumber(mpp * maxDp); nice to (if (nice >= 1000) "${(nice / 1000).toInt()} km" else "${nice.toInt()} m")
    } else {
        val ftPerDp = Units.metersToFeet(mpp); val maxFt = ftPerDp * maxDp
        if (maxFt >= 5280) { val mi = niceNumber(maxFt / 5280); mi * 1609.344 to "${if (mi < 1) mi.toString() else mi.toInt().toString()} mi" } else { val ft = niceNumber(maxFt); ft * 0.3048 to "${ft.toInt()} ft" }
    }
    val wDp = (len / mpp).toFloat()
    Column(modifier.clip(RoundedCornerShape(6.dp)).background(Color(0x99000000)).padding(horizontal = 6.dp, vertical = 3.dp)) {
        Text(label, color = HudColors.OnPanel, fontSize = 12.sp)
        Canvas(Modifier.width(wDp.dp).height(6.dp)) {
            drawLine(HudColors.OnPanel, Offset(0f, size.height), Offset(size.width, size.height), 3f)
            drawLine(HudColors.OnPanel, Offset(0f, 0f), Offset(0f, size.height), 3f); drawLine(HudColors.OnPanel, Offset(size.width, 0f), Offset(size.width, size.height), 3f)
        }
    }
}

private fun niceNumber(max: Double): Double {
    if (max <= 0) return 1.0
    val p = 10.0.pow(floor(log10(max)))
    return listOf(5.0, 2.0, 1.0).map { it * p }.first { it <= max }
}

@Composable
private fun ProjectPicker(projects: List<String>, current: String?, onPick: (String?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        TextButton({ open = true }) { Text(current ?: "All projects", maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.weight(1f)); Icon(painterResource(FscRes.drawable.fsc_down), "Choose project", Modifier.size(18.dp)) }
        DropdownMenu(open, { open = false }) {
            DropdownMenuItem({ Text("All projects") }, { onPick(null); open = false })
            projects.forEach { p -> DropdownMenuItem({ Text(p) }, { onPick(p); open = false }) }
        }
    }
}

@Composable
private fun SearchBox(
    c: AppContainer, photos: List<MapPhoto>, markers: List<MapPoint>, datasets: List<com.fieldsurvey.app.map.DatasetInfo>, centre: () -> LatLng?,
    onPlace: (com.fieldsurvey.core.PlaceSearch.Place) -> Unit, onPick: (String, Double, Double, String, String) -> Unit,
) {
    var q by remember { mutableStateOf("") }
    val vec = remember(datasets) { datasets.filter { it.kind == DatasetKind.VECTOR }.flatMap { c.datasets.names(it.id) } }
    val hits = remember(q, photos, markers, vec) {
        if (q.length < 2) emptyList() else {
            val ql = q.lowercase()
            markers.filter { it.name.lowercase().contains(ql) }.map { Triple("📍 ${it.name}", it, "marker") } +
                photos.filter { it.title.lowercase().contains(ql) }.map { Triple("📷 ${it.title}", MapPoint(it.id, it.title, it.lat, it.lon, "photo"), "photo") } +
                vec.filter { it.name.lowercase().contains(ql) }.map { Triple("◆ ${it.name}", MapPoint(it.id, it.name, it.lat, it.lon, "feature"), "feature") }
        }.take(30)
    }
    val recent by c.recentPlaces.list.collectAsStateWithLifecycle()
    val typedCoords = remember(q) { com.fieldsurvey.core.PlaceSearch.coordinates(q) }
    // places by name: asked for once typing pauses, 3 letters or more, one search at a time (the service asks apps to keep it light)
    var places by remember { mutableStateOf<List<com.fieldsurvey.core.PlaceSearch.Place>>(emptyList()) }
    var placeNote by remember { mutableStateOf<String?>(null) }
    var searching by remember { mutableStateOf(false) }
    LaunchedEffect(q) {
        places = emptyList(); placeNote = null
        val t = q.trim()
        if (t.length < com.fieldsurvey.core.PlaceSearch.MIN_LETTERS || typedCoords != null) { searching = false; return@LaunchedEffect }
        delay(600)
        searching = true
        val near = centre()
        val found = withContext(Dispatchers.IO) { c.tileServer.searchPlaces(t, near?.latitude, near?.longitude) }
        searching = false
        if (found == null) placeNote = "Place search needs signal. Typed coordinates, recent places and your own markers still work."
        else { places = found; if (found.isEmpty()) placeNote = "No places found by that name." }
    }
    fun pick(p: com.fieldsurvey.core.PlaceSearch.Place) { if (p.kind != "coordinates") c.recentPlaces.add(p); onPlace(p) }
    val recentHits = remember(q, recent) { if (q.isBlank()) recent else recent.filter { it.name.contains(q.trim(), true) } }
    Column(Modifier.fillMaxWidth().padding(top = 4.dp).clip(RoundedCornerShape(10.dp)).background(mapPanel(0xEE)).padding(6.dp)) {
        OutlinedTextField(q, { q = it }, label = { Text("Search cities, places, coordinates, markers, photos") }, singleLine = true,
            modifier = Modifier.fillMaxWidth().testTag("map_search_field"))
        LazyColumn(Modifier.heightIn(max = 320.dp)) {
            typedCoords?.let { p -> item { PlaceRow("⌖ Go to " + p.name, p.detail) { pick(p) } } }
            items(hits) { (label, p, kind) -> Text(label, color = HudColors.OnPanel, modifier = Modifier.fillMaxWidth().clickable(role = Role.Button) { onPick(p.name, p.lat, p.lon, kind, p.id) }.padding(12.dp)) }
            if (recentHits.isNotEmpty()) {
                item { Text(if (q.isBlank()) "Recent places" else "Recent places that match", color = HudColors.Muted, fontSize = 12.sp, modifier = Modifier.padding(start = 6.dp, top = 6.dp)) }
                items(recentHits) { p -> PlaceRow("🕘 " + p.name, p.detail) { pick(p) } }
            }
            items(places.filterNot { p -> recentHits.any { it == p } }) { p -> PlaceRow("🏙 " + p.name, p.detail) { pick(p) } }
        }
        if (searching) Text("Searching places…", color = HudColors.Info, fontSize = 12.sp, modifier = Modifier.padding(6.dp))
        placeNote?.let { Text(it, color = HudColors.Muted, fontSize = 12.sp, modifier = Modifier.padding(6.dp)) }
        if (q.length in 1 until com.fieldsurvey.core.PlaceSearch.MIN_LETTERS && hits.isEmpty()) Text("Type at least 3 letters to search places.", color = HudColors.Muted, fontSize = 12.sp, modifier = Modifier.padding(6.dp))
        if (places.isNotEmpty()) Text(com.fieldsurvey.core.PlaceSearch.ATTRIBUTION, color = HudColors.Hint, fontSize = 11.sp, modifier = Modifier.padding(6.dp))
    }
}

@Composable
private fun PlaceRow(title: String, detail: String, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).padding(horizontal = 12.dp, vertical = 8.dp)) {
        Text(title, color = HudColors.OnPanel)
        if (detail.isNotBlank()) Text(detail, color = HudColors.Muted, fontSize = 12.sp)
    }
}

@Composable
private fun InfoPanel(
    c: AppContainer, centre: LatLng?, centreElev: String?, heading: Double?, headingSigma: Double?, units: UnitSystem, coordMode: CoordMode,
    sel: Selection?, tool: MapTool, measure: List<Pair<Double, Double>>, profile: TerrainProfile?, status: String?,
    onOpenPhoto: (String) -> Unit, onUndo: () -> Unit, onClearSel: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().heightIn(max = 320.dp).background(mapPanel(0xEE)).verticalScroll(rememberScrollState()).padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        centre?.let { Text("Centre " + CoordFormat.format(coordMode, it.latitude, it.longitude) + (heading?.let { h -> String.format(Locale.ROOT, "   heading %.0f°T", h) + (headingSigma?.let { sg -> String.format(Locale.ROOT, " ±%.0f° (est.)", sg) } ?: "") } ?: ""),
            color = HudColors.OnPanel, fontSize = 13.sp, fontFamily = FontFamily.Monospace) }
        if (heading != null && headingSigma != null) Text(OrientationWedge.CAVEAT, color = HudColors.Muted, fontSize = 12.sp)
        centreElev?.let { Text(it, color = HudColors.Muted, fontSize = 12.sp) }
        status?.let { Text(it, color = HudColors.Info, fontSize = 12.sp) }
        val onlineFailing by c.tileServer.onlineFailing.collectAsStateWithLifecycle()
        val onlineOn = c.mapLayers.config.collectAsStateWithLifecycle().value.layers.any { it.visible && (it.id.startsWith("online:") || it.id.startsWith("lidar:")) }
        if (onlineFailing && onlineOn) Text("The online map isn't loading (no signal, or the map service is down). Showing the offline map.", color = HudColors.Caution, fontSize = 12.sp)
        val streetsMissing by c.tileServer.streetsMissing.collectAsStateWithLifecycle()
        val streetsOn = c.mapLayers.config.collectAsStateWithLifecycle().value.layers.any { it.visible && it.id == "osm:streets" }
        if (streetsMissing && streetsOn) Text("No street map here: no signal, and this area isn't saved. While you have signal, save areas in Layers.", color = HudColors.Caution, fontSize = 12.sp)
        if (tool == MapTool.MEASURE) {
            Text(if (measure.size < 2) "Tap the map to add measuring points" else "Distance ${fmtLen(MapFeatures.lengthM(measure), units)} over ${measure.size - 1} leg(s) (ellipsoidal, horizontal)", color = HudColors.Highlight, fontSize = 14.sp)
            if (measure.isNotEmpty()) TextButton(onUndo) { Text("Undo last point") }
        }
        if (tool == MapTool.PROFILE) {
            if (profile == null) Text("Tap the start and end of the profile line", color = HudColors.Highlight, fontSize = 13.sp)
            else ProfileView(profile, units)
        }
        sel?.let { s -> SelectionView(c, s, units, onOpenPhoto, onClearSel) }
    }
}

@Composable
private fun SelectionView(c: AppContainer, s: Selection, units: UnitSystem, onOpenPhoto: (String) -> Unit, onClear: () -> Unit) {
    HorizontalDivider(color = HudColors.OnPanel.copy(alpha = 0.33f))
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(when (s.kind) { "photo" -> "📷 "; "marker" -> "📍 "; "target" -> "🎯 estimated "; "point" -> "🎯 estimated "; "place" -> "🏙 "; else -> "◆ " } + s.name, color = HudColors.OnPanel, fontSize = 14.sp, modifier = Modifier.weight(1f))
        TextButton(onClear) { Text("✕") }
    }
    if (s.kind == "target" || s.kind == "point") Text("This is an ESTIMATE computed from the photo's direction, not a measured position.", color = HudColors.Caution, fontSize = 12.sp)
    if (s.kind == "photo") {
        val r = c.repository.state.value.records.firstOrNull { it.captureId == s.id }
        if (r != null) {
            val bmp by produceState<android.graphics.Bitmap?>(null, r.captureId) { value = withContext(Dispatchers.IO) { ImageLoading.loadUpright(c.storage.original(c.repository.baseOf(r)), r.image.exifOrientation, 360) } }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                bmp?.let { Image(it.asImageBitmap(), null, Modifier.size(110.dp).clip(RoundedCornerShape(6.dp)), colorFilter = HudColors.PhotoFilter) }
                Column {
                    Text(r.time.localIso.take(19).replace('T', ' '), color = HudColors.Muted, fontSize = 12.sp)
                    Text("Bearing " + (r.orientation.trueBearingCorrectedDeg?.let { String.format(Locale.ROOT, "%.1f°T", it) } ?: "not measured (no true bearing)"), color = HudColors.Muted, fontSize = 12.sp)
                    Text("GPS ±" + (r.location.horizontalAccuracyM?.let { fmtLen(it, units) } ?: "?") + " · " + (r.location.status), color = HudColors.Muted, fontSize = 12.sp)
                    r.user.notes?.takeIf { it.isNotBlank() }?.let { Text(it, color = HudColors.OnPanel, fontSize = 12.sp, maxLines = 3) }
                    Button({ onOpenPhoto(r.captureId) }) { Text("Open photo") }
                }
            }
        }
    }
    Text(CoordFormat.decimal(s.lat, s.lon), color = HudColors.Muted, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
}

@Composable
private fun ProfileView(p: TerrainProfile, units: UnitSystem) {
    val el = p.samples.mapNotNull { it.elevationM }
    if (el.size < 2) { Text("No terrain data along this line" + if (p.missing > 0) " (${p.missing} of ${p.samples.size} samples have no data)" else "", color = HudColors.Caution, fontSize = 13.sp); return }
    val lo = el.min(); val hi = el.max(); val span = maxOf(1.0, hi - lo)
    Text("Profile ${fmtLen(p.lengthM, units)}: ${fmtElev(p.startM ?: Double.NaN, units)} → ${fmtElev(p.endM ?: Double.NaN, units)}" +
        (p.startM?.let { a -> p.endM?.let { b -> "  (Δ ${fmtElev(b - a, units)})" } } ?: ""), color = HudColors.OnPanel, fontSize = 13.sp)
    Text("Climb ${fmtElev(p.climbM, units)}, descent ${fmtElev(p.descentM, units)}, min ${fmtElev(lo, units)}, max ${fmtElev(hi, units)}" +
        (p.overallSlopeDeg?.let { String.format(Locale.ROOT, ", grade %.1f°", it) } ?: "") + (p.maxSlopeDeg?.let { String.format(Locale.ROOT, ", steepest %.0f°", it) } ?: ""), color = HudColors.Muted, fontSize = 12.sp)
    val sources = p.samples.mapNotNull { it.source }.distinctBy { it.id }
    Text("From " + sources.joinToString("; ") { String.format(Locale.ROOT, "%s (%.1f m, %s, %s)", it.label, it.resolutionM, it.surface.label, it.verticalInfo) } +
        if (p.missing > 0) ". ${p.missing} sample(s) without data are left as gaps." else "", color = HudColors.Hint, fontSize = 12.sp)
    Canvas(Modifier.fillMaxWidth().height(110.dp).background(HudColors.OnPanel.copy(alpha = 0.13f))) {
        var prev: Offset? = null
        for (s in p.samples) {
            val z = s.elevationM
            if (z == null) { prev = null; continue }
            val pt = Offset((s.distanceM / p.lengthM * size.width).toFloat(), (size.height - (z - lo) / span * size.height * 0.9 - size.height * 0.05).toFloat())
            prev?.let { drawLine(HudColors.Highlight, it, pt, 3f) }
            prev = pt
        }
        drawRect(HudColors.OnPanel.copy(alpha = 0.33f), style = Stroke(1f))
    }
}

@Composable
private fun LayerSheet(c: AppContainer, cfg: com.fieldsurvey.app.map.MapConfig, datasets: List<com.fieldsurvey.app.map.DatasetInfo>, onClose: () -> Unit, onOfflineData: () -> Unit, visibleBox: () -> DoubleArray?) {
    Surface(Modifier.fillMaxSize().safeDrawingPadding().padding(10.dp), shape = RoundedCornerShape(14.dp), color = mapPanel(0xF2)) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Layers", style = MaterialTheme.typography.titleMedium, color = HudColors.OnPanel, modifier = Modifier.weight(1f))
                TextButton(onOfflineData) { Text("Offline data…") }
                TextButton(onClose) { Text("Done") }
            }
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                AssistChip({ c.mapLayers.solo(MapLayerStore.LIDAR) }, { Text("Lidar only") }, Modifier.testTag("layer_lidar_only"))
                listOf("streets" to "Street map", "satellite" to "Satellite (online)", "topo" to "Topo map (online)", "opentopo" to "OpenTopoMap (online)", "lidar" to "Lidar on top (online)", "imagery" to "Imported imagery", "hillshade" to "Hillshade", "terrain" to "Terrain", "combined" to "Combined").forEach { (k, l) ->
                    AssistChip({ c.mapLayers.quick(k) }, { Text(l) })
                }
            }
            val soloBefore by c.mapLayers.soloBefore.collectAsStateWithLifecycle()
            soloBefore?.let { before ->
                val on = cfg.layers.filter { it.visible }
                val soloName = if (on.size == 1) "Showing only " + MapLayerStore.label(on[0].id, datasets).substringBefore(" (") else "Layers changed since showing one on its own"
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(HudColors.OnPanel.copy(alpha = 0.13f)).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(soloName, color = HudColors.Info, fontSize = 13.sp, modifier = Modifier.weight(1f))
                    TextButton({ c.mapLayers.restoreSolo() }, Modifier.testTag("layer_solo_back")) { Text(before.count { it.value }.let { n -> if (n == 1) "Back to my 1 layer" else "Back to my $n layers" }) }
                }
            }
            LidarControls(c, cfg, visibleBox)
            StreetMapOffline(c, visibleBox)
            if (datasets.none { it.kind == DatasetKind.IMAGERY }) Text("No aerial imagery imported: import an MBTiles package in Offline data.", color = HudColors.Caution, fontSize = 12.sp)
            if (datasets.none { it.kind == DatasetKind.DEM } && c.targets.srtm() == null) Text("No terrain imported: terrain layers stay empty until you import a DEM GeoTIFF (or SRTM tiles).", color = HudColors.Caution, fontSize = 12.sp)
            // a dataset switched off in Offline data has no layer entry here (its position and opacity are kept for when it is switched back on)
            val shown = cfg.layers.reversed().filter { l -> !(l.id.startsWith("img:") || l.id.startsWith("vec:")) || datasets.any { d -> d.id == l.id.substring(4) && d.enabled } }
            var filter by remember { mutableStateOf(com.fieldsurvey.core.LayerFilter.ALL) }
            var expanded by remember { mutableStateOf<String?>(null) }
            var folded by remember { mutableStateOf(setOf<String>()) }
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                com.fieldsurvey.core.LayerFilter.values().forEach { f ->
                    val n = shown.count { f.keeps(it.id, it.visible) }
                    FilterChip(filter == f, { filter = f }, { Text("${f.label} ($n)") }, Modifier.testTag("layer_filter_${f.name.lowercase()}"))
                }
            }
            Text("Tap a layer's name for its opacity and order. Top of each list draws on top.", color = HudColors.Hint, fontSize = 12.sp)
            val kept = shown.filter { filter.keeps(it.id, it.visible) }
            if (kept.isEmpty()) Text(if (filter == com.fieldsurvey.core.LayerFilter.ON) "No layers are on." else "Nothing here yet.", color = HudColors.Muted, fontSize = 13.sp)
            for (g in com.fieldsurvey.core.LayerGroup.values()) {
                val inGroup = kept.filter { com.fieldsurvey.core.LayerGroup.of(it.id) == g }
                if (inGroup.isNotEmpty()) {
                val on = shown.count { com.fieldsurvey.core.LayerGroup.of(it.id) == g && it.visible }
                val total = shown.count { com.fieldsurvey.core.LayerGroup.of(it.id) == g }
                val isFolded = g.name in folded && filter == com.fieldsurvey.core.LayerFilter.ALL
                Row(Modifier.fillMaxWidth().clickable(enabled = filter == com.fieldsurvey.core.LayerFilter.ALL) { folded = if (g.name in folded) folded - g.name else folded + g.name }.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (filter == com.fieldsurvey.core.LayerFilter.ALL) Text(if (isFolded) "▸ " else "▾ ", color = HudColors.OnPanel, fontSize = 14.sp)
                    Text(g.title, color = HudColors.OnPanel, fontSize = 14.sp, modifier = Modifier.weight(1f))
                    Text("$on of $total on", color = if (on > 0) HudColors.Info else HudColors.Muted, fontSize = 12.sp)
                    if (on > 0) TextButton({ shown.filter { com.fieldsurvey.core.LayerGroup.of(it.id) == g && it.visible }.forEach { c.mapLayers.set(it.id, visible = false) } }) { Text("All off") }
                }
                if (!isFolded) for (l in inGroup) {
                    var op by remember(l.id, l.opacity) { mutableFloatStateOf(l.opacity) }
                    val open = expanded == l.id
                    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(HudColors.OnPanel.copy(alpha = if (l.visible) 0.20f else 0.08f)).padding(horizontal = 8.dp, vertical = 2.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(MapLayerStore.label(l.id, datasets), color = if (l.visible) HudColors.OnPanel else HudColors.Muted, fontSize = 14.sp,
                                modifier = Modifier.weight(1f).clickable { expanded = if (open) null else l.id }.padding(vertical = 8.dp))
                            Switch(l.visible, { v -> c.mapLayers.set(l.id, visible = v) }, Modifier.testTag("layer_switch_${l.id}"))
                        }
                        if (open) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("Opacity ${(op * 100).toInt()}%", color = HudColors.Muted, fontSize = 12.sp, modifier = Modifier.width(92.dp))
                                Slider(op, { op = it }, Modifier.weight(1f), valueRange = 0f..1f, onValueChangeFinished = { c.mapLayers.set(l.id, opacity = op) })
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                TextButton({ c.mapLayers.solo(l.id) }) { Text("Show only this") }
                                Spacer(Modifier.weight(1f))
                                TextButton({ c.mapLayers.move(l.id, up = true) }) { Text("▲ Up") }
                                TextButton({ c.mapLayers.move(l.id, up = false) }) { Text("▼ Down") }
                            }
                        }
                    }
                }
                }
            }
            HorizontalDivider(color = HudColors.OnPanel.copy(alpha = 0.33f))
            Text("Terrain lighting and styles", color = HudColors.OnPanel, fontSize = 14.sp)
            val t = cfg.terrain
            ParamSlider("Light direction", t.azimuthDeg.toFloat(), 0f..360f, "%.0f°") { v -> c.mapLayers.update { it.copy(terrain = it.terrain.copy(azimuthDeg = v.toDouble())) } }
            ParamSlider("Light height", t.altitudeDeg.toFloat(), 5f..85f, "%.0f°") { v -> c.mapLayers.update { it.copy(terrain = it.terrain.copy(altitudeDeg = v.toDouble())) } }
            ParamSlider("Vertical exaggeration", t.exaggeration.toFloat(), 1f..6f, "%.1f×") { v -> c.mapLayers.update { it.copy(terrain = it.terrain.copy(exaggeration = v.toDouble())) } }
            ParamSlider("Local relief radius", t.reliefRadiusM.toFloat(), 3f..60f, "%.0f m") { v -> c.mapLayers.update { it.copy(terrain = it.terrain.copy(reliefRadiusM = v.toDouble())) } }
            ParamSlider("Local relief colour range", t.reliefRangeM.toFloat(), 0.2f..5f, "±%.1f m") { v -> c.mapLayers.update { it.copy(terrain = it.terrain.copy(reliefRangeM = v.toDouble())) } }
            Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Contours", color = HudColors.Muted, fontSize = 12.sp)
                listOf<Double?>(null, 0.5, 1.0, 2.0, 5.0, 10.0, 20.0).forEach { v ->
                    FilterChip(t.contourM == v, { c.mapLayers.update { it.copy(terrain = it.terrain.copy(contourM = v)) } }, { Text(v?.let { if (it < 1) "${it} m" else "${it.toInt()} m" } ?: "auto") })
                }
            }
            ParamSlider("Photo cone length (display only)", cfg.coneLengthM.toFloat(), 10f..500f, "%.0f m") { v -> c.mapLayers.update { it.copy(coneLengthM = v.toDouble()) } }
            Text("Terrain is drawn only from imported data. Past each dataset's native resolution the map magnifies the last tiles instead of inventing detail.", color = HudColors.Hint, fontSize = 12.sp)
        }
    }
}

/** Saving the street map for offline use: the area that was on screen, with the download's progress and the saved areas. */
@Composable
private fun StreetMapOffline(c: AppContainer, visibleBox: () -> DoubleArray?) {
    val areas by c.streetMap.areas.collectAsStateWithLifecycle()
    val dl by c.streetMap.download.collectAsStateWithLifecycle()
    val box = remember { visibleBox() }
    val pieces = remember(box) { box?.let { c.streetMap.tileCount(it[0], it[1], it[2], it[3]) } }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(HudColors.OnPanel.copy(alpha = 0.13f)).padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Street map offline", color = HudColors.OnPanel, fontSize = 14.sp)
        val d = dl
        if (d?.running == true) {
            Text("Saving ${d.done} of ${d.total} map pieces, ${com.fieldsurvey.app.map.mb(d.bytes)}", color = HudColors.Info, fontSize = 12.sp)
            LinearProgressIndicator({ if (d.total > 0) d.done / d.total.toFloat() else 0f }, Modifier.fillMaxWidth())
            TextButton({ c.streetMap.cancel() }) { Text("Stop") }
        } else {
            when {
                box == null -> Text("Open the map first, then save the area it shows.", color = HudColors.Hint, fontSize = 12.sp)
                pieces != null && pieces > com.fieldsurvey.app.map.StreetMapStore.MAX_TILES ->
                    Text("The area that was on screen is too big to save in one go (${"%,d".format(pieces)} map pieces; the limit is ${"%,d".format(com.fieldsurvey.app.map.StreetMapStore.MAX_TILES)}). Zoom in a few steps and try again.", color = HudColors.Caution, fontSize = 12.sp)
                else -> Button({
                    val b = box; val name = "Area at " + CoordFormat.decimal((b[0] + b[2]) / 2, (b[1] + b[3]) / 2, 3)
                    c.tileServer.saveStreetArea(name, b[0], b[1], b[2], b[3])
                }, Modifier.testTag("save_street_area")) { Text("Save the area that was on screen (${pieces} map pieces)") }
            }
            d?.message?.let { m -> Row(verticalAlignment = Alignment.CenterVertically) {
                Text(m, color = if (m.startsWith("Saved")) HudColors.Info else HudColors.Caution, fontSize = 12.sp, modifier = Modifier.weight(1f))
                TextButton({ c.streetMap.clearMessage() }) { Text("OK") }
            } }
        }
        for (a in areas) Row(verticalAlignment = Alignment.CenterVertically) {
            Text(a.name + " · " + com.fieldsurvey.app.map.mb(a.bytes) + if (a.complete) "" else " · has gaps", color = HudColors.Muted, fontSize = 12.sp, modifier = Modifier.weight(1f))
            TextButton({ c.streetMap.delete(a.id) }) { Text("Delete") }
        }
        Text("Saved areas work with no signal at every zoom. Elsewhere the street map needs signal. Map data © OpenStreetMap contributors, tiles from OpenFreeMap.", color = HudColors.Hint, fontSize = 12.sp)
    }
}

/** Lidar settings: how it's drawn, the contour spacing, and saving the area on screen for no signal. Shown when a lidar layer is on. */
@Composable
private fun LidarControls(c: AppContainer, cfg: com.fieldsurvey.app.map.MapConfig, visibleBox: () -> DoubleArray?) {
    val lidarOn = cfg.layers.any { it.id == MapLayerStore.LIDAR && it.visible }
    val contoursOn = cfg.layers.any { it.id == MapLayerStore.LIDAR_CONTOURS && it.visible }
    val coverageOn = cfg.layers.any { it.id == MapLayerStore.LIDAR_COVERAGE && it.visible }
    val areas by c.lidarAreas.areas.collectAsStateWithLifecycle()
    val dl by c.lidarAreas.download.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var projects by remember { mutableStateOf<String?>(null) }
    if (!lidarOn && !contoursOn && !coverageOn && areas.isEmpty() && dl == null) return
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(HudColors.OnPanel.copy(alpha = 0.13f)).padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Lidar", color = HudColors.OnPanel, fontSize = 14.sp)
        if (coverageOn) {
            Text("The light fill shows where USGS has 1 m lidar elevation.", color = HudColors.Hint, fontSize = 12.sp)
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton({
                    val b = visibleBox() ?: run { projects = "Open the map first."; return@TextButton }
                    projects = "Looking up…"
                    scope.launch {
                        val r = withContext(Dispatchers.IO) { c.tileServer.lidarProjectsAt((b[0] + b[2]) / 2, (b[1] + b[3]) / 2) }
                        projects = when {
                            r == null -> "Couldn't look it up; this needs signal."
                            r.isEmpty() -> "No 1 m lidar at the map centre."
                            else -> "1 m lidar at the map centre: " + r.joinToString("; ") { it.line }
                        }
                    }
                }, Modifier.testTag("lidar_projects")) { Text("Which lidar is at the centre?") }
            }
            projects?.let { Text(it, color = HudColors.Info, fontSize = 12.sp) }
        }
        if (lidarOn) {
            Text("How it's drawn", color = HudColors.Muted, fontSize = 12.sp)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                com.fieldsurvey.core.Usgs3dep.View.values().forEach { v ->
                    FilterChip(cfg.lidarView == v.key, { c.mapLayers.update { it.copy(lidarView = v.key) } }, { Text(v.label) }, Modifier.testTag("lidar_view_${v.key}"))
                }
            }
            Text("Zoom in until the screen shows about 3 km across or less to see 1 m lidar, where USGS has flown it. Elsewhere it shows about 10 m detail. US only.", color = HudColors.Hint, fontSize = 12.sp)
            LidarHeightsRow(c, visibleBox)
        }
        if (contoursOn) {
            Text("Contour lines every", color = HudColors.Muted, fontSize = 12.sp)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                com.fieldsurvey.core.Usgs3dep.Contours.values().forEach { k ->
                    FilterChip(cfg.lidarContours == k.key, { c.mapLayers.update { it.copy(lidarContours = k.key) } }, { Text(k.label.removePrefix("every ")) }, Modifier.testTag("lidar_contours_${k.key}"))
                }
            }
            Text("Contour lines show once you're zoomed in to a few hundred metres across.", color = HudColors.Hint, fontSize = 12.sp)
        }
        // save for no signal: the drawing that's picked now, plus the contour lines if they're on
        val keys = buildList { if (lidarOn) add(com.fieldsurvey.core.Usgs3dep.View.of(cfg.lidarView).key); if (contoursOn) add(com.fieldsurvey.core.Usgs3dep.Contours.of(cfg.lidarContours).key) }
        val box = remember { visibleBox() }
        val pieces = remember(box, keys) { box?.let { if (keys.isEmpty()) null else c.lidarAreas.tileCount(it[0], it[1], it[2], it[3], keys) } }
        val d = dl
        if (d?.running == true) {
            Text("Saving ${d.done} of ${d.total} lidar pictures, ${com.fieldsurvey.app.map.mb(d.bytes)}", color = HudColors.Info, fontSize = 12.sp)
            LinearProgressIndicator({ if (d.total > 0) d.done / d.total.toFloat() else 0f }, Modifier.fillMaxWidth())
            TextButton({ c.lidarAreas.cancel() }) { Text("Stop") }
        } else {
            if (keys.isNotEmpty()) when {
                box == null -> Text("Open the map first, then save the area it shows.", color = HudColors.Hint, fontSize = 12.sp)
                pieces != null && pieces > com.fieldsurvey.app.map.LidarAreaStore.MAX_TILES ->
                    Text("The area that was on screen is too big to save in one go (${"%,d".format(pieces)} lidar pictures; the limit is ${"%,d".format(com.fieldsurvey.app.map.LidarAreaStore.MAX_TILES)}). Zoom in a few steps and try again.", color = HudColors.Caution, fontSize = 12.sp)
                else -> Button({
                    val b = box; val name = "Area at " + CoordFormat.decimal((b[0] + b[2]) / 2, (b[1] + b[3]) / 2, 3)
                    c.tileServer.saveLidarArea(name, b[0], b[1], b[2], b[3], keys)
                }, Modifier.testTag("save_lidar_area")) { Text("Save this lidar for no signal (${pieces} pictures)") }
            }
            d?.message?.let { m -> Row(verticalAlignment = Alignment.CenterVertically) {
                Text(m, color = if (m.startsWith("Saved")) HudColors.Info else HudColors.Caution, fontSize = 12.sp, modifier = Modifier.weight(1f))
                TextButton({ c.lidarAreas.clearMessage() }) { Text("OK") }
            } }
        }
        for (a in areas) Row(verticalAlignment = Alignment.CenterVertically) {
            val drawn = a.keys.joinToString(", ") { k -> com.fieldsurvey.core.Usgs3dep.View.values().firstOrNull { it.key == k }?.label ?: com.fieldsurvey.core.Usgs3dep.Contours.values().firstOrNull { it.key == k }?.let { "contours " + it.label } ?: k }
            Text(a.name + " · " + drawn + " · " + com.fieldsurvey.app.map.mb(a.bytes) + if (a.complete) "" else " · has gaps", color = HudColors.Muted, fontSize = 12.sp, modifier = Modifier.weight(1f))
            TextButton({ c.lidarAreas.delete(a.id) }) { Text("Delete") }
        }
        if (areas.isNotEmpty() || keys.isNotEmpty()) Text("Saved lidar works with no signal, in the drawing it was saved in. Switching the drawing needs signal unless you save that one too.", color = HudColors.Hint, fontSize = 12.sp)
    }
}

@Composable
private fun ParamSlider(label: String, value: Float, range: ClosedFloatingPointRange<Float>, fmt: String, onDone: (Float) -> Unit) {
    var v by remember(value) { mutableFloatStateOf(value) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("$label ${String.format(Locale.ROOT, fmt, v)}", color = HudColors.Muted, fontSize = 12.sp, modifier = Modifier.width(170.dp))
        Slider(v, { v = it }, Modifier.weight(1f), valueRange = range, onValueChangeFinished = { onDone(v) })
    }
}

/** Map panels take the look's own screen colour (one scheme with the settings screens and the camera), near-black red at night. */
private fun mapPanel(alpha: Int): Color = if (HudColors.night) Color((alpha shl 24) or 0x140404) else HudColors.lookBase.copy(alpha = alpha / 255f)

/** Save raw lidar heights for the area on screen, so distances, profiles and heights work offline with 1 m lidar. */
@Composable
private fun LidarHeightsRow(c: AppContainer, visibleBox: () -> DoubleArray?) {
    val st by c.lidarHeights.status.collectAsStateWithLifecycle()
    val box = remember { visibleBox() }
    val req = remember(box) { box?.let { com.fieldsurvey.core.Usgs3dep.heightsRequest(it[0], it[1], it[2], it[3]) } }
    val s = st
    if (s?.running == true) {
        Text(s.message, color = HudColors.Info, fontSize = 12.sp)
        LinearProgressIndicator(Modifier.fillMaxWidth())
        TextButton({ c.lidarHeights.cancel() }) { Text("Stop") }
        return
    }
    if (req != null) {
        val cell = if (req.cellM <= 1.0) "1 m" else "${Math.round(req.cellM)} m"
        Button({ val b = box!!; c.lidarHeights.save(b[0], b[1], b[2], b[3]) }, Modifier.testTag("save_lidar_heights")) {
            Text("Save lidar heights here ($cell cells, about ${com.fieldsurvey.app.map.mb(req.approxBytes)})")
        }
        Text("Heights, not a picture: target distances, profiles and heights then use 1 m lidar here with no signal." +
            if (req.cellM > 1.0) " Zoom in to about 3 km across for 1 m cells." else "", color = HudColors.Hint, fontSize = 12.sp)
    }
    s?.message?.let { m -> Row(verticalAlignment = Alignment.CenterVertically) {
        Text(m, color = if (m.startsWith("Saved")) HudColors.Info else HudColors.Caution, fontSize = 12.sp, modifier = Modifier.weight(1f))
        TextButton({ c.lidarHeights.clearMessage() }) { Text("OK") }
    } }
}
