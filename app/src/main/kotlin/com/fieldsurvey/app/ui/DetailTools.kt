package com.fieldsurvey.app.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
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
import com.fieldsurvey.core.ViewGeometry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.util.Locale
import kotlin.math.cos
import kotlin.math.sin

/** Upright-image coordinates: u = -1 (left) .. 1 (right), v = -1 (bottom) .. 1 (top). */
data class ImagePoint(val u: Double, val v: Double)

enum class MeasureMode(val label: String) { OFF("Off"), POINT("Point"), SIZE("Size / distance"), HEIGHT("Height") }

private fun f1(v: Double) = String.format(Locale.ROOT, "%.1f", v)

/** The photo, with tap handling in image coordinates and markers for tapped / saved points. */
@Composable
fun MeasurablePhoto(bitmap: Bitmap, record: CaptureRecord, mode: MeasureMode, taps: List<ImagePoint>, onTap: (ImagePoint) -> Unit) {
    val aspect = bitmap.width.toFloat() / bitmap.height
    Box(Modifier.fillMaxWidth().heightIn(max = 460.dp).aspectRatio(aspect, matchHeightConstraintsFirst = true)) {
        Image(bitmap.asImageBitmap(), record.originalFilename, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
        Canvas(Modifier.fillMaxSize().pointerInput(mode) {
            if (mode != MeasureMode.OFF) detectTapGestures { o ->
                val u = (o.x / size.width) * 2.0 - 1.0; val v = 1.0 - (o.y / size.height) * 2.0
                if (u in -1.0..1.0 && v in -1.0..1.0) onTap(ImagePoint(u, v))
            }
        }) {
            fun pos(p: ImagePoint) = Offset(((p.u + 1) / 2 * size.width).toFloat(), ((1 - p.v) / 2 * size.height).toFloat())
            record.points.forEach { pt ->
                val u = pt.pixelU; val v = pt.pixelV
                if (u != null && v != null) { val o = pos(ImagePoint(u, v)); drawCircle(Color(0xFF8BE0A0), 10f, o, style = Stroke(3f)); label(pt.label ?: "point", o.x + 14f, o.y - 10f, Color(0xFF8BE0A0)) }
            }
            taps.forEach { p -> val o = pos(p); drawLine(HudColors.Accent, o.copy(x = o.x - 18f), o.copy(x = o.x + 18f), 3f); drawLine(HudColors.Accent, o.copy(y = o.y - 18f), o.copy(y = o.y + 18f), 3f) }
            if ((mode == MeasureMode.SIZE || mode == MeasureMode.HEIGHT) && taps.size == 2) drawLine(HudColors.Accent, pos(taps[0]), pos(taps[1]), 2.5f)
        }
    }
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
        if (h == null) Text("Field of view was not recorded for this photo (older build), so only the centre line is drawn.", fontSize = 11.sp)
        Canvas(Modifier.fillMaxWidth().height(170.dp)) {
            val w = size.width; val ht = size.height
            val grid = Color(0x55FFFFFF); val col = HudColors.Accent
            // top view (left half)
            val c1 = Offset(w * 0.25f, ht * 0.55f); val r1 = ht * 0.42f
            drawCircle(grid, r1, c1, style = Stroke(1.5f))
            drawLine(grid, c1, Offset(c1.x, c1.y - r1), 1.5f); label("N", c1.x - 8f, c1.y - r1 - 6f, Color.White, 26f)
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
    var knownDist by remember { mutableStateOf(record.target?.horizontalRangeM?.let { String.format(Locale.ROOT, "%.0f", it) } ?: "") }
    var status by remember { mutableStateOf<String?>(null) }

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Measure on photo", style = MaterialTheme.typography.titleSmall)
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            MeasureMode.values().forEach { m -> TextButton({ onMode(m); onClear() }) { Text(m.label, color = if (m == mode) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface) } }
        }
        if (mode == MeasureMode.OFF) { Text("Point: tap anything in the photo to get its bearing, elevation and estimated coordinates. Size: tap two ends of an object. Height: tap the base and the top of an object.", fontSize = 11.sp); return@Column }
        if (record.camera.horizontalFovDeg == null) { Text("This photo has no recorded field of view (taken with an older build), so points cannot be measured.", fontSize = 12.sp); return@Column }
        val dirs = taps.mapNotNull { ViewGeometry.forRecord(record, it.u, it.v) }
        if (mode != MeasureMode.HEIGHT && taps.isNotEmpty() && dirs.size < taps.size) Text("This photo has no measured true bearing, so tapped points have no direction.", fontSize = 12.sp)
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
                                    val cur = c.repository.find(record.captureId) ?: record
                                    runCatching { c.repository.save(cur.copy(points = cur.points + est)) }
                                        .onSuccess { status = "Point saved (ESTIMATED)"; label = ""; onClear() }.onFailure { status = "Save failed: ${it.message}" }
                                }
                            }) { Text("Save point") }
                        }
                        null -> Text("Method and inputs (camera height, target elevation, terrain tiles) come from Settings › Crosshair coordinates.", fontSize = 11.sp)
                    }
                }
            }
            MeasureMode.SIZE -> {
                if (dirs.size < 2) Text("Tap both ends of the object (${dirs.size}/2).", fontSize = 12.sp) else {
                    val ang = Stadia.angleBetweenDeg(dirs[0].first, dirs[0].second, dirs[1].first, dirs[1].second)
                    Text("Angular size ${String.format(Locale.ROOT, "%.2f", ang)}° (${String.format(Locale.ROOT, "%.1f", ang / Stadia.MIL_DEG)} mil)", fontFamily = FontFamily.Monospace, fontSize = 12.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Num("Known size (m)", knownSize, Modifier.weight(1f)) { knownSize = it }
                        Num("Known distance (m)", knownDist, Modifier.weight(1f)) { knownDist = it }
                    }
                    knownSize.toDoubleOrNull()?.let { s -> Text("→ distance ≈ ${String.format(Locale.ROOT, "%.1f", Stadia.distanceM(s, ang))} m (object assumed square-on)", fontSize = 12.sp) }
                    knownDist.toDoubleOrNull()?.let { d -> Text("→ size ≈ ${String.format(Locale.ROOT, "%.2f", Stadia.sizeM(d, ang))} m", fontSize = 12.sp) }
                }
            }
            MeasureMode.HEIGHT -> HeightTool(c, record, taps, onClear)
            MeasureMode.OFF -> Unit
        }
        if (record.heights.isNotEmpty()) SavedHeights(c, record)
        if (record.points.isNotEmpty()) {
            Text("Saved points (estimates):", fontSize = 12.sp)
            record.points.forEachIndexed { i, p ->
                Row {
                    Text("${p.label ?: "point"}: ${CoordFormat.decimal(p.latitude, p.longitude, 6)} ±${Math.round(p.uncertaintyM)} m", fontSize = 12.sp, modifier = Modifier.weight(1f))
                    TextButton({ c.markers.add(p.label ?: "point", p.latitude, p.longitude, p.altitudeMslM, "estimated from ${record.originalFilename}", "photo"); status = "Added marker ${p.label ?: "point"}" }) { Text("Marker") }
                    TextButton({ scope.launch { val cur = c.repository.find(record.captureId) ?: record; c.repository.save(cur.copy(points = cur.points.filterIndexed { j, _ -> j != i })) } }) { Text("Remove") }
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
                        val cur = c.repository.find(record.captureId) ?: record
                        val tags = if (on) cur.user.tags - t else cur.user.tags + t
                        c.repository.save(cur.copy(user = cur.user.copy(tags = tags)))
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
                            scope.launch { val cur = c.repository.find(record.captureId) ?: record; c.repository.save(cur.copy(user = cur.user.copy(tags = (cur.user.tags + t).distinct()))) }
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
            Text("Model ${res.model ?: "?"}, ${res.createdUtc ?: ""}", fontSize = 10.sp)
        }
    }
}


