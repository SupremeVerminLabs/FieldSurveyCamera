package com.fieldsurvey.core

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlin.math.abs
import kotlin.math.roundToLong
import kotlin.math.sqrt
import kotlin.math.tan

/*
 * H2 (docs/UNCERTAINTY_MODEL_DESIGN.md 5.3): the height of a top whose base is hidden, from two spots on one line toward the object.
 * With the farther spot b metres behind the nearer one, and the nearer camera Δ metres higher than the farther one:
 *   top - z_far  = (D + b) tan e_far,   top - z_near = D tan e_near
 *   => D = (b tan e_far - Δ) / (tan e_near - tan e_far),   height above the nearer lens = D tan e_near
 * The baseline is user-entered (a GPS baseline of tens of metres is as uncertain as its length). The compass is used only to check that both
 * photos point the same way. Poorly conditioned when the two angles are close: refused when their difference is not clearly larger than its
 * own uncertainty. ESTIMATED; 1-sigma throughout.
 */

/** One photo's side: the photo inputs, where the top was tapped, and which phone, calibration and lens took it. */
data class TwoSpotPhoto(
    val captureId: String, val filename: String,
    val input: PhotoHeight.Input,
    val topU: Double, val topV: Double,
    /** Phone + calibration epoch: two photos with the same key share their elevation and roll offsets. null = unknown (kept separate). */
    val phoneEpoch: String?,
    /** Phone + camera: two photos with the same key share the field-of-view scale error. */
    val lensKey: String?,
    val bearingTrueDeg: Double?,
)

/** Every threshold and default sigma, recorded with each result. All are DEFAULT ASSUMPTIONS until phone validation. */
data class TwoSpotParameters(
    val tapSigmaPx: Double = 2.0,
    /** Random elevation error per photo (the two photos are separate moments, so this does not cancel). */
    val elevationRandomDeg: Double = 0.2,
    val elevationOffsetDeg: Double = 0.5,
    val rollSigmaDeg: Double = 0.5,
    val fovScaleSigma: Double = 0.02,
    val cameraHeightSigmaM: Double = 0.1,
    /** The two angles must differ by at least this many times the uncertainty of their difference. */
    val minDifferenceOverSigma: Double = 3.0,
    val maxTapElevationDeg: Double = 80.0,
    /** Photos pointing further apart than this get a warning: the spots may not be on one line. */
    val maxBearingDiffDeg: Double = 10.0,
    val edgeFraction: Double = 0.85,
    val roughRelSigma: Double = 0.5,
) {
    fun asMap(): Map<String, Double> = linkedMapOf(
        "tap_sigma_px" to tapSigmaPx, "elevation_random_deg" to elevationRandomDeg, "elevation_offset_deg" to elevationOffsetDeg,
        "roll_sigma_deg" to rollSigmaDeg, "fov_scale_sigma" to fovScaleSigma, "camera_height_sigma_m" to cameraHeightSigmaM,
        "min_difference_over_sigma" to minDifferenceOverSigma, "max_tap_elevation_deg" to maxTapElevationDeg,
        "max_bearing_diff_deg" to maxBearingDiffDeg, "edge_fraction" to edgeFraction, "rough_rel_sigma" to roughRelSigma)
}

/** What was used from one photo, so the result can be checked later even if the photo is edited. */
data class TwoSpotSide(
    val captureId: String, val filename: String, val topU: Double, val topV: Double, val topElevationDeg: Double,
    val cameraElevationDeg: Double, val cameraRollDeg: Double, val horizontalFovDeg: Double, val verticalFovDeg: Double,
)

data class TwoSpotEstimate(
    val modelVersion: String,
    val computedUtcIso: String?,
    val label: String?,
    /** Height of the top above the nearer camera's lens. */
    val aboveEyeM: Double, val aboveEyeSigmaM: Double,
    /** Above the ground at the nearer spot: only when a camera height was entered. */
    val aboveGroundM: Double?, val aboveGroundSigmaM: Double?, val cameraHeightM: Double?,
    /** Horizontal distance from the nearer spot to the point under the top. */
    val distanceM: Double, val distanceSigmaM: Double,
    val baselineM: Double, val baselineSigmaM: Double?,
    /** How much higher the nearer camera was than the farther one (negative = lower). */
    val riseM: Double, val riseSigmaM: Double?,
    val near: TwoSpotSide, val far: TwoSpotSide,
    val rough: Boolean,
    val budget: List<HeightBudgetTerm>,
    val assumptions: List<String>,
    val flags: List<String>,
    val parameters: Map<String, Double>,
    val defaultsUsed: Boolean = true,
) {
    /** The value the person cares about: above the ground when a camera height was given, else above the lens. */
    val headlineM: Double get() = aboveGroundM ?: aboveEyeM
    val headlineSigmaM: Double get() = aboveGroundSigmaM ?: aboveEyeSigmaM
}

