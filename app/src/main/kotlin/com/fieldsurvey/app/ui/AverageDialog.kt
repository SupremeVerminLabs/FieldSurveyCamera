package com.fieldsurvey.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.fieldsurvey.app.AppContainer
import com.fieldsurvey.core.AveragedPoint
import com.fieldsurvey.core.PointAverager
import java.util.Locale

/** Plain-language length in the chosen units. */
private fun len(m: Double, imperial: Boolean): String =
    if (imperial) String.format(Locale.ROOT, "%.1f ft", m / 0.3048) else String.format(Locale.ROOT, "%.1f m", m)

/**
 * Stand still and average GPS fixes into one steadier marker. Collects every new fix while open (the screen is kept on),
 * shows how many were used, how far they scatter and the stated uncertainty, and saves a marker with that uncertainty.
 */
@Composable
fun AverageHereDialog(c: AppContainer, defaultName: String, imperial: Boolean, onDone: (String?) -> Unit) {
    val averager = remember { PointAverager() }
    var result by remember { mutableStateOf<AveragedPoint?>(null) }
    var seen by remember { mutableIntStateOf(0) }
    var name by remember { mutableStateOf("") }
    val view = LocalView.current
    DisposableEffect(Unit) { view.keepScreenOn = true; onDispose { view.keepScreenOn = false } }
    LaunchedEffect(Unit) {
        c.location.fix.collect { f -> if (f != null && averager.add(f)) { seen = averager.count; result = averager.result() } }
    }
    val r = result
    AlertDialog(
        onDismissRequest = { onDone(null) },
        title = { Text("Average my position") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Stand still, ideally with the phone held steady or set down. One minute helps; three to five minutes is better, since GPS errors drift slowly.", fontSize = 13.sp)
                if (r == null) Text(if (seen == 0) "Waiting for GPS fixes…" else "$seen fix so far…", fontSize = 13.sp)
                else {
                    Text("${r.used} fixes over ${Math.round(r.durationS)} s" + (if (r.rejected > 0) " (${r.rejected} poor or jumpy ones left out)" else ""), fontSize = 13.sp)
                    r.singleFixM?.let { Text("One fix on its own: about ±${len(it, imperial)}", fontSize = 13.sp) }
                    Text("Averaged: about ±${len(r.estimateM, imperial)}  (fixes scatter ${len(r.spreadM, imperial)})", fontSize = 13.sp, modifier = Modifier.testTag("average_estimate"))
                    Text("${com.fieldsurvey.core.CoordFormat.decimal(r.latitude, r.longitude, 6)}" +
                        (r.altitudeMslM?.let { "   " + (if (imperial) "${Math.round(it / 0.3048)} ft" else "${Math.round(it)} m") + " above sea level" } ?: ""), fontSize = 12.sp)
                }
                OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true)
            }
        },
        confirmButton = {
            TextButton({
                val p = r ?: return@TextButton
                val label = name.ifBlank { defaultName }
                c.markers.add(label, p.latitude, p.longitude, p.altitudeMslM,
                    "GPS averaged: ${p.used} fixes over ${Math.round(p.durationS)} s, about ±${len(p.estimateM, imperial)}", "averaged",
                    uncertaintyM = p.estimateM)
                onDone("Saved $label, averaged from ${p.used} fixes")
            }, enabled = r != null && r.used >= 5, modifier = Modifier.testTag("average_save")) { Text("Save marker") }
        },
        dismissButton = { TextButton({ onDone(null) }) { Text("Cancel") } },
    )
}
