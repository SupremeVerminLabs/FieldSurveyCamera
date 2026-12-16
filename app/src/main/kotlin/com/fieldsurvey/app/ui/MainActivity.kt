package com.fieldsurvey.app.ui

import android.Manifest
import android.content.pm.PackageManager
import android.hardware.display.DisplayManager
import android.os.Bundle
import android.view.KeyEvent
import android.view.OrientationEventListener
import android.view.Surface
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.compose.runtime.collectAsState
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.core.content.ContextCompat
import com.fieldsurvey.app.AppContainer
import com.fieldsurvey.app.FieldSurveyApp
import com.fieldsurvey.core.CaptureRotation
import com.fieldsurvey.core.ScreenRotation

private enum class Screen { CAMERA, GALLERY, SETTINGS, MARKERS, TEST, TRACKS, MAP, OFFLINE_DATA, GUIDE }

class MainActivity : ComponentActivity() {
    private val container: AppContainer get() = (application as FieldSurveyApp).container
    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) {}
        override fun onDisplayRemoved(displayId: Int) {}
        override fun onDisplayChanged(displayId: Int) { container.engine.setPreviewRotation(surfaceRotation()) }
    }

    // Capture rotation follows the physical orientation even when auto-rotate is off (CameraX-recommended pattern).
    @Volatile private var captureRotation: ScreenRotation = ScreenRotation.ROT_0
    private val orientationListener by lazy {
        object : OrientationEventListener(this) {
            override fun onOrientationChanged(orientation: Int) {
                captureRotation = CaptureRotation.fromDeviceAngle(orientation, captureRotation)
            }
        }
    }

    private fun surfaceRotation(): Int = display?.rotation ?: Surface.ROTATION_0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        captureRotation = ScreenRotation.fromSurfaceRotation(surfaceRotation())
        container.rotationProvider = { captureRotation }
        setContent {
            // "screen" extra lets instrumented tests open a screen directly (used for CI screenshots).
            val start = Screen.values().firstOrNull { it.name == intent?.getStringExtra("screen") } ?: Screen.CAMERA
            val st = container.settings.state.collectAsState().value
            val night = st.nightMode
            val hudColors = remember(st.hudColors) { com.fieldsurvey.core.HudPalette.resolve(st.hudColors) }
            SurveyLookProvider { FieldSurveyTheme(night, hudColors) { AppRoot(container, surfaceRotation = { surfaceRotation() }, start) } }
        }
    }

    override fun onStart() {
        super.onStart()
        container.orientation.start()
        if (hasPermission(Manifest.permission.ACCESS_FINE_LOCATION)) container.location.start()
        (getSystemService(DISPLAY_SERVICE) as DisplayManager).registerDisplayListener(displayListener, null)
        if (orientationListener.canDetectOrientation()) orientationListener.enable()
    }

    override fun onStop() {
        container.orientation.stop()
        container.location.stop()
        (getSystemService(DISPLAY_SERVICE) as DisplayManager).unregisterDisplayListener(displayListener)
        orientationListener.disable()
        super.onStop()
    }

    private fun hasPermission(p: String) = ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED

    // Volume keys act as a shutter on the camera screen (like the stock camera), if enabled in Settings.
    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if ((keyCode == KeyEvent.KEYCODE_VOLUME_DOWN || keyCode == KeyEvent.KEYCODE_VOLUME_UP) &&
            container.cameraVisible && container.settings.current.volumeKeyShutter) {
            if (event?.repeatCount == 0) container.shutterRequests.tryEmit(Unit)
            return true
        }
        return super.onKeyDown(keyCode, event)
    }
}

