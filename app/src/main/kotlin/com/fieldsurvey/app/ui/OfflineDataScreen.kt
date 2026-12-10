package com.fieldsurvey.app.ui

import android.net.Uri
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.fieldsurvey.app.AppContainer
import com.fieldsurvey.app.map.DatasetInfo
import com.fieldsurvey.app.map.DatasetKind
import com.fieldsurvey.app.map.ImportCancelled
import com.fieldsurvey.app.map.ImportProgress
import com.fieldsurvey.core.LocationPolicy
import com.fieldsurvey.core.SurfaceKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

private fun fmtBytes(b: Long) = when { b >= 1L shl 30 -> String.format(Locale.ROOT, "%.2f GB", b / 1073741824.0); b >= 1L shl 20 -> String.format(Locale.ROOT, "%.1f MB", b / 1048576.0); else -> "${b / 1024} KB" }

@Composable
fun OfflineDataScreen(c: AppContainer, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    val datasets by c.datasets.datasets.collectAsStateWithLifecycle()
    var progress by remember { mutableStateOf<ImportProgress?>(null) }
    var log by remember { mutableStateOf(listOf<String>()) }
    var surface by remember { mutableStateOf(SurfaceKind.UNKNOWN) }
    var help by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf<DatasetInfo?>(null) }
    val cancel = remember { AtomicBoolean(false) }
    var busy by remember { mutableStateOf(false) }
    val here = remember { LocationPolicy.assess(c.location.latest, SystemClock.elapsedRealtimeNanos()).fix }
    var cacheBytes by remember { mutableLongStateOf(0L) }
    LaunchedEffect(datasets, busy) { cacheBytes = withContext(Dispatchers.IO) { File(c.app.cacheDir, "tiles").walkTopDown().filter { it.isFile }.sumOf { it.length() } } }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris: List<Uri> ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        cancel.set(false); busy = true
        scope.launch {
            for (u in uris) {
                if (cancel.get()) break
                val msg = withContext(Dispatchers.IO) {
                    try {
                        val info = c.datasets.import(u, surface, { p -> progress = p }, { cancel.get() })
                        "Imported ${info.name} (${info.kind.label})" + if (info.warnings.isNotEmpty()) ": " + info.warnings.joinToString("; ") else ""
                    } catch (e: ImportCancelled) { "Import cancelled; nothing was kept" }
                    catch (e: Exception) { "Not imported: ${e.message}" }
                }
                log = listOf(msg) + log
            }
            progress = null; busy = false
        }
    }

    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.safeDrawingPadding().padding(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row {
                TextButton(onBack) { Text("‹ Map") }
                Text("Offline data", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f).padding(start = 4.dp, top = 12.dp))
                TextButton({ help = !help }) { Text(if (help) "Hide help" else "Help") }
            }
            if (help) HelpText()
            Text("Elevation GeoTIFFs: what do they contain?", fontSize = 12.sp)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                SurfaceKind.values().forEach { k -> FilterChip(surface == k, { surface = k }, { Text(k.label, fontSize = 12.sp) }) }
            }
            if (!busy) Button({ picker.launch(arrayOf("*/*")) }, Modifier.fillMaxWidth().testTag("import_dataset")) { Text("Import files…") }
            else Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val p = progress
                Text(p?.let { "${it.stage} ${it.name}: ${fmtBytes(it.copied)}" + (it.total?.let { t -> " of ${fmtBytes(t)}" } ?: "") } ?: "Starting…", fontSize = 12.sp, modifier = Modifier.weight(1f))
                TextButton({ cancel.set(true) }) { Text("Cancel") }
            }
            // capture the values: the lambda runs later, when the import may already have finished and cleared `progress` (that was the crash)
            progress?.let { pr -> val t = pr.total; if (t != null && t > 0) LinearProgressIndicator({ (pr.copied.toFloat() / t).coerceIn(0f, 1f) }, Modifier.fillMaxWidth()) }
            log.take(4).forEach { Text(it, fontSize = 12.sp, color = if (it.startsWith("Not")) Color(0xFFFF8A80) else Color.Unspecified) }

            val dems = datasets.filter { it.kind == DatasetKind.DEM && it.enabled }
            if (here != null && dems.isNotEmpty() && dems.none { it.covers(here.latitude, here.longitude) })
                Text("None of your enabled elevation datasets covers your current position.", fontSize = 12.sp, color = Color(0xFFFFB74D))
            val srtm = c.targets.tileNames()
            Text("SRTM fallback tiles: ${if (srtm.isEmpty()) "none (import .hgt in Settings → Crosshair coordinates)" else srtm.joinToString(", ")}", fontSize = 11.sp)
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Text("Rendered terrain cache: ${fmtBytes(cacheBytes)}", fontSize = 11.sp, modifier = Modifier.weight(1f))
                TextButton({ c.tileServer.clearTerrainCache(); cacheBytes = 0 }) { Text("Clear") }
            }
            HorizontalDivider()
            if (datasets.isEmpty()) Text("Nothing imported yet.", fontSize = 13.sp)
            LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items(datasets.reversed(), key = { it.id }) { d -> DatasetCard(c, d, onDelete = { confirmDelete = d }) }
            }
        }
    }
    confirmDelete?.let { d ->
        AlertDialog(onDismissRequest = { confirmDelete = null }, title = { Text("Remove ${d.name}?") },
            text = { Text("Deletes the app's copy (${fmtBytes(d.bytes)}). The file you imported from is not touched.") },
            confirmButton = { TextButton({ c.datasets.delete(d.id); c.tileServer.clearTerrainCache(); confirmDelete = null }) { Text("Remove") } },
            dismissButton = { TextButton({ confirmDelete = null }) { Text("Cancel") } })
    }
}