sealed interface TwoSpotResult {
    data class Ok(val estimate: TwoSpotEstimate) : TwoSpotResult
    data class Refused(val reasons: List<String>) : TwoSpotResult
}

object TwoSpotHeight {
    const val MODEL_VERSION = "h2model-1"

    /** Builds one side from a record and a tapped top, or the reason the record cannot be used. */
    fun photoOf(r: CaptureRecord, topU: Double, topV: Double): Pair<TwoSpotPhoto?, String?> {
        val (input, refused) = PhotoHeight.inputOf(r)
        if (input == null) return null to "${r.originalFilename}: ${refused?.reasons?.firstOrNull() ?: "cannot be used"}"
        val phone = r.device?.key
        return TwoSpotPhoto(r.captureId, r.originalFilename, input, topU, topV,
            phoneEpoch = phone?.let { it + "|" + (r.calibration.epochId ?: "no-epoch") },
            lensKey = phone?.let { p -> r.camera.cameraId?.let { "$p|$it" } },
            bearingTrueDeg = r.orientation.trueBearingCorrectedDeg) to null
    }

    private class Shift(
        val eA: Double = 0.0, val eB: Double = 0.0, val rA: Double = 0.0, val rB: Double = 0.0,
        val fA: Double = 1.0, val fB: Double = 1.0, val vA: Double = 0.0, val vB: Double = 0.0,
        val b: Double = 0.0, val rise: Double = 0.0, val cam: Double = 0.0,
    )

    private fun topElevation(p: TwoSpotPhoto, dE: Double, dR: Double, f: Double, dv: Double): Double {
        val i = p.input
        return ViewGeometry.direction(0.0, (i.elevationDeg + dE).coerceIn(-90.0, 90.0), i.rollDeg + dR, i.hFovDeg * f, i.vFovDeg * f, p.topU, (p.topV + dv).coerceIn(-1.5, 1.5)).second
    }

