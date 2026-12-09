package com.fieldsurvey.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.foundation.verticalScroll
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.fieldsurvey.app.ui.HudElementsEditor
import com.fieldsurvey.app.ui.HudOrderEditor
import com.fieldsurvey.core.HudElement
import com.fieldsurvey.core.HudField
import com.fieldsurvey.core.HudOrder
import com.fieldsurvey.core.OverlayPresets
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class HudOrderEditorTest {
    @get:Rule val compose = createComposeRule()

    @Test fun tappingUpMovesALinePastTheVisibleOneAbove() {
        var order by mutableStateOf<List<HudField>>(emptyList())
        val shown = HudOrder.shownFields(OverlayPresets.SURVEY)   // location, bearing, elevation, altitude, date, calibration
        compose.setContent { HudOrderEditor(order, shown) { order = it } }
        // date sits below altitude; one tap moves it above altitude, three more put it on top
        repeat(4) { compose.onNodeWithTag("hud_up_DATE_TIME").performClick(); compose.waitForIdle() }
        val visible = HudOrder.resolve(order).filter { it in shown }
        assertEquals(HudField.DATE_TIME, visible.first())
        assertTrue(visible.indexOf(HudField.LOCATION) == 1)
        compose.onNodeWithTag("hud_row_DATE_TIME").assertExists()
    }

    @Test fun minimumMaximumAndSingleTogglesChangeTheElementSet() {
        var set by mutableStateOf(setOf(HudElement.BEARING))
        compose.setContent {
            androidx.compose.foundation.layout.Column(androidx.compose.ui.Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState())) {
                HudElementsEditor(set) { set = it }
            }
        }
        compose.onNodeWithTag("hud_max").performClick(); compose.waitForIdle()
        assertEquals(HudElement.values().toSet(), set)
        compose.onNodeWithTag("hud_el_SKY_PINS").performScrollTo().performClick(); compose.waitForIdle()
        assertTrue(HudElement.SKY_PINS !in set && set.size == HudElement.values().size - 1)
        compose.onNodeWithTag("hud_min").performScrollTo().performClick(); compose.waitForIdle()
        assertTrue(set.isEmpty())
    }
}
