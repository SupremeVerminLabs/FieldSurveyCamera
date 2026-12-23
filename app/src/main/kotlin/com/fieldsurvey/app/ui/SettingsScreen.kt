package com.fieldsurvey.app.ui

import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.minimumInteractiveComponentSize
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.fieldsurvey.app.AppContainer
import com.fieldsurvey.app.settings.ReticleStyle
import com.fieldsurvey.core.Angles
import com.fieldsurvey.core.CalibrationOffsets
import com.fieldsurvey.core.CoordMode
import com.fieldsurvey.core.GradeMode
import com.fieldsurvey.core.NorthReference
import com.fieldsurvey.core.OverlayConfig
import com.fieldsurvey.core.OverlayPlacement
import com.fieldsurvey.core.OverlayPresets
import com.fieldsurvey.core.UnitSystem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

private enum class Tab(val label: String) { SETTINGS("Settings"), DIAGNOSTICS("Diagnostics") }

@Composable
fun SettingsScreen(c: AppContainer, onBack: () -> Unit, onTest: () -> Unit = {}, onGuide: () -> Unit = {}) {
    var tab by remember { mutableStateOf(Tab.SETTINGS) }
    Surface {
        Column(Modifier.safeDrawingPadding().padding(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onBack) { Text("Back") }
                Tab.values().forEach { t ->
                    TextButton({ tab = t }) { Text(t.label, color = if (tab == t) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface) }
                }
            }
            when (tab) {
                Tab.SETTINGS -> SettingsTab(c, onTest, onGuide)
                Tab.DIAGNOSTICS -> DiagnosticsTab(c)
            }
        }
    }
}

