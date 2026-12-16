package com.fieldsurvey.app

import android.Manifest
import android.app.Application
import android.app.UiAutomation
import android.content.Intent
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import com.fieldsurvey.app.map.LocalTileServer
import com.fieldsurvey.app.ui.MainActivity
import com.fieldsurvey.app.ui.UiTestHooks
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The street map at a normal street zoom: online, then a saved area with the phone "offline" (online requests fail and the
 * online cache is emptied, so only the saved area can answer). Screenshots go to /data/local/tmp for the CI log.
 * Needs the emulator to have internet for the online part.
 */
@RunWith(AndroidJUnit4::class)
class OfflineStreetMapTest {
    @get:Rule(order = 0) val perms: GrantPermissionRule = GrantPermissionRule.grant(Manifest.permission.ACCESS_FINE_LOCATION)
    @get:Rule(order = 1) val compose = createEmptyComposeRule()
    init { UiTestHooks.calmPoseLoop = true }

    private val container: AppContainer get() = (ApplicationProvider.getApplicationContext<Application>() as FieldSurveyApp).container
    private val ua: UiAutomation get() = InstrumentationRegistry.getInstrumentation().uiAutomation

    private fun shot(name: String) {
        ua.executeShellCommand("screencap -p /data/local/tmp/fsc_$name.png").use { pfd -> android.os.ParcelFileDescriptor.AutoCloseInputStream(pfd).use { it.readBytes() } }
    }

    private fun openMap(body: () -> Unit) {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        container.settings.update { it.copy(guideSeen = true) }
        ActivityScenario.launch<MainActivity>(Intent(ctx, MainActivity::class.java).putExtra("screen", "MAP")).use {
            compose.waitUntil(30_000) { compose.onAllNodes(hasTestTag("map_ready")).fetchSemanticsNodes().isNotEmpty() }
            body()
        }
    }

