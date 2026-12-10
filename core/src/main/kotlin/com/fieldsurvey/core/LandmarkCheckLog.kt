package com.fieldsurvey.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.util.UUID
import kotlin.math.sqrt

/**
 * One landmark compass check, kept whether or not its offset was applied. Several checks at different places give the shared compass offset (their
 * mean) and how stable it is; their scatter is the only honest basis for replacing the default compass sigmas (docs/UNCERTAINTY_MODEL_DESIGN.md section 9).
 * The offset is the proposal's measured offset to ADD to raw bearings, exactly as proposed; it is not edited afterwards.
 */
data class LandmarkCheck(
    val id: String,
    val utcIso: String,
    /** Where the phone was (the check position), from the GPS fix used. */
    val latitude: Double, val longitude: Double,
    val markerName: String?,
    val offsetDeg: Double,
    val uncertaintyDeg: Double?,
    val spreadDeg: Double,
    val distanceM: Double,
    val warnings: List<String> = emptyList(),
    /** Magnetic field at the time, when the magnetometer was reading; its band describes field strength only. */
    val magnetic: MagneticEnvironment? = null,
    val device: DeviceInfo? = null,
    /** True when the user applied this offset; [appliedEpochId] is the calibration epoch that application started. */
    val applied: Boolean = false,
    val appliedEpochId: String? = null,
)

/** What a set of checks says so far. Counts and scatter only; it never turns into a sigma until there are enough separate places. */
data class LandmarkCheckSummary(
    val checks: Int, val places: Int,
    val meanOffsetDeg: Double?,
    /** Sample standard deviation of the offsets; null with fewer than 2 checks. */
    val scatterDeg: Double?,
    /** True only with at least [LandmarkChecks.MIN_PLACES_FOR_MEASURED] separate places; below that the defaults stay and are labelled as defaults. */
    val enoughForMeasured: Boolean,
    val text: String,
)

object LandmarkChecks {
    /** Checks closer together than this count as one place (a check repeated at the same spot says nothing new about local disturbance). */
    const val SAME_PLACE_M = 200.0
    const val MIN_PLACES_FOR_MEASURED = 3

    fun newId(): String = "lmk-" + UUID.randomUUID().toString().replace("-", "").take(10)

    fun fromProposal(p: LandmarkProposal, id: String, utcIso: String, latitude: Double, longitude: Double, markerName: String?,
                     magnetic: MagneticEnvironment?, device: DeviceInfo?) =
        LandmarkCheck(id, utcIso, latitude, longitude, markerName, p.headingOffsetDeg, p.uncertaintyDeg, p.spreadDeg, p.distanceM, p.warnings, magnetic, device)

    fun markApplied(log: List<LandmarkCheck>, id: String, epochId: String?): List<LandmarkCheck> =
        log.map { if (it.id == id) it.copy(applied = true, appliedEpochId = epochId) else it }

    /** Checks from one phone (equal [DeviceInfo.key]); checks with no recorded phone are kept apart rather than guessed into any phone. */
    fun forDevice(log: List<LandmarkCheck>, device: DeviceInfo?): List<LandmarkCheck> {
        val k = device?.key ?: return emptyList()
        return log.filter { it.device?.key == k }
    }

    fun summary(checks: List<LandmarkCheck>): LandmarkCheckSummary {
        if (checks.isEmpty()) return LandmarkCheckSummary(0, 0, null, null, false, "No landmark checks yet: compass sigmas are default assumptions")
        val places = ArrayList<LandmarkCheck>()
        for (c in checks) if (places.none { Geo.distanceBearing(it.latitude, it.longitude, c.latitude, c.longitude).first < SAME_PLACE_M }) places += c
        val mean = Angles.normalize180(Angles.circularMean(checks.map { it.offsetDeg }))
        val scatter = if (checks.size >= 2) sqrt(checks.sumOf { val d = Angles.signedDifference(mean, it.offsetDeg); d * d } / (checks.size - 1)) else null
        val enough = places.size >= MIN_PLACES_FOR_MEASURED
        val l = java.util.Locale.ROOT
        val text = buildString {
            append("${checks.size} check${if (checks.size == 1) "" else "s"} at ${places.size} place${if (places.size == 1) "" else "s"}; mean offset ${String.format(l, "%+.1f", mean)}°")
            if (scatter != null) append(", scatter ±${String.format(l, "%.1f", scatter)}°")
            append(if (enough) ". Enough separate places to estimate the compass sigma from them."
                   else ". Fewer than $MIN_PLACES_FOR_MEASURED separate places: compass sigmas stay default assumptions.")
        }
        return LandmarkCheckSummary(checks.size, places.size, mean, scatter, enough, text)
    }
}

