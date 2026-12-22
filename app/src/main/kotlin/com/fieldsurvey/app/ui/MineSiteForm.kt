package com.fieldsurvey.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.fieldsurvey.core.MineCondition
import com.fieldsurvey.core.MineHazard
import com.fieldsurvey.core.MineOpening
import com.fieldsurvey.core.MineSite
import java.util.Locale

/** Text-field state for the numeric parts of the mine site form, in the units shown (feet or metres). */
data class MineSiteDraft(
    val site: MineSite, val bearing: String, val dip: String, val width: String, val height: String, val depth: String,
) {
    companion object {
        private fun num(v: Double?) = v?.let { if (it == Math.rint(it)) it.toLong().toString() else String.format(Locale.ROOT, "%.1f", it) } ?: ""
        fun of(m: MineSite?, imperial: Boolean): MineSiteDraft {
            val s = m ?: MineSite()
            val k = if (imperial) 1 / 0.3048 else 1.0
            return MineSiteDraft(s, num(s.bearingDeg), num(s.dipDeg), num(s.widthM?.times(k)), num(s.heightM?.times(k)), num(s.depthM?.times(k)))
        }
    }

    /** The finished site, lengths back in metres; null when nothing was filled in. */
    fun toSite(imperial: Boolean): MineSite? {
        val k = if (imperial) 0.3048 else 1.0
        fun d(t: String) = t.trim().replace(',', '.').toDoubleOrNull()?.takeIf { it.isFinite() }
        val m = site.copy(
            bearingDeg = d(bearing)?.let { ((it % 360) + 360) % 360 }, dipDeg = d(dip)?.coerceIn(-90.0, 90.0),
            widthM = d(width)?.takeIf { it > 0 }?.times(k), heightM = d(height)?.takeIf { it > 0 }?.times(k), depthM = d(depth)?.takeIf { it > 0 }?.times(k),
            access = site.access?.trim()?.ifEmpty { null },
        )
        return m.takeIf { !it.isEmpty }
    }
}

/** Mine site form: opening type, condition, direction, size, hazards and access. Every part is optional. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MineSiteFields(d: MineSiteDraft, imperial: Boolean, onChange: (MineSiteDraft) -> Unit) {
    val unit = if (imperial) "ft" else "m"
    val numKb = KeyboardOptions(keyboardType = KeyboardType.Decimal)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Mine site (optional)", style = MaterialTheme.typography.titleSmall)
        Text("Opening", fontSize = 12.sp)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            MineOpening.values().forEach { o ->
                FilterChip(d.site.opening == o, { onChange(d.copy(site = d.site.copy(opening = if (d.site.opening == o) null else o))) }, label = { Text(o.label, fontSize = 12.sp) })
            }
        }
        Text("Condition", fontSize = 12.sp)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            MineCondition.values().forEach { o ->
                FilterChip(d.site.condition == o, { onChange(d.copy(site = d.site.copy(condition = if (d.site.condition == o) null else o))) }, label = { Text(o.label, fontSize = 12.sp) })
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedTextField(d.bearing, { onChange(d.copy(bearing = it)) }, label = { Text("Runs toward °", fontSize = 11.sp) }, singleLine = true, keyboardOptions = numKb, modifier = Modifier.weight(1f))
            OutlinedTextField(d.dip, { onChange(d.copy(dip = it)) }, label = { Text("Dip ° (down)", fontSize = 11.sp) }, singleLine = true, keyboardOptions = numKb, modifier = Modifier.weight(1f))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedTextField(d.width, { onChange(d.copy(width = it)) }, label = { Text("Width $unit", fontSize = 11.sp) }, singleLine = true, keyboardOptions = numKb, modifier = Modifier.weight(1f))
            OutlinedTextField(d.height, { onChange(d.copy(height = it)) }, label = { Text("Height $unit", fontSize = 11.sp) }, singleLine = true, keyboardOptions = numKb, modifier = Modifier.weight(1f))
            OutlinedTextField(d.depth, { onChange(d.copy(depth = it)) }, label = { Text("Depth $unit", fontSize = 11.sp) }, singleLine = true, keyboardOptions = numKb, modifier = Modifier.weight(1f))
        }
        Text("Hazards", fontSize = 12.sp)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            MineHazard.values().forEach { h ->
                val on = h in d.site.hazards
                FilterChip(on, { onChange(d.copy(site = d.site.copy(hazards = if (on) d.site.hazards - h else d.site.hazards + h))) }, label = { Text(h.label, fontSize = 12.sp) })
            }
        }
        OutlinedTextField(d.site.access ?: "", { onChange(d.copy(site = d.site.copy(access = it))) }, label = { Text("Access (route, gate, landowner)", fontSize = 12.sp) }, modifier = Modifier.fillMaxWidth())
        Text("Direction is true north, the way the adit runs into the hill. A photo's bearing taken straight down the adit gives it.", fontSize = 11.sp)
    }
}
