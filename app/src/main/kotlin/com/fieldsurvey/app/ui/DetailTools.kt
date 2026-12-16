package com.fieldsurvey.app.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.fieldsurvey.app.AppContainer
import com.fieldsurvey.core.CaptureRecord
import com.fieldsurvey.core.CoordFormat
import com.fieldsurvey.core.HeightDistance
import com.fieldsurvey.core.HeightEstimate
import com.fieldsurvey.core.HeightResult
import com.fieldsurvey.core.HeightText
import com.fieldsurvey.core.PhotoHeight
import com.fieldsurvey.core.RangeKind
import com.fieldsurvey.core.Stadia
import com.fieldsurvey.core.TargetResult
import com.fieldsurvey.core.Geo
import com.fieldsurvey.core.TwoSpotEstimate
import com.fieldsurvey.core.TwoSpotHeight
import com.fieldsurvey.core.TwoSpotResult
import com.fieldsurvey.core.TwoSpotText
import com.fieldsurvey.core.distanceBearing
import com.fieldsurvey.core.FindItAgain
import com.fieldsurvey.core.Reconcile
import com.fieldsurvey.core.ReconcileResult
import com.fieldsurvey.core.ReconcileText
import com.fieldsurvey.core.TargetEstimate
import com.fieldsurvey.core.TargetMethodId
import com.fieldsurvey.core.UncertaintyFormat
import com.fieldsurvey.core.UnitSystem
import com.fieldsurvey.core.Units
import com.fieldsurvey.core.ViewGeometry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.util.Locale
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/** Upright-image coordinates: u = -1 (left) .. 1 (right), v = -1 (bottom) .. 1 (top). */
data class ImagePoint(val u: Double, val v: Double)

enum class MeasureMode(val label: String) { OFF("Off"), POINT("Point"), SIZE("Size / distance"), HEIGHT("Height"), TOP2("Height, top only (2 photos)"), CROSS("Point, 2 photos") }

private fun f1(v: Double) = String.format(Locale.ROOT, "%.1f", v)

/**
 * The photo, with pins in image coordinates. Press and slide: a magnifier floats above the finger (so the finger never hides the spot); lift to place
 * the pin exactly under the magnifier's cross. A quick tap still works. The arrows under the photo then move a pin by whole image pixels.
 * Dragging on the photo places pins instead of scrolling the page while a measure mode is on; scroll from anywhere else.
 */
@Composable
fun MeasurablePhoto(bitmap: Bitmap, record: CaptureRecord, mode: MeasureMode, taps: List<ImagePoint>, onTap: (ImagePoint) -> Unit, onMove: (Int, ImagePoint) -> Unit) {
    val aspect = bitmap.width.toFloat() / bitmap.height
    val image = remember(bitmap) { bitmap.asImageBitmap() }
    val place by rememberUpdatedState(onTap)
    var finger by remember { mutableStateOf<Offset?>(null) }
    var selected by remember { mutableIntStateOf(0) }
    var stepPx by remember { mutableIntStateOf(2) }
    LaunchedEffect(taps.size) { selected = (taps.size - 1).coerceAtLeast(0) }     // the arrows start on the newest pin
    Column {
    Box(Modifier.fillMaxWidth().heightIn(max = 460.dp).aspectRatio(aspect, matchHeightConstraintsFirst = true)) {
        Image(image, record.originalFilename, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize(), colorFilter = HudColors.PhotoFilter)
        Canvas(Modifier.fillMaxSize().pointerInput(mode) {
            if (mode != MeasureMode.OFF) awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                down.consume()
                var last = down.position; finger = last
                while (true) {
                    val ev = awaitPointerEvent()
                    val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                    last = ch.position; ch.consume()
                    if (!ch.pressed) break
                    finger = last
                }
                finger = null
                val u = (last.x / size.width) * 2.0 - 1.0; val v = 1.0 - (last.y / size.height) * 2.0
                if (u in -1.0..1.0 && v in -1.0..1.0) place(ImagePoint(u, v))
            }
        }) {
            fun pos(p: ImagePoint) = Offset(((p.u + 1) / 2 * size.width).toFloat(), ((1 - p.v) / 2 * size.height).toFloat())
            record.points.forEach { pt ->
                val u = pt.pixelU; val v = pt.pixelV
                if (u != null && v != null) { val o = pos(ImagePoint(u, v)); drawCircle(HudColors.Good, 10f, o, style = Stroke(3f)); label(pt.label ?: "point", o.x + 14f, o.y - 10f, HudColors.Good) }
            }
            taps.forEachIndexed { i, p ->
                val o = pos(p); val hot = mode != MeasureMode.OFF && i == selected.coerceIn(0, taps.size - 1)
                drawLine(HudColors.Accent, o.copy(x = o.x - 18f), o.copy(x = o.x + 18f), if (hot) 4f else 3f); drawLine(HudColors.Accent, o.copy(y = o.y - 18f), o.copy(y = o.y + 18f), if (hot) 4f else 3f)
                if (taps.size > 1) label("${i + 1}", o.x + 14f, o.y - 10f, HudColors.Accent)
            }
            if ((mode == MeasureMode.SIZE || mode == MeasureMode.HEIGHT) && taps.size == 2) drawLine(HudColors.Accent, pos(taps[0]), pos(taps[1]), 2.5f)
            finger?.let { f -> drawLoupe(image, f, size.width, size.height) }
        }
    }
    if (mode != MeasureMode.OFF && taps.isNotEmpty()) {
        val i = selected.coerceIn(0, taps.size - 1)
        fun nudge(dx: Int, dyUp: Int) {
            val p = taps[i]
            onMove(i, ImagePoint((p.u + dx * stepPx * 2.0 / bitmap.width).coerceIn(-1.0, 1.0), (p.v + dyUp * stepPx * 2.0 / bitmap.height).coerceIn(-1.0, 1.0)))
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
            if (taps.size > 1) taps.indices.forEach { k -> TextButton({ selected = k }) { Text("Pin ${k + 1}", fontSize = 13.sp, color = if (k == i) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface) } }
            TextButton({ nudge(-1, 0) }) { Text("◀", fontSize = 18.sp) }; TextButton({ nudge(0, 1) }) { Text("▲", fontSize = 18.sp) }
            TextButton({ nudge(0, -1) }) { Text("▼", fontSize = 18.sp) }; TextButton({ nudge(1, 0) }) { Text("▶", fontSize = 18.sp) }
            TextButton({ stepPx = when (stepPx) { 1 -> 4; 4 -> 16; else -> 1 } }) { Text("step $stepPx px", fontSize = 12.sp) }
        }
    }
    }
}

