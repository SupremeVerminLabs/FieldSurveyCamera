package com.fieldsurvey.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.fieldsurvey.app.AppContainer
import com.fieldsurvey.app.settings.TargetMethod
import com.fieldsurvey.core.CaptureRecord
import com.fieldsurvey.core.CoordFormat
import com.fieldsurvey.core.RangeKind
import com.fieldsurvey.core.TargetEstimate
import com.fieldsurvey.core.TargetEstimator
import com.fieldsurvey.core.TargetResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.util.Locale

/** Post-capture crosshair target estimate for one photo. Saving attaches an ESTIMATE to the record; measured values never change. */
@Composable
fun TargetPanel(c: AppContainer, record: CaptureRecord) {
    val settings by c.settings.state.collectAsStateWithLifecycle()
    val repo by c.repository.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var method by remember { mutableStateOf<TargetMethod?>(settings.targetMethod) }      // null = triangulation
    var height by remember { mutableStateOf(String.format(Locale.ROOT, "%.2f", settings.cameraHeightM)) }
    var targetElev by remember { mutableStateOf(settings.knownTargetElevationM?.let { String.format(Locale.ROOT, "%.0f", it) } ?: "") }
    var other by remember { mutableStateOf<CaptureRecord?>(null) }
    var otherMenu by remember { mutableStateOf(false) }
    var result by remember(record.captureId) { mutableStateOf<TargetResult?>(null) }
    var busy by remember { mutableStateOf(false) }
    var manual by remember { mutableStateOf(false) }          // "Known distance": the user supplies the range, the app supplies the direction
    var rangeText by remember { mutableStateOf("") }
    var rangeKind by remember { mutableStateOf(RangeKind.HORIZONTAL) }
    var rangeSigma by remember { mutableStateOf("") }
    var status by remember { mutableStateOf<String?>(null) }

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Crosshair coordinates (estimate)", style = MaterialTheme.typography.titleSmall)
        Text("Estimates where the crosshair pointed, from the recorded bearing/elevation. Accuracy is limited mainly by the compass " +
            "(±3° ≈ ±50 m per km). Saved separately from the measurements and always labelled ESTIMATED.", fontSize = 12.sp)
        Row {
            TargetMethod.values().forEach { m -> TextButton({ manual = false; method = m; result = null }) { Text(shortLabel(m), color = if (!manual && method == m) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface, fontSize = 13.sp) } }
            TextButton({ manual = true; result = null }) { Text("Known distance", color = if (manual) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface, fontSize = 13.sp) }
            TextButton({ manual = false; method = null; result = null }) { Text("Triangulate", color = if (!manual && method == null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface, fontSize = 13.sp) }
        }
        if (manual) {
            Text("Use a distance you already know (a rangefinder, a map, pacing). The app adds the direction it measured. The distance is used exactly as you enter it and the result is saved as user-entered.", fontSize = 12.sp)
            Num("Distance (m)", rangeText) { rangeText = it; result = null }
            Row {
                TextButton({ rangeKind = RangeKind.HORIZONTAL; result = null }) { Text("Horizontal", color = if (rangeKind == RangeKind.HORIZONTAL) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface, fontSize = 13.sp) }
                TextButton({ rangeKind = RangeKind.SLANT; result = null }) { Text("Slant (line of sight)", color = if (rangeKind == RangeKind.SLANT) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface, fontSize = 13.sp) }
            }
            Num("Distance uncertainty ± (m, optional)", rangeSigma) { rangeSigma = it; result = null }
        } else when (method) {
            TargetMethod.GROUND, TargetMethod.TERRAIN -> Num("Camera height above ground (m)", height) { height = it }
            TargetMethod.KNOWN_ELEVATION -> Num("Target elevation (m above sea level, e.g. from a topo map)", targetElev) { targetElev = it }
            null -> {
                val candidates = repo.records.filter { it.captureId != record.captureId && TargetEstimator.observationOf(it) != null }.sortedByDescending { it.time.epochMs }
                Text("Pick a second photo of the same feature taken from a different spot (ideally 30°+ apart in bearing).", fontSize = 12.sp)
                TextButton({ otherMenu = true }) { Text(other?.let { "With: ${it.user.title ?: it.originalFilename}" } ?: "Choose second photo…") }
                DropdownMenu(otherMenu, { otherMenu = false }) {
                    if (candidates.isEmpty()) DropdownMenuItem(text = { Text("No other photo with position + true bearing") }, onClick = { otherMenu = false })
                    candidates.take(60).forEach { r -> DropdownMenuItem(text = { Text("${r.user.title ?: r.originalFilename} · ${summaryLine(r)}") }, onClick = { other = r; otherMenu = false }) }
                }
            }
        }
        if (!manual && method == TargetMethod.TERRAIN) Text("Terrain tiles imported: ${c.targets.tileNames().size} (Settings › Crosshair coordinates)", fontSize = 12.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(enabled = !busy, onClick = {
                busy = true
                scope.launch {
                    result = withContext(Dispatchers.Default) {
                        val m = method
                        if (manual) c.targets.manualRange(record, rangeText.trim().toDoubleOrNull() ?: Double.NaN, rangeKind,
                            rangeSigma.trim().let { s -> if (s.isEmpty()) null else s.toDoubleOrNull() ?: Double.NaN })
                        else if (m == null) other?.let { c.targets.triangulate(record, it) } ?: TargetResult.NotApplicable("Choose a second photo first")
                        else c.targets.estimate(record, m, height.toDoubleOrNull() ?: settings.cameraHeightM, targetElev.toDoubleOrNull())
                    }
                    busy = false
                    height.toDoubleOrNull()?.let { h -> c.settings.update { it.copy(cameraHeightM = h) } }
                    targetElev.toDoubleOrNull()?.let { e -> c.settings.update { it.copy(knownTargetElevationM = e) } }
                }
            }) { Text(if (busy) "Computing…" else "Estimate") }
            record.target?.let { t -> TextButton({ c.markers.add(record.user.title ?: "Target", t.latitude, t.longitude, t.altitudeMslM, "estimated from ${record.originalFilename}", "photo"); status = "Added as marker" }) { Text("Add as marker") } }
            if (record.target != null) TextButton({
                scope.launch { runCatchingCancellable { c.repository.update(record.captureId) { it.copy(target = null) } }.onSuccess { status = "Estimate removed from record" } }
            }) { Text("Remove saved estimate") }
        }
        when (val r = result) {
            is TargetResult.NotApplicable -> Text(r.reason, color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
            is TargetResult.Ok -> {
                Text(describe(r.estimate), fontFamily = FontFamily.Monospace, fontSize = 12.sp)
                Button({
                    scope.launch {
                        val est = r.estimate.copy(computedUtcIso = Instant.now().toString())
                        runCatching { c.repository.update(record.captureId) { it.copy(target = est) } }
                            .onSuccess { status = "Estimate saved to the record (exports include it as ESTIMATED)" }.onFailure { status = "Save failed: ${it.message}" }
                    }
                }) { Text("Save estimate to record") }
            }
            null -> Unit
        }
        status?.let { Text(it, color = MaterialTheme.colorScheme.secondary, fontSize = 12.sp) }
    }
}

internal fun shortLabel(m: TargetMethod) = when (m) { TargetMethod.GROUND -> "Ground"; TargetMethod.KNOWN_ELEVATION -> "Known elev."; TargetMethod.TERRAIN -> "Terrain" }

internal fun describe(t: TargetEstimate): String = buildString {
    appendLine("ESTIMATED ${CoordFormat.decimal(t.latitude, t.longitude)}")
    appendLine("±${Math.round(t.uncertaintyM)} m   range ${Math.round(t.horizontalRangeM)} m" + (t.altitudeMslM?.let { "   alt ${Math.round(it)} m MSL" } ?: ""))
    append(t.note)
}

@Composable
private fun Num(label: String, value: String, onChange: (String) -> Unit) {
    OutlinedTextField(value, onChange, label = { Text(label, fontSize = 12.sp) }, singleLine = true, modifier = Modifier.fillMaxWidth(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
}
