package com.fieldsurvey.app.ui

import com.fieldsurvey.app.R as FscRes
import com.fieldsurvey.app.settings.HudDensity
import android.content.res.Configuration
import android.graphics.Bitmap
import android.hardware.camera2.CameraMetadata
import android.os.Handler
import android.os.Looper
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.fieldsurvey.app.AppContainer
import com.fieldsurvey.app.camera.CameraEngine
import com.fieldsurvey.app.camera.CameraLens
import com.fieldsurvey.app.camera.EngineState
import com.fieldsurvey.app.camera.ProSettings
import com.fieldsurvey.app.camera.ZoomMode
import com.fieldsurvey.app.capture.CaptureOutcome
import com.fieldsurvey.app.settings.AppSettings
import com.fieldsurvey.app.settings.FlashSetting
import com.fieldsurvey.app.settings.ReticleStyle
import com.fieldsurvey.core.BearingStatus
import com.fieldsurvey.core.CaptureRecord
import com.fieldsurvey.core.NorthReference
import com.fieldsurvey.core.OverlayLayout
import com.fieldsurvey.core.ScreenRotation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import com.fieldsurvey.core.Geo
import com.fieldsurvey.core.distanceBearing
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt

/** An AR pin kept as a world direction (TRUE bearing, elevation) so it can be re-projected every frame. */
/** Test-only switch (see the pose loop). Always false in the shipped app. */
object UiTestHooks { @Volatile var calmPoseLoop = false
    /** Map opens here (latitude, longitude, zoom) without following GPS. */
    @Volatile var mapStart: Triple<Double, Double, Double>? = null
    /** The open map, for tests that inspect what it drew. */
    @Volatile var map: org.maplibre.android.maps.MapLibreMap? = null }

private data class PinTarget(val label: String, val bearingDeg: Double, val elevationDeg: Double, val noHeight: Boolean, val active: Boolean)
/** The Repeat Photo reference's centre direction, in whichever of true/magnetic bearing the reference has. */
private data class RefTarget(val trueDeg: Double?, val magDeg: Double?, val elevationDeg: Double)
private class PinHolder {
    @Volatile var pins: List<PinTarget> = emptyList(); @Volatile var ref: RefTarget? = null
    /** The guided marker's search circle as world directions (TRUE bearing, elevation); null = no direction for that point. */
    @Volatile var ring: List<Pair<Double, Double>?> = emptyList()
    /** Skyline and Sun path as world directions (TRUE bearing, elevation), and their labelled dots. */
    @Volatile var lines: List<Pair<ArLineKind, List<Pair<Double, Double>?>>> = emptyList()
    @Volatile var marks: List<Triple<String, Pair<Double, Double>, ArLineKind>> = emptyList()
}

/**
 * Skyline and today's Sun path, CALCULATED. The skyline (out to 40 km from the elevation data) is redone when the camera has moved
 * about 30 m or the elevation data changed; the Sun's day every 5 minutes.
 */
private class SkyCache(private val c: AppContainer) {
    val busy = java.util.concurrent.atomic.AtomicBoolean(false)
    @Volatile private var lat = Double.NaN; @Volatile private var lon = Double.NaN; @Volatile private var terrainV = -1; @Volatile private var atMs = 0L; @Volatile private var sunAtMs = 0L
    @Volatile var skyline: List<com.fieldsurvey.core.SkylinePoint?> = emptyList(); private set
    @Volatile var labels: List<com.fieldsurvey.core.SkylineLabel> = emptyList(); private set
    @Volatile var sun: com.fieldsurvey.core.SunDay? = null; private set
    private val peaks: List<Pair<Triple<String, Double, Double>, Double>> by lazy {
        runCatching {
            val o = org.json.JSONObject(c.app.assets.open("basemap/peaks.geojson").bufferedReader().use { it.readText() })
            val f = o.getJSONArray("features")
            (0 until f.length()).mapNotNull { i ->
                val ft = f.getJSONObject(i); val p = ft.getJSONObject("properties"); val g = ft.getJSONObject("geometry").getJSONArray("coordinates")
                val h = p.optDouble("elev", Double.NaN).takeIf { it.isFinite() } ?: return@mapNotNull null
                Triple(p.optString("name", "Peak"), g.getDouble(1), g.getDouble(0)) to h
            }
        }.getOrDefault(emptyList())
    }

    fun needsSkyline(here: NavPoint): Boolean = lat.isNaN() || c.datasets.terrainVersion.value != terrainV ||
        Geo.distanceBearing(lat, lon, here.lat, here.lon).first > 30.0 || System.currentTimeMillis() - atMs > 10 * 60_000L

    fun computeSkyline(here: NavPoint, camH: Double) {
        val t = c.datasets.terrain()
        val ground = t.elevationMslM(here.lat, here.lon)
        val eye = (ground ?: here.altMsl ?: run { skyline = emptyList(); labels = emptyList(); return }) + camH
        val f = { la: Double, lo: Double -> t.elevationMslM(la, lo) }
        skyline = com.fieldsurvey.core.Skyline.compute(f, here.lat, here.lon, eye)
        val markerPlaces = c.markers.markers.value.map { m -> Triple(m.name, m.latitude, m.longitude) to (m.altitudeMslM ?: t.elevationMslM(m.latitude, m.longitude)) }
        val all = peaks + markerPlaces
        val heights = all.associate { it.first to it.second }
        labels = com.fieldsurvey.core.Skyline.labels(skyline, all.map { it.first }, { heights[it] }, here.lat, here.lon, eye)
        lat = here.lat; lon = here.lon; terrainV = c.datasets.terrainVersion.value; atMs = System.currentTimeMillis()
        sunAtMs = 0L
    }

    fun sunDay(here: NavPoint): com.fieldsurvey.core.SunDay {
        val now = System.currentTimeMillis()
        if (sun == null || now - sunAtMs > 5 * 60_000L) {
            sun = com.fieldsurvey.core.SunPath.day(now, java.time.ZoneId.systemDefault(), here.lat, here.lon, skyline)
            sunAtMs = now
        }
        return sun!!
    }
}

/** The search circle is recomputed only when the camera has moved a couple of metres, the marker changed, or every 5 s. */
private class RingCache {
    private var key: String? = null; private var lat = 0.0; private var lon = 0.0; private var atMs = 0L
    var ring: List<Pair<Double, Double>?> = emptyList(); private set
    fun fresh(here: NavPoint, m: com.fieldsurvey.core.Marker, camH: Double): Boolean =
        key == "${m.id} ${m.latitude} ${m.longitude} ${m.uncertaintyM} $camH" && System.currentTimeMillis() - atMs < 5_000 &&
            Geo.distanceBearing(lat, lon, here.lat, here.lon).first < 2.0
    fun compute(here: NavPoint, m: com.fieldsurvey.core.Marker, camH: Double, dem: com.fieldsurvey.core.ElevationModel?) {
        val radius = com.fieldsurvey.core.FindItAgain.searchRadius95M(m.uncertaintyM) ?: com.fieldsurvey.core.FindItAgain.DEFAULT_RING_M
        val dist = Geo.distanceBearing(here.lat, here.lon, m.latitude, m.longitude).first
        // with terrain tiles the eye and the ring sit on the terrain; without, the ground is taken as flat (GPS altitude is too rough up close)
        val camGround = dem?.elevationMslM(here.lat, here.lon)?.takeIf { it.isFinite() }
        val ground: ((Double, Double) -> Double?)? = if (camGround != null && dem != null) dem::elevationMslM else null
        ring = if (dist > 2_000) emptyList() else com.fieldsurvey.core.FindItAgain.ring(here.lat, here.lon, camGround?.plus(camH),
            m.latitude, m.longitude, radius, ground, if (camGround == null) null else m.altitudeMslM, camH)
        key = "${m.id} ${m.latitude} ${m.longitude} ${m.uncertaintyM} $camH"; lat = here.lat; lon = here.lon; atMs = System.currentTimeMillis()
    }
}

private fun flashToCameraX(f: FlashSetting) = when (f) {
    FlashSetting.OFF -> androidx.camera.core.ImageCapture.FLASH_MODE_OFF
    FlashSetting.AUTO -> androidx.camera.core.ImageCapture.FLASH_MODE_AUTO
    FlashSetting.ON -> androidx.camera.core.ImageCapture.FLASH_MODE_ON
}

private fun bindConfig(s: AppSettings) = CameraEngine.BindConfig(s.jpegQuality, s.fastShutter, s.resolutionByLens, flashToCameraX(s.flash))

