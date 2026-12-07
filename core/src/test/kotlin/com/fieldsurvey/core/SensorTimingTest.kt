package com.fieldsurvey.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

class SensorTimingTest {
    private val ms = 1_000_000L
    private fun yaw(deg: Double) = Quaternion(cos(Math.toRadians(deg) / 2), 0.0, 0.0, sin(Math.toRadians(deg) / 2))
    private fun s(tMs: Long, yawDeg: Double, acc: Int = 3) = OrientationSample(tMs * ms, yaw(yawDeg), acc)

    // ---------------- SensorHistory ----------------
    @Test fun emptyHistoryHasNoSelection() { assertNull(SensorHistory(8).select(1000L)) }

    @Test fun doesNotInterpolateAcrossASensorGapButHoldsTheNearestRealSample() {
        // e.g. the app was backgrounded: samples 3 s apart. Slerping would invent an orientation nobody measured.
        val h = SensorHistory(8); h.add(s(0, 0.0)); h.add(s(3000, 90.0))
        val near = h.select(2900 * ms)!!
        assertFalse(near.interpolated)
        assertNull(near.bracketGapNs)
        assertEquals(100 * ms, near.nearestOffsetNs)
        assertEquals(yaw(90.0), near.quaternion)
        val early = h.select(400 * ms)!!
        assertEquals(yaw(0.0), early.quaternion)
        assertEquals(400.0, early.timingUncertaintyMs, 1e-9)
    }

    @Test fun interpolatesBetweenBracketingSamples() {
        val h = SensorHistory(8); h.add(s(0, 0.0)); h.add(s(100, 90.0))
        val sel = h.select(50 * ms)!!
        assertTrue(sel.interpolated)
        assertEquals(cos(Math.toRadians(45.0) / 2), sel.quaternion.w, 1e-9)
        assertEquals(50 * ms, sel.nearestOffsetNs)
        assertEquals(100 * ms, sel.bracketGapNs)
        assertEquals(50.0, sel.timingUncertaintyMs, 1e-9)       // half the gap
    }

    @Test fun exactSampleTimestampReturnsThatSampleWithZeroUncertainty() {
        val h = SensorHistory(8); h.add(s(0, 0.0)); h.add(s(100, 90.0)); h.add(s(200, 180.0))
        val sel = h.select(100 * ms)!!
        assertEquals(cos(Math.toRadians(90.0) / 2), sel.quaternion.w, 1e-9)
        assertEquals(0L, sel.nearestOffsetNs)
    }

    @Test fun targetNewerThanNewestSample_isHeldNotExtrapolated() {
        val h = SensorHistory(8); h.add(s(0, 0.0)); h.add(s(100, 90.0))
        val sel = h.select(180 * ms)!!
        assertFalse(sel.interpolated)
        assertEquals(SelectionEdge.AFTER_NEWEST, sel.edge)
        assertEquals(80 * ms, sel.nearestOffsetNs)               // sample is 80 ms older than the target
        assertEquals(cos(Math.toRadians(90.0) / 2), sel.quaternion.w, 1e-9)
    }

    @Test fun targetOlderThanOldestSample_isFlagged() {
        val h = SensorHistory(8); h.add(s(100, 0.0)); h.add(s(200, 90.0))
        val sel = h.select(40 * ms)!!
        assertEquals(SelectionEdge.BEFORE_OLDEST, sel.edge)
        assertEquals(60 * ms, sel.nearestOffsetNs)
    }

    @Test fun capacityEvictsOldest() {
        val h = SensorHistory(3)
        for (i in 0..5) h.add(s(i * 10L, i.toDouble()))
        assertEquals(3, h.size)
        assertEquals(30 * ms, h.oldestTimestampNs)
        assertEquals(50 * ms, h.newestTimestampNs)
    }

    @Test fun outOfOrderAndDuplicateSamplesAreDropped() {
        val h = SensorHistory(8); h.add(s(100, 0.0)); h.add(s(50, 10.0)); h.add(s(100, 20.0))
        assertEquals(1, h.size)
    }

    @Test fun accuracyIsWorstOfBracket() {
        val h = SensorHistory(8); h.add(s(0, 0.0, acc = 3)); h.add(s(100, 10.0, acc = 1))
        assertEquals(1, h.select(50 * ms)!!.accuracy)
    }

    @Test fun ageOfNewestSample() {
        val h = SensorHistory(8); h.add(s(100, 0.0))
        assertEquals(40L, h.newestAgeMs(140 * ms))
        assertNull(SensorHistory(8).newestAgeMs(1L))
    }

    // ---------------- Capture timing policy ----------------
    @Test fun midExposureUsedWhenTimestampsComparable() {
        val t = CaptureTimingPolicy.decide(pressNs = 10_000 * ms, callbackNs = 10_250 * ms,
            cameraTimestampNs = 10_100 * ms, exposureTimeNs = 20 * ms, cameraTimestampRealtime = true)
        assertEquals(SyncMethod.SENSOR_TIMESTAMP_MID_EXPOSURE, t.method)
        assertEquals(10_110 * ms, t.targetNs)
    }

    @Test fun exposureStartUsedWhenExposureUnknown() {
        val t = CaptureTimingPolicy.decide(10_000 * ms, 10_250 * ms, 10_100 * ms, null, true)
        assertEquals(SyncMethod.SENSOR_TIMESTAMP_EXPOSURE_START, t.method); assertEquals(10_100 * ms, t.targetNs)
    }

