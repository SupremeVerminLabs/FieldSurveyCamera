package com.fieldsurvey.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.fieldsurvey.app.R as FscRes
import com.fieldsurvey.app.settings.HudDensity

/** Stateless. The parent owns all recording, settings and lens state. */
@Composable
internal fun SurveyAction(
    drawable: Int, label: String, active: Boolean = false, warning: Boolean = false,
    description: String? = null, modifier: Modifier = Modifier, onClick: () -> Unit,
) {
    val look = LocalSurveyLook.current
    val tint = when {
        warning -> HudColors.Caution
        active -> look.highlight
        else -> HudColors.Control
    }
    val shape = RoundedCornerShape(look.corners.dp)
    // Classic keeps a panel behind each button; Camping and Engineering sit on one solid bar instead.
    val fill = if (look == SurveyLook.Classic) look.panel else Color.Transparent
    Column(
        modifier.padding(1.dp).sizeIn(minWidth = 52.dp, minHeight = 54.dp)
            .clip(shape).background(fill)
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
        Text(if (look == SurveyLook.Engineering) label.uppercase() else label, color = tint, fontFamily = look.face,
            fontWeight = if (look == SurveyLook.Engineering) FontWeight.Medium else FontWeight.SemiBold,
            fontSize = if (look == SurveyLook.Engineering) 11.sp else 12.sp, lineHeight = 15.sp,
            letterSpacing = if (look == SurveyLook.Engineering) 0.6.sp else 0.sp, maxLines = 1)
    }
}

internal data class SurveyTool(
    val icon: Int, val title: String, val active: Boolean = false, val onClick: () -> Unit
)

@Composable
internal fun SurveyToolGrid(tools: List<SurveyTool>) {
    val scale = LocalDensity.current.fontScale
    // four across on a normal phone keeps the grid short so it covers less of the picture
    val columns = if (scale > 1.35f) 2 else if (scale > 1.15f) 3 else 4
    Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp)) {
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

    val panel get() = if (HudColors.night) Color(0xF5120000) else surface
    val highlight get() = if (HudColors.night || this == Classic) HudColors.Accent else accent
    val face get() = if (this == Engineering) FontFamily.Monospace else FontFamily.Default
    /** Headings: a serif for the field-journal look, the instrument monospace for Engineering. */
    val headFace get() = when (this) { Camping -> FontFamily.Serif; Engineering -> FontFamily.Monospace; Classic -> FontFamily.Default }

    // ---- app-wide palette (Theme.kt builds the Material colour scheme from these) ----
    val screenBg get() = when (this) { Classic -> Color(0xFF101510); Camping -> Color(0xFF0E231D); Engineering -> Color(0xFF06101A) }
    val cardBg get() = when (this) { Classic -> Color(0xFF181F18); Camping -> Color(0xFF1B3D33); Engineering -> Color(0xFF132836) }
    val primary get() = when (this) { Classic -> Color(0xFFFFE066); Camping -> Color(0xFFFFAE59); Engineering -> Color(0xFFFFBD44) }
    val onPrimary get() = when (this) { Classic -> Color(0xFF1B2A1F); Camping -> Color(0xFF14261F); Engineering -> Color(0xFF081621) }
    val secondary get() = when (this) { Classic -> Color(0xFF9BD6A8); Camping -> Color(0xFFA9D9B8); Engineering -> Color(0xFF60E6F5) }
    val muted get() = when (this) { Classic -> Color(0xFFB0BEC5); Camping -> Color(0xFFB9CFC2); Engineering -> Color(0xFFA3C0D4) }
    /** Camping's paper strip. */
    val paper get() = Color(0xFFF6E8C7)
    val ink get() = Color(0xFF1B3B2F)
}

internal val LocalSurveyLook = compositionLocalOf { SurveyLook.Classic }
internal val LocalChangeLook = compositionLocalOf<(SurveyLook) -> Unit> { {} }

/** One owner for the display choice, placed above the theme so every screen follows it. Saved in the fsc_ui preference file. */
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
    CompositionLocalProvider(LocalSurveyLook provides current, LocalChangeLook provides update, content = content)
}

