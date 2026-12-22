package com.fieldsurvey.app.ui

import androidx.compose.ui.semantics.Role
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.clickable
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.fieldsurvey.app.AppContainer
import com.fieldsurvey.app.export.ExportKind
import com.fieldsurvey.core.Angles
import com.fieldsurvey.core.CaptureRecord
import com.fieldsurvey.core.CaptureSearch
import com.fieldsurvey.core.CaptureSort
import com.fieldsurvey.core.Units
import com.fieldsurvey.core.displayBearingDeg
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class SortMode(val label: String) { NEWEST("Newest first"), OLDEST("Oldest first"), BEARING("Bearing") }

@Composable
fun GalleryScreen(c: AppContainer, onBack: () -> Unit, onRepeat: (CaptureRecord) -> Unit = {}) {
    val snap by c.repository.state.collectAsStateWithLifecycle()
    val settings by c.settings.state.collectAsStateWithLifecycle()
    val exports = rememberExportActions(c)
    val scope = rememberCoroutineScope()
    val galleryCtx = androidx.compose.ui.platform.LocalContext.current
    // photos on storage that the gallery cannot list (no record, or a save that stopped half way)
    var hidden by remember { mutableStateOf(0) }
    LaunchedEffect(snap.scan) { hidden = c.recovery.count() }

    var query by remember { mutableStateOf("") }
    var sort by remember { mutableStateOf(SortMode.NEWEST) }
    var project by remember { mutableStateOf<String?>(null) }       // null = all projects
    var selected by remember { mutableStateOf(setOf<String>()) }
    var featureDialog by remember { mutableStateOf(false) }
    var detailId by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { c.openPhotoRequest.value?.let { detailId = it; c.openPhotoRequest.value = null } }
    var showVideos by remember { mutableStateOf(false) }
    var overflow by remember { mutableStateOf(false) }
    var aiStatus by remember { mutableStateOf<String?>(null) }
    val aiScope = androidx.compose.runtime.rememberCoroutineScope()
    val aiImporter = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenMultipleDocuments()) { uris: List<android.net.Uri> ->
        if (uris.isNotEmpty()) aiScope.launch {
            aiStatus = "Importing…"
            val rep = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { c.ai.import(uris) }
            aiStatus = "AI results: ${rep.imported} imported" + (if (rep.replaced > 0) ", ${rep.replaced} replaced an earlier result" else "") +
                (if (rep.skipped.isNotEmpty()) ", ${rep.skipped.size} skipped: " + rep.skipped.take(3).joinToString("; ") + (if (rep.skipped.size > 3) " (+${rep.skipped.size - 3} more)" else "") else "")
        }
    }
    val photoImporter = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenMultipleDocuments()) { uris: List<android.net.Uri> ->
        if (uris.isNotEmpty()) aiScope.launch {
            aiStatus = "Importing…"
            aiStatus = c.photos.import(uris).summary()
        }
    }
    if (showVideos) VideosDialog(c) { showVideos = false }
    var sortMenu by remember { mutableStateOf(false) }
    var projectMenu by remember { mutableStateOf(false) }
    var exportMenu by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var surveyPdf by remember { mutableStateOf<List<CaptureRecord>?>(null) }

    val projects = snap.records.mapNotNull { it.user.project }.distinct().sorted()
    val comparator = when (sort) { SortMode.NEWEST -> CaptureSort.timeDescending; SortMode.OLDEST -> CaptureSort.timeAscending; SortMode.BEARING -> CaptureSort.bearingAscending }
    val shown = snap.records.filter { (project == null || it.user.project == project) && CaptureSearch.matches(it, query) }.sortedWith(comparator)

    val detail = detailId?.let { id -> snap.records.firstOrNull { it.captureId == id } }
    if (detail != null) {
        DetailScreen(c, detail, onBack = { detailId = null }, onRepeat = onRepeat)
        return
    }

    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().safeDrawingPadding().padding(8.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = if (selected.isEmpty()) onBack else ({ selected = emptySet() })) { Text(if (selected.isEmpty()) "‹ Camera" else "Clear (${selected.size})", maxLines = 1, softWrap = false) }
                Text("Gallery", style = MaterialTheme.typography.titleMedium, maxLines = 1, softWrap = false, modifier = Modifier.padding(start = 4.dp))
                Spacer(Modifier.weight(1f))
                Box {
                    TextButton({ overflow = true }, modifier = Modifier.semantics { contentDescription = "More actions" }) { Text("⋮") }
                    DropdownMenu(overflow, { overflow = false }) {
                        DropdownMenuItem(text = { Text("Videos") }, onClick = { overflow = false; showVideos = true })
                        val unnumbered = snap.records.count { it.user.photoNumber == null }
                        if (unnumbered > 0) DropdownMenuItem(text = { Text("Number $unnumbered older photo(s)") }, onClick = {
                            overflow = false
                            scope.launch {
                                val changed = com.fieldsurvey.core.PhotoNumbers.fillMissing(snap.records)
                                var failed = 0
                                // only the number is written, onto the newest copy, so an edit made meanwhile is kept
                                for (r in changed) if (runCatching { c.repository.update(r.captureId) { cur -> if (cur.user.photoNumber == null) cur.copy(user = cur.user.copy(photoNumber = r.user.photoNumber)) else null } }.isFailure) failed++
                                aiStatus = if (failed == 0) "Numbered ${changed.size} photo(s) in time order, after each project's highest number"
                                    else "Numbered ${changed.size - failed} photo(s); $failed could not be saved"
                            }
                        })
                        DropdownMenuItem(text = { Text("Import photos…") }, onClick = { overflow = false; photoImporter.launch(arrayOf("image/jpeg", "audio/*", "application/json", "application/octet-stream")) })
                        DropdownMenuItem(text = { Text("Import AI results…") }, onClick = { overflow = false; aiImporter.launch(arrayOf("application/zip", "application/json", "application/octet-stream", "*/*")) })
                    }
                }
                Box {
                    TextButton({ sortMenu = true }) { Text(sort.label, maxLines = 1, softWrap = false) }
                    DropdownMenu(sortMenu, { sortMenu = false }) {
                        SortMode.values().forEach { m -> DropdownMenuItem(text = { Text(m.label) }, onClick = { sort = m; sortMenu = false }) }
                    }
                }
            }
            OutlinedTextField(query, { query = it }, singleLine = true, placeholder = { Text("Search text, tag:shaft, dir:NE, date") }, modifier = Modifier.fillMaxWidth())
            aiStatus?.let { Text("$it  ✕", fontSize = 12.sp, color = MaterialTheme.colorScheme.secondary, modifier = Modifier.minimumInteractiveComponentSize().clickable(role = Role.Button, onClickLabel = "Dismiss") { aiStatus = null }) }
            if (projects.isNotEmpty()) {
                Box {
                    TextButton({ projectMenu = true }) { Text("Project: ${project ?: "All"}") }
                    DropdownMenu(projectMenu, { projectMenu = false }) {
                        DropdownMenuItem(text = { Text("All") }, onClick = { project = null; projectMenu = false })
                        projects.forEach { p -> DropdownMenuItem(text = { Text(p) }, onClick = { project = p; projectMenu = false }) }
                    }
                }
            }
            if (selected.isNotEmpty()) {
                val chosen = snap.records.filter { it.captureId in selected }
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    // "Select all" = everything the current search/project filter shows; "Deselect all" once all of them are picked
                    val shownIds = shown.map { it.captureId }.toSet()
                    val allShown = shownIds.isNotEmpty() && selected.containsAll(shownIds)
                    TextButton({ selected = if (allShown) selected - shownIds else selected + shownIds }, modifier = Modifier.testTag("select_all")) { Text(if (allShown) "Deselect all" else "Select all") }
                    Box {
                        TextButton({ exportMenu = true }) { Text("Export ${chosen.size}…") }
                        DropdownMenu(exportMenu, { exportMenu = false }) {
                            MenuHeading("Report")
                            DropdownMenuItem(text = { Text("Survey PDF…") }, onClick = { exportMenu = false; surveyPdf = chosen }, modifier = Modifier.testTag("export_survey_pdf"))
                            HorizontalDivider()
                            MenuHeading("Photos")
                            DropdownMenuItem(text = { Text("Share original photos") }, onClick = { exportMenu = false; exports.share(ExportKind.ORIGINAL, chosen, false) })
                            HorizontalDivider()
                            MenuHeading("Map and GIS data")
                            DropdownMenuItem(text = { Text("Save KMZ for Google Earth…") }, onClick = { exportMenu = false; exports.saveAs(ExportKind.KMZ, chosen, true) })
                            DropdownMenuItem(text = { Text("Save GeoJSON…") }, onClick = { exportMenu = false; exports.saveAs(ExportKind.GEOJSON, chosen, true) })
                            DropdownMenuItem(text = { Text("Save CSV…") }, onClick = { exportMenu = false; exports.saveAs(ExportKind.CSV, chosen, true) })
                            DropdownMenuItem(text = { Text("Share CSV") }, onClick = { exportMenu = false; exports.share(ExportKind.CSV, chosen, false) })
                            HorizontalDivider()
                            MenuHeading("Backup (photos and records)")
                            DropdownMenuItem(text = { Text("Save ZIP bundle…") }, onClick = { exportMenu = false; exports.saveAs(ExportKind.ZIP, chosen, true) })
                            DropdownMenuItem(text = { Text("Share ZIP bundle") }, onClick = { exportMenu = false; exports.share(ExportKind.ZIP, chosen, true) })
                        }
                    }
                    TextButton({ featureDialog = true }) { Text("Feature…") }
                    TextButton({ confirmDelete = true }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
                }
            }
            if (LocalSurveyLook.current != SurveyLook.Classic) LogStatsCard(shown.size, shown.count { it.location.latitude != null }, shown.count { it.orientation.bearingStatus != "UNAVAILABLE" }, Modifier.padding(top = 4.dp))
            Text("${shown.size} of ${snap.records.size} captures" +
                (if (snap.unreadable.isNotEmpty()) " — ${snap.unreadable.size} unreadable record(s), see Settings › Diagnostics" else "") +
                (if (hidden > 0) " — $hidden photo(s) not shown" else ""),
                fontSize = 12.sp, modifier = Modifier.padding(vertical = 4.dp))
            if (hidden > 0) Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Saved but missing their record, for example after a crash. Recover gives each a basic record (time, place if known), tagged recovered.",
                    fontSize = 12.sp, modifier = Modifier.weight(1f))
                TextButton({
                    scope.launch {
                        val (n, failed) = c.recovery.recoverAll()
                        hidden = c.recovery.count()
                        android.widget.Toast.makeText(galleryCtx, "Recovered $n photo(s)" + (if (failed.isNotEmpty()) "; ${failed.size} could not be read: ${failed.first()}" else ""), android.widget.Toast.LENGTH_LONG).show()
                    }
                }, modifier = Modifier.testTag("gallery_recover")) { Text("Recover") }
            }

            if (snap.records.isEmpty()) Text("No photos yet. Captures appear here with their bearing and GPS status; long-press to select several for export.",
                fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f), modifier = Modifier.padding(vertical = 16.dp))
            LazyVerticalGrid(columns = GridCells.Adaptive(150.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxSize()) {
                items(shown, key = { it.captureId }) { r ->
                    val isSel = r.captureId in selected
                    Column(
                        Modifier.fillMaxWidth()
                            .background(if (isSel) MaterialTheme.colorScheme.primary.copy(alpha = 0.35f) else Color.Transparent)
                            .pointerInput(r.captureId, isSel, selected.isEmpty()) {   // isSel is a key: the tap handler must see the CURRENT selection state
                                detectTapGestures(
                                    onTap = { if (selected.isEmpty()) detailId = r.captureId else selected = if (isSel) selected - r.captureId else selected + r.captureId },
                                    onLongPress = { selected = if (isSel) selected - r.captureId else selected + r.captureId },
                                )
                            }.padding(2.dp),
                    ) {
                        Thumb(c, r)
                        Text(com.fieldsurvey.core.PhotoNumbers.displayName(r), fontSize = 12.sp, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                        Text(summaryLine(r), fontSize = 12.sp)
                    }
                }
            }
        }
    }

    if (featureDialog) {
        val picked = snap.records.filter { it.captureId in selected }
        FeaturePickerDialog(c, project, showRemove = picked.any { it.user.featureId != null }, onDismiss = { featureDialog = false }) { f ->
            featureDialog = false
            scope.launch {
                picked.forEach { r ->
                    c.repository.update(r.captureId) { cur -> if (f == null) com.fieldsurvey.core.Features.unassign(cur) else com.fieldsurvey.core.Features.assign(cur, f) }
                }
                selected = emptySet()
            }
        }
    }

    surveyPdf?.let { SurveyPdfDialog(c, it) { surveyPdf = null } }

    if (confirmDelete) {
        val chosen = snap.records.filter { it.captureId in selected }
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete ${chosen.size} capture(s)?") },
            text = { Text("Photos, records, HUD copies, voice notes and AI results are removed from this app's storage. Archive copies and exports are not touched. This cannot be undone.") },
            confirmButton = { TextButton({ confirmDelete = false; scope.launch { c.repository.delete(chosen); selected = emptySet() } }) { Text("Delete") } },
            dismissButton = { TextButton({ confirmDelete = false }) { Text("Cancel") } },
        )
    }
}

