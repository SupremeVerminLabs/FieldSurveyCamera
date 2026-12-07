package com.fieldsurvey.app.ui

import android.net.Uri
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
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
import androidx.compose.runtime.mutableLongStateOf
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
import com.fieldsurvey.core.Angles
import com.fieldsurvey.core.CoordFormat
import com.fieldsurvey.core.Geo
import com.fieldsurvey.core.LocationPolicy
import com.fieldsurvey.core.MarkerMath
import com.fieldsurvey.core.NavCalc
import com.fieldsurvey.core.offset
import com.fieldsurvey.core.distanceBearing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

/** A named point the nav calculator can use. */
data class NavPoint(val name: String, val lat: Double, val lon: Double, val altMsl: Double?)

fun distLabel(m: Double): String = if (m < 1000) "${Math.round(m)} m" else String.format(Locale.ROOT, "%.2f km", m / 1000)

/** Current position as a nav point (null without a fix). */
fun currentPoint(c: AppContainer): NavPoint? {
    val a = LocationPolicy.assess(c.location.latest, SystemClock.elapsedRealtimeNanos())
    val f = a.fix ?: return null
    return NavPoint(if (a.isLastKnown) "My position (last known)" else "My position", f.latitude, f.longitude, f.altitudeMslM)
}

/** Every point the calculator can pick: you, markers, and estimates saved on photos. */
fun navPoints(c: AppContainer): List<NavPoint> = buildList {
    currentPoint(c)?.let { add(it) }
    c.markers.markers.value.forEach { add(NavPoint("📍 " + it.name, it.latitude, it.longitude, it.altitudeMslM)) }
    c.repository.state.value.records.forEach { r ->
        val n = r.user.title ?: r.originalFilename
        if (r.location.latitude != null) add(NavPoint("📷 $n (camera)", r.location.latitude!!, r.location.longitude!!, r.location.altitudeMslM))
        r.target?.let { t -> add(NavPoint("🎯 $n (target est.)", t.latitude, t.longitude, t.altitudeMslM)) }
        r.points.forEach { p -> add(NavPoint("🎯 ${p.label ?: "point"} in $n", p.latitude, p.longitude, p.altitudeMslM)) }
    }
}

