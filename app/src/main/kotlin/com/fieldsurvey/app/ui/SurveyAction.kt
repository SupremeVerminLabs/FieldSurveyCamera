package com.fieldsurvey.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.selection.selectable
import androidx.compose.runtime.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Stateless. The parent owns all recording, settings and lens state. */
@Composable
internal fun SurveyAction(
    drawable: Int, label: String, active: Boolean = false, warning: Boolean = false,
    description: String? = null, modifier: Modifier = Modifier, onClick: () -> Unit,
) {
    val look = LocalSurveyLook.current
    val tint = when {
        warning -> HudColors.Warn
        active -> look.highlight
        else -> HudColors.Control
    }
    val shape = RoundedCornerShape(look.corners.dp)
    Column(
        modifier.padding(1.dp).sizeIn(minWidth = 52.dp, minHeight = 54.dp)
            .clip(shape).background(look.panel)
            .then(if (active) Modifier.border(1.5.dp, tint, shape) else Modifier)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) {
                if (description != null) stateDescription = description
                else if (active) stateDescription = "On"
            }
            .padding(horizontal = 4.dp, vertical = 5.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterVertically)
    ) {
        Icon(painterResource(drawable), null, Modifier.size(21.dp), tint = if (!warning && look == SurveyLook.Engineering) look.highlight else tint)
        Text(label, color = tint, fontFamily = look.face, fontWeight = FontWeight.Medium, fontSize = 12.sp, lineHeight = 15.sp)
    }
}

internal data class SurveyTool(
    val icon: Int, val title: String, val active: Boolean = false, val onClick: () -> Unit
)

@Composable
internal fun SurveyToolGrid(tools: List<SurveyTool>) {
    val scale = androidx.compose.ui.platform.LocalDensity.current.fontScale
    val columns = if (scale > 1.35f) 2 else if (scale > 1.15f) 3 else 4
    // Scrolls in its own box so a short landscape screen can still reach every tool and the shutter.
    Column(Modifier.fillMaxWidth().heightIn(max = 232.dp).verticalScroll(rememberScrollState()).padding(horizontal = 8.dp, vertical = 4.dp)) {
        for (group in tools.chunked(columns)) {
            Row(Modifier.fillMaxWidth()) {
                for (item in group) {
                    SurveyAction(item.icon, item.title, item.active, modifier = Modifier.weight(1f),
                        onClick = item.onClick)
                }
                repeat(columns - group.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

internal enum class SurveyLook(val title: String, val surface: Color, val accent: Color, val key: Color, val corners: Int) {
    Classic("Classic", Color(0xE3111917), Color(0xFFFFD54F), Color.White, 10),
    Camping("Camping", Color(0xF5132F28), Color(0xFFFFAE59), Color(0xFFFFAE59), 14),
    Engineering("Engineering", Color(0xF5081621), Color(0xFF60E6F5), Color(0xFFFFBD44), 3);

    val onPanel get() = HudColors.Control
    val panel get() = if (HudColors.night) Color(0xF5120000) else surface
    val highlight get() = if (HudColors.night || this == Classic) HudColors.Accent else accent
    val face get() = if (this == Engineering) FontFamily.Monospace else FontFamily.Default
}
internal val LocalSurveyLook = compositionLocalOf { SurveyLook.Classic }
private val ChangeLook = compositionLocalOf<(SurveyLook) -> Unit> { {} }

@Composable
internal fun SurveyLookProvider(content: @Composable () -> Unit) {
    val context = LocalContext.current.applicationContext
    val prefs = remember(context) { context.getSharedPreferences("fsc_ui", 0) }
    var current by remember(prefs) {
        val value = prefs.getString("look", null)
        mutableStateOf(SurveyLook.entries.firstOrNull { it.name == value } ?: SurveyLook.Classic)
    }
    val update: (SurveyLook) -> Unit = { chosen ->
        current = chosen
        prefs.edit().putString("look", chosen.name).apply()
    }
    CompositionLocalProvider(LocalSurveyLook provides current, ChangeLook provides update, content = content)
}

@Composable
internal fun SurveyLookPicker() {
    val now = LocalSurveyLook.current
    val change = ChangeLook.current
    val large = LocalDensity.current.fontScale > 1.4f
    val groupSize = if (large) 1 else 3
    Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp).background(now.panel, RoundedCornerShape(now.corners.dp)).padding(5.dp)) {
        Text("Survey display", fontWeight = FontWeight.Bold, fontSize = 13.sp, color = HudColors.Control, modifier = Modifier.padding(4.dp))
        for (group in SurveyLook.entries.toList().chunked(groupSize)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                for (option in group) {
                    val on = option == now
                    val shape = RoundedCornerShape(option.corners.dp)
                    Box(Modifier.weight(1f).heightIn(min = 48.dp).clip(shape).background(option.panel)
                        .then(if (on) Modifier.border(2.dp, option.highlight, shape) else Modifier)
                        .selectable(selected = on, role = Role.RadioButton, onClick = { change(option) })
                        .padding(3.dp), contentAlignment = Alignment.Center) {
                        Text(option.title, fontSize = 12.sp, color = if (on) option.highlight else HudColors.Control, fontFamily = option.face)
                    }
                }
            }
        }
    }
}

@Composable
internal fun SurveyInstruments(heading: Double?, bearing: String, caution: Boolean, tilt: Double?, roll: Double?) {
    val style = LocalSurveyLook.current
    val ink = style.highlight
    fun angle(v: Double?) = v?.takeIf { it.isFinite() }?.let { String.format(java.util.Locale.ROOT, "%+.1f°", it) } ?: "—"
    val reliable = heading != null && heading.isFinite() && !caution
    if (style == SurveyLook.Classic) return
    if (style == SurveyLook.Camping) {
        Row(Modifier.padding(start = 6.dp, top = 4.dp).background(style.panel, RoundedCornerShape(14.dp)).padding(8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (reliable) {
                Canvas(Modifier.size(38.dp)) {
                    val r = size.minDimension * 0.48f
                    drawCircle(ink, r, style = Stroke(1.dp.toPx()))
                    repeat(24) { i ->
                        rotate(i * 15f) {
                            drawLine(ink, Offset(center.x, center.y - r), Offset(center.x, center.y - r * (if (i % 6 == 0) 0.74f else 0.9f)), 1.dp.toPx())
                        }
                    }
                    rotate(heading!!.toFloat()) {
                        val end = Offset(center.x, center.y - r * 0.76f)
                        drawLine(ink, Offset(center.x,center.y+r*0.55f), end, 2.dp.toPx())
                        drawLine(ink, end, end + Offset(-r*0.24f,r*0.35f), 2.dp.toPx())
                        drawLine(ink, end, end + Offset(r*0.24f,r*0.35f), 2.dp.toPx())
                    }
                }
            }
            Text(if (reliable) bearing else "Check bearing", color = if (reliable) ink else HudColors.Warn,
                fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold, fontSize = 19.sp)
        }
    } else {
        Row(Modifier.fillMaxWidth().background(style.panel).padding(vertical = 4.dp)) {
            val values = listOf("Azimuth" to (if (reliable) bearing else "Check"), "Tilt" to angle(tilt), "Roll" to angle(roll))
            values.forEachIndexed { index, (label, value) ->
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(label, fontSize = 11.sp, color = HudColors.Control, fontFamily = style.face)
                    Text(value, fontSize = 16.sp, fontFamily = style.face, fontWeight = FontWeight.Bold,
                        color = if (index == 0 && !reliable) HudColors.Warn else ink)
                }
            }
        }
    }
}
