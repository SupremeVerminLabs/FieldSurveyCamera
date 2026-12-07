package com.fieldsurvey.app.sensors

import android.content.Context
import android.os.SystemClock
import com.fieldsurvey.core.LocationFix
import com.fieldsurvey.core.OrientationSample
import com.fieldsurvey.core.SensorLogFormat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.BufferedWriter
import java.io.File

/**
 * Records raw orientation, GPS fixes and events to a CSV (core SensorLogFormat) while a field test runs, so a wrong reading can be
 * replayed on a PC and turned into an automated test. Off by default; the file holds a GPS track, so it is only shared when the
 * person exports a test report. Orientation is thinned to ~25 Hz and the file is capped; hitting the cap writes an event and stops.
 */
class SensorRecorder(context: Context) {
    private val file = File(File(context.filesDir, "test").apply { mkdirs() }, "sensor_log.csv")
    private var writer: BufferedWriter? = null
    private var lastOriNs = Long.MIN_VALUE
    private var bytes = 0L
    private var linesSinceFlush = 0
    private val _recording = MutableStateFlow(false)
    val recording: StateFlow<Boolean> = _recording

    val logFile: File? get() = file.takeIf { it.exists() && it.length() > 0 }
    val sizeBytes: Long get() = if (file.exists()) file.length() else 0L

    @Synchronized
    fun start(append: Boolean = true) {
        if (writer != null) return
        val fresh = !append || !file.exists() || file.length() == 0L
        val w = if (fresh) file.bufferedWriter(Charsets.UTF_8, 16 * 1024) else file.appendingWriter()
        writer = w
        bytes = if (fresh) 0L else file.length()
        lastOriNs = Long.MIN_VALUE
        if (fresh) writeLine(SensorLogFormat.HEADER)
        writeLine(SensorLogFormat.event(SystemClock.elapsedRealtimeNanos(), "recording started"))
        _recording.value = true
    }

    @Synchronized
    fun stop() {
        val w = writer ?: return
        writeLine(SensorLogFormat.event(SystemClock.elapsedRealtimeNanos(), "recording stopped"))
        runCatching { w.flush(); w.close() }
        writer = null
        _recording.value = false
    }

    /** Writes buffered lines to disk without stopping, so an export includes everything recorded so far. */
    @Synchronized
    fun flush() { runCatching { writer?.flush() } }

    @Synchronized
    fun clear() { stop(); file.delete(); bytes = 0L }

    @Synchronized
    fun onOrientation(s: OrientationSample) {
        if (writer == null || s.timestampNs - lastOriNs < MIN_ORI_INTERVAL_NS) return
        lastOriNs = s.timestampNs
        writeLine(SensorLogFormat.orientation(s))
    }

    @Synchronized
    fun onLocation(f: LocationFix) { if (writer != null) writeLine(SensorLogFormat.location(f)) }

    /** A marker in the log (a test step, a shutter press): lets the replay line readings up with what the person was doing. */
    @Synchronized
    fun event(text: String) { if (writer != null) writeLine(SensorLogFormat.event(SystemClock.elapsedRealtimeNanos(), text)) }

    private fun writeLine(line: String) {
        val w = writer ?: return
        try {
            w.write(line); w.newLine(); bytes += line.length + 1
            if (++linesSinceFlush >= 200) { w.flush(); linesSinceFlush = 0 }
            if (bytes > MAX_BYTES) {
                w.write(SensorLogFormat.event(SystemClock.elapsedRealtimeNanos(), "size cap reached; recording stopped")); w.newLine()
                w.flush(); w.close(); writer = null; _recording.value = false
            }
        } catch (e: java.io.IOException) {
            runCatching { w.close() }; writer = null; _recording.value = false
        }
    }

    private fun File.appendingWriter(): BufferedWriter = BufferedWriter(java.io.OutputStreamWriter(java.io.FileOutputStream(this, true), Charsets.UTF_8), 16 * 1024)

    companion object {
        const val MAX_BYTES = 20L * 1024 * 1024
        const val MIN_ORI_INTERVAL_NS = 40_000_000L
    }
}
