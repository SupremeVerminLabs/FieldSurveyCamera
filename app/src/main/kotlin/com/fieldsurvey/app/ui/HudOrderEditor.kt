package com.fieldsurvey.app.ui

import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.clickable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.fieldsurvey.core.HudElement
import com.fieldsurvey.core.HudField
import com.fieldsurvey.core.HudOrder

/**
 * Up/down list of the HUD lines that [shown] switches on, in [order]. Moving skips hidden fields, so one tap always moves a line
 * past the visible one next to it. Only order changes here; which lines show is the HUD style's job.
 */
@Composable
fun HudOrderEditor(order: List<HudField>, shown: Set<HudField>, onChange: (List<HudField>) -> Unit) {
    val full = HudOrder.resolve(order)
    val visible = full.filter { it in shown }
    Column(verticalArrangement = Arrangement.spacedBy(0.dp)) {
        if (visible.isEmpty()) Text("This style shows no text lines.", fontSize = 12.sp)
        visible.forEachIndexed { i, f ->
            Row(Modifier.fillMaxWidth().testTag("hud_row_${f.name}"), verticalAlignment = Alignment.CenterVertically) {
                Text("${i + 1}. ${f.label}", Modifier.weight(1f).padding(start = 4.dp), fontSize = 14.sp)
                TextButton({ onChange(HudOrder.toTop(full, f)) }, enabled = i > 0) { Text("Top", fontSize = 12.sp) }
                TextButton({ onChange(HudOrder.moveAmong(full, shown, f, -1)) }, enabled = i > 0, modifier = Modifier.testTag("hud_up_${f.name}")) { Text("▲") }
                TextButton({ onChange(HudOrder.moveAmong(full, shown, f, +1)) }, enabled = i < visible.size - 1) { Text("▼") }
            }
        }
        Text("Title and Notes only appear when the photo has them.", fontSize = 12.sp, color = MaterialTheme.colorScheme.secondary)
    }
}

/**
 * Every HUD element as a checkbox, text first then graphics, with one-tap Minimum (nothing) and Maximum (everything, full AR).
 * Used for a single photo in the gallery and for a whole style in Settings.
 */
@Composable
fun HudElementsEditor(current: Set<HudElement>, onChange: (Set<HudElement>) -> Unit) {
    Column {
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton({ onChange(emptySet()) }, modifier = Modifier.testTag("hud_min")) { Text("Minimum (none)") }
            TextButton({ onChange(HudElement.values().toSet()) }, modifier = Modifier.testTag("hud_max")) { Text("Maximum (full AR)") }
        }
        for ((title, graphic) in listOf("Text lines" to false, "Graphics (AR)" to true)) {
            Text(title, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 4.dp))
            HudElement.values().filter { it.graphic == graphic }.forEach { e ->
                val on = e in current
                Row(Modifier.fillMaxWidth().toggleable(on, role = Role.Checkbox) { onChange(if (it) current + e else current - e) }.testTag("hud_el_${e.name}"),
                    verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(on, null, modifier = Modifier.minimumInteractiveComponentSize())
                    Text(e.label, fontSize = 14.sp)
                }
            }
        }
    }
}
