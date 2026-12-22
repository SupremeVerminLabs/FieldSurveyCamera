package com.fieldsurvey.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.util.UUID

/** A pointer to a historical record, such as a map sheet or a report. Free text; the link is optional and never fetched. */
data class FeatureRef(val text: String, val url: String? = null)

/**
 * Something photographed repeatedly: a site, mine portal, structure. A feature holds only what the photos cannot: a stable id, a name, a
 * description, notes, an optional position and references. Photos, dates and measurements stay in each photo's sidecar and are derived, never copied.
 */
data class Feature(
    val id: String, val name: String,
    val description: String? = null, val project: String? = null,
    val latitude: Double? = null, val longitude: Double? = null, val altitudeMslM: Double? = null,
    val createdUtcIso: String? = null, val notes: String? = null,
    val references: List<FeatureRef> = emptyList(),
    /** Saved multi-photo position estimates (design 8.1). Optional and additive: absent in older files. */
    val estimates: List<StoredReconcile> = emptyList(),
    /** Mine site form (opening type, direction, size, condition, hazards, access); null when never filled in. Additive. */
    val mineSite: MineSite? = null,
)

object FeatureJson {
    fun encode(fs: List<Feature>): String = JsonArray(fs.map { f ->
        fun s(v: String?) = v?.let { JsonPrimitive(it) } ?: JsonNull
        fun d(v: Double?) = if (v == null || !v.isFinite()) JsonNull else JsonPrimitive(v)
        JsonObject(linkedMapOf("id" to JsonPrimitive(f.id), "name" to JsonPrimitive(f.name), "description" to s(f.description), "project" to s(f.project),
            "latitude" to d(f.latitude), "longitude" to d(f.longitude), "altitude_msl_m" to d(f.altitudeMslM),
            "created_utc_iso" to s(f.createdUtcIso), "notes" to s(f.notes),
            "references" to JsonArray(f.references.map { JsonObject(linkedMapOf("text" to JsonPrimitive(it.text), "url" to s(it.url))) }))).let { base ->
            // the key is written only when there is something to store, so files without estimates are byte-for-byte what they were
            val withEst = if (f.estimates.isEmpty()) base else JsonObject(base + ("estimates" to JsonArray(f.estimates.map { ReconcileJson.encode(it) })))
            f.mineSite?.takeIf { !it.isEmpty }?.let { JsonObject(withEst + ("mine_site" to MineSites.encode(it))) } ?: withEst
        }
    }).toString()

