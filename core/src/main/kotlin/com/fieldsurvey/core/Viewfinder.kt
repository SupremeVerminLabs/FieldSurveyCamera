package com.fieldsurvey.core

/**
 * What the live camera viewfinder draws on top of the picture, as groups the user can show or hide. Hiding only takes a group off the
 * live screen: saved photos, HUD copies and exports keep their own overlay settings. Names are stored in preferences: rename = migration.
 */
enum class ViewfinderPart(val label: String) {
    TITLE("Title bar"),
    COMPASS("Compass tape"),
    INSTRUMENTS("Compass card and tilt"),
    READOUTS("Text readouts"),
    GPS_CHIP("GPS chip"),
    STATUS("Status chips"),
    LEVEL("Big level readout"),
    POSITION("Position and height strip"),
    ZOOM("Zoom and lens buttons"),
    TOOLS("Tool buttons");

    companion object {
        fun encode(parts: Set<ViewfinderPart>): String = values().filter { it in parts }.joinToString("|") { it.name }
        fun parse(text: String?): Set<ViewfinderPart> =
            text.orEmpty().split('|').mapNotNull { n -> values().firstOrNull { it.name == n } }.toSet()
    }
}

/** What the screen is drawing right now, so the text readouts can leave out what another part already shows. */
data class ViewfinderShown(
    val titleBlock: Boolean = false,
    /** The compass tape with its bearing box, or the Camping/Engineering instrument that replaces the box. */
    val bearing: Boolean = false,
    /** Tilt and roll shown by an instrument (Engineering columns, Camping detailed tag) or the big level readout. */
    val tiltRoll: Boolean = false,
    val positionStrip: Boolean = false,
    val gpsChip: Boolean = false,
    /** The optional live clock line (local time and UTC). */
    val clock: Boolean = false,
)

object Viewfinder {
    /**
     * Clear view keeps the picture as open as possible: only the zoom buttons and the status chips stay (those only appear when
     * something is switched on, like a locked lens, a timer or a running track), plus warnings and messages, which are never hidden.
     * One tap brings everything back.
     */
    val CLEAR_VIEW_KEEPS: Set<ViewfinderPart> = setOf(ViewfinderPart.ZOOM, ViewfinderPart.STATUS)

    fun isShown(part: ViewfinderPart, hidden: Set<ViewfinderPart>, clear: Boolean): Boolean =
        if (clear) part in CLEAR_VIEW_KEEPS else part !in hidden

    /** Text readout fields that another visible part already shows, so each value appears once on screen. */
    fun covered(shown: ViewfinderShown): Set<HudField> = buildSet {
        if (shown.titleBlock) add(HudField.TITLE)
        if (shown.bearing) add(HudField.BEARING)
        if (shown.tiltRoll) { add(HudField.ELEVATION); add(HudField.ROLL) }
        if (shown.positionStrip) { add(HudField.LOCATION); add(HudField.ALTITUDE) }
        if (shown.gpsChip) add(HudField.GPS_ACCURACY)
        if (shown.clock) add(HudField.DATE_TIME)
    }

    /** The live HUD style with the covered fields switched off. Nothing else changes, and saved photos never see this copy. */
    fun liveConfig(c: OverlayConfig, covered: Set<HudField>): OverlayConfig = c.copy(
        showTitle = c.showTitle && HudField.TITLE !in covered,
        showLatLon = c.showLatLon && HudField.LOCATION !in covered,
        showBearing = c.showBearing && HudField.BEARING !in covered,
        showElevation = c.showElevation && HudField.ELEVATION !in covered,
        showRoll = c.showRoll && HudField.ROLL !in covered,
        showAltitude = c.showAltitude && HudField.ALTITUDE !in covered,
        showGpsAccuracy = c.showGpsAccuracy && HudField.GPS_ACCURACY !in covered,
        showDateTime = c.showDateTime && HudField.DATE_TIME !in covered,
    )

    /** How many coordinate readouts the screen ends up with: the strip, or the text line, never both. */
    fun coordinateReadouts(c: OverlayConfig, shown: ViewfinderShown, readoutsVisible: Boolean): Int {
        val strip = if (shown.positionStrip) 1 else 0
        val text = if (readoutsVisible && liveConfig(c, covered(shown)).showLatLon) 1 else 0
        return strip + text
    }
}