@Composable
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
private fun SettingsTab(c: AppContainer, onTest: () -> Unit, onGuide: () -> Unit) {
    val ctx = LocalContext.current
    val s by c.settings.state.collectAsStateWithLifecycle()
    var calH by remember(s.calibration) { mutableStateOf(fmt(s.calibration.headingDeg)) }
    var calE by remember(s.calibration) { mutableStateOf(fmt(s.calibration.elevationDeg)) }
    var calR by remember(s.calibration) { mutableStateOf(fmt(s.calibration.rollDeg)) }
    var knownBearing by remember { mutableStateOf("") }
    var project by remember(s.project) { mutableStateOf(s.project) }
    var jobNumber by remember(s.jobNumber) { mutableStateOf(s.jobNumber) }
    var surveyor by remember(s.surveyor) { mutableStateOf(s.surveyor) }
    var organization by remember(s.organization) { mutableStateOf(s.organization) }
    var editor by remember { mutableStateOf<OverlayConfig?>(null) }
    var note by remember { mutableStateOf<String?>(null) }
    val lenses by c.engine.lenses.collectAsStateWithLifecycle()
    var sizePicker by remember { mutableStateOf<com.fieldsurvey.app.camera.CameraLens?>(null) }
    var camHeight by remember { mutableStateOf(String.format(Locale.ROOT, "%.2f", s.cameraHeightM)) }
    var targetElev by remember { mutableStateOf(s.knownTargetElevationM?.let { String.format(Locale.ROOT, "%.0f", it) } ?: "") }
    var tiles by remember { mutableStateOf(c.targets.tileNames()) }
    var quickTags by remember { mutableStateOf(s.quickTags.joinToString(", ")) }
    var updateBusy by remember { mutableStateOf(false) }
    var updateMsg by remember { mutableStateOf<String?>(null) }
    var available by remember { mutableStateOf<com.fieldsurvey.app.update.UpdateInfo?>(null) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val installStatus = com.fieldsurvey.app.update.InstallStatus
    // The screen stays on while an update downloads and waits for Android, so the install prompt is not opened behind a locked screen
    val view = androidx.compose.ui.platform.LocalView.current
    val busy = updateBusy
    androidx.compose.runtime.DisposableEffect(busy) { if (busy) view.keepScreenOn = true; onDispose { if (busy) view.keepScreenOn = false } }
    /** Opens Android's install prompt from this visible screen, which Android always allows. */
    fun openInstallPrompt(): Boolean = installStatus.pendingConfirm?.let { confirm ->
        try { ctx.startActivity(Intent(confirm)); updateMsg = "Android's install prompt is open: tap Update"; true }
        catch (e: Exception) {
            com.fieldsurvey.app.data.DiagnosticLog.add("Install prompt could not be opened: ${e.javaClass.simpleName}: ${e.message}")
            updateMsg = "Android would not open its install prompt (${e.message}). Press Open install prompt to try again."; false
        }
    } ?: false
    fun runUpdate(info: com.fieldsurvey.app.update.UpdateInfo) {
        updateBusy = true
        scope.launch {
            val problem = withContext(Dispatchers.IO) {
                try {
                    // reuse a complete download of this same build instead of fetching it again
                    val apk = c.updater.alreadyDownloaded(info)?.also { updateMsg = "Using the build already downloaded…" } ?: run {
                        updateMsg = "Starting download…"
                        c.updater.download(info) { m -> updateMsg = m }
                    }
                    updateMsg = "Checking the downloaded file…"
                    c.updater.verify(apk, info.versionCode) ?: run { updateMsg = "Asking Android to install…"; installStatus.screenWaiting = true; c.updater.install(apk); null }
                } catch (e: kotlinx.coroutines.CancellationException) { throw e
                } catch (e: Exception) { com.fieldsurvey.app.data.DiagnosticLog.add("Update failed: ${e.javaClass.simpleName}: ${e.message}"); "Update failed: ${e.javaClass.simpleName}: ${e.message}" }
            }
            try {
                if (problem != null) updateMsg = problem
                else {
                    updateMsg = "Waiting for Android's install prompt…"
                    // report what the installer says; if it stays silent, say so instead of looking frozen
                    var waited = 0
                    while (waited < 20_000 && !installStatus.answered) { delay(500); waited += 500 }
                    installStatus.screenWaiting = false
                    if (installStatus.pendingConfirm != null) openInstallPrompt()
                    else updateMsg = installStatus.message
                        ?: "Android has not shown an install prompt after 20 s. Press Download & install again; details are in the diagnostic log."
                }
            } finally { installStatus.screenWaiting = false; updateBusy = false }
        }
    }
    // Android's "Install unknown apps" switch: when the user comes back with it allowed, the update carries on by itself
    var awaitingPermissionFor by remember { mutableStateOf<com.fieldsurvey.app.update.UpdateInfo?>(null) }
    val installPermission = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        val info = awaitingPermissionFor; awaitingPermissionFor = null
        if (info != null) {
            if (c.updater.canInstall()) runUpdate(info)
            else updateMsg = "Installing updates is still not allowed. Press Download & install and switch on Allow from this source."
        }
    }
    // terrain shading drawn before an SRTM change is stale (blank before an import, old after a delete): drop it and redraw the map
    fun srtmChanged() { c.tileServer.clearTerrainCache(); c.datasets.terrainVersion.value++ }
    val importTiles = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris: List<Uri> ->
        if (uris.isNotEmpty()) scope.launch {
            val (ok, bad) = withContext(Dispatchers.IO) { c.targets.import(uris) }
            tiles = c.targets.tileNames()
            srtmChanged()
            note = "Imported ${ok.size} tile(s)" + if (bad.isNotEmpty()) ". Problems: " + bad.joinToString("; ") else ""
        }
    }

    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
        if (uri != null) {
            try {
                ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                c.settings.update { it.copy(archiveTreeUri = uri.toString()) }
            } catch (e: SecurityException) { note = "Could not keep access to that folder: ${e.message}" }
        }
    }

    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onGuide, modifier = Modifier.fillMaxWidth().testTag("open_guide")) { Text("User guide") }
        Text("What each screen does, how photos are saved, and what the labels measured / calculated / estimated mean.", fontSize = 12.sp)
        Button(onTest, modifier = Modifier.testTag("open_test")) { Text("Guided hardware test…") }
        Text("Steps through the field checklist, records pass/fail, and builds one report ZIP to send back.", fontSize = 12.sp)
        Section("Capture", defaultOpen = true) {
            Text("Resolution per lens (native sensor modes first; 'crop' sizes cut the sensor's field of view)", fontSize = 13.sp)
            if (lenses.isEmpty()) Text("Open the camera screen once to list the lenses.", fontSize = 12.sp)
            lenses.forEach { l ->
                val chosen = com.fieldsurvey.core.ResolutionCatalog.choose(l.sizes, s.resolutionByLens[l.id])
                CycleRow("${l.label} (id ${l.id})", chosen?.label ?: "auto") { sizePicker = l }
            }
            SwitchRow("Fast shutter (minimise latency). Off = maximum-quality processing, slower", s.fastShutter) { v -> c.settings.update { it.copy(fastShutter = v) } }
            Text("JPEG quality ${s.jpegQuality}", fontSize = 13.sp)
            Slider(s.jpegQuality.toFloat(), { v -> c.settings.update { it.copy(jpegQuality = v.toInt()) } }, valueRange = 80f..100f)
            SwitchRow("Volume keys take a photo", s.volumeKeyShutter) { v -> c.settings.update { it.copy(volumeKeyShutter = v) } }
            SwitchRow("Keep screen on in camera", s.keepScreenOn) { v -> c.settings.update { it.copy(keepScreenOn = v) } }

        }
        Section("Survey info", defaultOpen = false) {
            Text("Saved with each new photo and printed on survey PDFs. Photos are numbered P-001, P-002 and so on within each project.", fontSize = 12.sp)
            OutlinedTextField(project, { project = it }, label = { Text("Project name for new captures") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(jobNumber, { jobNumber = it }, label = { Text("Job or reference number") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(surveyor, { surveyor = it }, label = { Text("Surveyor name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(organization, { organization = it }, label = { Text("Organisation") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            val dirty = project.trim() != s.project || jobNumber.trim() != s.jobNumber || surveyor.trim() != s.surveyor || organization.trim() != s.organization
            Button({ c.settings.update { it.copy(project = project.trim(), jobNumber = jobNumber.trim(), surveyor = surveyor.trim(), organization = organization.trim()) } },
                enabled = dirty, modifier = Modifier.testTag("save_survey_info")) { Text(if (dirty) "Save survey info" else "Survey info saved") }
        }
        Section("HUD", defaultOpen = false) {
            Text("HUD style: drives the live text, the photo preview and saved HUD copies", fontSize = 13.sp)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                s.allOverlays.forEach { o -> TextButton({ c.settings.update { it.copy(hudStyle = o.name) } }) { Text(o.name, color = if (o.name == s.hudStyle) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface) } }
            }
            OutlinedTextField(quickTags, { quickTags = it; c.settings.update { st -> st.copy(quickTags = it.split(',').map { t -> t.trim() }.filter { t -> t.isNotEmpty() }) } },
                label = { Text("Quick field tags (comma separated)") }, modifier = Modifier.fillMaxWidth())
            SwitchRow("Show HUD text on the camera screen", s.showHud) { v -> c.settings.update { it.copy(showHud = v) } }
            SwitchRow("Save a _HUD.jpg copy after each photo (background)", s.saveHudCopy) { v -> c.settings.update { it.copy(saveHudCopy = v) } }
            SwitchRow("AR spots: markers in the camera view and on the tape (off by default; range limits are on the Markers screen)", s.arMarkers) { v -> c.settings.update { it.copy(arMarkers = v) } }
            SwitchRow("Night mode (red, dim)", s.nightMode) { v -> c.settings.update { it.copy(nightMode = v) } }
            SwitchRow("Compass heading tape", s.showHeadingTape) { v -> c.settings.update { it.copy(showHeadingTape = v) } }
            SwitchRow("Artificial horizon / pitch ladder", s.showHorizon) { v -> c.settings.update { it.copy(showHorizon = v) } }
            SwitchRow("Wide elevation ladder (marks to ±90°; off = ±20°)", s.wideElevationLadder) { v -> c.settings.update { it.copy(wideElevationLadder = v) } }
            SwitchRow("Thirds grid", s.showGrid) { v -> c.settings.update { it.copy(showGrid = v) } }
            SwitchRow("Active lens name above the zoom buttons (e.g. main 26 mm)", s.showActiveLens) { v -> c.settings.update { it.copy(showActiveLens = v) } }
            CheckRow("Camera settings display (one line on the camera screen)", s.cameraSettingsDisplay) { v -> c.settings.update { it.copy(cameraSettingsDisplay = v) } }
            if (s.cameraSettingsDisplay) Column(Modifier.padding(start = 24.dp)) {
                com.fieldsurvey.core.CameraDisplayItem.values().forEach { item ->
                    CheckRow(item.label, item in s.cameraDisplayItems) { v ->
                        c.settings.update { it.copy(cameraDisplayItems = if (v) it.cameraDisplayItems + item else it.cameraDisplayItems - item) }
                    }
                }
            }
            CycleRow("Reticle", s.reticle.label) { c.settings.update { it.copy(reticle = ReticleStyle.values()[(it.reticle.ordinal + 1) % ReticleStyle.values().size]) } }

        }
        Section("HUD colours", defaultOpen = false) {
            Text("Pick a colour for each live camera graphic, for example yellow text on dark rock or cyan on bright snow. Default keeps today's colour. Night mode always stays red. Saved _HUD.jpg copies have their own text and crosshair colours in each custom overlay.", fontSize = 12.sp)
            com.fieldsurvey.core.HudRole.values().forEach { role ->
                ColorSwatchRow(role.label, role.hint, s.hudColors[role]?.let { com.fieldsurvey.core.HudPalette.swatch(it)?.argb }, allowDefault = true) { argb ->
                    c.settings.update { st -> st.copy(hudColors = if (argb == null) st.hudColors - role else st.hudColors + (role to (com.fieldsurvey.core.HudPalette.keyOf(argb) ?: return@update st))) }
                }
            }
            TextButton({ c.settings.update { it.copy(hudColors = emptyMap()) } }, enabled = s.hudColors.isNotEmpty()) { Text("Reset all to default") }
        }
        Section("Survey display and HUD density", defaultOpen = false) {
            val look = LocalSurveyLook.current
            val changeLook = LocalChangeLook.current
            Text("Survey display changes colours, shapes and the camera strips on every screen. Classic is the original look. It never changes a measurement, a calibration or a saved photo.", fontSize = 12.sp)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                SurveyLook.entries.forEach { o -> FilterChip(look == o, { changeLook(o) }, { Text(o.title) }, modifier = Modifier.testTag("look_${o.name}")) }
            }
            Text("HUD density: Minimal keeps the picture clear (title, tape, GPS chip and warnings only). Standard shows the compass or azimuth block and the position strip. Detailed adds tilt and roll to the compass card and the GPS accuracy to the strip. Display only: photos and their records are not affected.", fontSize = 12.sp)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                com.fieldsurvey.app.settings.HudDensity.entries.forEach { d ->
                    FilterChip(s.hudDensity == d, { c.settings.update { it.copy(hudDensity = d) } }, { Text(d.label) }, modifier = Modifier.testTag("density_${d.name}"))
                }
            }
        }
        Section("Viewfinder: what shows over the picture", defaultOpen = false) {
            Text("Untick a group to take it off the camera screen. Each value shows once: when the position strip is on, the text readouts leave out the coordinates and height, and the compass, GPS chip and clock do the same for theirs. The eye button beside the zoom folds everything away in one tap (Clear view); warnings and messages always stay. Display only: photos and their records are not affected.", fontSize = 12.sp)
            androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                com.fieldsurvey.core.ViewfinderPart.entries.forEach { p ->
                    val on = s.viewfinderTicked(p)
                    FilterChip(on, { c.settings.update { it.withViewfinderPart(p, !on) } }, { Text(p.label) }, modifier = Modifier.testTag("vfset_${p.name}"))
                }
            }
            SwitchRow("Clear view (only zoom, status chips, warnings and messages)", s.viewfinderClear) { v -> c.settings.update { it.copy(viewfinderClear = v) } }
        }
        Section("HUD tracking and extra items", defaultOpen = false) {
            Text("HUD tracking: how the live preview graphics follow the phone. Saved photos always use the sensor sample from the moment of exposure, whatever you pick here.", fontSize = 12.sp)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                com.fieldsurvey.core.HudTracking.values().forEach { m ->
                    FilterChip(s.hudTracking == m, { c.settings.update { it.copy(hudTracking = m) } }, { Text(m.label) }, modifier = Modifier.testTag("tracking_${m.name}"))
                }
            }
            Text(s.hudTracking.blurb, fontSize = 12.sp)
            val pct = com.fieldsurvey.core.HudCoverage.percent(s.hudConfig, s.liveHudItems, s.showHeadingTape)
            val over = pct > com.fieldsurvey.core.HudCoverage.TARGET_PERCENT
            Text(String.format(Locale.ROOT, "Estimated HUD coverage: %.0f%% of a portrait screen (aim for %.0f%% or less)", pct, com.fieldsurvey.core.HudCoverage.TARGET_PERCENT) + if (over) ". Over the target: switch some items off." else "",
                fontSize = 12.sp, color = if (over) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface, modifier = Modifier.testTag("hud_coverage"))
            Text("An estimate from typical line lengths; it ignores title, notes and the thin horizon and reticle lines. Extra items appear on the live camera screen only, under the normal HUD text.", fontSize = 12.sp)
            com.fieldsurvey.core.LiveHudItem.values().forEach { item ->
                CheckRow(item.label, item in s.liveHudItems, tag = "live_${item.name}") { v -> c.settings.update { it.copy(liveHudItems = if (v) it.liveHudItems + item else it.liveHudItems - item) } }
                Text(item.blurb, fontSize = 12.sp, modifier = Modifier.padding(start = 48.dp))
            }
        }
        Section("Custom HUD styles", defaultOpen = false) {
            Text("HUD copies are always a separate _HUD.jpg; the original is never modified.", fontSize = 12.sp)
            TextButton({ editor = s.displayed(OverlayPresets.SURVEY).copy(name = "My overlay") }) { Text("New custom overlay…") }
            Text("Or copy a built-in style and change anything in it:", fontSize = 12.sp)
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                OverlayPresets.ALL.forEach { p -> TextButton({ editor = s.displayed(p).copy(name = "${p.name} (mine)") }) { Text(p.name, fontSize = 12.sp) } }
            }
            s.customOverlays.forEach { o ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(o.name, Modifier.weight(1f))
                    TextButton({ editor = o }) { Text("Edit") }
                    TextButton({ c.settings.update { st -> st.copy(customOverlays = st.customOverlays.filter { it.name != o.name }, hudStyle = if (st.hudStyle == o.name) "Survey" else st.hudStyle) } }) { Text("Delete") }
                }
            }

        }
        Section("Demo layers", defaultOpen = false) {
            Text("Calculated from your phone's clock and GPS fix, offline. These are NOT measurements and are labelled \"calc\" in the camera view; they never mix with your survey markers. Needs a GPS fix and a true-north heading.", fontSize = 12.sp)
            SwitchRow("Sun", s.layerSun) { v -> c.settings.update { it.copy(layerSun = v) } }
            SwitchRow("Moon", s.layerMoon) { v -> c.settings.update { it.copy(layerMoon = v) } }
            SwitchRow("Planets (Mercury, Venus, Mars, Jupiter, Saturn)", s.layerPlanets) { v -> c.settings.update { it.copy(layerPlanets = v) } }
            Text("Accuracy: Sun and Moon within a fraction of a degree, planets within about half a degree. No atmospheric refraction, so objects near the horizon read slightly low.", fontSize = 12.sp)
            SwitchRow("Skyline from elevation data (peaks and markers on it named)", s.layerSkyline) { v -> c.settings.update { it.copy(layerSkyline = v) } }
            SwitchRow("Today's Sun path, with when it goes behind the ridge", s.layerSunPath) { v -> c.settings.update { it.copy(layerSunPath = v) } }
            Text("The skyline is calculated out to 40 km from your elevation data: saved lidar heights and GeoTIFFs where you have them, else SRTM tiles. Trees and buildings aren't in it, so the real skyline can sit higher. With no elevation data the Sun path still shows, with level-horizon times.", fontSize = 12.sp)
        }
        Section("Display", defaultOpen = false) {
            CycleRow("North reference", s.northReference.name) { c.settings.update { it.copy(northReference = if (it.northReference == NorthReference.TRUE) NorthReference.MAGNETIC else NorthReference.TRUE) } }
            CycleRow("Coordinates", s.coordinateMode.name) { c.settings.update { it.copy(coordinateMode = CoordMode.values()[(it.coordinateMode.ordinal + 1) % CoordMode.values().size]) } }
            CycleRow("Units", s.unitSystem.name) { c.settings.update { it.copy(unitSystem = if (it.unitSystem == UnitSystem.METRIC) UnitSystem.IMPERIAL else UnitSystem.METRIC) } }
            CycleRow("Elevation as", s.gradeMode.name) { c.settings.update { it.copy(gradeMode = if (it.gradeMode == GradeMode.DEGREES) GradeMode.PERCENT else GradeMode.DEGREES) } }

        }
        Section("Calibration", defaultOpen = false) {
            Text("Calibration offsets for NEW captures (degrees)", fontSize = 13.sp)
            Text("Raw sensor values are always stored too. Offsets can be revised per photo later in the gallery.", fontSize = 12.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Num("Heading", calH, Modifier.weight(1f)) { calH = it }
                Num("Elevation", calE, Modifier.weight(1f)) { calE = it }
                Num("Roll", calR, Modifier.weight(1f)) { calR = it }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button({
                    val h = calH.toDoubleOrNull(); val e = calE.toDoubleOrNull(); val r = calR.toDoubleOrNull()
                    if (h == null || e == null || r == null) note = "Offsets must be numbers" else { c.settings.update { it.copy(calibration = CalibrationOffsets(h, e, r)) }; note = "Offsets saved" }
                }) { Text("Apply") }
                TextButton({ c.settings.update { it.copy(calibration = CalibrationOffsets.NONE) } }) { Text("Reset to zero") }
            }
            Text("Quick calibration (uses the live sensors)", fontSize = 13.sp)
            Text("Heading: aim the phone's camera at a target whose TRUE bearing you know, enter it, tap the button. Needs a GPS position (true north). The camera optical axis is what is measured.", fontSize = 12.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Num("Known true bearing (°)", knownBearing, Modifier.weight(1f)) { knownBearing = it }
                Button({
                    val known = knownBearing.toDoubleOrNull()
                    val hud = HudModel.compute(c, c.rotationProvider())
                    val shown = hud.trueBearing
                    note = when {
                        known == null -> "Enter the target's true bearing in degrees"
                        shown == null -> "No true bearing available (needs a GPS position and a measured, non-vertical orientation)"
                        else -> {
                            val delta = Angles.normalize180(known - shown)
                            c.settings.update { it.copy(calibration = it.calibration.copy(headingDeg = it.calibration.headingDeg + delta)) }
                            "Heading offset changed by ${String.format(Locale.ROOT, "%+.2f", delta)}° (HUD showed ${String.format(Locale.ROOT, "%.1f", shown)}°)"
                        }
                    }
                }) { Text("Set heading offset") }
            }
            TextButton({
                val e = HudModel.compute(c, c.rotationProvider()).elevation
                if (e == null) note = "No orientation data" else {
                    c.settings.update { it.copy(calibration = it.calibration.copy(elevationDeg = it.calibration.elevationDeg - e)) }
                    note = "Elevation offset set so the current reading is 0°. Do this with the camera aimed at a true horizon/level target."
                }
            }) { Text("Zero elevation at current attitude") }

        }
        Section("Crosshair coordinates", defaultOpen = false) {
            Text("Estimates the position of what the crosshair points at. Off by default; when on, it is computed per photo in the gallery " +
                "(post-processing) unless you also switch on the live HUD estimate.", fontSize = 12.sp)
            SwitchRow("Enable crosshair coordinates", s.targetEstimation) { v -> c.settings.update { it.copy(targetEstimation = v, liveTargetEstimate = if (!v) false else it.liveTargetEstimate) } }
            if (s.targetEstimation) {
                SwitchRow("Also estimate live on the camera HUD", s.liveTargetEstimate) { v -> c.settings.update { it.copy(liveTargetEstimate = v) } }
                CycleRow("Method", s.targetMethod.label) { c.settings.update { it.copy(targetMethod = com.fieldsurvey.app.settings.TargetMethod.values()[(it.targetMethod.ordinal + 1) % com.fieldsurvey.app.settings.TargetMethod.values().size]) } }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Num("Camera height (m)", camHeight, Modifier.weight(1f)) { camHeight = it; it.toDoubleOrNull()?.takeIf { h -> h > 0 }?.let { h -> c.settings.update { st -> st.copy(cameraHeightM = h) } } }
                    Num("Target elev. (m MSL)", targetElev, Modifier.weight(1f)) { targetElev = it; c.settings.update { st -> st.copy(knownTargetElevationM = it.toDoubleOrNull()) } }
                }
                Text("Ground plane: close-up shots aimed down at nearby ground. Known elevation: distant feature whose height you know (topo map). " +
                    "Terrain: traces the crosshair to imported SRTM terrain. Triangulate two photos from the gallery detail screen.", fontSize = 12.sp)
                Text("Terrain tiles: ${tiles.size} imported${if (tiles.isNotEmpty()) " (" + tiles.take(6).joinToString() + (if (tiles.size > 6) ", …" else "") + ")" else ""}", fontSize = 12.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button({ importTiles.launch(arrayOf("*/*")) }) { Text("Import .hgt / .zip") }
                    if (tiles.isNotEmpty()) TextButton({ c.targets.deleteAll(); tiles = c.targets.tileNames(); srtmChanged() }) { Text("Delete all tiles") }
                }
                Text("Get 1 arc-second SRTM / NASADEM tiles named like N38W121.hgt (zipped is fine) for your area from e.g. USGS EarthExplorer, " +
                    "OpenTopography or viewfinderpanoramas.org, copy them to the phone, then import. Heights are metres above sea level.", fontSize = 12.sp)
            }

        }
        Section("Updates", defaultOpen = false) {
            Text("Installed: ${com.fieldsurvey.app.BuildConfig.VERSION_NAME} (build ${com.fieldsurvey.app.BuildConfig.VERSION_CODE}). " +
                "Checks the newest CI build on GitHub; uses the network only when you press the button.", fontSize = 12.sp)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                com.fieldsurvey.app.update.UpdateChannel.values().forEach { ch ->
                    FilterChip(s.updateChannel == ch.name, { c.settings.update { it.copy(updateChannel = ch.name) }; updateMsg = null; available = null }, { Text(ch.label) })
                }
            }
            Text("Channel: " + (runCatching { com.fieldsurvey.app.update.UpdateChannel.valueOf(s.updateChannel) }.getOrDefault(com.fieldsurvey.app.update.UpdateChannel.ALPHA).let { "${it.label}, ${it.blurb}" }) +
                ". Moving to an older channel only installs once it has a newer build than yours.", fontSize = 12.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Button(enabled = !updateBusy, onClick = {
                    updateBusy = true; updateMsg = "Checking…"; available = null
                    scope.launch {
                        when (val r = withContext(Dispatchers.IO) { c.updater.check() }) {
                            is com.fieldsurvey.app.update.UpdateCheck.Available -> { available = r.info; updateMsg = "Build ${r.info.versionCode} (${r.info.versionName}) is available" + (if (r.info.signing == "debug") " — debug-signed" else "") }
                            is com.fieldsurvey.app.update.UpdateCheck.UpToDate -> updateMsg = "Up to date (latest is build ${r.info.versionCode})"
                            is com.fieldsurvey.app.update.UpdateCheck.Failed -> updateMsg = r.message
                        }
                        updateBusy = false
                    }
                }) { Text("Check for update") }
                if (available != null) Button(enabled = !updateBusy, onClick = {
                    val info = available ?: return@Button      // read now: switching channel clears it
                    if (!c.updater.canInstall()) {
                        updateMsg = "Switch on Allow from this source, then come back; the update carries on by itself"
                        awaitingPermissionFor = info
                        try { installPermission.launch(c.updater.installPermissionIntent()) }
                        catch (e: Exception) { awaitingPermissionFor = null; updateMsg = "Could not open Android's install setting: ${e.message}" }
                        return@Button
                    }
                    runUpdate(info)
                }) { Text("Download & install") }
            }
            // the prompt is ready but not on screen (dismissed, or Android would not open it): reopen it without downloading again
            if (installStatus.pendingConfirm != null && !updateBusy) Button({ openInstallPrompt() }) { Text("Open install prompt") }
            updateMsg?.let { Text(it, fontSize = 12.sp, color = MaterialTheme.colorScheme.secondary) }

        }
        Section("Archive copy and export", defaultOpen = false) {
            Text("Every exported or archived photo carries its full survey record inside the JPEG.", fontSize = 12.sp)
            SwitchRow("Also write a separate .json file (ZIP bundle and archive folder)", s.jsonCompanion) { v -> c.settings.update { it.copy(jsonCompanion = v) } }
            Text(if (s.archiveTreeUri.isBlank()) "Off. Photos live in the app's private storage only." else "Copying each new capture to: ${Uri.parse(s.archiveTreeUri).lastPathSegment}", fontSize = 12.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button({ pickFolder.launch(null) }) { Text("Choose folder") }
                if (s.archiveTreeUri.isNotBlank()) TextButton({ c.settings.update { it.copy(archiveTreeUri = "") } }) { Text("Turn off") }
            }
            Text("App-private photos are deleted if the app is uninstalled. Use an archive folder or export to keep them.", fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
        }
        note?.let { Text(it, color = MaterialTheme.colorScheme.secondary, fontSize = 12.sp) }
    }

    sizePicker?.let { l ->
        AlertDialog(
            onDismissRequest = { sizePicker = null },
            title = { Text("${l.label}: resolution") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    val current = com.fieldsurvey.core.ResolutionCatalog.choose(l.sizes, s.resolutionByLens[l.id])
                    l.sizes.forEach { o ->
                        TextButton({ c.settings.update { it.copy(resolutionByLens = it.resolutionByLens + (l.id to o.size.toString())) }; sizePicker = null }) {
                            Text(o.label, color = if (o == current) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface, fontSize = 13.sp)
                        }
                    }
                    if (l.sizes.isEmpty()) Text("This camera reported no JPEG sizes.")
                }
            },
            confirmButton = { TextButton({ c.settings.update { it.copy(resolutionByLens = it.resolutionByLens - l.id) }; sizePicker = null }) { Text("Default (native)") } },
            dismissButton = { TextButton({ sizePicker = null }) { Text("Cancel") } },
        )
    }

    editor?.let { start -> OverlayEditorDialog(start, onDismiss = { editor = null }) { saved ->
        c.settings.update { st ->
            val reserved = OverlayPresets.ALL.map { it.name }
            val name = if (saved.name in reserved || saved.name.isBlank()) saved.name.ifBlank { "Custom" } + " (custom)" else saved.name
            st.copy(customOverlays = st.customOverlays.filter { it.name != name && it.name != start.name } + saved.copy(name = name))
        }
        editor = null
    } }
}

