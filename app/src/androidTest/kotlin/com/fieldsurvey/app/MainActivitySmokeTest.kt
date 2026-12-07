package com.fieldsurvey.app

import android.Manifest
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.rule.GrantPermissionRule
import com.fieldsurvey.app.ui.MainActivity
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The app must start and stay up with permissions granted, even on an emulator whose virtual camera/sensors are limited. */
@RunWith(AndroidJUnit4::class)
class MainActivitySmokeTest {
    @get:Rule val perms: GrantPermissionRule = GrantPermissionRule.grant(Manifest.permission.CAMERA, Manifest.permission.ACCESS_FINE_LOCATION)

    @Test fun launchesAndSurvivesFiveSeconds() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            Thread.sleep(5000)
            assertEquals(Lifecycle.State.RESUMED, scenario.state)
        }
    }
}
