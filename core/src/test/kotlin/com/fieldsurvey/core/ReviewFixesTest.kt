package com.fieldsurvey.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReviewFixesTest {
    @Test fun editingTextKeepsTagsVoiceAndGroup() {
        val r = TestRecords.make().let { it.copy(user = it.user.copy(tags = listOf("shaft"), voiceNoteFile = "x_VOICE.m4a", group = "g", groupAngleDeg = 30.0)) }
        val e = r.withText("New title", null, "Proj")
        assertEquals("New title", e.user.title); assertNull(e.user.notes); assertEquals("Proj", e.user.project)
        assertEquals(listOf("shaft"), e.user.tags)
        assertEquals("x_VOICE.m4a", e.user.voiceNoteFile)
        assertEquals("g", e.user.group); assertEquals(30.0, e.user.groupAngleDeg!!, 0.0)
    }

    private fun pm(coords: String, mode: String? = null, gx: Boolean = false) =
        "<kml><Placemark><name>P</name><Point>" + (mode?.let { if (gx) "<gx:altitudeMode>$it</gx:altitudeMode>" else "<altitudeMode>$it</altitudeMode>" } ?: "") +
            "<coordinates>$coords</coordinates></Point></Placemark></kml>"

    @Test fun kmlAltitudeModesAreHonoured() {
        assertNull(KmlPins.parse(pm("-120,38,12"))[0].altitudeM)                                 // default clampToGround: ignore value
        assertNull(KmlPins.parse(pm("-120,38,12", "clampToGround"))[0].altitudeM)
        assertNull(KmlPins.parse(pm("-120,38,12", "relativeToGround"))[0].altitudeM)            // height above ground is not MSL
        assertTrue(KmlPins.parse(pm("-120,38,12", "relativeToGround"))[0].note!!.contains("12"))
        assertEquals(12.0, KmlPins.parse(pm("-120,38,12", "absolute"))[0].altitudeM!!, 0.0)
        assertEquals(0.0, KmlPins.parse(pm("-120,38,0", "absolute"))[0].altitudeM!!, 0.0)        // a real zero is kept
        assertNull(KmlPins.parse(pm("-120,38,5", "relativeToSeaFloor", gx = true))[0].altitudeM)
    }

    @Test fun markerExportDeclaresAbsoluteAltitudeAndRoundTripsZero() {
        val kml = MarkerJson.toKml(listOf(Marker("a", "Sea", 38.0, -120.0, 0.0, null, "m"), Marker("b", "NoH", 38.1, -120.1, null, null, "m")))
        assertTrue(kml.contains("<altitudeMode>absolute</altitudeMode>"))
        val back = KmlPins.parse(kml)
        assertEquals(0.0, back[0].altitudeM!!, 0.0)
        assertNull(back[1].altitudeM)
    }
}
