package com.fieldsurvey.app.capture

import android.os.SystemClock
import com.fieldsurvey.app.AppContainer
import com.fieldsurvey.app.data.DiagnosticLog
import com.fieldsurvey.app.ui.HudModel
import com.fieldsurvey.core.LocationPolicy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import java.io.File
import java.io.PrintWriter
import java.time.Instant
import java.time.LocalDateTime
import java.util.Locale

/**
 * Video with a measurement track: `<base>.mp4` plus `<base>_TRACK.csv` (10 Hz: time, position, MSL altitude, true and
 * magnetic bearing, elevation, roll, zoom). The track lets the measurements be matched to any frame afterwards; nothing is
 * burned into the video.
 */
class VideoSession(private val c: AppContainer) {
    val dir: File get() = File(c.storage.dir, "videos").apply { mkdirs() }
    private var job: Job? = null
    @Volatile var currentBase: String? = null; private set
    @Volatile var startedElapsedMs: Long = 0L; private set
    @Volatile private var trackError: String? = null
    @Volatile private var trackRows = 0

    fun list(): List<File> = dir.listFiles()?.filter { it.name.endsWith(".mp4") }?.sortedByDescending { it.name } ?: emptyList()

    fun start(scope: CoroutineScope, withAudio: Boolean, onDone: (String) -> Unit): String? {
        val base = c.storage.reserveBase(LocalDateTime.now())
        val video = File(dir, "$base.mp4"); val track = File(dir, "${base}_TRACK.csv")
        trackError = null; trackRows = 0
        c.engine.startVideo(video, withAudio) { err ->
            val j = job; job = null; currentBase = null
            scope.launch {
                j?.cancelAndJoin()               // track file closed before reporting
                val v = err ?: "Saved video ${video.name}"
                val t = when {
                    trackError != null -> "measurement track FAILED: $trackError"
                    trackRows == 0 -> "measurement track is empty"
                    else -> "measurement track ${track.name} ($trackRows rows)"
                }
                onDone("$v; $t")
            }
        }?.let { return it }
        currentBase = base; startedElapsedMs = SystemClock.elapsedRealtime()
        job = scope.launch(Dispatchers.IO) {
            try {
                PrintWriter(track.bufferedWriter()).use { w ->
                    // video_time_s = position in the MP4, from the recorder's own recorded-duration reports (empty until recording has
                    // started); elapsed_s = time since this track started. Match frames by video_time_s.
                    w.println("video_time_s,elapsed_s,utc_iso,latitude,longitude,altitude_msl_m,gps_accuracy_m,location_last_known,true_bearing_deg,magnetic_bearing_deg,elevation_deg,roll_deg,zoom")
                    val t0 = SystemClock.elapsedRealtimeNanos()
                    while (isActive) {
                        val now = SystemClock.elapsedRealtimeNanos()
                        val h = HudModel.compute(c, c.rotationProvider())
                        val loc = LocationPolicy.assess(c.location.latest, now)
                        val f = loc.fix
                        fun n(v: Double?, p: String = "%.6f") = v?.let { String.format(Locale.ROOT, p, it) } ?: ""
                        val vt = c.engine.videoClock?.let { (dur, at) -> (dur + (now - at)) / 1e9 }
                        w.println(listOf(n(vt, "%.3f"), n((now - t0) / 1e9, "%.3f"), Instant.now().toString(), n(f?.latitude, "%.7f"), n(f?.longitude, "%.7f"),
                            n(f?.altitudeMslM, "%.1f"), n(f?.horizontalAccuracyM, "%.1f"), loc.isLastKnown.toString(),
                            n(h.trueBearing, "%.2f"), n(h.magneticBearing, "%.2f"), n(h.elevation, "%.2f"), n(h.roll, "%.2f"),
                            n(c.engine.state.value.zoom, "%.2f")).joinToString(","))
                        w.flush()
                        if (w.checkError()) throw java.io.IOException("write failed (storage full?)")
                        trackRows++
                        delay(100)
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) { throw e
            } catch (e: Exception) { trackError = e.message ?: e.javaClass.simpleName; DiagnosticLog.add("Video track failed: ${e.message}") }
        }
        return null
    }

    fun stop() { c.engine.stopVideo() }
}