internal fun summaryLine(r: CaptureRecord): String {
    val b = r.displayBearingDeg
    val bearing = if (b == null) "brg —" else "${Units.formatBearing(b)} ${Angles.cardinal8(b)}"
    val loc = when (r.location.status) { "current" -> "GPS"; "last_known" -> "GPS last known"; else -> "no GPS" }
    return "$bearing · $loc"
}

@Composable
private fun Thumb(c: AppContainer, r: CaptureRecord) {
    val bmp by produceState<android.graphics.Bitmap?>(null, r.captureId) {
        value = withContext(Dispatchers.IO) { ImageLoading.loadUpright(c.storage.original(c.repository.baseOf(r)), r.image.exifOrientation, 300) }
    }
    val b = bmp
    if (b != null) Image(b.asImageBitmap(), contentDescription = r.originalFilename, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxWidth().aspectRatio(1f), colorFilter = HudColors.PhotoFilter)
    else Box(Modifier.fillMaxWidth().aspectRatio(1f).background(HudColors.Placeholder), contentAlignment = Alignment.Center) { Text(if (c.storage.original(c.repository.baseOf(r)).exists()) "…" else "missing", fontSize = 12.sp) }
}


/** Videos recorded in video mode, each with its measurement track CSV. */
@Composable
private fun VideosDialog(c: com.fieldsurvey.app.AppContainer, onClose: () -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var files by remember { mutableStateOf(c.video.list()) }
    var confirmDelete by remember { mutableStateOf<String?>(null) }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Videos (${files.size})") },
        text = {
            androidx.compose.foundation.layout.Column(Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState())) {
                if (files.isEmpty()) Text("No videos yet. Use the Video chip on the camera screen.")
                files.forEach { f ->
                    val track = java.io.File(f.parentFile, f.nameWithoutExtension + "_TRACK.csv")
                    Text("${f.name}  ${f.length() / 1_000_000} MB" + if (track.exists()) " + track" else "", fontSize = 13.sp)
                    Row {
                        TextButton({
                            val auth = ctx.packageName + ".fileprovider"
                            val uris = ArrayList(listOf(f, track).filter { it.exists() }.map { androidx.core.content.FileProvider.getUriForFile(ctx, auth, it) })
                            val i = android.content.Intent(android.content.Intent.ACTION_SEND_MULTIPLE).apply {
                                type = "*/*"; putParcelableArrayListExtra(android.content.Intent.EXTRA_STREAM, uris)
                                addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            }
                            ctx.startActivity(android.content.Intent.createChooser(i, "Share video"))
                        }) { Text("Share") }
                        if (confirmDelete == f.name) {
                            TextButton({ f.delete(); track.delete(); files = c.video.list(); confirmDelete = null }) { Text("Confirm delete", color = MaterialTheme.colorScheme.error) }
                            TextButton({ confirmDelete = null }) { Text("Keep") }
                        } else TextButton({ confirmDelete = f.name }) { Text("Delete") }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClose) { Text("Close") } },
    )
}
