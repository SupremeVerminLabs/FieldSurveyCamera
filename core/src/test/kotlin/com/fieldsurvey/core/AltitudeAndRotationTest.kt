package com.fieldsurvey.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

class AltitudeAndRotationTest {
    private val ms = 1_000_000L
    private val mslFix = TestRecords.fix.copy(altitudeMslM = 770.5, altitudeMslAccuracyM = 9.5)

    // ---- MSL altitude ------------------------------------------------------------------------------------------------
    @Test fun recordCarriesBothAltitudesSeparately() {
        val r = TestRecords.make(location = mslFix)
        assertEquals(800.0, r.location.altitudeM!!, 0.0)          // ellipsoid, as Android reported it
        assertEquals(770.5, r.location.altitudeMslM!!, 0.0)
        assertEquals(9.5, r.location.altitudeMslAccuracyM!!, 0.0)
    }

    @Test fun mslIsNullWhenNotProvidedNeverCopiedFromEllipsoid() {
        val r = TestRecords.make()
        assertEquals(800.0, r.location.altitudeM!!, 0.0)
        assertNull(r.location.altitudeMslM)
        assertNull(r.location.altitudeMslAccuracyM)
    }

    @Test fun mslSurvivesJsonRoundTrip() {
        val r = TestRecords.make(location = mslFix)
        assertEquals(r, CaptureJson.decode(CaptureJson.encode(r)))
        assertTrue(CaptureJson.encode(r).contains("\"altitude_msl_m\""))
    }

    @Test fun olderSidecarWithoutMslReadsAsNull() {
        val full = Json.parseToJsonElement(CaptureJson.encode(TestRecords.make(location = mslFix))).jsonObject
        val loc = JsonObject(full["location"]!!.jsonObject.filterKeys { !it.startsWith("altitude_msl") })
        val json = JsonObject(full + ("location" to loc)).toString()
        assertFalse(json.contains("altitude_msl"))
        val back = CaptureJson.decode(json)
        assertNull(back.location.altitudeMslM)
        assertEquals(800.0, back.location.altitudeM!!, 0.0)
    }

    @Test fun csvHasMslColumn() {
        val csv = CsvExport.write(listOf(TestRecords.make(location = mslFix)))
        val header = csv.lineSequence().first().split(",")
        val row = csv.lineSequence().drop(1).first().split(",")
        val i = header.indexOf("gps_altitude_msl_m")
        assertTrue("header: $header", i >= 0)
        assertEquals("770.5", row[i])
    }

    @Test fun overlayAltitudeNamesItsDatum() {
        val cfg = OverlayConfig(showAltitude = true)
        assertTrue(OverlayLayout.lines(TestRecords.make(location = mslFix), cfg).any { it.startsWith("Altitude") && it.contains("MSL") })
        val ell = OverlayLayout.lines(TestRecords.make(), cfg).first { it.startsWith("Altitude") }
        assertTrue(ell, ell.contains("ellipsoid"))
    }

    // ---- capture rotation from physical orientation -------------------------------------------------------------------
    @Test fun cardinalAnglesMapToSurfaceRotations() {
        // OrientationEventListener: 0 = natural portrait, 90 = top edge turned to the RIGHT (clockwise) => ROTATION_270
        assertEquals(ScreenRotation.ROT_0, CaptureRotation.fromDeviceAngle(0, ScreenRotation.ROT_0))
        assertEquals(ScreenRotation.ROT_270, CaptureRotation.fromDeviceAngle(90, ScreenRotation.ROT_0))
        assertEquals(ScreenRotation.ROT_180, CaptureRotation.fromDeviceAngle(180, ScreenRotation.ROT_0))
        assertEquals(ScreenRotation.ROT_90, CaptureRotation.fromDeviceAngle(270, ScreenRotation.ROT_0))
        assertEquals(ScreenRotation.ROT_0, CaptureRotation.fromDeviceAngle(359, ScreenRotation.ROT_90))
    }

    @Test fun nearBoundaryKeepsPreviousRotation() {
        // 50° is past the 45° boundary but inside the hysteresis band: stay portrait
        assertEquals(ScreenRotation.ROT_0, CaptureRotation.fromDeviceAngle(50, ScreenRotation.ROT_0))
        assertEquals(ScreenRotation.ROT_270, CaptureRotation.fromDeviceAngle(40, ScreenRotation.ROT_270))
        // well inside the next sector: switch
        assertEquals(ScreenRotation.ROT_270, CaptureRotation.fromDeviceAngle(65, ScreenRotation.ROT_0))
    }

    @Test fun unknownAngleWhenFlatKeepsPrevious() {
        assertEquals(ScreenRotation.ROT_90, CaptureRotation.fromDeviceAngle(-1, ScreenRotation.ROT_90))
    }

    @Test fun surfaceRotationIntegerRoundTrip() {
        for (r in ScreenRotation.values()) assertEquals(r, ScreenRotation.fromSurfaceRotation(r.surfaceRotation))
    }
}