@Composable
private fun DiagnosticsTab(c: AppContainer) {
    val ctx = LocalContext.current
    var text by remember { mutableStateOf("Collecting…") }
    LaunchedEffect(Unit) {
        while (true) {
            text = withContext(Dispatchers.Default) { DiagnosticsReport.build(c, ctx) }
            delay(1500)
        }
    }
    var caps by remember { mutableStateOf<String?>(null) }
    Column(Modifier.verticalScroll(rememberScrollState())) {
        TextButton({
            (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("diagnostics", text))
            Toast.makeText(ctx, "Diagnostics copied", Toast.LENGTH_SHORT).show()
        }) { Text("Copy as text") }
        // every rear camera (including lenses hidden inside a logical camera) and which lens buttons the app offers; for checking a phone
        TextButton({ caps = if (caps == null) c.engine.capabilitiesReport() else null }) { Text(if (caps == null) "Camera capabilities report" else "Hide camera capabilities report") }
        caps?.let { report ->
            Row {
                TextButton({
                    ctx.startActivity(android.content.Intent.createChooser(android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                        type = "text/plain"; putExtra(android.content.Intent.EXTRA_SUBJECT, "Camera capabilities ${android.os.Build.MODEL}"); putExtra(android.content.Intent.EXTRA_TEXT, report)
                    }, "Share camera report"))
                }) { Text("Share") }
                TextButton({
                    (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("camera capabilities", report))
                    Toast.makeText(ctx, "Camera report copied", Toast.LENGTH_SHORT).show()
                }) { Text("Copy") }
            }
            Text(report, fontFamily = FontFamily.Monospace, fontSize = 12.sp, lineHeight = 13.sp)
        }
        if (c.engine.hiddenLensCount > 0) TextButton({ c.engine.resetHiddenLenses(); Toast.makeText(ctx, "Hidden lenses will be offered again", Toast.LENGTH_SHORT).show() }) {
            Text("Show ${c.engine.hiddenLensCount} hidden lens button(s) again")
        }
        Text(text, fontFamily = FontFamily.Monospace, fontSize = 12.sp, lineHeight = 13.sp)
    }
}

