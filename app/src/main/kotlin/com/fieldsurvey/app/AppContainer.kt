package com.fieldsurvey.app

import android.app.Application
import com.fieldsurvey.app.camera.CameraEngine
import com.fieldsurvey.app.capture.CapturePipeline
import com.fieldsurvey.app.data.CaptureRepository
import com.fieldsurvey.app.data.CaptureStorage
import com.fieldsurvey.app.export.ArchiveMirror
import com.fieldsurvey.app.export.Exporter
import com.fieldsurvey.app.overlay.OverlayService
import com.fieldsurvey.app.sensors.LocationSource
import com.fieldsurvey.app.sensors.OrientationSensor
import com.fieldsurvey.app.settings.SettingsStore
import com.fieldsurvey.core.ScreenRotation

/** Hand-wired dependency holder (no DI framework: fewer moving parts for a single-user app). */
class AppContainer(val app: Application) {
    val settings = SettingsStore(app)
    val storage = CaptureStorage(app)
    val repository = CaptureRepository(storage)
    val orientation = OrientationSensor(app)
    val location = LocationSource(app)
    val engine = CameraEngine(app)
    val recorder = com.fieldsurvey.app.sensors.SensorRecorder(app).also { r ->
        orientation.tap = { r.onOrientation(it) }
        location.tap = { r.onLocation(it) }
    }
    val fieldTests = com.fieldsurvey.app.data.FieldTestStore(app)
    val archive = ArchiveMirror(app)
    val photos = com.fieldsurvey.app.data.PhotoImporter(app, storage, repository)
    val recovery = com.fieldsurvey.app.data.PhotoRecovery(storage, repository)
    val appLabel = "${BuildConfig.APP_NAME} ${BuildConfig.VERSION_NAME}"
    val overlays = OverlayService(storage, appLabel)
    val exporter = Exporter(app, storage, { settings.current.jsonCompanion }) { r ->
        r.user.featureId?.let { id -> features.features.value.firstOrNull { it.id == id }?.mineSite?.let { com.fieldsurvey.core.MineSites.oneLine(it) } }
    }
    val targets = com.fieldsurvey.app.target.TargetService(app)
    val datasets = com.fieldsurvey.app.map.DatasetStore(app) { targets.srtm() }
    val streetMap = com.fieldsurvey.app.map.StreetMapStore(app)
    val lidarAreas = com.fieldsurvey.app.map.LidarAreaStore(app)
    val recentPlaces = com.fieldsurvey.app.map.RecentPlaces(app)
    val tileServer = com.fieldsurvey.app.map.LocalTileServer(app, datasets, streetMap, lidarAreas)
    val lidarHeights = com.fieldsurvey.app.map.LidarHeights(app.cacheDir, tileServer, datasets)
    val mapLayers = com.fieldsurvey.app.map.MapLayerStore(app)
    /** Set by the map to open one photo in the gallery. */
    val openPhotoRequest = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
    init { targets.highResTerrain = { datasets.terrain() } }
    val updater = com.fieldsurvey.app.update.Updater(app) { runCatching { com.fieldsurvey.app.update.UpdateChannel.valueOf(settings.current.updateChannel) }.getOrDefault(com.fieldsurvey.app.update.UpdateChannel.ALPHA) }
    val voice = com.fieldsurvey.app.capture.VoiceNotes(app, storage, repository)
    val markers = com.fieldsurvey.app.data.MarkerStore(app)
    val features = com.fieldsurvey.app.data.FeatureStore(app)
    val landmarkChecks = com.fieldsurvey.app.data.LandmarkCheckStore(app)
    init { overlays.extras = { com.fieldsurvey.core.OverlayExtras(markers.markers.value, settings.current.rangeLimits) } }
    val tracks = com.fieldsurvey.app.track.TrackStore(app)
    val video = com.fieldsurvey.app.capture.VideoSession(this)
    val ai = com.fieldsurvey.app.data.AiImport(app, storage, repository)

    /** Set by MainActivity: the capture rotation derived from how the phone is held (CaptureRotation), read at shutter press. */
    @Volatile var rotationProvider: () -> ScreenRotation = { ScreenRotation.ROT_0 }

    /** Hardware shutter (volume keys) -> camera screen. */
    val shutterRequests = kotlinx.coroutines.flow.MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    @Volatile var cameraVisible: Boolean = false

    /** For short jobs that must finish after a screen closes, such as saving a photo's typed notes on the way out. */
    val appScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default)

    val pipeline = CapturePipeline(engine, orientation, location, storage, repository, settings, overlays, archive) { rotationProvider() }
}

class FieldSurveyApp : Application() {
    lateinit var container: AppContainer; private set
    override fun onCreate() {
        super.onCreate()
        CrashCapture.install(this)
        container = AppContainer(this)
        container.exporter.clearShareCache()
        container.tracks.recoverInterrupted(com.fieldsurvey.app.track.TrackState.state.value.trackId)
    }
}

/**
 * Records crashes so they can be shared from Settings → diagnostics after restarting: Java exceptions via the uncaught-exception
 * handler, and native crashes (e.g. in the map's graphics code) via Android's process exit records.
 */
object CrashCapture {
    fun install(app: Application) {
        val prefs = app.getSharedPreferences("crash", android.content.Context.MODE_PRIVATE)
        val file = java.io.File(app.filesDir, "last_crash.txt")
        runCatching { if (file.exists()) { com.fieldsurvey.app.data.DiagnosticLog.add("Previous crash: " + file.readText().take(4000)); file.delete() } }
        runCatching {
            val am = app.getSystemService(android.app.ActivityManager::class.java)
            val seen = prefs.getLong("seen", 0L); var newest = seen
            for (e in am.getHistoricalProcessExitReasons(app.packageName, 0, 5)) {
                if (e.timestamp <= seen) continue
                newest = maxOf(newest, e.timestamp)
                if (e.reason != android.app.ApplicationExitInfo.REASON_CRASH_NATIVE && e.reason != android.app.ApplicationExitInfo.REASON_CRASH) continue
                val trace = runCatching { e.traceInputStream?.use { it.readBytes().decodeToString().take(3000) } }.getOrNull()
                com.fieldsurvey.app.data.DiagnosticLog.add("Earlier ${if (e.reason == android.app.ApplicationExitInfo.REASON_CRASH_NATIVE) "native" else "Java"} crash at " +
                    java.util.Date(e.timestamp) + " on ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL} Android ${android.os.Build.VERSION.RELEASE}: ${e.description}" + (trace?.let { "\n$it" } ?: ""))
            }
            prefs.edit().putLong("seen", newest).apply()
        }
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, ex ->
            runCatching { file.writeText("${java.util.Date()} ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL} Android ${android.os.Build.VERSION.RELEASE} thread ${t.name}\n" + ex.stackTraceToString()) }
            prev?.uncaughtException(t, ex)
        }
    }
}