/** A round magnifier (4x) above the finger, or below it near the top edge. Its cross is the exact spot that will be pinned. */
private fun DrawScope.drawLoupe(image: androidx.compose.ui.graphics.ImageBitmap, f: Offset, w: Float, h: Float) {
    val r = 60.dp.toPx(); val zoom = 4f
    val cx = f.x.coerceIn(minOf(r, w / 2), maxOf(r, w - r))
    var cy = f.y - r * 1.7f
    if (cy < r) cy = f.y + r * 1.7f
    cy = cy.coerceIn(minOf(r, h / 2), maxOf(r, h - r))
    val srcW = (2 * r / zoom) * image.width / w; val srcH = (2 * r / zoom) * image.height / h
    val bx = f.x / w * image.width; val by = f.y / h * image.height
    val circle = Path().apply { addOval(Rect(Offset(cx, cy), r)) }
    clipPath(circle) {
        drawRect(Color.Black, Offset(cx - r, cy - r), androidx.compose.ui.geometry.Size(2 * r, 2 * r))
        drawImage(image, IntOffset((bx - srcW / 2).roundToInt(), (by - srcH / 2).roundToInt()), IntSize(srcW.roundToInt().coerceAtLeast(1), srcH.roundToInt().coerceAtLeast(1)),
            IntOffset((cx - r).roundToInt(), (cy - r).roundToInt()), IntSize((2 * r).roundToInt(), (2 * r).roundToInt()), colorFilter = HudColors.PhotoFilter)
    }
    drawCircle(Color.Black, r + 2f, Offset(cx, cy), style = Stroke(5f)); drawCircle(HudColors.OnPanel, r, Offset(cx, cy), style = Stroke(3f))
    drawLine(HudColors.Accent, Offset(cx - 22f, cy), Offset(cx + 22f, cy), 2f); drawLine(HudColors.Accent, Offset(cx, cy - 22f), Offset(cx, cy + 22f), 2f)
    drawCircle(HudColors.Accent, 6f, f, style = Stroke(2f))      // where the finger is on the photo
}

private fun DrawScope.label(s: String, x: Float, y: Float, c: Color, sizePx: Float = 30f) {
    val p = android.graphics.Paint().apply {
        isAntiAlias = true; textSize = sizePx; color = android.graphics.Color.argb(255, (c.red * 255).toInt(), (c.green * 255).toInt(), (c.blue * 255).toInt())
        setShadowLayer(4f, 0f, 0f, android.graphics.Color.BLACK); typeface = android.graphics.Typeface.MONOSPACE
    }
    drawContext.canvas.nativeCanvas.drawText(s, x, y, p)
}

/** Basic 2D view diagram: top-down wedge (north up) and side view, with the angles and zoom used. */
@Composable
fun ViewDiagram(r: CaptureRecord) {
    val b = r.orientation.trueBearingCorrectedDeg ?: r.orientation.magneticBearingCorrectedDeg
    val ref = if (r.orientation.trueBearingCorrectedDeg != null) "T" else "M"
    val e = r.orientation.elevationCorrectedDeg
    val h = r.camera.horizontalFovDeg; val v = r.camera.verticalFovDeg
    Column {
        Text("View: bearing ${b?.let { f1(it) + "° $ref" } ?: "—"}, elevation ${e?.let { f1(it) + "°" } ?: "—"}, " +
            "field of view ${h?.let { f1(it) } ?: "—"}° × ${v?.let { f1(it) } ?: "—"}°, zoom ${r.camera.zoomRatio?.let { f1(it) + "×" } ?: "—"}" +
            (r.camera.equivalentFocalMm?.let { " (${Math.round(it)} mm equiv)" } ?: ""), fontSize = 12.sp)
        if (h == null) Text("Field of view was not recorded for this photo (older build), so only the centre line is drawn.", fontSize = 12.sp)
        Canvas(Modifier.fillMaxWidth().height(170.dp)) {
            val w = size.width; val ht = size.height
            val grid = HudColors.OnPanel.copy(alpha = 0.33f); val col = HudColors.Accent
            // top view (left half)
            val c1 = Offset(w * 0.25f, ht * 0.55f); val r1 = ht * 0.42f
            drawCircle(grid, r1, c1, style = Stroke(1.5f))
            drawLine(grid, c1, Offset(c1.x, c1.y - r1), 1.5f); label("N", c1.x - 8f, c1.y - r1 - 6f, HudColors.OnPanel, 26f)
            if (b != null) {
                fun at(deg: Double, rr: Float) = Offset(c1.x + (rr * sin(Math.toRadians(deg))).toFloat(), c1.y - (rr * cos(Math.toRadians(deg))).toFloat())
                if (h != null) {
                    val wedge = Path().apply { moveTo(c1.x, c1.y); var a = b - h / 2; lineTo(at(a, r1).x, at(a, r1).y); while (a < b + h / 2) { a += 2.0; lineTo(at(minOf(a, b + h / 2), r1).x, at(minOf(a, b + h / 2), r1).y) }; close() }
                    drawPath(wedge, col.copy(alpha = 0.3f)); drawPath(wedge, col, style = Stroke(2f))
                }
                drawLine(col, c1, at(b, r1), 3f)
                label("top view", w * 0.02f, ht * 0.08f, Color.LightGray, 24f)
            }
            // side view (right half): horizon, optical axis, vertical field
            val c2 = Offset(w * 0.6f, ht * 0.55f); val len = w * 0.36f
            drawLine(grid, Offset(c2.x, c2.y), Offset(c2.x + len, c2.y), 1.5f); label("horizon", c2.x + len - 110f, c2.y + 28f, Color.LightGray, 24f)
            if (e != null) {
                fun at(deg: Double) = Offset(c2.x + (len * cos(Math.toRadians(deg))).toFloat(), c2.y - (len * sin(Math.toRadians(deg))).toFloat())
                if (v != null) {
                    val p = Path().apply { moveTo(c2.x, c2.y); lineTo(at(e + v / 2).x, at(e + v / 2).y); lineTo(at(e - v / 2).x, at(e - v / 2).y); close() }
                    drawPath(p, col.copy(alpha = 0.3f)); drawPath(p, col, style = Stroke(2f))
                }
                drawLine(col, c2, at(e), 3f)
                label("side view", w * 0.55f, ht * 0.08f, Color.LightGray, 24f)
            }
        }
    }
}

