package com.fieldsurvey.core

import org.junit.Assert.assertTrue
import org.junit.Test

class CameraInfoTextTest {
    @Test fun olderRecordsSayTheirFieldOfViewIsEstimated() {
        val r = TestRecords.make().let { it.copy(camera = it.camera.copy(horizontalFovDeg = 50.0, verticalFovDeg = 63.0)) }
        val s = CameraInfoText.summary(r)
        assertTrue(s.contains("Horizontal FOV: 50.0°"))
        assertTrue(s.any { it.startsWith("FOV accuracy: Estimated (older record") })
        assertTrue(CameraInfoText.details(r).single().contains("before detailed lens metadata"))
    }

    @Test fun aLockedTelephotoReadsLikeTheSpecExample() {
        val o = CameraOptics("samsung", "SM-S906U", OpticsRequested("physical_lens_locked", "4", null),
            OpticsReported("0", null, 7.4, null, listOf(0, 0, 4000, 3000), "physical_result", null, null, null, null, null),
            OpticsSensor("4", "physical", 3.2, 2.4, null, null, null, null, null, null, null, null, null),
            OpticsCalculated("TELEPHOTO", 2.97, 1.0, 2.97, 69.0, true, true, FovResult(24.8, 18.7, 30.0, 24.8, 18.7, FovMethod.CALCULATED, "x")))
        val s = CameraInfoText.summary(TestRecords.make().let { it.copy(camera = it.camera.copy(optics = o)) })
        assertTrue(s.contains("Lens: Telephoto (3.0x)"))
        assertTrue(s.contains("Lens selection: Physical lens locked (confirmed)"))
        assertTrue(s.contains("Digital zoom: 1.0x"))
        assertTrue(s.contains("Horizontal FOV: 24.8°"))
        assertTrue(s.contains("FOV accuracy: Calculated (capture metadata)"))
    }

    @Test fun theOptionalOverlayLineIsOffByDefaultAndMarksEstimates() {
        val r = TestRecords.make().let { it.copy(camera = it.camera.copy(horizontalFovDeg = 50.0, zoomRatio = 1.0)) }
        assertTrue(OverlayLayout.lines(r, OverlayPresets.DETAILED).none { it.startsWith("Lens") || it.contains("HFOV") })
        val line = OverlayLayout.lines(r, OverlayPresets.DETAILED.copy(showLens = true)).single { it.contains("HFOV") }
        assertTrue(line.contains("HFOV 50.0° (est.)"))
        assertTrue(line.contains("zoom 1.0x"))
    }
}
