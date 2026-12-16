package com.fieldsurvey.core

/** The sections of the map's Layers panel, worked out from a layer's id so the panel can group and filter them. */
enum class LayerGroup(val title: String) {
    BACKGROUND("Background maps"),
    TERRAIN("Lidar and terrain"),
    IMPORTED("Imported data"),
    SURVEY("Your survey");

    companion object {
        fun of(id: String): LayerGroup = when {
            id.startsWith("lidar:") || id.startsWith("ter:") -> TERRAIN
            id.startsWith("img:") || id.startsWith("vec:") -> IMPORTED
            id.startsWith("srv:") -> SURVEY
            else -> BACKGROUND
        }
    }
}

/** What the Layers panel shows: everything, only the layers that are on, or one section. */
enum class LayerFilter(val label: String) {
    ALL("All"), ON("On only"), BACKGROUND("Background"), TERRAIN("Terrain"), IMPORTED("Imported"), SURVEY("Survey");

    fun keeps(id: String, visible: Boolean): Boolean = when (this) {
        ALL -> true
        ON -> visible
        BACKGROUND -> LayerGroup.of(id) == LayerGroup.BACKGROUND
        TERRAIN -> LayerGroup.of(id) == LayerGroup.TERRAIN
        IMPORTED -> LayerGroup.of(id) == LayerGroup.IMPORTED
        SURVEY -> LayerGroup.of(id) == LayerGroup.SURVEY
    }
}
