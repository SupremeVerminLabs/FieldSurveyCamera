package com.fieldsurvey.app.ui

import android.os.Handler
import android.os.Looper
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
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
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.fieldsurvey.app.AppContainer
import com.fieldsurvey.app.capture.CaptureOutcome
import com.fieldsurvey.core.BearingStatus
import com.fieldsurvey.core.CoordFormat
import com.fieldsurvey.core.CoordMode
import com.fieldsurvey.core.LocationStatus
import com.fieldsurvey.core.NorthReference
import com.fieldsurvey.core.ScreenRotation
import com.fieldsurvey.core.Units
import com.fieldsurvey.core.Utm
import com.fieldsurvey.core.AgeFormat
import kotlinx.coroutines.delay
import java.util.Locale

@Composable
fun CameraScreen(
    c: AppContainer, cameraGranted: Boolean, locationGranted: Boolean, surfaceRotation: () -> Int,
    requestPermissions: () -> Unit, onGallery: () -> Unit, onSettings: () -> Unit,
) {
    val settings by c.settings.state.collectAsStateWithLifecycle()
    val ctx = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val view = LocalView.current
    val previewView = remember { PreviewView(ctx) }
    val main = remember { Handler(Looper.getMainLooper()) }

    var bound by remember { mutableStateOf(false) }
    var cameraError by remember { mutableStateOf<String?>(null) }
    var hud by remember { mutableStateOf(HudState.EMPTY) }
    var frozen by remember { mutableStateOf<HudState?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var showNote by remember { mutableStateOf(false) }
    var title by remember { mutableStateOf(c.pipeline.pendingTitle ?: "") }
    var notes by remember { mutableStateOf(c.pipeline.pendingNotes ?: "") }
    var zoomText by remember { mutableStateOf("1.0×") }
    var torch by remember { mutableStateOf(false) }
    var evIndex by remember { mutableIntStateOf(0) }
    var focusTick by remember { mutableIntStateOf(0) }

    DisposableEffect(settings.keepScreenOn) {
        view.keepScreenOn = settings.keepScreenOn
        onDispose { view.keepScreenOn = false }
    }

    // Bind the camera while this screen is visible and permission is held; release it otherwise (gallery/settings).
    DisposableEffect(cameraGranted, settings.highResolution, settings.jpegQuality) {
        if (cameraGranted) {
            c.engine.bind(owner, previewView, surfaceRotation(), c.rotationProvider().surfaceRotation, settings.highResolution, settings.jpegQuality,
                onBound = { bound = true; cameraError = null; evIndex = c.engine.exposureIndex() },
                onError = { cameraError = it })
        }
        onDispose { c.engine.unbind(); bound = false; torch = false }
    }

    LaunchedEffect(Unit) {
        while (true) {
            hud = HudModel.compute(c, c.rotationProvider())
            c.engine.zoomRatio()?.let { zoomText = String.format(Locale.ROOT, "%.1f×", it) }
            delay(100)
        }
    }
    LaunchedEffect(message) { if (message != null) { delay(6000); message = null } }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        if (cameraGranted) {
            AndroidView(
                factory = { previewView },
                modifier = Modifier.fillMaxSize()
                    .pointerInput(Unit) {
                        detectTapGestures { o: Offset -> c.engine.focusAt(previewView, o.x, o.y); focusTick++ }
                    }
                    .pointerInput(Unit) {
                        detectTransformGestures { _, _, zoom, _ ->
                            c.engine.zoomRatio()?.let { c.engine.setZoom((it * zoom).toFloat()) }
                        }
                    },
            )
        } else {
            Column(Modifier.align(Alignment.Center).padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("Camera permission is required to take survey photos.", color = Color.White)
                Button(onClick = requestPermissions, modifier = Modifier.padding(top = 12.dp)) { Text("Grant permission") }
            }
        }

        if (settings.showCrosshair && cameraGranted) {
            Canvas(Modifier.fillMaxSize()) {
                val cx = size.width / 2f; val cy = size.height / 2f; val r = size.minDimension * 0.04f
                val col = Color(0xCCFFE066)
                drawLine(col, Offset(cx - r, cy), Offset(cx - r * 0.25f, cy), 3f); drawLine(col, Offset(cx + r * 0.25f, cy), Offset(cx + r, cy), 3f)
                drawLine(col, Offset(cx, cy - r), Offset(cx, cy - r * 0.25f), 3f); drawLine(col, Offset(cx, cy + r * 0.25f), Offset(cx, cy + r), 3f)
            }
        }

        Column(Modifier.fillMaxSize().safeDrawingPadding().padding(8.dp)) {
            if (settings.showHud) HudPanel(frozen ?: hud, settings.northReference, settings.coordinateMode, settings.unitSystem, settings.gradeMode, frozen != null)
            cameraError?.let { Text("Camera error: $it", color = Color(0xFFFF8A80), modifier = Modifier.background(Color(0x99000000)).padding(6.dp)) }
            if (title.isNotBlank()) Text("Title: $title", color = Color.White, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp).background(Color(0x99000000)).padding(4.dp))
            message?.let { Text(it, color = Color.White, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp).background(Color(0xCC203020)).padding(6.dp)) }

            Box(Modifier.weight(1f)) {
                // right-hand tool column
                Column(Modifier.align(Alignment.CenterEnd), horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(zoomText, color = Color.White, modifier = Modifier.background(Color(0x99000000)).padding(6.dp))
                    if (c.engine.hasFlash) ToolButton(if (torch) "Torch on" else "Torch") { torch = !torch; c.engine.setTorch(torch) }
                    ToolButton(if (frozen != null) "Unfreeze HUD" else "Freeze HUD") { frozen = if (frozen != null) null else hud }
                    ToolButton("Title / note") { showNote = true }
                    c.engine.exposureRange()?.let { range ->
                        Text("EV ${String.format(Locale.ROOT, "%+.1f", evIndex * (c.engine.exposureStep() ?: 0.0))}", color = Color.White, fontSize = 12.sp,
                            modifier = Modifier.background(Color(0x99000000)).padding(4.dp))
                        Slider(
                            value = evIndex.toFloat(), onValueChange = { evIndex = it.toInt(); c.engine.setExposureIndex(evIndex) },
                            valueRange = range.first.toFloat()..range.last.toFloat(), modifier = Modifier.size(width = 150.dp, height = 32.dp),
                        )
                    }
                }
            }

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onGallery) { Text("Gallery", color = Color.White) }
                Box(
                    Modifier.size(78.dp).clip(CircleShape).background(if (busy || !bound) Color.Gray else Color.White)
                        .clickable(enabled = !busy && bound) {
                            busy = true
                            c.pipeline.pendingTitle = title; c.pipeline.pendingNotes = notes
                            c.pipeline.capture { outcome ->
                                main.post {
                                    busy = false
                                    message = when (outcome) {
                                        is CaptureOutcome.Saved -> "Saved ${outcome.record.originalFilename}" +
                                            (if (outcome.warnings.isNotEmpty()) "\n⚠ " + outcome.warnings.joinToString("\n⚠ ") else "")
                                        is CaptureOutcome.Failed -> "⚠ ${outcome.message}"
                                    }
                                }
                            }
                        },
                )
                TextButton(onClick = onSettings) { Text("Settings", color = Color.White) }
            }
        }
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
            confirmButton = { TextButton({ c.pipeline.pendingTitle = title; c.pipeline.pendingNotes = notes; showNote = false }) { Text("OK") } },
            dismissButton = { TextButton({ title = ""; notes = ""; c.pipeline.pendingTitle = null; c.pipeline.pendingNotes = null; showNote = false }) { Text("Clear") } },
        )
    }
}