    /**
     * [a] and [b] in either order: the one that sees the top at the steeper angle is taken as the nearer spot. [baselineM] is the horizontal
     * distance between the spots, [riseM] how much higher the nearer camera is. A null sigma means "not given": the result says so.
     */
    fun estimate(
        a: TwoSpotPhoto, b: TwoSpotPhoto, baselineM: Double, baselineSigmaM: Double?, riseM: Double = 0.0, riseSigmaM: Double? = null,
        cameraHeightM: Double? = null, p: TwoSpotParameters = TwoSpotParameters(), computedUtcIso: String? = null, label: String? = null,
    ): TwoSpotResult {
        fun refuse(vararg why: String) = TwoSpotResult.Refused(why.toList())
        if (a.captureId == b.captureId) return refuse("Choose two different photos")
        if (listOf(a.topU, a.topV, b.topU, b.topV).any { !it.isFinite() || abs(it) > 1.0 }) return refuse("A tapped point lies outside the image")
        if (!baselineM.isFinite() || baselineM <= 0.0) return refuse("Enter the distance between the two spots as a positive number")
        if (baselineSigmaM != null && (!baselineSigmaM.isFinite() || baselineSigmaM < 0)) return refuse("The distance uncertainty must be zero or positive")
        if (!riseM.isFinite()) return refuse("Enter the height difference between the spots as a number (0 if level)")
        if (riseSigmaM != null && (!riseSigmaM.isFinite() || riseSigmaM < 0)) return refuse("The height-difference uncertainty must be zero or positive")
        if (cameraHeightM != null && (!cameraHeightM.isFinite() || cameraHeightM <= 0)) return refuse("Camera height must be positive")

        val eA0 = topElevation(a, 0.0, 0.0, 1.0, 0.0); val eB0 = topElevation(b, 0.0, 0.0, 1.0, 0.0)
        if (abs(eA0) > p.maxTapElevationDeg || abs(eB0) > p.maxTapElevationDeg)
            return refuse("A top is within ${(90 - p.maxTapElevationDeg).toInt()}° of straight up, where roll is undefined; step back")
        val aNear = eA0 >= eB0
        val near = if (aNear) a else b; val far = if (aNear) b else a

        class Eval(val eNear: Double, val eFar: Double, val d: Double, val h: Double)
        fun eval(s: Shift): Eval {
            // shift fields are written as photo A / photo B; map them onto near / far
            val en = topElevation(near, if (aNear) s.eA else s.eB, if (aNear) s.rA else s.rB, if (aNear) s.fA else s.fB, if (aNear) s.vA else s.vB)
            val ef = topElevation(far, if (aNear) s.eB else s.eA, if (aNear) s.rB else s.rA, if (aNear) s.fB else s.fA, if (aNear) s.vB else s.vA)
            val tn = tan(Math.toRadians(en)); val tf = tan(Math.toRadians(ef))
            val d = ((baselineM + s.b) * tf - (riseM + s.rise)) / (tn - tf)
            return Eval(en, ef, d, d * tn)
        }
        val n = eval(Shift())
        val dvA = p.tapSigmaPx * 2.0 / a.input.uprightHeightPx; val dvB = p.tapSigmaPx * 2.0 / b.input.uprightHeightPx
        // how well the difference of the two angles is known (taps and random elevation; shared offsets cancel in the difference)
        val tapA = abs(topElevation(a, 0.0, 0.0, 1.0, dvA) - eA0); val tapB = abs(topElevation(b, 0.0, 0.0, 1.0, dvB) - eB0)
        val diffSigma = sqrt(tapA * tapA + tapB * tapB + 2 * p.elevationRandomDeg * p.elevationRandomDeg)
        val diff = n.eNear - n.eFar
        if (diff < p.minDifferenceOverSigma * diffSigma)
            return refuse("The top is at almost the same angle from both spots (${fmt(n.eFar)}° and ${fmt(n.eNear)}°, about ±${fmt(diffSigma)}° each way); " +
                "walk further between the spots or move closer to the object")
        if (!(n.d > 0.0) || !n.h.isFinite()) return refuse("These angles and this distance do not meet in front of you; check the distance and the height difference between the spots")

        val sameEpoch = a.phoneEpoch != null && a.phoneEpoch == b.phoneEpoch
        val sameLens = a.lensKey != null && a.lensKey == b.lensKey
        val e = p.elevationOffsetDeg; val r = p.rollSigmaDeg; val fs = 1.0 + p.fovScaleSigma; val er = p.elevationRandomDeg
        fun nm(x: TwoSpotPhoto) = if (x === near) "nearer photo" else "farther photo"
        // (name, shift, shared with, note)
        val shifts = ArrayList<Triple<String, Shift, Pair<String, String?>>>()
        shifts += Triple("Tap on the top, ${nm(a)}", Shift(vA = dvA), "this photo" to "about ${fmt(p.tapSigmaPx)} px")
        shifts += Triple("Tap on the top, ${nm(b)}", Shift(vB = dvB), "this photo" to "about ${fmt(p.tapSigmaPx)} px")
        shifts += Triple("Elevation angle, random, ${nm(a)}", Shift(eA = er), "this photo" to "±${fmt(er)}° default")
        shifts += Triple("Elevation angle, random, ${nm(b)}", Shift(eB = er), "this photo" to "±${fmt(er)}° default")
        if (sameEpoch) {
            shifts += Triple("Elevation zero offset (same phone, both photos)", Shift(eA = e, eB = e), "this phone and calibration" to "±${fmt(e)}° default")
            shifts += Triple("Roll offset (same phone, both photos)", Shift(rA = r, rB = r), "this phone and calibration" to "±${fmt(r)}° default")
        } else {
            for ((x, s1, s2) in listOf(Triple(a, Shift(eA = e), Shift(rA = r)), Triple(b, Shift(eB = e), Shift(rB = r)))) {
                shifts += Triple("Elevation zero offset, ${nm(x)}", s1, "that phone and calibration" to "±${fmt(e)}° default; does not cancel between different phones or calibrations")
                shifts += Triple("Roll offset, ${nm(x)}", s2, "that phone and calibration" to "±${fmt(r)}° default")
            }
        }
        if (sameLens) shifts += Triple("Field-of-view scale (same lens, both photos)", Shift(fA = fs, fB = fs), "this phone and lens" to "${(p.fovScaleSigma * 100).roundToLong()}% default")
        else {
            shifts += Triple("Field-of-view scale, ${nm(a)}", Shift(fA = fs), "that phone and lens" to "${(p.fovScaleSigma * 100).roundToLong()}% default")
            shifts += Triple("Field-of-view scale, ${nm(b)}", Shift(fB = fs), "that phone and lens" to "${(p.fovScaleSigma * 100).roundToLong()}% default")
        }
        if (baselineSigmaM != null && baselineSigmaM > 0) shifts += Triple("Distance between the spots (your stated ±)", Shift(b = baselineSigmaM), "you, this measurement" to null)
        if (riseSigmaM != null && riseSigmaM > 0) shifts += Triple("Height difference between the spots (your stated ±)", Shift(rise = riseSigmaM), "you, this measurement" to null)

        val terms = ArrayList<HeightBudgetTerm>(); var dVar = 0.0
        for ((name, s, info) in shifts) {
            val x = eval(s)
            if (!(x.d > 0.0) || !x.h.isFinite()) return refuse("A one-sigma change of ${name.lowercase()} makes the two lines stop meeting; the uncertainty cannot be stated. Walk further between the spots")
            terms += HeightBudgetTerm(name, abs(x.h - n.h), info.first, info.second)
            dVar += (x.d - n.d) * (x.d - n.d)
        }
        val eyeSigma = sqrt(terms.sumOf { it.sigmaM * it.sigmaM })
        var groundSigma: Double? = null
        if (cameraHeightM != null) {
            terms += HeightBudgetTerm("Camera height", p.cameraHeightSigmaM, "you, this session", "±${fmt(p.cameraHeightSigmaM)} m default")
            groundSigma = sqrt(eyeSigma * eyeSigma + p.cameraHeightSigmaM * p.cameraHeightSigmaM)
        }
        val headline = (cameraHeightM?.let { n.h + it } ?: n.h); val headlineSigma = groundSigma ?: eyeSigma
        if (!eyeSigma.isFinite()) return refuse("The uncertainty of this height cannot be stated reliably")

        val flags = ArrayList<String>()
        val rough = headline != 0.0 && headlineSigma / abs(headline) > p.roughRelSigma
        if (rough) flags += "Rough: the uncertainty is more than ${(p.roughRelSigma * 100).roundToLong()}% of the height"
        if (baselineSigmaM == null) flags += "Distance between the spots: uncertainty not given, so it is not included"
        if (riseSigmaM == null) flags += if (riseM == 0.0) "You treated the two spots as level; any height difference between them is not included" else "Height difference between the spots: uncertainty not given, so it is not included"
        if (!sameEpoch) flags += "The photos are from different phones or calibrations (or the phone is not recorded), so their elevation offsets do not cancel"
        if (a.bearingTrueDeg != null && b.bearingTrueDeg != null && abs(Angles.normalize180(a.bearingTrueDeg - b.bearingTrueDeg)) > p.maxBearingDiffDeg)
            flags += "The photos point ${fmt(abs(Angles.normalize180(a.bearingTrueDeg - b.bearingTrueDeg)))}° apart by compass: both spots should be on one line toward the object (the compass may also be off)"
        if (listOf(a.topU, a.topV, b.topU, b.topV).any { abs(it) > p.edgeFraction }) flags += "A tapped top is near the image edge, where residual lens distortion is largest"
        if (n.d > 1000) flags += "Range is over 1 km: earth curvature and refraction are not applied"
        val assumptions = buildList {
            add("Both spots are on one straight line toward the object, and the distance you entered is the horizontal distance between them")
            add("The point you tapped is the same top in both photos")
            add(if (riseM == 0.0) "The two cameras were at the same height" else "The nearer camera was ${fmt(riseM)} m ${if (riseM > 0) "higher" else "lower"} than the farther one")
            if (cameraHeightM != null) add("The object stands on ground level with the nearer spot, and the camera was ${fmt(cameraHeightM)} m above that ground")
            add("Earth curvature and refraction are not applied; lens distortion is only what the phone already corrects")
        }
        fun side(x: TwoSpotPhoto, el: Double) = TwoSpotSide(x.captureId, x.filename, x.topU, x.topV, el, x.input.elevationDeg, x.input.rollDeg, x.input.hFovDeg, x.input.vFovDeg)
        return TwoSpotResult.Ok(TwoSpotEstimate(
            modelVersion = MODEL_VERSION, computedUtcIso = computedUtcIso, label = label?.trim()?.takeIf { it.isNotEmpty() },
            aboveEyeM = n.h, aboveEyeSigmaM = eyeSigma, aboveGroundM = cameraHeightM?.let { n.h + it }, aboveGroundSigmaM = groundSigma, cameraHeightM = cameraHeightM,
            distanceM = n.d, distanceSigmaM = sqrt(dVar), baselineM = baselineM, baselineSigmaM = baselineSigmaM, riseM = riseM, riseSigmaM = riseSigmaM,
            near = side(near, n.eNear), far = side(far, n.eFar), rough = rough, budget = terms.sortedByDescending { it.sigmaM },
            assumptions = assumptions, flags = flags, parameters = p.asMap()))
    }

