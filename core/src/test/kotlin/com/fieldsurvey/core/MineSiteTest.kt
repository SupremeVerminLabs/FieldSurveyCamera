package com.fieldsurvey.core

import org.junit.Assert.*
import org.junit.Test

class MineSiteTest {
    private val site = MineSite(MineOpening.ADIT, MineCondition.PARTLY_COLLAPSED, 312.0, 5.0, 1.5, 2.1, null,
        setOf(MineHazard.WATER, MineHazard.BAD_AIR), "Trail from the ditch, 10 min")

    @Test fun featureKeepsItsMineSiteAndOldFilesAreUnchanged() {
        val f = Feature("feat-1", "North adit", mineSite = site)
        val back = FeatureJson.decode(FeatureJson.encode(listOf(f))).single()
        assertEquals(site, back.mineSite)
        val plain = Feature("feat-2", "Cabin")
        assertFalse(FeatureJson.encode(listOf(plain)).contains("mine_site"))
        assertNull(FeatureJson.decode(FeatureJson.encode(listOf(plain.copy(mineSite = MineSite())))).single().mineSite)
    }

    @Test fun reportLinesAreShortAndInTheChosenUnits() {
        val lines = MineSites.lines(site, UnitSystem.IMPERIAL)
        assertEquals("Mine site: Adit, partly collapsed; runs 312° true (NW), dip 5°; opening 4.9 ft wide × 6.9 ft high", lines[0])
        assertEquals("Hazards: bad air, water", lines[1])
        assertEquals("Access: Trail from the ditch, 10 min", lines[2])
        assertTrue(MineSites.lines(MineSite()).isEmpty())
    }

    @Test fun exportsAddTheSiteOnlyWhenThereIsOne() {
        val r = TestRecords.make()
        val plainCsv = CsvExport.write(listOf(r))
        assertFalse(plainCsv.contains("mine_site"))
        val csv = CsvExport.write(listOf(r)) { "Mine site: Adit" }
        assertTrue(csv.lines()[0].endsWith(",mine_site"))
        assertTrue(csv.lines()[1].endsWith(",Mine site: Adit"))
        assertTrue(GeoJsonExport.build(listOf(r), GeoOptions(siteOf = { "Shaft" })).contains("\"mine_site\""))
        assertTrue(KmlExport.build(listOf(r), KmlOptions(siteOf = { "Shaft" })).contains("<Data name=\"mine_site\"><value>Shaft</value></Data>"))
    }
}