/** Tap-to-measure: points (estimated coordinates) and two-tap angular size -> distance or size. */
@Composable
fun MeasurePanel(c: AppContainer, record: CaptureRecord, mode: MeasureMode, onMode: (MeasureMode) -> Unit, taps: List<ImagePoint>, onClear: () -> Unit) {
    val settings by c.settings.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var label by remember { mutableStateOf("") }
    var result by remember(taps, mode) { mutableStateOf<TargetResult?>(null) }
    var knownSize by remember { mutableStateOf("") }
    var knownDist by remember { mutableStateOf(record.target?.horizontalRangeM?.let { String.format(Locale.ROOT, "%.0f", if (settings.unitSystem == UnitSystem.IMPERIAL) Units.metersToFeet(it) else it) } ?: "") }
    var status by remember { mutableStateOf<String?>(null) }
    val units = settings.unitSystem; val imperial = units == UnitSystem.IMPERIAL
    val unitName = if (imperial) "ft" else "m"; val toM = if (imperial) 0.3048 else 1.0
    /** The result in the chosen unit with the other one after it, so no number is shown only in a converted form. */
    fun both(m: Double) = if (imperial) "${Units.lengthLabel(m, UnitSystem.IMPERIAL)} (${Units.lengthLabel(m, UnitSystem.METRIC)})" else "${Units.lengthLabel(m, UnitSystem.METRIC)} (${Units.lengthLabel(m, UnitSystem.IMPERIAL)})"

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Measure on photo", style = MaterialTheme.typography.titleSmall)
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            MeasureMode.values().forEach { m -> TextButton({ onMode(m); onClear() }) { Text(m.label, color = if (m == mode) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface) } }
        }
        if (mode == MeasureMode.OFF) { Text("Point: tap anything in the photo to get its bearing, elevation and estimated coordinates. Size: tap two ends of an object. Height: tap the base and the top of an object. Height, top only: tap the top in two photos taken from two spots on a line toward it (for a hidden base). Point, 2 photos: tap the same thing in two photos taken from different spots for a better fix. Find it again turns a point into a marker the live camera guides you back to.", fontSize = 12.sp); return@Column }
        if (record.camera.horizontalFovDeg == null) { Text("This photo has no recorded field of view (taken with an older build), so points cannot be measured.", fontSize = 12.sp); return@Column }
        Text("Press the photo and slide: a magnifier shows above your finger; lift to place the pin. The arrows under the photo nudge a pin.", fontSize = 12.sp)
        val dirs = taps.mapNotNull { ViewGeometry.forRecord(record, it.u, it.v) }
        if (mode != MeasureMode.HEIGHT && mode != MeasureMode.TOP2 && mode != MeasureMode.CROSS && taps.isNotEmpty() && dirs.size < taps.size) Text("This photo has no measured true bearing, so tapped points have no direction.", fontSize = 12.sp)
        when (mode) {
            MeasureMode.POINT -> {
                val d = dirs.lastOrNull()
                if (d == null) Text("Tap a point in the photo.", fontSize = 12.sp) else {
                    Text("Bearing ${f1(d.first)}° T, elevation ${f1(d.second)}°", fontFamily = FontFamily.Monospace, fontSize = 12.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button({
                            scope.launch { result = withContext(Dispatchers.Default) { c.targets.estimate(record, settings.targetMethod, settings.cameraHeightM, settings.knownTargetElevationM, d) } }
                        }) { Text("Estimate (${shortLabel(settings.targetMethod)})") }
                    }
                    when (val r = result) {
                        is TargetResult.NotApplicable -> Text(r.reason, color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
                        is TargetResult.Ok -> {
                            Text(describe(r.estimate), fontFamily = FontFamily.Monospace, fontSize = 12.sp)
                            OutlinedTextField(label, { label = it }, label = { Text("Label (e.g. roof NE corner)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                            Button({
                                val t = taps.last()
                                val est = r.estimate.copy(label = label.ifBlank { "point ${record.points.size + 1}" }, pixelU = t.u, pixelV = t.v, computedUtcIso = Instant.now().toString())
                                scope.launch {
                                    runCatching { c.repository.update(record.captureId) { cur -> cur.copy(points = cur.points + est) } }
                                        .onSuccess { status = "Point saved (ESTIMATED)"; label = ""; onClear() }.onFailure { status = "Save failed: ${it.message}" }
                                }
                            }) { Text("Save point") }
                            TextButton({
                                val t = taps.last()
                                val est = r.estimate.copy(label = label.ifBlank { "find ${record.points.size + 1}" }, pixelU = t.u, pixelV = t.v, computedUtcIso = Instant.now().toString())
                                scope.launch {
                                    runCatching { c.repository.update(record.captureId) { cur -> cur.copy(points = cur.points + est) } }
                                        .onSuccess { status = startFind(c, record, est, settings.arMarkers); label = ""; onClear() }.onFailure { status = "Save failed: ${it.message}" }
                                }
                            }) { Text("Find it again") }
                        }
                        null -> Text("Method and inputs (camera height, target elevation, terrain tiles) come from Settings › Crosshair coordinates.", fontSize = 12.sp)
                    }
                }
            }
            MeasureMode.SIZE -> {
                if (dirs.size < 2) Text("Tap both ends of the object (${dirs.size}/2).", fontSize = 12.sp) else {
                    val ang = Stadia.angleBetweenDeg(dirs[0].first, dirs[0].second, dirs[1].first, dirs[1].second)
                    Text("Angular size ${String.format(Locale.ROOT, "%.2f", ang)}° (${String.format(Locale.ROOT, "%.1f", ang / Stadia.MIL_DEG)} mil)", fontFamily = FontFamily.Monospace, fontSize = 12.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Num("Known size ($unitName)", knownSize, Modifier.weight(1f)) { knownSize = it }
                        Num("Known distance ($unitName)", knownDist, Modifier.weight(1f)) { knownDist = it }
                    }
                    knownSize.toDoubleOrNull()?.let { s -> Text("→ distance ≈ ${both(Stadia.distanceM(s * toM, ang))} (object assumed square-on)", fontSize = 12.sp) }
                    knownDist.toDoubleOrNull()?.let { d -> Text("→ size ≈ ${both(Stadia.sizeM(d * toM, ang))}", fontSize = 12.sp) }
                }
            }
            MeasureMode.HEIGHT -> HeightTool(c, record, taps, onClear, units)
            MeasureMode.TOP2 -> TwoSpotTool(c, record, taps, onClear, units)
            MeasureMode.CROSS -> CrossFixTool(c, record, taps, onClear, units, settings.arMarkers)
            MeasureMode.OFF -> Unit
        }
        if (record.heights.isNotEmpty()) SavedHeights(c, record, units)
        if (record.twoSpotHeights.isNotEmpty()) SavedTwoSpot(c, record, units)
        if (record.points.isNotEmpty()) {
            Text("Saved points (estimates):", fontSize = 12.sp)
            record.points.forEachIndexed { i, p ->
                Row {
                    Text("${p.label ?: "point"}: ${CoordFormat.decimal(p.latitude, p.longitude, 6)} ±${Units.lengthLabel(p.uncertaintyM, units).replace(".0 ", " ")}", fontSize = 12.sp, modifier = Modifier.weight(1f))
                    TextButton({ status = startFind(c, record, p, settings.arMarkers) }) { Text("Find it again") }
                    TextButton({ scope.launch { c.repository.update(record.captureId) { cur -> cur.copy(points = cur.points.filterIndexed { j, _ -> j != i }) } } }) { Text("Remove") }
                }
            }
        }
        status?.let { Text(it, color = MaterialTheme.colorScheme.secondary, fontSize = 12.sp) }
    }
}

