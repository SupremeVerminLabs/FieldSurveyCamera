package com.fieldsurvey.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class EmbeddedRecordTest {
    private fun seg(marker: Int, data: ByteArray) =
        byteArrayOf(0xFF.toByte(), marker.toByte(), ((data.size + 2) shr 8).toByte(), (data.size + 2).toByte()) + data
    private val soi = byteArrayOf(0xFF.toByte(), 0xD8.toByte())
    private val exif = seg(0xE1, "Exif\u0000\u0000abc".toByteArray())
    private val mpf = seg(0xE2, "MPF\u0000xyz".toByteArray())
    private val scan = seg(0xDA, byteArrayOf(1, 2, 3)) + byteArrayOf(9, 8, 0xFF.toByte(), 0, 7, 0xFF.toByte(), 0xD9.toByte())
    private val photo = soi + exif + mpf + scan

    private fun write(jpeg: ByteArray, record: String?) =
        ByteArrayOutputStream().also { EmbeddedRecord.write(ByteArrayInputStream(jpeg), it, record?.toByteArray()) }.toByteArray()
    private fun read(jpeg: ByteArray) = EmbeddedRecord.read(ByteArrayInputStream(jpeg))

    @Test fun recordComesBackExactly() {
        val json = "{\n  \"notes\": \"Adit — 30° é\"\n}"
        assertEquals(EmbeddedRead.Found(json), read(write(photo, json)))
    }

    @Test fun recordGoesAfterExifAndBeforeEverythingElse() {
        val out = write(photo, "{}")
        assertArrayEquals(soi + exif, out.copyOfRange(0, soi.size + exif.size))
        assertArrayEquals(mpf + scan, out.copyOfRange(out.size - mpf.size - scan.size, out.size))
    }

    @Test fun removingTheRecordRestoresTheOriginalBytes() = assertArrayEquals(photo, write(write(photo, "{\"a\":1}"), null))

    @Test fun writingAgainReplacesTheOldRecord() {
        val twice = write(write(photo, "old"), "new")
        assertArrayEquals(write(photo, "new"), twice)
    }

    @Test fun longRecordsSpanSegments() {
        val json = "x".repeat(200_000)
        assertEquals(EmbeddedRead.Found(json), read(write(photo, json)))
        assertArrayEquals(photo, write(write(photo, json), null))
    }

    @Test fun plainPhotoHasNone() = assertEquals(EmbeddedRead.None, read(photo))
    @Test fun notAJpegHasNone() = assertEquals(EmbeddedRead.None, read("hello".toByteArray()))

    @Test(expected = java.io.IOException::class) fun refusesToWriteIntoANonJpeg() { write("hello".toByteArray(), "{}") }

    @Test fun alteredRecordIsReportedNotTrusted() {
        val out = write(photo, "{\"latitude\":38.9}")
        val i = String(out, Charsets.ISO_8859_1).indexOf("38.9")
        out[i] = '9'.code.toByte()
        assertTrue(read(out) is EmbeddedRead.Damaged)
    }

    @Test fun truncatedFileIsReportedNotCrashing() {
        val out = write(photo, "x".repeat(100_000))
        assertTrue(read(out.copyOfRange(0, 80_000)) is EmbeddedRead.Damaged)
    }

    @Test fun oversizedRecordIsRefusedWithoutReadingItAll() {
        val part = ByteArray(65_000)
        val header = "FieldSurveyRecord\u0000".toByteArray() + byteArrayOf(1, 0, 0, 0x01, 0x00, 0, 0, 0, 0)
        val segs = ByteArrayOutputStream().apply { for (i in 0 until 256) { header[19] = (i shr 8).toByte(); header[20] = i.toByte(); write(seg(0xE9, header + part)) } }.toByteArray()
        assertEquals(EmbeddedRead.Damaged("the survey data is too large"), read(soi + segs + scan))
    }
}
