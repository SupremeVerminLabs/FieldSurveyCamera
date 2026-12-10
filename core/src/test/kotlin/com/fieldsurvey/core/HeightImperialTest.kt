package com.fieldsurvey.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Feet for people who think in feet: same numbers, same rounding rule, the metric value always kept next to it. */
class HeightImperialTest {
    private fun est() = (PhotoHeight.estimate(TestRecords.make(heading = 40.0, elev = 7.5, fov = 40.0 to 60.0), 0.0, Math.tan(Math.toRadians(-12.5)) / Math.tan(Math.toRadians(30.0)),
        0.0, Math.tan(Math.toRadians(12.5)) / Math.tan(Math.toRadians(30.0)), HeightDistance.UserEntered(2.64, RangeKind.HORIZONTAL, 0.05)) as HeightResult.Ok).estimate

    @Test fun metricTextIsUnchanged() {
        val e = est()
        assertEquals(HeightText.summary(e), HeightText.summary(e, UnitSystem.METRIC))
        assertFalse(HeightText.summary(e).contains(" ft"))
        assertEquals(HeightText.budgetLines(e), HeightText.budgetLines(e, UnitSystem.METRIC))
    }

    @Test fun imperialLeadsWithFeetAndKeepsTheMetricValue() {
        val e = est(); val text = HeightText.summary(e, UnitSystem.IMPERIAL)
        val ft = e.heightM / 0.3048; val sigFt = e.sigmaM / 0.3048
        assertTrue(text, text.startsWith("Height ≈ ${UncertaintyFormat.value(ft, sigFt)} ft ±${UncertaintyFormat.sigma(sigFt)} ft (1σ, about 68%)"))
        assertTrue(text, text.contains("metric ${UncertaintyFormat.value(e.heightM, e.sigmaM)} m ±${UncertaintyFormat.sigma(e.sigmaM)} m"))
        assertTrue(text, text.contains("your distance ") && text.contains(" ft (2.6 m)"))
        assertTrue(text.contains("ESTIMATED"))
        for (b in HeightText.budgetLines(e, UnitSystem.IMPERIAL)) assertTrue(b, b.contains(" ft (±") && b.contains(" m)"))
    }

    @Test fun conversionsRoundTripAndLabelsAreShortForSmallLengths() {
        assertEquals(2.64, Units.feetToMeters(Units.metersToFeet(2.64)), 1e-12)
        assertEquals(0.3048, Units.feetToMeters(1.0), 0.0)
        assertEquals("8.7 ft", Units.lengthLabel(2.64, UnitSystem.IMPERIAL)); assertEquals("2.6 m", Units.lengthLabel(2.64, UnitSystem.METRIC))
        assertEquals("328 ft", Units.lengthLabel(100.0, UnitSystem.IMPERIAL)); assertEquals("100.0 m", Units.lengthLabel(100.0, UnitSystem.METRIC))
    }
}
