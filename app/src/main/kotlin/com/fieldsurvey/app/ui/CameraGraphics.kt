package com.fieldsurvey.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.fieldsurvey.app.settings.ReticleStyle
import com.fieldsurvey.core.Angles
import com.fieldsurvey.core.HudRole
import com.fieldsurvey.core.ScreenMapping
import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/** Colours shared by the camera HUD. */
object HudColors {
    /** Night mode: everything in dim reds to keep dark adaptation. Compose state, so a screen that reads a colour redraws when it changes. */
    var night: Boolean by androidx.compose.runtime.mutableStateOf(false)
    /** The user's colour choices (Settings > HUD colours). Empty = every built-in colour, exactly as before. Ignored at night. */
    @Volatile var custom: Map<HudRole, Int> = emptyMap()
    /**
     * The chosen look's screen colour, set by the theme. Panels on the camera and the map are drawn from it, so the camera, the map and
     * the settings screens share one scheme (and night mode reaches all of them through the same few colours).
     */
    var lookBase: Color by androidx.compose.runtime.mutableStateOf(Color(0xFF101510))
    private fun day(role: HudRole, builtIn: Color) = custom[role]?.let { Color(it) } ?: builtIn
    private val R1 = Color(0xFFFF4040); private val R2 = Color(0xFFB02020)
    val Text get() = if (night) R1 else day(HudRole.TEXT, Color(0xFFF2F5F2))
    val Accent get() = if (night) R1 else day(HudRole.ACCENT, Color(0xFFFFD54F))        // reticle / bearing marker (amber, readable on sky and terrain)
    val Warn get() = if (night) Color(0xFFFF7050) else day(HudRole.WARN, Color(0xFFFFA040))
    val Good get() = if (night) R2 else day(HudRole.GOOD, Color(0xFF8BE0A0))
    val Horizon get() = if (night) R2 else day(HudRole.HORIZON, Color(0xCC6EE7FF))
    val Pin get() = if (night) R1 else day(HudRole.PIN, Color(0xFFFF6EC7))
    /** Buttons, icons and labels in the camera control area (white by day, dim red at night). */
    val Control get() = if (night) R1 else Color(0xFFF2F5F2)
    // Map, PRO, Repeat and Tracks panels: their own colours by day, dim reds at night (they used to stay white, blue and yellow)
    val OnPanel get() = if (night) R1 else Color.White
    val Muted get() = if (night) R2 else Color(0xFFB0BEC5)
    val Hint get() = if (night) R2 else Color(0xFF90A4AE)
    val Info get() = if (night) R1 else Color(0xFF80D8FF)
    val Highlight get() = if (night) R1 else Color(0xFFFFEA00)
    val Caution get() = if (night) Color(0xFFFF7050) else Color(0xFFFFB74D)
    val MapActive get() = if (night) Color(0xFF6A1010) else Color(0xFF00B0FF)
    val OnMapActive get() = if (night) R1 else Color.Black
    /** Card and placeholder fills on the settings-style screens. */
    val Card get() = if (night) Color(0xFF1C0606) else Color(0x14FFFFFF)
    val Placeholder get() = if (night) Color(0xFF1C0606) else Color(0xFF303030)
    val Panel = Color(0x8C000000)
    val PanelStrong get() = if (night) Color(0xCC140404) else lookBase.copy(alpha = 0.8f)
    val Shadow = Color(0xAA000000)
    /** Photos shown at night (gallery button, gallery, photo screen, map popup): brightness kept, drawn in red only. Null by day. */
    val PhotoFilter: ColorFilter? get() = if (night) NIGHT_PHOTO else null
    private val NIGHT_PHOTO = ColorFilter.colorMatrix(ColorMatrix(floatArrayOf(
        0.299f, 0.587f, 0.114f, 0f, 0f,
        0f, 0f, 0f, 0f, 0f,
        0f, 0f, 0f, 0f, 0f,
        0f, 0f, 0f, 1f, 0f)))
}

/** A marker drawn in the preview: image position (u right, v up; -1..1 is on screen). */
data class ArPin(val label: String, val u: Double, val v: Double, val noHeight: Boolean, val active: Boolean)

