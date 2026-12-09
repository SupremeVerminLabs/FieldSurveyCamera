package com.fieldsurvey.core

import org.junit.Assert.assertEquals
import org.junit.Test

class LensCsvTest {
    private fun row(r: CaptureRecord): Map<String, String> {
        // the fixture's notes contain a quoted comma; drop them so a plain split is exact
        val lines = CsvExport.write(listOf(r.copy(user = r.user.copy(notes = null)))).split("\r\n")
        val vals = lines[1].split(",")
        return CsvExport.COLUMNS.zip(vals).toMap()
    }

    @Test fun oldRecordsExportTheirEstimatedFieldOfView() {
        val m = row(TestRecords.make().let { it.copy(camera = it.camera.copy(horizontalFovDeg = 50.0, verticalFovDeg = 63.0)) })
        assertEquals("estimated", m["fov_method"])
        assertEquals("50.0", m["hfov_deg"])
        assertEquals("", m["lens_type"])
    }

    @Test fun lensColumnsComeFromTheOpticsBlock() {
        val o = CameraOptics(null, null, OpticsRequested("physical_lens_locked", "4", null),
            OpticsReported("0", "4", 7.4, null, null, null, null, null, null, null, null),
            OpticsSensor(null, null, null, null, null, null, null, null, null, null, null, null, null),
            OpticsCalculated("TELEPHOTO", 3.0, 1.0, 3.0, 69.0, true, true, FovResult(24.0, 18.0, 29.0, 24.0, 18.0, FovMethod.CALCULATED, "b")))
        val m = row(TestRecords.make().let { it.copy(camera = it.camera.copy(optics = o, horizontalFovDeg = 24.0, verticalFovDeg = 18.0)) })
        assertEquals("telephoto", m["lens_type"]); assertEquals("physical_lens_locked", m["lens_selection"]); assertEquals("4", m["physical_camera_id"])
        assertEquals("calculated", m["fov_method"]); assertEquals("24.0", m["hfov_deg"])
    }
}
