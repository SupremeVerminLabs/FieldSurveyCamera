package com.fieldsurvey.core

/** The live camera graphics whose colour the user can change. A role with no choice keeps its built-in colour (and night mode always stays red). */
enum class HudRole(val label: String, val hint: String) {
    TEXT("HUD text", "The lines of text on the camera screen and the compass tape numbers"),
    ACCENT("Reticle and markers", "Centre marker on the tape, target and guide lines, the zoom readout"),
    WARN("Warnings", "Compass or GPS warnings and out-of-range values"),
    GOOD("Level / on target", "The horizon when the phone is level, and values within tolerance"),
    HORIZON("Horizon line", "The artificial horizon and pitch ladder"),
    PIN("Marker pins", "Saved markers shown on the heading tape"),
}

/** A small fixed set of plain colours: enough to pick for readability against sky, rock or snow without a colour wheel. */
object HudPalette {
    data class Swatch(val key: String, val label: String, val argb: Int)

    val SWATCHES = listOf(
        Swatch("white", "White", 0xFFFFFFFF.toInt()), Swatch("yellow", "Yellow", 0xFFFFFF00.toInt()), Swatch("orange", "Orange", 0xFFFF9800.toInt()),
        Swatch("red", "Red", 0xFFFF3B30.toInt()), Swatch("green", "Green", 0xFF39D353.toInt()), Swatch("cyan", "Cyan", 0xFF00E5FF.toInt()),
        Swatch("blue", "Blue", 0xFF448AFF.toInt()), Swatch("magenta", "Magenta", 0xFFFF40FF.toInt()),
    )

    fun swatch(key: String?): Swatch? = SWATCHES.firstOrNull { it.key == key }

    /** The palette key of a stored colour, or null when it is not one of the swatches (for example an old custom value). */
    fun keyOf(argb: Int): String? = SWATCHES.firstOrNull { it.argb == argb }?.key

    /** "TEXT=yellow;WARN=red". Roles with no choice are left out. */
    fun encode(choices: Map<HudRole, String>): String = choices.entries.filter { swatch(it.value) != null }.joinToString(";") { "${it.key.name}=${it.value}" }

    /** Tolerant: unknown roles, unknown colours and malformed pieces are skipped; the last entry for a role wins. */
    fun parse(text: String?): Map<HudRole, String> {
        val out = LinkedHashMap<HudRole, String>()
        for (piece in (text ?: "").split(';')) {
            val (k, v) = piece.split('=', limit = 2).let { (it.getOrNull(0) ?: "") to (it.getOrNull(1) ?: "") }
            val role = HudRole.values().firstOrNull { it.name == k.trim() } ?: continue
            if (swatch(v.trim()) != null) out[role] = v.trim()
        }
        return out
    }

    fun resolve(choices: Map<HudRole, String>): Map<HudRole, Int> = choices.mapNotNull { (r, k) -> swatch(k)?.let { r to it.argb } }.toMap()
}
