package com.fieldsurvey.core

import org.junit.Assert.*
import org.junit.Test

class TravelHeadingTest {
    @Test fun drivingUsesTheGpsCourseNotTheCompass() {
        val h = TravelHeading()
        assertEquals(90.0, h.update(12.0, 90.0, 500, compassDeg = 200.0, nowMs = 0)!!, 1e-9)
        assertEquals(TravelHeading.Source.TRAVEL, h.source)
    }

    @Test fun standingStillUsesTheCompass() {
        val h = TravelHeading()
        assertEquals(200.0, h.update(0.2, 90.0, 500, compassDeg = 200.0, nowMs = 0)!!, 1e-9)
        assertEquals(TravelHeading.Source.COMPASS, h.source)
    }

    @Test fun stoppingKeepsTheCourseForTenSecondsThenTheCompass() {
        val h = TravelHeading()
        h.update(10.0, 45.0, 0, 300.0, 0)
        assertEquals(45.0, h.update(0.0, null, 0, 300.0, 9_000)!!, 1e-9)
        assertEquals(TravelHeading.Source.HOLD, h.source)
        assertEquals(300.0, h.update(0.0, null, 0, 300.0, 10_500)!!, 1e-9)
        assertEquals(TravelHeading.Source.COMPASS, h.source)
    }

    @Test fun oldFixIsNotTreatedAsMoving() {
        val h = TravelHeading()
        assertEquals(300.0, h.update(10.0, 45.0, 5_000, 300.0, 0)!!, 1e-9)
    }

    @Test fun noCompassKeepsTheLastDirection() {
        val h = TravelHeading()
        h.update(10.0, 45.0, 0, null, 0)
        assertEquals(45.0, h.update(0.0, null, 0, null, 60_000)!!, 1e-9)
        assertEquals(TravelHeading.Source.LAST, h.source)
    }

    @Test fun nothingKnownGivesNull() {
        val h = TravelHeading()
        assertNull(h.update(null, null, 0, null, 0))
        assertEquals(TravelHeading.Source.NONE, h.source)
    }

    @Test fun courseIsNormalised() {
        assertEquals(10.0, TravelHeading().update(5.0, 370.0, 0, null, 0)!!, 1e-9)
    }
}