/** Field tags (editable) and the voice note for one photo. */
@Composable
fun TagsAndVoice(c: AppContainer, record: CaptureRecord, requestMic: (() -> Unit) -> Unit) {
    val settings by c.settings.state.collectAsStateWithLifecycle()
    val voice by c.voice.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf<String?>(null) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Tags and voice note", style = MaterialTheme.typography.titleSmall)
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            (settings.quickTags + record.user.tags).distinct().forEach { t ->
                val on = t in record.user.tags
                TextButton({
                    scope.launch {
                        c.repository.update(record.captureId) { cur -> cur.copy(user = cur.user.copy(tags = if (on) cur.user.tags - t else cur.user.tags + t)) }
                    }
                }) { Text((if (on) "✓ " else "") + t, color = if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface, fontSize = 13.sp) }
            }
        }
        val recordingThis = voice.recordingFor == c.repository.baseOf(record)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (record.user.voiceNoteFile != null) {
                if (voice.playing == record.captureId) TextButton({ c.voice.stopPlayback() }) { Text("■ Stop playback") }
                else TextButton({ status = c.voice.play(record) }) { Text("▶ Play voice note") }
            }
            if (recordingThis) Button({ scope.launch { status = withContext(Dispatchers.IO) { c.voice.stop() } } }) { Text("■ Stop recording") }
            else if (voice.recordingFor == null) TextButton({ requestMic { status = c.voice.start(record) ?: "Recording… press Stop when done" } }) {
                Text(if (record.user.voiceNoteFile != null) "Re-record" else "● Record voice note")
            }
        }
        status?.let { Text(it, fontSize = 12.sp, color = MaterialTheme.colorScheme.secondary) }
    }
}

@Composable
private fun Num(label: String, value: String, modifier: Modifier, onChange: (String) -> Unit) {
    OutlinedTextField(value, onChange, label = { Text(label, fontSize = 12.sp) }, singleLine = true, modifier = modifier,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
}

/** Optional AI annotation imported from the PC script. Shown as an annotation only; locating an object uses the measured geometry. */
@Composable
fun AiPanel(c: AppContainer, record: CaptureRecord, onLocate: (ImagePoint, String) -> Unit) {
    val base = c.repository.baseOf(record)
    val ai by androidx.compose.runtime.produceState<com.fieldsurvey.core.AiResult?>(null, base) { value = withContext(Dispatchers.IO) { c.ai.load(base) } }
    val res = ai ?: return
    val scope = rememberCoroutineScope()
    androidx.compose.material3.Surface(tonalElevation = 3.dp, shape = androidx.compose.foundation.shape.RoundedCornerShape(8.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("AI · annotation, not a measurement", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.tertiary)
            res.description?.let { Text(it, fontSize = 13.sp) }
            res.notes?.let { Text("Model notes: $it", fontSize = 12.sp, color = MaterialTheme.colorScheme.tertiary) }
            res.voiceTranscript?.let { Text("Voice note (transcribed): “$it”", fontSize = 12.sp) }
            if (res.tags.isNotEmpty()) {
                Text("Suggested tags (tap to add one to the photo):", fontSize = 12.sp)
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    res.tags.forEach { t ->
                        val has = t in record.user.tags
                        TextButton(enabled = !has, onClick = {
                            scope.launch { c.repository.update(record.captureId) { cur -> cur.copy(user = cur.user.copy(tags = (cur.user.tags + t).distinct())) } }
                        }) { Text(if (has) "✓ $t" else "+ $t", fontSize = 13.sp) }
                    }
                }
            }
            res.objects.forEach { o ->
                Row {
                    Text(o.label + (o.confidence?.let { " (${Math.round(it * 100)}%)" } ?: ""), fontSize = 12.sp, modifier = Modifier.weight(1f).padding(top = 12.dp))
                    TextButton({ onLocate(ImagePoint(o.u, o.v), o.label) }) { Text("Locate") }
                }
            }
            Text("Model ${res.model ?: "?"}, ${res.createdUtc ?: ""}", fontSize = 12.sp)
        }
    }
}


