package com.fieldsurvey.core

import org.junit.Assert.assertEquals
import org.junit.Test

class LayerSoloTest {
    private val start = linkedMapOf("osm:streets" to true, "lidar:hillshade" to false, "srv:photos" to true)

    @Test fun onlyTurnsEverythingElseOff() {
        assertEquals(mapOf("osm:streets" to false, "lidar:hillshade" to true, "srv:photos" to false), LayerSolo.only(start, "lidar:hillshade"))
    }

    @Test fun restorePutsBackWhatWasOn() {
        val solo = LayerSolo.only(start, "lidar:hillshade") + ("vec:new" to true)
        assertEquals(mapOf("osm:streets" to true, "lidar:hillshade" to false, "srv:photos" to true, "vec:new" to true), LayerSolo.restore(solo, start))
    }
}