@Composable
fun CameraScreen(
    c: AppContainer, cameraGranted: Boolean, locationGranted: Boolean, surfaceRotation: () -> Int,
    requestPermissions: () -> Unit, onGallery: () -> Unit, onSettings: () -> Unit, onMarkers: () -> Unit = {}, onTest: () -> Unit = {}, onTracks: () -> Unit = {}, onMap: () -> Unit = {},
) {
    val settings by c.settings.state.collectAsStateWithLifecycle()
    val st by c.engine.state.collectAsStateWithLifecycle()
    val freeze by c.engine.freezeFrame.collectAsStateWithLifecycle()
    val pro by c.engine.pro.collectAsStateWithLifecycle()
    val lenses by c.engine.lenses.collectAsStateWithLifecycle()
    val repo by c.repository.state.collectAsStateWithLifecycle()
    val ctx = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    // TextureView-based preview so the night-mode red filter can be blended over it.
    val previewView = remember { PreviewView(ctx).apply { implementationMode = PreviewView.ImplementationMode.COMPATIBLE } }
    val main = remember { Handler(Looper.getMainLooper()) }
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    // the HUD text and status chips may use at most this much of the screen height; anything longer scrolls inside its box
    val hudCap = (LocalConfiguration.current.screenHeightDp * (if (landscape) 0.45f else 0.4f)).dp

    var record by remember { mutableStateOf<CaptureRecord?>(null) }
    val shootNowRef = remember { arrayOfNulls<() -> Unit>(1) }      // plain holder: written during composition, so not state
    var display by remember { mutableStateOf(HudState.EMPTY) }
    var captureHud by remember { mutableStateOf(HudState.EMPTY) }
    var frozenLines by remember { mutableStateOf<List<String>?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    // engine notices (e.g. a lens this phone will not let apps lock) become a normal on-screen message
    LaunchedEffect(st.notice) { st.notice?.let { message = it; c.engine.clearNotice() } }
    var busy by remember { mutableStateOf(false) }
    var countdown by remember { mutableIntStateOf(0) }
    var shutterFlash by remember { mutableStateOf(false) }
    var showNote by remember { mutableStateOf(false) }
    var moreOpen by remember { mutableStateOf(false) }
    var calibrating by remember { mutableStateOf(false) }
    var calProposal by remember { mutableStateOf<CalibrateOutcome.Proposal?>(null) }
    var proOpen by remember { mutableStateOf(false) }
    var zoomSlider by remember { mutableStateOf(false) }
    var torch by remember { mutableStateOf(false) }
    var evIndex by remember { mutableIntStateOf(0) }
    var focusPoint by remember { mutableStateOf<Offset?>(null) }
    var focusTick by remember { mutableIntStateOf(0) }
    var title by remember { mutableStateOf(c.pipeline.pendingTitle ?: "") }
    var notes by remember { mutableStateOf(c.pipeline.pendingNotes ?: "") }
    var tagsOpen by remember { mutableStateOf(false) }
    var pendingTags by remember { mutableStateOf(c.pipeline.pendingTags) }
    var lastSaved by remember { mutableStateOf<CaptureRecord?>(null) }
    val markers by c.markers.markers.collectAsStateWithLifecycle()
    val activeMarker by c.markers.active.collectAsStateWithLifecycle()
    var pins by remember { mutableStateOf(listOf<ArPin>()) }
    val trackRec by com.fieldsurvey.app.track.TrackState.state.collectAsStateWithLifecycle()
    var skyBodies by remember { mutableStateOf(listOf<com.fieldsurvey.core.SkyBody>()) }
    var activeLens by remember { mutableStateOf<String?>(null) }
    // Repeat Photo (reference chosen in Gallery detail)
    val repeatRef by c.pipeline.repeatReference.collectAsStateWithLifecycle()
    var repeatOpacity by remember { mutableStateOf(0.5f) }
    var repeatShown by remember { mutableStateOf(true) }
    var repeatAppliedFor by remember { mutableStateOf<String?>(null) }
    var repeatLive by remember { mutableStateOf<com.fieldsurvey.core.RepeatSection?>(null) }
    var refPin by remember { mutableStateOf<ArPin?>(null) }
    var ring by remember { mutableStateOf(listOf<Pair<Double, Double>?>()) }
    var arLines by remember { mutableStateOf(listOf<ArLine>()) }
    var arMarks by remember { mutableStateOf(listOf<ArMark>()) }
    val skyCache = remember { SkyCache(c) }
    var refMissing by remember { mutableStateOf(false) }
    val refImage by produceState<Bitmap?>(null, repeatRef?.captureId) {
        val ref = repeatRef
        value = if (ref == null) null else withContext(Dispatchers.IO) {
            val f = c.storage.original(c.repository.baseOf(ref))
            val bmp = try { ImageLoading.loadUpright(f, ref.image.exifOrientation, 1600) } catch (e: Exception) { null }
            refMissing = bmp == null
            bmp
        }
    }
    var guideLine by remember { mutableStateOf<String?>(null) }
    // guided orbit
    var orbitMenu by remember { mutableStateOf(false) }
    var orbit by remember { mutableStateOf<com.fieldsurvey.core.OrbitTracker?>(null) }
    var orbitGroup by remember { mutableStateOf<String?>(null) }
    var orbitTick by remember { mutableIntStateOf(0) }
    val recentPose = remember { ArrayDeque<Pair<Double, Double>>() }
    var videoMode by remember { mutableStateOf(c.engine.videoMode) }
    var recordingVideo by remember { mutableStateOf(c.engine.isRecording) }
    val voice by c.voice.state.collectAsStateWithLifecycle()
    val micPermission = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) lastSaved?.let { r -> c.voice.start(r)?.let { message = "⚠ $it" } } else message = "Microphone permission is needed for voice notes"
    }
    fun toggleVoice() {
        if (voice.recordingFor != null) { scope.launch { message = withContext(Dispatchers.IO) { c.voice.stop() } }; return }
        val r = lastSaved ?: run { message = "Take a photo first: the voice note is attached to the last photo"; return }
        if (androidx.core.content.ContextCompat.checkSelfPermission(ctx, android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            micPermission.launch(android.Manifest.permission.RECORD_AUDIO); return
        }
        c.voice.start(r)?.let { message = "⚠ $it" }
    }

    DisposableEffect(settings.keepScreenOn) {
        view.keepScreenOn = settings.keepScreenOn
        onDispose { view.keepScreenOn = false }
    }
    DisposableEffect(Unit) { c.cameraVisible = true; onDispose { c.cameraVisible = false } }
    // night mode (colours and screen brightness) is applied app-wide by FieldSurveyTheme

    // Bind while visible and permitted; release when leaving for the gallery/settings.
    DisposableEffect(cameraGranted) {
        if (cameraGranted) {
            c.engine.start(owner, previewView, surfaceRotation(), c.rotationProvider().surfaceRotation, bindConfig(c.settings.current)) { message = "Camera: $it" }
        }
        onDispose { if (c.engine.isRecording) c.video.stop(); c.engine.unbind(); torch = false }
    }
    LaunchedEffect(settings.jpegQuality, settings.fastShutter, settings.resolutionByLens, settings.flash) { c.engine.applyConfig(bindConfig(settings)) }
    LaunchedEffect(st.bound) { if (st.bound) evIndex = c.engine.exposureIndex() }

    // ---- live HUD ------------------------------------------------------------------------------------------------------
    // Two loops. The POSE loop runs once per display frame and does only cheap work: read the orientation sensor, filter it
    // (see HudTracking), and re-project the AR pins. The SLOW loop (10 Hz) does everything heavier: the live record behind the
    // text, Sun/Moon, guidance, Repeat Photo comparison, orbit and the optional extra lines. Saved photos never use either loop:
    // they use the orientation sample matched to the exposure time.
    val pinHolder = remember { PinHolder() }
    val ringCache = remember { RingCache() }
    var steady by remember { mutableStateOf(false) }
    var extraLines by remember { mutableStateOf(listOf<com.fieldsurvey.core.LiveHudLine>()) }
    val hudFps = remember { doubleArrayOf(0.0) }
    val lastPhotoPoint by rememberUpdatedState(remember(repo.records.size) {
        repo.records.maxByOrNull { it.time.epochMs }?.let { r ->
            val la = r.location.latitude; val lo = r.location.longitude
            if (la != null && lo != null) com.fieldsurvey.core.ReturnPoint("last photo", la, lo) else null
        }
    })
    val poseFilter = remember(settings.hudTracking) { com.fieldsurvey.core.PoseFilter(settings.hudTracking) }

    fun reproject(d: HudState) {
        val fv = c.engine.fieldOfView(); val el = d.elevation; val rl = d.roll
        if (fv == null || el == null || rl == null) { pins = emptyList(); refPin = null; ring = emptyList(); arLines = emptyList(); arMarks = emptyList(); return }
        val land = ctx.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val (hF, vF) = com.fieldsurvey.core.ScreenMapping.screenFov(fv.first, fv.second, land)
        val tb = d.trueBearing
        pins = if (tb == null) emptyList() else pinHolder.pins.mapNotNull { t ->
            com.fieldsurvey.core.ViewGeometry.project(tb, el, rl, hF, vF, t.bearingDeg, t.elevationDeg)?.let { (u, v) -> ArPin(t.label, u, v, t.noHeight, t.active) }
        }
        ring = if (tb == null) emptyList() else pinHolder.ring.map { p -> p?.let { com.fieldsurvey.core.ViewGeometry.project(tb, el, rl, hF, vF, it.first, it.second) } }
        arLines = if (tb == null) emptyList() else pinHolder.lines.map { (k, pts) -> ArLine(k, pts.map { p -> p?.let { com.fieldsurvey.core.ViewGeometry.project(tb, el, rl, hF, vF, it.first, it.second) } }) }
        arMarks = if (tb == null) emptyList() else pinHolder.marks.mapNotNull { (t, d, k) -> com.fieldsurvey.core.ViewGeometry.project(tb, el, rl, hF, vF, d.first, d.second)?.let { (u, v) -> ArMark(t, u, v, k) } }
        refPin = pinHolder.ref?.let { r ->
            val useT = r.trueDeg != null && tb != null
            val rb = if (useT) r.trueDeg else r.magDeg
            val cb = if (useT) tb else d.magneticBearing
            if (rb == null || cb == null) null else com.fieldsurvey.core.ViewGeometry.project(cb, el, rl, hF, vF, rb, r.elevationDeg)?.let { (u, v) -> ArPin("reference centre", u, v, false, true) }
        }
    }

    fun moved(a: HudState, b: HudState): Boolean {
        fun d(x: Double?, y: Double?, wrap: Boolean): Boolean {
            if (x == null || y == null) return x != y
            var diff = x - y; if (wrap) { diff %= 360.0; if (diff > 180) diff -= 360; if (diff < -180) diff += 360 }
            return kotlin.math.abs(diff) >= 0.01
        }
        return d(a.magneticBearing, b.magneticBearing, true) || d(a.elevation, b.elevation, false) || d(a.roll, b.roll, true) || a.bearingStatus != b.bearingStatus
    }

    LaunchedEffect(poseFilter) {
        var lastFrameNs = 0L; var lastShownNs = 0L
        while (true) {
            // Instrumented UI tests set UiTestHooks.calmPoseLoop: a loop that waits on every display frame keeps Compose permanently
            // 'busy' and no test could ever go idle, so under test the loop ticks at 20 Hz instead. Real use is always per frame.
            val frameNs = if (UiTestHooks.calmPoseLoop) { delay(50); System.nanoTime() } else withFrameNanos { it }
            val raw = HudModel.compute(c, ScreenRotation.fromSurfaceRotation(surfaceRotation()))
            val p = poseFilter.update(frameNs, raw.magneticBearing, raw.elevation, raw.roll)
            val d = if (p == null || settings.hudTracking == com.fieldsurvey.core.HudTracking.FAST) raw
                else raw.copy(magneticBearing = p.bearingDeg, trueBearing = com.fieldsurvey.core.Declination.trueBearing(p.bearingDeg, raw.declination), elevation = p.elevationDeg, roll = p.rollDeg)
            // only redraw when something moved (or a quarter second has passed, to refresh age/accuracy flags): a still phone costs nothing
            if (moved(display, d) || frameNs - lastShownNs > 250_000_000L) { display = d; lastShownNs = frameNs; reproject(d) }
            if (lastFrameNs != 0L) { val dt = (frameNs - lastFrameNs) / 1e9; if (dt > 0 && dt < 0.5) hudFps[0] = if (hudFps[0] == 0.0) 1.0 / dt else hudFps[0] * 0.95 + 0.05 / dt }
            lastFrameNs = frameNs
        }
    }

    // On while the camera is open so every photo records its magnetic environment, whether or not the HUD line is shown.
    LaunchedEffect(Unit) { c.orientation.setMagnetometerWanted(true) }
    DisposableEffect(Unit) { onDispose { c.orientation.setMagnetometerWanted(false) } }

    LaunchedEffect(Unit) {
        while (true) {
            val sNow = c.settings.current
            val precise = sNow.hudTracking == com.fieldsurvey.core.HudTracking.PRECISE
            // Precise: the text shows the mean of the last half second, and 'steady' says the phone has barely moved in that time
            val mean = if (precise) c.orientation.meanSample(500) else null
            steady = precise && (c.orientation.spreadDeg(500)?.let { it < 0.25 } == true)
            record = HudModel.liveRecord(c, c.rotationProvider(), mean)
            captureHud = HudModel.compute(c, c.rotationProvider())
            // AR pins + guidance (markers are in TRUE bearings)
            val here = currentPoint(c)
            val tb = display.trueBearing; val el = display.elevation; val rl = display.roll
            // Demo layers: Sun/Moon/planets are CALCULATED from the clock and GPS fix (never measured); only those above the horizon are drawn
            val sky = if (here != null && (sNow.layerSun || sNow.layerMoon || sNow.layerPlanets))
                com.fieldsurvey.core.Celestial.positions(System.currentTimeMillis(), here.lat, here.lon, includePlanets = sNow.layerPlanets)
                    .filter { b -> when (b.kind) { com.fieldsurvey.core.SkyBody.Kind.SUN -> sNow.layerSun; com.fieldsurvey.core.SkyBody.Kind.MOON -> sNow.layerMoon; else -> sNow.layerPlanets } && b.elevationDeg > -1.0 }
            else emptyList()
            skyBodies = sky
            activeLens = c.engine.activeLensLabel()
            // pins are stored as world directions here and projected every frame by the pose loop, so they track as fast as the horizon does
            val skyTargets = sky.map { b -> PinTarget("${b.name} (calc) ${Math.round(b.elevationDeg)}°", b.azimuthDeg, b.elevationDeg, false, false) }
            val markerTargets = if (here == null || !sNow.arMarkers) emptyList() else c.markers.markers.value.mapNotNull { m ->
                val la = com.fieldsurvey.core.MarkerMath.lookAngle(here.lat, here.lon, here.altMsl, m.latitude, m.longitude, m.altitudeMslM)
                if (!sNow.rangeLimits.isVisible(m, la.distanceM, m.id == c.markers.active.value)) return@mapNotNull null
                PinTarget("${m.name} ${distLabel(la.distanceM)}", la.bearingDeg, la.elevationDeg ?: 0.0, la.elevationDeg == null, m.id == c.markers.active.value)
            }
            pinHolder.pins = skyTargets + markerTargets
            val guided = c.markers.active.value?.let { id -> c.markers.markers.value.firstOrNull { it.id == id } }
            pinHolder.ring = if (here == null || guided == null || !sNow.arMarkers) emptyList() else {
                if (!ringCache.fresh(here, guided, sNow.cameraHeightM)) {
                    withContext(Dispatchers.IO) { ringCache.compute(here, guided, sNow.cameraHeightM, runCatching { c.targets.srtm()?.first }.getOrNull()) }
                }
                ringCache.ring
            }
            // Repeat Photo: live differences from the reference (capture-rotation pose, like the saved roll) and where its centre is
            val ref = c.pipeline.repeatReference.value
            repeatLive = ref?.let { rf -> record?.let { com.fieldsurvey.core.RepeatPhoto.compare(rf, it) } }
            pinHolder.ref = if (ref == null || ref.orientation.elevationCorrectedDeg == null) null
                else RefTarget(ref.orientation.trueBearingCorrectedDeg, ref.orientation.magneticBearingCorrectedDeg, ref.orientation.elevationCorrectedDeg!!)
            // skyline and Sun path (CALCULATED), kept as world directions like the pins
            if (here != null && (sNow.layerSkyline || sNow.layerSunPath)) {
                // a few seconds of terrain reads: done on the side, so the HUD keeps updating meanwhile
                if (sNow.layerSkyline && skyCache.needsSkyline(here) && skyCache.busy.compareAndSet(false, true)) launch(Dispatchers.IO) {
                    try { skyCache.computeSkyline(here, sNow.cameraHeightM) } catch (e: Exception) { com.fieldsurvey.app.data.DiagnosticLog.add("Skyline failed: ${e.message}") } finally { skyCache.busy.set(false) }
                }
                val lines = ArrayList<Pair<ArLineKind, List<Pair<Double, Double>?>>>(); val marks = ArrayList<Triple<String, Pair<Double, Double>, ArLineKind>>()
                val hhmm = java.time.format.DateTimeFormatter.ofPattern(if (android.text.format.DateFormat.is24HourFormat(ctx)) "HH:mm" else "h:mm a")
                fun clock(ms: Long) = java.time.Instant.ofEpochMilli(ms).atZone(java.time.ZoneId.systemDefault()).format(hhmm)
                if (sNow.layerSkyline && skyCache.skyline.isNotEmpty()) {
                    val sk = skyCache.skyline
                    lines += ArLineKind.SKYLINE to (sk + sk.take(1)).map { p -> p?.let { it.azimuthDeg to it.elevationDeg } }
                    skyCache.labels.forEach { l -> marks += Triple("${l.name} ${distLabel(l.distanceM)}", l.azimuthDeg to l.elevationDeg, ArLineKind.SKYLINE) }
                }
                if (sNow.layerSunPath) {
                    val day = skyCache.sunDay(here)
                    lines += ArLineKind.SUN_PATH to day.path.map { it.azimuthDeg to it.elevationDeg }
                    day.hours.forEach { h -> marks += Triple(clock(h.epochMs), h.azimuthDeg to h.elevationDeg, ArLineKind.SUN_PATH) }
                    fun sunAt(ms: Long) = com.fieldsurvey.core.Celestial.positions(ms, here.lat, here.lon, includePlanets = false).first { it.kind == com.fieldsurvey.core.SkyBody.Kind.SUN }
                    day.behindRidgeMs?.let { t -> val s = sunAt(t); marks += Triple("Sun behind ridge ${clock(t)}" + (day.setMs?.let { " (level sunset ${clock(it)})" } ?: ""), s.azimuthDeg to s.elevationDeg, ArLineKind.SUN_PATH) }
                    day.overRidgeMs?.let { t -> val s = sunAt(t); marks += Triple("Sun over ridge ${clock(t)}", s.azimuthDeg to s.elevationDeg, ArLineKind.SUN_PATH) }
                }
                pinHolder.lines = lines; pinHolder.marks = marks
            } else { pinHolder.lines = emptyList(); pinHolder.marks = emptyList() }
            reproject(display)
            guideLine = guided?.let { m ->
                if (here == null) "→ ${m.name}: waiting for GPS"
                else com.fieldsurvey.core.FindItAgain.guideLine(m.name,
                    com.fieldsurvey.core.FindItAgain.guidance(here.lat, here.lon, here.altMsl, c.location.latest?.horizontalAccuracyM, tb, m), ::distLabel)
            }
            // optional extra HUD lines (all off by default)
            extraLines = if (sNow.liveHudItems.isEmpty()) emptyList() else {
                val fix = c.location.latest; val mo = c.location.motion
                val nowNs = android.os.SystemClock.elapsedRealtimeNanos()
                val target = c.markers.active.value?.let { id -> c.markers.markers.value.firstOrNull { it.id == id } }
                    ?.let { m -> com.fieldsurvey.core.ReturnPoint(m.name, m.latitude, m.longitude) } ?: lastPhotoPoint
                val now = System.currentTimeMillis()
                com.fieldsurvey.core.LiveHud.lines(sNow.liveHudItems, com.fieldsurvey.core.LiveHudInputs(
                    nowMs = now, utcOffsetMinutes = java.util.TimeZone.getDefault().getOffset(now) / 60_000,
                    latitude = fix?.latitude, longitude = fix?.longitude,
                    accuracyM = fix?.horizontalAccuracyM, fixAgeMs = fix?.let { (nowNs - it.fixElapsedRealtimeNs) / 1_000_000L },
                    satsUsed = c.location.satsUsed, satsVisible = c.location.satsVisible,
                    speedMps = mo?.takeIf { nowNs - it.elapsedRealtimeNs < 5_000_000_000L }?.speedMps, courseDeg = mo?.takeIf { nowNs - it.elapsedRealtimeNs < 5_000_000_000L }?.courseDeg,
                    magneticFieldUt = c.orientation.magneticFieldUt(),
                    trueBearingDeg = tb, elevationDeg = el, rollDeg = rl, returnPoint = target,
                    hudFps = hudFps[0].takeIf { it > 0 }, sensorHz = c.orientation.recentRateHz(), sensorAgeMs = captureHud.orientationAgeMs,
                    units = sNow.unitSystem, coordMode = sNow.coordinateMode))
            }
            // guided orbit: auto-shoot at each stop once the phone is steady
            val ob = captureHud.magneticBearing; val oe = captureHud.elevation
            if (ob != null && oe != null) { recentPose.addLast(ob to oe); while (recentPose.size > 5) recentPose.removeFirst() }
            val tr = orbit
            if (tr != null && ob != null && !busy && countdown == 0) {
                // the tracker advances only when the photo is actually SAVED (see shootNow); a failed shot is retried at the same stop
                if (tr.ready(ob) && com.fieldsurvey.core.Steady.isSteady(recentPose.toList())) {
                    c.pipeline.pendingGroup = orbitGroup!! to (tr.nextStop() ?: 0.0)
                    shootNowRef[0]?.invoke()
                }
                orbitTick++
            }
            delay(100)
        }
    }
    fun restoreReferenceView(ref: CaptureRecord) {
        val z = com.fieldsurvey.core.RepeatPhoto.targetZoom(ref, c.engine.mainEquivalentFocalMm)
        if (z == null) { message = "The reference has no saved zoom: match the framing by eye"; return }
        val got = c.engine.restoreView(ref.camera.cameraId, z)
        message = when {
            got == null -> "Camera not ready (or recording): lens and zoom not changed"
            kotlin.math.abs(got - z) > 0.05 -> String.format(Locale.ROOT, "The reference zoom %.1f× is outside this camera's range: set to %.1f×", z, got)
            else -> String.format(Locale.ROOT, "Lens and zoom restored from the reference: %.1f× (%.0f mm equiv.)", z, ref.camera.equivalentFocalMm ?: 0.0)
        }
    }
    LaunchedEffect(repeatRef?.captureId, st.bound) {
        val ref = repeatRef
        if (ref == null) { repeatAppliedFor = null; refPin = null; repeatLive = null; return@LaunchedEffect }
        if (st.bound && repeatAppliedFor != ref.captureId) { repeatAppliedFor = ref.captureId; repeatShown = true; restoreReferenceView(ref) }
    }
    LaunchedEffect(message) { if (message != null) { delay(6000); message = null } }
    // Live crosshair estimate: only when the user switched it on; computed off the main thread twice a second.
    var liveTarget by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(settings.targetEstimation, settings.liveTargetEstimate, settings.targetMethod) {
        liveTarget = null
        if (!settings.targetEstimation || !settings.liveTargetEstimate) return@LaunchedEffect
        while (true) {
            val r = record
            liveTarget = if (r == null) null else withContext(Dispatchers.Default) {
                when (val t = c.targets.estimate(r, settings.targetMethod, settings.cameraHeightM, settings.knownTargetElevationM)) {
                    is com.fieldsurvey.core.TargetResult.Ok -> "Target≈ ${com.fieldsurvey.core.CoordFormat.decimal(t.estimate.latitude, t.estimate.longitude, 5)} ±${Math.round(t.estimate.uncertaintyM)} m (${Math.round(t.estimate.horizontalRangeM)} m)"
                    is com.fieldsurvey.core.TargetResult.NotApplicable -> "Target: ${t.reason}"
                }
            }
            delay(500)
        }
    }
    LaunchedEffect(focusTick) { if (focusTick > 0 && !st.focusLocked) { delay(1500); focusPoint = null } }

    fun shootNow() {
        if (busy || !st.bound) return
        busy = true; shutterFlash = true
        main.postDelayed({ shutterFlash = false }, 120)
        c.pipeline.pendingTitle = title.ifBlank { null }; c.pipeline.pendingNotes = notes.ifBlank { null }
        c.recorder.event("shutter")   // lines the sensor log up with photos (no-op unless recording)
        c.pipeline.capture(
            onDone = { outcome ->
                main.post {
                    busy = false
                    if (outcome is CaptureOutcome.Saved) {
                        lastSaved = outcome.record
                        val tr = orbit
                        if (tr != null && outcome.record.user.group != null && outcome.record.user.group == orbitGroup) {
                            tr.captured(); orbitTick++
                            if (tr.done) { orbit = null; main.postDelayed({ message = "Orbit complete: ${tr.capturedCount} photos in group ${outcome.record.user.group!!.take(8)}" }, 50) }
                        }
                    }
                    message = when (outcome) {
                        is CaptureOutcome.Saved -> "Saved ${outcome.record.originalFilename}" +
                            (outcome.record.repeat?.let { " (repeat of ${it.referenceFilename})" } ?: "") +
                            (if (outcome.warnings.isNotEmpty()) "\n⚠ " + outcome.warnings.joinToString("\n⚠ ") else "")
                        is CaptureOutcome.Failed -> "⚠ ${outcome.message}"
                    }
                }
            },
            onExtras = { w -> main.post { message = "⚠ " + w.joinToString("\n⚠ ") } },
        )
    }
    shootNowRef[0] = { shootNow() }
    fun shutter() {
        if (videoMode) {
            if (recordingVideo) { c.video.stop(); return }
            val audio = androidx.core.content.ContextCompat.checkSelfPermission(ctx, android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED
            val err = c.video.start(scope, audio) { msg -> main.post { recordingVideo = false; message = msg } }
            if (err != null) message = "⚠ $err" else { recordingVideo = true; if (!audio) message = "Recording without sound (allow the microphone via a voice note to add sound)" }
            return
        }
        if (busy || countdown > 0 || !st.bound) return
        val t = settings.timerSeconds
        if (t <= 0) { shootNow(); return }
        scope.launch {
            for (i in t downTo 1) { countdown = i; delay(1000) }
            countdown = 0
            shootNow()
        }
    }
    LaunchedEffect(Unit) { c.shutterRequests.collect { shutter() } }

    val thumb by produceState<Bitmap?>(null, repo.records.size) {
        val last = repo.records.maxByOrNull { it.time.epochMs }
        value = if (last == null) null else withContext(Dispatchers.IO) {
            try { ImageLoading.loadUpright(c.storage.original(c.repository.baseOf(last)), last.image.exifOrientation, 160) } catch (e: Exception) { null }
        }
    }

    // ---- derived HUD values ------------------------------------------------------------------------------------------
    val useTrue = settings.northReference == NorthReference.TRUE && display.trueBearing != null
    val tapeBearing = if (useTrue) display.trueBearing else display.magneticBearing
    val tapeSuffix = if (tapeBearing == null) "" else if (useTrue) "T" else "M"
    val tapeWarn = display.bearingStatus != BearingStatus.MEASURED || display.orientationStale
    // Precise tracking: the number is the half-second mean the HUD text uses; the tape graphics still move every frame
    val readoutBearing = if (settings.hudTracking == com.fieldsurvey.core.HudTracking.PRECISE)
        record?.orientation?.let { o -> if (useTrue) o.trueBearingCorrectedDeg else o.magneticBearingCorrectedDeg } ?: tapeBearing else tapeBearing
    val fov = c.engine.fieldOfView()
    val res = st.resolution?.size
    val imageAspect = when {
        res == null -> 3f / 4f
        landscape -> maxOf(res.width, res.height).toFloat() / minOf(res.width, res.height)
        else -> minOf(res.width, res.height).toFloat() / maxOf(res.width, res.height)
    }
    val aspectNow by androidx.compose.runtime.rememberUpdatedState(imageAspect)
    // ---- what the viewfinder shows (Settings › Viewfinder, or the eye button over the picture) ----
    val look = LocalSurveyLook.current
    val density = settings.hudDensity
    val vfClear = settings.viewfinderClear
    fun vf(p: com.fieldsurvey.core.ViewfinderPart) = com.fieldsurvey.core.Viewfinder.isShown(p, settings.viewfinderHidden, vfClear)
    val fontScale = androidx.compose.ui.platform.LocalDensity.current.fontScale
    val tapeShown = settings.showHeadingTape && vf(com.fieldsurvey.core.ViewfinderPart.COMPASS)
    val showInstruments = look != SurveyLook.Classic && density != HudDensity.MINIMAL && cameraGranted && settings.showHeadingTape && settings.showHud &&
        repeatRef == null && frozenLines == null && fontScale <= 1.35f && vf(com.fieldsurvey.core.ViewfinderPart.INSTRUMENTS) &&
        (landscape || androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp >= 700)
    val levelShown = com.fieldsurvey.core.LiveHudItem.LEVEL_READOUT in settings.liveHudItems && vf(com.fieldsurvey.core.ViewfinderPart.LEVEL)
    val stripShown = look != SurveyLook.Classic && settings.showHud && density != HudDensity.MINIMAL && vf(com.fieldsurvey.core.ViewfinderPart.POSITION)
    val chipShown = look != SurveyLook.Classic && settings.showHud && vf(com.fieldsurvey.core.ViewfinderPart.GPS_CHIP)
    val readoutsShown = vf(com.fieldsurvey.core.ViewfinderPart.READOUTS)
    // each value is shown once: a readout line goes when another visible part already shows it (the position strip takes the coordinates)
    val liveHudConfig = com.fieldsurvey.core.Viewfinder.liveConfig(settings.hudConfig, com.fieldsurvey.core.Viewfinder.covered(com.fieldsurvey.core.ViewfinderShown(
        titleBlock = look != SurveyLook.Classic && vf(com.fieldsurvey.core.ViewfinderPart.TITLE),
        bearing = (tapeShown && settings.showHud) || showInstruments,
        tiltRoll = (showInstruments && (look == SurveyLook.Engineering || (density == HudDensity.DETAILED && !landscape))) || levelShown,
        positionStrip = stripShown, gpsChip = chipShown,
        clock = com.fieldsurvey.core.LiveHudItem.CLOCK in settings.liveHudItems,
    )))
    val hudLines: List<Pair<String, Color>> = run {
        // while repeating a photo the HUD text is replaced by the directions for lining it up
        if (repeatRef != null) return@run repeatDirections(repeatLive, refMissing)
        val out = ArrayList<Pair<String, Color>>()
        val base = frozenLines ?: (if (settings.showHud && record != null) OverlayLayout.lines(record!!, liveHudConfig) else emptyList())
        base.forEach { l ->
            val warn = listOf("(stale)", "(est.)", "LAST KNOWN", "unavailable", "true unavailable").any { l.contains(it) }
            out += l to (if (warn) HudColors.Warn else HudColors.Text)
        }
        captureHud.accuracy?.takeIf { it.needsCalibration }?.let { out += "Compass ${it.label}: move phone in a figure-8" to HudColors.Warn }
        if (captureHud.accuracy == null) out += "Orientation sensor: no data" to HudColors.Warn
        if (record?.location?.latitude == null && settings.showHud) out += (if (locationGranted) "GPS: waiting for fix" else "Location permission off") to HudColors.Warn
        // the live target line is hidden while repeating a photo (the alignment panel needs the room); it comes back when Repeat ends
        if (repeatRef == null) liveTarget?.let { out += it to (if (it.startsWith("Target≈")) HudColors.Accent else HudColors.Warn) }
        guideLine?.let { out += it to HudColors.Accent }
        extraLines.forEach { out += it.text to (if (it.warn) HudColors.Warn else HudColors.Accent) }
        if (frozenLines != null) out += "HUD FROZEN (photos use live sensors)" to HudColors.Info
        out
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        if (cameraGranted) {
            AndroidView(
                factory = { previewView },
                modifier = Modifier.fillMaxSize()
                    .pointerInput(Unit) {
                        // taps in the black bars around the live image are ignored (no focus/AE/AF lock outside the picture)
                        fun inImage(o: Offset) = contentRect(size.width.toFloat(), size.height.toFloat(), aspectNow).contains(o)
                        detectTapGestures(
                            onTap = { o -> if (inImage(o)) { c.engine.focusAt(previewView, o.x, o.y, lock = false); focusPoint = o; focusTick++ } },
                            onLongPress = { o -> if (inImage(o)) { c.engine.focusAt(previewView, o.x, o.y, lock = true); focusPoint = o; focusTick++ } },
                        )
                    }
                    .pointerInput(Unit) {
                        detectTransformGestures { _, _, zoom, _ -> if (zoom != 1f) c.engine.setZoom(c.engine.state.value.zoom * zoom) }
                    },
            )
            freeze?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
            val ref = repeatRef; val refBmp = refImage
            if (ref != null && refBmp != null && repeatShown) {
                RepeatReferenceImage(refBmp, ref, imageAspect, fov?.let { com.fieldsurvey.core.ScreenMapping.screenFov(it.first, it.second, landscape) },
                    com.fieldsurvey.core.RepeatPhoto.quarterTurns(c.rotationProvider(), ScreenRotation.fromSurfaceRotation(surfaceRotation())), repeatOpacity,
                    points = ref.points.mapNotNull { p -> p.pixelU?.let { u -> p.pixelV?.let { v -> u to v } } } +
                        listOfNotNull(markers.firstOrNull { it.id == activeMarker }?.takeIf { it.photoId == ref.captureId }?.let { m -> m.pixelU?.let { u -> m.pixelV?.let { v -> u to v } } }))
            }
            PreviewGraphics(
                imageAspect = imageAspect, screenFov = fov?.let { com.fieldsurvey.core.ScreenMapping.screenFov(it.first, it.second, landscape) },
                elevation = display.elevation, roll = display.roll,
                showGrid = settings.showGrid, showHorizon = settings.showHorizon, reticle = settings.reticle, look = LocalSurveyLook.current,
                ladderRangeDeg = if (settings.wideElevationLadder) 90 else 20,
                focusPoint = focusPoint, focusLocked = st.focusLocked,
                pins = pins + listOfNotNull(refPin), ring = ring, night = settings.nightMode,
                lines = arLines, marks = arMarks,
            )
            val level = com.fieldsurvey.core.LiveHud.level(settings.liveHudItems, com.fieldsurvey.core.LiveHudInputs(
                0L, 0, null, null, null, null, null, null, null, null, null, display.trueBearing, display.elevation, display.roll, null, null, null, null,
                settings.unitSystem, settings.coordinateMode))
            if (level != null && levelShown) LevelReadoutBox(level, Modifier.align(Alignment.CenterStart).padding(start = 6.dp))
            if (shutterFlash) Box(Modifier.fillMaxSize().background(if (HudColors.night) Color(0x44FF2020) else Color(0x55FFFFFF)))
            if (countdown > 0) Text("$countdown", color = HudColors.Control, fontSize = 96.sp, fontWeight = FontWeight.Bold, modifier = Modifier.align(Alignment.Center))
        } else {
            Column(Modifier.align(Alignment.Center).padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("Camera permission is required to take survey photos.", color = HudColors.Control)
                Button(onClick = requestPermissions, modifier = Modifier.padding(top = 12.dp)) { Text("Grant permission") }
            }
        }

        // ---- Camping / Engineering chrome (Classic draws none of it) ----
        val strip = com.fieldsurvey.core.PositionStrip.of(record?.location, settings.coordinateMode, settings.unitSystem)
        val nextPhoto = remember(repo.records, settings.project) {
            com.fieldsurvey.core.PhotoNumbers.label(com.fieldsurvey.core.PhotoNumbers.next(repo.records, settings.project))
        }
        // Minimal, Clear view and hidden readouts keep the picture clear: warnings (and the guide arrow's directions) always stay.
        val shownHud = if (repeatRef == null && (density == HudDensity.MINIMAL || !readoutsShown)) hudLines.filter { it.second == HudColors.Warn || it.first == guideLine } else hudLines
        val steadyText = if (settings.hudTracking == com.fieldsurvey.core.HudTracking.PRECISE) (if (steady) " ● steady" else " ○ moving") else null
        val liveTilt = if (display.orientationStale) null else display.elevation
        val liveRoll = if (display.orientationStale) null else display.roll
        val top: @Composable () -> Unit = {
            Column {
                if (vf(com.fieldsurvey.core.ViewfinderPart.TITLE)) TitleBlock(settings.project, if (settings.showHud) nextPhoto else null, compact = landscape)
                Column(if (look == SurveyLook.Engineering) Modifier.background(look.panel) else Modifier) {
                    if (tapeShown) {
                        Box {
                            HeadingTape(tapeBearing, tapeSuffix, tapeWarn,
                                marks = (if (useTrue && settings.arMarkers) { val h = currentPoint(c); if (h == null) emptyList() else markers.mapNotNull { m -> Geo.distanceBearing(h.lat, h.lon, m.latitude, m.longitude).let { (d, b) -> if (settings.rangeLimits.isVisible(m, d, m.id == activeMarker)) Triple(m.name, b, m.id == activeMarker) else null } } } else emptyList()) + (if (useTrue) skyBodies.map { Triple(it.name, it.azimuthDeg, false) } else emptyList()))
                            // the new displays show the bearing in their own instrument; this box stays whenever that instrument is hidden
                            if (!showInstruments) Text(bearingReadout(readoutBearing, tapeSuffix) + (steadyText ?: ""),
                                color = if (tapeWarn) HudColors.Warn else if (steady) HudColors.Good else HudColors.Accent, fontFamily = FontFamily.Monospace,
                                fontSize = 13.sp, fontWeight = FontWeight.Bold,
                                modifier = Modifier.align(Alignment.TopCenter).padding(top = 1.dp).background(HudColors.PanelStrong, RoundedCornerShape(4.dp)).padding(horizontal = 6.dp))
                        }
                    }
                    if (showInstruments && look == SurveyLook.Engineering) {
                        SurveyInstruments(readoutBearing, useTrue, tapeWarn, liveTilt, liveRoll, density, steadyText, compact = landscape)
                    }
                }
                Row(Modifier.fillMaxWidth().heightIn(max = hudCap).padding(6.dp), verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.SpaceBetween) {
                    Column(Modifier.weight(1f, fill = false).widthIn(max = 420.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (showInstruments && look == SurveyLook.Camping) {
                            SurveyInstruments(readoutBearing, useTrue, tapeWarn, liveTilt, liveRoll, density, steadyText, compact = landscape)
                        }
                        if (shownHud.isNotEmpty()) HudTextPanel(shownHud, Modifier.fillMaxWidth())
                    }
                    Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (chipShown) GpsChip(strip)
                        if (vf(com.fieldsurvey.core.ViewfinderPart.STATUS)) StatusChips(st, pro, settings, onLens = { proOpen = !proOpen }, trackStatus = trackRec.status, onTracks = onTracks, guiding = activeMarker != null, onStopGuide = { c.markers.setActive(null) },
                            onShowPhoto = markers.firstOrNull { it.id == activeMarker }?.photoId?.let { pid -> c.repository.state.value.records.firstOrNull { it.captureId == pid } }
                                ?.takeIf { it.captureId != repeatRef?.captureId }?.let { rec -> { c.pipeline.repeatReference.value = rec } })
                    }
                }
            }
        }
        val stripUi: @Composable () -> Unit = {
            if (stripShown) {
                val extra = if (density == HudDensity.DETAILED) record?.location?.let { l ->
                    listOfNotNull(l.horizontalAccuracyM?.let { "±" + com.fieldsurvey.core.Units.formatLength(it, settings.unitSystem) + " H" },
                        l.verticalAccuracyM?.let { "±" + com.fieldsurvey.core.Units.formatLength(it, settings.unitSystem) + " V" }).joinToString(" · ").ifEmpty { null }
                } else null
                PositionStripBar(strip, extra, compact = landscape)
            }
        }
        val barBg = if (look == SurveyLook.Classic) Modifier else Modifier.background(look.panel)
        val messages: @Composable () -> Unit = {
            Column(Modifier.padding(horizontal = 8.dp)) {
                st.error?.let { Banner("Camera: $it", HudColors.Warn) }
                if (title.isNotBlank()) Banner("Title: $title", HudColors.Text)
                if (pendingTags.isNotEmpty()) Banner("Tags: " + pendingTags.joinToString(", "), HudColors.Text)
                if (recordingVideo) {
                    val s = (android.os.SystemClock.elapsedRealtime() - c.video.startedElapsedMs) / 1000
                    Banner("● REC ${s / 60}:${"%02d".format(s % 60)}  video + measurement track", HudColors.Warn)
                }
                voice.recordingFor?.let { b ->
                    val s = (android.os.SystemClock.elapsedRealtime() - voice.startedElapsedMs) / 1000
                    Banner("● Recording voice note for $b  ${s / 60}:${"%02d".format(s % 60)}  (tap Voice to stop)", HudColors.Warn)
                }
                if (settings.cameraSettingsDisplay && settings.cameraDisplayItems.isNotEmpty()) {
                    Banner("Camera  " + com.fieldsurvey.core.CameraSettingsText.line(settings.cameraDisplayItems, liveCameraSection(c), st.zoom), HudColors.Text)
                    repeatRef?.let { rf -> Banner("Ref     " + com.fieldsurvey.core.CameraSettingsText.line(settings.cameraDisplayItems, rf.camera,
                        com.fieldsurvey.core.RepeatPhoto.targetZoom(rf, c.engine.mainEquivalentFocalMm)), HudColors.Accent) }
                }
                repeatRef?.let { rf ->
                    RepeatPanel(rf, imageMissing = refMissing,
                        opacity = repeatOpacity, shown = repeatShown, onOpacity = { repeatOpacity = it }, onToggleShown = { repeatShown = !repeatShown },
                        onRestoreZoom = { restoreReferenceView(rf) },
                        onGuideToSpot = com.fieldsurvey.core.PhotoPin.from(rf)?.let { spec ->
                            {
                                val r = c.markers.pinPhotoSpot(spec)
                                c.markers.setActive(r.marker.id)
                                message = "Guiding to where the reference was taken (${r.marker.name}): follow the HUD arrow"
                            }
                        },
                        onExit = {
                            // leaving Repeat Photo also ends a "guide to spot" it started, so the HUD arrow does not linger
                            com.fieldsurvey.core.PhotoPin.from(rf)?.let { spec ->
                                c.markers.markers.value.firstOrNull { it.source == spec.source }?.let { m -> if (c.markers.active.value == m.id) c.markers.setActive(null) }
                            }
                            c.pipeline.repeatReference.value = null; message = "Repeat Photo off"
                        })
                }
                message?.let { Banner(it, HudColors.Text) }
                orbit?.let { tr ->
                    orbitTick.let { }
                    val next = tr.nextStop()
                    val todo = next?.let { it - tr.angleDeg }
                    Banner("ORBIT ${tr.capturedCount}/${tr.plan.stops.size}  now ${String.format(Locale.ROOT, "%+.0f", tr.angleDeg)}°" +
                        (todo?.let { if (kotlin.math.abs(it) <= 1.5) "  — hold still…" else "  — walk ${if (it > 0) "LEFT" else "RIGHT"} around the target ${String.format(Locale.ROOT, "%.0f", kotlin.math.abs(it))}° (keep it in the crosshair)" } ?: ""),
                        HudColors.Accent)
                }
                if (orbitMenu) Row(Modifier.horizontalScroll(rememberScrollState())) {
                    listOf(com.fieldsurvey.core.OrbitPlan.THREE_ANGLE, com.fieldsurvey.core.OrbitPlan.orbit(90.0, 15.0), com.fieldsurvey.core.OrbitPlan.orbit(180.0, 15.0), com.fieldsurvey.core.OrbitPlan.orbit(360.0, 15.0)).forEach { plan ->
                        Chip(plan.name) {
                            val b = captureHud.magneticBearing
                            if (b == null) message = "No compass bearing: cannot lock a target" else {
                                orbit = com.fieldsurvey.core.OrbitTracker(plan, b); orbitGroup = java.util.UUID.randomUUID().toString(); orbitMenu = false
                                message = "Target locked. Keep it in the crosshair; photos are taken automatically at each stop."
                            }
                        }
                    }
                    Chip("Cancel") { orbitMenu = false }
                }
            }
        }
        val pro_: @Composable () -> Unit = { if (proOpen) ProPanel(c, c.engine.current, lenses, pro, evIndex, onEv = { evIndex = it; c.engine.setExposureIndex(it) }, onClose = { proOpen = false }) }
        val zoomBar: @Composable () -> Unit = { ZoomBar(st, zoomSlider, if (settings.showActiveLens) activeLens else null, onToggleSlider = { zoomSlider = !zoomSlider }, onLens = { c.engine.selectLens(it) }) { c.engine.setZoom(it) } }
        val zoom: @Composable () -> Unit = {
            Box(Modifier.fillMaxWidth()) {
                if (vf(com.fieldsurvey.core.ViewfinderPart.ZOOM)) zoomBar() else Spacer(Modifier.height(48.dp))
                // landscape keeps it in the shutter column instead, where a long stack can't scroll it out of view
                if (!landscape) ViewfinderControl(settings, onChange = { f -> c.settings.update(f) }, modifier = Modifier.align(Alignment.BottomEnd).padding(end = 6.dp))
            }
        }
        val toggles: @Composable (Boolean) -> Unit = { vertical ->
            if (tagsOpen) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp)) {
                settings.quickTags.forEach { t ->
                    Chip(t, active = t in pendingTags) {
                        pendingTags = if (t in pendingTags) pendingTags - t else pendingTags + t
                        c.pipeline.pendingTags = pendingTags
                    }
                }
                Chip("Clear") { pendingTags = emptyList(); c.pipeline.pendingTags = emptyList() }
            }
            QuickToggles(vertical, settings, torch, c.engine.hasFlash, frozenLines != null, proOpen,
                tagsActive = pendingTags.isNotEmpty() || tagsOpen, voiceActive = voice.recordingFor != null,
                onTags = { tagsOpen = !tagsOpen }, onVoice = { toggleVoice() },
                orbitActive = orbit != null || orbitMenu, onOrbit = { if (videoMode) message = "Orbit needs photo mode: switch Video off" else if (orbit != null) { message = "Orbit stopped after ${orbit!!.capturedCount} photos"; orbit = null; c.pipeline.pendingGroup = null } else orbitMenu = !orbitMenu },
                onPins = onMarkers, onNight = { c.settings.update { s -> s.copy(nightMode = !s.nightMode) } },
                videoMode = videoMode, onVideo = {
                    if (orbit != null) message = "Stop the orbit first"
                    else if (!recordingVideo) { videoMode = !videoMode; c.engine.setVideoMode(videoMode) }
                },
                onFlash = { c.settings.update { s -> s.copy(flash = FlashSetting.values()[(s.flash.ordinal + 1) % FlashSetting.values().size]) } },
                onTimer = { c.settings.update { s -> s.copy(timerSeconds = when (s.timerSeconds) { 0 -> 3; 3 -> 10; else -> 0 }) } },
                onGrid = { c.settings.update { s -> s.copy(showGrid = !s.showGrid) } },
                onTorch = { torch = !torch; c.engine.setTorch(torch) },
                onFreeze = { frozenLines = if (frozenLines != null) null else hudLines.map { it.first } },
                onPro = { proOpen = !proOpen },
                onNote = { showNote = true },
                moreOpen = moreOpen, onMore = { moreOpen = !moreOpen },
                markerActive = activeMarker != null, calibrating = calibrating,
                onCalibrate = {
                    if (!calibrating) scope.launch {
                        calibrating = true; message = "Hold the crosshair on the REAL landmark (not its pin) and keep still…"
                        val out = sampleLandmark(c, ScreenRotation.fromSurfaceRotation(surfaceRotation()))
                        calibrating = false
                        when (out) {
                            is CalibrateOutcome.Proposal -> { message = null; calProposal = out }
                            is CalibrateOutcome.Failed -> message = "Calibrate: ${out.reason}"
                        }
                    }
                },
                onTest = onTest, onTracks = onTracks, onMap = onMap,
                density = density, onDensity = { d -> c.settings.update { it.copy(hudDensity = d) } },
            )
        }
        val shutterButton: @Composable () -> Unit = { ShutterButton(enabled = st.bound && !busy && countdown == 0 && !st.transitioning, busy = busy, video = videoMode, recording = recordingVideo, onClick = { shutter() }) }
        val galleryButton: @Composable () -> Unit = { GalleryButton(thumb, onGallery) }
        val settingsButton: @Composable () -> Unit = { RoundIconButton(onSettings) { GearIcon(HudColors.Control) } }

        if (!landscape) {
            Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                top()
                ControlStack(Modifier.weight(1f)) {
                    messages()
                    pro_()
                    zoom()
                    stripUi()
                    if (vf(com.fieldsurvey.core.ViewfinderPart.TOOLS)) LookBottomBar { toggles(false) }
                }
                Row(Modifier.fillMaxWidth().then(barBg).padding(horizontal = 24.dp, vertical = 10.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    galleryButton(); shutterButton(); settingsButton()
                }
            }
        } else {
            Row(Modifier.fillMaxSize().safeDrawingPadding()) {
                Column(Modifier.weight(1f).fillMaxHeight()) {
                    top()
                    ControlStack(Modifier.weight(1f)) {
                        messages()
                        Box(Modifier.widthIn(max = 560.dp)) { pro_() }
                        zoom()
                        stripUi()
                        if (vf(com.fieldsurvey.core.ViewfinderPart.TOOLS)) LookBottomBar { toggles(false) }
                    }
                }
                Column(Modifier.width(96.dp).fillMaxHeight().then(barBg).padding(vertical = 10.dp), horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.SpaceBetween) {
                    settingsButton()
                    ViewfinderControl(settings, onChange = { f -> c.settings.update(f) }, stacked = true)
                    shutterButton()
                    galleryButton()
                }
            }
        }
    }


    calProposal?.let { cp ->
        AlertDialog(
            onDismissRequest = { calProposal = null },
            title = { Text("Calibrate on ${cp.markerName}") },
            text = {
                val log by c.landmarkChecks.checks.collectAsStateWithLifecycle()
                val here = com.fieldsurvey.core.DeviceInfo(android.os.Build.MANUFACTURER, android.os.Build.MODEL, android.os.Build.VERSION.SDK_INT)
                Text(describeProposal(cp.proposal, com.fieldsurvey.core.LandmarkChecks.summary(com.fieldsurvey.core.LandmarkChecks.forDevice(log, here)).text), fontSize = 13.sp)
            },
            confirmButton = {
                TextButton({
                    c.settings.update { it.copy(calibration = it.calibration.copy(headingDeg = cp.proposal.headingOffsetDeg)) }
                    c.landmarkChecks.markApplied(cp.checkId, c.settings.current.calibrationEpochId)
                    c.recorder.event("heading offset applied ${cp.proposal.headingOffsetDeg} on ${cp.markerName}")
                    message = "Heading offset set to ${String.format(Locale.ROOT, "%+.1f", cp.proposal.headingOffsetDeg)}° for new captures"
                    calProposal = null
                }) { Text("Apply offset") }
            },
            dismissButton = { TextButton({ calProposal = null }) { Text("Cancel") } },
        )
    }
    if (showNote) {
        AlertDialog(
            onDismissRequest = { showNote = false },
            title = { Text("Title and notes for next photos") },
            text = {
                Column {
                    OutlinedTextField(title, { title = it }, label = { Text("Title") }, singleLine = true)
                    OutlinedTextField(notes, { notes = it }, label = { Text("Notes") }, modifier = Modifier.padding(top = 8.dp))
                    Text("Stays set until you change it. Project name is in Settings.", fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
                }
            },
            confirmButton = { TextButton({ c.pipeline.pendingTitle = title.ifBlank { null }; c.pipeline.pendingNotes = notes.ifBlank { null }; showNote = false }) { Text("OK") } },
            dismissButton = { TextButton({ title = ""; notes = ""; c.pipeline.pendingTitle = null; c.pipeline.pendingNotes = null; showNote = false }) { Text("Clear") } },
        )
    }
}

