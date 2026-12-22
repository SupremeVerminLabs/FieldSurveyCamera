package com.fieldsurvey.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.fieldsurvey.app.AppContainer
import com.fieldsurvey.core.CaptureRecord
import com.fieldsurvey.core.Feature
import com.fieldsurvey.core.FeatureRef
import com.fieldsurvey.core.Features
import kotlinx.coroutines.launch

/**
 * Picks (or creates) the feature a set of photos belongs to. [onPick] gets the feature, or null to take the photos out of their feature.
 * One feature per photo: assigning replaces any earlier one. Measurements are never touched.
 */
@Composable
fun FeaturePickerDialog(c: AppContainer, defaultProject: String?, showRemove: Boolean, onDismiss: () -> Unit, onPick: (Feature?) -> Unit) {
    val features by c.features.features.collectAsStateWithLifecycle()
    var newName by remember { mutableStateOf("") }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Feature") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("A feature is one site, structure or portal photographed over time. A photo belongs to one feature.", fontSize = 12.sp)
                if (features.isEmpty()) Text("No features yet. Name the first one below.", fontSize = 12.sp)
                features.sortedBy { it.name.lowercase() }.forEach { f ->
                    TextButton({ onPick(f) }, modifier = Modifier.fillMaxWidth()) { Text(f.name + (f.project?.let { "  ·  $it" } ?: ""), fontSize = 14.sp) }
                }
                OutlinedTextField(newName, { newName = it }, label = { Text("New feature name", fontSize = 12.sp) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                TextButton({ c.features.create(newName, project = defaultProject)?.let { onPick(it) } }, enabled = newName.isNotBlank()) { Text("Create and use") }
                if (showRemove) TextButton({ onPick(null) }) { Text("Remove from its feature", color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = { TextButton(onDismiss) { Text("Cancel") } })
}

/** Photo-detail section: which feature this photo is in, a summary derived from all its photos, and edit/assign actions. */
@Composable
fun FeatureSection(c: AppContainer, record: CaptureRecord) {
    val features by c.features.features.collectAsStateWithLifecycle()
    val repo by c.repository.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var picker by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(false) }
    val id = record.user.featureId
    val feature = features.firstOrNull { it.id == id }
    LaunchedEffect(id, features.size) { if (id != null && feature == null) c.features.recover(repo.records) }

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Feature", style = MaterialTheme.typography.titleSmall)
        if (id == null) Text("Not assigned to a feature.", fontSize = 12.sp)
        else {
            val photos = Features.photosOf(id, repo.records)
            val s = Features.summary(photos)
            Text((feature?.name ?: record.user.featureName ?: "Feature") +
                "\n${s.photoCount} photo(s) over ${s.visitCount} visit day(s)" + (s.firstDate?.let { ", $it to ${s.lastDate}" } ?: "") +
                (if (s.repeatPhotoCount > 0) ", ${s.repeatPhotoCount} repeat photo(s)" else ""), fontSize = 13.sp)
            feature?.description?.let { Text(it, fontSize = 12.sp) }
            feature?.mineSite?.let { m ->
                com.fieldsurvey.core.MineSites.lines(m, c.settings.current.unitSystem).forEach { Text(it, fontSize = 12.sp, color = if (it.startsWith("Hazards")) HudColors.Caution else androidx.compose.ui.graphics.Color.Unspecified) }
            }
            feature?.references?.forEach { Text("Reference: ${it.text}" + (it.url?.let { u -> " ($u)" } ?: ""), fontSize = 12.sp) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton({ picker = true }) { Text(if (id == null) "Assign to feature…" else "Change feature…") }
            if (feature != null) TextButton({ editing = true }) { Text("Edit feature…") }
        }
        if (feature != null) ReconcileSection(c, feature, Features.photosOf(feature.id, repo.records))
    }
    if (picker) FeaturePickerDialog(c, record.user.project, showRemove = id != null, onDismiss = { picker = false }) { f ->
        picker = false
        scope.launch {
            c.repository.update(record.captureId) { cur -> if (f == null) Features.unassign(cur) else Features.assign(cur, f) }
        }
    }
    if (editing && feature != null) FeatureEditDialog(feature, c.settings.current.unitSystem == com.fieldsurvey.core.UnitSystem.IMPERIAL, onDismiss = { editing = false }) { c.features.update(it); editing = false }
}

@Composable
fun FeatureEditDialog(f: Feature, imperial: Boolean = false, onDismiss: () -> Unit, onSave: (Feature) -> Unit) {
    var site by remember { mutableStateOf(MineSiteDraft.of(f.mineSite, imperial)) }
    var name by remember { mutableStateOf(f.name) }
    var desc by remember { mutableStateOf(f.description ?: "") }
    var notes by remember { mutableStateOf(f.notes ?: "") }
    // one reference per line; a trailing " | link" is optional
    var refs by remember { mutableStateOf(f.references.joinToString("\n") { it.text + (it.url?.let { u -> " | $u" } ?: "") }) }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Edit feature") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(desc, { desc = it }, label = { Text("Description") }, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(notes, { notes = it }, label = { Text("Notes") }, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(refs, { refs = it }, label = { Text("Historical references (one per line, optional | link)", fontSize = 12.sp) }, modifier = Modifier.fillMaxWidth())
                MineSiteFields(site, imperial) { site = it }
                Text("Renaming does not change the name stored on photos already assigned; deleting a feature never deletes photos.", fontSize = 12.sp)
            }
        },
        confirmButton = {
            TextButton(enabled = name.isNotBlank(), onClick = {
                val parsed = refs.lines().map { it.trim() }.filter { it.isNotEmpty() }.map { line ->
                    val parts = line.split('|', limit = 2).map { it.trim() }
                    FeatureRef(parts[0], parts.getOrNull(1)?.takeIf { it.isNotEmpty() })
                }.filter { it.text.isNotEmpty() }
                onSave(f.copy(name = name.trim(), description = desc.trim().ifEmpty { null }, notes = notes.trim().ifEmpty { null }, references = parsed, mineSite = site.toSite(imperial)))
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } })
}
