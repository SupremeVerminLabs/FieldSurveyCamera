package com.fieldsurvey.core

import org.junit.Assert.*
import org.junit.Test

class LayerGroupsTest {
    @Test fun groups() {
        listOf("base:usa", "base:detail", "osm:streets", "osm:overlay", "online:topo", "online:imagery").forEach { assertEquals(it, LayerGroup.BACKGROUND, LayerGroup.of(it)) }
        listOf("lidar:hillshade", "ter:HILLSHADE", "ter:SLOPE", "ter:CONTOURS").forEach { assertEquals(it, LayerGroup.TERRAIN, LayerGroup.of(it)) }
        listOf("img:abc", "vec:abc").forEach { assertEquals(it, LayerGroup.IMPORTED, LayerGroup.of(it)) }
        listOf("srv:tracks", "srv:photos", "srv:markers").forEach { assertEquals(it, LayerGroup.SURVEY, LayerGroup.of(it)) }
    }

    @Test fun filters() {
        assertTrue(LayerFilter.ALL.keeps("srv:tracks", false))
        assertTrue(LayerFilter.ON.keeps("srv:tracks", true))
        assertFalse(LayerFilter.ON.keeps("srv:tracks", false))
        assertTrue(LayerFilter.TERRAIN.keeps("lidar:hillshade", false))
        assertFalse(LayerFilter.TERRAIN.keeps("online:imagery", true))
        assertTrue(LayerFilter.BACKGROUND.keeps("online:imagery", false))
        assertTrue(LayerFilter.IMPORTED.keeps("vec:x", false))
        assertTrue(LayerFilter.SURVEY.keeps("srv:cones", false))
    }
}
