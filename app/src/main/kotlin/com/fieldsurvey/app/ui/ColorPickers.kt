package com.fieldsurvey.app.ui

import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.fieldsurvey.core.HudPalette

/**
 * A label (drawn in the chosen colour as a live sample) and a row of plain colour swatches. [selectedArgb] null means "Default".
 * With [allowDefault] false there is no Default button (used where the stored colour is always a real value).
 */
@Composable
fun ColorSwatchRow(label: String, hint: String?, selectedArgb: Int?, allowDefault: Boolean, onPick: (Int?) -> Unit) {
    Column(Modifier.padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, fontSize = 14.sp, color = selectedArgb?.let { Color(it) } ?: MaterialTheme.colorScheme.onSurface)
        if (hint != null) Text(hint, fontSize = 12.sp)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (allowDefault) OutlinedButton({ onPick(null) }, border = BorderStroke(if (selectedArgb == null) 3.dp else 1.dp, if (selectedArgb == null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 10.dp, vertical = 0.dp)) { Text("Default", fontSize = 12.sp) }
            HudPalette.SWATCHES.forEach { sw ->
                val on = selectedArgb == sw.argb
                Row(Modifier.minimumInteractiveComponentSize().size(36.dp).clip(CircleShape).background(Color(sw.argb))
                    .border(if (on) 3.dp else 1.dp, if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline, CircleShape)
                    .semantics { role = Role.RadioButton; selected = on; contentDescription = sw.label }
                    .clickable(role = Role.RadioButton) { onPick(sw.argb) }) {}
            }
        }
    }
}
