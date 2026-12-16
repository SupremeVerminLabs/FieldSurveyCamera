package com.fieldsurvey.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class SafeFileTest {
    private fun dir() = Files.createTempDirectory("safefile").toFile()

    @Test fun writeThenRead() {
        val f = java.io.File(dir(), "markers.json")
        SafeFile.writeAtomic(f, "[1,2]")
        val r = SafeFile.read(f, "none") { it }
        assertEquals("[1,2]", r.value); assertNull(r.setAsideAs)
        assertFalse(java.io.File(f.path + ".part").exists())
    }

    @Test fun missingFileIsEmpty() {
        val r = SafeFile.read(java.io.File(dir(), "nope.json"), "none") { it }
        assertEquals("none", r.value); assertNull(r.setAsideAs); assertNull(r.error)
    }

    @Test fun unreadableFileIsKeptNotOverwritten() {
        val d = dir(); val f = java.io.File(d, "markers.json")
        f.writeText("{cut off")
        val r = SafeFile.read(f, emptyList<Int>()) { error("bad json") }
        assertEquals(emptyList<Int>(), r.value)
        assertEquals(java.io.File(d, "markers.json.bad"), r.setAsideAs)
        assertEquals("{cut off", r.setAsideAs!!.readText())
        // the next save writes a fresh file and leaves the set-aside copy alone
        SafeFile.writeAtomic(f, "[]")
        assertEquals("{cut off", java.io.File(d, "markers.json.bad").readText())
        // a second bad file doesn't replace the first
        f.writeText("also bad")
        val r2 = SafeFile.read(f, emptyList<Int>()) { error("bad") }
        assertEquals(java.io.File(d, "markers.json.bad2"), r2.setAsideAs)
        assertTrue(java.io.File(d, "markers.json.bad").exists())
    }
}
