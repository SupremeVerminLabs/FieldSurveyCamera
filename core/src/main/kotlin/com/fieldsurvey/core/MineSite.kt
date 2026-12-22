package com.fieldsurvey.core

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.util.Locale

enum class MineOpening(val label: String) {
    ADIT("Adit"), SHAFT("Shaft"), INCLINE("Incline"), PROSPECT("Prospect pit"), STOPE("Stope opening"), TRENCH("Trench or cut"), OTHER("Other"),
}

enum class MineCondition(val label: String) {
    OPEN("Open"), PARTLY_COLLAPSED("Partly collapsed"), COLLAPSED("Collapsed"), GATED("Gated or grated"), BACKFILLED("Backfilled"), UNKNOWN("Unknown"),
}

enum class MineHazard(val label: String) {
    BAD_AIR("Bad air"), WATER("Water"), OPEN_SHAFT("Open shaft or winze"), LOOSE_ROCK("Loose rock"), ROTTEN_TIMBER("Rotten timber"),
    OLD_EXPLOSIVES("Old explosives"), UNSTABLE_GROUND("Unstable ground"), WILDLIFE("Wildlife"),
}

/**
 * Field form for a mine opening, kept on its feature. Every field is optional. Lengths are stored in metres; [bearingDeg] is the
 * direction the adit runs into the hill (true north), [dipDeg] how steeply it goes down (0 level, 90 straight down).
 */
data class MineSite(
    val opening: MineOpening? = null, val condition: MineCondition? = null,
    val bearingDeg: Double? = null, val dipDeg: Double? = null,
    val widthM: Double? = null, val heightM: Double? = null, val depthM: Double? = null,
    val hazards: Set<MineHazard> = emptySet(), val access: String? = null,
) {
    val isEmpty: Boolean get() = opening == null && condition == null && bearingDeg == null && dipDeg == null && widthM == null &&
        heightM == null && depthM == null && hazards.isEmpty() && access.isNullOrBlank()
}

object MineSites {
    fun encode(m: MineSite): JsonObject {
        fun d(v: Double?): JsonElement = if (v == null || !v.isFinite()) JsonNull else JsonPrimitive(v)
        return JsonObject(linkedMapOf(
            "opening" to (m.opening?.let { JsonPrimitive(it.name.lowercase()) } ?: JsonNull),
            "condition" to (m.condition?.let { JsonPrimitive(it.name.lowercase()) } ?: JsonNull),
            "bearing_deg" to d(m.bearingDeg), "dip_deg" to d(m.dipDeg), "width_m" to d(m.widthM), "height_m" to d(m.heightM), "depth_m" to d(m.depthM),
            "hazards" to JsonArray(m.hazards.sortedBy { it.ordinal }.map { JsonPrimitive(it.name.lowercase()) }),
            "access" to (m.access?.let { JsonPrimitive(it) } ?: JsonNull),
        ))
    }

    /** Tolerant: unknown values are dropped, never throws. */
    fun decode(o: JsonObject): MineSite {
        fun str(k: String) = (o[k] as? JsonPrimitive)?.contentOrNull
        fun dbl(k: String) = str(k)?.toDoubleOrNull()?.takeIf { it.isFinite() }
        return MineSite(
            MineOpening.values().firstOrNull { it.name.equals(str("opening"), true) },
            MineCondition.values().firstOrNull { it.name.equals(str("condition"), true) },
            dbl("bearing_deg"), dbl("dip_deg"), dbl("width_m"), dbl("height_m"), dbl("depth_m"),
            (o["hazards"] as? JsonArray)?.mapNotNull { h -> MineHazard.values().firstOrNull { it.name.equals((h as? JsonPrimitive)?.contentOrNull, true) } }?.toSet() ?: emptySet(),
            str("access")?.takeIf { it.isNotBlank() },
        )
    }

    private fun len(m: Double, units: UnitSystem) =
        if (units == UnitSystem.IMPERIAL) String.format(Locale.ROOT, "%.1f ft", m / 0.3048) else String.format(Locale.ROOT, "%.1f m", m)

    /** Short lines for reports: what it is, its size and direction, hazards, access. Empty when nothing was filled in. */
    fun lines(m: MineSite, units: UnitSystem = UnitSystem.METRIC): List<String> {
        val out = ArrayList<String>()
        val head = listOfNotNull(m.opening?.label, m.condition?.label?.lowercase()).joinToString(", ")
        val dir = listOfNotNull(
            m.bearingDeg?.let { String.format(Locale.ROOT, "runs %03.0f° true (%s)", Angles.normalize360(it), Angles.cardinal16(Angles.normalize360(it))) },
            m.dipDeg?.let { String.format(Locale.ROOT, "dip %.0f°", it) },
        ).joinToString(", ")
        val size = listOfNotNull(
            if (m.widthM != null || m.heightM != null) "opening " + listOfNotNull(m.widthM?.let { len(it, units) + " wide" }, m.heightM?.let { len(it, units) + " high" }).joinToString(" × ") else null,
            m.depthM?.let { "depth about " + len(it, units) },
        ).joinToString(", ")
        listOf(head, dir, size).filter { it.isNotEmpty() }.takeIf { it.isNotEmpty() }?.let { out += "Mine site: " + it.joinToString("; ") }
        if (m.hazards.isNotEmpty()) out += "Hazards: " + m.hazards.sortedBy { it.ordinal }.joinToString(", ") { it.label.lowercase() }
        m.access?.takeIf { it.isNotBlank() }?.let { out += "Access: $it" }
        return out
    }

    fun oneLine(m: MineSite, units: UnitSystem = UnitSystem.METRIC): String? = lines(m, units).joinToString(". ").ifEmpty { null }
}