/** The camera's settings right now, in the record's shape so the display line can show live and reference values alike. */
private fun liveCameraSection(c: AppContainer): com.fieldsurvey.core.CameraSection {
    val fs = c.engine.frameSettings(); val lr = c.engine.lastResult
    return com.fieldsurvey.core.CameraSection(null, null, null, null, null, null, lr?.exposureTimeNs?.let { it / 1e9 }, lr?.iso, null,
        lensLabel = fs.lensLabel, equivalentFocalMm = fs.equivalentFocalMm, exposureMode = fs.exposureMode, focusMode = fs.focusMode,
        focusDistanceDiopters = fs.focusDistanceDiopters ?: lr?.focusDistanceDiopters?.toDouble(), whiteBalance = fs.whiteBalance)
}

// ---------------------------------------------------------------------------------------------------------------------
/** Large pitch and roll numbers for setting the phone up level; green when both are within half a degree. */
@Composable
private fun LevelReadoutBox(l: com.fieldsurvey.core.LevelReadout, modifier: Modifier = Modifier) {
    val col = if (l.level) HudColors.Good else HudColors.Text
    Column(modifier.background(HudColors.Panel, RoundedCornerShape(8.dp)).padding(horizontal = 10.dp, vertical = 6.dp)) {
        Text("PITCH ${l.pitch}", color = col, fontSize = 20.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
        Text("ROLL  ${l.roll}", color = col, fontSize = 20.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
        if (l.level) Text("LEVEL", color = HudColors.Good, fontSize = 12.sp, fontWeight = FontWeight.Bold)
    }
}

/**
 * The panels between the HUD and the shutter (messages, PRO, zoom, chip rows). They sit at the bottom of the space they are given and
 * scroll when too many are open at once. The shutter row is laid out outside this weighted area, so it can never be squeezed off screen.
 * reverseScrolling: an overflowing stack opens scrolled to the bottom, so the zoom and chip rows next to the shutter stay in view.
 */
@Composable
private fun ControlStack(modifier: Modifier, content: @Composable ColumnScope.() -> Unit) {
    Box(modifier.fillMaxWidth(), contentAlignment = Alignment.BottomCenter) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState(), reverseScrolling = true), content = content)
    }
}

