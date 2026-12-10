package com.fieldsurvey.app.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.fieldsurvey.app.AppContainer
import com.fieldsurvey.app.track.RecStatus
import com.fieldsurvey.app.track.TrackMeta
import com.fieldsurvey.app.track.TrackService
import com.fieldsurvey.app.track.TrackState
import com.fieldsurvey.core.TrackData
import com.fieldsurvey.core.TrackExport
import com.fieldsurvey.core.TrackInfo
import com.fieldsurvey.core.TrackPreset
import com.fieldsurvey.core.TrackStats
import com.fieldsurvey.core.TrackStatsCalc
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

internal fun fmtDur(ms: Long): String { val s = ms / 1000; return String.format(Locale.ROOT, "%d:%02d:%02d", s / 3600, (s / 60) % 60, s % 60) }
internal fun fmtDist(m: Double): String = if (m < 1000) String.format(Locale.ROOT, "%.0f m", m) else String.format(Locale.ROOT, "%.2f km", m / 1000)

@Composable
fun TracksScreen(c: AppContainer, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val rec by TrackState.state.collectAsStateWithLifecycle()
    val settings by c.settings.state.collectAsStateWithLifecycle()
    var tracks by remember { mutableStateOf(listOf<TrackMeta>()) }
    var name by remember { mutableStateOf("") }
    var project by remember { mutableStateOf(settings.project) }
    var wpName by remember { mutableStateOf("") }
    var status by remember { mutableStateOf<String?>(null) }
    var open by remember { mutableStateOf<String?>(null) }
    var tick by remember { mutableLongStateOf(0L) }
    var refresh by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) { while (true) { delay(1000); tick++ } }
    LaunchedEffect(refresh, rec.status) { tracks = withContext(Dispatchers.IO) { c.tracks.list() } }
    val preset = runCatching { TrackPreset.valueOf(settings.trackPreset) }.getOrDefault(TrackPreset.STANDARD)

    fun startNow() { TrackService.start(ctx, name, project, preset); name = ""; status = null }
    val perms = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r ->
        if (r[Manifest.permission.ACCESS_FINE_LOCATION] == true || ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) startNow()
        else status = "Location permission is needed to record a track."
    }
    fun requestStart() {
        val need = buildList {
            if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) add(Manifest.permission.ACCESS_FINE_LOCATION)
            if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (need.isEmpty()) startNow() else perms.launch(need.toTypedArray())
    }

    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.safeDrawingPadding().padding(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row { TextButton(onBack) { Text("‹ Camera") }; Text("GPS tracks", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f).padding(start = 4.dp, top = 12.dp)) }

            // ---- recorder ----
            when (rec.status) {
                RecStatus.IDLE -> {
                    OutlinedTextField(name, { name = it }, label = { Text("Track name (optional)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(project, { project = it }, label = { Text("Project (optional)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        TrackPreset.values().forEach { p -> FilterChip(selected = p == preset, onClick = { c.settings.update { it.copy(trackPreset = p.name) } }, label = { Text(p.label, fontSize = 12.sp) }) }
                    }
                    Text("Sampling is a request; Android decides what it delivers. Each saved track shows the interval actually achieved. Recording continues with the screen off (a notification stays visible).", fontSize = 11.sp)
                    Button({ requestStart() }, Modifier.fillMaxWidth()) { Text("● Start recording") }
                }
                else -> {
                    val elapsed = if (rec.status == RecStatus.RECORDING) System.currentTimeMillis() - rec.startedMs + tick * 0 else 0L   // tick forces a redraw each second
                    Text("${if (rec.status == RecStatus.RECORDING) "● RECORDING" else "❚❚ PAUSED"}  ${rec.name}", style = MaterialTheme.typography.titleSmall)
                    Text("${rec.pointCount} points" + (rec.lastHAccM?.let { "  ·  last accuracy ±${Math.round(it)} m" } ?: "") +
                        (rec.lastPointMs?.let { "  ·  last sample ${fmtDur(System.currentTimeMillis() - it)} ago" } ?: "  ·  waiting for first fix") + if (rec.status == RecStatus.RECORDING) "  ·  ${fmtDur(elapsed)} since start" else "", fontSize = 12.sp)
                    if (rec.gpsOff) Text("GPS is off or has no fix: the track has a hole here (recorded as a gap, not as movement).", fontSize = 12.sp, color = HudColors.Caution)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (rec.status == RecStatus.RECORDING) Button({ TrackService.command(ctx, TrackService.ACTION_PAUSE) }) { Text("Pause") }
                        else Button({ TrackService.command(ctx, TrackService.ACTION_RESUME) }) { Text("Resume") }
                        Button({ TrackService.command(ctx, TrackService.ACTION_STOP) }) { Text("Stop and save") }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedTextField(wpName, { wpName = it }, label = { Text("Waypoint name") }, singleLine = true, modifier = Modifier.weight(1f))
                        TextButton({ TrackService.command(ctx, TrackService.ACTION_WAYPOINT, wpName); wpName = ""; status = "Waypoint added at the last recorded position" }, enabled = rec.pointCount > 0) { Text("Add waypoint") }
                    }
                }
            }
            status?.let { Text(it, fontSize = 12.sp) }
            HorizontalDivider()

            // ---- saved tracks ----
            Text("Saved tracks (${tracks.size})", style = MaterialTheme.typography.titleSmall)
            if (tracks.isEmpty()) Text("No tracks yet.", fontSize = 12.sp)
            LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                items(tracks, key = { it.id }) { m ->
                    Column {
                        TextButton({ open = if (open == m.id) null else m.id }, Modifier.fillMaxWidth()) {
                            Column(Modifier.fillMaxWidth()) {
                                Text(m.name + if (m.id == rec.trackId) "  (recording)" else "", fontSize = 14.sp)
                                Text(java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ROOT).format(java.util.Date(m.createdMs)) + (m.project?.let { "  ·  $it" } ?: "") + if (m.interrupted) "  ·  interrupted (recovered)" else "", fontSize = 11.sp)
                            }
                        }
                        if (open == m.id) TrackDetail(c, m, onChanged = { refresh++ }, onDeleted = { open = null; refresh++ }, onStatus = { status = it })
                    }
                }
            }
        }
    }
}