/** Height of an object from one photo: tap its base and top, then give a distance (yours, or from the camera height over level ground). */
@Composable
private fun HeightTool(c: AppContainer, record: CaptureRecord, taps: List<ImagePoint>, onClear: () -> Unit) {
    val settings by c.settings.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var useGround by remember { mutableStateOf(false) }
    var distText by remember { mutableStateOf("") }
    var kind by remember { mutableStateOf(RangeKind.HORIZONTAL) }
    var sigmaText by remember { mutableStateOf("") }
    var camText by remember { mutableStateOf(String.format(Locale.ROOT, "%.2f", settings.cameraHeightM)) }
    var label by remember { mutableStateOf("") }
    var status by remember { mutableStateOf<String?>(null) }
    val accent = MaterialTheme.colorScheme.primary; val plain = MaterialTheme.colorScheme.onSurface

    Text("Tap the base of the object, then its top, in the same photo. The compass is not used: the height comes from the two angles and one distance.", fontSize = 11.sp)
    if (taps.size < 2) { Text("Tap the base and the top (${taps.size}/2).", fontSize = 12.sp); return }
    Row {
        TextButton({ useGround = false }) { Text("My distance", color = if (!useGround) accent else plain, fontSize = 13.sp) }
        TextButton({ useGround = true }) { Text("From camera height", color = if (useGround) accent else plain, fontSize = 13.sp) }
    }
    if (!useGround) {
        Text("A distance you measured or read (rangefinder, tape, map), to the BASE of the object. Preferred: it needs no assumptions about the ground.", fontSize = 11.sp)
        Num("Distance to the base (m)", distText, Modifier.fillMaxWidth()) { distText = it }
        Row {
            TextButton({ kind = RangeKind.HORIZONTAL }) { Text("Horizontal", color = if (kind == RangeKind.HORIZONTAL) accent else plain, fontSize = 13.sp) }
            TextButton({ kind = RangeKind.SLANT }) { Text("Slant (line of sight)", color = if (kind == RangeKind.SLANT) accent else plain, fontSize = 13.sp) }
        }
        Num("Distance uncertainty ± (m, optional)", sigmaText, Modifier.fillMaxWidth()) { sigmaText = it }
    } else {
        Text("Assumes level ground between you and the base. Very sensitive to the camera height and to a shallow angle down to the base; the app refuses when that is too uncertain.", fontSize = 11.sp)
        Num("Camera height above the ground (m)", camText, Modifier.fillMaxWidth()) { camText = it }
    }
    // the lower of the two taps in the picture is taken as the base
    val (base, top) = taps.sortedBy { it.v }.let { it[0] to it[1] }
    val distance: HeightDistance? = if (useGround) camText.toDoubleOrNull()?.let { HeightDistance.GroundPlane(it) }
        else distText.trim().toDoubleOrNull()?.let { d -> HeightDistance.UserEntered(d, kind, sigmaText.trim().let { s -> if (s.isEmpty()) null else s.toDoubleOrNull() ?: Double.NaN }) }
    val outcome: HeightResult? = distance?.let { PhotoHeight.estimate(record, base.u, base.v, top.u, top.v, it) }
    if (distance == null) Text("Enter ${if (useGround) "the camera height" else "a distance"} as a number.", fontSize = 12.sp)
    when (outcome) {
        is HeightResult.Refused -> outcome.reasons.forEach { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 12.sp) }
        is HeightResult.Ok -> {
            HeightDetails(outcome.estimate)
            OutlinedTextField(label, { label = it }, label = { Text("Label (e.g. tower height)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Button({
                scope.launch {
                    val cur = c.repository.find(record.captureId) ?: record
                    if (cur.calibration.offsets != record.calibration.offsets) { status = "This photo was recalibrated; reopen it and measure again"; return@launch }
                    val est = outcome.estimate.copy(computedUtcIso = Instant.now().toString(), label = label.trim().ifEmpty { "height ${cur.heights.size + 1}" })
                    runCatching { c.repository.save(cur.copy(heights = cur.heights + est)) }
                        .onSuccess { status = "Height saved to the photo (ESTIMATED)"; label = ""; onClear(); if (useGround) camText.toDoubleOrNull()?.let { h -> c.settings.update { it.copy(cameraHeightM = h) } } }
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
private fun HeightDetails(e: HeightEstimate) {
    Text(HeightText.summary(e), fontFamily = FontFamily.Monospace, fontSize = 12.sp)
    HeightText.banner(e)?.let { Text(it, fontSize = 11.sp, color = MaterialTheme.colorScheme.tertiary) }
    Text("What contributes (largest first):", fontSize = 11.sp)
    HeightText.budgetLines(e).forEach { Text("• $it", fontSize = 11.sp) }
    e.flags.forEach { Text("⚠ $it", fontSize = 11.sp, color = MaterialTheme.colorScheme.tertiary) }
    Text("Assumes: " + e.assumptions.joinToString("; "), fontSize = 11.sp)
}

@Composable
private fun SavedHeights(c: AppContainer, record: CaptureRecord) {
    val scope = rememberCoroutineScope()
    Text("Saved heights (estimates):", fontSize = 12.sp)
    record.heights.forEachIndexed { i, h ->
        Column {
            Row {
                Text("${h.label ?: "height"}: ${HeightText.summary(h)}", fontSize = 12.sp, modifier = Modifier.weight(1f))
                TextButton({ scope.launch { val cur = c.repository.find(record.captureId) ?: record; c.repository.save(cur.copy(heights = cur.heights.filterIndexed { j, _ -> j != i })) } }) { Text("Remove") }
            }
        }
    }
}
