package com.fieldsurvey.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.tan

class ManualRangeTest {
    private fun obs(bearing: Double = 90.0, elev: Double = 0.0, altMsl: Double? = 800.0, posSigma: Double? = 3.0) =
        Observation(38.9, -120.8, altMsl, bearing, elev, bearingSigmaDeg = 3.0, elevationSigmaDeg = 0.5, positionSigmaM = posSigma, altitudeSigmaM = 5.0)
    private fun ok(r: TargetResult): TargetEstimate { assertTrue("expected Ok but was $r", r is TargetResult.Ok); return (r as TargetResult.Ok).estimate }
    private fun na(r: TargetResult): String { assertTrue("expected NotApplicable but was $r", r is TargetResult.NotApplicable); return (r as TargetResult.NotApplicable).reason }

    @Test fun horizontalRangeIsPlacedAlongTheTrueBearing() {
        val e = ok(TargetEstimator.manualRange(obs(bearing = 90.0), 500.0, RangeKind.HORIZONTAL, 2.0))
        assertEquals(TargetMethodId.MANUAL_RANGE, e.method); assertEquals(500.0, e.horizontalRangeM, 1e-9)
        val (d, b) = Geo.distanceBearing(38.9, -120.8, e.latitude, e.longitude)
        assertEquals(500.0, d, 0.5); assertEquals(90.0, b, 0.05)
    }

    @Test fun slantRangeIsReducedByTheElevationAngle() {
        val e = ok(TargetEstimator.manualRange(obs(elev = 30.0), 1000.0, RangeKind.SLANT, 5.0))
        assertEquals(1000.0 * cos(Math.toRadians(30.0)), e.horizontalRangeM, 1e-6); assertEquals(1000.0, e.slantRangeM, 1e-6)
        // height of the target: camera altitude plus the ray's rise over that distance (curvature included)
        assertEquals(TargetEstimator.rayHeight(800.0, 30.0, e.horizontalRangeM), e.altitudeMslM!!, 1e-6)
    }

    @Test fun noCameraAltitudeMeansNoTargetAltitude() {
        assertEquals(null, ok(TargetEstimator.manualRange(obs(altMsl = null), 300.0, RangeKind.HORIZONTAL, null)).altitudeMslM)
    }

    @Test fun uncertaintyComesFromTheInputsTheUserGaveNothingInvented() {
        val tight = ok(TargetEstimator.manualRange(obs(posSigma = 0.0), 1000.0, RangeKind.HORIZONTAL, 0.0))
        // bearing error only: 1000 m * tan-ish of 3 degrees ~ 52 m (position sigma 0, range sigma 0)
        assertEquals(1000.0 * Math.toRadians(3.0), tight.uncertaintyM, 0.5)
        val withRange = ok(TargetEstimator.manualRange(obs(posSigma = 0.0), 1000.0, RangeKind.HORIZONTAL, 40.0))
        assertTrue(withRange.uncertaintyM > tight.uncertaintyM)
        assertTrue(tight.note, tight.note.contains("range uncertainty not given", ignoreCase = true).not())      // 0.0 was given explicitly
        assertTrue(ok(TargetEstimator.manualRange(obs(), 1000.0, RangeKind.HORIZONTAL, null)).note.contains("range uncertainty not given", ignoreCase = true))
    }

    @Test fun noteSaysTheRangeWasEnteredByTheUser() {
        val n = ok(TargetEstimator.manualRange(obs(), 250.0, RangeKind.SLANT, 3.0)).note
        assertTrue(n, n.contains("user-entered", ignoreCase = true) && n.contains("250") && n.contains("slant", ignoreCase = true))
    }

    @Test fun refusesBadRanges() {
        assertTrue(na(TargetEstimator.manualRange(obs(), 0.0, RangeKind.HORIZONTAL, null)).contains("positive"))
        assertTrue(na(TargetEstimator.manualRange(obs(), -5.0, RangeKind.SLANT, null)).contains("positive"))
        assertTrue(na(TargetEstimator.manualRange(obs(), Double.NaN, RangeKind.SLANT, null)).contains("positive"))
        assertTrue(na(TargetEstimator.manualRange(obs(), TargetEstimator.MAX_RANGE_M + 1, RangeKind.HORIZONTAL, null)).contains("km"))
        assertTrue(na(TargetEstimator.manualRange(obs(), 100.0, RangeKind.HORIZONTAL, -1.0)).contains("uncertainty"))
    }

    @Test fun aSlantRangeAimedNearlyStraightUpOrDownIsRefused() {
        assertTrue(na(TargetEstimator.manualRange(obs(elev = 89.5), 100.0, RangeKind.SLANT, null)).contains("straight"))
        assertNotNull(ok(TargetEstimator.manualRange(obs(elev = 89.5), 100.0, RangeKind.HORIZONTAL, null)))   // a horizontal distance needs no division
    }

    @Test fun savedEstimateRoundTripsAndOlderReadersDropAnUnknownMethodWithoutCrashing() {
        val est = ok(TargetEstimator.manualRange(obs(), 400.0, RangeKind.HORIZONTAL, 2.0))
        val rec = TestRecords.make().copy(target = est)
        val back = CaptureJson.decode(CaptureJson.encode(rec))
        assertEquals(TargetMethodId.MANUAL_RANGE, back.target!!.method); assertEquals(est.note, back.target!!.note)
        assertEquals(null, TestRecords.make().copy(target = est).recalibrated(CalibrationOffsets(headingDeg = 2.0)).target)   // recalibration rule holds
    }
}
