package com.fieldsurvey.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RangeLimitsTest {
    private val shaft = Marker("m1", "Shaft", 38.9, -120.8, null, null, "kml:mines", "shaft")
    private val gate = Marker("m2", "Gate", 38.9, -120.8, null, null, "manual")
    private val adit = Marker("m3", "Adit", 38.9, -120.8, null, null, "kml:mines", "adit")

    @Test fun nothingIsLimitedByDefault() {
        val r = RangeLimits()
        assertNull(r.limitFor(shaft))
        assertTrue(r.isVisible(shaft, 1_000_000.0, active = false))
    }

    @Test fun aGroupRuleLimitsEveryMarkerFromThatSourceAtTheDefaultDistance() {
        val r = RangeLimits(defaultLimitM = 5_000.0, rules = listOf(RangeRule(RangeScope.GROUP, "kml:mines", true, null)))
        assertEquals(5_000.0, r.limitFor(shaft)!!, 0.0)
        assertEquals(5_000.0, r.limitFor(adit)!!, 0.0)
        assertNull(r.limitFor(gate))
        assertTrue(r.isVisible(shaft, 4_999.0, false))
        assertFalse(r.isVisible(shaft, 5_001.0, false))
        assertTrue(r.isVisible(gate, 50_000.0, false))
    }

    @Test fun aTagRuleCoversMarkersAcrossGroupsAndCanCarryItsOwnDistance() {
        val r = RangeLimits(defaultLimitM = 5_000.0, rules = listOf(RangeRule(RangeScope.TAG, "shaft", true, 800.0)))
        assertEquals(800.0, r.limitFor(shaft)!!, 0.0)
        assertNull(r.limitFor(adit))
        assertFalse(r.isVisible(shaft, 900.0, false))
    }

    @Test fun tagMatchingIgnoresCaseAndSpaces() {
        val r = RangeLimits(rules = listOf(RangeRule(RangeScope.TAG, "Shaft ", true, 100.0)))
        assertEquals(100.0, r.limitFor(shaft)!!, 0.0)
    }

    @Test fun individualBeatsGroupBeatsTag() {
        val r = RangeLimits(defaultLimitM = 5_000.0, rules = listOf(
            RangeRule(RangeScope.TAG, "shaft", true, 300.0),
            RangeRule(RangeScope.GROUP, "kml:mines", true, 2_000.0),
            RangeRule(RangeScope.MARKER, "m1", true, 100.0),
        ))
        assertEquals(100.0, r.limitFor(shaft)!!, 0.0)   // individual
        assertEquals(2_000.0, r.limitFor(adit)!!, 0.0)  // group (adit has no tag rule)
    }

    @Test fun anIndividualOffAlwaysShowsEvenInsideALimitedGroup() {
        val r = RangeLimits(rules = listOf(
            RangeRule(RangeScope.GROUP, "kml:mines", true, 100.0),
            RangeRule(RangeScope.MARKER, "m1", false, null),
        ))
        assertNull(r.limitFor(shaft))
        assertTrue(r.isVisible(shaft, 99_999.0, false))
        assertFalse(r.isVisible(adit, 99_999.0, false))
    }

    @Test fun theMarkerBeingGuidedToIsNeverHidden() {
        val r = RangeLimits(rules = listOf(RangeRule(RangeScope.MARKER, "m1", true, 100.0)))
        assertFalse(r.isVisible(shaft, 5_000.0, active = false))
        assertTrue(r.isVisible(shaft, 5_000.0, active = true))
    }

    @Test fun setRuleReplacesAndNullRemoves() {
        var r = RangeLimits().withRule(RangeRule(RangeScope.GROUP, "g", true, 10.0))
        r = r.withRule(RangeRule(RangeScope.GROUP, "g", true, 20.0))
        assertEquals(1, r.rules.size)
        assertEquals(20.0, r.rules[0].limitM!!, 0.0)
        r = r.withoutRule(RangeScope.GROUP, "g")
        assertTrue(r.rules.isEmpty())
    }

    @Test fun everyPhotoSpotMarkerFallsIntoOnePhotoGroup() {
        val a = Marker("p1", "Spot: a", 1.0, 1.0, null, null, PhotoPin.SOURCE_PREFIX + "cap-1")
        val b = Marker("p2", "Spot: b", 1.0, 1.0, null, null, PhotoPin.SOURCE_PREFIX + "cap-2")
        val r = RangeLimits(rules = listOf(RangeRule(RangeScope.GROUP, RangeLimits.PHOTO_GROUP, true, 50.0)))
        assertEquals(50.0, r.limitFor(a)!!, 0.0)
        assertEquals(50.0, r.limitFor(b)!!, 0.0)
        assertNull(r.limitFor(gate))
    }

    @Test fun roundTripsThroughJsonAndBadInputFallsBackToNoLimits() {
        val r = RangeLimits(defaultLimitM = 1234.5, rules = listOf(RangeRule(RangeScope.TAG, "adit", true, null), RangeRule(RangeScope.MARKER, "m9", false, 55.0)))
        assertEquals(r, RangeLimitsJson.decode(RangeLimitsJson.encode(r)))
        assertEquals(RangeLimits(), RangeLimitsJson.decode("not json"))
        assertEquals(RangeLimits(), RangeLimitsJson.decode(""))
    }

    @Test fun nonPositiveOrNonFiniteDistancesAreIgnored() {
        val r = RangeLimitsJson.decode("""{"default_m":-5,"rules":[{"scope":"TAG","key":"x","on":true,"limit_m":0},{"scope":"BOGUS","key":"y","on":true}]}""")
        assertEquals(RangeLimits.DEFAULT_LIMIT_M, r.defaultLimitM, 0.0)
        assertEquals(1, r.rules.size)           // the bogus scope is dropped
        assertNull(r.rules[0].limitM)           // zero distance means "use the default"
    }

    @Test fun markerTagAndGroupsSurviveJsonAndKmlFolders() {
        val ms = listOf(Marker("a", "Shaft", 38.9, -120.8, null, null, "kml", "shaft"), Marker("b", "Gate", 38.91, -120.81, null, null, "manual"))
        assertEquals(ms, MarkerJson.decode(MarkerJson.encode(ms)))
        val kml = """<kml><Document><Folder><name>Portals</name><Placemark><name>P1</name><Point><coordinates>-120.8,38.9,0</coordinates></Point></Placemark></Folder>
            <Placemark><name>Loose</name><Point><coordinates>-120.7,38.8,0</coordinates></Point></Placemark></Document></kml>"""
        val pins = KmlPins.parse(kml)
        assertEquals(listOf("Portals", null), pins.map { it.tag })
    }
}
