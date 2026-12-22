package com.fieldsurvey.app.ui

import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.semantics.Role
import androidx.compose.material3.minimumInteractiveComponentSize
import android.net.Uri
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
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
import androidx.compose.material3.RadioButton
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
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
import com.fieldsurvey.core.Marker
import com.fieldsurvey.core.MarkerMath
import com.fieldsurvey.core.RangeLimits
import com.fieldsurvey.core.RangeRule
import com.fieldsurvey.core.RangeScope
import com.fieldsurvey.core.UnitSystem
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
    var averageDialog by remember { mutableStateOf(false) }
    var showCalc by remember { mutableStateOf(false) }
    var showRange by remember { mutableStateOf(false) }
    var rangeTarget by remember { mutableStateOf<RangeTarget?>(null) }
    var tagTarget by remember { mutableStateOf<Marker?>(null) }
    val imperial = settings.unitSystem == UnitSystem.IMPERIAL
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
                TextButton({ averageDialog = true }, modifier = Modifier.testTag("markers_average")) { Text("Average here") }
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
                "\"Guide\" adds a direction line to the HUD. AR pins are ${if (settings.arMarkers) "on" else "OFF (turn them on in Settings › HUD)"}.", fontSize = 12.sp)
            status?.let { Text(it, fontSize = 12.sp, color = MaterialTheme.colorScheme.secondary) }
            if (showCalc) NavCalculator(c)
            TextButton({ showRange = !showRange }) { Text(if (showRange) "Hide AR range limits" else "AR range limits (${settings.rangeLimits.rules.count { it.on }} on)") }
            if (showRange) RangeLimitPanel(c, markers, imperial, settings.rangeLimits) { rangeTarget = it }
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
                        m.note?.let { Text(it, fontSize = 12.sp) }
                        Text(listOfNotNull(m.tag?.let { "tag: $it" }, "range: " + ruleLabel(settings.rangeLimits.ruleFor(m), settings.rangeLimits.defaultLimitM, imperial)).joinToString("  ·  "), fontSize = 12.sp, color = MaterialTheme.colorScheme.secondary)
                        Row(Modifier.horizontalScroll(androidx.compose.foundation.rememberScrollState())) {
                            TextButton({ c.markers.setActive(if (m.id == active) null else m.id) }) { Text(if (m.id == active) "Stop guiding" else "Guide") }
                            TextButton({ rangeTarget = RangeTarget(RangeScope.MARKER, m.id, m.name) }) { Text("Range") }
                            TextButton({ tagTarget = m }) { Text(if (m.tag == null) "Tag" else "Tag…") }
                            TextButton({ c.markers.remove(m.id) }) { Text("Delete") }
                        }
                        HorizontalDivider()
                    }
                }
            }
        }
    }

    if (averageDialog) AverageHereDialog(c, "Marker ${markers.size + 1}", imperial) { msg -> averageDialog = false; if (msg != null) status = msg }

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

    rangeTarget?.let { t ->
        RangeRuleDialog(t, settings.rangeLimits, imperial, onSave = { next -> c.settings.update { it.copy(rangeLimits = next) }; rangeTarget = null }, onDismiss = { rangeTarget = null })
    }
    tagTarget?.let { m ->
        var tag by remember(m.id) { mutableStateOf(m.tag ?: "") }
        val existing = remember(markers) { markers.mapNotNull { it.tag }.distinctBy { it.trim().lowercase() }.take(12) }
        AlertDialog(
            onDismissRequest = { tagTarget = null },
            title = { Text("Tag for ${m.name}") },
            text = { Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(tag, { tag = it }, label = { Text("Location type, e.g. shaft, portal, camp") }, singleLine = true)
                if (existing.isNotEmpty()) Row(Modifier.horizontalScroll(androidx.compose.foundation.rememberScrollState())) {
                    existing.forEach { t -> TextButton({ tag = t }) { Text(t, fontSize = 12.sp) } }
                }
                Text("Leave blank to remove the tag. Tags let one range setting cover every marker of that type.", fontSize = 12.sp)
            } },
            confirmButton = { TextButton({ c.markers.setTag(m.id, tag); tagTarget = null }) { Text("Save") } },
            dismissButton = { TextButton({ tagTarget = null }) { Text("Cancel") } },
        )
    }
}

private data class RangeTarget(val scope: RangeScope, val key: String, val label: String)

private fun fmtRange(m: Double, imperial: Boolean) = if (imperial) String.format(Locale.ROOT, "%.1f mi", m / 1609.344) else String.format(Locale.ROOT, "%.1f km", m / 1000.0)

private fun ruleLabel(r: RangeRule?, defaultM: Double, imperial: Boolean) = when {
    r == null -> "no limit"
    r.on -> "hide beyond " + fmtRange(r.limitM ?: defaultM, imperial)
    else -> "always show"
}

private fun groupLabel(key: String) = when {
    key == RangeLimits.PHOTO_GROUP -> "Photo spots (pinned from photos)"
    key == "manual" -> "Added by hand"
    key == "map" -> "Added on the map"
    key == "photo" -> "Photo estimates"
    key == "calculator" -> "From the calculator"
    key.startsWith("kml:") -> "File: " + key.removePrefix("kml:")
    else -> key
}