/**
 * The text readouts. Tap to fold them to one line (warnings always stay) and tap again to open; the choice is remembered.
 */
@Composable
private fun HudTextPanel(lines: List<Pair<String, Color>>, modifier: Modifier = Modifier) {
    val look = LocalSurveyLook.current
    var folded by rememberUiFlag("readouts_folded", false)
    val info = lines.filter { it.second != HudColors.Warn }
    val canFold = info.size > 1
    val first = info.firstOrNull()
    val shown = if (folded && canFold) lines.filter { it.second == HudColors.Warn || it === first } else lines
    Column(modifier.background(if (look == SurveyLook.Classic) HudColors.Panel else look.panel, RoundedCornerShape(look.corners.dp))
        .then(if (canFold) Modifier.clickable(role = Role.Button, onClickLabel = if (folded) "Show all readouts" else "Fold readouts") { folded = !folded } else Modifier)
        .testTag("hud_readouts").verticalScroll(rememberScrollState()).padding(horizontal = 8.dp, vertical = 5.dp)) {
        shown.forEachIndexed { i, (t, col) ->
            if (i == 0 && canFold) Row(verticalAlignment = Alignment.CenterVertically) {
                Text(t, color = col, fontSize = 12.sp, lineHeight = 15.sp, fontFamily = FontFamily.Monospace, softWrap = true, modifier = Modifier.weight(1f, fill = false))
                Text(if (folded) "  ▾ +${lines.size - shown.size}" else "  ▴", color = HudColors.Accent, fontSize = 12.sp, fontFamily = FontFamily.Monospace, maxLines = 1)
            } else Text(t, color = col, fontSize = 12.sp, lineHeight = 15.sp, fontFamily = FontFamily.Monospace, softWrap = true)
        }
    }
}