    /** Why a saved result no longer matches [other] (the photo it was made with, not the one it is stored on), or null when it still does. */
    fun otherChanged(e: TwoSpotEstimate, hostId: String, other: CaptureRecord?): String? {
        val side = if (e.near.captureId == hostId) e.far else e.near
        other ?: return "${side.filename} is gone; this height cannot be checked"
        val i = PhotoHeight.inputOf(other).first ?: return "${side.filename} can no longer be used for heights"
        fun moved(x: Double, y: Double) = abs(x - y) > 1e-6
        return if (moved(i.elevationDeg, side.cameraElevationDeg) || moved(i.rollDeg, side.cameraRollDeg) || moved(i.hFovDeg, side.horizontalFovDeg) || moved(i.vFovDeg, side.verticalFovDeg))
            "${side.filename} was recalibrated or changed after this height was saved: STALE, measure again" else null
    }

    private fun fmt(v: Double) = String.format(java.util.Locale.ROOT, if (abs(v) < 1.0) "%.2f" else "%.1f", v)
}

object TwoSpotText {
    private const val FT_PER_M = 1.0 / 0.3048

    fun summary(e: TwoSpotEstimate, units: UnitSystem = UnitSystem.METRIC): String {
        val what = if (e.aboveGroundM != null) "above the ground at the nearer spot" else "above the nearer camera"
        val metric = "${UncertaintyFormat.value(e.headlineM, e.headlineSigmaM)} m ±${UncertaintyFormat.sigma(e.headlineSigmaM)} m"
        val head = if (units == UnitSystem.METRIC) "Top ≈ $metric $what (${HeightText.LEVEL})"
            else "Top ≈ ${UncertaintyFormat.value(e.headlineM * FT_PER_M, e.headlineSigmaM * FT_PER_M)} ft ±${UncertaintyFormat.sigma(e.headlineSigmaM * FT_PER_M)} ft $what (${HeightText.LEVEL}); metric $metric"
        val dist = if (units == UnitSystem.METRIC) "${UncertaintyFormat.value(e.distanceM, e.distanceSigmaM)} m" else "${UncertaintyFormat.value(e.distanceM * FT_PER_M, e.distanceSigmaM * FT_PER_M)} ft"
        return head + (if (e.rough) ", rough" else "") + ". About $dist from the nearer spot. ESTIMATED from two photos (top only)."
    }