/** Range limit controls: one shared default distance, then a rule per group (import file / how it was made) and per tag. */
@Composable
private fun RangeLimitPanel(c: AppContainer, markers: List<Marker>, imperial: Boolean, limits: RangeLimits, onTarget: (RangeTarget) -> Unit) {
    var text by remember { mutableStateOf(String.format(Locale.ROOT, "%.2f", if (imperial) limits.defaultLimitM / 1609.344 else limits.defaultLimitM / 1000.0)) }
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text("Off by default. Hides AR pins and compass-tape marks that are farther away than the limit. Set a limit on a single marker (Range button on it), on a whole group or on a tag. " +
            "The map and this list always show everything.", fontSize = 12.sp)
        OutlinedTextField(text, { v ->
            text = v
            v.replace(',', '.').toDoubleOrNull()?.takeIf { it > 0 && it.isFinite() }?.let { d ->
                c.settings.update { it.copy(rangeLimits = it.rangeLimits.copy(defaultLimitM = if (imperial) d * 1609.344 else d * 1000.0)) }
            }
        }, label = { Text("Default distance when a rule has none (${if (imperial) "mi" else "km"})") }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.fillMaxWidth())
        Text("Groups", style = MaterialTheme.typography.titleSmall)
        markers.groupBy { RangeLimits.groupKey(it) }.entries.sortedBy { groupLabel(it.key) }.forEach { (k, list) ->
            Row(Modifier.fillMaxWidth().clickable(role = Role.Button) { onTarget(RangeTarget(RangeScope.GROUP, k, groupLabel(k))) }, verticalAlignment = Alignment.CenterVertically) {
                Text("${groupLabel(k)} (${list.size})", Modifier.weight(1f), fontSize = 13.sp)
                TextButton({ onTarget(RangeTarget(RangeScope.GROUP, k, groupLabel(k))) }) { Text(ruleLabel(limits.rules.firstOrNull { it.scope == RangeScope.GROUP && it.key == k }, limits.defaultLimitM, imperial), fontSize = 12.sp) }
            }
        }
        val tags = markers.mapNotNull { m -> m.tag?.trim()?.takeIf { it.isNotEmpty() } }.groupBy { it.lowercase() }
        Text("Tags", style = MaterialTheme.typography.titleSmall)
        if (tags.isEmpty()) Text("No tags yet. Use Tag on a marker, or import a KML whose layers are named (they become tags).", fontSize = 12.sp)
        tags.entries.sortedBy { it.key }.forEach { (k, list) ->
            val name = list.first()
            Row(Modifier.fillMaxWidth().clickable(role = Role.Button) { onTarget(RangeTarget(RangeScope.TAG, name, "tag $name")) }, verticalAlignment = Alignment.CenterVertically) {
                Text("$name (${list.size})", Modifier.weight(1f), fontSize = 13.sp)
                TextButton({ onTarget(RangeTarget(RangeScope.TAG, name, "tag $name")) }) { Text(ruleLabel(limits.rules.firstOrNull { it.scope == RangeScope.TAG && it.key.trim().lowercase() == k }, limits.defaultLimitM, imperial), fontSize = 12.sp) }
            }
        }
        HorizontalDivider()
    }
}

@Composable
private fun RangeRuleDialog(target: RangeTarget, limits: RangeLimits, imperial: Boolean, onSave: (RangeLimits) -> Unit, onDismiss: () -> Unit) {
    val existing = limits.rules.firstOrNull { it.scope == target.scope && it.key.trim().equals(target.key.trim(), true) }
    var mode by remember { mutableStateOf(when { existing == null -> 0; existing.on -> 1; else -> 2 }) }
    fun toUnit(m: Double) = if (imperial) m / 1609.344 else m / 1000.0
    fun fromUnit(v: Double) = if (imperial) v * 1609.344 else v * 1000.0
    var text by remember { mutableStateOf(String.format(Locale.ROOT, "%.2f", toUnit(existing?.limitM ?: limits.defaultLimitM))) }
    val parsed = text.replace(',', '.').toDoubleOrNull()?.takeIf { it > 0 && it.isFinite() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Range limit: ${target.label}") },
        text = { Column {
            listOf("Follow the broader setting (default: no limit)", "Hide when farther than…", "Always show (ignore broader limits)").forEachIndexed { i, label ->
                Row(Modifier.fillMaxWidth().selectable(mode == i, role = Role.RadioButton) { mode = i }, verticalAlignment = Alignment.CenterVertically) { RadioButton(mode == i, null, Modifier.minimumInteractiveComponentSize()); Text(label, fontSize = 14.sp) }
            }
            if (mode == 1) OutlinedTextField(text, { text = it }, label = { Text("Distance (${if (imperial) "mi" else "km"})") }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), isError = parsed == null)
            Text("Most specific wins: a single marker beats its group, a group beats its tag. The marker you are guiding to is never hidden. Affects the camera view and compass tape only.", fontSize = 12.sp)
        } },
        confirmButton = { TextButton({
            when (mode) {
                0 -> onSave(limits.withoutRule(target.scope, target.key))
                1 -> if (parsed != null) {
                    val m = fromUnit(parsed)
                    onSave(limits.withRule(RangeRule(target.scope, target.key, true, if (kotlin.math.abs(m - limits.defaultLimitM) < 1.0) null else m)))
                }
                else -> onSave(limits.withRule(RangeRule(target.scope, target.key, false, null)))
            }
        }, enabled = mode != 1 || parsed != null) { Text("Save") } },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } },
    )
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