@Composable
private fun ToolButton(label: String, onClick: () -> Unit) {
    Text(label, color = Color.White, fontSize = 13.sp,
        modifier = Modifier.clip(CircleShape).background(Color(0x99000000)).clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 8.dp))
}

@Composable
private fun HudPanel(h: HudState, north: NorthReference, coord: CoordMode, units: com.fieldsurvey.core.UnitSystem, grade: com.fieldsurvey.core.GradeMode, frozen: Boolean) {
    val lines = ArrayList<Pair<String, Color>>()
    val white = Color.White; val warn = Color(0xFFFFB74D)

    // Bearing: shown for the chosen north reference; falls back (and says so) when true north is unavailable.
    val useTrue = north == NorthReference.TRUE && h.trueBearing != null
    val value = if (north == NorthReference.TRUE) (h.trueBearing ?: h.magneticBearing) else h.magneticBearing
    val ref = when {
        value == null -> ""
        north == NorthReference.TRUE && useTrue -> "T"
        north == NorthReference.TRUE -> "M (true unavailable: no GPS position)"
        else -> "M"
    }
    val statusFlag = when (h.bearingStatus) { BearingStatus.ESTIMATED -> " est."; BearingStatus.UNAVAILABLE -> " n/a"; else -> "" } + if (h.orientationStale) " STALE" else ""
    lines += "BRG ${Units.formatBearing(value)} ${HudModel.cardinal(value)} $ref$statusFlag".trim() to (if (h.bearingStatus != BearingStatus.MEASURED || h.orientationStale) warn else white)
    lines += "ELEV ${Units.formatElevation(h.elevation, grade)}   ROLL ${Units.formatElevation(h.roll, com.fieldsurvey.core.GradeMode.DEGREES)}" to white

    val loc = h.location
    val fix = loc.fix
    when {
        fix == null -> lines += "GPS: no fix" to warn
        else -> {
            val coords = when (coord) {
                CoordMode.DECIMAL -> CoordFormat.decimal(fix.latitude, fix.longitude)
                CoordMode.DMS -> CoordFormat.dmsPair(fix.latitude, fix.longitude)
                CoordMode.UTM -> Utm.fromLatLon(fix.latitude, fix.longitude)?.format() ?: CoordFormat.decimal(fix.latitude, fix.longitude)
            }
            if (loc.status == LocationStatus.LAST_KNOWN) lines += "LAST KNOWN (${AgeFormat.short(loc.ageMs ?: 0L)} old) $coords" to warn
            else lines += coords to white
            lines += "ALT ${Units.formatLength(fix.altitudeM, units)}   ±${Units.formatLength(fix.horizontalAccuracyM, units)}" to white
        }
    }
    lines += (if (h.declination != null) "DECL ${String.format(Locale.ROOT, "%+.1f°", h.declination)}" else "DECL n/a (needs a position)") to white
    h.accuracy?.let { a ->
        lines += ("Compass: ${a.label}" + if (a.needsCalibration) " — wave phone in a figure-8" else "") to (if (a.needsCalibration) warn else white)
    } ?: run { lines += "Orientation sensor: no data" to warn }
    if (h.calibrated) lines += "Calibration offsets applied" to Color(0xFF9BD6A8)
    if (frozen) lines += "HUD FROZEN — photos still record live sensors" to Color(0xFF80D8FF)

    Column(Modifier.background(Color(0x99000000)).padding(6.dp)) {
        lines.forEach { (t, col) -> Text(t, color = col, fontSize = 13.sp, fontFamily = FontFamily.Monospace) }
    }
}
