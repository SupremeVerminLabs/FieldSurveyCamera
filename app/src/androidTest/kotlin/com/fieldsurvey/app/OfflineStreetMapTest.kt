package com.fieldsurvey.app

import android.Manifest
import android.app.Application
import android.app.UiAutomation
import android.content.Intent
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import com.fieldsurvey.app.map.LocalTileServer
import com.fieldsurvey.app.ui.MainActivity
import com.fieldsurvey.app.ui.UiTestHooks
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The street map at a normal street zoom: online, then a saved area with the phone "offline" (online requests fail and the
 * online cache is emptied, so only the saved area can answer). Screenshots go to /data/local/tmp for the CI log.
 * Needs the emulator to have internet for the online part.
 */
@RunWith(AndroidJUnit4::class)
class OfflineStreetMapTest {
    @get:Rule(order = 0) val perms: GrantPermissionRule = GrantPermissionRule.grant(Manifest.permission.ACCESS_FINE_LOCATION)
    @get:Rule(order = 1) val compose = createEmptyComposeRule()
    init { UiTestHooks.calmPoseLoop = true }

    private val container: AppContainer get() = (ApplicationProvider.getApplicationContext<Application>() as FieldSurveyApp).container
    private val ua: UiAutomation get() = InstrumentationRegistry.getInstrumentation().uiAutomation

    private fun shot(name: String) {
        ua.executeShellCommand("screencap -p /data/local/tmp/fsc_$name.png").use { pfd -> android.os.ParcelFileDescriptor.AutoCloseInputStream(pfd).use { it.readBytes() } }
    }

    private fun openMap(body: () -> Unit) {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        container.settings.update { it.copy(guideSeen = true) }
        ActivityScenario.launch<MainActivity>(Intent(ctx, MainActivity::class.java).putExtra("screen", "MAP")).use {
            compose.waitUntil(30_000) { compose.onAllNodes(hasTestTag("map_ready")).fetchSemanticsNodes().isNotEmpty() }
            body()
        }
    }

    @After fun restore() {
        LocalTileServer.testOffline = false; UiTestHooks.mapStart = null
        container.settings.update { it.copy(nightMode = false) }
        container.mapLayers.quick("streets")
    }

    @Test fun streetMapShowsLocalRoadsOnlineAndFromASavedAreaOffline() {
        ua.setRotation(UiAutomation.ROTATION_FREEZE_0)
        container.settings.update { it.copy(nightMode = false) }
        container.mapLayers.quick("streets")
        UiTestHooks.mapStart = Triple(38.9066, -120.8386, 15.0)        // Georgetown, California: a small town with streets, dirt roads and trails

        openMap {
            Thread.sleep(10_000); shot("street_map_online")
            container.mapLayers.quick("satellite"); compose.waitForIdle(); Thread.sleep(10_000); shot("street_map_satellite_online")
            container.mapLayers.quick("streets"); compose.waitForIdle(); Thread.sleep(3_000)
        }
        // did the map itself ask for label glyphs? (fetched glyphs are kept on the phone)
        android.util.Log.i("FscStreetTest", "glyphs kept after map view: " + (container.streetMap.savedFont(com.fieldsurvey.app.map.OsmStyle.FONT, "0-255")?.size ?: "none"))

        // save a small area around the town (a few hundred map pieces) and wait for it
        val sm = container.streetMap
        assertTrue("download did not start", container.tileServer.saveStreetArea("Georgetown test", 38.880, -120.880, 38.935, -120.800))
        val deadline = System.currentTimeMillis() + 240_000
        while (sm.download.value?.running == true && System.currentTimeMillis() < deadline) Thread.sleep(500)
        val msg = sm.download.value?.message ?: "(no message)"
        android.util.Log.i("FscStreetTest", "download: $msg")
        val glyphs = container.tileServer.font(com.fieldsurvey.app.map.OsmStyle.FONT, "0-255")
        android.util.Log.i("FscStreetTest", "glyphs 0-255: ${glyphs?.size ?: "missing"}")
        assertTrue("label glyphs could not be fetched or found", glyphs != null && glyphs.isNotEmpty())
        assertTrue("area not saved: $msg", msg.startsWith("Saved"))

        // now "offline": online requests fail and the online cache is emptied, so only the saved area can answer
        LocalTileServer.testOffline = true
        container.tileServer.client.cache?.evictAll()
        UiTestHooks.mapStart = Triple(38.9066, -120.8386, 15.5)
        openMap {
            Thread.sleep(10_000); shot("street_map_offline")
            assertFalse("street tiles missing offline", container.tileServer.streetsMissing.value)
            container.settings.update { it.copy(nightMode = true) }
            compose.waitForIdle(); Thread.sleep(8_000); shot("street_map_offline_night")
        }
        sm.areas.value.filter { it.name == "Georgetown test" }.forEach { sm.delete(it.id) }
    }
}
