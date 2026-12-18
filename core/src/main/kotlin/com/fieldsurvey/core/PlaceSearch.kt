package com.fieldsurvey.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.util.Locale

/**
 * City and place search for the survey map, like the search box in Google Maps.
 *
 * Names come from Photon (photon.komoot.io), komoot's free OpenStreetMap search, which is built for search as you type
 * and asks only that apps keep requests reasonable. The app keeps it reasonable: it waits until typing pauses, needs 3 letters,
 * asks once at a time and remembers answers. (Nominatim, the other free OpenStreetMap search, forbids search as you type.)
 * Typed coordinates are read on the phone, so they work with no signal.
 */
object PlaceSearch {
    const val HOST = "photon.komoot.io"
    const val MIN_LETTERS = 3
    const val LIMIT = 8
    const val ATTRIBUTION = "Place search: Photon by komoot, data © OpenStreetMap contributors"

    /** One search result. [bbox] is the place's outline box (s, w, n, e) when the service gives one, for cities and the like. */
    data class Place(val name: String, val detail: String, val lat: Double, val lon: Double, val kind: String, val bbox: DoubleArray? = null) {
        /** Zoom to use when there is no outline box: wide for a state, close for a street or house. */
        val zoom: Double get() = when (kind) {
            "country" -> 5.0; "state" -> 7.0; "county" -> 9.5; "city" -> 12.0; "district", "locality" -> 14.0
            "street" -> 16.0; "house" -> 18.0; "coordinates" -> 16.0; else -> 15.0
        }
        override fun equals(other: Any?) = other is Place && name == other.name && detail == other.detail && lat == other.lat && lon == other.lon && kind == other.kind
        override fun hashCode() = listOf(name, detail, lat, lon, kind).hashCode()
    }

    /** Search address. Results lean toward [nearLat]/[nearLon] (the map's centre) when given, so "Georgetown" finds the nearby one first. */
    fun url(query: String, nearLat: Double? = null, nearLon: Double? = null, limit: Int = LIMIT): String {
        val q = java.net.URLEncoder.encode(query.trim(), "UTF-8").replace("+", "%20")
        val near = if (nearLat != null && nearLon != null && nearLat.isFinite() && nearLon.isFinite())
            String.format(Locale.ROOT, "&lat=%.4f&lon=%.4f&location_bias_scale=0.3", nearLat, nearLon) else ""
        return "https://$HOST/api/?q=$q&limit=$limit&lang=en$near"
    }

    /** Reads Photon's answer. Anything it can't read is skipped; an unreadable answer gives an empty list. */
    fun parse(json: String): List<Place> = runCatching {
        val features = Json.parseToJsonElement(json).jsonObject["features"]?.jsonArray ?: return emptyList()
        features.mapNotNull { f -> runCatching { place(f.jsonObject) }.getOrNull() }.distinctBy { listOf(it.name, it.detail, it.kind) }
    }.getOrDefault(emptyList())

    private fun place(f: JsonObject): Place? {
        val c = f["geometry"]?.jsonObject?.get("coordinates")?.jsonArray ?: return null
        val lon = c[0].jsonPrimitive.doubleOrNull ?: return null
        val lat = c[1].jsonPrimitive.doubleOrNull ?: return null
        if (lat !in -90.0..90.0 || lon !in -180.0..180.0) return null
        val p = f["properties"]?.jsonObject ?: return null
        fun s(k: String) = p[k]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
        val street = listOfNotNull(s("housenumber"), s("street")).joinToString(" ").ifBlank { null }
        val name = s("name") ?: street ?: return null
        val kind = s("type") ?: when (s("osm_value")) {
            "city", "town", "village", "hamlet" -> "city"; "country" -> "country"; "state" -> "state"; "county" -> "county"; else -> "other"
        }
        val detail = listOfNotNull(street?.takeIf { it != name }, s("city")?.takeIf { it != name }, s("county")?.takeIf { kind == "city" || kind == "other" },
            s("state")?.takeIf { it != name }, s("country")?.takeIf { it != name }).distinct().joinToString(", ")
        // Photon gives the outline as two corners; their order isn't documented, so take the smaller and larger of each
        val bbox = (p["extent"] as? JsonArray)?.mapNotNull { it.jsonPrimitive.doubleOrNull }?.takeIf { it.size == 4 }?.let { e ->
            doubleArrayOf(minOf(e[1], e[3]), minOf(e[0], e[2]), maxOf(e[1], e[3]), maxOf(e[0], e[2]))
        }?.takeIf { it[0] >= -90 && it[2] <= 90 && it[1] >= -180 && it[3] <= 180 && it[2] > it[0] && it[3] > it[1] }
        return Place(name, detail, lat, lon, kind, bbox)
    }

    private val number = """[-+]?\d+(?:[.,]\d+)?"""
    private val decimalPair = Regex("""^\s*($number)\s*°?\s*([NSns])?\s*[,;\s]\s*($number)\s*°?\s*([EWew])?\s*$""")
    private val dmsPart = Regex("""(\d+(?:\.\d+)?)\s*°\s*(?:(\d+(?:\.\d+)?)\s*['′]\s*)?(?:(\d+(?:\.\d+)?)\s*(?:"|″|''))?\s*([NSEWnsew])""")

    /**
     * Typed coordinates, read on the phone: "38.912, -120.838", "38.912 N 120.838 W", or degrees, minutes and seconds
     * like 38°54'43"N 120°50'17"W. Latitude first. Null if it isn't coordinates.
     */
    fun coordinates(text: String): Place? {
        val t = text.trim()
        decimalPair.matchEntire(t)?.let { m ->
            var lat = m.groupValues[1].replace(',', '.').toDoubleOrNull() ?: return null
            var lon = m.groupValues[3].replace(',', '.').toDoubleOrNull() ?: return null
            if (m.groupValues[2].equals("S", true)) lat = -kotlin.math.abs(lat)
            if (m.groupValues[4].equals("W", true)) lon = -kotlin.math.abs(lon)
            return coordPlace(lat, lon)
        }
        val parts = dmsPart.findAll(t).toList()
        if (parts.size == 2) {
            var lat: Double? = null; var lon: Double? = null
            for (m in parts) {
                val v = m.groupValues[1].toDouble() + (m.groupValues[2].toDoubleOrNull() ?: 0.0) / 60 + (m.groupValues[3].toDoubleOrNull() ?: 0.0) / 3600
                when (m.groupValues[4].uppercase()) { "N" -> lat = v; "S" -> lat = -v; "E" -> lon = v; "W" -> lon = -v }
            }
            if (lat != null && lon != null) return coordPlace(lat!!, lon!!)
        }
        return null
    }

    private fun coordPlace(lat: Double, lon: Double): Place? =
        if (lat !in -90.0..90.0 || lon !in -180.0..180.0) null
        else Place(CoordFormat.decimal(lat, lon, 5), "Typed coordinates", lat, lon, "coordinates")
}
