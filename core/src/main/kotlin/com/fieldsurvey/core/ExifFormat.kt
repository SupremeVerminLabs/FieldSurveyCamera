package com.fieldsurvey.core

import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import kotlin.math.abs

/** String encodings expected by androidx.exifinterface's setAttribute for GPS/date tags. Pure functions, unit tested. */
object ExifFormat {
    private val DT = DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss")

    /** "deg/1,min/1,sec*10000/10000" of |value|. Integer arithmetic so seconds can never round up to 60. */
    fun gpsCoordinate(value: Double): String {
        val total = Math.round(abs(value) * 3600.0 * 10000.0)
        val perDeg = 3600L * 10000L
        val d = total / perDeg
        val rem = total % perDeg
        val m = rem / (60L * 10000L)
        val s = rem % (60L * 10000L)
        return "$d/1,$m/1,$s/10000"
    }

    fun latRef(lat: Double) = if (lat >= 0) "N" else "S"
    fun lonRef(lon: Double) = if (lon >= 0) "E" else "W"

    fun altitude(m: Double): String = "${Math.round(abs(m) * 1000.0)}/1000"
    fun altitudeRef(m: Double): String = if (m >= 0) "0" else "1"

    /** GPSImgDirection as hundredths of a degree in [0, 360). */
    fun direction(deg: Double): String {
        var v = Math.round(Angles.normalize360(deg) * 100.0)
        if (v >= 36000L) v = 0L
        return "$v/100"
    }

    fun dateTime(t: LocalDateTime): String = t.format(DT)

    fun offset(o: ZoneOffset): String {
        val s = o.totalSeconds
        val sign = if (s < 0) "-" else "+"
        val a = abs(s)
        return "%s%02d:%02d".format(sign, a / 3600, (a % 3600) / 60)
    }
}

/** EXIF Orientation values 1..8 and the geometry needed to map stored-pixel coordinates to the upright (displayed) image. */
object ExifOrientation {
    fun fromRotationDegrees(deg: Int): Int = when (((deg % 360) + 360) % 360) {
        90 -> 6
        180 -> 3
        270 -> 8
        else -> 1
    }

    fun swapsDimensions(o: Int) = o in 5..8

    fun uprightSize(w: Int, h: Int, o: Int): Pair<Int, Int> = if (swapsDimensions(o)) Pair(h, w) else Pair(w, h)

    /** Continuous pixel-edge coordinates in the stored (un-rotated) bitmap -> upright image coordinates. */
    fun storedToUpright(x: Double, y: Double, w: Double, h: Double, o: Int): Pair<Double, Double> = when (o) {
        2 -> Pair(w - x, y)
        3 -> Pair(w - x, h - y)
        4 -> Pair(x, h - y)
        5 -> Pair(y, x)
        6 -> Pair(h - y, x)
        7 -> Pair(h - y, w - x)
        8 -> Pair(y, w - x)
        else -> Pair(x, y)
    }

    /** Inverse of [storedToUpright]. */
    fun uprightToStored(u: Double, v: Double, w: Double, h: Double, o: Int): Pair<Double, Double> = when (o) {
        2 -> Pair(w - u, v)
        3 -> Pair(w - u, h - v)
        4 -> Pair(u, h - v)
        5 -> Pair(v, u)
        6 -> Pair(v, h - u)
        7 -> Pair(w - v, h - u)
        8 -> Pair(w - v, u)
        else -> Pair(u, v)
    }
}