    fun budgetLines(e: TwoSpotEstimate, units: UnitSystem = UnitSystem.METRIC): List<String> = e.budget.map {
        val v = if (units == UnitSystem.METRIC) "±${UncertaintyFormat.sigma(it.sigmaM)} m" else "±${UncertaintyFormat.sigma(it.sigmaM * FT_PER_M)} ft (±${UncertaintyFormat.sigma(it.sigmaM)} m)"
        "${it.name}: $v" + (it.note?.let { n -> " ($n)" } ?: "")
    }
}

object TwoSpotJson {
    private fun d(v: Double?): JsonElement = if (v == null || !v.isFinite()) JsonNull else JsonPrimitive(v)
    private fun s(v: String?): JsonElement = if (v == null) JsonNull else JsonPrimitive(v)
    private fun side(x: TwoSpotSide) = JsonObject(linkedMapOf("capture_id" to s(x.captureId), "filename" to s(x.filename), "top_u" to d(x.topU), "top_v" to d(x.topV),
        "top_elevation_deg" to d(x.topElevationDeg), "camera_elevation_deg" to d(x.cameraElevationDeg), "camera_roll_deg" to d(x.cameraRollDeg),
        "horizontal_fov_deg" to d(x.horizontalFovDeg), "vertical_fov_deg" to d(x.verticalFovDeg)))