    /** Tolerant: unknown keys ignored, entries without an id or name skipped, never throws. Duplicate ids keep the first. */
    fun decode(text: String): List<Feature> {
        val arr = try { Json.parseToJsonElement(text) as? JsonArray } catch (e: Exception) { null } ?: return emptyList()
        val seen = HashSet<String>()
        return arr.mapNotNull { e ->
            val o = e as? JsonObject ?: return@mapNotNull null
            fun str(k: String) = (o[k] as? JsonPrimitive)?.contentOrNull
            fun dbl(k: String) = str(k)?.toDoubleOrNull()?.takeIf { it.isFinite() }
            val id = str("id")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val name = str("name")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            if (!seen.add(id)) return@mapNotNull null
            val refs = (o["references"] as? JsonArray)?.mapNotNull { r ->
                val ro = r as? JsonObject ?: return@mapNotNull null
                val t = (ro["text"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                FeatureRef(t, (ro["url"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() })
            } ?: emptyList()
            val est = (o["estimates"] as? JsonArray)?.mapNotNull { (it as? JsonObject)?.let { x -> ReconcileJson.decode(x) } } ?: emptyList()
            val site = (o["mine_site"] as? JsonObject)?.let { MineSites.decode(it) }?.takeIf { !it.isEmpty }
            Feature(id, name, str("description"), str("project"), dbl("latitude"), dbl("longitude"), dbl("altitude_msl_m"), str("created_utc_iso"), str("notes"), refs, est, site)
        }
    }
}

/** One calendar day (local to where the photos were taken) of photos of a feature. */
data class FeatureVisit(val date: String, val photos: List<CaptureRecord>)

data class FeatureSummary(val photoCount: Int, val visitCount: Int, val firstDate: String?, val lastDate: String?, val repeatPhotoCount: Int)

object Features {
    fun newId(): String = "feat-" + UUID.randomUUID().toString().replace("-", "").take(12)

    /** A new feature with a trimmed, non-blank name; null when the name is blank. */
    fun create(name: String, createdUtcIso: String, description: String? = null, project: String? = null,
               latitude: Double? = null, longitude: Double? = null, altitudeMslM: Double? = null): Feature? {
        val n = name.trim().takeIf { it.isNotEmpty() } ?: return null
        return Feature(newId(), n, description?.trim()?.ifEmpty { null }, project?.trim()?.ifEmpty { null }, latitude, longitude, altitudeMslM, createdUtcIso)
    }

    /** Assigning changes only the user section: measurements and corrections are untouched. One feature per photo. */
    fun assign(r: CaptureRecord, f: Feature): CaptureRecord = r.copy(user = r.user.copy(featureId = f.id, featureName = f.name))
    fun unassign(r: CaptureRecord): CaptureRecord = r.copy(user = r.user.copy(featureId = null, featureName = null))

    fun photosOf(featureId: String, records: List<CaptureRecord>): List<CaptureRecord> =
        records.filter { it.user.featureId == featureId }.sortedWith(compareBy({ it.time.epochMs }, { it.captureId }))

    /** Photos grouped by local calendar day, oldest day first. A visit is only the day; the app invents no other grouping. */
    fun visits(photos: List<CaptureRecord>): List<FeatureVisit> =
        photos.sortedBy { it.time.epochMs }.groupBy { it.time.localIso.take(10) }.map { (d, ps) -> FeatureVisit(d, ps) }.sortedBy { it.date }

    fun summary(photos: List<CaptureRecord>): FeatureSummary {
        val v = visits(photos)
        return FeatureSummary(photos.size, v.size, v.firstOrNull()?.date, v.lastOrNull()?.date, photos.count { it.repeat != null })
    }

    /** CALCULATED mean position of the feature's photos that have one; null when none. Shown only when the feature has no position of its own. */
    fun photoCentroid(photos: List<CaptureRecord>): Pair<Double, Double>? {
        val pts = photos.mapNotNull { r -> val la = r.location.latitude; val lo = r.location.longitude; if (la != null && lo != null) la to lo else null }
        if (pts.isEmpty()) return null
        return pts.map { it.first }.average() to pts.map { it.second }.average()
    }

    /** Features referenced by photos but missing from [known]: rebuilt from the name snapshots so a lost features.json costs only descriptions and references. */
    fun recoverMissing(records: List<CaptureRecord>, known: List<Feature>): List<Feature> {
        val have = known.map { it.id }.toSet()
        return records.filter { it.user.featureId != null && it.user.featureId !in have }
            .groupBy { it.user.featureId!! }
            .map { (id, ps) -> Feature(id, ps.firstNotNullOfOrNull { it.user.featureName?.takeIf { n -> n.isNotBlank() } } ?: "Recovered feature", project = ps.firstNotNullOfOrNull { it.user.project }) }
    }

    /** Removes the feature; its photos keep their reference until [unassign] is applied, so deleting a feature never deletes photos. */
    fun withoutFeature(fs: List<Feature>, id: String): List<Feature> = fs.filterNot { it.id == id }
    fun renamed(fs: List<Feature>, id: String, newName: String): List<Feature> {
        val n = newName.trim().takeIf { it.isNotEmpty() } ?: return fs
        return fs.map { if (it.id == id) it.copy(name = n) else it }
    }
}