@Composable
private fun OverlayEditorDialog(start: OverlayConfig, onDismiss: () -> Unit, onSave: (OverlayConfig) -> Unit) {
    var o by remember { mutableStateOf(start) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Custom overlay") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(o.name, { o = o.copy(name = it) }, label = { Text("Name") }, singleLine = true)
                Text("Start from:", fontSize = 12.sp)
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    OverlayPresets.ALL.forEach { p -> TextButton({ o = com.fieldsurvey.core.HudElements.apply(o, com.fieldsurvey.core.HudElements.of(p)) }) { Text(p.name, fontSize = 12.sp) } }
                }
                HudElementsEditor(com.fieldsurvey.core.HudElements.of(o)) { o = com.fieldsurvey.core.HudElements.apply(o, it) }
                Text("Graphics are burned into saved _HUD.jpg copies. The live camera view has its own switches in Settings › HUD.", fontSize = 12.sp)
                Text("Line order (photos can override it in the gallery)", fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
                HudOrderEditor(o.fieldOrder, com.fieldsurvey.core.HudOrder.shownFields(o)) { o = o.copy(fieldOrder = it) }
                SwitchRow("Background shading", o.backgroundShading) { o = o.copy(backgroundShading = it) }
                CycleRow("North reference", o.northReference.name) { o = o.copy(northReference = if (o.northReference == NorthReference.TRUE) NorthReference.MAGNETIC else NorthReference.TRUE) }
                CycleRow("Coordinates", o.coordinateMode.name) { o = o.copy(coordinateMode = CoordMode.values()[(o.coordinateMode.ordinal + 1) % CoordMode.values().size]) }
                CycleRow("Placement", o.placement.name) { o = o.copy(placement = OverlayPlacement.values()[(o.placement.ordinal + 1) % OverlayPlacement.values().size]) }
                Text("Text size ${String.format(Locale.ROOT, "%.1f", o.textSizeFraction * 100)}% of the shorter side", fontSize = 12.sp)
                Slider(o.textSizeFraction.toFloat(), { o = o.copy(textSizeFraction = it.toDouble()) }, valueRange = 0.015f..0.06f)
                Text("Text opacity ${(o.textOpacity * 100).toInt()}%", fontSize = 12.sp)
                Slider(o.textOpacity.toFloat(), { o = o.copy(textOpacity = it.toDouble()) }, valueRange = 0.3f..1f)
                ColorSwatchRow("Text colour", null, o.textColorArgb, allowDefault = false) { it?.let { argb -> o = o.copy(textColorArgb = argb) } }
                ColorSwatchRow("Crosshair colour", null, o.crosshairColorArgb, allowDefault = false) { it?.let { argb -> o = o.copy(crosshairColorArgb = argb) } }
            }
        },
        confirmButton = { TextButton({ onSave(o) }) { Text("Save") } },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } },
    )
}

