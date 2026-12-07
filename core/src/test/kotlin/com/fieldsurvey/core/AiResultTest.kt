package com.fieldsurvey.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AiResultTest {
    private val json = """{"schema":"fieldsurvey-ai/1","capture_id":"abc","model":"m","created_utc":"2026-12-07T00:00:00Z",
        "description":"A two-storey house","tags":["house","metal roof"],
        "objects":[{"label":"chimney","u":0.25,"v":0.5,"confidence":0.8},{"label":"bad","u":3,"v":0}],
        "voice_transcript":"north side of the house"}"""

    @Test fun parsesAndDropsOutOfFrameObjects() {
        val r = AiResults.parse(json)!!
        assertEquals("abc", r.captureId)
        assertEquals("A two-storey house", r.description)
        assertEquals(listOf("house", "metal roof"), r.tags)
        assertEquals(1, r.objects.size)
        assertEquals("chimney", r.objects[0].label); assertEquals(0.25, r.objects[0].u, 0.0); assertEquals(0.8, r.objects[0].confidence!!, 0.0)
        assertEquals("north side of the house", r.voiceTranscript)
    }

    @Test fun rejectsOtherDocuments() {
        assertNull(AiResults.parse("""{"schema":"other"}"""))
        assertNull(AiResults.parse("not json"))
        assertTrue(AiResults.parse("""{"schema":"fieldsurvey-ai/1","capture_id":"x"}""")!!.objects.isEmpty())
    }
}
