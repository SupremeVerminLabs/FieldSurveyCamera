package com.fieldsurvey.app.capture

import androidx.exifinterface.media.ExifInterface
import com.fieldsurvey.core.BearingStatus
import com.fieldsurvey.core.CaptureRecord
import com.fieldsurvey.core.ExifFormat
import com.fieldsurvey.core.ExifOrientation
import java.io.File
import java.time.Instant
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/**
 * Writes standard EXIF tags into the JPEG IN PLACE using ExifInterface, which edits metadata segments only — the
 * compressed image data is never decoded or re-encoded. The full-precision truth lives in the JSON sidecar; EXIF is a
 * convenience for other software. String encodings come from the unit-tested [ExifFormat].
 *
 * Rules (never overstate): GPSImgDirection is written only when the bearing was MEASURED and not stale. A last-known
 * fix still gets GPS coordinates, but its GPSDateStamp/TimeStamp are the FIX time (not the photo time), so the age
 * is recoverable from EXIF alone; the sidecar carries the explicit last_known label.
 */
object ExifWriter {
    private val DATE = DateTimeFormatter.ofPattern("yyyy:MM:dd")
    private val TIME = DateTimeFormatter.ofPattern("HH:mm:ss")

    /** Result of inspecting the JPEG before we write: used to decide the orientation tag. */
    data class Existing(val orientation: Int?)

    fun readExisting(path: String): Existing {
        val o = ExifInterface(path).getAttributeInt(ExifInterface.TAG_ORIENTATION, 0)
        return Existing(o.takeIf { it in 1..8 })
    }

    /**
     * @param orientationToSet EXIF orientation to store, or null to keep what the camera pipeline already wrote.
     * @return the orientation tag actually present in the file after saving.
     */
    fun write(path: String, record: CaptureRecord, appLabel: String, orientationToSet: Int?): Int {
        val exif = ExifInterface(path)
        if (orientationToSet != null) exif.setAttribute(ExifInterface.TAG_ORIENTATION, orientationToSet.toString())

        val zdt = ZonedDateTime.ofInstant(Instant.ofEpochMilli(record.time.epochMs), java.time.ZoneId.of(record.time.timezoneId))
        exif.setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, ExifFormat.dateTime(zdt.toLocalDateTime()))
        exif.setAttribute(ExifInterface.TAG_DATETIME_DIGITIZED, ExifFormat.dateTime(zdt.toLocalDateTime()))
        exif.setAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL, record.time.utcOffset)
        exif.setAttribute(ExifInterface.TAG_OFFSET_TIME_DIGITIZED, record.time.utcOffset)
        exif.setAttribute(ExifInterface.TAG_SOFTWARE, appLabel)
        // Lens/zoom: standard tags only, and only where the camera did not already write them (its own values are kept)
        record.camera.optics?.calculated?.let { k ->
            if (exif.getAttribute(ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM) == null)
                k.equivalentFocalMm?.let { exif.setAttribute(ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM, Math.round(it).toString()) }
            if (exif.getAttribute(ExifInterface.TAG_DIGITAL_ZOOM_RATIO) == null)
                k.digitalZoom?.let { exif.setAttribute(ExifInterface.TAG_DIGITAL_ZOOM_RATIO, "${Math.round(it * 1000)}/1000") }
        }
        if (exif.getAttribute(ExifInterface.TAG_FOCAL_LENGTH) == null)
            record.camera.focalLengthMm?.let { exif.setAttribute(ExifInterface.TAG_FOCAL_LENGTH, "${Math.round(it * 1000)}/1000") }
        record.user.title?.takeIf { it.isNotBlank() }?.let { exif.setAttribute(ExifInterface.TAG_IMAGE_DESCRIPTION, it) }

        val l = record.location
        val lat = l.latitude; val lon = l.longitude
        if (lat != null && lon != null) {
            exif.setAttribute(ExifInterface.TAG_GPS_LATITUDE, ExifFormat.gpsCoordinate(lat))
            exif.setAttribute(ExifInterface.TAG_GPS_LATITUDE_REF, ExifFormat.latRef(lat))
            exif.setAttribute(ExifInterface.TAG_GPS_LONGITUDE, ExifFormat.gpsCoordinate(lon))
            exif.setAttribute(ExifInterface.TAG_GPS_LONGITUDE_REF, ExifFormat.lonRef(lon))
            // EXIF GPSAltitude is defined relative to sea level: only the MSL value qualifies. The ellipsoid height stays in the JSON.
            l.altitudeMslM?.let {
                exif.setAttribute(ExifInterface.TAG_GPS_ALTITUDE, ExifFormat.altitude(it))
                exif.setAttribute(ExifInterface.TAG_GPS_ALTITUDE_REF, ExifFormat.altitudeRef(it))
            }
            l.fixUtcIso?.let { iso ->
                val fix = ZonedDateTime.parse(iso).withZoneSameInstant(ZoneOffset.UTC)
                exif.setAttribute(ExifInterface.TAG_GPS_DATESTAMP, fix.format(DATE))
                exif.setAttribute(ExifInterface.TAG_GPS_TIMESTAMP, fix.format(TIME))
            }
        }

        val o = record.orientation
        val measured = record.validity.bearing == "MEASURED" && o.bearingStatus == BearingStatus.MEASURED.name
        if (measured) {
            val trueB = o.trueBearingCorrectedDeg
            val magB = o.magneticBearingCorrectedDeg
            when {
                trueB != null -> { exif.setAttribute(ExifInterface.TAG_GPS_IMG_DIRECTION, ExifFormat.direction(trueB)); exif.setAttribute(ExifInterface.TAG_GPS_IMG_DIRECTION_REF, "T") }
                magB != null -> { exif.setAttribute(ExifInterface.TAG_GPS_IMG_DIRECTION, ExifFormat.direction(magB)); exif.setAttribute(ExifInterface.TAG_GPS_IMG_DIRECTION_REF, "M") }
            }
        }
        exif.saveAttributes()
        return ExifInterface(path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
    }

    fun orientationFor(rotationDegrees: Int) = ExifOrientation.fromRotationDegrees(rotationDegrees)
}
