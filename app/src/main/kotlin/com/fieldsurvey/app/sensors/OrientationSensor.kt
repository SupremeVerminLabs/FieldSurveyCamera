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
    }

    @Synchronized
    fun stop() {
        sm.unregisterListener(this)
        thread?.quitSafely(); thread = null
    }

    override fun onSensorChanged(event: SensorEvent) {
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

    /** Observed delivery rate in Hz over the whole run (diagnostics). */
    fun observedRateHz(): Double? {
        val n = eventCount
        val span = lastEventNs - firstEventNs
        return if (n > 1 && span > 0) (n - 1) * 1e9 / span else null
    }
}
