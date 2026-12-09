package com.fieldsurvey.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.fieldsurvey.app.ui.HudOrderEditor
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
}
