package com.fieldsurvey.core

import kotlinx.serialization.json.*
import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.ByteArrayInputStream
import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory

enum class GeomKind { POINT, LINE, POLYGON }

/** One imported feature. Coordinates are (lat, lon[, alt]) in WGS84/NAD83 degrees; polygons hold the outer ring first. */
data class VFeature(
    val kind: GeomKind,
    val parts: List<List<DoubleArray>>,
    val name: String?,
    val description: String?,
    val folder: String?,
    /** ARGB colours from the source styling; null = use the layer default. */
    val stroke: Int? = null, val fill: Int? = null, val widthPx: Double? = null,
)

/** A georeferenced image (KML GroundOverlay): corners in the order MapLibre wants: top-left, top-right, bottom-right, bottom-left (lat, lon). */
data class ImageOverlay(val name: String?, val href: String, val corners: List<Pair<Double, Double>>)

data class VectorData(val features: List<VFeature>, val overlays: List<ImageOverlay>, val warnings: List<String>) {
    /** Lat/lon bounds (south, west, north, east) of everything, or null if empty. */
    fun bounds(): DoubleArray? {
        val pts = features.flatMap { f -> f.parts.flatten() } .map { it[0] to it[1] } + overlays.flatMap { it.corners }
        if (pts.isEmpty()) return null
        return doubleArrayOf(pts.minOf { it.first }, pts.minOf { it.second }, pts.maxOf { it.first }, pts.maxOf { it.second })
    }
}

class VectorImportException(msg: String) : Exception(msg)

object VectorImport {
    const val MAX_KMZ_ENTRY = 64L * 1024 * 1024
    const val MAX_KMZ_TOTAL = 192L * 1024 * 1024

    /** Reads at most [limit] bytes; null if the stream has more. */
    internal fun readCapped(input: java.io.InputStream, limit: Long): ByteArray? {
        val out = java.io.ByteArrayOutputStream(); val buf = ByteArray(64 * 1024); var n = 0L
        while (true) {
            val r = input.read(buf); if (r < 0) break
            n += r; if (n > limit) return null
            out.write(buf, 0, r)
        }
        return out.toByteArray()
    }

    private fun valid(lat: Double, lon: Double) = lat.isFinite() && lon.isFinite() && lat in -90.0..90.0 && lon in -180.0..180.0

    // ---------------------------------------------------------------- KML / KMZ
    /** KMZ: the first .kml in the archive (doc.kml by convention); [images] receives every other entry for GroundOverlays. */
    fun kmz(bytes: ByteArray, images: MutableMap<String, ByteArray>? = null): VectorData {
        var kml: ByteArray? = null; var kmlName = ""; var total = 0L
        ZipInputStream(ByteArrayInputStream(bytes)).use { z ->
            while (true) {
                val e = z.nextEntry ?: break
                if (e.isDirectory) continue
                // capped while reading, so one huge entry is refused before it fills memory
                val data = readCapped(z, MAX_KMZ_ENTRY) ?: throw VectorImportException("KMZ entry ${e.name} is larger than ${MAX_KMZ_ENTRY / 1_000_000} MB")
                total += data.size
                if (total > MAX_KMZ_TOTAL) throw VectorImportException("This KMZ unpacks to more than ${MAX_KMZ_TOTAL / 1_000_000} MB")
                val n = e.name
                if (n.lowercase().endsWith(".kml") && (kml == null || n.equals("doc.kml", true))) { kml = data; kmlName = n }
                else images?.put(n.replace('\\', '/'), data)
            }
        }
        val k = kml ?: throw VectorImportException("No .kml file inside this KMZ")
        val base = kmlName.substringBeforeLast('/', "")
        val d = kml(k)
        // overlay hrefs are relative to the KML's folder inside the archive
        return d.copy(overlays = d.overlays.map { o -> if (base.isEmpty() || o.href.contains("://")) o else o.copy(href = "$base/${o.href}") })
    }

