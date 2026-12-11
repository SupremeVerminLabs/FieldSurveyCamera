package com.fieldsurvey.app

import androidx.test.platform.app.InstrumentationRegistry
import com.fieldsurvey.app.track.TrackStore
import com.fieldsurvey.core.TrackEvent
import com.fieldsurvey.core.TrackLog
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackStoreTest {
    private val store = TrackStore(InstrumentationRegistry.getInstrumentation().targetContext)
    private val ids = ArrayList<String>()

    @After fun cleanup() { ids.forEach { store.delete(it) } }

    /** A GPS fix queued on the location thread can arrive just after Stop closed the file: it must be dropped, not crash the app. */
    @Test fun writeAfterCloseIsDroppedInsteadOfThrowing() {
        val m = store.create("writer test", null, "STANDARD", 1_000L).also { ids += it.id }
        val a = store.appender(m.id)
        assertTrue(a.write(TrackLog.eventLine(TrackEvent(1_000L, "start"))))
        a.close()
        assertFalse(a.write(TrackLog.eventLine(TrackEvent(2_000L, "late"))))
        a.close()      // a second close is harmless too
        a.sync()
        assertEquals(1, store.load(m.id).events.size)
    }
}