    fun encode(list: List<TwoSpotEstimate>): JsonArray = JsonArray(list.map { e -> JsonObject(linkedMapOf(
        "model_version" to s(e.modelVersion), "computed_utc_iso" to s(e.computedUtcIso), "label" to s(e.label), "confidence_level" to s("1 sigma, about 68%"),
        "above_eye_m" to d(e.aboveEyeM), "above_eye_sigma_m" to d(e.aboveEyeSigmaM), "above_ground_m" to d(e.aboveGroundM), "above_ground_sigma_m" to d(e.aboveGroundSigmaM),
        "camera_height_m" to d(e.cameraHeightM), "distance_m" to d(e.distanceM), "distance_sigma_m" to d(e.distanceSigmaM),
        "baseline_m" to d(e.baselineM), "baseline_sigma_m" to d(e.baselineSigmaM), "rise_m" to d(e.riseM), "rise_sigma_m" to d(e.riseSigmaM),
        "near" to side(e.near), "far" to side(e.far), "rough" to JsonPrimitive(e.rough), "defaults_used" to JsonPrimitive(e.defaultsUsed),
        "budget" to JsonArray(e.budget.map { JsonObject(linkedMapOf("name" to s(it.name), "sigma_m" to d(it.sigmaM), "shared_with" to s(it.sharedWith), "note" to s(it.note))) }),
        "assumptions" to JsonArray(e.assumptions.map { JsonPrimitive(it) }), "flags" to JsonArray(e.flags.map { JsonPrimitive(it) }),
        "parameters" to JsonObject(e.parameters.mapValues { d(it.value) }), "parameters_source" to s("default"))) })

    /** Tolerant: unknown keys ignored, damaged entries skipped, never throws. */
    fun decode(el: JsonElement?): List<TwoSpotEstimate> {
        val arr = el as? JsonArray ?: return emptyList()
        return arr.mapNotNull { x ->
            val o = x as? JsonObject ?: return@mapNotNull null
            fun str(m: JsonObject, k: String) = (m[k] as? JsonPrimitive)?.contentOrNull
            fun dbl(m: JsonObject, k: String) = str(m, k)?.toDoubleOrNull()?.takeIf { it.isFinite() }
            fun side(m: JsonObject?): TwoSpotSide? {
                m ?: return null
                return TwoSpotSide(str(m, "capture_id") ?: return null, str(m, "filename") ?: "", dbl(m, "top_u") ?: return null, dbl(m, "top_v") ?: return null,
                    dbl(m, "top_elevation_deg") ?: return null, dbl(m, "camera_elevation_deg") ?: return null, dbl(m, "camera_roll_deg") ?: return null,
                    dbl(m, "horizontal_fov_deg") ?: return null, dbl(m, "vertical_fov_deg") ?: return null)
            }
            TwoSpotEstimate(
                modelVersion = str(o, "model_version") ?: "unknown", computedUtcIso = str(o, "computed_utc_iso"), label = str(o, "label"),
                aboveEyeM = dbl(o, "above_eye_m") ?: return@mapNotNull null, aboveEyeSigmaM = dbl(o, "above_eye_sigma_m") ?: return@mapNotNull null,
                aboveGroundM = dbl(o, "above_ground_m"), aboveGroundSigmaM = dbl(o, "above_ground_sigma_m"), cameraHeightM = dbl(o, "camera_height_m"),
                distanceM = dbl(o, "distance_m") ?: return@mapNotNull null, distanceSigmaM = dbl(o, "distance_sigma_m") ?: 0.0,
                baselineM = dbl(o, "baseline_m") ?: return@mapNotNull null, baselineSigmaM = dbl(o, "baseline_sigma_m"),
                riseM = dbl(o, "rise_m") ?: 0.0, riseSigmaM = dbl(o, "rise_sigma_m"),
                near = side(o["near"] as? JsonObject) ?: return@mapNotNull null, far = side(o["far"] as? JsonObject) ?: return@mapNotNull null,
                rough = str(o, "rough") == "true", defaultsUsed = str(o, "defaults_used") != "false",
                budget = (o["budget"] as? JsonArray)?.mapNotNull { t -> (t as? JsonObject)?.let { m ->
                    HeightBudgetTerm(str(m, "name") ?: return@mapNotNull null, dbl(m, "sigma_m") ?: return@mapNotNull null, str(m, "shared_with") ?: "", str(m, "note")) } } ?: emptyList(),
                assumptions = (o["assumptions"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: emptyList(),
                flags = (o["flags"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: emptyList(),
                parameters = (o["parameters"] as? JsonObject)?.mapNotNull { (k, v) -> (v as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()?.let { k to it } }?.toMap() ?: emptyMap())
        }
    }
}
