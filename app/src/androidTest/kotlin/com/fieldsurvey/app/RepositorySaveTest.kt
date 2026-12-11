package com.fieldsurvey.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Many edits to one photo at the same time (autosave, leaving the screen, a voice note finishing) must all be kept,
 * and the sidecar on disk must stay readable. Without the repository's write lock, edits undo each other and two
 * writers share one temporary file.
 */
@RunWith(AndroidJUnit4::class)
class RepositorySaveTest {
    @Test fun manyEditsAtOnceAreAllKeptAndTheRecordStaysReadable() {
        val c = (InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as FieldSurveyApp).container
        val rec = TestData.record(title = "Start").copy(captureId = "repository-save-test-0001", originalFilename = "20261206_990002.jpg")
        val expected = (1..50).map { "t$it" }.toSet()
        c.repository.add(rec)
        runBlocking { c.repository.save(rec) }
        try {
            runBlocking {
                expected.map { tag ->
                    launch(Dispatchers.Default) { c.repository.update(rec.captureId) { it.copy(user = it.user.copy(tags = it.user.tags + tag)) } }
                }.joinAll()
            }
            assertEquals(expected, c.repository.find(rec.captureId)?.user?.tags?.toSet())

            // read back from disk: the sidecar is whole and holds every edit
            runBlocking { c.repository.refresh() }
            assertTrue(c.repository.state.value.unreadable.none { it.base == "20261206_990002" })
            assertEquals(expected, c.repository.find(rec.captureId)?.user?.tags?.toSet())
        } finally {
            runBlocking { c.repository.delete(listOf(rec)) }
        }
    }
}