/** A small yes/no kept in the fsc_ui file (for example whether the More tray shows its full grid). */
@Composable
internal fun rememberUiFlag(key: String, default: Boolean): MutableState<Boolean> {
    val context = LocalContext.current.applicationContext
    val prefs = remember(context) { context.getSharedPreferences("fsc_ui", 0) }
    val state = remember(prefs, key) { mutableStateOf(prefs.getBoolean(key, default)) }
    return remember(state) {
        object : MutableState<Boolean> {
            override var value: Boolean
                get() = state.value
                set(v) { state.value = v; prefs.edit().putBoolean(key, v).apply() }
            override fun component1() = value
            override fun component2(): (Boolean) -> Unit = { value = it }
        }
    }
}

@Composable
private fun <T> ChoiceRow(title: String, options: List<T>, selected: T, label: (T) -> String, optionLook: (T) -> SurveyLook?, onPick: (T) -> Unit) {
    val now = LocalSurveyLook.current
    val large = LocalDensity.current.fontScale > 1.4f
    Text(title, fontWeight = FontWeight.Bold, fontSize = 12.sp, color = HudColors.Control, modifier = Modifier.padding(start = 4.dp, top = 4.dp, bottom = 2.dp))
    for (group in options.chunked(if (large) 1 else 3)) {
        Row(Modifier.fillMaxWidth().padding(bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            for (option in group) {
                val on = option == selected
                val look = optionLook(option) ?: now
                val shape = RoundedCornerShape(look.corners.dp)
                Box(Modifier.weight(1f).heightIn(min = 48.dp).clip(shape).background(look.panel)
                    .then(if (on) Modifier.border(2.dp, look.highlight, shape) else Modifier)
                    .selectable(selected = on, role = Role.RadioButton, onClick = { onPick(option) })
                    .padding(3.dp), contentAlignment = Alignment.Center) {
                    Text(label(option), fontSize = 12.sp, color = if (on) look.highlight else HudColors.Control, fontFamily = look.face)
                }
            }
        }
    }
}

/** Survey display and HUD density, one collapsed row until opened. */
@Composable
internal fun SurveyLookPicker(density: HudDensity, onDensity: (HudDensity) -> Unit) {
    val now = LocalSurveyLook.current
    val change = LocalChangeLook.current
    var open by rememberUiFlag("display_open", false)
    Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp).background(now.panel, RoundedCornerShape(now.corners.dp)).padding(5.dp)) {
        Row(Modifier.fillMaxWidth().clickable(role = Role.Button) { open = !open }.padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Display · ${now.title} · ${density.label}", fontWeight = FontWeight.Bold, fontSize = 13.sp, color = HudColors.Control, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Icon(painterResource(if (open) FscRes.drawable.fsc_up else FscRes.drawable.fsc_down), if (open) "Hide display options" else "Show display options", Modifier.size(20.dp), tint = HudColors.Control)
        }
        if (open) {
            ChoiceRow("Survey display", SurveyLook.entries.toList(), now, { it.title }, { it }, change)
            ChoiceRow("HUD density", HudDensity.entries.toList(), density, { it.label }, { null }, onDensity)
        }
    }
}

/**
 * The More tray: a single scrolling row of tools (small), or the full grid. A header names the tools that are switched on so a
 * hidden torch or timer is never a surprise, and one tap hides or shows the grid. The choice is remembered.
 */
@Composable
internal fun MoreTray(tools: List<SurveyTool>, density: HudDensity, onDensity: (HudDensity) -> Unit) {
    val look = LocalSurveyLook.current
    var grid by rememberUiFlag("tray_grid", false)
    val on = tools.filter { it.active }.joinToString(" · ") { it.title }
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("TOOLS", fontSize = 11.sp, fontFamily = FontFamily.Monospace, letterSpacing = 1.sp, color = HudColors.Control)
            Text(if (on.isEmpty()) "" else "  ON: $on", fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = look.highlight,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            if (on.isEmpty()) Spacer(Modifier.weight(1f))
            Row(Modifier.clip(RoundedCornerShape(look.corners.dp)).background(look.panel)
                .clickable(role = Role.Button) { grid = !grid }.heightIn(min = 36.dp).padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(if (grid) "Compact" else "All tools", fontSize = 12.sp, color = HudColors.Control)
                Icon(painterResource(if (grid) FscRes.drawable.fsc_down else FscRes.drawable.fsc_up), null, Modifier.size(16.dp), tint = HudColors.Control)
            }
        }
        if (grid) SurveyToolGrid(tools)
        else Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp, vertical = 2.dp)) {
            for (item in tools) SurveyAction(item.icon, item.title, item.active, onClick = item.onClick)
        }
        SurveyLookPicker(density, onDensity)
    }
}