@Composable
private fun Banner(text: String, color: Color) {
    Text(text, color = color, fontSize = 13.sp, modifier = Modifier.padding(vertical = 3.dp).background(HudColors.PanelStrong, RoundedCornerShape(6.dp)).padding(8.dp))
}

@Composable
private fun Chip(text: String, active: Boolean = false, warn: Boolean = false, onClick: (() -> Unit)? = null) {
    val fg = when { warn -> HudColors.Warn; active -> Color.Black; else -> HudColors.Control }
    val bg = when { active -> HudColors.Accent; else -> HudColors.Panel }
    // a tappable chip keeps its slim pill but gets a 48dp touch area (Android's minimum); status-only chips stay compact
    Text(text, color = fg, fontSize = 12.sp, fontWeight = FontWeight.Medium,
        modifier = Modifier.then(if (onClick != null) Modifier.minimumInteractiveComponentSize() else Modifier)
            .padding(2.dp).clip(RoundedCornerShape(14.dp)).background(bg)
            .let { if (onClick != null) it.clickable(role = Role.Button, onClick = onClick) else it }
            .padding(horizontal = 10.dp, vertical = 6.dp))
}

@Composable
private fun StatusChips(st: EngineState, pro: ProSettings, s: AppSettings, onLens: () -> Unit, trackStatus: com.fieldsurvey.app.track.RecStatus = com.fieldsurvey.app.track.RecStatus.IDLE, onTracks: () -> Unit = {}, guiding: Boolean = false, onStopGuide: () -> Unit = {}, onShowPhoto: (() -> Unit)? = null) {
    Column(Modifier.verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.End) {
        if (guiding) Chip("Stop guide ✕", warn = true, onClick = onStopGuide)
        if (onShowPhoto != null) Chip("Show the photo", onClick = onShowPhoto)
        if (trackStatus != com.fieldsurvey.app.track.RecStatus.IDLE) Chip(if (trackStatus == com.fieldsurvey.app.track.RecStatus.RECORDING) "● REC track" else "❚❚ track paused", warn = true, onClick = onTracks)
        if (!pro.isAuto) Chip("PRO", warn = true, onClick = onLens)
        if (st.focusLocked) Chip("AE/AF-L", warn = true)
        if (s.timerSeconds > 0) Chip("${s.timerSeconds}s timer")
        if (st.mode == ZoomMode.MANUAL_LENS || st.mode == ZoomMode.PHYSICAL_LOCK) Chip("lens locked", warn = true, onClick = onLens)
    }
}

