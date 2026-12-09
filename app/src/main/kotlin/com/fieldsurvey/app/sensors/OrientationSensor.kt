package com.fieldsurvey.app.sensors

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import com.fieldsurvey.core.OrientationSample
import com.fieldsurvey.core.Quaternion
import com.fieldsurvey.core.SampleSelection
import com.fieldsurvey.core.SensorHistory
import com.fieldsurvey.core.mean
import com.fieldsurvey.core.spreadDeg
import kotlin.math.sqrt

/**
 * Feeds TYPE_ROTATION_VECTOR (gyro/accel/magnetometer fusion, referenced to magnetic north) into a [SensorHistory].
 * Runs on its own HandlerThread. All history access is synchronised so the capture path can sample it from any thread.
 * SensorEvent.timestamp is documented to be in the SystemClock.elapsedRealtimeNanos timebase on current Android versions;
 * Diagnostics shows the observed offset so a mismatch is visible rather than silently assumed away.
 */
class OrientationSensor(context: Context) : SensorEventListener {
    private val sm = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val sensor: Sensor? = sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
    private val history = SensorHistory(capacity = 600)           // ~6 s at 100 Hz
    private var thread: HandlerThread? = null
    @Volatile private var eventCount = 0L
    @Volatile private var firstEventNs = 0L
    @Volatile private var lastEventNs = 0L
    /** Optional tap for the field-test sensor recorder; null when not recording. */
    @Volatile var tap: ((OrientationSample) -> Unit)? = null

    // Calibrated magnetometer: its field strength is recorded with each photo and drives the optional "magnetic interference" HUD line.
    // It is registered only while the camera screen is open. It never feeds the heading; that comes from the rotation vector.
    private val magSensor: Sensor? = sm.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD)
    private var wantMagnetometer = false
    @Volatile private var fieldUt: Double? = null
    @Volatile private var fieldNs = 0L

    val isAvailable: Boolean get() = sensor != null
    val sensorName: String? get() = sensor?.name
    val sensorVendor: String? get() = sensor?.vendor
    val minDelayUs: Int? get() = sensor?.minDelay

    @Synchronized
    fun start() {
        if (thread != null || sensor == null) return
        val t = HandlerThread("orientation-sensor").also { it.start() }
        thread = t
        // 10 ms requested; the system may deliver slower. Rates above 200 Hz would need HIGH_SAMPLING_RATE_SENSORS.
        sm.registerListener(this, sensor, 10_000, 0, Handler(t.looper))
        applyMagnetometer()
    }

    /** Switches the magnetometer on or off (it costs a little battery, so it only runs while the interference line is shown). */
    @Synchronized
    fun setMagnetometerWanted(on: Boolean) { wantMagnetometer = on; applyMagnetometer() }

    private fun applyMagnetometer() {
        val t = thread ?: return; val m = magSensor ?: return
        if (wantMagnetometer) sm.registerListener(this, m, SensorManager.SENSOR_DELAY_UI, 0, Handler(t.looper))
        else { sm.unregisterListener(this, m); fieldUt = null }
    }

    /** Latest magnetometer magnitude (microtesla) and its sensor timestamp, with no age limit (the caller judges the age); null if none yet. */
    fun magneticReading(): Pair<Double, Long>? {
        val v = fieldUt ?: return null
        return v to fieldNs
    }

    /** Magnitude of the magnetic field in microtesla, or null when the sensor is off, missing or has not reported in the last 2 s. */
    fun magneticFieldUt(): Double? {
        val v = fieldUt ?: return null
        return if (SystemClock.elapsedRealtimeNanos() - fieldNs > 2_000_000_000L) null else v
    }

    @Synchronized
    fun stop() {
        sm.unregisterListener(this)
        thread?.quitSafely(); thread = null
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (event.sensor.type == Sensor.TYPE_MAGNETIC_FIELD) {
            val m = event.values
            fieldUt = sqrt((m[0] * m[0] + m[1] * m[1] + m[2] * m[2]).toDouble()); fieldNs = event.timestamp
            return
        }
        val v = event.values
        val q = Quaternion.fromRotationVector(v[0], v[1], v[2], if (v.size > 3) v[3] else null)
        val s = OrientationSample(event.timestamp, q, event.accuracy)
        synchronized(history) { history.add(s) }
        tap?.invoke(s)
        if (eventCount == 0L) firstEventNs = event.timestamp
        lastEventNs = event.timestamp
        eventCount++
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) { /* accuracy is read from each event */ }

    fun latest(): OrientationSample? = synchronized(history) { history.latest }
    fun select(targetNs: Long): SampleSelection? = synchronized(history) { history.select(targetNs) }
    fun newestAgeMs(): Long? = synchronized(history) { history.newestAgeMs(SystemClock.elapsedRealtimeNanos()) }
    fun historySize(): Int = synchronized(history) { history.size }

    /** Mean of the last [windowMs] of samples (worst accuracy kept), for the "Precise" HUD readout. Null when there are none. */
    fun meanSample(windowMs: Long): OrientationSample? = synchronized(history) { history.mean(SystemClock.elapsedRealtimeNanos() - windowMs * 1_000_000L) }

    /** How far (degrees) the phone has wandered from its mean orientation over the last [windowMs]; null with no samples. */
    fun spreadDeg(windowMs: Long): Double? = synchronized(history) { history.spreadDeg(SystemClock.elapsedRealtimeNanos() - windowMs * 1_000_000L) }

    /** Delivery rate over the last second, for the HUD rate line. Null with fewer than two samples. */
    fun recentRateHz(): Double? {
        val s = synchronized(history) { history.samplesSince(SystemClock.elapsedRealtimeNanos() - 1_000_000_000L) }
        if (s.size < 2) return null
        val span = s.last().timestampNs - s.first().timestampNs
        return if (span > 0) (s.size - 1) * 1e9 / span else null
    }

    /** Observed delivery rate in Hz over the whole run (diagnostics). */
    fun observedRateHz(): Double? {
        val n = eventCount
        val span = lastEventNs - firstEventNs
        return if (n > 1 && span > 0) (n - 1) * 1e9 / span else null
    }
}