    fun kml(bytes: ByteArray): VectorData {
        val f = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            // no external entities or DTDs: imported files are untrusted
            runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
            runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
            isExpandEntityReferences = false
        }
        val doc = try { f.newDocumentBuilder().parse(ByteArrayInputStream(bytes)) } catch (e: Exception) { throw VectorImportException("Not valid KML: ${e.message}") }
        val root = doc.documentElement
        val styles = HashMap<String, Style>(); val maps = HashMap<String, String>()
        all(root, "Style").forEach { s -> s.getAttribute("id").takeIf { it.isNotEmpty() }?.let { styles[it] = style(s) } }
        all(root, "StyleMap").forEach { m ->
            val id = m.getAttribute("id"); if (id.isEmpty()) return@forEach
            children(m, "Pair").firstOrNull { text(it, "key") == "normal" }?.let { p -> text(p, "styleUrl")?.let { maps[id] = it.removePrefix("#") } }
        }
        fun resolve(url: String?): Style? { val id = url?.substringAfter('#') ?: return null; return styles[maps[id] ?: id] ?: styles[id] }

        val feats = ArrayList<VFeature>(); val overlays = ArrayList<ImageOverlay>(); val warn = LinkedHashSet<String>()
        var badCoords = 0
        fun walk(e: Element, folder: String?) {
            for (c in children(e)) when (c.localName) {
                "Document", "Folder" -> walk(c, listOfNotNull(folder, text(c, "name")).joinToString(" / ").ifEmpty { null })
                "Placemark" -> {
                    val st = children(c, "Style").firstOrNull()?.let { style(it) } ?: resolve(text(c, "styleUrl"))
                    val name = text(c, "name"); val desc = text(c, "description")
                    fun add(kind: GeomKind, parts: List<List<DoubleArray>>) {
                        if (parts.isEmpty() || parts.any { it.isEmpty() }) { badCoords++; return }
                        feats += VFeature(kind, parts, name, desc, folder,
                            stroke = if (kind == GeomKind.POINT) st?.icon else st?.line, fill = if (kind == GeomKind.POLYGON) st?.poly else null, widthPx = st?.width)
                    }
                    fun geom(g: Element) { when (g.localName) {
                        "Point" -> coords(text(g, "coordinates")).let { if (it.size == 1) add(GeomKind.POINT, listOf(it)) else badCoords++ }
                        "LineString", "LinearRing" -> coords(text(g, "coordinates")).let { if (it.size >= 2) add(GeomKind.LINE, listOf(it)) else badCoords++ }
                        "Polygon" -> {
                            val outer = children(g, "outerBoundaryIs").flatMap { children(it, "LinearRing") }.map { coords(text(it, "coordinates")) }
                            val inner = children(g, "innerBoundaryIs").flatMap { children(it, "LinearRing") }.map { coords(text(it, "coordinates")) }
                            if (outer.size == 1 && outer[0].size >= 4) add(GeomKind.POLYGON, outer + inner.filter { it.size >= 4 }) else badCoords++
                        }
                        "MultiGeometry" -> children(g).forEach { geom(it) }
                        "Track" -> {   // gx:Track: <gx:coord>lon lat alt</gx:coord>
                            val pts = children(g, "coord").mapNotNull { it.textContent.trim().split(Regex("\\s+")).let { p -> parse(p.getOrNull(1), p.getOrNull(0), p.getOrNull(2)) } }
                            if (pts.size >= 2) add(GeomKind.LINE, listOf(pts)) else if (pts.size == 1) add(GeomKind.POINT, listOf(pts))
                        }
                        "MultiTrack" -> children(g, "Track").forEach { geom(it) }
                        "Model" -> warn += "3D models are not shown"
                        else -> {}
                    } }
                    children(c).forEach { geom(it) }
                }
                "GroundOverlay" -> {
                    val href = children(c, "Icon").firstOrNull()?.let { text(it, "href") }
                    val box = children(c, "LatLonBox").firstOrNull()
                    val quad = children(c, "LatLonQuad").firstOrNull()
                    when {
                        href == null -> warn += "A ground overlay has no image and was skipped"
                        href.startsWith("http", true) -> warn += "Ground overlay \"${text(c, "name") ?: href}\" links to an online image and was skipped (offline only)"
                        quad != null -> {
                            val q = coords(text(quad, "coordinates"))   // KML order: BL, BR, TR, TL
                            if (q.size == 4) overlays += ImageOverlay(text(c, "name"), href, listOf(q[3], q[2], q[1], q[0]).map { it[0] to it[1] }) else warn += "A ground overlay has a malformed corner list"
                        }
                        box != null -> {
                            val n = text(box, "north")?.toDoubleOrNull(); val s = text(box, "south")?.toDoubleOrNull()
                            val e = text(box, "east")?.toDoubleOrNull(); val w = text(box, "west")?.toDoubleOrNull()
                            val rot = text(box, "rotation")?.toDoubleOrNull() ?: 0.0
                            if (n == null || s == null || e == null || w == null || !valid(n, e) || !valid(s, w)) warn += "A ground overlay has an invalid box"
                            else overlays += ImageOverlay(text(c, "name"), href, rotatedBox(n, s, e, w, rot))
                        }
                        else -> warn += "A ground overlay has no position"
                    }
                }
                "NetworkLink" -> warn += "Network links (online content) are not loaded: \"${text(c, "name") ?: "unnamed"}\""
                "ScreenOverlay", "PhotoOverlay" -> warn += "${c.localName}s are not shown"
                else -> {}
            }
        }
        walk(root, null)
        if (badCoords > 0) warn += "$badCoords feature(s) had missing or out-of-range coordinates and were skipped"
        if (feats.isEmpty() && overlays.isEmpty()) throw VectorImportException("No placemarks or overlays found" + if (warn.isNotEmpty()) " (${warn.joinToString("; ")})" else "")
        return VectorData(feats, overlays, warn.toList())
    }

    /** LatLonBox with rotation (degrees counter-clockwise about the centre) -> TL, TR, BR, BL. Rotation is applied in a local metric frame. */
    fun rotatedBox(n: Double, s: Double, e: Double, w: Double, rotDeg: Double): List<Pair<Double, Double>> {
        val cLat = (n + s) / 2; val cLon = (e + w) / 2
        val k = kotlin.math.cos(Math.toRadians(cLat))
        val a = Math.toRadians(rotDeg)
        return listOf(w to n, e to n, e to s, w to s).map { (lon, lat) ->
            val x = (lon - cLon) * k; val y = lat - cLat
            val xr = x * kotlin.math.cos(a) - y * kotlin.math.sin(a); val yr = x * kotlin.math.sin(a) + y * kotlin.math.cos(a)
            (cLat + yr) to (cLon + xr / k)
        }
    }

    private class Style(val line: Int?, val poly: Int?, val icon: Int?, val width: Double?)
    private fun style(s: Element): Style {
        fun col(tag: String) = children(s, tag).firstOrNull()?.let { text(it, "color") }?.let { kmlColour(it) }
        val polyFill = children(s, "PolyStyle").firstOrNull()?.let { p -> if (text(p, "fill") == "0") 0 else text(p, "color")?.let { kmlColour(it) } }
        return Style(col("LineStyle"), polyFill, col("IconStyle"), children(s, "LineStyle").firstOrNull()?.let { text(it, "width")?.toDoubleOrNull() })
    }

    /** KML aabbggrr -> ARGB. */
    fun kmlColour(s: String): Int? {
        val h = s.trim().removePrefix("#"); if (h.length != 8) return null
        val v = h.toLongOrNull(16) ?: return null
        val a = (v shr 24) and 0xFF; val b = (v shr 16) and 0xFF; val g = (v shr 8) and 0xFF; val r = v and 0xFF
        return ((a shl 24) or (r shl 16) or (g shl 8) or b).toInt()
    }

    private fun parse(lat: String?, lon: String?, alt: String?): DoubleArray? {
        val la = lat?.toDoubleOrNull() ?: return null; val lo = lon?.toDoubleOrNull() ?: return null
        if (!valid(la, lo)) return null
        val a = alt?.toDoubleOrNull()
        return if (a != null) doubleArrayOf(la, lo, a) else doubleArrayOf(la, lo)
    }

    /** "lon,lat[,alt] lon,lat ..." -> list; an invalid tuple invalidates the whole geometry (returns empty) rather than silently bending it. */
    private fun coords(t: String?): List<DoubleArray> {
        if (t.isNullOrBlank()) return emptyList()
        val out = ArrayList<DoubleArray>()
        for (tok in t.trim().split(Regex("\\s+"))) {
            if (tok.isEmpty()) continue
            val p = tok.split(',')
            out += parse(p.getOrNull(1), p.getOrNull(0), p.getOrNull(2)) ?: return emptyList()
        }
        return out
    }

    private fun children(e: Element, local: String? = null): List<Element> {
        val out = ArrayList<Element>(); var n: Node? = e.firstChild
        while (n != null) { if (n is Element && (local == null || n.localName == local)) out += n; n = n.nextSibling }
        return out
    }
    private fun all(e: Element, local: String): List<Element> {
        val nl = e.getElementsByTagNameNS("*", local); return (0 until nl.length).map { nl.item(it) as Element }
    }
    private fun text(e: Element, local: String) = children(e, local).firstOrNull()?.textContent?.trim()?.takeIf { it.isNotEmpty() }

    // ---------------------------------------------------------------- GPX
    fun gpx(bytes: ByteArray): VectorData {
        val f = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true; runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) } }
        val root = try { f.newDocumentBuilder().parse(ByteArrayInputStream(bytes)).documentElement } catch (e: Exception) { throw VectorImportException("Not valid GPX: ${e.message}") }
        val feats = ArrayList<VFeature>(); var bad = 0
        fun pt(e: Element) = parse(e.getAttribute("lat"), e.getAttribute("lon"), text(e, "ele"))
        all(root, "wpt").forEach { w -> pt(w)?.let { feats += VFeature(GeomKind.POINT, listOf(listOf(it)), text(w, "name"), text(w, "desc"), "Waypoints") } ?: bad++ }
        all(root, "rte").forEach { r -> val p = children(r, "rtept").mapNotNull { pt(it) }; if (p.size >= 2) feats += VFeature(GeomKind.LINE, listOf(p), text(r, "name"), text(r, "desc"), "Routes") else bad++ }
        all(root, "trk").forEach { t ->
            children(t, "trkseg").forEach { s -> val p = children(s, "trkpt").mapNotNull { pt(it) }; if (p.size >= 2) feats += VFeature(GeomKind.LINE, listOf(p), text(t, "name"), text(t, "desc"), "Tracks") else if (p.isNotEmpty()) bad++ }
        }
        if (feats.isEmpty()) throw VectorImportException("No waypoints, routes or tracks found in this GPX")
        return VectorData(feats, emptyList(), if (bad > 0) listOf("$bad item(s) without valid coordinates were skipped") else emptyList())
    }

    // ---------------------------------------------------------------- GeoJSON
    fun geoJson(bytes: ByteArray): VectorData {
        val root = try { Json.parseToJsonElement(bytes.toString(Charsets.UTF_8)).jsonObject } catch (e: Exception) { throw VectorImportException("Not valid GeoJSON: ${e.message}") }
        (root["crs"] as? JsonObject)?.let { crs ->
            val name = crs["properties"]?.jsonObject?.get("name")?.jsonPrimitive?.contentOrNull.orEmpty()
            if (!(name.contains("4326") || name.contains("CRS84") || name.contains("4269"))) throw VectorImportException("GeoJSON in $name is not supported: export it as WGS84 longitude/latitude (EPSG:4326)")
        }
        val feats = ArrayList<VFeature>()
        fun pos(a: JsonElement): DoubleArray {
            val arr = a.jsonArray; val lon = arr[0].jsonPrimitive.double; val lat = arr[1].jsonPrimitive.double
            if (!valid(lat, lon)) throw VectorImportException("Coordinate [$lon, $lat] is not longitude/latitude: the file looks projected. Export it as WGS84 (EPSG:4326)")
            return if (arr.size > 2) doubleArrayOf(lat, lon, arr[2].jsonPrimitive.double) else doubleArrayOf(lat, lon)
        }
        fun line(a: JsonElement) = a.jsonArray.map { pos(it) }
        fun add(geom: JsonObject?, props: JsonObject?) {
            geom ?: return
            val name = props?.let { p -> listOf("name", "title", "Name").firstNotNullOfOrNull { (p[it] as? JsonPrimitive)?.contentOrNull } }
            val desc = props?.let { p -> listOf("description", "desc", "notes").firstNotNullOfOrNull { (p[it] as? JsonPrimitive)?.contentOrNull } }
            val type = geom["type"]?.jsonPrimitive?.content
            if (type == "GeometryCollection") { geom["geometries"]?.jsonArray?.forEach { add(it.jsonObject, props) }; return }
            if (type !in listOf("Point", "MultiPoint", "LineString", "MultiLineString", "Polygon", "MultiPolygon")) return
            val c = geom["coordinates"] ?: throw VectorImportException("A $type geometry has no coordinates")
            try {
                when (type) {
                    "Point" -> feats += VFeature(GeomKind.POINT, listOf(listOf(pos(c))), name, desc, null)
                    "MultiPoint" -> c.jsonArray.forEach { feats += VFeature(GeomKind.POINT, listOf(listOf(pos(it))), name, desc, null) }
                    "LineString" -> feats += VFeature(GeomKind.LINE, listOf(line(c)), name, desc, null)
                    "MultiLineString" -> c.jsonArray.forEach { feats += VFeature(GeomKind.LINE, listOf(line(it)), name, desc, null) }
                    "Polygon" -> feats += VFeature(GeomKind.POLYGON, c.jsonArray.map { line(it) }, name, desc, null)
                    "MultiPolygon" -> c.jsonArray.forEach { p -> feats += VFeature(GeomKind.POLYGON, p.jsonArray.map { line(it) }, name, desc, null) }
                }
            } catch (e: VectorImportException) { throw e }
            catch (e: Exception) { throw VectorImportException("A $type geometry has malformed coordinates (${e.javaClass.simpleName})") }
        }
        when (root["type"]?.jsonPrimitive?.content) {
            "FeatureCollection" -> root["features"]?.jsonArray?.forEach { f -> val o = f.jsonObject; add(o["geometry"] as? JsonObject, o["properties"] as? JsonObject) }
            "Feature" -> add(root["geometry"] as? JsonObject, root["properties"] as? JsonObject)
            else -> add(root, null)
        }
        if (feats.isEmpty()) throw VectorImportException("No features found in this GeoJSON")
        return VectorData(feats, emptyList(), emptyList())
    }

    // ---------------------------------------------------------------- output for the map
    private fun hex(argb: Int) = String.format("#%06X", argb and 0xFFFFFF)
    private fun jstr(s: String?) = if (s == null) "null" else buildString { append('"'); for (ch in s) when (ch) { '"' -> append("\\\""); '\\' -> append("\\\\"); '\n' -> append("\\n"); '\r' -> {}; '\t' -> append(' '); else -> if (ch < ' ') append(' ') else append(ch) }; append('"') }

    /** GeoJSON FeatureCollection for MapLibre: properties carry name and the source colours (as #rrggbb plus separate opacity). */
    fun toMapGeoJson(features: List<VFeature>, idPrefix: String): String = buildString {
        append("{\"type\":\"FeatureCollection\",\"features\":[")
        features.forEachIndexed { i, f ->
            if (i > 0) append(',')
            fun c(p: DoubleArray) = "[${p[1]},${p[0]}]"
            val geom = when (f.kind) {
                GeomKind.POINT -> "{\"type\":\"Point\",\"coordinates\":${c(f.parts[0][0])}}"
                GeomKind.LINE -> "{\"type\":\"LineString\",\"coordinates\":[${f.parts[0].joinToString(",") { c(it) }}]}"
                GeomKind.POLYGON -> "{\"type\":\"Polygon\",\"coordinates\":[${f.parts.joinToString(",") { r -> "[" + r.joinToString(",") { c(it) } + "]" }}]}"
            }
            append("{\"type\":\"Feature\",\"geometry\":$geom,\"properties\":{\"id\":\"$idPrefix$i\",\"kind\":\"${f.kind.name.lowercase()}\",\"name\":${jstr(f.name)}")
            f.stroke?.let { append(",\"stroke\":\"${hex(it)}\",\"strokeOpacity\":${((it ushr 24) and 0xFF) / 255.0}") }
            f.fill?.let { append(",\"fill\":\"${hex(it)}\",\"fillOpacity\":${((it ushr 24) and 0xFF) / 255.0}") }
            f.widthPx?.let { append(",\"width\":$it") }
            append("}}")
        }
        append("]}")
    }
}
