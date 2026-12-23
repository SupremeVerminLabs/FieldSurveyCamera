package com.fieldsurvey.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.fieldsurvey.app.R as FscRes
import com.fieldsurvey.app.settings.AppSettings
import com.fieldsurvey.core.ViewfinderPart

/** Whether a viewfinder group is ticked in the picker. The compass tape also follows the older "heading tape" switch. */
internal fun AppSettings.viewfinderTicked(p: ViewfinderPart): Boolean =
    p !in viewfinderHidden && (p != ViewfinderPart.COMPASS || showHeadingTape)

internal fun AppSettings.withViewfinderPart(p: ViewfinderPart, on: Boolean): AppSettings =
    if (on) copy(viewfinderHidden = viewfinderHidden - p, showHeadingTape = showHeadingTape || p == ViewfinderPart.COMPASS)
    else copy(viewfinderHidden = viewfinderHidden + p)

/**
 * Two small buttons beside the zoom: the eye folds everything but zoom, warnings and messages away (Clear view) and brings it back;
 * Choose ticks which groups the viewfinder shows. Nothing is removed: a hidden group comes back with one tick.
 * [stacked]: icons only, one above the other, for the narrow shutter column in landscape (it never scrolls out of view).
 */
@Composable
internal fun ViewfinderControl(s: AppSettings, onChange: ((AppSettings) -> AppSettings) -> Unit, modifier: Modifier = Modifier, stacked: Boolean = false) {
    var menu by remember { mutableStateOf(false) }
    val clear = s.viewfinderClear
    val shape = RoundedCornerShape(18.dp)
    val body: @Composable () -> Unit = {
        Row(Modifier.heightIn(min = 44.dp).clickable(role = Role.Button) { onChange { it.copy(viewfinderClear = !it.viewfinderClear) } }
            .semantics { contentDescription = if (clear) "Show viewfinder info" else "Clear view: hide viewfinder info" }
            .testTag("vf_clear").padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            Icon(painterResource(if (clear) FscRes.drawable.fsc_eye else FscRes.drawable.fsc_eye_off), null, Modifier.size(18.dp),
                tint = if (clear) HudColors.Accent else HudColors.Control)
            if (!stacked) Text(if (clear) "Show info" else "Clear", color = HudColors.Control, fontSize = 12.sp)
        }
        Box {
            Row(Modifier.heightIn(min = 44.dp).clickable(role = Role.Button) { menu = true }
                .semantics { contentDescription = "Choose what the viewfinder shows" }.testTag("vf_choose").padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Icon(painterResource(FscRes.drawable.fsc_filter), null, Modifier.size(18.dp), tint = HudColors.Control)
            }
            DropdownMenu(menu, { menu = false }) {
                Text("Show on the viewfinder", fontSize = 13.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
                ViewfinderPart.entries.forEach { p ->
                    val on = s.viewfinderTicked(p)
                    DropdownMenuItem(text = { Text(p.label) }, onClick = { onChange { it.withViewfinderPart(p, !on) } },
                        leadingIcon = { Checkbox(on, null) }, modifier = Modifier.testTag("vf_part_${p.name}"))
                }
                HorizontalDivider()
                DropdownMenuItem(text = { Text("Show everything") }, onClick = {
                    onChange { it.copy(viewfinderHidden = emptySet(), viewfinderClear = false, showHeadingTape = true) }; menu = false
                })
                if (clear) Text("Clear view is on: tap Show info to bring these back.", fontSize = 11.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
            }
        }
    }
    if (stacked) Column(modifier.clip(shape).background(HudColors.Panel), horizontalAlignment = Alignment.CenterHorizontally) { body() }
    else Row(modifier.clip(shape).background(HudColors.Panel), verticalAlignment = Alignment.CenterVertically) { body() }
}