@Composable
private fun AppRoot(c: AppContainer, surfaceRotation: () -> Int, start: Screen) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    fun granted(p: String) = ContextCompat.checkSelfPermission(ctx, p) == PackageManager.PERMISSION_GRANTED
    var cameraGranted by remember { mutableStateOf(granted(Manifest.permission.CAMERA)) }
    var locationGranted by remember { mutableStateOf(granted(Manifest.permission.ACCESS_FINE_LOCATION)) }
    var screen by remember { mutableStateOf(start) }

    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r ->
        cameraGranted = r[Manifest.permission.CAMERA] == true || granted(Manifest.permission.CAMERA)
        locationGranted = r[Manifest.permission.ACCESS_FINE_LOCATION] == true || granted(Manifest.permission.ACCESS_FINE_LOCATION)
    }
    LaunchedEffect(Unit) {
        if (!cameraGranted || !locationGranted) {
            permissions.launch(arrayOf(Manifest.permission.CAMERA, Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
        }
    }
    LaunchedEffect(locationGranted) { if (locationGranted) c.location.start() }
    LaunchedEffect(Unit) { c.repository.refresh() }

    BackHandler(enabled = screen != Screen.CAMERA) { screen = if (screen == Screen.GUIDE) Screen.SETTINGS else Screen.CAMERA }

    // One-time reminder, shown over the camera the first time the app opens (not when a test opens a screen directly).
    val guideSeen = c.settings.state.collectAsState().value.guideSeen
    if (!guideSeen && screen == Screen.CAMERA && start == Screen.CAMERA) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { c.settings.update { it.copy(guideSeen = true) } },
            title = { androidx.compose.material3.Text(com.fieldsurvey.core.UserGuide.FIRST_RUN_TITLE) },
            text = { androidx.compose.material3.Text(com.fieldsurvey.core.UserGuide.FIRST_RUN_TEXT) },
            confirmButton = {
                androidx.compose.material3.TextButton({ c.settings.update { it.copy(guideSeen = true) }; screen = Screen.GUIDE }, modifier = Modifier.testTag("guide_open")) { androidx.compose.material3.Text("Open the user guide") }
            },
            dismissButton = {
                androidx.compose.material3.TextButton({ c.settings.update { it.copy(guideSeen = true) } }, modifier = Modifier.testTag("guide_dismiss")) { androidx.compose.material3.Text("Got it") }
            },
        )
    }

    Box(Modifier.fillMaxSize()) {
        when (screen) {
            Screen.CAMERA -> CameraScreen(
                c, cameraGranted = cameraGranted, locationGranted = locationGranted,
                surfaceRotation = surfaceRotation,
                requestPermissions = { permissions.launch(arrayOf(Manifest.permission.CAMERA, Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)) },
                onGallery = { screen = Screen.GALLERY }, onSettings = { screen = Screen.SETTINGS }, onMarkers = { screen = Screen.MARKERS }, onTest = { screen = Screen.TEST }, onTracks = { screen = Screen.TRACKS }, onMap = { screen = Screen.MAP },
            )
            Screen.GALLERY -> GalleryScreen(c, onBack = { screen = Screen.CAMERA },
                onRepeat = { ref -> c.pipeline.repeatReference.value = ref; screen = Screen.CAMERA })
            Screen.SETTINGS -> SettingsScreen(c, onBack = { screen = Screen.CAMERA }, onTest = { screen = Screen.TEST }, onGuide = { screen = Screen.GUIDE })
            Screen.GUIDE -> UserGuideScreen(onBack = { screen = Screen.SETTINGS })
            Screen.MARKERS -> MarkersScreen(c, onBack = { screen = Screen.CAMERA })
            Screen.TEST -> TestModeScreen(c, onBack = { screen = Screen.CAMERA })
            Screen.TRACKS -> TracksScreen(c, onBack = { screen = Screen.CAMERA })
            Screen.MAP -> MapScreen(c, onBack = { screen = Screen.CAMERA }, onCamera = { screen = Screen.CAMERA },
                onOpenPhoto = { id -> c.openPhotoRequest.value = id; screen = Screen.GALLERY }, onOfflineData = { screen = Screen.OFFLINE_DATA }, onTracks = { screen = Screen.TRACKS })
            Screen.OFFLINE_DATA -> OfflineDataScreen(c, onBack = { screen = Screen.MAP })
        }
    }
}
