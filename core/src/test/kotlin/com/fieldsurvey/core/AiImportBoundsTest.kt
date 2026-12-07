package com.fieldsurvey.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class AiImportBoundsTest {
    private fun zip(vararg entries: Pair<String, ByteArray>): ByteArray {
        val bos = ByteArrayOutputStream()
        ZipOutputStream(bos).use { z -> entries.forEach { (n, b) -> z.putNextEntry(ZipEntry(n)); z.write(b); z.closeEntry() } }
        return bos.toByteArray()
    }

    @Test fun readsOnlyAiJsonEntriesWithinLimits() {
        val r = BoundedZip.read(zip("a_AI.json" to "{}".toByteArray(), "photo.jpg" to ByteArray(10), "dir/b_AI.json" to "{}".toByteArray()).inputStream(),
            nameFilter = { it.endsWith("_AI.json") })
        assertEquals(listOf("a_AI.json", "b_AI.json"), r.entries.map { it.first })
        assertTrue(r.problems.isEmpty())
    }

    @Test fun oversizeEntryIsRejectedWithoutReadingItAll() {
        val big = ByteArray(2_000_000) { 'x'.code.toByte() }                 // highly compressible: a small "zip bomb"
        val r = BoundedZip.read(zip("big_AI.json" to big, "ok_AI.json" to "{}".toByteArray()).inputStream(), maxEntryBytes = 256 * 1024, nameFilter = { true })
        assertEquals(listOf("ok_AI.json"), r.entries.map { it.first })
        assertTrue(r.problems.single().contains("big_AI.json"))
    }

    @Test fun entryCountAndTotalAreCapped() {
        val many = (1..30).map { "e${it}_AI.json" to "{}".toByteArray() }.toTypedArray()
        val r = BoundedZip.read(zip(*many).inputStream(), maxEntries = 10, nameFilter = { true })
        assertEquals(10, r.entries.size)
        assertTrue(r.problems.any { it.contains("more than 10") })
        val t = BoundedZip.read(zip(*(1..5).map { "t${it}_AI.json" to ByteArray(1000) }.toTypedArray()).inputStream(), maxTotalBytes = 2500, nameFilter = { true })
        assertEquals(2, t.entries.size)
    }

    @Test fun boundedSingleFile() {
        assertEquals("abc", BoundedZip.readCapped("abc".byteInputStream(), 10)!!.toString(Charsets.UTF_8))
        assertNull(BoundedZip.readCapped(ByteArray(11).inputStream(), 10))
    }

    // ---- AiResults bounds ------------------------------------------------------------------------------------------
    @Test fun parseClampsTextCountsAndConfidenceAndKeepsNotes() {
        val longText = "x".repeat(5000)
        val objs = (1..80).joinToString(",") { """{"label":"o$it","u":0,"v":0,"confidence":${if (it == 1) 5.0 else 0.5}}""" }
        val json = """{"schema":"fieldsurvey-ai/1","capture_id":"id","description":"$longText","tags":["ok", 7, "a;b"],
            "objects":[$objs],"notes":"check the scale","voice_transcript":"t"}"""
        val r = AiResults.parse(json)!!
        assertEquals(AiResults.MAX_DESCRIPTION, r.description!!.length)
        assertEquals(AiResults.MAX_OBJECTS, r.objects.size)
        assertNull(r.objects[0].confidence)                       // 5.0 is not a probability
        assertEquals(0.5, r.objects[1].confidence!!, 0.0)
        assertEquals(listOf("ok", "ab"), r.tags)                  // non-strings dropped, separator stripped
        assertEquals("check the scale", r.notes)
    }

    @Test fun tagSanitising() {
        assertEquals("metal roof", AiResults.sanitizeTag("  Metal Roof\n"))
        assertEquals("ab", AiResults.sanitizeTag("a;b"))
        assertEquals(32, AiResults.sanitizeTag("y".repeat(50))!!.length)
        assertNull(AiResults.sanitizeTag(" ;; "))
    }
}