/** Height of an object from one photo: tap its base and top, then give a distance (yours, or from the camera height over level ground). */
@Composable
private fun HeightTool(c: AppContainer, record: CaptureRecord, taps: List<ImagePoint>, onClear: () -> Unit, units: UnitSystem) {
    val settings by c.settings.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var useGround by remember { mutableStateOf(false) }
    var distText by remember { mutableStateOf("") }
    var kind by remember { mutableStateOf(RangeKind.HORIZONTAL) }
    var sigmaText by remember { mutableStateOf("") }
    val imperial = units == UnitSystem.IMPERIAL
    val unit = if (imperial) "ft" else "m"; val toM = if (imperial) 0.3048 else 1.0
    // typed numbers are in the chosen unit; everything stored and computed is in metres
    var camText by remember { mutableStateOf(String.format(Locale.ROOT, "%.2f", settings.cameraHeightM / toM)) }
    var label by remember { mutableStateOf("") }
    var status by remember { mutableStateOf<String?>(null) }
    val accent = MaterialTheme.colorScheme.primary; val plain = MaterialTheme.colorScheme.onSurface

    Text("Tap the base of the object, then its top, in the same photo. The compass is not used: the height comes from the two angles and one distance.", fontSize = 12.sp)
    if (taps.size < 2) { Text("Tap the base and the top (${taps.size}/2).", fontSize = 12.sp); return }
    Row {
        TextButton({ useGround = false }) { Text("My distance", color = if (!useGround) accent else plain, fontSize = 13.sp) }
        TextButton({ useGround = true }) { Text("From camera height", color = if (useGround) accent else plain, fontSize = 13.sp) }
    }
    if (!useGround) {
        Text("A distance you measured or read (rangefinder, tape, map), to the BASE of the object. Preferred: it needs no assumptions about the ground.", fontSize = 12.sp)
        Num("Distance to the base ($unit)", distText, Modifier.fillMaxWidth()) { distText = it }
        Row {
            TextButton({ kind = RangeKind.HORIZONTAL }) { Text("Horizontal", color = if (kind == RangeKind.HORIZONTAL) accent else plain, fontSize = 13.sp) }
            TextButton({ kind = RangeKind.SLANT }) { Text("Slant (line of sight)", color = if (kind == RangeKind.SLANT) accent else plain, fontSize = 13.sp) }
        }
        Num("Distance uncertainty ± ($unit, optional)", sigmaText, Modifier.fillMaxWidth()) { sigmaText = it }
    } else {
        Text("Assumes level ground between you and the base. Very sensitive to the camera height and to a shallow angle down to the base; the app refuses when that is too uncertain.", fontSize = 12.sp)
        Num("Camera height above the ground ($unit)", camText, Modifier.fillMaxWidth()) { camText = it }
    }
    // the lower of the two taps in the picture is taken as the base
    val (base, top) = taps.sortedBy { it.v }.let { it[0] to it[1] }
    val distance: HeightDistance? = if (useGround) camText.toDoubleOrNull()?.let { HeightDistance.GroundPlane(it * toM) }
        else distText.trim().toDoubleOrNull()?.let { d -> HeightDistance.UserEntered(d * toM, kind, sigmaText.trim().let { s -> if (s.isEmpty()) null else (s.toDoubleOrNull()?.times(toM) ?: Double.NaN) }) }
    val outcome: HeightResult? = distance?.let { PhotoHeight.estimate(record, base.u, base.v, top.u, top.v, it) }
    if (distance == null) Text("Enter ${if (useGround) "the camera height" else "a distance"} as a number.", fontSize = 12.sp)
    when (outcome) {
        is HeightResult.Refused -> outcome.reasons.forEach { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 12.sp) }
        is HeightResult.Ok -> {
            HeightDetails(outcome.estimate, units)
            OutlinedTextField(label, { label = it }, label = { Text("Label (e.g. tower height)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Button({
                scope.launch {
                    var recalibrated = false; val typed = label.trim()
                    runCatching { c.repository.update(record.captureId) { cur ->
                        // a recalibration since this screen opened makes the measurement stale: keep the record as it is
                        if (cur.calibration.offsets != record.calibration.offsets) { recalibrated = true; null }
                        else cur.copy(heights = cur.heights + outcome.estimate.copy(computedUtcIso = Instant.now().toString(), label = typed.ifEmpty { "height ${cur.heights.size + 1}" }))
                    } }
                        .onSuccess { if (recalibrated) { status = "This photo was recalibrated; reopen it and measure again"; return@launch }; status = "Height saved to the photo (ESTIMATED)"; label = ""; onClear(); if (useGround) camText.toDoubleOrNull()?.let { h -> c.settings.update { it.copy(cameraHeightM = h * toM) } } }
                        .onFailure { status = "Save failed: ${it.message}" }
                }
            }) { Text("Save height") }
        }
        null -> Unit
    }
    status?.let { Text(it, color = MaterialTheme.colorScheme.secondary, fontSize = 12.sp) }
}

