package com.fieldsurvey.core

import org.junit.Assert.assertTrue
import org.junit.Test

class UserGuideTest {
    private val all get() = UserGuide.sections.joinToString("\n") { it.title + "\n" + it.body.joinToString("\n") }

    @Test fun everySectionHasATitleAndText() {
        assertTrue(UserGuide.sections.size >= 8)
        for (s in UserGuide.sections) { assertTrue(s.title.isNotBlank()); assertTrue("${s.title} is empty", s.body.isNotEmpty() && s.body.all { it.isNotBlank() }) }
    }

    @Test fun sectionTitlesAreUnique() = assertTrue(UserGuide.sections.map { it.title }.toSet().size == UserGuide.sections.size)

    @Test fun theGuideExplainsTheMeasurementLabels() {
        for (w in listOf("measured", "calculated", "estimated", "stale")) assertTrue("missing '$w'", all.contains(w, ignoreCase = true))
    }

    @Test fun theGuideSaysOriginalsAreNeverChanged() = assertTrue(all.contains("original", ignoreCase = true) && all.contains("never", ignoreCase = true))

    @Test fun theGuideCoversTheHudSettingsAddedWithIt() {
        for (w in listOf("HUD tracking", "Fast", "Smooth", "Precise", "extra items", "Settings")) assertTrue("missing '$w'", all.contains(w))
    }

    @Test fun theGuideMentionsEveryExtraHudItem() {
        for (i in LiveHudItem.values()) assertTrue("guide does not mention ${i.label}", all.contains(i.label, ignoreCase = true))
    }

    @Test fun theFirstRunReminderPointsAtSettings() {
        assertTrue(UserGuide.FIRST_RUN_TITLE.isNotBlank())
        assertTrue(UserGuide.FIRST_RUN_TEXT.contains("Settings") && UserGuide.FIRST_RUN_TEXT.contains("User guide"))
    }
}
