package com.fieldsurvey.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.fieldsurvey.app.AppContainer
import com.fieldsurvey.app.export.ExportKind
import com.fieldsurvey.app.overlay.OverlayOutcome
import com.fieldsurvey.app.overlay.OverlayRenderer
import com.fieldsurvey.core.CalibrationOffsets
import com.fieldsurvey.core.CaptureRecord
import com.fieldsurvey.core.UserSection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

@Composable
fun DetailScreen(c: AppContainer, record: CaptureRecord, onBack: () -> Unit, onRepeat: (CaptureRecord) -> Unit = {}) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val settings by c.settings.state.collectAsStateWithLifecycle()
    val exports = rememberExportActions(c)
    val base = c.repository.baseOf(record)

    var presetName by remember { mutableStateOf(c.settings.current.hudStyle) }
    var presetMenu by remember { mutableStateOf(false) }
    var title by remember(record.captureId) { mutableStateOf(record.user.title ?: "") }
    var notes by remember(record.captureId) { mutableStateOf(record.user.notes ?: "") }
    var project by remember(record.captureId) { mutableStateOf(record.user.project ?: "") }
    var photoNo by remember(record.captureId) { mutableStateOf(record.user.photoNumber?.toString() ?: "") }
    var jobNo by remember(record.captureId) { mutableStateOf(record.user.jobNumber ?: "") }
    var surveyor by remember(record.captureId) { mutableStateOf(record.user.surveyor ?: "") }
    var organization by remember(record.captureId) { mutableStateOf(record.user.organization ?: "") }
    var calH by remember(record.calibration.offsets) { mutableStateOf(fmt(record.calibration.offsets.headingDeg)) }
    var calE by remember(record.calibration.offsets) { mutableStateOf(fmt(record.calibration.offsets.elevationDeg)) }
    var calR by remember(record.calibration.offsets) { mutableStateOf(fmt(record.calibration.offsets.rollDeg)) }
    var status by remember { mutableStateOf<String?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }
    var overlayVersion by remember { mutableStateOf(0) }
    var measureMode by remember { mutableStateOf(MeasureMode.OFF) }
    val detailScroll = rememberScrollState()
    var taps by remember(record.captureId) { mutableStateOf(listOf<ImagePoint>()) }
    var pendingMic by remember { mutableStateOf<(() -> Unit)?>(null) }
    val micLauncher = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) pendingMic?.invoke() else status = "Microphone permission is needed for voice notes"
        pendingMic = null
    }
    val requestMic: (() -> Unit) -> Unit = { action ->
        if (androidx.core.content.ContextCompat.checkSelfPermission(ctx, android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED) action()
        else { pendingMic = action; micLauncher.launch(android.Manifest.permission.RECORD_AUDIO) }
    }

    val config = settings.displayed(settings.overlayByName(presetName))
    // the style as it applies to this photo (its own element set, if it has one)
    val effective = com.fieldsurvey.core.HudElements.effective(record, config)
    val markersNow by c.markers.markers.collectAsStateWithLifecycle()
    val preview by produceState<android.graphics.Bitmap?>(null, record, presetName, overlayVersion, markersNow, settings.unitSystem) {
        value = withContext(Dispatchers.IO) {
            val f = c.storage.original(base)
            if (effective.isOriginal) ImageLoading.loadUpright(f, record.image.exifOrientation, 1600)
            else OverlayRenderer.renderPreview(f, record, config, 1600, c.overlays.extras())
        }
    }

    Surface {
        Column(Modifier.safeDrawingPadding().padding(8.dp).verticalScroll(detailScroll), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onBack) { Text("Back") }
                TextButton({ confirmDelete = true }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
                Button({ onRepeat(c.repository.find(record.captureId) ?: record) }) { Text("Repeat this photo") }
            }
            record.repeat?.let { r ->
                Text("Repeat of ${r.referenceFilename} (${r.alignmentMethod} alignment)", fontSize = 12.sp, color = MaterialTheme.colorScheme.secondary)
            }
            val spot = remember(record.captureId) { com.fieldsurvey.core.PhotoPin.from(record) }
            TextButton({
                spot?.let { sp ->
                    val r = c.markers.pinPhotoSpot(sp)
                    val msg = if (r.alreadyExisted) "This spot is already a marker (\"${r.marker.name}\"). Open Pins to guide to it" else "Pinned \"${r.marker.name}\". Open Pins and tap Guide to walk back to it"
                    status = msg; Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show()
                }
            }, enabled = spot != null, modifier = Modifier.testTag("pin_spot")) { Text(if (spot != null) "Pin this spot (camera position)" else "No camera position saved: cannot pin") }
            preview?.let { bmp ->
                MeasurablePhoto(bmp, record, measureMode, taps, { p -> taps = if (measureMode == MeasureMode.SIZE || measureMode == MeasureMode.HEIGHT) (taps + p).takeLast(2) else listOf(p) },
                    { i, p -> taps = taps.toMutableList().also { l -> if (i in l.indices) l[i] = p } })
            }
                ?: Text(if (c.storage.original(base).exists()) "Loading image…" else "Original image file is missing", fontSize = 12.sp)

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Column {
                    TextButton({ presetMenu = true }) { Text("Overlay preview: $presetName") }
                    DropdownMenu(presetMenu, { presetMenu = false }) {
                        settings.allOverlays.forEach { o -> DropdownMenuItem(text = { Text(o.name) }, onClick = { presetName = o.name; presetMenu = false }) }
                    }
                }
                TextButton(
                    enabled = !effective.isOriginal,
                    onClick = {
                        scope.launch {
                            val r = withContext(Dispatchers.IO) { c.overlays.render(base, record, config) }
                            status = when (r) { is OverlayOutcome.Ok -> "Wrote ${base}_HUD.jpg (original untouched)"; is OverlayOutcome.Failed -> "Overlay failed: ${r.message}" }
                            overlayVersion++
                        }
                    },
                ) { Text("Save HUD copy") }
            }
            Text("Preview is for viewing only. 'Save HUD copy' writes a new _HUD.jpg; the original image is never altered by overlays.", fontSize = 12.sp)
            run {
                fun saveUser(msg: String, f: (com.fieldsurvey.core.UserSection) -> com.fieldsurvey.core.UserSection) = scope.launch {
                    val cur = c.repository.find(record.captureId) ?: record
                    runCatching { c.repository.save(cur.copy(user = f(cur.user))) }
                        .onSuccess { status = msg }.onFailure { status = "Save failed: ${it.message}" }
                }
                val after = " Tap Save HUD copy to update its _HUD.jpg"
                var elementsOpen by remember(record.captureId) { mutableStateOf(false) }
                val ownElements = record.user.hudElements != null
                TextButton({ elementsOpen = !elementsOpen }, modifier = Modifier.testTag("hud_elements_toggle")) {
                    Text((if (elementsOpen) "▾ " else "▸ ") + "HUD elements for this photo" + if (ownElements) " (custom)" else " (from style $presetName)")
                }
                if (elementsOpen) {
                    val current = record.user.hudElements ?: com.fieldsurvey.core.HudElements.of(config)
                    HudElementsEditor(current) { next -> saveUser("HUD elements saved for this photo.$after") { it.copy(hudElements = next) } }
                    if (ownElements) TextButton({ saveUser("HUD elements back to the style.$after") { it.copy(hudElements = null) } }) { Text("Use the style's elements") }
                    Text("Compass tape, horizon, ladder and pins are calculated from this photo's saved bearing, elevation, roll, field of view, position and time, " +
                        "with your current markers and AR range limits. Sun, Moon and planets are labelled (calc). The original image is never changed.", fontSize = 12.sp)
                }
                if (!effective.isOriginal) {
                    var orderOpen by remember(record.captureId) { mutableStateOf(false) }
                    val custom = record.user.hudOrder != null
                    TextButton({ orderOpen = !orderOpen }, modifier = Modifier.testTag("hud_order_toggle")) {
                        Text((if (orderOpen) "▾ " else "▸ ") + "HUD line order for this photo" + if (custom) " (custom)" else " (style default)")
                    }
                    if (orderOpen) {
                        HudOrderEditor(record.user.hudOrder ?: config.fieldOrder, com.fieldsurvey.core.HudOrder.shownFields(effective)) { next ->
                            saveUser("Line order saved for this photo.$after") { it.copy(hudOrder = next) }
                        }
                        if (custom) TextButton({ saveUser("Line order back to the style default.$after") { it.copy(hudOrder = null) } }) { Text("Use the style's order") }
                        Text("Stored in this photo's record as a display preference only; measurements are unchanged.", fontSize = 12.sp)
                    }
                }
            }
            status?.let { Text(it, color = MaterialTheme.colorScheme.secondary, fontSize = 12.sp) }

            MeasurePanel(c, record, measureMode, { measureMode = it }, taps, onClear = { taps = emptyList() })
            AiPanel(c, record) { p, label ->
                measureMode = MeasureMode.POINT; taps = listOf(p)
                status = "Located \"$label\" on the photo: see the cross and the bearing under it"
                scope.launch { detailScroll.animateScrollTo(0) }
            }
            FeatureSection(c, record)
            TagsAndVoice(c, record, requestMic)
            CameraInfoPanel(record)
            ViewDiagram(record)
            Text(RecordText.describe(record), fontFamily = FontFamily.Monospace, fontSize = 12.sp, lineHeight = 14.sp)
            TextButton({
                (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("capture metadata", RecordText.describe(record)))
                Toast.makeText(ctx, "Metadata copied", Toast.LENGTH_SHORT).show()
            }) { Text("Copy metadata as text") }

            Text("Title, notes, project, survey info", style = MaterialTheme.typography.titleSmall)
            OutlinedTextField(title, { title = it }, label = { Text("Title") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(project, { project = it }, label = { Text("Project") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(notes, { notes = it }, label = { Text("Notes") }, modifier = Modifier.fillMaxWidth())
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(photoNo, { v -> photoNo = v.filter { it.isDigit() }.take(6) }, label = { Text("Photo number") }, singleLine = true,
                    prefix = { Text("P-") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.weight(1f))
                OutlinedTextField(jobNo, { jobNo = it }, label = { Text("Job number") }, singleLine = true, modifier = Modifier.weight(1f))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(surveyor, { surveyor = it }, label = { Text("Surveyor") }, singleLine = true, modifier = Modifier.weight(1f))
                OutlinedTextField(organization, { organization = it }, label = { Text("Organisation") }, singleLine = true, modifier = Modifier.weight(1f))
            }
            Button({
                scope.launch {
                    val cur = c.repository.find(record.captureId) ?: record
                    val texted = cur.withText(title.takeIf { it.isNotBlank() }, notes.takeIf { it.isNotBlank() }, project.takeIf { it.isNotBlank() })
                    val updated = texted.copy(user = texted.user.copy(
                        photoNumber = photoNo.toIntOrNull()?.takeIf { it > 0 },
                        jobNumber = jobNo.trim().takeIf { it.isNotEmpty() }, surveyor = surveyor.trim().takeIf { it.isNotEmpty() },
                        organization = organization.trim().takeIf { it.isNotEmpty() }))
                    // a typed number already used in this project is allowed (it may be on purpose) but called out
                    val clash = updated.user.photoNumber?.takeIf { n -> c.repository.state.value.records.any { o ->
                        o.captureId != updated.captureId && o.user.photoNumber == n &&
                            com.fieldsurvey.core.PhotoNumbers.projectKey(o.user.project) == com.fieldsurvey.core.PhotoNumbers.projectKey(updated.user.project) } }
                    runCatching { c.repository.save(updated) }
                        .onSuccess { status = if (clash != null) "Saved. ${com.fieldsurvey.core.PhotoNumbers.label(clash)} is also used by another photo in this project." else "Saved" }
                        .onFailure { status = "Save failed: ${it.message}" }
                }
            }) { Text("Save text fields") }

            Text("Calibration offsets (degrees) for THIS photo", style = MaterialTheme.typography.titleSmall)
            Text("Raw sensor values are kept; only the corrected values change. The JPEG's embedded EXIF direction is not rewritten — the JSON record is authoritative.", fontSize = 12.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                NumField("Heading", calH, Modifier.weight(1f)) { calH = it }
                NumField("Elevation", calE, Modifier.weight(1f)) { calE = it }
                NumField("Roll", calR, Modifier.weight(1f)) { calR = it }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button({
                    val h = calH.toDoubleOrNull(); val e = calE.toDoubleOrNull(); val r = calR.toDoubleOrNull()
                    if (h == null || e == null || r == null) { status = "Offsets must be numbers"; return@Button }
                    scope.launch {
                        runCatching { c.repository.save((c.repository.find(record.captureId) ?: record).recalibrated(CalibrationOffsets(h, e, r))) }
                            .onSuccess { status = "Recalibrated (raw values unchanged)" }.onFailure { status = "Save failed: ${it.message}" }
                    }
                }) { Text("Apply offsets") }
                TextButton({
                    scope.launch { val cur = c.repository.find(record.captureId) ?: record; runCatchingCancellable { c.repository.save(cur.recalibrated(cur.calibration.offsetsAtCapture)) }.onSuccess { status = "Reverted to capture-time offsets" } }
                }) { Text("Revert to capture-time") }
            }

            if (settings.targetEstimation) TargetPanel(c, record)
            else Text("Crosshair coordinates are off (Settings › Crosshair coordinates).", fontSize = 12.sp)

            Text("Export this capture", style = MaterialTheme.typography.titleSmall)
            val one = listOf(record)
            var surveyPdf by remember { mutableStateOf(false) }
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Survey PDF (one sheet)", modifier = Modifier.padding(top = 12.dp).weight(1f), fontSize = 13.sp)
                TextButton({ surveyPdf = true }, modifier = Modifier.testTag("detail_survey_pdf")) { Text("Make PDF…") }
            }
            if (surveyPdf) SurveyPdfDialog(c, one) { surveyPdf = false }
            ExportRow("Original JPEG", ExportKind.ORIGINAL, one, exports)
            if (c.storage.overlay(base).exists()) ExportRow("HUD copy", ExportKind.OVERLAY, one, exports)
            ExportRow("JSON record", ExportKind.JSON, one, exports)
            ExportRow("CSV (1 row)", ExportKind.CSV, one, exports)
            ExportRow("GeoJSON", ExportKind.GEOJSON, one, exports)
            ExportRow("ZIP bundle", ExportKind.ZIP, one, exports)
            ExportRow("Google Earth KMZ (photo in 3D)", ExportKind.KMZ, one, exports)
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete this capture?") },
            text = { Text("Removes the photo, its record, HUD copy, voice note and AI result from this app's storage. Archive copies and exports are not touched.") },
            confirmButton = { TextButton({ confirmDelete = false; scope.launch { c.repository.delete(listOf(record)); onBack() } }) { Text("Delete") } },
            dismissButton = { TextButton({ confirmDelete = false }) { Text("Cancel") } },
        )
    }
}

private fun fmt(v: Double) = String.format(Locale.ROOT, "%.2f", v)

@Composable
private fun NumField(label: String, value: String, modifier: Modifier, onChange: (String) -> Unit) {
    OutlinedTextField(value, onChange, label = { Text(label) }, singleLine = true, modifier = modifier,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
}

@Composable
private fun ExportRow(label: String, kind: ExportKind, records: List<CaptureRecord>, exports: ExportActions) {
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, modifier = Modifier.padding(top = 12.dp).weight(1f), fontSize = 13.sp)
        TextButton({ exports.share(kind, records, true) }) { Text("Share") }
        TextButton({ exports.saveAs(kind, records, true) }) { Text("Save as…") }
    }
}