/** The result with its confidence level, what contributes, the assumptions and any warnings. */
@Composable
private fun HeightDetails(e: HeightEstimate, units: UnitSystem) {
    Text(HeightText.summary(e, units), fontFamily = FontFamily.Monospace, fontSize = 12.sp)
    HeightText.banner(e)?.let { Text(it, fontSize = 12.sp, color = MaterialTheme.colorScheme.tertiary) }
    Text("What contributes (largest first):", fontSize = 12.sp)
    HeightText.budgetLines(e, units).forEach { Text("• $it", fontSize = 12.sp) }
    e.flags.forEach { Text("⚠ $it", fontSize = 12.sp, color = MaterialTheme.colorScheme.tertiary) }
    Text("Assumes: " + e.assumptions.joinToString("; "), fontSize = 12.sp)
}

@Composable
private fun SavedHeights(c: AppContainer, record: CaptureRecord, units: UnitSystem) {
    val scope = rememberCoroutineScope()
    Text("Saved heights (estimates):", fontSize = 12.sp)
    record.heights.forEachIndexed { i, h ->
        Column {
            Row {
                Text("${h.label ?: "height"}: ${HeightText.summary(h, units)}", fontSize = 12.sp, modifier = Modifier.weight(1f))
                TextButton({ scope.launch { c.repository.update(record.captureId) { cur -> cur.copy(heights = cur.heights.filterIndexed { j, _ -> j != i }) } } }) { Text("Remove") }
            }
        }
    }
}

/**
 * H2 (design 5.3): the top only, seen from two spots on one line toward the object. The top is tapped in this photo and in a second photo the
 * person picks; the distance between the spots is typed in (GPS is shown only as a rough check). Saved on this photo, ESTIMATED.
 */
@Composable
private fun TwoSpotTool(c: AppContainer, record: CaptureRecord, taps: List<ImagePoint>, onClear: () -> Unit, units: UnitSystem) {
    val scope = rememberCoroutineScope()
    val snapshot by c.repository.state.collectAsStateWithLifecycle()
    var otherId by remember(record.captureId) { mutableStateOf<String?>(null) }
    var otherTaps by remember(otherId) { mutableStateOf(listOf<ImagePoint>()) }
    var baseText by remember { mutableStateOf("") }
    var baseSigmaText by remember { mutableStateOf("") }
    var riseText by remember { mutableStateOf("0") }
    var riseSigmaText by remember { mutableStateOf("") }
    var nearerLower by remember { mutableStateOf(false) }
    var camText by remember { mutableStateOf("") }
    var label by remember { mutableStateOf("") }
    var status by remember { mutableStateOf<String?>(null) }
    val imperial = units == UnitSystem.IMPERIAL
    val unit = if (imperial) "ft" else "m"; val toM = if (imperial) 0.3048 else 1.0
    fun num(t: String): Double? = t.trim().takeIf { it.isNotEmpty() }?.let { it.toDoubleOrNull()?.times(toM) ?: Double.NaN }

    Text("For a top whose base you cannot see. Take one photo of the top, walk straight toward (or away from) it, and take a second. " +
        "Measure the distance between the two spots (tape or paces). Tap the top here, pick the other photo, and tap the same top there.", fontSize = 12.sp)
    if (taps.isEmpty()) Text("Tap the top in this photo.", fontSize = 12.sp)
    val other = otherId?.let { id -> snapshot.records.firstOrNull { it.captureId == id } }
    if (other == null) {
        val candidates = remember(snapshot.records, record.captureId) {
            snapshot.records.filter { it.captureId != record.captureId && it.camera.horizontalFovDeg != null }
                .sortedBy { kotlin.math.abs(it.time.epochMs - record.time.epochMs) }.take(12)
        }
        Text(if (candidates.isEmpty()) "No other photo with a recorded field of view." else "Pick the other photo (closest in time first):", fontSize = 12.sp)
        candidates.forEach { p ->
            val apart = gpsApartM(record, p)?.let { ", ${Units.lengthLabel(it, units)} away by GPS" } ?: ""
            val mins = kotlin.math.abs(p.time.epochMs - record.time.epochMs) / 60_000
            TextButton({ otherId = p.captureId }) { Text("${p.originalFilename} (${mins} min apart$apart)", fontSize = 12.sp) }
        }
        status?.let { Text(it, color = MaterialTheme.colorScheme.secondary, fontSize = 12.sp) }
        return
    }
    Row {
        Text("Other photo: ${other.originalFilename}", fontSize = 12.sp, modifier = Modifier.weight(1f))
        TextButton({ otherId = null }) { Text("Change") }
    }
    val bmp by produceState<android.graphics.Bitmap?>(null, other.captureId) {
        value = withContext(Dispatchers.IO) { runCatching { ImageLoading.loadUpright(c.storage.original(c.repository.baseOf(other)), other.image.exifOrientation, 1600) }.getOrNull() }
    }
    bmp?.let { b ->
        Text("Tap the same top in the other photo:", fontSize = 12.sp)
        MeasurablePhoto(b, other, MeasureMode.TOP2, otherTaps, { otherTaps = listOf(it) }, { _, p -> otherTaps = listOf(p) })
    } ?: Text("Loading the other photo…", fontSize = 12.sp)

    val gps = gpsApartM(record, other)
    Num("Distance between the two spots ($unit)", baseText, Modifier.fillMaxWidth()) { baseText = it }
    gps?.let { Text("GPS puts them about ${Units.lengthLabel(it, units)} apart: only a rough check, GPS is not good enough for this distance.", fontSize = 12.sp) }
    Num("Distance uncertainty ± ($unit, optional)", baseSigmaText, Modifier.fillMaxWidth()) { baseSigmaText = it }
    Num("Height difference between the two camera spots ($unit, 0 if level)", riseText, Modifier.fillMaxWidth()) { riseText = it }
    Row {
        val accent = MaterialTheme.colorScheme.primary; val plain = MaterialTheme.colorScheme.onSurface
        TextButton({ nearerLower = false }) { Text("Nearer spot higher", color = if (!nearerLower) accent else plain, fontSize = 13.sp) }
        TextButton({ nearerLower = true }) { Text("Nearer spot lower", color = if (nearerLower) accent else plain, fontSize = 13.sp) }
    }
    Num("Height difference uncertainty ± ($unit, optional)", riseSigmaText, Modifier.fillMaxWidth()) { riseSigmaText = it }
    Num("Camera height above the ground at the nearer spot ($unit, optional)", camText, Modifier.fillMaxWidth()) { camText = it }

    val tA = taps.lastOrNull(); val tB = otherTaps.lastOrNull()
    if (tA == null || tB == null) { Text("Tap the top in both photos (${listOfNotNull(tA, tB).size}/2).", fontSize = 12.sp); return }
    val baseline = num(baseText)
    if (baseline == null) { Text("Enter the distance between the two spots.", fontSize = 12.sp); return }
    val (pa, whyA) = TwoSpotHeight.photoOf(record, tA.u, tA.v)
    val (pb, whyB) = TwoSpotHeight.photoOf(other, tB.u, tB.v)
    if (pa == null || pb == null) { listOfNotNull(whyA, whyB).forEach { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 12.sp) }; return }
    val outcome = TwoSpotHeight.estimate(pa, pb, baseline, num(baseSigmaText), (num(riseText) ?: 0.0) * (if (nearerLower) -1 else 1), num(riseSigmaText), num(camText))
    when (outcome) {
        is TwoSpotResult.Refused -> outcome.reasons.forEach { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 12.sp) }
        is TwoSpotResult.Ok -> {
            TwoSpotDetails(outcome.estimate, units)
            OutlinedTextField(label, { label = it }, label = { Text("Label (e.g. headframe top)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Button({
                scope.launch {
                    var recalibrated = false; val typed = label.trim()
                    runCatching { c.repository.update(record.captureId) { cur ->
                        // a recalibration since this screen opened makes the measurement stale: keep the record as it is
                        if (cur.calibration.offsets != record.calibration.offsets) { recalibrated = true; null }
                        else cur.copy(twoSpotHeights = cur.twoSpotHeights + outcome.estimate.copy(computedUtcIso = Instant.now().toString(), label = typed.ifEmpty { "top height ${cur.twoSpotHeights.size + 1}" }))
                    } }
                        .onSuccess { if (recalibrated) { status = "This photo was recalibrated; reopen it and measure again"; return@launch }; status = "Height saved to this photo (ESTIMATED)"; label = ""; onClear(); otherTaps = emptyList() }
                        .onFailure { status = "Save failed: ${it.message}" }
                }
            }) { Text("Save height") }
        }
    }
    status?.let { Text(it, color = MaterialTheme.colorScheme.secondary, fontSize = 12.sp) }
}