/** What a projected line is: the terrain skyline or today's Sun path. Both CALCULATED. */
enum class ArLineKind { SKYLINE, SUN_PATH }
/** A line already projected to (u, v); null where a point is behind the camera. */
data class ArLine(val kind: ArLineKind, val points: List<Pair<Double, Double>?>)
/** A small labelled dot on one of those lines (a peak on the skyline, an hour on the Sun path). */
data class ArMark(val text: String, val u: Double, val v: Double, val kind: ArLineKind)

/**
 * Where the camera image sits inside the preview view (PreviewView FIT_CENTER, never cropped).
 * [imageAspect] = upright width / height of the camera frame as displayed.
 */
fun contentRect(viewW: Float, viewH: Float, imageAspect: Float): Rect {
    val viewAspect = viewW / viewH
    return if (viewAspect > imageAspect) {
        val w = viewH * imageAspect; Rect((viewW - w) / 2f, 0f, (viewW + w) / 2f, viewH)
    } else {
        val h = viewW / imageAspect; Rect(0f, (viewH - h) / 2f, viewW, (viewH + h) / 2f)
    }
}

private fun DrawScope.text(s: String, x: Float, y: Float, sizePx: Float, color: Color, center: Boolean = true, bold: Boolean = false) {
    val p = android.graphics.Paint().apply {
        isAntiAlias = true; textSize = sizePx; this.color = android.graphics.Color.argb((color.alpha * 255).toInt(), (color.red * 255).toInt(), (color.green * 255).toInt(), (color.blue * 255).toInt())
        textAlign = if (center) android.graphics.Paint.Align.CENTER else android.graphics.Paint.Align.LEFT
        typeface = android.graphics.Typeface.create(android.graphics.Typeface.MONOSPACE, if (bold) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
        setShadowLayer(sizePx * 0.18f, 0f, 0f, android.graphics.Color.BLACK)
    }
    drawContext.canvas.nativeCanvas.drawText(s, x, y, p)
}

/**
 * Theodolite-style compass tape: ticks every 5°, numbers every 30°, cardinal letters every 45°, a fixed centre marker and a boxed
 * numeric readout. [bearing] null = no heading (shows "---").
 */
@Composable
fun HeadingTape(bearing: Double?, suffix: String, warn: Boolean, modifier: Modifier = Modifier, height: Dp = 46.dp, marks: List<Triple<String, Double, Boolean>> = emptyList()) {
    Canvas(modifier.fillMaxWidth().height(height)) {
        val w = size.width; val h = size.height
        drawRect(HudColors.Panel)
        val col = if (warn) HudColors.Warn else HudColors.Text
        val spanDeg = 90.0
        val pxPerDeg = (w / spanDeg).toFloat()
        val cx = w / 2f
        if (bearing != null) {
            val start = floor((bearing - spanDeg / 2) / 5.0).toInt() * 5
            var d = start
            while (d <= bearing + spanDeg / 2 + 5) {
                val x = cx + ((d - bearing) * pxPerDeg).toFloat()
                val norm = Math.floorMod(d, 360)
                val major = norm % 45 == 0; val mid = norm % 15 == 0
                val tick = when { major -> h * 0.42f; mid -> h * 0.3f; else -> h * 0.18f }
                drawLine(col.copy(alpha = 0.9f), Offset(x, h), Offset(x, h - tick), strokeWidth = if (major) 1.2.dp.toPx() else 0.8.dp.toPx())
                if (major) {
                    val label = when (norm) { 0 -> "N"; 45 -> "NE"; 90 -> "E"; 135 -> "SE"; 180 -> "S"; 225 -> "SW"; 270 -> "W"; else -> "NW" }
                    text(label, x, h * 0.42f, h * 0.34f, if (norm == 0) HudColors.Accent else col, bold = true)
                } else if (norm % 30 == 0) {
                    text(norm.toString(), x, h * 0.40f, h * 0.27f, col.copy(alpha = 0.85f))
                }
                d += 5
            }
        }
        // markers (true bearings): small diamonds with a short label
        if (bearing != null) for ((name, b, active) in marks) {
            var d = (b - bearing) % 360.0; if (d > 180) d -= 360; if (d < -180) d += 360
            if (kotlin.math.abs(d) > spanDeg / 2) continue
            val x = cx + (d * pxPerDeg).toFloat()
            val c = if (active) HudColors.Accent else HudColors.Pin
            val dia = Path().apply { moveTo(x, h * 0.55f); lineTo(x + 3.dp.toPx(), h * 0.68f); lineTo(x, h * 0.81f); lineTo(x - 3.dp.toPx(), h * 0.68f); close() }
            drawPath(dia, c)
            text(name.take(8), x, h * 0.98f, h * 0.2f, c)
        }
        // centre marker
        val tri = Path().apply { moveTo(cx - h * 0.16f, h); lineTo(cx + h * 0.16f, h); lineTo(cx, h * 0.72f); close() }
        drawPath(tri, HudColors.Accent)
        drawLine(HudColors.Accent, Offset(cx, 0f), Offset(cx, h * 0.12f), strokeWidth = 1.2.dp.toPx())
    }
}

/** Numeric bearing box shown in the middle of the tape. */
fun bearingReadout(bearing: Double?, suffix: String): String =
    if (bearing == null) "---°" else String.format(Locale.ROOT, "%05.1f° %s", Angles.normalize360(bearing), suffix).trim()

/**
 * Live overlay drawn over the preview: thirds grid, artificial horizon with a pitch ladder, reticle and focus marker.
 * [pxPerDeg] converts angles to screen pixels for the displayed camera frame (null hides angle-scaled graphics).
 * [elevation]/[roll] must be relative to the DISPLAY orientation so the horizon lines up with what is on screen.
 */
@Composable
internal fun PreviewGraphics(
    imageAspect: Float,
    /** Field of view of the frame as displayed: (horizontal, vertical) on screen. */
    screenFov: Pair<Double, Double>?,
    elevation: Double?, roll: Double?,
    showGrid: Boolean, showHorizon: Boolean, reticle: ReticleStyle, look: SurveyLook = SurveyLook.Classic,
    /** Pitch ladder reaches ±[ladderRangeDeg] (marks every 5°, labels every 10°). */
    ladderRangeDeg: Int = 20,
    focusPoint: Offset?, focusLocked: Boolean,
    pins: List<ArPin> = emptyList(),
    /** The guided marker's search circle on the ground, projected to (u, v); null where a point has no direction or is behind. */
    ring: List<Pair<Double, Double>?> = emptyList(),
    night: Boolean = false,
    /** Skyline and Sun path, projected; drawn under the pins. */
    lines: List<ArLine> = emptyList(),
    marks: List<ArMark> = emptyList(),
) {
    Canvas(Modifier.fillMaxSize()) {
        val r = contentRect(size.width, size.height, imageAspect)
        val cx = r.center.x; val cy = r.center.y
        // line widths and marks in dp, labels in sp: the same size on every phone, and labels follow the phone's font size
        val thin = 0.75.dp.toPx(); val line = 1.dp.toPx(); val bold = 1.5.dp.toPx()
        val hF = screenFov?.first; val vF = screenFov?.second
        fun px(uv: Pair<Double, Double>) = Offset(cx + (uv.first * r.width / 2).toFloat(), cy - (uv.second * r.height / 2).toFloat())

        if (showGrid) {
            val g = Color(0x66FFFFFF)
            for (i in 1..2) {
                val x = r.left + r.width * i / 3f; val y = r.top + r.height * i / 3f
                drawLine(g, Offset(x, r.top), Offset(x, r.bottom), thin)
                drawLine(g, Offset(r.left, y), Offset(r.right, y), thin)
            }
        }

        if (showHorizon && elevation != null && roll != null && hF != null && vF != null) {
            val level = abs(roll) < 0.5 && abs(elevation) < 0.5
            val hc = if (level) HudColors.Good else HudColors.Horizon
            // true horizon from the exact projection (same maths as the AR pins), drawn as a polyline with a gap at the centre
            val pts = ScreenMapping.horizon(elevation, roll, hF, vF).map { px(it) }
            val gap = r.width * 0.08f
            for (k in 0 until pts.size - 1) {
                val a = pts[k]; val b = pts[k + 1]
                if (abs(a.x - cx) < gap && abs(b.x - cx) < gap) continue
                drawLine(hc, a, b, bold)
            }
            // pitch ladder every 5° (short ticks), labelled every 10°: each mark where a pin at that elevation would be
            val labelPx = min(r.width, r.height) * 0.032f
            var a = -ladderRangeDeg
            while (a <= ladderRangeDeg) {
                if (a != 0) {
                    val m = ScreenMapping.pitchMark(0.0, elevation, roll, hF, vF, a.toDouble())
                    if (m != null && abs(m.second) < 0.84) {
                        val o = px(m)
                        val len = if (a % 10 == 0) r.width * 0.06f else r.width * 0.03f
                        rotate(-roll.toFloat(), pivot = o) {
                            drawLine(hc.copy(alpha = 0.6f), Offset(o.x - len, o.y), Offset(o.x + len, o.y), thin)
                            if (a % 10 == 0) text(String.format(Locale.ROOT, "%+d", a), o.x + len + labelPx * 0.4f, o.y + labelPx * 0.35f, labelPx, hc.copy(alpha = 0.85f), center = false)
                        }
                    }
                }
                a += 5
            }
        }

        // Near vertical (beyond about ±80°) roll, and with it the horizon direction, is undefined, so the ladder cannot be drawn.
        // Show a plain elevation gauge instead of nothing, labelled so it is clear why the horizon is gone.
        if (showHorizon && elevation != null && roll == null) {
            val gx = r.left + r.width * 0.08f
            val top = r.center.y - r.height * 0.28f; val bot = r.center.y + r.height * 0.28f
            val lp = min(r.width, r.height) * 0.032f
            fun gy(a: Double) = bot - ((a.coerceIn(-90.0, 90.0) + 90.0) / 180.0 * (bot - top)).toFloat()
            drawLine(Color.White.copy(alpha = 0.5f), Offset(gx, top), Offset(gx, bot), line)
            for (a in -90..90 step 30) {
                drawLine(Color.White.copy(alpha = 0.7f), Offset(gx - 3.dp.toPx(), gy(a.toDouble())), Offset(gx + 3.dp.toPx(), gy(a.toDouble())), thin)
                text(String.format(Locale.ROOT, "%+d", a), gx + 6.dp.toPx(), gy(a.toDouble()) + lp * 0.35f, lp, Color.White.copy(alpha = 0.8f), center = false)
            }
            drawCircle(HudColors.Warn, 3.dp.toPx(), Offset(gx, gy(elevation)))
            text(String.format(Locale.ROOT, "%+.1f°", elevation), gx + 6.dp.toPx(), gy(elevation) - lp * 0.8f, lp * 1.2f, HudColors.Warn, center = false, bold = true)
            text("near vertical: roll n/a", gx - 3.dp.toPx(), bot + lp * 1.6f, lp * 0.9f, HudColors.Warn, center = false)
        }

        val rc = HudColors.Accent
        when (reticle) {
            ReticleStyle.SIMPLE -> {
                val s = min(r.width, r.height) * 0.045f; val gap = s * 0.3f
                listOf(Offset(1f, 0f), Offset(-1f, 0f), Offset(0f, 1f), Offset(0f, -1f)).forEach { d ->
                    drawLine(Color.Black.copy(alpha = 0.6f), Offset(cx + d.x * gap, cy + d.y * gap), Offset(cx + d.x * s, cy + d.y * s), 2.dp.toPx())
                    drawLine(rc, Offset(cx + d.x * gap, cy + d.y * gap), Offset(cx + d.x * s, cy + d.y * s), bold)
                }
                drawCircle(rc, bold, Offset(cx, cy))
            }
            ReticleStyle.WIRE -> {
                val gap = 4.dp.toPx()
                drawLine(rc.copy(alpha = 0.8f), Offset(r.left, cy), Offset(cx - gap, cy), 1.5f)
                drawLine(rc.copy(alpha = 0.8f), Offset(cx + gap, cy), Offset(r.right, cy), 1.5f)
                drawLine(rc.copy(alpha = 0.8f), Offset(cx, r.top), Offset(cx, cy - gap), 1.5f)
                drawLine(rc.copy(alpha = 0.8f), Offset(cx, cy + gap), Offset(cx, r.bottom), 1.5f)
            }
            ReticleStyle.RINGS -> {
                drawLine(rc, Offset(cx - 6.dp.toPx(), cy), Offset(cx + 6.dp.toPx(), cy), line)
                drawLine(rc, Offset(cx, cy - 6.dp.toPx()), Offset(cx, cy + 6.dp.toPx()), line)
                if (vF != null) {
                    for (deg in listOf(1, 2, 5, 10)) {
                        // exact pinhole radius: tan(θ) / tan(vFov/2) of the half-height
                        val rad = (kotlin.math.tan(Math.toRadians(deg.toDouble())) / kotlin.math.tan(Math.toRadians(vF / 2)) * r.height / 2).toFloat()
                        if (rad > 5.dp.toPx() && rad < min(r.width, r.height) / 2f) {
                            drawCircle(rc.copy(alpha = 0.75f), rad, Offset(cx, cy), style = Stroke(thin))
                            text("${deg}°", cx + rad * 0.72f + 2.dp.toPx(), cy - rad * 0.72f - 2.dp.toPx(), 12.sp.toPx(), rc, center = false)
                        }
                    }
                }
            }
            ReticleStyle.NONE -> Unit
        }
        // Display styling around the same centre point. Decoration only: the ticks and brackets carry no angular units.
        if (reticle != ReticleStyle.NONE && look != SurveyLook.Classic) {
            val s0 = min(r.width, r.height) * 0.045f
            val deco = rc.copy(alpha = 0.9f)
            if (look == SurveyLook.Engineering) {
                val tick = 3.dp.toPx(); val step = s0 * 0.5f
                for (k in 1..5) {
                    val d = k * step
                    drawLine(deco, Offset(cx + d, cy - tick), Offset(cx + d, cy + tick), 1.dp.toPx()); drawLine(deco, Offset(cx - d, cy - tick), Offset(cx - d, cy + tick), 1.dp.toPx())
                    drawLine(deco, Offset(cx - tick, cy + d), Offset(cx + tick, cy + d), 1.dp.toPx()); drawLine(deco, Offset(cx - tick, cy - d), Offset(cx + tick, cy - d), 1.dp.toPx())
                }
                val b = s0 * 2.9f; val l = s0 * 0.7f; val sw = 2.dp.toPx()
                for (sx in listOf(-1f, 1f)) for (sy in listOf(-1f, 1f)) {
                    drawLine(deco, Offset(cx + sx * b, cy + sy * b), Offset(cx + sx * (b - l), cy + sy * b), sw)
                    drawLine(deco, Offset(cx + sx * b, cy + sy * b), Offset(cx + sx * b, cy + sy * (b - l)), sw)
                }
            } else {
                drawCircle(deco, s0 * 0.8f, Offset(cx, cy), style = Stroke(1.5.dp.toPx()))
                for (a in 0 until 4) {
                    val ang = Math.toRadians(a * 90.0)
                    val dx = kotlin.math.sin(ang).toFloat(); val dy = -kotlin.math.cos(ang).toFloat()
                    drawLine(deco, Offset(cx + dx * s0 * 0.8f, cy + dy * s0 * 0.8f), Offset(cx + dx * s0 * 1.05f, cy + dy * s0 * 1.05f), 1.5.dp.toPx())
                }
            }
        }

        // skyline (solid) and Sun path (dashed), with their labelled dots
        for (l in lines) {
            val col = if (l.kind == ArLineKind.SKYLINE) HudColors.Info else HudColors.Accent
            val dash = if (l.kind == ArLineKind.SUN_PATH) androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx())) else null
            for (i in 0 until l.points.size - 1) {
                val a = l.points[i] ?: continue; val b = l.points[i + 1] ?: continue
                if (kotlin.math.abs(a.first) > 3 || kotlin.math.abs(a.second) > 3 || kotlin.math.abs(b.first) > 3 || kotlin.math.abs(b.second) > 3) continue
                drawLine(Color(0x77000000), px(a), px(b), bold * 2.4f)
                drawLine(col, px(a), px(b), bold, pathEffect = dash)
            }
        }
        for (m in marks) {
            if (kotlin.math.abs(m.u) > 1.02 || kotlin.math.abs(m.v) > 1.02) continue
            val o = px(m.u to m.v)
            val col = if (m.kind == ArLineKind.SKYLINE) HudColors.Info else HudColors.Accent
            drawCircle(Color(0x99000000), 4.dp.toPx(), o); drawCircle(col, 2.5.dp.toPx(), o)
            text(m.text, o.x, o.y - 7.dp.toPx(), 12.sp.toPx(), col)
        }

        // search circle: segments between neighbouring points that are both in front and not far off screen
        for (i in 0 until ring.size - 1) {
            val a = ring[i] ?: continue; val b = ring[i + 1] ?: continue
            if (kotlin.math.abs(a.first) > 3 || kotlin.math.abs(a.second) > 3 || kotlin.math.abs(b.first) > 3 || kotlin.math.abs(b.second) > 3) continue
            drawLine(Color(0x99000000), px(a), px(b), bold * 3)
            drawLine(HudColors.Accent, px(a), px(b), bold * 1.6f)
        }

        for (p in pins) {
            if (kotlin.math.abs(p.u) > 1.02 || kotlin.math.abs(p.v) > 1.02) continue
            val x = cx + (p.u * r.width / 2).toFloat(); val y = cy - (p.v * r.height / 2).toFloat()
            val c = if (p.active) HudColors.Accent else HudColors.Pin
            val pw = 5.dp.toPx(); val ph = 11.dp.toPx(); val labelSize = 13.sp.toPx()
            val pin = Path().apply { moveTo(x, y); lineTo(x - pw, y - ph); lineTo(x + pw, y - ph); close() }
            drawPath(pin, c); drawCircle(c, pw, Offset(x, y - ph - 1.5.dp.toPx()))
            text(p.label + if (p.noHeight) " (no height)" else "", x, y - ph - pw * 2 - 4.dp.toPx(), labelSize, c, bold = p.active)
        }

        if (night) drawRect(Color(0xFFFF1A1A), blendMode = androidx.compose.ui.graphics.BlendMode.Multiply)

        focusPoint?.let { p ->
            val s = 18.dp.toPx()
            val c = if (focusLocked) HudColors.Warn else HudColors.Control      // drawn after the night filter, so it takes the night colour itself
            drawRect(c, Offset(p.x - s, p.y - s), Size(2 * s, 2 * s), style = Stroke(bold))
            if (focusLocked) text("AE/AF LOCK", p.x, p.y - s - 5.dp.toPx(), 12.sp.toPx(), c, bold = true)
        }
    }
}