@Composable
private fun DatasetCard(c: AppContainer, d: DatasetInfo, onDelete: () -> Unit) {
    val preferred = c.datasets.preferred() == d.id
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(Color(0x14FFFFFF)).padding(8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(d.name, fontSize = 14.sp)
                Text("${d.kind.label} · ${fmtBytes(d.bytes)} · ${d.originalName}", fontSize = 11.sp)
            }
            Switch(d.enabled, { v -> c.datasets.update(d.id) { it.copy(enabled = v) } })
        }
        val lines = buildList {
            d.bounds?.let { b -> add(String.format(Locale.ROOT, "Covers %.5f..%.5f N, %.5f..%.5f E", b[0], b[2], b[1], b[3])) }
            d.resolutionM?.let { add(String.format(Locale.ROOT, "Resolution %.2f m", it) + (d.maxZoom?.let { z -> " (full detail from zoom $z)" } ?: "")) }
            d.crs?.let { add("Coordinates: $it") }
            d.datumNote?.let { add(it) }
            d.verticalInfo?.let { add("Heights: $it") }
            if (d.kind == DatasetKind.DEM) add("Contents: ${d.surface.label}")
            if (d.minM != null && d.maxM != null) add(String.format(Locale.ROOT, "Elevations about %.0f to %.0f m", d.minM, d.maxM))
            d.overviews?.let { add(if (it == 0) "No overviews (slower when zoomed out)" else "$it overview level(s)") }
            d.format?.let { f -> add("Tiles: $f, zoom ${d.minZoom}–${d.maxZoom}") }
            d.featureCount?.let { add("$it feature(s)" + (d.overlayCount?.takeIf { n -> n > 0 }?.let { n -> ", $n image overlay(s)" } ?: "")) }
            d.attribution?.let { add("Source: $it") }
        }
        lines.forEach { Text(it, fontSize = 11.sp) }
        d.warnings.forEach { Text("⚠ $it", fontSize = 11.sp, color = Color(0xFFFFB74D)) }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            if (d.kind == DatasetKind.DEM) {
                TextButton({ c.datasets.setPreferred(if (preferred) null else d.id) }) { Text(if (preferred) "★ Preferred (unpin)" else "☆ Prefer this") }
                SurfaceKind.values().filter { it != d.surface }.forEach { k -> TextButton({ c.datasets.update(d.id) { it.copy(surface = k) } }) { Text("Mark ${k.label}", fontSize = 12.sp) } }
            }
            TextButton(onDelete) { Text("Remove") }
        }
    }
}

@Composable
private fun HelpText() {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(Color(0x14FFFFFF)).padding(8.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        listOf(
            "Elevation: single-band GeoTIFF DEMs (USGS 3DEP 1 m / 1/3\", or GDAL output) in WGS84/NAD83 geographic or UTM. Others are refused with the gdalwarp command to fix them.",
            "Imagery and scanned maps: raster MBTiles (QGIS \"Generate XYZ tiles\", or gdal_translate -of MBTILES). KMZ ground overlays also work.",
            "Google Earth projects: KML/KMZ with folders, styles, points, paths, polygons and image overlays. Online network links are skipped with a note.",
            "Raw LiDAR (LAS/LAZ): make a bare-earth DEM on a computer first: PDAL ground filter + writers.gdal at 1 m, then gdal_translate -co TILED=YES -co COMPRESS=DEFLATE -co PREDICTOR=3 and gdaladdo for overviews. See docs/OFFLINE_MAP_DESIGN.md.",
            "Files are copied into the app; your original files are never changed. The app never bulk-downloads online maps. The optional USGS online layers (US only) are shown live when you have signal and fall back to the built-in and imported maps without it.",
        ).forEach { Text("• $it", fontSize = 12.sp) }
    }
}
