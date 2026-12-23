package com.fieldsurvey.app

import android.Manifest
import android.app.Application
import android.app.UiAutomation
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import com.fieldsurvey.app.settings.HudDensity
import com.fieldsurvey.app.ui.MainActivity
import com.fieldsurvey.core.CaptureJson
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.time.LocalDateTime

/**
 * Not an assertion test: screenshots of the three survey displays (Classic, Camping, Engineering) on the camera, the camera tools tray,
 * the gallery, the photo screen and the map, for visual review from CI. Sample photos are drawn gradients, not real captures.
 */
@RunWith(AndroidJUnit4::class)
class LooksScreenshotTest {
    @get:Rule(order = 0) val perms: GrantPermissionRule = GrantPermissionRule.grant(Manifest.permission.CAMERA, Manifest.permission.ACCESS_FINE_LOCATION)
    @get:Rule(order = 1) val compose = createEmptyComposeRule()
    init { com.fieldsurvey.app.ui.UiTestHooks.calmPoseLoop = true }

    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val ua: UiAutomation get() = InstrumentationRegistry.getInstrumentation().uiAutomation
    private val container: AppContainer get() = (ApplicationProvider.getApplicationContext<Application>() as FieldSurveyApp).container
    private val seeded = ArrayList<String>()
    private var firstId: String? = null

    @Before fun setUp() { ua.setRotation(UiAutomation.ROTATION_FREEZE_0) }

    @After fun tearDown() {
        seeded.forEach { container.storage.deleteCapture(it) }
        runBlocking { container.repository.refresh() }
        container.settings.update { it.copy(project = "", hudDensity = HudDensity.STANDARD, nightMode = false, viewfinderHidden = emptySet(), viewfinderClear = false) }
        ctx.getSharedPreferences("fsc_ui", 0).edit().clear().commit()
        ua.setRotation(UiAutomation.ROTATION_FREEZE_0)
    }

    private fun shot(name: String) {
        ua.executeShellCommand("screencap -p /data/local/tmp/fsc_$name.png").use { pfd ->
            android.os.ParcelFileDescriptor.AutoCloseInputStream(pfd).use { it.readBytes() }
        }
    }

    private fun configure(look: String, density: HudDensity = HudDensity.STANDARD, night: Boolean = false) {
        ctx.getSharedPreferences("fsc_ui", 0).edit().putString("look", look).putBoolean("tray_grid", false).putBoolean("display_open", false).commit()
        container.settings.update { it.copy(guideSeen = true, project = "Ridge 07", hudDensity = density, nightMode = night) }
    }

    private fun launch(screen: String?): ActivityScenario<MainActivity> =
        ActivityScenario.launch(Intent(ctx, MainActivity::class.java).apply { if (screen != null) putExtra("screen", screen) })

    private fun seedPhotos() {
        val names = listOf("Stone building", "Trail junction", "East overlook")
        val bearings = listOf(42.0, 312.0, 96.0)
        names.forEachIndexed { i, title ->
            val base = container.storage.reserveBase(LocalDateTime.of(2026, 12, 6, 10, 30, 15 + i))
            seeded += base
            val bmp = Bitmap.createBitmap(900, 675, Bitmap.Config.ARGB_8888)
            val cv = Canvas(bmp); val p = Paint()
            p.color = Color.rgb(70 + i * 25, 120, 160 - i * 30); cv.drawRect(0f, 0f, 900f, 360f, p)
            p.color = Color.rgb(120, 100 + i * 20, 60); cv.drawRect(0f, 360f, 900f, 675f, p)
            p.color = Color.rgb(150, 150, 140); cv.drawRect(300f, 240f, 600f, 470f, p)
            p.color = Color.rgb(110, 60, 40); cv.drawRect(420f, 320f, 480f, 470f, p)
            val out = ByteArrayOutputStream(); bmp.compress(Bitmap.CompressFormat.JPEG, 85, out)
            container.storage.writeJpegPart(base, out.toByteArray())
            val rec = TestData.record(title = title).let { r ->
                r.copy(originalFilename = "$base.jpg", captureId = "looks-$i-$base",
                    user = r.user.copy(project = "Ridge 07", photoNumber = 42 - i, notes = if (i == 0) "Return for a second view after the rain." else null),
                    location = r.location.copy(latitude = 38.9 + i * 0.002, longitude = -120.8 + i * 0.002),
                    orientation = r.orientation.copy(trueBearingCorrectedDeg = bearings[i], trueBearingRawDeg = bearings[i]))
            }
            if (i == 0) firstId = rec.captureId
            container.storage.finalizeCapture(base, CaptureJson.encode(rec))
        }
        runBlocking { container.repository.refresh() }
    }

