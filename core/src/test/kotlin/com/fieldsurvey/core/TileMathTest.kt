package com.fieldsurvey.core

import org.junit.Assert.assertEquals
import org.junit.Test

class TileMathTest {
    @Test fun matchesPublishedTileNumbers() {
        // OpenStreetMap wiki example: Munich (48.1372, 11.5755) is tile 8/136/88
        assertEquals(136, TileMath.x(11.5755, 8)); assertEquals(88, TileMath.y(48.1372, 8))
        assertEquals(0, TileMath.x(-180.0, 3)); assertEquals(7, TileMath.x(179.999, 3))
        assertEquals(0, TileMath.y(89.0, 3)); assertEquals(7, TileMath.y(-89.0, 3))
    }

    @Test fun countMatchesTheListedTiles() {
        val s = 38.85; val w = -120.9; val n = 38.95; val e = -120.78
        val listed = TileMath.tiles(s, w, n, e, 0, 14).toList()
        assertEquals(listed.size.toLong(), TileMath.count(s, w, n, e, 0, 14))
        assertEquals(listed.size, listed.toSet().size)
        assertEquals(1, listed.count { it.first == 0 })
    }
}
