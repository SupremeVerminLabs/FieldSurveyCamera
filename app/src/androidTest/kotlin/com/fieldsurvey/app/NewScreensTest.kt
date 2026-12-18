package com.fieldsurvey.app

import android.Manifest
import android.app.Application
import android.content.Intent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.printToString
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import com.fieldsurvey.app.ui.MainActivity
import com.fieldsurvey.core.PhotoPinSpec
import com.fieldsurvey.core.TestPlan
import com.fieldsurvey.core.TestVerdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The screens added for field testing: guided test mode, collapsible Settings, the camera More menu, and photo-spot pins. */
@RunWith(AndroidJUnit4::class)
class NewScreensTest {
    @get:Rule(order = 0) val perms: GrantPermissionRule = GrantPermissionRule.grant(Manifest.permission.CAMERA, Manifest.permission.ACCESS_FINE_LOCATION)
    @get:Rule(order = 1) val compose = createEmptyComposeRule()
    init { com.fieldsurvey.app.ui.UiTestHooks.calmPoseLoop = true }   // a per-frame HUD loop would keep Compose busy forever

    private val container: AppContainer get() = (ApplicationProvider.getApplicationContext<Application>() as FieldSurveyApp).container

    @Before fun clean() { container.fieldTests.reset(); container.recorder.clear() }

    private fun launch(screen: String?): ActivityScenario<MainActivity> {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        container.settings.update { it.copy(guideSeen = true) }      // a fresh install shows the first-run reminder over the camera
        return ActivityScenario.launch(Intent(ctx, MainActivity::class.java).apply { if (screen != null) putExtra("screen", screen) })
    }

    /** Runs [body] on a freshly launched screen; on failure the error carries the semantics tree (ASCII only) so a CI log is enough to diagnose. */
    private fun runOn(screen: String?, body: () -> Unit) {
        launch(screen).use {
            try { body() } catch (e: Throwable) {
                val tree = runCatching { compose.onRoot().printToString(8) }.getOrDefault("(no tree)")
                    .replace(Regex("[^\\x20-\\x7E]"), " ").replace(Regex(" +"), " ").take(3500)
                throw AssertionError("${e.javaClass.simpleName}: ${(e.message ?: "").replace(Regex("[^\\x20-\\x7E]"), " ").replace(Regex(" +"), " ").take(1200)}  SEMANTICS TREE: $tree", e)
            }
        }
    }

    /** The step list is a lazy column on a small screen: scroll the control into view before tapping it. */
    private fun clickTag(tag: String) {
        compose.onNode(hasScrollAction()).performScrollToNode(hasTestTag(tag))
        compose.onNodeWithTag(tag).performClick()
    }

    private fun waitForText(text: String) = compose.waitUntil(20_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }

    @Test fun testModeCountsAndPersistsVerdicts() {
        runOn("TEST") {
            waitForText("Hardware test")
            val n = TestPlan.steps.size
            compose.onNodeWithTag("test_progress").assertTextContains("of $n done", substring = true)
            assertEquals(0, container.fieldTests.session().done())
            clickTag("verdict_bearing_portrait_pass")
            clickTag("verdict_bearing_landscape_fail")
            compose.onNodeWithTag("test_progress").assertTextContains("2 of $n done · 1 pass · 1 fail", substring = true)
            assertEquals(TestVerdict.PASS, container.fieldTests.session().verdict("bearing_portrait"))
            assertEquals(TestVerdict.FAIL, container.fieldTests.session().verdict("bearing_landscape"))
            // tapping the selected verdict again takes it back to not-done
            clickTag("verdict_bearing_portrait_pass")
            assertEquals(TestVerdict.PENDING, container.fieldTests.session().verdict("bearing_portrait"))
            compose.onNodeWithTag("test_progress").assertTextContains("1 of $n done", substring = true)
        }
    }

    @Test fun testModeStartOverClearsAnswersAfterConfirmation() {
        runOn("TEST") {
            waitForText("Hardware test")
            compose.onNode(hasScrollAction()).performScrollToNode(hasTestTag("verdict_level_skip"))
            clickTag("verdict_level_skip")
            assertEquals(TestVerdict.SKIP, container.fieldTests.session().verdict("level"))
            compose.onNode(hasScrollAction()).performScrollToNode(hasTestTag("test_reset"))
            compose.onNodeWithTag("test_reset").performClick()
            compose.onNodeWithText("Clear all answers?").assertIsDisplayed()
            compose.onNodeWithText("Clear").performClick()
            assertEquals(TestVerdict.PENDING, container.fieldTests.session().verdict("level"))
            assertEquals(0, container.fieldTests.session().done())
        }
    }

