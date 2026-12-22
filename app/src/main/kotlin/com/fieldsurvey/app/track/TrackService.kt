package com.fieldsurvey.app.track

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.location.altitude.AltitudeConverter
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.fieldsurvey.app.FieldSurveyApp
import com.fieldsurvey.app.data.DiagnosticLog
import com.fieldsurvey.core.TrackEvent
import com.fieldsurvey.core.TrackLog
import com.fieldsurvey.core.TrackPoint
import com.fieldsurvey.core.TrackPreset
import com.fieldsurvey.core.TrackWaypoint
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

enum class RecStatus { IDLE, RECORDING, PAUSED }

data class TrackUiState(
    val status: RecStatus = RecStatus.IDLE,
    val trackId: String? = null,
    val name: String = "",
    val startedMs: Long = 0,
    val pointCount: Int = 0,
    val lastPointMs: Long? = null,
    val lastHAccM: Double? = null,
    /** True while the GPS provider is switched off or no sample has arrived recently: the track has a hole, it is not "still moving". */
    val gpsOff: Boolean = false,
)

/** Process-wide recording state, written by [TrackService] and observed by the UI. */
object TrackState {
    private val _state = MutableStateFlow(TrackUiState())
    val state: StateFlow<TrackUiState> = _state
    internal fun set(s: TrackUiState) { _state.value = s }
    // one atomic step, so a GPS fix landing at the same moment as Pause cannot write "recording" back over "paused"
    internal fun update(f: (TrackUiState) -> TrackUiState) { _state.update(f) }
}

/**
 * Foreground location service: recording continues with the screen off and while photos are taken. Samples are appended to disk
 * one by one (TrackStore.Appender), independent of the camera's own location source. Requires ACCESS_FINE_LOCATION to be granted.
 */
