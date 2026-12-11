package com.fieldsurvey.core

import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotoNumbersTest {
    private fun rec(base: String, project: String?, n: Int?, secs: Long, title: String? = null) =
        TestRecords.make(base = base, project = project, title = title, instant = Instant.ofEpochSecond(1_800_000_000L + secs))
            .let { it.copy(user = it.user.copy(photoNumber = n)) }

    @Test fun labelPadsToThreeDigitsAndGrows() {
        assertEquals("P-001", PhotoNumbers.label(1))
        assertEquals("P-042", PhotoNumbers.label(42))
        assertEquals("P-1234", PhotoNumbers.label(1234))
        assertNull(PhotoNumbers.label(null as Int?))
        assertNull(PhotoNumbers.label(0))
    }

    @Test fun nextContinuesWithinTheSameProjectOnly() {
        val rs = listOf(rec("a", "Bottle Hill", 3, 0), rec("b", "bottle hill ", 7, 1), rec("c", "Other", 20, 2), rec("d", null, 2, 3))
        assertEquals(8, PhotoNumbers.next(rs, "Bottle Hill"))
        assertEquals(21, PhotoNumbers.next(rs, "Other"))
        assertEquals(3, PhotoNumbers.next(rs, null))
        assertEquals(1, PhotoNumbers.next(rs, "New job"))
    }

    @Test fun deletingAPhotoLeavesAGapInsteadOfReusingANumberBelowTheTop() {
        val rs = listOf(rec("a", "P", 1, 0), rec("c", "P", 3, 2))   // 2 was deleted
        assertEquals(4, PhotoNumbers.next(rs, "P"))
    }

    @Test fun fillMissingNumbersInTimeOrderAfterTheHighestAndLeavesNumberedPhotosAlone() {
        val rs = listOf(rec("late", "P", null, 50), rec("early", "P", null, 10), rec("done", "P", 4, 30), rec("x", "Q", null, 5))
        val changed = PhotoNumbers.fillMissing(rs).associate { it.originalFilename to it.user.photoNumber }
        assertEquals(mapOf("early.jpg" to 5, "late.jpg" to 6, "x.jpg" to 1), changed)
    }

    @Test fun duplicatesAreReportedPerProject() {
        val rs = listOf(rec("a", "P", 2, 0), rec("b", "P", 2, 1), rec("c", "Q", 2, 2))
        assertEquals(mapOf("p" to listOf(2)), PhotoNumbers.duplicates(rs))
    }

    @Test fun displayNameCombinesNumberAndTitle() {
        assertEquals("P-007 Adit portal", PhotoNumbers.displayName(rec("a", "P", 7, 0, "Adit portal")))
        assertEquals("P-007", PhotoNumbers.displayName(rec("a", "P", 7, 0, null)))
        assertEquals("Adit portal", PhotoNumbers.displayName(rec("a", "P", null, 0, "Adit portal")))
        assertEquals("a.jpg", PhotoNumbers.displayName(rec("a", "P", null, 0, null)))
    }

    @Test fun surveyFieldsRoundTripAndOlderRecordsStayByteIdentical() {
        val plain = TestRecords.make()
        val json = CaptureJson.encode(plain)
        assertFalse(json.contains("photo_number")); assertFalse(json.contains("surveyor")); assertFalse(json.contains("job_number"))
        val full = plain.copy(user = plain.user.copy(photoNumber = 12, surveyor = "Vermin", organization = "Supreme Vermin Labs", jobNumber = "BH-2026-04"))
        val back = CaptureJson.decode(CaptureJson.encode(full))
        assertEquals(full.user, back.user)
        assertEquals(json, CaptureJson.encode(CaptureJson.decode(json)))
    }

    @Test fun csvKmlGeoJsonAndSearchCarryTheNumber() {
        val r = TestRecords.make().let { it.copy(user = it.user.copy(photoNumber = 9, surveyor = "Vermin", jobNumber = "J-1")) }
        val csv = CsvExport.write(listOf(r)).split("\r\n")
        val header = csv[0].split(","); val row = csv[1]
        assertEquals(listOf("photo_number", "surveyor", "organization", "job_number"), header.takeLast(4))
        assertTrue(row.endsWith(",P-009,Vermin,,J-1"))
        assertTrue(KmlExport.build(listOf(r)).contains("<name>P-009 Adit portal</name>"))
        assertTrue(GeoJsonExport.build(listOf(r)).replace(" ", "").contains("\"photo_number\":\"P-009\""))
        assertTrue(CaptureSearch.matches(r, "p-009"))
        assertTrue(CaptureSearch.matches(r, "j-1"))
        assertFalse(CaptureSearch.matches(r, "p-010"))
    }

    @Test fun hudTitleLineShowsTheNumberEvenWithoutATitle() {
        val r = TestRecords.make(title = null).let { it.copy(user = it.user.copy(photoNumber = 3)) }
        assertTrue(OverlayLayout.lines(r, OverlayPresets.DETAILED).contains("P-003"))
        val none = TestRecords.make(title = null)
        assertFalse(OverlayLayout.lines(none, OverlayPresets.DETAILED).any { it.startsWith("P-") })
    }
}
