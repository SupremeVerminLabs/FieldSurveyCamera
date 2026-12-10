package com.fieldsurvey.core

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlin.math.abs

/**
 * A saved multi-photo position estimate (design 8.1): the result plus a snapshot of every input as it was, so it can be checked later
 * even if the photos are edited. Stored under its feature as `estimates[]`. ESTIMATED; it never overwrites a photo's own measurements.
 */
data class StoredReconcile(
    val id: String,
    val savedUtcIso: String,
    val estimate: ReconcileEstimate,
    val overrides: ReconcileOverrides = ReconcileOverrides(),
    val appVersion: String? = null,
)

object ReconcileJson {
    private fun s(v: String?) = v?.let { JsonPrimitive(it) } ?: JsonNull
    private fun d(v: Double?) = if (v == null || !v.isFinite()) JsonNull else JsonPrimitive(v)
    private fun obj(vararg p: Pair<String, kotlinx.serialization.json.JsonElement>) = JsonObject(linkedMapOf(*p))

    fun encode(r: StoredReconcile): JsonObject {
        val e = r.estimate
        return obj(
            "kind" to JsonPrimitive("reconcile"), "id" to JsonPrimitive(r.id), "saved_utc_iso" to JsonPrimitive(r.savedUtcIso), "app_version" to s(r.appVersion),
            "model_version" to JsonPrimitive(e.modelVersion), "computed_utc_iso" to s(e.computedUtcIso),
            "latitude" to d(e.latitude), "longitude" to d(e.longitude),
            "cov_ee_m2" to d(e.covEE), "cov_en_m2" to d(e.covEN), "cov_nn_m2" to d(e.covNN),
            "chi2" to d(e.chi2), "dof" to JsonPrimitive(e.dof), "inflation" to d(e.inflation),
            "stations" to JsonPrimitive(e.stations), "median_range_m" to d(e.medianRangeM),
            "feature_size" to JsonPrimitive(e.featureSize.name), "defaults_used" to JsonPrimitive(e.defaultsUsed),
            "flags" to JsonArray(e.flags.map { JsonPrimitive(it.name) }),
            "parameters" to JsonObject(e.parameters.mapValues { d(it.value) }),
            "budget" to JsonArray(e.budget.map { t ->
                obj("name" to JsonPrimitive(t.name), "reducible" to JsonPrimitive(t.reducibleByMorePhotos), "cov_ee_m2" to d(t.covEE), "cov_en_m2" to d(t.covEN), "cov_nn_m2" to d(t.covNN),
                    "shift_east_m" to d(t.shiftEastM), "shift_north_m" to d(t.shiftNorthM))
            }),
            "overrides" to obj(
                "excluded" to JsonObject(r.overrides.excluded.mapValues { JsonPrimitive(it.value) }),
                "include_last_known" to JsonArray(r.overrides.includeLastKnown.map { JsonPrimitive(it) }),
                "include_abnormal" to JsonArray(r.overrides.includeAbnormal.map { JsonPrimitive(it) }),
            ),
            "inputs" to JsonArray(e.inputs.map { i ->
                val o = i.observation
                obj("capture_id" to JsonPrimitive(o.id), "filename" to JsonPrimitive(o.filename), "latitude" to d(o.latitude), "longitude" to d(o.longitude),
                    "position_sigma_m" to d(o.positionSigmaM), "bearing_true_deg" to d(o.bearingTrueDeg),
                    "bearing_random_deg" to d(o.bearing.randomDeg), "bearing_shared_deg" to d(o.bearing.sharedDeg), "bearing_sigma_measured" to JsonPrimitive(o.bearing.measured),
                    "device_group" to s(o.deviceGroup), "device_label" to JsonPrimitive(o.deviceLabel), "last_known_location" to JsonPrimitive(o.lastKnownLocation),
                    "magnetic_band" to JsonPrimitive(o.magneticBand.name), "accuracy_label" to s(o.accuracyLabel), "epoch_id" to s(o.epochId),
                    "elevation_deg" to d(o.elevationDeg), "station_msl_m" to d(o.stationMslM), "altitude_sigma_m" to d(o.altitudeSigmaM),
                    "station" to (i.station?.let { JsonPrimitive(it) } ?: JsonNull), "random_sigma_deg" to d(i.randomSigmaDeg), "shared_sigma_deg" to d(i.sharedSigmaDeg),
                    "position_sigma_used_m" to d(i.positionSigmaUsedM), "residual_deg" to d(i.residualDeg), "normalized_residual" to d(i.normalizedResidual),
                    "included" to JsonPrimitive(i.included), "exclusion_reason" to s(i.exclusion?.reason), "excluded_by_user" to (i.exclusion?.let { JsonPrimitive(it.byUser) } ?: JsonNull))
            }),
        ).let { base -> e.height?.let { h -> JsonObject(base + ("height" to encodeHeight(h))) } ?: e.heightNote?.let { JsonObject(base + ("height_note" to JsonPrimitive(it))) } ?: base }
    }