@Composable
private fun TwoSpotDetails(e: TwoSpotEstimate, units: UnitSystem) {
    Text(TwoSpotText.summary(e, units), fontFamily = FontFamily.Monospace, fontSize = 12.sp)
    if (e.defaultsUsed) Text(HeightText.DEFAULTS_BANNER, fontSize = 12.sp, color = MaterialTheme.colorScheme.tertiary)
    Text("What contributes (largest first):", fontSize = 12.sp)
    TwoSpotText.budgetLines(e, units).forEach { Text("• $it", fontSize = 12.sp) }
    e.flags.forEach { Text("⚠ $it", fontSize = 12.sp, color = MaterialTheme.colorScheme.tertiary) }
    Text("Assumes: " + e.assumptions.joinToString("; "), fontSize = 12.sp)
}

@Composable
private fun SavedTwoSpot(c: AppContainer, record: CaptureRecord, units: UnitSystem) {
    val scope = rememberCoroutineScope()
    val snapshot by c.repository.state.collectAsStateWithLifecycle()
    Text("Saved top heights from two photos (estimates):", fontSize = 12.sp)
    record.twoSpotHeights.forEachIndexed { i, h ->
        val otherId = if (h.near.captureId == record.captureId) h.far.captureId else h.near.captureId
        val stale = TwoSpotHeight.otherChanged(h, record.captureId, snapshot.records.firstOrNull { it.captureId == otherId })
        Column {
            Row {
                Text("${h.label ?: "top height"}: ${TwoSpotText.summary(h, units)}", fontSize = 12.sp, modifier = Modifier.weight(1f))
                TextButton({ scope.launch { c.repository.update(record.captureId) { cur -> cur.copy(twoSpotHeights = cur.twoSpotHeights.filterIndexed { j, _ -> j != i }) } } }) { Text("Remove") }
            }
            stale?.let { Text(it, fontSize = 12.sp, color = HudColors.Caution) }
        }
    }
}

/** GPS distance between two photos' positions, or null when either has none. Only a rough check: never used as the H2 baseline. */
private fun gpsApartM(a: CaptureRecord, b: CaptureRecord): Double? {
    val la = a.location.latitude ?: return null; val oa = a.location.longitude ?: return null
    val lb = b.location.latitude ?: return null; val ob = b.location.longitude ?: return null
    return Geo.distanceBearing(la, oa, lb, ob).first
}

/**
 * Makes [p] a find marker (keeps its uncertainty, the photo and the tapped pixel) and makes it the marker the live camera guides to.
 * Returns the line to show.
 */
internal fun startFind(c: AppContainer, record: CaptureRecord, p: TargetEstimate, arOn: Boolean): String {
    val name = p.label ?: "find"
    val m = c.markers.addFind(name, p.latitude, p.longitude, p.altitudeMslM,
        FindItAgain.note(record.originalFilename, p.uncertaintyM, p.method.name.lowercase().replace('_', ' ')),
        p.uncertaintyM, record.captureId, p.pixelU, p.pixelV)
    c.markers.setActive(m.id)
    val circle = FindItAgain.searchRadius95M(p.uncertaintyM)?.let { " (±${UncertaintyFormat.sigma(it)} m)" } ?: ""
    return "Guiding to $name: open the camera and follow the arrow to the search circle$circle." +
        if (arOn) "" else " Turn on AR spots in Settings › HUD to see the circle on the ground."
}

