package com.fieldsurvey.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HudOrderTest {
    private val cfg = OverlayPresets.DETAILED
    private fun kinds(lines: List<String>) = lines.map { l ->
        when {
            l == "Adit portal" -> "title"
            l.startsWith("Bearing") -> "bearing"
            l.startsWith("Elevation") -> "elevation"
            l.startsWith("Roll") -> "roll"
            l.startsWith("Altitude") -> "altitude"
            l.startsWith("GPS accuracy") -> "gps"
            l.startsWith("Compass accuracy") -> "compass"
            l.startsWith("2026-") -> "date"
            l.startsWith("Timber") -> "notes"
            l.contains("38.9") || l.contains("N ") -> "location"
            else -> "other:$l"
        }
    }

    @Test fun defaultOrderMatchesTheOriginalLayout() {
        assertEquals(listOf("title", "location", "bearing", "elevation", "roll", "altitude", "gps", "compass", "date", "notes"),
            kinds(OverlayLayout.lines(TestRecords.make(), cfg)))
    }

    @Test fun aStyleOrderMovesLines() {
        val c = cfg.copy(fieldOrder = listOf(HudField.DATE_TIME, HudField.LOCATION))
        val k = kinds(OverlayLayout.lines(TestRecords.make(), c))
        assertEquals(listOf("date", "location", "title", "bearing"), k.take(4))   // named first, the rest keep the default order
        assertEquals(10, k.size)
    }

    @Test fun aPhotoOrderBeatsTheStyleOrder() {
        val r = TestRecords.make().let { it.copy(user = it.user.copy(hudOrder = listOf(HudField.LOCATION, HudField.DATE_TIME))) }
        val c = cfg.copy(fieldOrder = listOf(HudField.DATE_TIME))
        assertEquals(listOf("location", "date"), kinds(OverlayLayout.lines(r, c)).take(2))
    }

    @Test fun orderNeverShowsAFieldTheStyleHides() {
        val r = TestRecords.make().let { it.copy(user = it.user.copy(hudOrder = listOf(HudField.ROLL, HudField.DATE_TIME))) }
        val k = kinds(OverlayLayout.lines(r, OverlayPresets.MINIMAL))
        assertFalse(k.contains("roll")); assertFalse(k.contains("date"))
        assertEquals(listOf("bearing", "elevation"), k)
    }

    @Test fun resolveDropsDuplicatesAndAppendsMissing() {
        val full = HudOrder.resolve(listOf(HudField.NOTES, HudField.NOTES, HudField.TITLE))
        assertEquals(HudField.values().size, full.size)
        assertEquals(listOf(HudField.NOTES, HudField.TITLE), full.take(2))
        assertEquals(full.toSet().size, full.size)
    }

    @Test fun moveSwapsWithTheNeighbourAndStopsAtTheEnds() {
        val d = HudOrder.resolve(emptyList())
        val up = HudOrder.move(d, HudField.LOCATION, -1)
        assertEquals(HudField.LOCATION, up[0]); assertEquals(HudField.TITLE, up[1])
        assertEquals(up, HudOrder.move(up, HudField.LOCATION, -1))
        val last = d.last()
        assertEquals(d, HudOrder.move(d, last, +1))
        assertEquals(HudField.DATE_TIME, HudOrder.toTop(d, HudField.DATE_TIME)[0])
    }

    @Test fun moveAmongShownSkipsHiddenFields() {
        // Minimal shows bearing and elevation only; moving elevation up in that view should land it above bearing
        val shown = HudOrder.shownFields(OverlayPresets.MINIMAL)
        val moved = HudOrder.moveAmong(HudOrder.resolve(emptyList()), shown, HudField.ELEVATION, -1)
        assertTrue(moved.indexOf(HudField.ELEVATION) < moved.indexOf(HudField.BEARING))
    }

    @Test fun photoOrderSurvivesTheSidecarAndAbsentStaysAbsent() {
        val r = TestRecords.make().let { it.copy(user = it.user.copy(hudOrder = listOf(HudField.DATE_TIME, HudField.LOCATION))) }
        assertEquals(r, CaptureJson.decode(CaptureJson.encode(r)))
        val plain = TestRecords.make()
        assertNull(CaptureJson.decode(CaptureJson.encode(plain)).user.hudOrder)
        assertFalse(CaptureJson.encode(plain).contains("hud_order"))
    }

    @Test fun styleOrderSurvivesJsonAndUnknownNamesAreDropped() {
        val c = cfg.copy(name = "Mine", fieldOrder = listOf(HudField.NOTES, HudField.BEARING))
        assertEquals(c, OverlayConfigJson.decode(OverlayConfigJson.encode(c)))
        val back = OverlayConfigJson.decode("""{"name":"x","field_order":["NOTES","SPACESHIP","TITLE"]}""")
        assertEquals(listOf(HudField.NOTES, HudField.TITLE), back.fieldOrder)
        assertEquals(emptyList<HudField>(), OverlayConfigJson.decode("""{"name":"old"}""").fieldOrder)
    }
}