@Composable
private fun TrackDetail(c: AppContainer, m: TrackMeta, onChanged: () -> Unit, onDeleted: () -> Unit, onStatus: (String) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var data by remember(m.id) { mutableStateOf<TrackData?>(null) }
    var stats by remember(m.id) { mutableStateOf<TrackStats?>(null) }
    var rename by remember { mutableStateOf(false) }
    var projectEdit by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    LaunchedEffect(m.id) { withContext(Dispatchers.IO) { val d = c.tracks.load(m.id); data = d; stats = TrackStatsCalc.compute(d.points) } }

    Column(Modifier.padding(start = 12.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        val s = stats; val d = data
        if (s == null || d == null) Text("Loading…", fontSize = 12.sp) else {
            Text("Distance ${fmtDist(s.distanceM)} (drift removed; raw sum ${fmtDist(s.rawDistanceM)})", fontSize = 12.sp)
            Text("Elapsed ${fmtDur(s.elapsedMs)}  ·  recorded ${fmtDur(s.recordedMs)}  ·  moving ${fmtDur(s.movingMs)}", fontSize = 12.sp)
            if (s.altitudeBasis != null) Text("Elevation (${s.altitudeBasis}): gain ${Math.round(s.elevationGainM ?: 0.0)} m, loss ${Math.round(s.elevationLossM ?: 0.0)} m, min ${Math.round(s.minAltM ?: 0.0)} m, max ${Math.round(s.maxAltM ?: 0.0)} m", fontSize = 12.sp)
            else Text("No altitude recorded.", fontSize = 12.sp)
            Text("${s.pointCount} samples, ${s.segmentCount} segment(s), ${d.waypoints.size} waypoint(s); real interval ~${s.medianIntervalMs?.let { String.format(Locale.ROOT, "%.1f s", it / 1000.0) } ?: "n/a"} (requested ${runCatching { TrackPreset.valueOf(m.preset).label }.getOrDefault(m.preset)})", fontSize = 12.sp)
            Text("GPS accuracy: " + (s.hAccMeanM?.let { "mean ±${Math.round(it)} m, median ±${Math.round(s.hAccMedianM ?: 0.0)} m, 95% ±${Math.round(s.hAccP95M ?: 0.0)} m, worst ±${Math.round(s.hAccMaxM ?: 0.0)} m" } ?: "not recorded") + if (s.pointsWithoutAccuracy > 0) " (${s.pointsWithoutAccuracy} samples without accuracy)" else "", fontSize = 12.sp)
            if (s.gapCount > 0) Text("${s.gapCount} GPS gap(s) totalling ${fmtDur(s.gapTotalMs)}: no data, not counted as movement.", fontSize = 12.sp, color = HudColors.Caution)
            if (d.skippedLines > 0) Text("${d.skippedLines} unreadable line(s) skipped (likely cut off by a crash).", fontSize = 12.sp, color = HudColors.Caution)
            if (s.profile.size >= 2) Profile(s)
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            val d2 = data
            if (d2 != null) {
                val info = TrackInfo(m.name, m.project, c.appLabel)
                fun safe() = m.name.replace(Regex("[^\\p{L}\\p{N} ._-]"), "_").trim().ifBlank { "track" }
                fun share(ext: String, mime: String, bytes: () -> ByteArray) = scope.launch {
                    runCatchingCancellable { val b = withContext(Dispatchers.IO) { bytes() }; ctx.startActivity(c.exporter.shareBytesIntent("${safe()}.$ext", mime, b, "Share track ($ext)")) }
                        .onFailure { onStatus("Export failed: ${it.message}") }
                }
                TextButton({ share("gpx", "application/gpx+xml") { TrackExport.gpx(info, d2).toByteArray() } }) { Text("GPX") }
                TextButton({ share("kml", "application/vnd.google-earth.kml+xml") { TrackExport.kml(info, d2).toByteArray() } }) { Text("KML") }
                TextButton({ share("kmz", "application/vnd.google-earth.kmz") { TrackExport.kmz(info, d2) } }) { Text("KMZ") }
                TextButton({ share("geojson", "application/geo+json") { TrackExport.geoJson(info, d2).toByteArray() } }) { Text("GeoJSON") }
                TextButton({ share("csv", "text/csv") { TrackExport.csv(d2).toByteArray() } }) { Text("CSV") }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton({ rename = true }) { Text("Rename") }
            TextButton({ projectEdit = true }) { Text("Project") }
            TextButton({ confirmDelete = true }, enabled = m.id != TrackState.state.value.trackId) { Text("Delete") }
        }
    }
    if (rename) TextDialog("Rename track", m.name, { rename = false }) { c.tracks.rename(m.id, it); rename = false; onChanged() }
    if (projectEdit) TextDialog("Project", m.project.orEmpty(), { projectEdit = false }) { c.tracks.setProject(m.id, it); projectEdit = false; onChanged() }
    if (confirmDelete) AlertDialog(onDismissRequest = { confirmDelete = false }, title = { Text("Delete track?") }, text = { Text("\"${m.name}\" and its samples will be removed from this phone. Export it first if you need it.") },
        confirmButton = { TextButton({ c.tracks.delete(m.id); confirmDelete = false; onDeleted() }) { Text("Delete") } }, dismissButton = { TextButton({ confirmDelete = false }) { Text("Cancel") } })
}

@Composable
private fun TextDialog(title: String, initial: String, onDismiss: () -> Unit, onOk: (String) -> Unit) {
    var v by remember { mutableStateOf(initial) }
    AlertDialog(onDismissRequest = onDismiss, title = { Text(title) }, text = { OutlinedTextField(v, { v = it }, singleLine = true) },
        confirmButton = { TextButton({ onOk(v) }) { Text("Save") } }, dismissButton = { TextButton(onDismiss) { Text("Cancel") } })
}

@Composable
private fun Profile(s: TrackStats) {
    val minA = s.profile.minOf { it.altM }; val maxA = s.profile.maxOf { it.altM }; val total = s.profile.last().distanceM.coerceAtLeast(1.0)
    val span = (maxA - minA).coerceAtLeast(5.0)
    Text("Elevation profile (${s.altitudeBasis}, ${Math.round(minA)}–${Math.round(maxA)} m over ${fmtDist(total)})", fontSize = 11.sp)
    Canvas(Modifier.fillMaxWidth().height(90.dp)) {
        val path = s.profile.map { Offset((it.distanceM / total * size.width).toFloat(), (size.height - (it.altM - minA) / span * size.height).toFloat()) }
        for (i in 1 until path.size) drawLine(HudColors.Info, path[i - 1], path[i], strokeWidth = 3f)
        drawRect(HudColors.OnPanel.copy(alpha = 0.2f), style = Stroke(1f))
    }
}
