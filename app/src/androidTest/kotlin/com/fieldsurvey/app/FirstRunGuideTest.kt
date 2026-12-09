package com.fieldsurvey.app

import androidx.compose.ui.test.performSemanticsAction
import android.Manifest
import android.app.Application
import android.content.Intent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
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
import com.fieldsurvey.core.UserGuide
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The one-time "look in Settings" reminder, the User guide screen, and the HUD tracking / extra items controls. */
@RunWith(AndroidJUnit4::class)
class FirstRunGuideTest {
    @get:Rule(order = 0) val perms: GrantPermissionRule = GrantPermissionRule.grant(Manifest.permission.CAMERA, Manifest.permission.ACCESS_FINE_LOCATION)
    @get:Rule(order = 1) val compose = createEmptyComposeRule()
    init { com.fieldsurvey.app.ui.UiTestHooks.calmPoseLoop = true }   // a per-frame HUD loop would keep Compose busy forever

    private val container: AppContainer get() = (ApplicationProvider.getApplicationContext<Application>() as FieldSurveyApp).container

    private fun launch(screen: String?): ActivityScenario<MainActivity> {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        return ActivityScenario.launch(Intent(ctx, MainActivity::class.java).apply { if (screen != null) putExtra("screen", screen) })
    }

    private fun waitForText(text: String) = compose.waitUntil(20_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }

    @Test fun firstRunShowsTheReminderAndTheGuideButtonOpensTheGuide() {
        container.settings.update { it.copy(guideSeen = false) }
        launch(null).use {
            waitForText(UserGuide.FIRST_RUN_TITLE)
            compose.onNodeWithText(UserGuide.FIRST_RUN_TITLE).assertIsDisplayed()
            compose.onNodeWithTag("guide_open").performClick()
            waitForText("Getting started")
            compose.onNodeWithTag("user_guide").assertIsDisplayed()
            assertTrue(container.settings.current.guideSeen)
        }
    }

    @Test fun gotItDismissesTheReminderAndItDoesNotComeBack() {
        container.settings.update { it.copy(guideSeen = false) }
        launch(null).use {
            waitForText(UserGuide.FIRST_RUN_TITLE)
            compose.onNodeWithTag("guide_dismiss").performClick()
            compose.waitUntil(5_000) { compose.onAllNodesWithText(UserGuide.FIRST_RUN_TITLE).fetchSemanticsNodes().isEmpty() }
            assertTrue(container.settings.current.guideSeen)
        }
        launch(null).use {
            Thread.sleep(2500)
            assertEquals(0, compose.onAllNodesWithText(UserGuide.FIRST_RUN_TITLE).fetchSemanticsNodes().size)
        }
    }

    @Test fun settingsHasAUserGuideButton() {
        container.settings.update { it.copy(guideSeen = true) }
        launch("SETTINGS").use {
            waitForText("User guide")
            compose.onNodeWithTag("open_guide").performClick()
            waitForText("Getting started")
            compose.onNodeWithTag("user_guide").assertIsDisplayed()
        }
    }

    @Test fun extraHudItemsAreAllOffOnAFreshInstallAndTrackingIsSmooth() {
        val d = com.fieldsurvey.app.settings.AppSettings()
        assertTrue(d.liveHudItems.isEmpty()); assertEquals(com.fieldsurvey.core.HudTracking.SMOOTH, d.hudTracking); assertFalse(d.guideSeen)
    }

    @Test fun trackingModeAndExtraItemsCanBeChosenAndAreSaved() {
        container.settings.update { it.copy(guideSeen = true, hudTracking = com.fieldsurvey.core.HudTracking.SMOOTH, liveHudItems = emptySet()) }
        launch("SETTINGS").use {
            waitForText("Capture")
            compose.onNodeWithTag("section_HUD tracking and extra items").performScrollTo().performClick()
            // semantic click (not a coordinate tap): the chips sit in a horizontal scroller whose geometry shifts as the section opens
            compose.onNodeWithTag("tracking_FAST").performScrollTo().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
            compose.waitUntil(5_000) { container.settings.current.hudTracking == com.fieldsurvey.core.HudTracking.FAST }
            assertEquals(com.fieldsurvey.core.HudTracking.FAST, container.settings.current.hudTracking)
            compose.onNodeWithTag("live_CLOCK").performScrollTo().performClick()
            compose.waitUntil(5_000) { com.fieldsurvey.core.LiveHudItem.CLOCK in container.settings.current.liveHudItems }
            assertTrue(com.fieldsurvey.core.LiveHudItem.CLOCK in container.settings.current.liveHudItems)
            compose.onNodeWithTag("hud_coverage").assertExists()
        }
    }
}