@Composable
private fun ZoomBar(st: EngineState, sliderOpen: Boolean, activeLens: String?, onToggleSlider: () -> Unit, onLens: (com.fieldsurvey.core.LensOption?) -> Unit = {}, onZoom: (Double) -> Unit) {
    val locked = st.selectedLens != null
    // at a lens base show the chip's label (3× not 2.9×); in between, the true ratio. Tap = zoom slider.
    val readout: @Composable () -> Unit = {
        Text(st.chips.firstOrNull { kotlin.math.abs(st.zoom - it.zoom) < 0.05 }?.label?.let { if (it.endsWith("×")) it else "$it×" } ?: String.format(Locale.ROOT, "%.1f×", st.zoom), color = HudColors.Accent, fontSize = 13.sp, fontFamily = FontFamily.Monospace,
            modifier = Modifier.minimumInteractiveComponentSize().clip(RoundedCornerShape(12.dp)).clickable(role = Role.Button, onClick = onToggleSlider).padding(horizontal = 10.dp, vertical = 10.dp))
    }
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        // [ Multi-Lens ] [ 0.6x ] [ 1.0x ] [ 3.0x ]: one button per real rear lens, generated from this phone's cameras
        if (st.lensOptions.size >= 2) Row(Modifier.padding(bottom = 4.dp).background(HudColors.Panel, RoundedCornerShape(20.dp)).padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically) {
            val autoOn = !locked
            Text("Multi-Lens", color = if (autoOn) Color.Black else HudColors.Control, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.minimumInteractiveComponentSize().padding(3.dp).clip(RoundedCornerShape(16.dp)).background(if (autoOn) HudColors.Accent else Color.Transparent)
                    .clickable(role = Role.Button) { onLens(null) }.testTag("lens_auto").padding(horizontal = 10.dp, vertical = 8.dp))
            st.lensOptions.forEach { o ->
                val on = st.selectedLens == o.cameraId
                Text((if (on) "🔒 " else "") + o.label, color = if (on) Color.Black else HudColors.Control, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.minimumInteractiveComponentSize().padding(3.dp).clip(RoundedCornerShape(16.dp)).background(if (on) HudColors.Accent else Color.Transparent)
                        .clickable(role = Role.Button) { onLens(o) }.testTag("lens_${o.cameraId}").padding(horizontal = 10.dp, vertical = 8.dp))
            }
            readout()      // the current zoom sits in the same pill as the lens buttons, so the group is centred as one
        }
        if (st.transitioning) Text("Switching lens…", color = HudColors.Warn, fontSize = 12.sp)
        if (st.mode == com.fieldsurvey.app.camera.ZoomMode.PHYSICAL_LOCK && st.lensConfirmed == false)
            Text("⚠ phone reports a different lens than the one locked", color = HudColors.Warn, fontSize = 12.sp)
        // which physical lens is live, so lens hand-offs (wide / main / tele) can be checked while zooming
        activeLens?.let { Text(it, color = HudColors.Text, fontSize = 12.sp, fontFamily = FontFamily.Monospace,
            modifier = Modifier.padding(bottom = 2.dp).background(HudColors.Panel, RoundedCornerShape(8.dp)).padding(horizontal = 8.dp, vertical = 2.dp)) }
        if (sliderOpen && st.maxZoom > st.minZoom && st.mode != com.fieldsurvey.app.camera.ZoomMode.PHYSICAL_LOCK) {
            // logarithmic so 0.6x-1x and 10x-30x get comparable travel
            val lo = ln(st.minZoom); val hi = ln(st.maxZoom)
            Slider(((ln(st.zoom) - lo) / (hi - lo)).toFloat().coerceIn(0f, 1f), { t -> onZoom(Math.exp(lo + t * (hi - lo))) },
                modifier = Modifier.padding(horizontal = 32.dp).fillMaxWidth())
        }
        if (st.lensOptions.size < 2) Row(Modifier.background(HudColors.Panel, RoundedCornerShape(20.dp)).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            // with lens buttons shown, the zoom-stop chips would duplicate them; keep only the readout (tap = slider)
            if (st.lensOptions.size < 2) st.chips.forEach { chip ->
                val active = kotlin.math.abs(st.zoom - chip.zoom) < 0.05
                // centred in a circle that grows with the phone's font size, inside a 48dp touch area
                Box(Modifier.minimumInteractiveComponentSize().padding(2.dp).sizeIn(minWidth = 40.dp, minHeight = 40.dp).clip(CircleShape)
                    .background(if (active) HudColors.Accent else Color.Transparent).clickable(role = Role.Button) { onZoom(chip.zoom) },
                    contentAlignment = Alignment.Center) {
                    Text(chip.label, color = if (active) Color.Black else HudColors.Control, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                        maxLines = 1, modifier = Modifier.padding(horizontal = 4.dp))
                }
            }
            readout()
        }
    }
}

