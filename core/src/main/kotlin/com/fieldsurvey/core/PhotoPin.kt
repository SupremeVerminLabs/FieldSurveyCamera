package com.fieldsurvey.core

/** A marker to create from a photo's recorded camera position (so the marker guide can walk back to where it was taken). */
data class PhotoPinSpec(val name: String, val latitude: Double, val longitude: Double, val altitudeMslM: Double?, val note: String, val source: String)

object PhotoPin {
    const val SOURCE_PREFIX = "photo:"

    /** One marker per photo: the source string is stable per capture so pinning twice can be recognised. */
    fun sourceFor(r: CaptureRecord): String = SOURCE_PREFIX + r.captureId

    /**
     * The photo's own recorded camera position, as it was saved. Null when the photo has no usable position (never guessed).
     * A last-known (stale) position is still pinned but the note says so, because it may be well away from where the photo was taken.
     */
    fun from(r: CaptureRecord): PhotoPinSpec? {
        val lat = r.location.latitude ?: return null
        val lon = r.location.longitude ?: return null
        if (!lat.isFinite() || !lon.isFinite() || lat !in -90.0..90.0 || lon !in -180.0..180.0) return null
        val label = r.user.title?.takeIf { it.isNotBlank() } ?: r.originalFilename
        val note = buildString {
            append("Photo spot: ${r.originalFilename}")
            r.location.horizontalAccuracyM?.let { append("; GPS ±${Math.round(it)} m") }
            if (r.location.isLastKnown) append("; position was last-known, not current")
        }
        return PhotoPinSpec("Spot: $label", lat, lon, r.location.altitudeMslM, note, sourceFor(r))
    }
}
