package com.fieldsurvey.app

import android.Manifest
import android.app.UiAutomation
import android.content.Intent
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import com.fieldsurvey.app.ui.MainActivity
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Not an assertion test: captures screenshots of the main screens into /data/local/tmp so the CI job can publish them for
 * visual review (the emulator's virtual camera stands in for the real one). Also proves the screens render without crashing.
 */
@RunWith(AndroidJUnit4::class)
class ScreenshotTest {
    @get:Rule val perms: GrantPermissionRule = GrantPermissionRule.grant(Manifest.permission.CAMERA, Manifest.permission.ACCESS_FINE_LOCATION)
    private val ua: UiAutomation get() = InstrumentationRegistry.getInstrumentation().uiAutomation

    private fun shot(name: String) {
        ua.executeShellCommand("screencap -p /data/local/tmp/fsc_$name.png").use { pfd ->
            android.os.ParcelFileDescriptor.AutoCloseInputStream(pfd).use { it.readBytes() }
        }
    }

    private fun launch(screen: String?): ActivityScenario<MainActivity> {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        // a fresh install shows the first-run reminder over the camera; screenshots and tests want the screen itself
        ((ctx.applicationContext) as FieldSurveyApp).container.settings.update { it.copy(guideSeen = true) }
        val i = Intent(ctx, MainActivity::class.java).apply { if (screen != null) putExtra("screen", screen) }
        return ActivityScenario.launch(i)
    }

    @Test fun cameraPortraitAndLandscape() {
        ua.setRotation(UiAutomation.ROTATION_FREEZE_0)
        launch(null).use {
            Thread.sleep(7000); shot("camera_portrait")
            ua.setRotation(UiAutomation.ROTATION_FREEZE_90)
            Thread.sleep(5000); shot("camera_landscape")
            ua.setRotation(UiAutomation.ROTATION_FREEZE_0)
            Thread.sleep(1500)
        }
    }

    @Test fun settingsScreen() {
        ua.setRotation(UiAutomation.ROTATION_FREEZE_0)
        launch("SETTINGS").use { Thread.sleep(3000); shot("settings") }
    }

    @Test fun galleryScreen() {
        ua.setRotation(UiAutomation.ROTATION_FREEZE_0)
        launch("GALLERY").use { Thread.sleep(3000); shot("gallery") }
    }
}
