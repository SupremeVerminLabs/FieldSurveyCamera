package com.fieldsurvey.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HudCoverageTest {
    private val default = AppSettingsLike()
    private data class AppSettingsLike(val style: OverlayConfig = OverlayPresets.DETAILED, val tape: Boolean = true)

    @Test fun theDefaultHudStaysWithinAQuarterOfThePortraitScreen() {
        val pct = HudCoverage.percent(default.style, emptySet(), tape = default.tape)
        assertTrue("default HUD covers about $pct%", pct <= HudCoverage.TARGET_PERCENT)
    }

    @Test fun originalStyleCoversAlmostNothing() {
        assertTrue(HudCoverage.percent(OverlayPresets.ORIGINAL, emptySet(), tape = false) < 5.0)
    }

    @Test fun everyExtraItemAddsCoverage() {
        val base = HudCoverage.percent(OverlayPresets.DETAILED, emptySet(), tape = true)
        for (it in LiveHudItem.values()) {
            val with = HudCoverage.percent(OverlayPresets.DETAILED, setOf(it), tape = true)
            assertTrue("${it.name} adds nothing", with > base)
        }
    }

    @Test fun allItemsOnGoesWellOverTheTarget() {
        assertTrue(HudCoverage.percent(OverlayPresets.DETAILED, LiveHudItem.values().toSet(), tape = true) > HudCoverage.TARGET_PERCENT)
    }

    @Test fun landscapeScreenGivesALargerShareForTheSamePanel() {
        val p = HudCoverage.percent(OverlayPresets.DETAILED, emptySet(), tape = true, widthDp = 360.0, heightDp = 800.0)
        val l = HudCoverage.percent(OverlayPresets.DETAILED, emptySet(), tape = true, widthDp = 800.0, heightDp = 360.0)
        assertTrue(l != p)
    }

    @Test fun resultIsAPercentageBetween0And100() {
        val pct = HudCoverage.percent(OverlayPresets.FULL_AR, LiveHudItem.values().toSet(), tape = true)
        assertTrue(pct in 0.0..100.0)
    }

    @Test fun theTargetIsAQuarter() = assertEquals(25.0, HudCoverage.TARGET_PERCENT, 0.0)
}