    /** Logs what the map has for the street map's names: the layers, their features in the tiles, and what was drawn. */
    private fun describeLabels() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val m = UiTestHooks.map ?: run { android.util.Log.i("FscStreetTest", "no map"); return@runOnMainSync }
            val st = m.style ?: run { android.util.Log.i("FscStreetTest", "no style"); return@runOnMainSync }
            val ids = st.layers.map { it.id }
            android.util.Log.i("FscStreetTest", "layers ${ids.size}, osm symbol layers: " + st.layers.filterIsInstance<org.maplibre.android.style.layers.SymbolLayer>().joinToString { it.id + "(" + it.visibility.value + ", font " + runCatching { it.textFont.expression?.toString() ?: it.textFont.value?.joinToString() }.getOrElse { "?" } + ")" })
            val src = st.getSource(com.fieldsurvey.app.map.OsmStyle.SOURCE) as? org.maplibre.android.style.sources.VectorSource
            for (sl in listOf("place", "transportation_name", "transportation", "building")) android.util.Log.i("FscStreetTest", "tile features in $sl: " + runCatching { src?.querySourceFeatures(arrayOf(sl), null)?.size ?: -1 }.getOrElse { "error " + it.message })
            val w = m.width; val h = m.height
            val rect = android.graphics.RectF(0f, 0f, w, h)
            for (l in listOf("osm-place", "osm-road-name", "osm-building", "osm-road-minor")) android.util.Log.i("FscStreetTest", "drawn in $l: " + runCatching { m.queryRenderedFeatures(rect, l).size }.getOrElse { "error " + it.message })
            android.util.Log.i("FscStreetTest", "zoom " + m.cameraPosition.zoom)
        }
    }

    /** A small protobuf walk of a glyph file: how many glyphs, and the letter A's size and bitmap length (MapLibre expects (w+6)*(h+6)). */
    private fun describeGlyphs(b: ByteArray): String {
        var i = 0
        fun varint(): Long { var r = 0L; var sh = 0; while (true) { val c = b[i++].toInt() and 0xFF; r = r or ((c and 0x7F).toLong() shl sh); if (c < 0x80) return r; sh += 7 } }
        val head = b.take(4).joinToString(" ") { "%02x".format(it) }
        return runCatching {
            var count = 0; var withBitmap = 0; var a = ""; var name = ""
            val end0 = b.size
            while (i < end0) {
                val key = varint(); val wt = (key and 7).toInt(); val f = (key shr 3).toInt()
                if (wt != 2) error("top field $f type $wt")
                val len = varint().toInt(); val stackEnd = i + len
                if (f != 1) { i = stackEnd; continue }
                while (i < stackEnd) {
                    val k = varint(); val t = (k and 7).toInt(); val ff = (k shr 3).toInt()
                    when {
                        t == 2 && ff == 1 -> { val l = varint().toInt(); name = String(b, i, l); i += l }
                        t == 2 && ff == 3 -> {
                            val l = varint().toInt(); val gEnd = i + l; var id = -1L; var bm = 0; var w = -1L; var h = -1L
                            while (i < gEnd) {
                                val gk = varint(); val gt = (gk and 7).toInt(); val gf = (gk shr 3).toInt()
                                when (gt) { 0 -> { val v = varint(); when (gf) { 1 -> id = v; 3 -> w = v; 4 -> h = v } }; 2 -> { val bl = varint().toInt(); if (gf == 2) bm = bl; i += bl }; else -> error("glyph field $gf type $gt") }
                            }
                            count++; if (bm > 0) withBitmap++
                            if (id == 65L) a = "A ${w}x$h bitmap $bm (expected ${(w + 6) * (h + 6)})"
                        }
                        t == 2 -> { val l = varint().toInt(); i += l }
                        t == 0 -> varint()
                        else -> error("stack field $ff type $t")
                    }
                }
            }
            "starts $head, font '$name', $count glyphs, $withBitmap with bitmaps, $a"
        }.getOrElse { "starts $head, could not read: ${it.message}" }
    }

    @After fun restore() {
        LocalTileServer.testOffline = false; UiTestHooks.mapStart = null
        container.settings.update { it.copy(nightMode = false) }
        container.mapLayers.quick("streets")
    }

    @Test fun streetMapShowsLocalRoadsOnlineAndFromASavedAreaOffline() {
        ua.setRotation(UiAutomation.ROTATION_FREEZE_0)
        container.settings.update { it.copy(nightMode = false) }
        container.mapLayers.quick("streets")
        UiTestHooks.mapStart = Triple(38.9066, -120.8386, 15.0)        // Georgetown, California: a small town with streets, dirt roads and trails

        openMap {
            Thread.sleep(10_000); shot("street_map_online")
            describeLabels()
            // control: a big red label from a plain point at the centre, to tell "this emulator draws no map text" from "the street names are wrong"
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                val m = UiTestHooks.map ?: return@runOnMainSync; val st = m.style ?: return@runOnMainSync
                val c = m.cameraPosition.target ?: return@runOnMainSync
                st.addSource(org.maplibre.android.style.sources.GeoJsonSource("fsc-test-label", """{"type":"Point","coordinates":[${c.longitude},${c.latitude}]}"""))
                st.addLayer(org.maplibre.android.style.layers.SymbolLayer("fsc-test-label", "fsc-test-label").withProperties(
                    org.maplibre.android.style.layers.PropertyFactory.textField("LABEL TEST"),
                    org.maplibre.android.style.layers.PropertyFactory.textFont(arrayOf(com.fieldsurvey.app.map.OsmStyle.FONT)),
                    org.maplibre.android.style.layers.PropertyFactory.textSize(32f),
                    org.maplibre.android.style.layers.PropertyFactory.textColor("#FF0000"),
                    org.maplibre.android.style.layers.PropertyFactory.textAllowOverlap(true)))
            }
            Thread.sleep(4_000); shot("street_map_label_control")
            container.mapLayers.quick("satellite"); compose.waitForIdle(); Thread.sleep(10_000); shot("street_map_satellite_online")
            container.mapLayers.quick("streets"); compose.waitForIdle(); Thread.sleep(3_000)
        }
        // did the map itself ask for label glyphs? (fetched glyphs are kept on the phone)
        android.util.Log.i("FscStreetTest", "glyphs kept after map view: " + (container.streetMap.savedFont(com.fieldsurvey.app.map.OsmStyle.FONT, "0-255")?.size ?: "none"))

        // save a small area around the town (a few hundred map pieces) and wait for it
        val sm = container.streetMap
        assertTrue("download did not start", container.tileServer.saveStreetArea("Georgetown test", 38.880, -120.880, 38.935, -120.800))
        val deadline = System.currentTimeMillis() + 240_000
        while (sm.download.value?.running == true && System.currentTimeMillis() < deadline) Thread.sleep(500)
        val msg = sm.download.value?.message ?: "(no message)"
        android.util.Log.i("FscStreetTest", "download: $msg")
        val glyphs = container.tileServer.font(com.fieldsurvey.app.map.OsmStyle.FONT, "0-255")
        android.util.Log.i("FscStreetTest", "glyphs 0-255: ${glyphs?.size ?: "missing"}")
        assertTrue("label glyphs could not be fetched or found", glyphs != null && glyphs.isNotEmpty())
        android.util.Log.i("FscStreetTest", "glyph file: " + describeGlyphs(glyphs!!))
        assertTrue("area not saved: $msg", msg.startsWith("Saved"))

        // now "offline": online requests fail and the online cache is emptied, so only the saved area can answer
        LocalTileServer.testOffline = true
        container.tileServer.client.cache?.evictAll()
        UiTestHooks.mapStart = Triple(38.9066, -120.8386, 15.5)
        openMap {
            Thread.sleep(10_000); shot("street_map_offline")
            assertFalse("street tiles missing offline", container.tileServer.streetsMissing.value)
            container.settings.update { it.copy(nightMode = true) }
            compose.waitForIdle(); Thread.sleep(8_000); shot("street_map_offline_night")
        }
        sm.areas.value.filter { it.name == "Georgetown test" }.forEach { sm.delete(it.id) }
    }
}