@Composable
fun MarkersScreen(c: AppContainer, onBack: () -> Unit) {
    val markers by c.markers.markers.collectAsStateWithLifecycle()
    val active by c.markers.active.collectAsStateWithLifecycle()
    val settings by c.settings.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var tick by remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) { while (true) { delay(1000); tick++ } }
    var status by remember { mutableStateOf<String?>(null) }
    var addDialog by remember { mutableStateOf(false) }
    var showCalc by remember { mutableStateOf(false) }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) scope.launch {
            status = try { "Imported ${withContext(Dispatchers.IO) { c.markers.importKml(uri) }} pin(s)" } catch (e: Exception) { "Import failed: ${e.message}" }
        }
    }
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/vnd.google-earth.kml+xml")) { uri: Uri? ->
        if (uri != null) scope.launch {
            status = try { withContext(Dispatchers.IO) { c.exporter.writeBytes(uri, c.markers.kml().toByteArray()) }; "Markers exported" } catch (e: Exception) { "Export failed: ${e.message}" }
        }
    }
    val here = remember(tick) { currentPoint(c) }

    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.safeDrawingPadding().padding(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row {
                TextButton(onBack) { Text("‹ Camera") }
                Text("Markers", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f).padding(start = 4.dp, top = 12.dp))
                TextButton({ showCalc = !showCalc }) { Text(if (showCalc) "Hide calculator" else "Nav calculator") }
            }
            Row(Modifier.horizontalScroll(androidx.compose.foundation.rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Button({ addDialog = true }, enabled = here != null) { Text("Add here") }
                TextButton({ importer.launch(arrayOf("*/*")) }) { Text("Import KML/KMZ") }
                TextButton({ exporter.launch("FieldSurvey_markers.kml") }, enabled = markers.isNotEmpty()) { Text("Save") }
                TextButton({
                    scope.launch {
                        val r = withContext(Dispatchers.IO) {
                            runCatching { c.exporter.shareBytesIntent("FieldSurvey_markers.kml", "application/vnd.google-earth.kml+xml", c.markers.kml().toByteArray(), "Share markers (KML)") }
                        }
                        r.onSuccess { ctx.startActivity(it) }.onFailure { status = "Share failed: ${it.message}" }
                    }
                }, enabled = markers.isNotEmpty()) { Text("Share") }
            }
            Text("Import pins from Google My Maps (⋮ › Export to KML/KMZ). Markers show in the camera view and on the compass tape; " +
                "\"Guide\" adds a direction line to the HUD. AR pins: ${if (settings.arMarkers) "on" else "off"} (Settings).", fontSize = 11.sp)
            status?.let { Text(it, fontSize = 12.sp, color = MaterialTheme.colorScheme.secondary) }
            if (showCalc) NavCalculator(c)
            if (here == null) Text("No GPS fix yet: distances appear once there is one.", fontSize = 12.sp)
            LazyColumn(Modifier.weight(1f)) {
                val sorted = if (here == null) markers else markers.sortedBy { Geo.distanceBearing(here.lat, here.lon, it.latitude, it.longitude).first }
                items(sorted, key = { it.id }) { m ->
                    val la = here?.let { MarkerMath.lookAngle(it.lat, it.lon, it.altMsl, m.latitude, m.longitude, m.altitudeMslM) }
                    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                        Text((if (m.id == active) "▶ " else "") + m.name, style = MaterialTheme.typography.bodyLarge)
                        Text(CoordFormat.format(settings.coordinateMode, m.latitude, m.longitude) + (m.altitudeMslM?.let { "  ${Math.round(it)} m" } ?: ""), fontSize = 12.sp, fontFamily = FontFamily.Monospace)
                        la?.let { Text("${distLabel(it.distanceM)}  ${String.format(Locale.ROOT, "%.0f", it.bearingDeg)}° ${Angles.cardinal16(it.bearingDeg)}" +
                            (it.elevationDeg?.let { e -> String.format(Locale.ROOT, "  %+.1f°", e) } ?: ""), fontSize = 13.sp) }
                        m.note?.let { Text(it, fontSize = 11.sp) }
                        Row {
                            TextButton({ c.markers.setActive(if (m.id == active) null else m.id) }) { Text(if (m.id == active) "Stop guiding" else "Guide") }
                            TextButton({ c.markers.remove(m.id) }) { Text("Delete") }
                        }
                        HorizontalDivider()
                    }
                }
            }
        }
    }

    if (addDialog) {
        var name by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { addDialog = false },
            title = { Text("Marker at my position") },
            text = { OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true) },
            confirmButton = { TextButton({
                currentPoint(c)?.let { p -> c.markers.add(name.ifBlank { "Marker ${markers.size + 1}" }, p.lat, p.lon, p.altMsl, null, "manual") }
                addDialog = false
            }) { Text("Add") } },
            dismissButton = { TextButton({ addDialog = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun NavCalculator(c: AppContainer) {
    val settings by c.settings.state.collectAsStateWithLifecycle()
    val points = remember { navPoints(c) }
    var a by remember { mutableStateOf(points.firstOrNull()) }
    var b by remember { mutableStateOf(points.getOrNull(1)) }
    var bearing by remember { mutableStateOf("") }
    var distance by remember { mutableStateOf("") }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Nav calculator", style = MaterialTheme.typography.titleSmall)
        if (points.size < 1) { Text("Needs a GPS fix, markers or photo estimates.", fontSize = 12.sp); return@Column }
        PointPicker("From", a, points) { a = it }
        PointPicker("To", b, points) { b = it }
        val pa = a; val pb = b
        if (pa != null && pb != null) {
            val n = NavCalc.between(pa.lat, pa.lon, pa.altMsl, pb.lat, pb.lon, pb.altMsl)
            Text("Distance ${distLabel(n.distanceM)}   bearing ${String.format(Locale.ROOT, "%.1f", n.bearingDeg)}° ${Angles.cardinal16(n.bearingDeg)}" +
                "   back ${String.format(Locale.ROOT, "%.1f", n.backBearingDeg)}°", fontFamily = FontFamily.Monospace, fontSize = 12.sp)
            n.heightDiffM?.let { Text("Height difference ${String.format(Locale.ROOT, "%+.0f", it)} m   slope ${String.format(Locale.ROOT, "%+.1f", n.slopeDeg)}°   slope distance ${distLabel(n.slopeDistanceM!!)}", fontFamily = FontFamily.Monospace, fontSize = 12.sp) }
        }
        Text("Project a point from \"From\" (bearing true °, distance m):", fontSize = 12.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedTextField(bearing, { bearing = it }, label = { Text("Bearing °") }, singleLine = true, modifier = Modifier.weight(1f), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
            OutlinedTextField(distance, { distance = it }, label = { Text("Distance m") }, singleLine = true, modifier = Modifier.weight(1f), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
        }
        val bb = bearing.toDoubleOrNull(); val dd = distance.toDoubleOrNull()
        if (pa != null && bb != null && dd != null && dd > 0) {
            val (lat, lon) = Geo.offset(pa.lat, pa.lon, bb, dd)
            Text("→ " + CoordFormat.format(settings.coordinateMode, lat, lon), fontFamily = FontFamily.Monospace, fontSize = 12.sp)
            TextButton({ c.markers.add("Projected ${Math.round(bb)}° ${distLabel(dd)}", lat, lon, null, "from ${pa.name}", "calculator") }) { Text("Save as marker") }
        }
        HorizontalDivider()
    }
}

@Composable
private fun PointPicker(label: String, current: NavPoint?, points: List<NavPoint>, onPick: (NavPoint) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Row {
        Text("$label:", fontSize = 13.sp, modifier = Modifier.padding(top = 12.dp))
        TextButton({ open = true }) { Text(current?.name ?: "choose…", fontSize = 13.sp) }
        DropdownMenu(open, { open = false }) {
            points.take(200).forEach { p -> DropdownMenuItem(text = { Text(p.name, fontSize = 13.sp) }, onClick = { onPick(p); open = false }) }
        }
    }
}

