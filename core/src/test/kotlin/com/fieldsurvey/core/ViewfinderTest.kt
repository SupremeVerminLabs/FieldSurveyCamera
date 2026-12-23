package com.fieldsurvey.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ViewfinderTest {
    private val all = OverlayConfig(showBearing = true, showElevation = true, showRoll = true, showLatLon = true, showAltitude = true,
        showGpsAccuracy = true, showCompassAccuracy = true, showDateTime = true, showTitle = true)

    @Test fun positionStripTakesOverTheCoordinateLine() {
        val c = Viewfinder.liveConfig(all, Viewfinder.covered(ViewfinderShown(positionStrip = true)))
        assertFalse(c.showLatLon); assertFalse(c.showAltitude)
        assertTrue(c.showBearing); assertTrue(c.showCompassAccuracy)
    }

    @Test fun neverTwoCoordinateReadouts() {
        for (strip in listOf(true, false)) for (visible in listOf(true, false)) {
            val n = Viewfinder.coordinateReadouts(all, ViewfinderShown(positionStrip = strip), visible)
            assertTrue("strip=$strip visible=$visible gave $n", n <= 1)
        }
        // hiding the strip brings the text line back, so the position is never lost
        assertEquals(1, Viewfinder.coordinateReadouts(all, ViewfinderShown(positionStrip = false), true))
    }

    @Test fun eachCoveringPartRemovesItsDuplicate() {
        val c = Viewfinder.liveConfig(all, Viewfinder.covered(ViewfinderShown(titleBlock = true, bearing = true, tiltRoll = true, gpsChip = true, clock = true)))
        assertFalse(c.showTitle); assertFalse(c.showBearing); assertFalse(c.showElevation); assertFalse(c.showRoll)
        assertFalse(c.showGpsAccuracy); assertFalse(c.showDateTime)
        assertTrue(c.showLatLon); assertTrue(c.showCompassAccuracy)
    }

    @Test fun nothingCoveredLeavesTheStyleAlone() {
        assertEquals(all, Viewfinder.liveConfig(all, Viewfinder.covered(ViewfinderShown())))
    }

    @Test fun clearViewKeepsOnlyZoomAndStatus() {
        ViewfinderPart.values().forEach { p ->
            assertEquals(p == ViewfinderPart.ZOOM || p == ViewfinderPart.STATUS, Viewfinder.isShown(p, emptySet(), clear = true))
            assertTrue(Viewfinder.isShown(p, emptySet(), clear = false))
            assertFalse(Viewfinder.isShown(p, setOf(p), clear = false))
        }
    }

    @Test fun partsRoundTrip() {
        val s = setOf(ViewfinderPart.TITLE, ViewfinderPart.TOOLS)
        assertEquals(s, ViewfinderPart.parse(ViewfinderPart.encode(s)))
        assertEquals(emptySet<ViewfinderPart>(), ViewfinderPart.parse(null))
        assertEquals(setOf(ViewfinderPart.LEVEL), ViewfinderPart.parse("LEVEL|NOT_A_PART"))
    }
}
