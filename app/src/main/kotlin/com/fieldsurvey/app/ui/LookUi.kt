package com.fieldsurvey.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.fieldsurvey.app.R as FscRes
import com.fieldsurvey.app.settings.HudDensity
import com.fieldsurvey.core.StripReading
import java.util.Locale

/*
 * Visual identity for the Camping and Engineering displays. Everything here draws values it is handed; none of it measures,
 * smooths or changes a reading, and Classic never uses it (Classic keeps its own HUD).
 */

@Composable
private fun Tag(text: String, color: Color, size: Int = 10) {
    Text(text, color = color, fontFamily = FontFamily.Monospace, fontSize = size.sp, letterSpacing = 1.sp, fontWeight = FontWeight.Medium, maxLines = 1)
}

/** Title bar: badge, display name (tap to switch), project and the next photo number. Shown only for Camping and Engineering. */
@Composable
internal fun TitleBlock(project: String, nextPhoto: String?, compact: Boolean, modifier: Modifier = Modifier) {
    val look = LocalSurveyLook.current
    val change = LocalChangeLook.current
    if (look == SurveyLook.Classic) return
    var menu by remember { mutableStateOf(false) }
    val camping = look == SurveyLook.Camping
    val ink = if (HudColors.night) HudColors.Control else Color(0xFFF2F5F2)
    Row(modifier.fillMaxWidth().background(look.panel).padding(horizontal = 12.dp, vertical = if (compact) 4.dp else 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Icon(painterResource(if (camping) FscRes.drawable.fsc_badge_camping else FscRes.drawable.fsc_badge_engineering), null,
            Modifier.size(if (compact) 26.dp else 36.dp), tint = look.highlight)
        Column(Modifier.weight(1f)) {
            Box {
                Row(Modifier.clickable(role = Role.Button) { menu = true }.semantics { contentDescription = "Survey display: ${look.title}. Change" },
                    verticalAlignment = Alignment.CenterVertically) {
                    Tag(look.title.uppercase(), look.highlight)
                    Icon(painterResource(FscRes.drawable.fsc_down), null, Modifier.size(14.dp), tint = look.highlight)
                }
                DropdownMenu(menu, { menu = false }) {
                    SurveyLook.entries.forEach { o -> DropdownMenuItem({ Text(o.title) }, { change(o); menu = false }) }
                }
            }
            if (project.isNotBlank()) Text(if (camping) project else project.uppercase(), color = ink, fontFamily = look.headFace, fontWeight = FontWeight.Bold,
                fontSize = if (compact) 16.sp else 21.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, letterSpacing = if (camping) 0.sp else 0.5.sp)
        }
        if (nextPhoto != null) Column(horizontalAlignment = Alignment.End) {
            Tag("NEXT", look.muted)
            Text(nextPhoto, color = ink, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = if (compact) 16.sp else 20.sp, maxLines = 1)
        }
    }
}

/** Satellite chip: accuracy and fix age, in warning colour when the fix is old or last-known. */
@Composable
internal fun GpsChip(r: StripReading, modifier: Modifier = Modifier) {
    val look = LocalSurveyLook.current
    if (look == SurveyLook.Classic) return
    val col = if (r.stale) HudColors.Warn else if (look == SurveyLook.Engineering && !HudColors.night) Color(0xFFE6F4F8) else HudColors.Control
    Row(modifier.clip(RoundedCornerShape(look.corners.dp)).background(look.panel).padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Icon(painterResource(FscRes.drawable.fsc_satellite), null, Modifier.size(16.dp), tint = if (r.stale) HudColors.Warn else look.highlight)
        Text(r.gpsChip, color = col, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 12.sp, maxLines = 1)
    }
}

private fun cardinal(h: Double): String {
    val names = listOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")
    return names[(((h % 360 + 360) % 360 + 22.5) / 45.0).toInt() % 8]
}

private fun whole(h: Double) = String.format(Locale.ROOT, "%03d°", ((Math.round(h) % 360) + 360) % 360)

private fun angle(v: Double?) = v?.takeIf { it.isFinite() }?.let { String.format(Locale.ROOT, "%+.1f°", it) } ?: "—"

/**
 * Camping: compass card with one arrow. Engineering: azimuth, tilt and roll in three ruled columns.
 * An unreliable heading never shows an arrow or a number: it says "Check bearing". Unknown tilt or roll is a dash, never zero.
 */
@Composable
internal fun SurveyInstruments(heading: Double?, trueNorth: Boolean, caution: Boolean, tilt: Double?, roll: Double?,
                               density: HudDensity, status: String?, compact: Boolean, modifier: Modifier = Modifier) {
    val look = LocalSurveyLook.current
    if (look == SurveyLook.Classic) return
    val ink = look.highlight
    val reliable = heading != null && heading.isFinite() && !caution
    val text = if (HudColors.night) HudColors.Control else Color(0xFFF2F5F2)
    if (look == SurveyLook.Camping) {
        Row(modifier.clip(RoundedCornerShape(14.dp)).background(look.panel).padding(if (compact) 6.dp else 10.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 10.dp)) {
            val dial = if (compact) 34.dp else 58.dp
            Canvas(Modifier.size(dial)) {
                val r = size.minDimension * 0.48f
                drawCircle(ink, r, style = Stroke(1.2.dp.toPx()))
                repeat(24) { i ->
                    rotate(i * 15f) {
                        drawLine(ink, Offset(center.x, center.y - r), Offset(center.x, center.y - r * (if (i % 6 == 0) 0.74f else 0.9f)), 1.dp.toPx())
                    }
                }
                // north mark, fixed at the top of the dial
                val n = Path().apply { moveTo(center.x, center.y - r * 0.62f); lineTo(center.x - r * 0.1f, center.y - r * 0.78f); lineTo(center.x + r * 0.1f, center.y - r * 0.78f); close() }
                drawPath(n, ink)
                if (reliable) rotate(heading!!.toFloat()) {
                    val tip = Offset(center.x, center.y - r * 0.7f)
                    drawLine(ink, Offset(center.x, center.y + r * 0.5f), tip, 2.5.dp.toPx())
                    drawLine(ink, tip, tip + Offset(-r * 0.22f, r * 0.34f), 2.5.dp.toPx())
                    drawLine(ink, tip, tip + Offset(r * 0.22f, r * 0.34f), 2.5.dp.toPx())
                }
            }
            Column {
                Tag("BEARING", look.muted)
                if (reliable) {
                    Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(whole(heading!!), color = text, fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold, fontSize = if (compact) 18.sp else 30.sp)
                        Text(cardinal(heading), color = ink, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = if (compact) 12.sp else 16.sp)
                    }
                    Tag((if (trueNorth) "TRUE NORTH" else "MAGNETIC NORTH") + (status ?: ""), look.muted)
                } else {
                    Text("Check bearing", color = HudColors.Warn, fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold, fontSize = if (compact) 14.sp else 20.sp)
                }
                if (density == HudDensity.DETAILED && !compact) Tag("TILT ${angle(tilt)}  ROLL ${angle(roll)}", look.muted)
            }
        }
    } else {
        val cells = listOf(
            "AZIMUTH · " + (if (trueNorth) "T" else "M") + (status ?: "") to (if (reliable) whole(heading!!) else "CHECK"),
            "TILT" to angle(tilt), "ROLL" to angle(roll))
        Row(modifier.fillMaxWidth().background(look.panel).height(IntrinsicSize.Min).padding(vertical = if (compact) 2.dp else 6.dp)) {
            cells.forEachIndexed { i, (name, value) ->
                if (i > 0) Box(Modifier.width(1.dp).fillMaxHeight().background(look.muted.copy(alpha = 0.35f)))
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    Tag(name, look.muted)
                    Text(value, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = if (compact) 16.sp else 24.sp,
                        color = if (i == 0) (if (reliable) (if (HudColors.night) HudColors.Accent else Color(0xFFFFBD44)) else HudColors.Warn) else ink)
                }
            }
        }
    }
}

