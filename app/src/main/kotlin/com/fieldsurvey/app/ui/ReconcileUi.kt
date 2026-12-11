package com.fieldsurvey.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.fieldsurvey.app.AppContainer
import com.fieldsurvey.app.BuildConfig
import com.fieldsurvey.core.CaptureRecord
import com.fieldsurvey.core.Feature
import com.fieldsurvey.core.FeatureSize
import com.fieldsurvey.core.Reconcile
import com.fieldsurvey.core.ReconcileEstimate
import com.fieldsurvey.core.ReconcileOverrides
import com.fieldsurvey.core.ReconcileResult
import com.fieldsurvey.core.ReconcileStale
import com.fieldsurvey.core.ReconcileText
import com.fieldsurvey.core.StoredReconcile
import com.fieldsurvey.core.UnitSystem
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.Instant
import java.util.UUID

private const val DEFAULTS_BANNER = "Uncertainty uses default sensor assumptions, not validated on this phone."

/**
 * Photo-detail section: combine the bearings of a feature's photos into one ESTIMATED position, save it with the feature, and review earlier
 * results. A saved result is never recomputed silently: when an input photo changes it is shown as STALE (and drawn grey on the map).
 */
@Composable
fun ReconcileSection(c: AppContainer, feature: Feature, photos: List<CaptureRecord>) {
    var open by remember { mutableStateOf(false) }
    var viewing by remember { mutableStateOf<StoredReconcile?>(null) }
    val units = c.settings.state.collectAsStateWithLifecycle().value.unitSystem
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Position from several photos", style = MaterialTheme.typography.titleSmall)
        if (feature.estimates.isEmpty()) Text("No saved estimate. It combines the compass bearings of this feature's photos taken from different spots.", fontSize = 12.sp)
        feature.estimates.forEach { s ->
            val st = ReconcileStale.check(s, photos)
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(ReconcileText.summary(s.estimate), fontSize = 12.sp)
                s.estimate.height?.let { Text(ReconcileText.heightSummary(s.estimate, units) ?: "", fontSize = 12.sp) }
                Text("Saved ${s.savedUtcIso.take(16).replace('T', ' ')} UTC", fontSize = 12.sp)
                if (st.isStale) Text("STALE: an input photo has changed since this was computed. It is kept as it was; run a new estimate to update.", fontSize = 12.sp, color = Color(0xFFFFB74D))
                else if (st.newPhotoCount > 0) Text("${st.newPhotoCount} newer photo(s) of this feature are not part of it.", fontSize = 12.sp)
                Row { TextButton({ viewing = s }) { Text("Details") }; TextButton({ c.features.removeEstimate(feature.id, s.id) }) { Text("Delete", color = MaterialTheme.colorScheme.error) } }
            }
        }
        TextButton({ open = true }, enabled = photos.size >= 2) { Text(if (photos.size >= 2) "Estimate position from photos…" else "Needs at least 2 photos of this feature") }
    }
    if (open) ReconcileDialog(photos, units, onDismiss = { open = false }) { _, ov, est ->
        c.features.addEstimate(feature.id, StoredReconcile("est-" + UUID.randomUUID().toString().replace("-", "").take(12), Instant.now().toString(),
            est.copy(computedUtcIso = Instant.now().toString()), ov, BuildConfig.VERSION_NAME))
        open = false
    }
    viewing?.let { s ->
        val st = ReconcileStale.check(s, photos)
        AlertDialog(onDismissRequest = { viewing = null }, title = { Text("Saved estimate") },
            text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (st.isStale) { Text("STALE", color = Color(0xFFFFB74D), fontSize = 13.sp); st.reasons.forEach { Text(it, fontSize = 12.sp) } }
                EstimateLines(s.estimate, units)
                Text("Model ${s.estimate.modelVersion}, computed ${s.estimate.computedUtcIso ?: "?"}, feature size: ${s.estimate.featureSize.label}. Shown on the map under Reconciled positions.", fontSize = 12.sp)
            } },
            confirmButton = { TextButton({ viewing = null }) { Text("Close") } })
    }
}

