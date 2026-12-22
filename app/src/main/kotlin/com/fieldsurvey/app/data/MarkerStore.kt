package com.fieldsurvey.app.data

import android.content.Context
import android.net.Uri
import com.fieldsurvey.core.KmlPins
import com.fieldsurvey.core.Marker
import com.fieldsurvey.core.MarkerJson
import com.fieldsurvey.core.PhotoPinSpec
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.util.UUID
import java.util.zip.ZipInputStream

/** Saved map markers (pins), stored as markers.json in app storage. */
private const val MAX_KML_BYTES = 32 * 1000 * 1000   // pin files are small; this only stops absurd inputs
/** Range-limit group of find markers (points tapped on photos to walk back to). */
const val FIND_SOURCE = "find"

class MarkerStore(private val context: Context) {
    private val file = File(context.filesDir, "markers.json")
    private val _markers = MutableStateFlow(load())
    val markers: StateFlow<List<Marker>> = _markers
    /** Marker the HUD guides to, or null. */
    private val _active = MutableStateFlow<String?>(null)
    val active: StateFlow<String?> = _active

    private fun load(): List<Marker> {
        val r = com.fieldsurvey.core.SafeFile.read(file, emptyList()) { MarkerJson.decode(it) }
        if (r.error != null) DiagnosticLog.add("markers.json unreadable (${r.error}); " + (r.setAsideAs?.let { "kept as ${it.name}, starting empty" } ?: "could not set it aside"))
        return r.value
    }

    @Synchronized private fun save(list: List<Marker>) {
        runCatching { com.fieldsurvey.core.SafeFile.writeAtomic(file, MarkerJson.encode(list)) }.onFailure { DiagnosticLog.add("markers.json not saved: ${it.message}") }
        _markers.value = list
    }

    @Synchronized fun add(name: String, lat: Double, lon: Double, altMsl: Double?, note: String?, source: String, tag: String? = null, uncertaintyM: Double? = null): Marker {
        val m = Marker(UUID.randomUUID().toString(), name, lat, lon, altMsl, note, source, tag?.trim()?.ifEmpty { null }, uncertaintyM?.takeIf { it.isFinite() && it > 0 })
        save(_markers.value + m); return m
    }

    /**
     * A find marker: a point tapped on a photo, kept with its 1-sigma uncertainty and the photo and spot it came from, so the camera can draw
     * its search circle and show the photo when you get close. The same photo, spot and position never makes a second marker.
     */
    @Synchronized fun addFind(name: String, lat: Double, lon: Double, altMsl: Double?, note: String, uncertaintyM: Double, photoId: String, pixelU: Double?, pixelV: Double?): Marker {
        _markers.value.firstOrNull { it.photoId == photoId && it.pixelU == pixelU && it.pixelV == pixelV && it.latitude == lat && it.longitude == lon }?.let { return it }
        val m = Marker(UUID.randomUUID().toString(), name, lat, lon, altMsl, note, FIND_SOURCE, null, uncertaintyM.takeIf { it.isFinite() && it > 0 }, photoId, pixelU, pixelV)
        save(_markers.value + m); return m
    }

    /** Result of pinning a photo's spot: the marker, and whether it already existed (one marker per photo, never duplicated). */
    data class Pinned(val marker: Marker, val alreadyExisted: Boolean)

    @Synchronized fun pinPhotoSpot(spec: PhotoPinSpec): Pinned {
        _markers.value.firstOrNull { it.source == spec.source }?.let { return Pinned(it, true) }
        return Pinned(add(spec.name, spec.latitude, spec.longitude, spec.altitudeMslM, spec.note, spec.source), false)
    }

    @Synchronized fun remove(id: String) { save(_markers.value.filterNot { it.id == id }); if (_active.value == id) _active.value = null }
    /** Sets or clears (blank) a marker's tag, the location type used for range limits and grouping. */
    @Synchronized fun setTag(id: String, tag: String?) { save(_markers.value.map { if (it.id == id) it.copy(tag = tag?.trim()?.ifEmpty { null }) else it }) }
    @Synchronized fun removeSource(source: String) { save(_markers.value.filterNot { it.source == source }) }
    fun setActive(id: String?) { _active.value = id }

    /** Imports point placemarks from a .kml or .kmz (e.g. Google My Maps export). Returns how many were added. */
    fun importKml(uri: Uri): Int {
        val name = uri.lastPathSegment?.substringAfterLast('/') ?: "kml"
        val xml = context.contentResolver.openInputStream(uri)?.use { input ->
            // capped so a huge file or a zip bomb is reported instead of running the phone out of memory
            val bytes = com.fieldsurvey.core.BoundedZip.readCapped(input, MAX_KML_BYTES) ?: throw java.io.IOException("$name is larger than ${MAX_KML_BYTES / 1_000_000} MB")
            if (bytes.size > 2 && bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte()) {
                val r = com.fieldsurvey.core.BoundedZip.read(bytes.inputStream(), { it.endsWith(".kml", true) }, maxEntries = 50, maxEntryBytes = MAX_KML_BYTES, maxTotalBytes = MAX_KML_BYTES.toLong())
                r.entries.firstOrNull()?.second?.toString(Charsets.UTF_8) ?: throw java.io.IOException(r.problems.firstOrNull() ?: "No .kml inside $name")
            } else bytes.toString(Charsets.UTF_8)
        } ?: throw java.io.IOException("Could not read $name")
        val pins = KmlPins.parse(xml)
        val src = "kml:" + name.substringBeforeLast('.')
        // read and write the list in one locked step, so a pin added meanwhile is kept (the file is read and parsed outside the lock)
        synchronized(this) { save(_markers.value + pins.map { Marker(UUID.randomUUID().toString(), it.name, it.latitude, it.longitude, it.altitudeM, it.note, src, it.tag) }) }
        return pins.size
    }

    fun kml(): String = MarkerJson.toKml(_markers.value)
}