object LandmarkCheckJson {
    fun encode(log: List<LandmarkCheck>): String = JsonArray(log.map { c ->
        fun s(v: String?) = v?.let { JsonPrimitive(it) } ?: JsonNull
        fun d(v: Double?) = if (v == null || !v.isFinite()) JsonNull else JsonPrimitive(v)
        JsonObject(linkedMapOf(
            "id" to JsonPrimitive(c.id), "utc_iso" to JsonPrimitive(c.utcIso), "latitude" to JsonPrimitive(c.latitude), "longitude" to JsonPrimitive(c.longitude),
            "marker_name" to s(c.markerName), "offset_deg" to JsonPrimitive(c.offsetDeg), "uncertainty_deg" to d(c.uncertaintyDeg),
            "spread_deg" to JsonPrimitive(c.spreadDeg), "distance_m" to JsonPrimitive(c.distanceM),
            "warnings" to JsonArray(c.warnings.map { JsonPrimitive(it) }),
            "magnetic" to (c.magnetic?.let { m -> JsonObject(linkedMapOf("field_ut" to d(m.fieldUt), "expected_ut" to d(m.expectedUt), "deviation_pct" to d(m.deviationPct), "band" to JsonPrimitive(m.band.name))) } ?: JsonNull),
            "device" to (c.device?.let { DeviceJson.encode(it) } ?: JsonNull),
            "applied" to JsonPrimitive(c.applied), "applied_epoch_id" to s(c.appliedEpochId))) }).toString()

    /** Tolerant: unknown keys ignored, entries missing an id, time, position or offset skipped, never throws. Duplicate ids keep the first. */
    fun decode(text: String): List<LandmarkCheck> {
        val arr = try { Json.parseToJsonElement(text) as? JsonArray } catch (e: Exception) { null } ?: return emptyList()
        val seen = HashSet<String>()
        return arr.mapNotNull { e ->
            val o = e as? JsonObject ?: return@mapNotNull null
            fun str(k: String) = (o[k] as? JsonPrimitive)?.contentOrNull
            fun dbl(k: String) = str(k)?.toDoubleOrNull()?.takeIf { it.isFinite() }
            val id = str("id")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val utc = str("utc_iso") ?: return@mapNotNull null
            val lat = dbl("latitude") ?: return@mapNotNull null; val lon = dbl("longitude") ?: return@mapNotNull null
            val off = dbl("offset_deg") ?: return@mapNotNull null
            if (!seen.add(id)) return@mapNotNull null
            val mag = (o["magnetic"] as? JsonObject)?.let { m ->
                fun md(k: String) = (m[k] as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()?.takeIf { it.isFinite() }
                val band = (m["band"] as? JsonPrimitive)?.contentOrNull?.let { b -> MagneticBand.values().firstOrNull { it.name == b } } ?: MagneticBand.NOT_MEASURED
                MagneticEnvironment(md("field_ut"), null, md("expected_ut"), null, null, md("deviation_pct"), band)
            }
            LandmarkCheck(id, utc, lat, lon, str("marker_name"), off, dbl("uncertainty_deg"), dbl("spread_deg") ?: 0.0, dbl("distance_m") ?: 0.0,
                (o["warnings"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: emptyList(), mag,
                (o["device"] as? JsonObject)?.let { DeviceJson.decode(it) }, (o["applied"] as? JsonPrimitive)?.contentOrNull == "true", str("applied_epoch_id"))
        }
    }
}

object DeviceJson {
    fun encode(d: DeviceInfo): JsonObject = JsonObject(linkedMapOf(
        "manufacturer" to (d.manufacturer?.let { JsonPrimitive(it) } ?: JsonNull), "model" to (d.model?.let { JsonPrimitive(it) } ?: JsonNull),
        "android_sdk" to (d.androidSdk?.let { JsonPrimitive(it) } ?: JsonNull)))

    fun decode(o: JsonObject): DeviceInfo? {
        fun str(k: String) = (o[k] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
        val d = DeviceInfo(str("manufacturer"), str("model"), str("android_sdk")?.toIntOrNull())
        return if (d.key == null) null else d
    }
}