/**
 * Point, 2 photos: the same thing tapped in this photo and one taken from another spot. Tapping removes the aiming error of using each
 * photo's centre, so the fix is usually much tighter than a one-photo estimate (Reconcile.reconcileTapped).
 */
@Composable
private fun CrossFixTool(c: AppContainer, record: CaptureRecord, taps: List<ImagePoint>, onClear: () -> Unit, units: UnitSystem, arOn: Boolean) {
    val scope = rememberCoroutineScope()
    val snapshot by c.repository.state.collectAsStateWithLifecycle()
    var otherId by remember(record.captureId) { mutableStateOf<String?>(null) }
    var otherTaps by remember(otherId) { mutableStateOf(listOf<ImagePoint>()) }
    var label by remember { mutableStateOf("") }
    var status by remember { mutableStateOf<String?>(null) }

    Text("Take photos of the same thing from two spots well apart (the lines from the two spots should cross at a wide angle). " +
        "Tap it here, pick the other photo, and tap the same thing there.", fontSize = 12.sp)
    if (taps.isEmpty()) Text("Tap the thing in this photo.", fontSize = 12.sp)
    val other = otherId?.let { id -> snapshot.records.firstOrNull { it.captureId == id } }
    if (other == null) {
        val candidates = remember(snapshot.records, record.captureId) {
            snapshot.records.filter { it.captureId != record.captureId && it.camera.horizontalFovDeg != null &&
                it.orientation.trueBearingCorrectedDeg != null && it.location.latitude != null }
                .sortedBy { kotlin.math.abs(it.time.epochMs - record.time.epochMs) }.take(12)
        }
        Text(if (candidates.isEmpty()) "No other photo with a field of view, a true bearing and a position." else "Pick the other photo (closest in time first):", fontSize = 12.sp)
        candidates.forEach { p ->
            val apart = gpsApartM(record, p)?.let { ", ${Units.lengthLabel(it, units)} away by GPS" } ?: ""
            val mins = kotlin.math.abs(p.time.epochMs - record.time.epochMs) / 60_000
            TextButton({ otherId = p.captureId }) { Text("${p.originalFilename} (${mins} min apart$apart)", fontSize = 12.sp) }
        }
        status?.let { Text(it, color = MaterialTheme.colorScheme.secondary, fontSize = 12.sp) }
        return
    }
    Row {
        Text("Other photo: ${other.originalFilename}", fontSize = 12.sp, modifier = Modifier.weight(1f))
        TextButton({ otherId = null }) { Text("Change") }
    }
    val bmp by produceState<android.graphics.Bitmap?>(null, other.captureId) {
        value = withContext(Dispatchers.IO) { runCatching { ImageLoading.loadUpright(c.storage.original(c.repository.baseOf(other)), other.image.exifOrientation, 1600) }.getOrNull() }
    }
    bmp?.let { b ->
        Text("Tap the same thing in the other photo:", fontSize = 12.sp)
        MeasurablePhoto(b, other, MeasureMode.CROSS, otherTaps, { otherTaps = listOf(it) }, { _, p -> otherTaps = listOf(p) })
    } ?: Text("Loading the other photo…", fontSize = 12.sp)

    val tA = taps.lastOrNull(); val tB = otherTaps.lastOrNull()
    if (tA == null || tB == null) { Text("Tap the thing in both photos (${listOfNotNull(tA, tB).size}/2).", fontSize = 12.sp); return }
    val outcome = remember(record, other, tA, tB) {
        Reconcile.reconcileTapped(listOf(Reconcile.Tapped(record, tA.u, tA.v), Reconcile.Tapped(other, tB.u, tB.v)), computedUtcIso = Instant.now().toString())
    }
    when (outcome) {
        is ReconcileResult.Refused -> {
            Text(outcome.reason, color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
            outcome.inputs.mapNotNull { it.exclusion?.let { x -> "${it.observation.filename}: ${x.reason}" } }.forEach { Text(it, fontSize = 12.sp) }
        }
        is ReconcileResult.Ok -> {
            val e = outcome.estimate
            val sigma = e.ellipse1Sigma.semiMajor
            Text("${CoordFormat.decimal(e.latitude, e.longitude, 6)} (ESTIMATED)", fontFamily = FontFamily.Monospace, fontSize = 12.sp)
            Text(ReconcileText.summary(e), fontSize = 12.sp)
            FindItAgain.searchRadius95M(sigma)?.let { Text("Search circle ±${UncertaintyFormat.sigma(it)} m (95%)", fontSize = 12.sp) }
            ReconcileText.flagLines(e).forEach { Text(it, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            OutlinedTextField(label, { label = it }, label = { Text("Label (e.g. odd rock)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            fun estimate(fallback: String) = TargetEstimate(TargetMethodId.TRIANGULATION, e.latitude, e.longitude, e.height?.heightMslM,
                e.medianRangeM, e.medianRangeM, sigma, "ESTIMATED from points tapped on ${record.originalFilename} and ${other.originalFilename}",
                e.computedUtcIso, label.ifBlank { fallback }, tA.u, tA.v)
            fun save(find: Boolean) {
                val est = estimate(if (find) "find ${record.points.size + 1}" else "point ${record.points.size + 1}")
                scope.launch {
                    runCatching { c.repository.update(record.captureId) { cur -> cur.copy(points = cur.points + est) } }
                        .onSuccess { status = if (find) startFind(c, record, est, arOn) else "Point saved (ESTIMATED)"; label = ""; otherTaps = emptyList(); onClear() }
                        .onFailure { status = "Save failed: ${it.message}" }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button({ save(false) }) { Text("Save point") }
                TextButton({ save(true) }) { Text("Find it again") }
            }
        }
    }
    status?.let { Text(it, color = MaterialTheme.colorScheme.secondary, fontSize = 12.sp) }
}