@Composable
@OptIn(ExperimentalLayoutApi::class)
private fun QuickToggles(
    vertical: Boolean, s: AppSettings, torch: Boolean, hasFlash: Boolean, frozen: Boolean, proOpen: Boolean,
    tagsActive: Boolean, voiceActive: Boolean, onTags: () -> Unit, onVoice: () -> Unit,
    orbitActive: Boolean, onOrbit: () -> Unit, onPins: () -> Unit, onNight: () -> Unit,
    videoMode: Boolean, onVideo: () -> Unit,
    onFlash: () -> Unit, onTimer: () -> Unit, onGrid: () -> Unit, onTorch: () -> Unit, onFreeze: () -> Unit, onPro: () -> Unit, onNote: () -> Unit,
    moreOpen: Boolean, onMore: () -> Unit, markerActive: Boolean, calibrating: Boolean, onCalibrate: () -> Unit, onTest: () -> Unit, onTracks: () -> Unit = {}, onMap: () -> Unit = {},
    density: HudDensity = HudDensity.STANDARD, onDensity: (HudDensity) -> Unit = {},
) {
    // Field actions stay on the main row; the rest sit under "More". "More" lights up when something
    // hidden is switched on, so a hidden torch or timer is never a surprise.
    val hiddenOn = orbitActive || s.nightMode || s.flash != FlashSetting.OFF || torch || s.timerSeconds > 0 || s.showGrid || frozen
    val primary: @Composable () -> Unit = {
        SurveyAction(FscRes.drawable.fsc_map, "Map", onClick = onMap)
        SurveyAction(FscRes.drawable.fsc_tags, "Tags", tagsActive, onClick = onTags)
        SurveyAction(if (voiceActive) FscRes.drawable.fsc_stop else FscRes.drawable.fsc_voice,
            if (voiceActive) "Stop" else "Voice", voiceActive, voiceActive,
            description = if (voiceActive) "Recording voice note" else null, onClick = onVoice)
        SurveyAction(FscRes.drawable.fsc_pro, "PRO", proOpen, onClick = onPro)
        SurveyAction(FscRes.drawable.fsc_video, "Video", videoMode, onClick = onVideo)
        SurveyAction(if (moreOpen) FscRes.drawable.fsc_down else FscRes.drawable.fsc_more,
            "More", hiddenOn || moreOpen, description = when {
                moreOpen -> "Expanded"
                hiddenOn -> "Collapsed, additional settings active"
                else -> "Collapsed"
            }, onClick = onMore)
    }
    val tools = buildList<SurveyTool> {
            add(SurveyTool(FscRes.drawable.fsc_track, "Tracks", onClick = onTracks))
            add(SurveyTool(FscRes.drawable.fsc_pin, "Pins", onClick = onPins))
            add(SurveyTool(FscRes.drawable.fsc_orbit, "Orbit", orbitActive, onOrbit))
            add(SurveyTool(FscRes.drawable.fsc_night, "Night", s.nightMode, onNight))
            add(SurveyTool(FscRes.drawable.fsc_grid, "Grid", s.showGrid, onGrid))
            add(SurveyTool(FscRes.drawable.fsc_freeze, "Freeze", frozen, onFreeze))
            add(SurveyTool(FscRes.drawable.fsc_timer, if (s.timerSeconds == 0) "Timer" else "${s.timerSeconds}s", s.timerSeconds > 0, onTimer))
            if (hasFlash) {
                add(SurveyTool(FscRes.drawable.fsc_flash, "Flash ${s.flash.label.lowercase()}", s.flash != FlashSetting.OFF, onFlash))
                add(SurveyTool(FscRes.drawable.fsc_torch, "Torch", torch, onTorch))
            }
            add(SurveyTool(FscRes.drawable.fsc_note, "Note", onClick = onNote))
            if (markerActive) add(SurveyTool(FscRes.drawable.fsc_calibrate, if (calibrating) "Calibrating…" else "Calibrate", calibrating, onCalibrate))
            add(SurveyTool(FscRes.drawable.fsc_quality, "Test", onClick = onTest))
    }
    // Keep More near the shutter when ControlStack scrolls from the bottom.
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        if (moreOpen) MoreTray(tools, density, onDensity)
        if (vertical) primary()
        else FlowRow(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), horizontalArrangement = Arrangement.Center) { primary() }
    }
}

