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
    val appLabel = "${BuildConfig.APP_NAME} ${BuildConfig.VERSION_NAME}"
    val overlays = OverlayService(storage, appLabel)
    val exporter = Exporter(app, storage)
    val targets = com.fieldsurvey.app.target.TargetService(app)
    val datasets = com.fieldsurvey.app.map.DatasetStore(app) { targets.srtm() }
    val tileServer = com.fieldsurvey.app.map.LocalTileServer(app, datasets)
    val mapLayers = com.fieldsurvey.app.map.MapLayerStore(app)
    /** Set by the map to open one photo in the gallery. */
    val openPhotoRequest = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
    init { targets.highResTerrain = { datasets.terrain() } }
    val updater = com.fieldsurvey.app.update.Updater(app)
    val voice = com.fieldsurvey.app.capture.VoiceNotes(app, storage, repository)
    val markers = com.fieldsurvey.app.data.MarkerStore(app)
    val tracks = com.fieldsurvey.app.track.TrackStore(app)
    val video = com.fieldsurvey.app.capture.VideoSession(this)
    val ai = com.fieldsurvey.app.data.AiImport(app, storage, repository)

    /** Set by MainActivity: the capture rotation derived from how the phone is held (CaptureRotation), read at shutter press. */
    @Volatile var rotationProvider: () -> ScreenRotation = { ScreenRotation.ROT_0 }

    /** Hardware shutter (volume keys) -> camera screen. */
    val shutterRequests = kotlinx.coroutines.flow.MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    @Volatile var cameraVisible: Boolean = false

    val pipeline = CapturePipeline(engine, orientation, location, storage, repository, settings, overlays, archive) { rotationProvider() }
}

class FieldSurveyApp : Application() {
    lateinit var container: AppContainer; private set
    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        container.exporter.clearShareCache()
        container.tracks.recoverInterrupted(com.fieldsurvey.app.track.TrackState.state.value.trackId)
    }
}
