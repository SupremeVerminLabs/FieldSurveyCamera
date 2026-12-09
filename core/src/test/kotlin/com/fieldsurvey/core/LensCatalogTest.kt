package com.fieldsurvey.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LensCatalogTest {
    // sensor 7.0 x 5.25 mm for the main lens; other lenses get their own sizes so magnification must use FOV, not focal length alone
    private fun cam(id: String, f: Double, w: Double, h: Double, mp: Double? = 12.0, parent: String? = null, direct: Boolean = parent == null,
                    logical: Boolean = false, depth: Boolean = false, compatible: Boolean = true) =
        CameraDescriptor(id, parent, f, w, h, mp, compatible, depth, logical, direct)

    private fun labels(l: List<LensOption>) = l.map { it.label }

    @Test fun deviceA_logicalCameraWithHiddenPhysicalLensesAndADepthSensor() {
        // S22+-like: logical 0 = {2 ultra-wide, 3 main, 4 tele}; 5 = depth only
        val cams = listOf(
            cam("0", 5.4, 7.0, 5.25, logical = true),
            cam("2", 2.2, 5.0, 3.75, parent = "0", direct = false),   // ~0.6x
            cam("3", 5.4, 7.0, 5.25, parent = "0", direct = false),
            cam("4", 7.4, 3.2, 2.4, parent = "0", direct = false),    // ~3.0x
            cam("5", 2.0, 2.0, 1.5, mp = 0.3, depth = true),
        )
        val l = LensCatalog.build(cams, "0")
        assertEquals(listOf("0.6x", "1.0x", "3.0x"), labels(l))
        assertTrue(l.all { it.access == LensAccess.PHYSICAL_STREAM && it.openId == "0" })
        assertEquals(listOf(LensType.ULTRAWIDE, LensType.WIDE, LensType.TELEPHOTO), l.map { it.type })
        assertEquals("3", l[1].cameraId)
        assertEquals(1.0, l[1].magnification, 0.0)
    }

    @Test fun deviceB_separatelyOpenableCameras() {
        val cams = listOf(cam("0", 5.4, 7.0, 5.25), cam("2", 3.4, 5.5, 4.125), cam("3", 13.0, 3.4, 2.55))
        val l = LensCatalog.build(cams, "0")
        assertEquals(listOf("0.8x", "1.0x", "5.0x"), labels(l))
        assertTrue(l.all { it.access == LensAccess.DIRECT && it.physicalId == null && it.openId == it.cameraId })
    }

    @Test fun deviceC_fourLensesWidestFirstAndPrecisionKept() {
        val cams = listOf(cam("0", 5.4, 7.0, 5.25), cam("1", 24.54, 3.2, 2.4), cam("2", 1.9, 5.0, 3.75), cam("3", 7.4, 3.2, 2.4))
        val l = LensCatalog.build(cams, "0")
        assertEquals(listOf("0.5x", "1.0x", "3.0x", "10.0x"), labels(l))
        val tele = l.last().magnification
        assertTrue(tele > 9.0 && tele != 10.0)   // full precision internally, rounded only for display
    }

    @Test fun deviceD_singleCamera() {
        val l = LensCatalog.build(listOf(cam("0", 4.0, 5.6, 4.2)), "0")
        assertEquals(listOf("1.0x"), labels(l))
    }

    @Test fun aLowResolutionMacroAndANonPhotoCameraAreExcluded() {
        val cams = listOf(cam("0", 5.4, 7.0, 5.25), cam("6", 2.5, 2.8, 2.1, mp = 2.0), cam("7", 3.0, 5.0, 3.75, compatible = false), cam("8", 3.0, 5.0, 3.75, mp = null))
        assertEquals(listOf("1.0x"), labels(LensCatalog.build(cams, "0")))
    }

    @Test fun aLensReachableBothWaysIsListedOnceAsDirect() {
        val cams = listOf(cam("0", 5.4, 7.0, 5.25, logical = true), cam("3", 5.4, 7.0, 5.25, parent = "0", direct = false),
            cam("4", 7.4, 3.2, 2.4, parent = "0", direct = false), cam("4b", 7.4, 3.2, 2.4))
        val l = LensCatalog.build(cams, "0")
        assertEquals(listOf("1.0x", "3.0x"), labels(l))
        assertEquals(LensAccess.DIRECT, l[1].access)
    }

    @Test fun labelsRoundToATenthAndSnapNearbyWholeStepsAboveTwo() {
        assertEquals("0.6x", LensCatalog.label(0.565))
        assertEquals("3.0x", LensCatalog.label(2.93))
        assertEquals("2.5x", LensCatalog.label(2.47))
        assertEquals("1.4x", LensCatalog.label(1.43))
        assertEquals("10.0x", LensCatalog.label(9.94))
    }

    @Test fun magnificationUsesFieldOfViewSoSensorSizeCounts() {
        // same focal length, half-size sensor = twice the magnification
        assertEquals(2.0, LensCatalog.magnification(5.0, 3.5, 2.625, 5.0, 7.0, 5.25)!!, 1e-9)
        assertNull(LensCatalog.magnification(null, 3.5, 2.6, 5.0, 7.0, 5.25))
    }
}
