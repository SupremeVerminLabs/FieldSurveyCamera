package com.fieldsurvey.app

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.fieldsurvey.app.ui.DetailScreen
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The photo detail screen: Delete lives in the ⋮ menu (not beside Back), and typed text saves itself with no Save button. */
@RunWith(AndroidJUnit4::class)
class DetailScreenTest {
    @get:Rule val compose = createComposeRule()

    @Test fun deleteIsInTheMenuAndTypedTextSavesItself() {
        val c = (InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as FieldSurveyApp).container
        val rec = TestData.record(title = "Before").copy(captureId = "detail-screen-test-0001", originalFilename = "20261206_990001.jpg")
        c.repository.add(rec)
        runBlocking { c.repository.save(rec) }
        try {
            compose.setContent { DetailScreen(c, rec, onBack = {}) }
            compose.waitForIdle()

            // Delete is not on screen until the ⋮ menu opens, and it still asks first
            compose.onNodeWithTag("detail_delete").assertDoesNotExist()
            shot("detail_top")
            compose.onNodeWithTag("detail_more").performClick()
            compose.onNodeWithTag("detail_delete").performClick()
            compose.onNodeWithText("Delete this capture?").assertExists()
            compose.onNodeWithText("Cancel").performClick()
            assertEquals("Before", c.repository.find(rec.captureId)?.user?.title)

            // typing is enough: the record changes shortly after, with no Save press
            compose.onNodeWithTag("detail_title").performTextReplacement("After autosave")
            compose.waitUntil(timeoutMillis = 10_000) { c.repository.find(rec.captureId)?.user?.title == "After autosave" }
            compose.onNodeWithTag("detail_text_status").assertExists()

            // the export menu offers the survey PDF first
            compose.onNodeWithTag("detail_export").performClick()
            compose.onNodeWithTag("detail_survey_pdf").assertExists()
            shot("detail_export_menu")
        } finally {
            runBlocking { c.repository.delete(listOf(rec)) }
        }
    }

    private fun shot(name: String) {
        runCatching {
            InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("screencap -p /data/local/tmp/fsc_$name.png").use { pfd ->
                android.os.ParcelFileDescriptor.AutoCloseInputStream(pfd).use { it.readBytes() }
            }
        }
    }
}
