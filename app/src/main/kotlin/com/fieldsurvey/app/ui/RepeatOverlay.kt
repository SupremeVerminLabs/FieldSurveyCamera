package com.fieldsurvey.app.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.fieldsurvey.core.CaptureRecord
import com.fieldsurvey.core.RepeatPhoto
import com.fieldsurvey.core.RepeatSection
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The repeated photo drawn translucently over the live preview ("ghost image"). It is placed by angle, not by pixels: with
 * both fields of view known it is scaled by the pinhole ratio, so it lines up at any zoom or crop (RepeatPhoto.overlaySize).
 * [turns] rotates the upright reference into the display when the phone is held differently from the screen (auto-rotate off).
 */
@Composable
fun RepeatReferenceImage(bitmap: Bitmap, reference: CaptureRecord, imageAspect: Float, screenFov: Pair<Double, Double>?, turns: Int, opacity: Float) {
    val img = remember(bitmap) { bitmap.asImageBitmap() }
    Canvas(Modifier.fillMaxSize()) {
        val r = contentRect(size.width, size.height, imageAspect)
        val odd = turns % 2 == 1
        // work in the world-upright frame of the preview, then rotate into the display
        val worldW = if (odd) r.height else r.width
        val worldH = if (odd) r.width else r.height
        val worldFov = screenFov?.let { if (odd) it.second to it.first else it }
        val (fw, fh) = RepeatPhoto.overlaySize(reference, worldFov, (worldW / worldH).toDouble())
        val w = (worldW * fw).toFloat(); val h = (worldH * fh).toFloat()
        if (w < 1f || h < 1f) return@Canvas
        clipRect(r.left, r.top, r.right, r.bottom) {
            rotate(turns * 90f, pivot = r.center) {
                drawImage(img, IntOffset.Zero, IntSize(img.width, img.height),
                    dstOffset = IntOffset((r.center.x - w / 2).roundToInt(), (r.center.y - h / 2).roundToInt()),
                    dstSize = IntSize(w.roundToInt(), h.roundToInt()), alpha = opacity.coerceIn(0f, 1f))
            }
        }
    }
}

/** Alignment readout + controls shown only while repeating a photo. Values are the live sensors minus the reference's. */
@Composable
fun RepeatPanel(
    reference: CaptureRecord, live: RepeatSection?, imageMissing: Boolean,
    opacity: Float, shown: Boolean, onOpacity: (Float) -> Unit, onToggleShown: () -> Unit, onRestoreZoom: () -> Unit, onExit: () -> Unit,
    onGuideToSpot: (() -> Unit)? = null,
) {
    // compact by default: just the alignment hints. The opacity slider and the buttons are behind "Options" so the camera stays clear.
    var options by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 3.dp).background(HudColors.PanelStrong, RoundedCornerShape(10.dp)).padding(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("REPEAT  ${reference.originalFilename}" + (reference.user.title?.let { "  “$it”" } ?: ""), color = HudColors.Accent,
                fontSize = 12.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, maxLines = 1, modifier = Modifier.weight(1f))
            SmallChip(if (options) "Options ▴" else "Options ▾") { options = !options }
            SmallChip("Exit", onExit)
        }
        if (imageMissing) Text("Reference image file is missing: matching by the numbers only", color = HudColors.Warn, fontSize = 12.sp)
        live?.let { s -> AlignmentLines(s) }
        if (options) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Opacity ${(opacity * 100).roundToInt()}%", color = Color.White, fontSize = 12.sp, modifier = Modifier.width(96.dp))
                Slider(opacity, onOpacity, valueRange = 0.1f..0.9f, enabled = shown && !imageMissing, modifier = Modifier.weight(1f)
                    .semantics { contentDescription = "Reference opacity" })
            }
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                SmallChip(if (shown) "Hide reference" else "Show reference", onToggleShown)
                SmallChip("Restore lens + zoom", onRestoreZoom)
                onGuideToSpot?.let { SmallChip("Guide to spot", it) }
            }
            Text("Visual alignment only: sensor and GPS differences, not a surveyed station.", color = Color.LightGray, fontSize = 10.sp)
        }
    }
}

@Composable
private fun AlignmentLines(s: RepeatSection) {
    fun f(v: Double) = String.format(Locale.ROOT, "%+.1f°", v)
    fun col(v: Double?) = if (v != null && abs(v) <= 0.5) HudColors.Good else Color.White
    val items = listOfNotNull(
        s.bearingDeltaDeg?.let { Triple("bearing ${f(it)}", if (it > 0.5) "turn left" else if (it < -0.5) "turn right" else "ok", col(it)) },
        s.elevationDeltaDeg?.let { Triple("elev ${f(it)}", if (it > 0.5) "tilt down" else if (it < -0.5) "tilt up" else "ok", col(it)) },
        s.rollDeltaDeg?.let { Triple("roll ${f(it)}", if (it > 0.5) "rotate ↺" else if (it < -0.5) "rotate ↻" else "ok", col(it)) },
    )
    if (items.isEmpty()) Text("No orientation for the reference or the phone: align by the image", color = HudColors.Warn, fontSize = 12.sp)
    Row(Modifier.horizontalScroll(rememberScrollState())) {
        items.forEach { (a, hint, c) -> Text("$a $hint   ", color = c, fontSize = 12.sp, fontFamily = FontFamily.Monospace) }
    }
    s.horizontalOffsetM?.let { d ->
        val back = s.offsetBearingDeg?.let { (it + 180.0) % 360.0 }
        Text("GPS ${Math.round(d)} m from the reference spot" + (s.offsetUncertaintyM?.let { " (±${Math.round(it)} m)" } ?: "") +
            (if (back != null && d > (s.offsetUncertaintyM ?: 0.0)) " — walk toward ${Math.round(back)}°" else ""),
            color = Color.White, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
    } ?: Text("GPS offset: no current fix for the reference or the phone (last-known positions are not compared)", color = HudColors.Warn, fontSize = 12.sp)
}

@Composable
private fun SmallChip(text: String, onClick: () -> Unit) {
    Text(text, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Medium,
        modifier = Modifier.padding(2.dp).clip(RoundedCornerShape(14.dp)).background(HudColors.Panel).clickable(onClick = onClick).padding(horizontal = 10.dp, vertical = 6.dp))
}
