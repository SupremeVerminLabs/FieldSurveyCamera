package com.fieldsurvey.app.map

import org.json.JSONArray
import org.json.JSONObject

/**
 * Night mode for the map's own drawings (position, photos, tracks, targets, measuring, imported layers, app-drawn names).
 * Each colour keeps its brightness but is drawn in red only, so the map stays readable without spoiling night vision.
 */
object NightColours {
    /** Red version of an ARGB colour: brighter colours give brighter red; near-black stays black; alpha is kept. */
    fun argb(c: Int): Int {
        val a = c ushr 24 and 0xFF; val r = c shr 16 and 0xFF; val g = c shr 8 and 0xFF; val b = c and 0xFF
        val l = (0.299 * r + 0.587 * g + 0.114 * b) / 255.0
        if (l < 0.05) return a shl 24
        val nr = (0x50 + l * (0xFF - 0x50)).toInt().coerceIn(0, 255); val ng = (l * 0x40).toInt().coerceIn(0, 255)
        return (a shl 24) or (nr shl 16) or (ng shl 8) or ng
    }

    /** Same for a style colour string ("#RRGGBB", "#RRGGBBAA" or "rgba(r,g,b,a)"); anything else is returned unchanged. */
    fun css(s: String): String {
        val t = s.trim()
        if (t.startsWith("#") && (t.length == 7 || t.length == 9)) {
            val v = t.substring(1, 7).toIntOrNull(16) ?: return s
            val n = argb(0xFF shl 24 or v) and 0xFFFFFF
            return "#%06X".format(n) + (if (t.length == 9) t.substring(7) else "")
        }
        if (t.startsWith("rgba(") && t.endsWith(")")) {
            val p = t.substring(5, t.length - 1).split(",").map { it.trim() }
            if (p.size != 4) return s
            val r = p[0].toIntOrNull() ?: return s; val g = p[1].toIntOrNull() ?: return s; val b = p[2].toIntOrNull() ?: return s
            val n = argb(0xFF shl 24 or (r shl 16) or (g shl 8) or b)
            return "rgba(${n shr 16 and 0xFF},${n shr 8 and 0xFF},${n and 0xFF},${p[3]})"
        }
        return s
    }

    /** A colour value from a style: a literal, or an expression whose colour literals are turned red. A colour read from
     *  the data (["coalesce", ["get", ...], fallback]) uses its fallback at night, since data colours can't be changed here. */
    fun value(v: Any): Any = when (v) {
        is String -> css(v)
        is JSONArray -> if (v.length() > 0 && v.opt(0) == "coalesce") value(v.get(v.length() - 1))
            else JSONArray().also { out -> for (i in 0 until v.length()) out.put(value(v.get(i))) }
        else -> v
    }

    /** Turns every colour in a layer's paint red; raster layers (satellite, topo, terrain, photos laid on the map) are shown
     *  grey and dimmed, as MapLibre can't tint a picture. */
    fun layer(l: JSONObject) {
        val paint = l.optJSONObject("paint") ?: JSONObject().also { l.put("paint", it) }
        if (l.optString("type") == "raster") { paint.put("raster-saturation", -1).put("raster-brightness-max", 0.55); return }
        for (k in paint.keys().asSequence().toList()) if (k.endsWith("-color")) paint.put(k, value(paint.get(k)))
    }
}
