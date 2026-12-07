package com.fieldsurvey.app

import androidx.test.platform.app.InstrumentationRegistry
import com.fieldsurvey.app.data.CaptureRepository
import com.fieldsurvey.app.data.CaptureStorage
import com.fieldsurvey.core.CaptureJson
import com.fieldsurvey.core.SidecarScan
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

class CaptureStorageTest {
    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext
    private val storage = CaptureStorage(ctx)
    private val bases = ArrayList<String>()

    @After fun cleanup() { bases.forEach { storage.deleteCapture(it) } }

    private fun newBase(t: LocalDateTime): String = storage.reserveBase(t).also { bases += it }

    @Test fun sameSecondGetsSuffixedUniqueNames() {
        val t = LocalDateTime.of(2031, 1, 2, 3, 4, 5)
        val a = newBase(t); val b = newBase(t); val c = newBase(t)
        assertEquals("20310102_030405", a); assertEquals("20310102_030405_02", b); assertEquals("20310102_030405_03", c)
    }

    @Test fun finalizePublishesBothFilesAndLeavesNoPartFiles() {
        val base = newBase(LocalDateTime.of(2031, 2, 3, 4, 5, 6))
        storage.writeJpegPart(base, byteArrayOf(1, 2, 3))
        assertTrue(storage.jpegPart(base).exists())
        storage.finalizeCapture(base, CaptureJson.encode(TestData.record()))
        assertTrue(storage.original(base).exists()); assertTrue(storage.sidecar(base).exists())
        assertFalse(storage.jpegPart(base).exists())
        val scan = SidecarScan.analyze(storage.fileNames())
        assertTrue(base in scan.complete)
        assertTrue(scan.partialFiles.none { it.startsWith(base) })
    }

    @Test fun interruptedWriteIsVisibleAsPartialAndNeverAsACompleteCapture() {
        val base = newBase(LocalDateTime.of(2031, 3, 4, 5, 6, 7))
        storage.writeJpegPart(base, byteArrayOf(9, 9))          // crash here: no rename happened
        val scan = SidecarScan.analyze(storage.fileNames())
        assertTrue(scan.partialFiles.any { it.startsWith(base) })
        assertFalse(base in scan.complete)
        storage.discardPartial(base)
        assertFalse(storage.jpegPart(base).exists())
    }

    @Test fun repositoryReadsBackWhatWasWritten() = runBlocking {
        val base = newBase(LocalDateTime.of(2031, 4, 5, 6, 7, 8))
        val rec = TestData.record().let { it.copy(originalFilename = "$base.jpg", captureId = "repo-test-$base") }
        storage.writeJpegPart(base, byteArrayOf(1)); storage.finalizeCapture(base, CaptureJson.encode(rec))
        val repo = CaptureRepository(storage); repo.refresh()
        val found = repo.find("repo-test-$base")
        assertEquals(rec, found)
        // an edit persists and the raw values stay put
        val edited = found!!.recalibrated(com.fieldsurvey.core.CalibrationOffsets(2.0, 0.5, 0.0))
        repo.save(edited)
        val again = CaptureRepository(storage).also { it.refresh() }.find("repo-test-$base")!!
        assertEquals(found.orientation.magneticBearingRawDeg, again.orientation.magneticBearingRawDeg)
        assertTrue(again.calibration.modifiedAfterCapture)
    }
}
