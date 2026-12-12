package com.fieldsurvey.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotoImportTest {
    private val record = TestRecords.make(base = "20261206_192530")
    private val json = CaptureJson.encode(record)

    private fun add(text: String, ids: Set<String> = emptySet(), bases: Set<String> = emptySet()) =
        PhotoImport.plan(text, ids, bases) as ImportPlan.Add

    @Test fun freeNameIsKeptAndTheRecordTextIsUntouched() {
        val p = add(json)
        assertEquals("20261206_192530", p.base)
        assertEquals(json, p.json)
    }

    @Test fun suffixedNameIsKept() {
        val r = TestRecords.make(base = "20261206_192530_02")
        assertEquals("20261206_192530_02", add(CaptureJson.encode(r)).base)
    }

    @Test fun takenNameGetsASuffixAndOnlyTheFilenameChanges() {
        val p = add(json.replaceFirst("{", "{\n    \"future_key\": 5,"), bases = setOf("20261206_192530"))
        assertEquals("20261206_192530_02", p.base)
        assertEquals("20261206_192530_02.jpg", p.record.originalFilename)
        assertEquals(record.copy(originalFilename = "20261206_192530_02.jpg"), CaptureJson.decode(p.json))
        assertTrue("unknown keys survive", p.json.contains("future_key"))
    }

    @Test fun samePhotoAlreadyHereIsSkipped() =
        assertEquals(ImportPlan.Duplicate, PhotoImport.plan(json, setOf(record.captureId), emptySet()))

    @Test fun hostileFilenameNeverBecomesAPath() {
        val p = add(json.replace("20261206_192530.jpg", "../../evil.jpg"))
        assertTrue(p.base.matches(Regex("""\d{8}_\d{6}(_\d{2,})?""")))
        assertEquals("${p.base}.jpg", p.record.originalFilename)
    }

    @Test fun newerAndBrokenRecordsAreRefusedWithAReason() {
        assertTrue(PhotoImport.plan(json.replace("\"schema_version\": 1", "\"schema_version\": 99"), emptySet(), emptySet()) is ImportPlan.Refused)
        assertTrue(PhotoImport.plan("nope", emptySet(), emptySet()) is ImportPlan.Refused)
    }

    @Test fun voiceNoteNameFollowsARenamedPhoto() {
        val r = record.copy(user = record.user.copy(voiceNoteFile = "20261206_192530_VOICE.m4a"))
        val p = add(CaptureJson.encode(r), bases = setOf("20261206_192530"))
        assertEquals("20261206_192530_02_VOICE.m4a", p.record.user.voiceNoteFile)
        assertEquals(p.record, CaptureJson.decode(p.json))
    }
}