private fun fmt(v: Double) = String.format(Locale.ROOT, "%.2f", v)

/** A collapsible group of settings. Open/closed survives rotation; the title row is the toggle. */
@Composable
private fun Section(title: String, defaultOpen: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
    var open by androidx.compose.runtime.saveable.rememberSaveable(title) { mutableStateOf(defaultOpen) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            Modifier.fillMaxWidth().testTag("section_$title")
                .semantics { role = Role.Button; stateDescription = if (open) "Expanded" else "Collapsed" }
                .clickable { open = !open }.padding(top = 10.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            Text(if (open) "▾" else "▸", color = MaterialTheme.colorScheme.primary)
        }
        if (open) content()
    }
}

@Composable
private fun SwitchRow(label: String, value: Boolean, onChange: (Boolean) -> Unit) {
    // the whole row (label included) flips the switch, not just the small switch itself
    Row(Modifier.fillMaxWidth().toggleable(value, role = Role.Switch, onValueChange = onChange), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), fontSize = 14.sp)
        Switch(value, null)
    }
}

@Composable
private fun CheckRow(label: String, value: Boolean, tag: String? = null, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().toggleable(value, role = Role.Checkbox, onValueChange = onChange).then(if (tag != null) Modifier.testTag(tag) else Modifier),
        verticalAlignment = Alignment.CenterVertically) {
        androidx.compose.material3.Checkbox(value, null, modifier = Modifier.minimumInteractiveComponentSize())
        Text(label, Modifier.weight(1f), fontSize = 14.sp)
    }
}

@Composable
private fun CycleRow(label: String, value: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), fontSize = 14.sp)
        TextButton(onClick) { Text(value) }
    }
}

@Composable
private fun Num(label: String, value: String, modifier: Modifier, onChange: (String) -> Unit) {
    OutlinedTextField(value, onChange, label = { Text(label, fontSize = 12.sp) }, singleLine = true, modifier = modifier, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
}
