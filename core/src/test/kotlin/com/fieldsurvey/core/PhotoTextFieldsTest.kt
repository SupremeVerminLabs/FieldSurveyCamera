package com.fieldsurvey.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotoTextFieldsTest {
    private val stored = UserSection(title = "North adit", notes = "Collapsed portal", project = "Bottle Hill",
        photoNumber = 7, jobNumber = "J-12", surveyor = "Vee", organization = "SVL", tags = listOf("adit"))

    @Test fun boxesReadBackFromARecordChangeNothing() {
        val f = PhotoTextFields.of(stored)
        assertFalse(f.differsFrom(stored))
        assertEquals(stored, f.applyTo(stored))
    }

    @Test fun emptyRecordGivesEmptyBoxesAndNoChange() {
        val empty = UserSection(title = null, notes = null, project = null)
        assertEquals(PhotoTextFields(), PhotoTextFields.of(empty))
        assertFalse(PhotoTextFields().differsFrom(empty))
    }

    @Test fun blankBoxesClearTheirValues() {
        val cleared = PhotoTextFields.of(stored).copy(title = "  ", photoNumber = "", surveyor = " ").applyTo(stored)
        assertNull(cleared.title); assertNull(cleared.photoNumber); assertNull(cleared.surveyor)
        assertEquals("Collapsed portal", cleared.notes)
    }

    @Test fun surveyBoxesAreTrimmedSoTrailingSpacesAreNotAChange() {
        val f = PhotoTextFields.of(stored).copy(jobNumber = "J-12 ", organization = " SVL")
        assertFalse(f.differsFrom(stored))
    }

    @Test fun editsAreChangesAndOtherFieldsSurvive() {
        val f = PhotoTextFields.of(stored).copy(title = "South adit", photoNumber = "012")
        assertTrue(f.differsFrom(stored))
        val u = f.applyTo(stored)
        assertEquals("South adit", u.title); assertEquals(12, u.photoNumber)
        assertEquals(listOf("adit"), u.tags)
    }

    @Test fun photoNumberZeroIsNotANumber() {
        assertNull(PhotoTextFields(photoNumber = "000").applyTo(stored).photoNumber)
    }

    @Test fun photoNumberInputKeepsSixDigits() {
        assertEquals("123456", PhotoTextFields.photoNumberInput("P-12a3456789"))
    }
}
