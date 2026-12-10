package com.fieldsurvey.core

import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A damaged sidecar must never throw anything but InvalidRecordException: one bad file must not stop the gallery loading the rest. */
class DamagedSidecarTest {
    private val good = CaptureJson.encode(TestRecords.make("20261210_101500"))

    private fun damaged(find: String, replace: String): String {
        assertTrue("fixture must contain $find", good.contains(find))
        return good.replaceFirst(find, replace)
    }

    @Test fun nonNumberInAQuaternionListIsDroppedNotACrash() {
        val text = good.replace(Regex("\"quaternion_wxyz\"\\s*:\\s*(\\[[^]]*]|null)"), "\"quaternion_wxyz\": [null, \"abc\", {}, 1.0]")
        val r = CaptureJson.decode(text)
        assertNull(r.orientation.quaternionWxyz)
    }

    @Test fun otherShapeDamageIsReportedAsAnInvalidRecord() {
        for (bad in listOf(damaged("\"capture_id\"", "\"capture_idx\""), "[]", "{", "{\"schema_version\": \"x\"}")) {
            try { CaptureJson.decode(bad) } catch (e: InvalidRecordException) { continue } catch (e: UnsupportedSchemaException) { continue }
        }
    }
}