    @Test fun settingsSectionsCollapseAndOpenAndLeadToTestMode() {
        runOn("SETTINGS") {
            waitForText("Capture")
            compose.onNodeWithText("Resolution per lens", substring = true).assertExists()                    // Capture starts open
            compose.onNodeWithText("Calibration offsets for NEW captures (degrees)").assertDoesNotExist()      // Calibration starts closed
            compose.onNodeWithTag("section_Calibration").performScrollTo().performClick()
            compose.onNodeWithText("Calibration offsets for NEW captures (degrees)").assertExists()
            compose.onNodeWithTag("section_Calibration").performClick()
            compose.onNodeWithText("Calibration offsets for NEW captures (degrees)").assertDoesNotExist()
            compose.onNodeWithTag("open_test").performScrollTo().performClick()
            waitForText("Hardware test")
            compose.onNodeWithTag("test_progress").assertExists()
        }
    }

    @Test fun cameraMoreMenuHidesAndShowsTheSecondaryChips() {
        runOn(null) {
            waitForText("More")
            compose.onNodeWithText("PRO").assertExists()
            compose.onNodeWithText("Orbit").assertDoesNotExist()
            compose.onNodeWithText("More").performClick()
            compose.onNodeWithText("Orbit").assertExists()
            compose.onNodeWithText("Grid").assertExists()
            compose.onNodeWithText("Test").performScrollTo().performClick()   // the controls column scrolls when the wrapped chips do not fit
            waitForText("Hardware test")
        }
    }

    /** Field report: the PRO panel's Close was scrolled out of view, so it could only be shut by tapping PRO again. */
    @Test fun proPanelCanBeClosedFromItsOwnFirstChip() {
        runOn(null) {
            waitForText("PRO")
            compose.onAllNodesWithText("PRO").onFirst().performClick()
            waitForText("✕ Close")
            compose.onNodeWithText("✕ Close").performClick()
            // the camera screen never goes idle (live readings tick every frame), so wait for the panel to go rather than checking at once
            compose.waitUntil(5_000) { compose.onAllNodesWithText("✕ Close").fetchSemanticsNodes().isEmpty() }
        }
    }

    @Test fun pinningAPhotoSpotTwiceGivesOneMarker() {
        val spec = PhotoPinSpec("Spot: instrumented", 38.9, -120.8, 800.0, "Photo spot: x.jpg", "photo:instrumented-test")
        val store = container.markers
        store.removeSource(spec.source)
        try {
            val a = store.pinPhotoSpot(spec); val b = store.pinPhotoSpot(spec)
            assertFalse(a.alreadyExisted); assertTrue(b.alreadyExisted); assertEquals(a.marker.id, b.marker.id)
            assertEquals(1, store.markers.value.count { it.source == spec.source })
        } finally { store.removeSource(spec.source) }
    }

    @Test fun tracksScreenListsASavedTrackAndAnInterruptedOneIsRecovered() {
        val m = container.tracks.create("Instr test track", null, "STANDARD", System.currentTimeMillis())
        try {
            val ap = container.tracks.appender(m.id)
            ap.write(com.fieldsurvey.core.TrackLog.eventLine(com.fieldsurvey.core.TrackEvent(1000L, "start")))
            ap.write(com.fieldsurvey.core.TrackLog.pointLine(com.fieldsurvey.core.TrackPoint(2000L, 38.0, -120.0, null, null, 5.0, null, null, null, 0L, 0)))
            ap.close()
            container.tracks.recoverInterrupted(null)      // no Stop was ever written: the track must come back closed and flagged
            val got = container.tracks.get(m.id)!!
            org.junit.Assert.assertTrue(got.interrupted)
            org.junit.Assert.assertEquals(2000L, got.endedMs)
            org.junit.Assert.assertEquals(1, container.tracks.load(m.id).points.size)
            runOn("TRACKS") {
                waitForText("GPS tracks")
                compose.onNodeWithText("Start recording", substring = true).assertExists()
                compose.onNodeWithText("Instr test track", substring = true).assertExists()
            }
        } finally { container.tracks.delete(m.id) }
    }

    @Test fun offlineDataScreenOpensAndRefusesNothingWhenEmpty() {
        runOn("OFFLINE_DATA") {
            waitForText("Offline data")
            compose.onNodeWithText("Import files…").assertExists()
        }
    }

    @Test fun mapOpensWithDefaultSettingsAndNoImportsAndAutoContoursSurviveReload() {
        // regression: opening the map saved NaN (auto contours) and Android's JSONObject threw, killing the app
        container.mapLayers.update { it.copy(terrain = it.terrain.copy(contourM = 5.0)) }
        container.mapLayers.update { it.copy(terrain = it.terrain.copy(contourM = null)) }
        org.junit.Assert.assertNull(com.fieldsurvey.app.map.MapLayerStore(container.app).config.value.terrain.contourM)
        container.mapLayers.update { it.copy(terrain = it.terrain.copy(contourM = 2.0)) }
        org.junit.Assert.assertEquals(2.0, com.fieldsurvey.app.map.MapLayerStore(container.app).config.value.terrain.contourM!!, 0.0)
        container.mapLayers.update { it.copy(terrain = it.terrain.copy(contourM = null)) }
        runOn("MAP") {
            compose.waitUntil(30_000) { compose.onAllNodes(hasTestTag("map_ready")).fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(hasTestTag("map_layers")).assertExists()
        }
    }
}
