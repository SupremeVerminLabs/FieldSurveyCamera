package com.fieldsurvey.app.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Slider
import androidx.compose.material3.minimumInteractiveComponentSize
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.semantics.Role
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
fun RepeatReferenceImage(
    bitmap: Bitmap, reference: CaptureRecord, imageAspect: Float, screenFov: Pair<Double, Double>?, turns: Int, opacity: Float,
    /** Points tapped on the reference, (u right, v up, -1..1), circled so the thing to find stands out. */
    points: List<Pair<Double, Double>> = emptyList(),
) {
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
                val ringR = 14.dp.toPx(); val stroke = 2.dp.toPx()
                for ((u, v) in points) {
                    val o = Offset(r.center.x + (u * w / 2).toFloat(), r.center.y - (v * h / 2).toFloat())
                    drawCircle(Color(0x99000000), ringR, o, style = Stroke(stroke * 2))
                    drawCircle(HudColors.Accent, ringR, o, style = Stroke(stroke))
                }
            }
        }
    }
}

/**
 * While repeating, the HUD text block is replaced by these directions (the same sensor-difference numbers as before, in plain words),
 * so the preview shows only what is needed to line the photo up. Values are the live sensors minus the reference's.
 */
fun repeatDirections(s: RepeatSection?, imageMissing: Boolean): List<Pair<String, Color>> = buildList {
    fun v(x: Double) = String.format(Locale.ROOT, "%.1f°", abs(x))
    fun col(x: Double) = if (abs(x) <= 0.5) HudColors.Good else HudColors.Text
    if (imageMissing) add("Reference image missing: matching by the numbers only" to HudColors.Warn)
    if (s == null) { add("Repeat: waiting for sensors" to HudColors.Warn); return@buildList }
    s.bearingDeltaDeg?.let { add((if (it > 0.5) "Turn left ${v(it)}" else if (it < -0.5) "Turn right ${v(it)}" else "Bearing ok") to col(it)) }
    s.elevationDeltaDeg?.let { add((if (it > 0.5) "Tilt down ${v(it)}" else if (it < -0.5) "Tilt up ${v(it)}" else "Tilt ok") to col(it)) }
    s.rollDeltaDeg?.let { add((if (it > 0.5) "Rotate ↺ ${v(it)}" else if (it < -0.5) "Rotate ↻ ${v(it)}" else "Roll ok") to col(it)) }
    if (s.bearingDeltaDeg == null && s.elevationDeltaDeg == null && s.rollDeltaDeg == null) add("No orientation for the reference or the phone: align by the image" to HudColors.Warn)
    val d = s.horizontalOffsetM
    if (d != null) {
        val back = s.offsetBearingDeg?.let { (it + 180.0) % 360.0 }
        add("GPS ${Math.round(d)} m from the spot" + (s.offsetUncertaintyM?.let { " (±${Math.round(it)})" } ?: "") +
            (if (back != null && d > (s.offsetUncertaintyM ?: 0.0)) ", walk toward ${Math.round(back)}°" else "") to HudColors.Text)
    } else add("GPS offset: no current fix" to HudColors.Warn)
}

/**
 * One small pill ("Repeat options", the size of the lens buttons) keeps the preview clear. Tapping it opens the settings
 * (opacity, hide reference, restore lens and zoom, guide to spot, exit); tapping it again closes them.
 */
@Composable
@OptIn(ExperimentalLayoutApi::class)
fun RepeatPanel(
    reference: CaptureRecord,
    opacity: Float, shown: Boolean, imageMissing: Boolean, onOpacity: (Float) -> Unit, onToggleShown: () -> Unit, onRestoreZoom: () -> Unit, onExit: () -> Unit,
    onGuideToSpot: (() -> Unit)? = null,
) {
    var open by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 3.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        // same look as the active lens button: yellow, centred
        Text(if (open) "Repeat options ▴" else "Repeat options ▾", color = Color.Black, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.minimumInteractiveComponentSize().clip(RoundedCornerShape(16.dp)).background(HudColors.Accent).clickable(role = Role.Button) { open = !open }.padding(horizontal = 14.dp, vertical = 8.dp))
        if (open) Column(Modifier.fillMaxWidth().padding(top = 4.dp).background(HudColors.PanelStrong, RoundedCornerShape(10.dp)).padding(8.dp)) {
            Text("REPEAT  ${reference.originalFilename}" + (reference.user.title?.let { "  “$it”" } ?: ""), color = HudColors.Accent,
                fontSize = 12.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, maxLines = 1)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Opacity ${(opacity * 100).roundToInt()}%", color = HudColors.OnPanel, fontSize = 12.sp, modifier = Modifier.width(96.dp))
                Slider(opacity, onOpacity, valueRange = 0.1f..0.9f, enabled = shown && !imageMissing, modifier = Modifier.weight(1f)
                    .semantics { contentDescription = "Reference opacity" })
            }
            FlowRow {
                SmallChip(if (shown) "Hide reference" else "Show reference", onToggleShown)
                SmallChip("Restore lens + zoom", onRestoreZoom)
                onGuideToSpot?.let { SmallChip("Guide to spot", it) }
                SmallChip("Exit repeat", onExit)
            }
            Text("Visual alignment only: sensor and GPS differences, not a surveyed station.", color = HudColors.Muted, fontSize = 12.sp)
        }
    }
}

@Composable
private fun SmallChip(text: String, onClick: () -> Unit) {
    Text(text, color = HudColors.OnPanel, fontSize = 12.sp, fontWeight = FontWeight.Medium,
        modifier = Modifier.minimumInteractiveComponentSize().padding(2.dp).clip(RoundedCornerShape(14.dp)).background(HudColors.Panel).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 10.dp, vertical = 6.dp))
}