// ---- tiny drawn icons (avoid a large icon dependency) ------------------------------------------------------------------
@Composable
fun GearIcon(color: Color, size: Dp = 26.dp) {
    Canvas(Modifier.size(size)) {
        val c = center; val r = this.size.minDimension / 2f
        for (i in 0 until 8) rotate(i * 45f, c) { drawRect(color, Offset(c.x - r * 0.13f, c.y - r), Size(r * 0.26f, r * 0.4f)) }
        drawCircle(color, r * 0.72f, c)
        drawCircle(Color.Black, r * 0.32f, c)
    }
}

@Composable
fun GalleryIcon(color: Color, size: Dp = 26.dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width; val h = this.size.height
        drawRoundRect(color, Offset(0f, h * 0.12f), Size(w, h * 0.76f), androidx.compose.ui.geometry.CornerRadius(4f), style = Stroke(3f))
        val m = Path().apply { moveTo(w * 0.1f, h * 0.8f); lineTo(w * 0.4f, h * 0.42f); lineTo(w * 0.6f, h * 0.64f); lineTo(w * 0.72f, h * 0.5f); lineTo(w * 0.9f, h * 0.8f); close() }
        drawPath(m, color)
        drawCircle(color, w * 0.07f, Offset(w * 0.75f, h * 0.3f))
    }
}
