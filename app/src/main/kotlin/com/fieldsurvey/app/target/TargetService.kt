package com.fieldsurvey.app.target

import android.content.Context
import android.net.Uri
import com.fieldsurvey.app.settings.TargetMethod
import com.fieldsurvey.core.CaptureRecord
import com.fieldsurvey.core.HgtTiles
import com.fieldsurvey.core.TargetEstimator
import com.fieldsurvey.core.TargetResult
import java.io.File
import java.util.zip.ZipInputStream

/** Crosshair target estimation for the app: picks the method, owns the imported terrain tiles. All results are ESTIMATES. */
class TargetService(private val context: Context) {
    val demDir: File = File(context.filesDir, "dem").apply { mkdirs() }
    @Volatile private var tiles = HgtTiles(demDir)

    fun tileNames(): List<String> = tiles.tileNames()

    /** Imported LiDAR/DEM layers (set by AppContainer); used before SRTM wherever they cover. */
    @Volatile var highResTerrain: () -> com.fieldsurvey.core.CompositeTerrain? = { null }

    /** SRTM tiles with the lat/lon box they cover (south, west, north, east), or null when none are imported. */
    fun srtm(): Pair<com.fieldsurvey.core.ElevationModel, DoubleArray>? {
        val boxes = tileNames().mapNotNull { HgtTiles.parseName(it) }
        if (boxes.isEmpty()) return null
        return tiles to doubleArrayOf(boxes.minOf { it.first }.toDouble(), boxes.minOf { it.second }.toDouble(), boxes.maxOf { it.first } + 1.0, boxes.maxOf { it.second } + 1.0)
    }

    /** [direction] overrides the crosshair with another (true bearing, elevation), e.g. a point tapped on the photo. */
    fun estimate(r: CaptureRecord, method: TargetMethod, cameraHeightM: Double, knownTargetElevationM: Double?, direction: Pair<Double, Double>? = null): TargetResult {
        val o0 = TargetEstimator.observationOf(r)
            ?: return TargetResult.NotApplicable("Needs a GPS position and a measured TRUE bearing (not near-vertical) in this record")
        val o = if (direction == null) o0 else o0.copy(bearingTrueDeg = direction.first, elevationDeg = direction.second)
        return when (method) {
            TargetMethod.GROUND -> TargetEstimator.groundPlane(o, cameraHeightM)
            TargetMethod.KNOWN_ELEVATION -> knownTargetElevationM?.let { TargetEstimator.knownElevation(o, it) }
                ?: TargetResult.NotApplicable("Enter the target's elevation (metres above sea level) first")
            TargetMethod.TERRAIN -> {
                // imported LiDAR/DEMs first (finest wins), SRTM elsewhere; the composite already includes SRTM as its fallback
                val t = highResTerrain()?.takeIf { it.layers.isNotEmpty() }
                if (t == null && tileNames().isEmpty()) TargetResult.NotApplicable("Import terrain first: SRTM tiles (.hgt) in Settings, or a LiDAR DEM in Map → Offline data")
                else TargetEstimator.terrain(o, t ?: tiles, cameraHeightM)
            }
        }
    }

    /** A point at a distance the user entered, along this photo's measured direction. */
    fun manualRange(r: CaptureRecord, rangeM: Double, kind: com.fieldsurvey.core.RangeKind, rangeSigmaM: Double?): TargetResult {
        val o = TargetEstimator.observationOf(r)
            ?: return TargetResult.NotApplicable("Needs a GPS position and a measured TRUE bearing (not near-vertical) in this record")
        return TargetEstimator.manualRange(o, rangeM, kind, rangeSigmaM)
    }

    fun triangulate(a: CaptureRecord, b: CaptureRecord): TargetResult {
        val oa = TargetEstimator.observationOf(a) ?: return TargetResult.NotApplicable("This photo has no usable position/true bearing")
        val ob = TargetEstimator.observationOf(b) ?: return TargetResult.NotApplicable("The other photo has no usable position/true bearing")
        return TargetEstimator.triangulate(oa, ob)
    }

    /** Copies .hgt files (or .hgt entries inside .zip files) into the tile folder. Returns (imported names, problems). */
    fun import(uris: List<Uri>): Pair<List<String>, List<String>> {
        val ok = ArrayList<String>(); val bad = ArrayList<String>()
        for (u in uris) {
            // the real file name: picks from Downloads or Drive have addresses like msf:1234 that don't end in the name
            val name = runCatching { androidx.documentfile.provider.DocumentFile.fromSingleUri(context, u)?.name }.getOrNull()
                ?: u.lastPathSegment?.substringAfterLast('/') ?: "file"
            try {
                context.contentResolver.openInputStream(u)?.use { input ->
                    if (name.endsWith(".zip", ignoreCase = true)) {
                        ZipInputStream(input.buffered()).use { zip ->
                            var e = zip.nextEntry; var entries = 0
                            while (e != null && ++entries <= MAX_ZIP_ENTRIES) {
                                val n = e.name.substringAfterLast('/')
                                if (!e.isDirectory && HgtTiles.parseName(n) != null) {
                                    val dest = File(demDir, n.uppercase().replace(".HGT", ".hgt"))
                                    // a real 1" tile is 25.9 MB; anything longer is not a tile (or is a zip bomb), so stop and remove it
                                    if (copyCapped(zip, dest, MAX_TILE_BYTES)) ok += n else { dest.delete(); bad += "$n: larger than an SRTM tile, skipped" }
                                }
                                e = zip.nextEntry
                            }
                        }
                    } else if (HgtTiles.parseName(name) != null) {
                        // same cap as a tile inside a zip, so a wrong huge file cannot fill the phone before the size check
                        val dest = File(demDir, name.uppercase().replace(".HGT", ".hgt"))
                        if (copyCapped(input, dest, MAX_TILE_BYTES)) ok += name else { dest.delete(); bad += "$name: larger than an SRTM tile, skipped" }
                    } else bad += "$name: not a tile name like N38W121.hgt (or a .zip containing them)"
                } ?: run { bad += "$name: could not be opened" }
            } catch (e: Exception) { bad += "$name: ${e.message}" }
        }
        // validate sizes; drop anything that is not a 1" or 3" SRTM tile
        demDir.listFiles()?.forEach { f ->
            if (f.length() != 3601L * 3601 * 2 && f.length() != 1201L * 1201 * 2) { bad += "${f.name}: unexpected size ${f.length()} bytes (not an SRTM tile); removed"; f.delete(); ok -= f.name }
        }
        reload()
        return ok to bad
    }

    fun deleteAll() { tiles.close(); demDir.listFiles()?.forEach { it.delete() }; reload() }

    private fun reload() { tiles.close(); tiles = HgtTiles(demDir) }
}

private const val MAX_ZIP_ENTRIES = 500
private const val MAX_TILE_BYTES = 3601L * 3601 * 2

/** Copies [input] to [dest], giving up (false) as soon as more than [max] bytes would be written. */
private fun copyCapped(input: java.io.InputStream, dest: File, max: Long): Boolean {
    var total = 0L
    dest.outputStream().use { o ->
        val buf = ByteArray(64 * 1024)
        while (true) {
            val n = input.read(buf); if (n < 0) break
            total += n; if (total > max) return false
            o.write(buf, 0, n)
        }
    }
    return true
}