/** A few drifting contour lines, a decoration only: it carries no data and says nothing about the terrain. */
private fun Modifier.contourAccent(color: Color): Modifier = drawBehind {
    val w = size.width; val h = size.height
    for (i in 0 until 6) {
        val y = h * (0.22f + i * 0.13f)
        val p = Path().apply {
            moveTo(w * 0.55f, y + 8.dp.toPx())
            cubicTo(w * 0.68f, y - 10.dp.toPx(), w * 0.8f, y + 14.dp.toPx(), w, y - 4.dp.toPx())
        }
        drawPath(p, color, style = Stroke(1.dp.toPx()))
    }
}

/**
 * Camping: a cream paper strip with elevation and position, a faint contour accent behind. Engineering: an instrument panel with a
 * ruled top edge. Values come from [PositionStrip]; a stale fix is labelled, an unknown value is a dash.
 */
@Composable
internal fun PositionStripBar(r: StripReading, extra: String?, compact: Boolean, modifier: Modifier = Modifier) {
    val look = LocalSurveyLook.current
    if (look == SurveyLook.Classic) return
    val camping = look == SurveyLook.Camping
    val night = HudColors.night
    val paper = camping && !night
    val fg = when { night -> HudColors.Control; paper -> look.ink; else -> Color(0xFFF2F5F2) }
    val sub = when { night -> HudColors.Control; paper -> look.ink.copy(alpha = 0.75f); else -> look.muted }
    val bg = if (paper) look.paper else look.panel
    val stale = if (r.stale) " · STALE" else ""
    val heightLabel = (if (camping) "ELEVATION" else "HEIGHT") + (r.heightReference?.let { " · $it" } ?: "")
    val valueSize = if (compact) 20.sp else if (camping) 28.sp else 26.sp
    val lineSize = if (compact) 12.sp else 14.sp
    Column(modifier.fillMaxWidth().background(bg)) {
        if (!camping) Box(Modifier.fillMaxWidth().height(2.dp).background(if (night) HudColors.Control else look.accent))
        Row(Modifier.fillMaxWidth().then(if (paper) Modifier.contourAccent(look.ink.copy(alpha = 0.13f)) else Modifier)
            .height(IntrinsicSize.Min).padding(horizontal = 14.dp, vertical = if (compact) 4.dp else 10.dp),
            verticalAlignment = Alignment.CenterVertically) {
            val height: @Composable () -> Unit = {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (camping) Icon(painterResource(FscRes.drawable.fsc_terrain), null, Modifier.size(if (compact) 22.dp else 32.dp), tint = fg)
                    Column {
                        Tag(heightLabel + stale, sub)
                        Text(r.heightValue, color = fg, fontFamily = look.headFace, fontWeight = FontWeight.Bold, fontSize = valueSize, maxLines = 1)
                    }
                }
            }
            val position: @Composable () -> Unit = {
                Column {
                    Tag(if (camping) "CAMERA POSITION" + stale else r.coordinateLabel.let { "CAMERA POSITION · $it" } + stale, sub)
                    r.coordinateLines.forEach { Text(it, color = fg, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = lineSize, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    if (extra != null) Text(extra, color = sub, fontFamily = FontFamily.Monospace, fontSize = 11.sp, maxLines = 1)
                }
            }
            // Camping reads elevation first then position; Engineering leads with position then height.
            if (camping) { Box(Modifier.weight(1f)) { height() } } else { Box(Modifier.weight(1.4f)) { position() } }
            Box(Modifier.padding(horizontal = 12.dp).width(1.dp).fillMaxHeight().background(fg.copy(alpha = 0.5f)))
            if (camping) { Box(Modifier.weight(1.3f)) { position() } } else { Box(Modifier.weight(1f)) { height() } }
        }
    }
}

/** Solid bar behind the action row and shutter row for Camping and Engineering. Classic stays transparent over the preview. */
@Composable
internal fun LookBottomBar(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val look = LocalSurveyLook.current
    Column(modifier.fillMaxWidth().then(if (look == SurveyLook.Classic) Modifier else Modifier.background(look.panel)), content = content)
}

/** Survey-log summary for the Camping and Engineering looks: plain counts of what the list below shows (nothing estimated). */
@androidx.compose.runtime.Composable
internal fun LogStatsCard(photos: Int, withPosition: Int, withBearing: Int, modifier: androidx.compose.ui.Modifier = androidx.compose.ui.Modifier) {
    val look = LocalSurveyLook.current
    val eng = look == SurveyLook.Engineering
    androidx.compose.foundation.layout.Row(
        modifier.fillMaxWidth().background(look.panel, androidx.compose.foundation.shape.RoundedCornerShape(if (eng) 4.dp else 12.dp)).padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = androidx.compose.foundation.layout.Arrangement.SpaceBetween,
    ) {
        listOf("PHOTOS" to photos, "WITH POSITION" to withPosition, "WITH BEARING" to withBearing).forEach { (label, n) ->
            androidx.compose.foundation.layout.Column(horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally) {
                androidx.compose.material3.Text(n.toString(), color = look.primary, fontSize = 20.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
                androidx.compose.material3.Text(label, color = look.secondary, fontSize = 10.sp, maxLines = 1, softWrap = false, letterSpacing = 0.8.sp)
            }
        }
    }
}