class TrackService : Service(), LocationListener {
    private val store get() = (application as FieldSurveyApp).container.tracks
    private lateinit var lm: LocationManager
    private var thread: HandlerThread? = null
    private var appender: TrackStore.Appender? = null
    private var meta: TrackMeta? = null
    private var preset = TrackPreset.STANDARD
    private var segment = 0
    private var points = 0
    private var wpCount = 0
    private var lastNotifyMs = 0L
    private var lastFix: TrackPoint? = null
    private val converter: Any? = if (Build.VERSION.SDK_INT >= 34) AltitudeConverter() else null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "GPS track recording", NotificationManager.IMPORTANCE_LOW).apply { description = "Shown while a GPS track is being recorded" })
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> start(intent)
            ACTION_PAUSE -> pause()
            ACTION_RESUME -> resume()
            ACTION_STOP -> stop()
            ACTION_WAYPOINT -> waypoint(intent.getStringExtra(EXTRA_NAME).orEmpty())
            else -> { if (meta == null) stopSelf() }   // restarted by the system without a session: nothing to record
        }
        return START_NOT_STICKY
    }

    private fun start(i: Intent) {
        if (meta != null) return
        preset = runCatching { TrackPreset.valueOf(i.getStringExtra(EXTRA_PRESET) ?: "") }.getOrDefault(TrackPreset.STANDARD)
        val now = System.currentTimeMillis()
        val m = store.create(i.getStringExtra(EXTRA_NAME).orEmpty(), i.getStringExtra(EXTRA_PROJECT), preset.name, now)
        meta = m; segment = 0; points = 0; wpCount = 0
        appender = store.appender(m.id).also { it.write(TrackLog.eventLine(TrackEvent(now, "start"))) }
        enterForeground(notification("Recording: ${m.name}"))
        TrackState.set(TrackUiState(RecStatus.RECORDING, m.id, m.name, now))
        requestUpdates()
    }

    private fun pause() {
        val m = meta ?: return
        if (TrackState.state.value.status != RecStatus.RECORDING) return
        removeUpdates()
        appender?.write(TrackLog.eventLine(TrackEvent(System.currentTimeMillis(), "pause"))); appender?.sync()
        TrackState.update { it.copy(status = RecStatus.PAUSED, gpsOff = false) }
        notify(notification("Paused: ${m.name}"))
    }

    private fun resume() {
        val m = meta ?: return
        if (TrackState.state.value.status != RecStatus.PAUSED) return
        segment++      // a new segment: the pause is never drawn or measured as movement
        appender?.write(TrackLog.eventLine(TrackEvent(System.currentTimeMillis(), "resume")))
        TrackState.update { it.copy(status = RecStatus.RECORDING) }
        requestUpdates()
        notify(notification("Recording: ${m.name}"))
    }

    private fun stop() {
        val m = meta
        removeUpdates()
        val now = System.currentTimeMillis()
        appender?.write(TrackLog.eventLine(TrackEvent(now, "stop"))); appender?.close(); appender = null
        if (m != null) store.finish(m.id, now)
        meta = null; lastFix = null
        TrackState.set(TrackUiState())
        stopForeground(STOP_FOREGROUND_REMOVE); stopSelf()
    }

    private fun waypoint(name: String) {
        val a = appender ?: return
        val p = lastFix ?: return
        // waypoints sit on the last recorded position; no position yet means no waypoint (never invented)
        wpCount++
        a.write(TrackLog.waypointLine(TrackWaypoint(System.currentTimeMillis(), p.lat, p.lon, p.mslAltM, name.ifBlank { "Waypoint $wpCount" })))
    }

    @SuppressLint("MissingPermission")
    private fun requestUpdates() {
        try {
            if (thread == null) thread = HandlerThread("track-location").also { it.start() }
            if (lm.allProviders.contains(LocationManager.GPS_PROVIDER)) {
                lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, preset.intervalMs, preset.minDistanceM, this, thread!!.looper)
                if (!lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) markGps(false)
            } else markGps(false)
        } catch (e: SecurityException) {
            DiagnosticLog.add("Track recording: location permission missing")
            stop()
        }
    }

    private fun removeUpdates() { runCatching { lm.removeUpdates(this) } }

    private fun markGps(on: Boolean) {
        val a = appender ?: return
        if (TrackState.state.value.gpsOff == !on) return
        a.write(TrackLog.eventLine(TrackEvent(System.currentTimeMillis(), if (on) "gps_on" else "gps_off")))
        TrackState.update { it.copy(gpsOff = !on) }
    }

    override fun onProviderDisabled(provider: String) { if (provider == LocationManager.GPS_PROVIDER && TrackState.state.value.status == RecStatus.RECORDING) markGps(false) }
    override fun onProviderEnabled(provider: String) { if (provider == LocationManager.GPS_PROVIDER && TrackState.state.value.status == RecStatus.RECORDING) markGps(true) }

    override fun onLocationChanged(l: Location) {
        val a = appender ?: return
        if (TrackState.state.value.status != RecStatus.RECORDING) return
        var msl: Double? = null
        if (Build.VERSION.SDK_INT >= 34 && l.hasAltitude()) {
            runCatching {
                if (!l.hasMslAltitude()) (converter as AltitudeConverter).addMslAltitudeToLocation(this, l)
                if (l.hasMslAltitude()) msl = l.mslAltitudeMeters
            }
        }
        val now = System.currentTimeMillis()
        val p = TrackPoint(
            timeMs = l.time.takeIf { it > 0 } ?: now, lat = l.latitude, lon = l.longitude,
            ellipsoidAltM = if (l.hasAltitude()) l.altitude else null, mslAltM = msl,
            hAccM = if (l.hasAccuracy()) l.accuracy.toDouble() else null,
            vAccM = if (l.hasVerticalAccuracy()) l.verticalAccuracyMeters.toDouble() else null,
            speedMps = if (l.hasSpeed()) l.speed.toDouble() else null,
            bearingDeg = if (l.hasBearing()) l.bearing.toDouble() else null,
            fixAgeMs = ((SystemClock.elapsedRealtimeNanos() - l.elapsedRealtimeNanos) / 1_000_000L).takeIf { it >= 0 },
            segment = segment,
        )
        markGps(true)
        if (!a.write(TrackLog.pointLine(p))) return      // Stop already closed the file, or the disk is full: not counted as recorded
        lastFix = p; points++
        TrackState.update { it.copy(pointCount = points, lastPointMs = p.timeMs, lastHAccM = p.hAccM, gpsOff = false) }
        if (now - lastNotifyMs > 5_000) { lastNotifyMs = now; meta?.let { notify(notification("Recording: ${it.name} · $points points")) } }
    }

    private fun pending(action: String, code: Int) = PendingIntent.getService(this, code, Intent(this, TrackService::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun notification(text: String): Notification {
        val open = PendingIntent.getActivity(this, 0, packageManager.getLaunchIntentForPackage(packageName)?.putExtra("screen", "TRACKS"), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val paused = TrackState.state.value.status == RecStatus.PAUSED
        return NotificationCompat.Builder(this, CHANNEL).setSmallIcon(android.R.drawable.ic_menu_mylocation).setContentTitle("GPS track").setContentText(text)
            .setOngoing(true).setOnlyAlertOnce(true).setContentIntent(open).setCategory(NotificationCompat.CATEGORY_SERVICE)
            .addAction(0, if (paused) "Resume" else "Pause", pending(if (paused) ACTION_RESUME else ACTION_PAUSE, 1))
            .addAction(0, "Stop and save", pending(ACTION_STOP, 2)).build()
    }

    private fun notify(n: Notification) { getSystemService(NotificationManager::class.java).notify(NOTIF_ID, n) }

    private fun enterForeground(n: Notification) {
        if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION) else startForeground(NOTIF_ID, n)
    }

    override fun onDestroy() {
        // Reached without Stop (system killed the service): keep every sample already written; the track is flagged "interrupted" on next launch.
        removeUpdates(); appender?.close(); appender = null
        thread?.quitSafely(); thread = null
        if (meta != null) { meta = null; TrackState.set(TrackUiState()) }
        super.onDestroy()
    }

    companion object {
        const val CHANNEL = "tracking"
        const val NOTIF_ID = 4711
        const val ACTION_START = "com.fieldsurvey.app.track.START"
        const val ACTION_PAUSE = "com.fieldsurvey.app.track.PAUSE"
        const val ACTION_RESUME = "com.fieldsurvey.app.track.RESUME"
        const val ACTION_STOP = "com.fieldsurvey.app.track.STOP"
        const val ACTION_WAYPOINT = "com.fieldsurvey.app.track.WAYPOINT"
        const val EXTRA_NAME = "name"
        const val EXTRA_PROJECT = "project"
        const val EXTRA_PRESET = "preset"

        fun start(c: Context, name: String, project: String?, preset: TrackPreset) = ContextCompat.startForegroundService(c,
            Intent(c, TrackService::class.java).setAction(ACTION_START).putExtra(EXTRA_NAME, name).putExtra(EXTRA_PROJECT, project).putExtra(EXTRA_PRESET, preset.name))
        fun command(c: Context, action: String, name: String? = null) = c.startService(Intent(c, TrackService::class.java).setAction(action).apply { if (name != null) putExtra(EXTRA_NAME, name) })
    }
}