    @Test fun fallsBackToPressTimeWhenTimebaseUnknown() {
        val t = CaptureTimingPolicy.decide(10_000 * ms, 10_250 * ms, 10_100 * ms, 20 * ms, cameraTimestampRealtime = false)
        assertEquals(SyncMethod.PRESS_TIME_FALLBACK, t.method); assertEquals(10_000 * ms, t.targetNs)
        assertTrue(t.note.contains("timebase", ignoreCase = true))
    }

    @Test fun fallsBackWhenCameraTimestampMissing() {
        val t = CaptureTimingPolicy.decide(10_000 * ms, 10_250 * ms, null, null, true)
        assertEquals(SyncMethod.PRESS_TIME_FALLBACK, t.method)
    }

    @Test fun fallsBackWhenTimestampImplausible() {
        // camera timestamp 20 s before the press: cannot be this capture
        val far = CaptureTimingPolicy.decide(30_000 * ms, 30_250 * ms, 10_000 * ms, 20 * ms, true)
        assertEquals(SyncMethod.PRESS_TIME_FALLBACK, far.method)
        // camera timestamp after the callback ran: impossible
        val future = CaptureTimingPolicy.decide(10_000 * ms, 10_250 * ms, 12_000 * ms, 20 * ms, true)
        assertEquals(SyncMethod.PRESS_TIME_FALLBACK, future.method)
    }

    @Test fun absurdExposureIgnored() {
        val t = CaptureTimingPolicy.decide(10_000 * ms, 10_250 * ms, 10_100 * ms, 30_000 * ms, true)
        assertEquals(SyncMethod.SENSOR_TIMESTAMP_EXPOSURE_START, t.method)
    }

    // ---------------- Timestamp compatibility findings ----------------
    @Test fun realtimeSourceAndNearbyClockIsCompatible() {
        val f = TimestampCompat.assess(timestampSourceRealtime = true, cameraTimestampNs = 5_000 * ms, elapsedRealtimeNs = 5_100 * ms)
        assertTrue(f.compatible); assertEquals(100L, f.deltaMs)
    }
    @Test fun unknownSourceIsNotCompatible() {
        assertFalse(TimestampCompat.assess(false, 5_000 * ms, 5_100 * ms).compatible)
    }
    @Test fun realtimeSourceButWildlyDifferentClockIsNotCompatible() {
        val f = TimestampCompat.assess(true, 1L, 9_000_000 * ms)
        assertFalse(f.compatible)
    }
    @Test fun noCameraTimestampYet() {
        val f = TimestampCompat.assess(true, null, 1L)
        assertFalse(f.compatible); assertNull(f.deltaMs)
    }

    // ---------------- Location policy ----------------
    private fun fix(elapsedMs: Long, acc: Double? = 5.0) = LocationFix(
        latitude = 38.9, longitude = -120.8, altitudeM = 800.0, horizontalAccuracyM = acc, verticalAccuracyM = 8.0,
        provider = "gps", fixElapsedRealtimeNs = elapsedMs * ms, fixUtcMs = 1_700_000_000_000L)

    @Test fun recentFixIsCurrent() {
        val a = LocationPolicy.assess(fix(1_000), captureElapsedRealtimeNs = 4_000 * ms)
        assertEquals(LocationStatus.CURRENT, a.status); assertEquals(3_000L, a.ageMs); assertFalse(a.isLastKnown)
    }
    @Test fun oldFixIsLastKnownAndStale() {
        val a = LocationPolicy.assess(fix(1_000), captureElapsedRealtimeNs = 61_000 * ms)
        assertEquals(LocationStatus.LAST_KNOWN, a.status); assertTrue(a.isLastKnown); assertEquals(60_000L, a.ageMs)
        assertEquals(DataStatus.STALE, a.dataStatus)
    }
    @Test fun noFixIsUnavailable() {
        val a = LocationPolicy.assess(null, 1L)
        assertEquals(LocationStatus.NONE, a.status); assertNull(a.ageMs); assertEquals(DataStatus.UNAVAILABLE, a.dataStatus)
    }
    @Test fun fixArrivingJustAfterShutterHasZeroAge() {
        val a = LocationPolicy.assess(fix(5_050), captureElapsedRealtimeNs = 5_000 * ms)
        assertEquals(0L, a.ageMs); assertEquals(LocationStatus.CURRENT, a.status)
    }
    @Test fun accuracyLevels() {
        assertEquals(GpsAccuracyLevel.GOOD, GpsAccuracyLevel.of(5.0))
        assertEquals(GpsAccuracyLevel.FAIR, GpsAccuracyLevel.of(20.0))
        assertEquals(GpsAccuracyLevel.POOR, GpsAccuracyLevel.of(80.0))
        assertEquals(GpsAccuracyLevel.UNKNOWN, GpsAccuracyLevel.of(null))
    }

    // ---------------- Compass accuracy ----------------
    @Test fun compassAccuracyMapping() {
        assertEquals(CompassAccuracy.HIGH, CompassAccuracy.fromAndroid(3))
        assertEquals(CompassAccuracy.MEDIUM, CompassAccuracy.fromAndroid(2))
        assertEquals(CompassAccuracy.LOW, CompassAccuracy.fromAndroid(1))
        assertEquals(CompassAccuracy.UNRELIABLE, CompassAccuracy.fromAndroid(0))
        assertEquals(CompassAccuracy.UNAVAILABLE, CompassAccuracy.fromAndroid(-1))
        assertEquals(CompassAccuracy.UNAVAILABLE, CompassAccuracy.fromAndroid(99))
        assertTrue(CompassAccuracy.LOW.needsCalibration); assertTrue(CompassAccuracy.UNRELIABLE.needsCalibration)
        assertFalse(CompassAccuracy.HIGH.needsCalibration)
    }
}