    private fun encodeHeight(h: ReconcileHeight) = obj(
        "height_msl_m" to d(h.heightMslM), "sigma_m" to d(h.sigmaM), "confidence_level" to JsonPrimitive("1 sigma, about 68%"),
        "budget" to JsonArray(h.budget.map { obj("name" to JsonPrimitive(it.name), "sigma_m" to d(it.sigmaM), "shared_with" to JsonPrimitive(it.sharedWith), "note" to s(it.note)) }),
        "inputs" to JsonArray(h.inputs.map { obj("capture_id" to JsonPrimitive(it.id), "filename" to JsonPrimitive(it.filename), "height_msl_m" to d(it.heightMslM),
            "range_m" to d(it.rangeM), "elevation_deg" to d(it.elevationDeg), "station_msl_m" to d(it.stationMslM), "residual_m" to d(it.residualM), "expected_sigma_m" to d(it.expectedSigmaM)) }),
        "flags" to JsonArray(h.flags.map { JsonPrimitive(it) }),
        "assumptions" to JsonArray(h.assumptions.map { JsonPrimitive(it) }),
    )

    private fun decodeHeight(o: JsonObject?): ReconcileHeight? {
        o ?: return null
        fun str(x: JsonObject, k: String) = (x[k] as? JsonPrimitive)?.contentOrNull
        fun dbl(x: JsonObject, k: String) = (x[k] as? JsonPrimitive)?.doubleOrNull?.takeIf { it.isFinite() }
        return ReconcileHeight(
            heightMslM = dbl(o, "height_msl_m") ?: return null, sigmaM = dbl(o, "sigma_m") ?: return null,
            budget = (o["budget"] as? JsonArray)?.mapNotNull { el -> (el as? JsonObject)?.let { x ->
                HeightBudgetTerm(str(x, "name") ?: return@mapNotNull null, dbl(x, "sigma_m") ?: return@mapNotNull null, str(x, "shared_with") ?: "", str(x, "note")) } } ?: emptyList(),
            inputs = (o["inputs"] as? JsonArray)?.mapNotNull { el -> (el as? JsonObject)?.let { x ->
                ReconcileHeightInput(str(x, "capture_id") ?: return@mapNotNull null, str(x, "filename") ?: "", dbl(x, "height_msl_m") ?: return@mapNotNull null,
                    dbl(x, "range_m") ?: 0.0, dbl(x, "elevation_deg") ?: 0.0, dbl(x, "station_msl_m") ?: 0.0, dbl(x, "residual_m") ?: 0.0, dbl(x, "expected_sigma_m") ?: 0.0) } } ?: emptyList(),
            flags = (o["flags"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: emptyList(),
            assumptions = (o["assumptions"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: emptyList(),
        )
    }

    /** Tolerant: a malformed entry returns null (the caller skips it); unknown keys are ignored. */
    fun decode(o: JsonObject): StoredReconcile? {
        fun str(x: JsonObject, k: String) = (x[k] as? JsonPrimitive)?.contentOrNull
        fun dbl(x: JsonObject, k: String) = (x[k] as? JsonPrimitive)?.doubleOrNull?.takeIf { it.isFinite() }
        fun bool(x: JsonObject, k: String) = (x[k] as? JsonPrimitive)?.booleanOrNull
        fun int(x: JsonObject, k: String) = (x[k] as? JsonPrimitive)?.intOrNull
        if (str(o, "kind") != "reconcile") return null
        val id = str(o, "id") ?: return null
        val lat = dbl(o, "latitude") ?: return null; val lon = dbl(o, "longitude") ?: return null
        val ee = dbl(o, "cov_ee_m2") ?: return null; val en = dbl(o, "cov_en_m2") ?: return null; val nn = dbl(o, "cov_nn_m2") ?: return null
        val size = FeatureSize.values().firstOrNull { it.name == str(o, "feature_size") } ?: return null
        val inputs = (o["inputs"] as? JsonArray)?.map { el ->
            val x = el as? JsonObject ?: return null
            val obs = ReconcileObservation(
                id = str(x, "capture_id") ?: return null, filename = str(x, "filename") ?: "",
                latitude = dbl(x, "latitude") ?: return null, longitude = dbl(x, "longitude") ?: return null,
                positionSigmaM = dbl(x, "position_sigma_m"), bearingTrueDeg = dbl(x, "bearing_true_deg") ?: return null,
                bearing = BearingSigma(dbl(x, "bearing_random_deg") ?: return null, dbl(x, "bearing_shared_deg") ?: return null, bool(x, "bearing_sigma_measured") ?: false),
                deviceGroup = str(x, "device_group"), deviceLabel = str(x, "device_label") ?: "unknown phone",
                lastKnownLocation = bool(x, "last_known_location") ?: false,
                magneticBand = MagneticBand.values().firstOrNull { it.name == str(x, "magnetic_band") } ?: MagneticBand.NOT_MEASURED,
                accuracyLabel = str(x, "accuracy_label"), epochId = str(x, "epoch_id"),
                elevationDeg = dbl(x, "elevation_deg"), stationMslM = dbl(x, "station_msl_m"), altitudeSigmaM = dbl(x, "altitude_sigma_m"),
            )
            val reason = str(x, "exclusion_reason")
            ReconcileInput(obs, int(x, "station"), dbl(x, "random_sigma_deg") ?: 0.0, dbl(x, "shared_sigma_deg") ?: 0.0, dbl(x, "position_sigma_used_m"),
                dbl(x, "residual_deg"), dbl(x, "normalized_residual"), reason?.let { Exclusion(it, bool(x, "excluded_by_user") ?: false) })
        } ?: return null
        val budget = (o["budget"] as? JsonArray)?.mapNotNull { el ->
            val x = el as? JsonObject ?: return@mapNotNull null
            BudgetTerm(str(x, "name") ?: return@mapNotNull null, bool(x, "reducible") ?: false, dbl(x, "cov_ee_m2") ?: return@mapNotNull null,
                dbl(x, "cov_en_m2") ?: return@mapNotNull null, dbl(x, "cov_nn_m2") ?: return@mapNotNull null, dbl(x, "shift_east_m"), dbl(x, "shift_north_m"))
        } ?: emptyList()
        val flags = (o["flags"] as? JsonArray)?.mapNotNull { f -> ReconcileFlag.values().firstOrNull { it.name == (f as? JsonPrimitive)?.contentOrNull } }?.toSet() ?: emptySet()
        val params = (o["parameters"] as? JsonObject)?.mapNotNull { (k, v) -> (v as? JsonPrimitive)?.doubleOrNull?.let { k to it } }?.toMap() ?: emptyMap()
        val ov = o["overrides"] as? JsonObject
        val overrides = ReconcileOverrides(
            excluded = (ov?.get("excluded") as? JsonObject)?.mapNotNull { (k, v) -> (v as? JsonPrimitive)?.contentOrNull?.let { k to it } }?.toMap() ?: emptyMap(),
            includeLastKnown = (ov?.get("include_last_known") as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }?.toSet() ?: emptySet(),
            includeAbnormal = (ov?.get("include_abnormal") as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }?.toSet() ?: emptySet(),
        )
        val est = ReconcileEstimate(
            modelVersion = str(o, "model_version") ?: "unknown", latitude = lat, longitude = lon, covEE = ee, covEN = en, covNN = nn, budget = budget,
            chi2 = dbl(o, "chi2"), dof = int(o, "dof") ?: 0, inflation = dbl(o, "inflation") ?: 1.0, flags = flags, inputs = inputs,
            stations = int(o, "stations") ?: 0, medianRangeM = dbl(o, "median_range_m") ?: 0.0, featureSize = size, parameters = params,
            defaultsUsed = bool(o, "defaults_used") ?: true, computedUtcIso = str(o, "computed_utc_iso"),
            height = decodeHeight(o["height"] as? JsonObject), heightNote = str(o, "height_note"),
        )
        return StoredReconcile(id, str(o, "saved_utc_iso") ?: "", est, overrides, str(o, "app_version"))
    }
}

/** Result of comparing a saved estimate with the photos as they are now. An empty [reasons] list means every input photo is unchanged. */
data class ReconcileStaleness(val reasons: List<String>, val newPhotoCount: Int) {
    val isStale: Boolean get() = reasons.isNotEmpty()
}

object ReconcileStale {
    private const val ANGLE_EPS = 1e-6
    private const val POS_EPS = 1e-9
    private const val SIGMA_EPS = 1e-9

    private fun near(a: Double?, b: Double?, eps: Double) = if (a == null || b == null) a == b else abs(a - b) <= eps

    /**
     * Compares the numbers the estimate used with the same numbers rebuilt from today's record. The height inputs are compared only when the
     * estimate has a height ([withHeight]): an estimate saved before heights existed must not turn stale just because they are now read.
     */
    fun same(a: ReconcileObservation, b: ReconcileObservation, withHeight: Boolean = false): Boolean =
        (!withHeight || (near(a.elevationDeg, b.elevationDeg, ANGLE_EPS) && near(a.stationMslM, b.stationMslM, POS_EPS) && near(a.altitudeSigmaM, b.altitudeSigmaM, SIGMA_EPS))) &&
        near(a.latitude, b.latitude, POS_EPS) && near(a.longitude, b.longitude, POS_EPS) && near(a.positionSigmaM, b.positionSigmaM, SIGMA_EPS) &&
            near(a.bearingTrueDeg, b.bearingTrueDeg, ANGLE_EPS) && near(a.bearing.randomDeg, b.bearing.randomDeg, SIGMA_EPS) && near(a.bearing.sharedDeg, b.bearing.sharedDeg, SIGMA_EPS) &&
            a.deviceGroup == b.deviceGroup && a.epochId == b.epochId && a.lastKnownLocation == b.lastKnownLocation && a.magneticBand == b.magneticBand

    /**
     * [featurePhotos] are the feature's photos now. A saved result is stale when any of its input photos is gone, has changed position,
     * corrected bearing, accuracy or calibration, or has become usable or unusable. Photos added later do not make it stale: they are counted.
     */
    fun check(saved: StoredReconcile, featurePhotos: List<CaptureRecord>): ReconcileStaleness {
        val byId = featurePhotos.associateBy { it.captureId }
        val reasons = ArrayList<String>()
        for (i in saved.estimate.inputs) {
            val name = i.observation.filename.ifBlank { i.observation.id }
            val rec = byId[i.observation.id]
            if (rec == null) { reasons += "$name is no longer in this feature (moved or deleted)"; continue }
            val (now, why) = Reconcile.inputOf(rec)
            if (now == null) {
                if (i.exclusion?.reason != why) reasons += "$name can no longer be used: ${why ?: "unknown reason"}"
            } else if (!same(i.observation, now, saved.estimate.height != null)) reasons += "$name changed since this estimate (position, bearing, elevation, altitude, accuracy or calibration)"
        }
        val used = saved.estimate.inputs.map { it.observation.id }.toSet()
        return ReconcileStaleness(reasons, featurePhotos.count { it.captureId !in used })
    }
}