    private fun cameraSet(look: String, density: HudDensity = HudDensity.STANDARD, night: Boolean = false, tag: String = look) {
        configure(look, density, night)
        launch(null).use {
            Thread.sleep(7000); shot("cam_${tag}_portrait")
            compose.onNodeWithText("More", ignoreCase = true).performClick(); Thread.sleep(1200); shot("cam_${tag}_more")
            compose.onNodeWithText("All tools", ignoreCase = true).performClick(); Thread.sleep(1200); shot("cam_${tag}_grid")
            compose.onNodeWithText("More", ignoreCase = true).performClick(); Thread.sleep(800)
            ua.setRotation(UiAutomation.ROTATION_FREEZE_90); Thread.sleep(5000); shot("cam_${tag}_landscape")
            ua.setRotation(UiAutomation.ROTATION_FREEZE_0); Thread.sleep(1500)
        }
    }

    @Test fun cameraClassic() = cameraSet("Classic")
    @Test fun cameraCamping() = cameraSet("Camping")
    @Test fun cameraEngineering() = cameraSet("Engineering")

    /** The decluttered viewfinder: one coordinate readout, folded readouts, the picker, some groups hidden, and Clear view. */
    /** The test clock drives Compose frames here: advance it so a tap is actually drawn before the screenshot is taken. */
    private fun settle(ms: Long) {
        runCatching { compose.mainClock.advanceTimeBy(ms) }
        Thread.sleep(ms)
    }

    @Test fun viewfinderDeclutter() {
        for (look in listOf("Classic", "Camping", "Engineering")) {
            configure(look)
            launch(null).use {
                settle(9000); shot("vf_${look}_after")
                if (look == "Classic") {
                    // the readouts only fold when they hold more than one line, so wait for the GPS fix first
                    val fix = runCatching { compose.waitUntil(20_000) { compose.onAllNodesWithText("Altitude", substring = true).fetchSemanticsNodes().isNotEmpty() } }.isSuccess
                    if (fix) {
                        compose.onNodeWithTag("hud_readouts").performClick(); settle(2000); shot("vf_Classic_folded")
                        compose.onNodeWithTag("hud_readouts").performClick(); Thread.sleep(800)
                    }
                }
                if (look == "Engineering") {
                    compose.onNodeWithTag("vf_clear").performClick(); settle(2500); shot("vf_clear_view")
                    ua.setRotation(UiAutomation.ROTATION_FREEZE_90); Thread.sleep(5000)
                    compose.onNodeWithTag("vf_clear").assertExists(); settle(2000); shot("vf_clear_view_landscape")
                    compose.onNodeWithTag("vf_clear").performClick(); settle(2500); shot("vf_landscape_info")
                    ua.setRotation(UiAutomation.ROTATION_FREEZE_0); Thread.sleep(5000)
                    compose.onNodeWithTag("vf_choose").performClick()
                    compose.onNodeWithTag("vf_part_TITLE").assertExists(); settle(2000); shot("vf_picker")
                    compose.onNodeWithTag("vf_part_TITLE").performClick(); settle(800)
                    compose.onNodeWithTag("vf_part_TOOLS").performClick(); settle(800)
                    // a tap outside the open menu only closes it
                    compose.onNodeWithTag("vf_clear").performClick(); settle(2500); shot("vf_some_hidden")
                }
            }
            container.settings.update { it.copy(viewfinderHidden = emptySet(), viewfinderClear = false) }
        }
    }

    @Test fun densityAndNight() {
        for ((look, d, night, tag) in listOf(
            Quad("Camping", HudDensity.MINIMAL, false, "camping_minimal"), Quad("Camping", HudDensity.DETAILED, false, "camping_detailed"),
            Quad("Engineering", HudDensity.DETAILED, false, "engineering_detailed"), Quad("Camping", HudDensity.STANDARD, true, "camping_night"),
            Quad("Engineering", HudDensity.STANDARD, true, "engineering_night"))) {
            configure(look, d, night)
            launch(null).use { Thread.sleep(6000); shot("cam_$tag") }
        }
    }
    private data class Quad(val a: String, val b: HudDensity, val c: Boolean, val d: String)

    @Test fun otherScreens() {
        seedPhotos()
        for (look in listOf("Classic", "Camping", "Engineering")) {
            configure(look)
            val l = look.lowercase()
            launch("GALLERY").use { Thread.sleep(3500); shot("gallery_$l") }
            container.openPhotoRequest.value = firstId
            launch("GALLERY").use { Thread.sleep(3500); shot("detail_$l") }
            container.openPhotoRequest.value = null
            launch("MAP").use { Thread.sleep(5000); shot("map_$l") }
            launch("SETTINGS").use { Thread.sleep(2500); shot("settings_$l") }
        }
    }
}