@Composable
private fun EstimateLines(e: ReconcileEstimate, units: UnitSystem) {
    if (e.defaultsUsed) Text(DEFAULTS_BANNER, fontSize = 12.sp, color = Color(0xFFFFB74D))
    Text(ReconcileText.summary(e), fontSize = 13.sp)
    ReconcileText.budgetLines(e).forEach { Text(it, fontSize = 12.sp) }
    ReconcileText.residualLines(e).forEach { Text(it, fontSize = 12.sp) }
    ReconcileText.flagLines(e).forEach { Text(it, fontSize = 12.sp) }
    // height of the aimed-at point (design 4.4), when the photos have elevation and altitude
    ReconcileText.heightSummary(e, units)?.let { Text(it, fontSize = 13.sp) }
    e.height?.let { h ->
        ReconcileText.heightBudgetLines(e, units).forEach { Text(it, fontSize = 12.sp) }
        h.flags.forEach { Text("⚠ $it", fontSize = 12.sp, color = MaterialTheme.colorScheme.tertiary) }
        Text("Assumes: " + h.assumptions.joinToString("; "), fontSize = 12.sp)
    }
}

/** Runs the reconciliation live as the user changes the feature size or leaves photos out; saving is a separate button. */
@Composable
private fun ReconcileDialog(photos: List<CaptureRecord>, units: UnitSystem, onDismiss: () -> Unit, onSave: (FeatureSize, ReconcileOverrides, ReconcileEstimate) -> Unit) {
    var size by remember { mutableStateOf(FeatureSize.POINT) }
    var excluded by remember { mutableStateOf(emptySet<String>()) }
    var incLast by remember { mutableStateOf(emptySet<String>()) }
    var incAbn by remember { mutableStateOf(emptySet<String>()) }
    val overrides = ReconcileOverrides(excluded.associateWith { "you unticked it" }, incLast, incAbn)
    val result = remember(photos, size, excluded, incLast, incAbn) { Reconcile.reconcile(photos, size, overrides) }
    val ok = (result as? ReconcileResult.Ok)?.estimate
    val inputs = when (result) { is ReconcileResult.Ok -> result.estimate.inputs; is ReconcileResult.Refused -> result.inputs }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Position from photos") },
        text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("How big is the thing you aimed at?", fontSize = 12.sp)
            FeatureSize.values().forEach { s ->
                Row(verticalAlignment = Alignment.CenterVertically) { RadioButton(size == s, { size = s }); Text(s.label, fontSize = 13.sp) }
            }
            Text("Photos", style = MaterialTheme.typography.titleSmall)
            photos.forEach { p ->
                val i = inputs.firstOrNull { it.observation.id == p.captureId }
                val reason = i?.exclusion
                val canInclude = reason != null && !reason.byUser && reason.reason.endsWith("(can be included)")
                val line = when {
                    i == null -> p.originalFilename
                    reason != null -> "${p.originalFilename}: left out by ${if (reason.byUser) "you" else "the rules"}: ${reason.reason}"
                    ok != null && i.residualDeg != null -> ReconcileText.residualLines(ok.copy(inputs = listOf(i))).first()
                    else -> p.originalFilename
                }
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Checkbox(p.captureId !in excluded, { on -> excluded = if (on) excluded - p.captureId else excluded + p.captureId })
                    Text(line, fontSize = 12.sp, modifier = Modifier.weight(1f))
                    if (canInclude) TextButton({
                        if (reason?.reason?.contains("last-known") == true) incLast = incLast + p.captureId else incAbn = incAbn + p.captureId
                    }) { Text("Include", fontSize = 12.sp) }
                }
            }
            when (result) {
                is ReconcileResult.Refused -> Text("No estimate: ${result.reason}.", fontSize = 13.sp, color = MaterialTheme.colorScheme.error)
                is ReconcileResult.Ok -> EstimateLines(result.estimate, units)
            }
        } },
        confirmButton = { TextButton({ (result as? ReconcileResult.Ok)?.let { onSave(size, overrides, it.estimate) } }, enabled = result is ReconcileResult.Ok) { Text("Save estimate") } },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } })
}