@Composable
private fun ShutterButton(enabled: Boolean, busy: Boolean, video: Boolean, recording: Boolean, onClick: () -> Unit) {
    val night = HudColors.night
    // Night mode keeps dark adaptation: no white or bright red discs. Video becomes a black button with a red play/stop glyph.
    val fill = when {
        !enabled -> if (night) Color(0xFF301010) else Color(0xFF8A8A8A)
        video && night -> Color.Black
        video -> Color(0xFFE53935)
        night -> Color(0xFF6A1010)
        else -> LocalSurveyLook.current.key
    }
    val desc = when { video && recording -> "Stop recording"; video -> "Start video"; else -> "Take photo" }
    val glyphShape = video && night
    Box(Modifier.semantics { role = Role.Button; contentDescription = desc; if (busy) stateDescription = "Saving"; if (!enabled) disabled() }
        .size(78.dp).border(4.dp, if (night || video || LocalSurveyLook.current == SurveyLook.Classic) HudColors.Control else LocalSurveyLook.current.highlight, CircleShape).padding(if (recording && !glyphShape) 20.dp else 7.dp)
        .clip(if (recording && !glyphShape) RoundedCornerShape(6.dp) else CircleShape)
        .background(fill).clickable(enabled = enabled, onClick = onClick), contentAlignment = Alignment.Center) {
        when {
            busy -> Text("…", color = if (night) HudColors.Control else Color.Black, fontSize = 22.sp)
            glyphShape -> Text(if (recording) "■" else "▶", color = HudColors.Control, fontSize = if (recording) 26.sp else 30.sp)
        }
    }
}

@Composable
private fun GalleryButton(thumb: Bitmap?, onClick: () -> Unit) {
    Box(Modifier.semantics { role = Role.Button; contentDescription = "Open gallery" }.size(54.dp).clip(RoundedCornerShape(10.dp)).border(2.dp, HudColors.Control, RoundedCornerShape(10.dp)).background(HudColors.Panel).clickable(onClick = onClick),
        contentAlignment = Alignment.Center) {
        if (thumb != null) Image(thumb.asImageBitmap(), "Gallery", Modifier.fillMaxSize(), contentScale = ContentScale.Crop, colorFilter = HudColors.PhotoFilter)
        else GalleryIcon(HudColors.Control)
    }
}

@Composable
private fun RoundIconButton(onClick: () -> Unit, label: String = "Settings", content: @Composable () -> Unit) {
    Box(Modifier.semantics { role = Role.Button; contentDescription = label }.size(54.dp).clip(CircleShape).background(HudColors.Panel).clickable(onClick = onClick), contentAlignment = Alignment.Center) { content() }
}

// ---- pro panel ---------------------------------------------------------------------------------------------------------
private enum class ProTab(val label: String) { LENS("Lens"), ISO("ISO"), SHUTTER("Shutter"), FOCUS("Focus"), WB("WB"), EV("EV") }

private fun logSlider(v: Double, lo: Double, hi: Double) = ((ln(v) - ln(lo)) / (ln(hi) - ln(lo))).toFloat().coerceIn(0f, 1f)
private fun fromLog(t: Float, lo: Double, hi: Double) = lo * (hi / lo).pow(t.toDouble())

fun shutterLabel(ns: Long?): String = when {
    ns == null -> "—"
    ns >= 500_000_000L -> String.format(Locale.ROOT, "%.1f s", ns / 1e9)
    else -> "1/${(1e9 / ns).roundToInt()}"
}
fun focusLabel(d: Float?): String = when { d == null -> "auto"; d <= 0.001f -> "∞"; else -> String.format(Locale.ROOT, "%.2f m", 1f / d) }

@Composable
private fun ProPanel(
    c: AppContainer, lens: CameraLens?, lenses: List<CameraLens>, pro: ProSettings, evIndex: Int,
    onEv: (Int) -> Unit, onClose: () -> Unit,
) {
    var tab by remember { mutableStateOf(ProTab.LENS) }
    val last = c.engine.lastResult
    Column(Modifier.fillMaxWidth().padding(8.dp).background(HudColors.PanelStrong, RoundedCornerShape(10.dp)).padding(8.dp)) {
        Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
            Chip("✕ Close", onClick = onClose)   // first, so it is never scrolled out of sight
            ProTab.values().forEach { t -> Chip(t.label, active = tab == t) { tab = t } }
            Chip("Reset all") { c.engine.setPro(ProSettings()) }
        }
        val manualOk = lens?.manualSensor == true
        when (tab) {
            ProTab.LENS -> {
                Text("Auto hands over between lenses as you zoom. Picking a lens locks it (digital zoom only).", color = HudColors.Muted, fontSize = 12.sp)
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    Chip("Auto", active = c.engine.lockedLensId == null) { c.engine.lockLens(null) }
                    lenses.forEach { l -> Chip("${l.label} ${String.format(Locale.ROOT, "%.0f", l.spec.equivalentFocalMm)}mm", active = c.engine.lockedLensId == l.id) { c.engine.lockLens(l.id) } }
                }
            }
            ProTab.ISO -> if (!manualOk) Unsupported() else {
                val r = lens!!.isoRange ?: 50..3200
                ValueRow("ISO ${pro.iso ?: "auto (${last?.iso ?: "—"})"}") { c.engine.setPro(pro.copy(iso = null)) }
                Slider(logSlider((pro.iso ?: last?.iso ?: 100).toDouble(), r.first.toDouble(), r.last.toDouble()),
                    { t -> c.engine.setPro(pro.copy(iso = fromLog(t, r.first.toDouble(), r.last.toDouble()).roundToInt())) })
            }
            ProTab.SHUTTER -> if (!manualOk) Unsupported() else {
                val r = lens!!.exposureRangeNs ?: 100_000L..500_000_000L
                val hi = minOf(r.last, 2_000_000_000L).toDouble(); val lo = r.first.toDouble().coerceAtLeast(10_000.0)
                ValueRow("Shutter ${if (pro.exposureNs != null) shutterLabel(pro.exposureNs) else "auto (${shutterLabel(last?.exposureTimeNs)})"}") { c.engine.setPro(pro.copy(exposureNs = null)) }
                Slider(logSlider((pro.exposureNs ?: last?.exposureTimeNs ?: 10_000_000L).toDouble(), lo, hi),
                    { t -> c.engine.setPro(pro.copy(exposureNs = fromLog(t, lo, hi).toLong())) })
            }
            ProTab.FOCUS -> {
                val min = lens?.minFocusDiopters ?: 0f
                if (min <= 0f) Text("This camera has fixed focus.", color = HudColors.Muted, fontSize = 12.sp) else {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Focus ${focusLabel(pro.focusDiopters)}", color = HudColors.Control, modifier = Modifier.weight(1f))
                        Chip("∞", active = pro.focusDiopters == 0f) { c.engine.setPro(pro.copy(focusDiopters = 0f)) }
                        Chip("Auto", active = pro.focusDiopters == null) { c.engine.setPro(pro.copy(focusDiopters = null)) }
                    }
                    // left = near, right = infinity (like the stock Pro mode)
                    Slider(1f - ((pro.focusDiopters ?: last?.focusDistanceDiopters ?: 0f) / min).coerceIn(0f, 1f),
                        { t -> c.engine.setPro(pro.copy(focusDiopters = (1f - t) * min)) })
                }
            }
            ProTab.WB -> Row(Modifier.horizontalScroll(rememberScrollState())) {
                (lens?.awbModes ?: listOf(CameraMetadata.CONTROL_AWB_MODE_AUTO)).filter { it != CameraMetadata.CONTROL_AWB_MODE_OFF }.forEach { m ->
                    Chip(CameraEngine.awbName(m), active = pro.awbMode == m) { c.engine.setPro(pro.copy(awbMode = m)) }
                }
            }
            ProTab.EV -> {
                val range = c.engine.exposureRange()
                if (range == null) Text("Exposure compensation not supported.", color = HudColors.Muted, fontSize = 12.sp)
                else if (pro.manualExposure) Text("EV is ignored while ISO/shutter are manual.", color = HudColors.Muted, fontSize = 12.sp)
                else {
                    ValueRow("EV ${String.format(Locale.ROOT, "%+.1f", evIndex * (c.engine.exposureStep() ?: 0.0))}") { onEv(0) }
                    Slider(evIndex.toFloat(), { onEv(it.roundToInt()) }, valueRange = range.first.toFloat()..range.last.toFloat())
                }
            }
        }
    }
}

@Composable private fun Unsupported() = Text("This camera does not allow manual ISO/shutter (no MANUAL_SENSOR capability).", color = HudColors.Muted, fontSize = 12.sp)

@Composable
private fun ValueRow(label: String, onAuto: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = HudColors.Control, fontFamily = FontFamily.Monospace, modifier = Modifier.weight(1f))
        Chip("Auto", onClick = onAuto)
    }
}
