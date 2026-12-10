package com.fieldsurvey.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HudPaletteTest {
    @Test fun nothingChosenMeansNothingChanged() {
        assertEquals(emptyMap<HudRole, String>(), HudPalette.parse(null)); assertEquals(emptyMap<HudRole, String>(), HudPalette.parse(""))
        assertEquals("", HudPalette.encode(emptyMap())); assertTrue(HudPalette.resolve(emptyMap()).isEmpty())
    }

    @Test fun choicesRoundTrip() {
        val m = mapOf(HudRole.TEXT to "yellow", HudRole.HORIZON to "cyan", HudRole.WARN to "red")
        assertEquals(m, HudPalette.parse(HudPalette.encode(m)))
        val argb = HudPalette.resolve(m)
        assertEquals(HudPalette.swatch("yellow")!!.argb, argb[HudRole.TEXT]); assertNull(argb[HudRole.ACCENT])
    }

    @Test fun damagedOrUnknownEntriesAreDroppedNotFatal() {
        val m = HudPalette.parse("TEXT=yellow;;NOPE=red;ACCENT=notacolour;GOOD;=;WARN=orange;TEXT=cyan")
        assertEquals(mapOf(HudRole.TEXT to "cyan", HudRole.WARN to "orange"), m)
    }

    @Test fun theSavedCopyDefaultsAreSwatchesSoTheEditorShowsThemSelected() {
        val d = OverlayConfig()
        assertNotNull(HudPalette.keyOf(d.textColorArgb)); assertNotNull(HudPalette.keyOf(d.crosshairColorArgb))
        assertEquals("white", HudPalette.keyOf(d.textColorArgb)); assertEquals("yellow", HudPalette.keyOf(d.crosshairColorArgb))
        assertNull(HudPalette.keyOf(0xFF123456.toInt()))
    }

    @Test fun swatchesAreOpaqueAndDistinct() {
        assertEquals(HudPalette.SWATCHES.size, HudPalette.SWATCHES.map { it.key }.toSet().size)
        assertEquals(HudPalette.SWATCHES.size, HudPalette.SWATCHES.map { it.argb }.toSet().size)
        assertTrue(HudPalette.SWATCHES.all { (it.argb ushr 24) == 0xFF })
        assertEquals(HudRole.values().size, HudRole.values().map { it.name }.toSet().size)
    }
}
