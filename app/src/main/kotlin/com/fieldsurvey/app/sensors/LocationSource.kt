package com.fieldsurvey.app.sensors

import android.annotation.SuppressLint
import android.content.Context
import android.hardware.GeomagneticField
import android.location.GnssStatus
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.location.altitude.AltitudeConverter
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import com.fieldsurvey.app.data.DiagnosticLog
import com.fieldsurvey.core.LocationFix
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * GPS location without Google Play services (works fully offline). Keeps the most recent fix; the capture path decides
 * with LocationPolicy whether it is CURRENT or LAST_KNOWN — a stale fix is never silently presented as current.
 * Requires ACCESS_FINE_LOCATION to have been granted before [start].
 */
class LocationSource(private val context: Context) : LocationListener {
    private val lm = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
    private val _fix = MutableStateFlow<LocationFix?>(null)
    val fix: StateFlow<LocationFix?> = _fix
    @Volatile var latest: LocationFix? = null; private set
    @Volatile var providerEnabled: Boolean = false; private set
    @Volatile var started: Boolean = false; private set
    /** Last reason MSL altitude could not be added (diagnostics); null when the last fix had MSL. */
    @Volatile var mslNote: String? = null; private set
    /** Optional tap for the field-test sensor recorder; null when not recording. */
    @Volatile var tap: ((LocationFix) -> Unit)? = null

    /** Speed and course from the latest fix (null parts when the receiver gave none), for the optional travel line. */
    data class Motion(val speedMps: Double?, val courseDeg: Double?, val elapsedRealtimeNs: Long)
    @Volatile var motion: Motion? = null; private set
    /** Satellites used in the fix / in view, from the GNSS status callback; null until it has reported. */
    @Volatile var satsUsed: Int? = null; private set
    @Volatile var satsVisible: Int? = null; private set
    private val gnssCallback = object : GnssStatus.Callback() {
        override fun onSatelliteStatusChanged(status: GnssStatus) {
            var used = 0
            for (i in 0 until status.satelliteCount) if (status.usedInFix(i)) used++
            satsUsed = used; satsVisible = status.satelliteCount
        }
    }
    private var gnssRegistered = false

    // Fixes are delivered on a worker thread because the MSL conversion may load its geoid data from disk.
    private var thread: HandlerThread? = null
    private val converter: Any? = if (Build.VERSION.SDK_INT >= 34) AltitudeConverter() else null

    @SuppressLint("MissingPermission")
    fun start() {
        if (started) return
        started = true
        providerEnabled = lm.isProviderEnabled(LocationManager.GPS_PROVIDER)
        val t = HandlerThread("location").also { it.start() }
        thread = t
        val handler = Handler(t.looper)
        try {
            if (lm.allProviders.contains(LocationManager.GPS_PROVIDER)) {
                lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, this, t.looper)
            }
            try {
                gnssRegistered = lm.registerGnssStatusCallback({ r -> handler.post(r) }, gnssCallback)
            } catch (e: SecurityException) { gnssRegistered = false }
            // Seed with the system's last-known fix; it is aged by LocationPolicy so it can never pass as current.
            lm.getLastKnownLocation(LocationManager.GPS_PROVIDER)?.let { l -> handler.post { accept(l) } }
        } catch (e: SecurityException) {
            started = false; t.quitSafely(); thread = null
        }
    }

    fun stop() {
        if (!started) return
        lm.removeUpdates(this); started = false
        if (gnssRegistered) { lm.unregisterGnssStatusCallback(gnssCallback); gnssRegistered = false }
        satsUsed = null; satsVisible = null
        thread?.quitSafely(); thread = null
    }

    override fun onLocationChanged(location: Location) = accept(location)
    override fun onProviderEnabled(provider: String) { if (provider == LocationManager.GPS_PROVIDER) providerEnabled = true }
    override fun onProviderDisabled(provider: String) { if (provider == LocationManager.GPS_PROVIDER) providerEnabled = false }

    /** Mean-sea-level height for [l]: the platform's own value if present, else the offline geoid conversion (API 34+). Never guessed. */
    private fun msl(l: Location): Pair<Double?, Double?> {
        if (Build.VERSION.SDK_INT < 34) { mslNote = "MSL altitude needs Android 14+"; return null to null }
        if (!l.hasAltitude()) { mslNote = "Fix has no altitude"; return null to null }
        if (!l.hasMslAltitude()) {
            try {
                (converter as AltitudeConverter).addMslAltitudeToLocation(context, l)
            } catch (e: Exception) {
                mslNote = "MSL conversion failed: ${e.javaClass.simpleName}: ${e.message}"
                DiagnosticLog.add(mslNote!!)
                return null to null
            }
        }
        if (!l.hasMslAltitude()) { mslNote = "MSL altitude unavailable"; return null to null }
        mslNote = null
        return l.mslAltitudeMeters to (if (l.hasMslAltitudeAccuracy()) l.mslAltitudeAccuracyMeters.toDouble() else null)
    }

    private fun accept(l: Location) {
        val (mslM, mslAcc) = msl(l)
        val f = LocationFix(
            latitude = l.latitude, longitude = l.longitude,
            altitudeM = if (l.hasAltitude()) l.altitude else null,
            horizontalAccuracyM = if (l.hasAccuracy()) l.accuracy.toDouble() else null,
            verticalAccuracyM = if (l.hasVerticalAccuracy()) l.verticalAccuracyMeters.toDouble() else null,
            provider = l.provider,
            fixElapsedRealtimeNs = l.elapsedRealtimeNanos,
            fixUtcMs = l.time,
            altitudeMslM = mslM, altitudeMslAccuracyM = mslAcc,
            isMock = l.isMock,                      // API 31+ (minSdk 31). Recorded, never used to filter fixes.
            satellitesUsed = satsUsed, satellitesInView = satsVisible,
        )
        motion = Motion(if (l.hasSpeed()) l.speed.toDouble() else null, if (l.hasBearing()) l.bearing.toDouble() else null, l.elapsedRealtimeNanos)
        latest = f
        _fix.value = f
        tap?.invoke(f)
    }

    companion object {
        const val DECLINATION_SOURCE = "android.hardware.GeomagneticField (device WMM model)"

        /** Magnetic declination (east positive) at the fix and instant; null when there is no position (never guessed). */
        fun declinationDeg(fix: LocationFix?, timeMs: Long): Double? {
            if (fix == null) return null
            val g = GeomagneticField(fix.latitude.toFloat(), fix.longitude.toFloat(), (fix.altitudeM ?: 0.0).toFloat(), timeMs)
            return g.declination.toDouble()
        }

        /** Expected total magnetic field strength in microtesla from the same model; null without a position (never guessed). */
        fun expectedFieldUt(fix: LocationFix?, timeMs: Long): Double? {
            if (fix == null) return null
            val g = GeomagneticField(fix.latitude.toFloat(), fix.longitude.toFloat(), (fix.altitudeM ?: 0.0).toFloat(), timeMs)
            return g.fieldStrength / 1000.0   // nanotesla -> microtesla
        }
    }
}
