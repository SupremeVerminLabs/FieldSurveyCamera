package com.fieldsurvey.app.sensors

import android.annotation.SuppressLint
import android.content.Context
import android.hardware.GeomagneticField
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Looper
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

    @SuppressLint("MissingPermission")
    fun start() {
        if (started) return
        started = true
        providerEnabled = lm.isProviderEnabled(LocationManager.GPS_PROVIDER)
        try {
            if (lm.allProviders.contains(LocationManager.GPS_PROVIDER)) {
                lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, this, Looper.getMainLooper())
            }
            // Seed with the system's last-known fix; it is aged by LocationPolicy so it can never pass as current.
            lm.getLastKnownLocation(LocationManager.GPS_PROVIDER)?.let { accept(it) }
        } catch (e: SecurityException) {
            started = false
        }
    }

    fun stop() {
        if (!started) return
        lm.removeUpdates(this); started = false
    }

    override fun onLocationChanged(location: Location) = accept(location)
    override fun onProviderEnabled(provider: String) { if (provider == LocationManager.GPS_PROVIDER) providerEnabled = true }
    override fun onProviderDisabled(provider: String) { if (provider == LocationManager.GPS_PROVIDER) providerEnabled = false }

    private fun accept(l: Location) {
        val f = LocationFix(
            latitude = l.latitude, longitude = l.longitude,
            altitudeM = if (l.hasAltitude()) l.altitude else null,
            horizontalAccuracyM = if (l.hasAccuracy()) l.accuracy.toDouble() else null,
            verticalAccuracyM = if (l.hasVerticalAccuracy()) l.verticalAccuracyMeters.toDouble() else null,
            provider = l.provider,
            fixElapsedRealtimeNs = l.elapsedRealtimeNanos,
            fixUtcMs = l.time,
        )
        latest = f
        _fix.value = f
    }

    companion object {
        const val DECLINATION_SOURCE = "android.hardware.GeomagneticField (device WMM model)"

        /** Magnetic declination (east positive) at the fix and instant; null when there is no position (never guessed). */
        fun declinationDeg(fix: LocationFix?, timeMs: Long): Double? {
            if (fix == null) return null
            val g = GeomagneticField(fix.latitude.toFloat(), fix.longitude.toFloat(), (fix.altitudeM ?: 0.0).toFloat(), timeMs)
            return g.declination.toDouble()
        }
    }
}
