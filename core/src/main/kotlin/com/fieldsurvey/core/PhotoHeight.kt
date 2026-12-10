package com.fieldsurvey.core

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToLong
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * Where the horizontal distance to the object comes from. The compass is not involved in either source (docs/UNCERTAINTY_MODEL_DESIGN.md 5.1).
 * The distance is taken to be to the BASE of the object.
 */
sealed interface HeightDistance {
    /** A distance the user measured or read (rangefinder, tape, map). [sigmaM] is the user's own 1-sigma; null = not given, and the result says so. */
    data class UserEntered(val distanceM: Double, val kind: RangeKind, val sigmaM: Double?) : HeightDistance
    /** Camera height above level ground divided by the tangent of the angle down to the base. Very sensitive to a shallow angle. */
    data class GroundPlane(val cameraHeightM: Double) : HeightDistance
}

/**
 * Every threshold and default sigma used by [PhotoHeight], recorded with each result so a later change is visible.
 * All of these are initial DEFAULTS, not measured values for any phone; replace them as validation produces numbers.
 */
data class HeightParameters(
    /** The angle between the taps must be at least this many times its own tap uncertainty. */
    val minSpanOverTapSigma: Double = 5.0,
    /** A tap this close to straight up or down (degrees of elevation) makes roll undefined: refuse. */
    val maxTapElevationDeg: Double = 80.0,
    /** Ground-plane distance: refuse above this relative 1-sigma. */
    val groundPlaneMaxRelSigma: Double = 0.25,
    /** Taps beyond this fraction of the half-width or half-height get a distortion warning. */
    val edgeFraction: Double = 0.85,
    /** Above this relative 1-sigma the result is labelled rough. */
    val roughRelSigma: Double = 0.5,
    val tapSigmaPx: Double = 2.0,
    val elevationSigmaDeg: Double = 0.5,
    val rollSigmaDeg: Double = 0.5,
    val fovScaleSigma: Double = 0.02,
    val cameraHeightSigmaM: Double = 0.1,
    /** Ground plane needs the base at least this far below the horizon. */
    val minDepressionDeg: Double = 1.0,
    /** Base and top taps further apart than this in bearing are not vertically aligned. */
    val maxTapBearingDiffDeg: Double = 3.0,
    /** Beyond this range earth curvature and refraction (not applied here) start to matter. */
    val longRangeM: Double = 1000.0,
) {
    fun asMap(): Map<String, Double> = linkedMapOf(
        "min_span_over_tap_sigma" to minSpanOverTapSigma, "max_tap_elevation_deg" to maxTapElevationDeg, "ground_plane_max_rel_sigma" to groundPlaneMaxRelSigma,
        "edge_fraction" to edgeFraction, "rough_rel_sigma" to roughRelSigma, "tap_sigma_px" to tapSigmaPx, "elevation_sigma_deg" to elevationSigmaDeg,
        "roll_sigma_deg" to rollSigmaDeg, "fov_scale_sigma" to fovScaleSigma, "camera_height_sigma_m" to cameraHeightSigmaM,
        "min_depression_deg" to minDepressionDeg, "max_tap_bearing_diff_deg" to maxTapBearingDiffDeg, "long_range_m" to longRangeM)
}

/** One term of the height uncertainty: its own 1-sigma effect on the height and which other photos would share it. */
data class HeightBudgetTerm(val name: String, val sigmaM: Double, val sharedWith: String, val note: String? = null)

/**
 * An ESTIMATED height of an object from one photo with its base and top tapped. It is stored with every input needed to check or recompute it,
 * never replaces a measurement, and is dropped when the photo is recalibrated (like tapped points). 1-sigma (about 68%) throughout.
 */
data class HeightEstimate(
    val modelVersion: String,
    val computedUtcIso: String?,
    val label: String?,
    val heightM: Double, val sigmaM: Double,
    /** "USER_ENTERED" or "GROUND_PLANE". */
    val distanceSource: String,
    /** "SLANT" or "HORIZONTAL" for a user-entered distance, else null. */
    val enteredKind: String?, val enteredDistanceM: Double?,
    val horizontalDistanceM: Double, val distanceSigmaM: Double?,
    val cameraHeightM: Double?,
    val baseU: Double, val baseV: Double, val topU: Double, val topV: Double,
    val baseElevationDeg: Double, val topElevationDeg: Double,
    /** The corrected camera elevation and roll, and the field of view, used (so the result can be rechecked later). */
    val cameraElevationDeg: Double, val cameraRollDeg: Double,
    val horizontalFovDeg: Double, val verticalFovDeg: Double,
    val rough: Boolean,
    val budget: List<HeightBudgetTerm>,
    val assumptions: List<String>,
    val flags: List<String>,
    val parameters: Map<String, Double>,
    /** True while the sigmas are the built-in defaults rather than values measured on this phone. */
    val defaultsUsed: Boolean = true,
) {
    val relativeSigma: Double get() = if (heightM != 0.0) sigmaM / abs(heightM) else Double.POSITIVE_INFINITY
}

sealed interface HeightResult {
    data class Ok(val estimate: HeightEstimate) : HeightResult
    data class Refused(val reasons: List<String>) : HeightResult
}

/**
 * Height from one photo: H = D x (tan e_top - tan e_base), where e is the elevation of each tapped point (corrected camera elevation and roll plus
 * the pixel's offset through the recorded field of view) and D the horizontal distance to the base. Base and top share the photo's pitch offset, so
 * with a user-entered distance the height is nearly insensitive to it; with a ground-plane distance it is not, and that shows up in the budget and
 * in the refusal rule. Refuse only when no meaningful number exists; a large uncertainty is shown, not hidden.
 */
object PhotoHeight {
    const val MODEL_VERSION = "hmodel-1"

    private class Shift(val dElev: Double = 0.0, val dRoll: Double = 0.0, val fov: Double = 1.0, val dvBase: Double = 0.0, val dvTop: Double = 0.0, val dCamH: Double = 0.0, val dDist: Double = 0.0)
    private class Eval(val eBase: Double, val eTop: Double, val bBase: Double, val bTop: Double, val d: Double, val h: Double)

    /** The photo-side inputs: corrected camera elevation and roll, field of view, and image height. Built from a record, or directly (replay tests). */
    data class Input(val elevationDeg: Double, val rollDeg: Double, val hFovDeg: Double, val vFovDeg: Double, val uprightHeightPx: Int)

    /** Pulls the inputs from a record, refusing (with the reason) when the record lacks a measured elevation, roll or field of view. */
    fun inputOf(r: CaptureRecord): Pair<Input?, HeightResult.Refused?> {
        fun no(why: String) = null to HeightResult.Refused(listOf(why))
        val hFov = r.camera.horizontalFovDeg; val vFov = r.camera.verticalFovDeg
        if (hFov == null || vFov == null) return no("No field of view was recorded for this photo, so tapped points cannot be turned into angles")
        val elev = r.orientation.elevationCorrectedDeg
        if (elev == null || r.validity.elevation != DataStatus.MEASURED.name) return no("The camera's elevation angle was not measured for this photo, or its reading was stale")
        val roll = r.orientation.rollCorrectedDeg
        if (roll == null || r.validity.roll != DataStatus.MEASURED.name) return no("The camera's roll was not measured for this photo (aimed nearly straight up or down, or the reading was stale)")
        val hp = r.image.uprightHeightPx.takeIf { it > 0 } ?: return no("The image size is not recorded")
        return Input(elev, roll, hFov, vFov, hp) to null
    }

    fun estimate(r: CaptureRecord, baseU: Double, baseV: Double, topU: Double, topV: Double, distance: HeightDistance,
                 p: HeightParameters = HeightParameters(), computedUtcIso: String? = null, label: String? = null): HeightResult {
        val (input, refused) = inputOf(r)
        return refused ?: estimate(input!!, baseU, baseV, topU, topV, distance, p, computedUtcIso, label)
    }

    fun estimate(i: Input, baseU: Double, baseV: Double, topU: Double, topV: Double, distance: HeightDistance,
                 p: HeightParameters = HeightParameters(), computedUtcIso: String? = null, label: String? = null): HeightResult {
        fun refuse(vararg why: String) = HeightResult.Refused(why.toList())
        val hFov = i.hFovDeg; val vFov = i.vFovDeg; val elev = i.elevationDeg; val roll = i.rollDeg
        if (listOf(baseU, baseV, topU, topV).any { !it.isFinite() || abs(it) > 1.0 }) return refuse("A tapped point lies outside the image")
        val dvTap = p.tapSigmaPx * 2.0 / i.uprightHeightPx

        fun eval(s: Shift): Eval {
            val fh = hFov * s.fov; val fv = vFov * s.fov
            val eC = (elev + s.dElev).coerceIn(-90.0, 90.0); val rC = roll + s.dRoll
            val b = ViewGeometry.direction(0.0, eC, rC, fh, fv, baseU, (baseV + s.dvBase).coerceIn(-1.5, 1.5))
            val t = ViewGeometry.direction(0.0, eC, rC, fh, fv, topU, (topV + s.dvTop).coerceIn(-1.5, 1.5))
            val eB = b.second; val eT = t.second
            val d = when (distance) {
                is HeightDistance.UserEntered -> when (distance.kind) {
                    RangeKind.HORIZONTAL -> distance.distanceM + s.dDist
                    RangeKind.SLANT -> (distance.distanceM + s.dDist) * cos(Math.toRadians(eB))
                }
                is HeightDistance.GroundPlane -> if (eB >= -0.05) Double.POSITIVE_INFINITY else (distance.cameraHeightM + s.dCamH) / tan(Math.toRadians(-eB))
            }
            val h = d * (tan(Math.toRadians(eT)) - tan(Math.toRadians(eB)))
            return Eval(eB, eT, b.first, t.first, d, h)
        }

        val n = eval(Shift())
        if (abs(n.eBase) > p.maxTapElevationDeg || abs(n.eTop) > p.maxTapElevationDeg)
            return refuse("A tapped point is within ${(90 - p.maxTapElevationDeg).toInt()}° of straight up or down, where roll is undefined; step back so both points are nearer the horizon")
        if (n.eTop <= n.eBase) return refuse("The top point is not above the base point in the photo")

        // angle between the taps against how well a tap can be placed
        val tapBase = eval(Shift(dvBase = dvTap)).let { abs(it.eBase - n.eBase) }
        val tapTop = eval(Shift(dvTop = dvTap)).let { abs(it.eTop - n.eTop) }
        val spanSigma = sqrt(tapBase * tapBase + tapTop * tapTop)
        val span = n.eTop - n.eBase
        if (span < p.minSpanOverTapSigma * spanSigma)
            return refuse("The angle between base and top (${fmt(span)}°) is too small to measure here (tap uncertainty about ±${fmt(spanSigma)}°); step closer or zoom in")

        // distance
        val assumptions = ArrayList<String>(); val flags = ArrayList<String>()
        val source: String; val enteredKind: String?; val enteredDistance: Double?; val camH: Double?
        var distanceSigma: Double?
        when (distance) {
            is HeightDistance.UserEntered -> {
                if (!distance.distanceM.isFinite() || distance.distanceM <= 0.0) return refuse("Enter a positive distance in metres")
                if (distance.distanceM > TargetEstimator.MAX_RANGE_M) return refuse("Distances over ${(TargetEstimator.MAX_RANGE_M / 1000).toInt()} km are not supported")
                if (distance.sigmaM != null && (!distance.sigmaM.isFinite() || distance.sigmaM < 0.0)) return refuse("Distance uncertainty must be zero or positive")
                source = "USER_ENTERED"; enteredKind = distance.kind.name; enteredDistance = distance.distanceM; camH = null
                val horizSigma = distance.sigmaM?.let { s -> if (distance.kind == RangeKind.SLANT) s * cos(Math.toRadians(n.eBase)) else s }
                distanceSigma = horizSigma
                assumptions += "The distance you entered is to the base of the object"
                if (horizSigma == null) flags += "Distance uncertainty not given: the height uncertainty does not include it"
            }
            is HeightDistance.GroundPlane -> {
                if (!distance.cameraHeightM.isFinite() || distance.cameraHeightM <= 0.0) return refuse("Camera height must be positive")
                if (n.eBase > -p.minDepressionDeg) return refuse("The base is only ${fmt(-n.eBase)}° below the horizon (needs at least ${fmt(p.minDepressionDeg)}°) for a ground-plane distance; enter a measured distance instead")
                source = "GROUND_PLANE"; enteredKind = null; enteredDistance = null; camH = distance.cameraHeightM
                fun dOf(s: Shift) = eval(s).d
                val dEff = listOf(Shift(dElev = p.elevationSigmaDeg), Shift(dRoll = p.rollSigmaDeg), Shift(fov = 1.0 + p.fovScaleSigma),
                    Shift(dvBase = dvTap), Shift(dCamH = p.cameraHeightSigmaM)).map { abs(dOf(it) - n.d) }
                distanceSigma = sqrt(dEff.sumOf { it * it })
                if (!distanceSigma.isFinite() || distanceSigma / n.d > p.groundPlaneMaxRelSigma)
                    return refuse("A ground-plane distance would be uncertain by about ${if (distanceSigma.isFinite()) "${(distanceSigma / n.d * 100).roundToLong()}%" else "an unbounded amount"} here (the base is only ${fmt(-n.eBase)}° below the horizon); enter a measured distance instead")
                assumptions += "The ground is level between you and the base, and the base is at ground level"
                assumptions += "The camera height you entered (${fmt(distance.cameraHeightM)} m) is the height of the lens above that ground"
            }
        }
        assumptions += "The top is directly above the base (a leaning or tilted object breaks this)"
        assumptions += "Earth curvature and refraction are not applied; lens distortion is only what the phone already corrects"

        // budget: each term perturbed alone by its own 1-sigma, then combined (they are independent)
        fun dh(s: Shift) = abs(eval(s).h - n.h)
        val tapEffect = sqrt(dh(Shift(dvBase = dvTap)).let { it * it } + dh(Shift(dvTop = dvTap)).let { it * it })
        val terms = ArrayList<HeightBudgetTerm>()
        if (distance is HeightDistance.UserEntered && distance.sigmaM != null) {
            val horizSigma = distanceSigma!!
            terms += HeightBudgetTerm("Distance (your stated ±)", n.h / n.d * horizSigma, "you, this measurement", "from the ± you entered")
        }
        terms += HeightBudgetTerm("Tap placement", tapEffect, "this photo", "about ${fmt(p.tapSigmaPx)} px on each tapped point")
        terms += HeightBudgetTerm("Field-of-view scale", dh(Shift(fov = 1.0 + p.fovScaleSigma)), "this phone and lens",
            "${(p.fovScaleSigma * 100).roundToLong()}% default; the FOV wall test has not been run on this phone")
        terms += HeightBudgetTerm("Elevation zero offset", dh(Shift(dElev = p.elevationSigmaDeg)), "this phone and calibration",
            "±${fmt(p.elevationSigmaDeg)}° default" + if (distance is HeightDistance.GroundPlane) "; large because the ground-plane distance depends on it" else "; small because base and top share it")
        terms += HeightBudgetTerm("Roll offset", dh(Shift(dRoll = p.rollSigmaDeg)), "this phone and calibration", "±${fmt(p.rollSigmaDeg)}° default")
        if (distance is HeightDistance.GroundPlane) terms += HeightBudgetTerm("Camera height", dh(Shift(dCamH = p.cameraHeightSigmaM)), "you, this session", "±${fmt(p.cameraHeightSigmaM)} m default")
        val sigma = sqrt(terms.sumOf { it.sigmaM * it.sigmaM })
        if (!sigma.isFinite() || !n.h.isFinite()) return refuse("The uncertainty of this height cannot be stated reliably")

        val rough = sigma / abs(n.h) > p.roughRelSigma
        if (rough) flags += "Rough: the uncertainty is more than ${(p.roughRelSigma * 100).roundToLong()}% of the height"
        if (listOf(baseU, baseV, topU, topV).any { abs(it) > p.edgeFraction }) flags += "A tapped point is near the image edge, where residual lens distortion is largest"
        if (abs(Angles.normalize180(n.bTop - n.bBase)) > p.maxTapBearingDiffDeg) flags += "Base and top are not vertically aligned in the photo; the result assumes the top is directly above the base"
        if (n.d > p.longRangeM) flags += "Range is over ${p.longRangeM.roundToLong()} m: earth curvature and refraction are not applied"

        return HeightResult.Ok(HeightEstimate(
            modelVersion = MODEL_VERSION, computedUtcIso = computedUtcIso, label = label?.trim()?.takeIf { it.isNotEmpty() },
            heightM = n.h, sigmaM = sigma, distanceSource = source, enteredKind = enteredKind, enteredDistanceM = enteredDistance,
            horizontalDistanceM = n.d, distanceSigmaM = distanceSigma, cameraHeightM = camH,
            baseU = baseU, baseV = baseV, topU = topU, topV = topV, baseElevationDeg = n.eBase, topElevationDeg = n.eTop,
            cameraElevationDeg = elev, cameraRollDeg = roll, horizontalFovDeg = hFov, verticalFovDeg = vFov,
            rough = rough, budget = terms.sortedByDescending { it.sigmaM }, assumptions = assumptions, flags = flags, parameters = p.asMap()))
    }

    private fun fmt(v: Double) = String.format(java.util.Locale.ROOT, if (abs(v) < 1.0) "%.2f" else "%.1f", v)
}

/** Rounding and wording for uncertainties: never more digits than the uncertainty supports, and always the confidence level. */
object UncertaintyFormat {
    /** Rounds [value] to the place of the second significant figure of [sigma] (sigma shown with two figures). */
    fun value(value: Double, sigma: Double): String {
        if (!sigma.isFinite() || sigma <= 0.0) return String.format(java.util.Locale.ROOT, "%.2f", value)
        val place = floor(log10(sigma)).toInt() - 1
        val step = 10.0.pow(place)
        val rounded = (value / step).roundToLong() * step
        return String.format(java.util.Locale.ROOT, "%.${maxOf(0, -place)}f", rounded)
    }

    fun sigma(sigma: Double): String = value(sigma, sigma)
}

object HeightText {
    const val DEFAULTS_BANNER = "Uncertainty uses default sensor assumptions, not validated on this phone"
    const val LEVEL = "1σ, about 68%"

    private const val FT_PER_M = 1.0 / 0.3048

    /** A plain length for text, in feet (one decimal) with the metric value after it, or in metres only. */
    private fun len(m: Double, units: UnitSystem) =
        if (units == UnitSystem.METRIC) "${fmt(m)} m" else "${fmt(m * FT_PER_M)} ft (${fmt(m)} m)"

    /**
     * [units] only changes which unit leads: imperial puts feet first and always keeps the metric value, so no number is shown only in a converted form.
     * The metric text is exactly what it was before units were added.
     */
    fun summary(e: HeightEstimate, units: UnitSystem = UnitSystem.METRIC): String {
        val metric = units == UnitSystem.METRIC
        val src = if (e.distanceSource == "USER_ENTERED")
            "your distance ${len(e.enteredDistanceM ?: e.horizontalDistanceM, units)}" + (e.enteredKind?.let { " ${it.lowercase()}" } ?: "") +
                (e.distanceSigmaM?.let { " (±${if (metric) UncertaintyFormat.sigma(it) + " m" else UncertaintyFormat.sigma(it * FT_PER_M) + " ft"})" } ?: ", uncertainty not given")
        else "ground-plane distance ${len(e.horizontalDistanceM, units)} (camera ${len(e.cameraHeightM ?: 0.0, units)} above level ground)"
        val head = if (metric) "Height ≈ ${UncertaintyFormat.value(e.heightM, e.sigmaM)} m ±${UncertaintyFormat.sigma(e.sigmaM)} m ($LEVEL)"
        else "Height ≈ ${UncertaintyFormat.value(e.heightM * FT_PER_M, e.sigmaM * FT_PER_M)} ft ±${UncertaintyFormat.sigma(e.sigmaM * FT_PER_M)} ft ($LEVEL); " +
            "metric ${UncertaintyFormat.value(e.heightM, e.sigmaM)} m ±${UncertaintyFormat.sigma(e.sigmaM)} m"
        return head + (if (e.rough) ", rough" else "") + ". ESTIMATED from $src."
    }

    /** What contributes, largest first, so the person can see what would help (a measured distance, a calibration, a closer position). */
    fun budgetLines(e: HeightEstimate, units: UnitSystem = UnitSystem.METRIC): List<String> =
        e.budget.map {
            if (units == UnitSystem.METRIC) "${it.name}: ±${UncertaintyFormat.sigma(it.sigmaM)} m (shared with: ${it.sharedWith})"
            else "${it.name}: ±${UncertaintyFormat.sigma(it.sigmaM * FT_PER_M)} ft (±${UncertaintyFormat.sigma(it.sigmaM)} m) (shared with: ${it.sharedWith})"
        }

    fun banner(e: HeightEstimate): String? = if (e.defaultsUsed) DEFAULTS_BANNER else null

    private fun fmt(v: Double) = String.format(java.util.Locale.ROOT, "%.1f", v)
}

object HeightJson {
    private fun d(v: Double?): JsonElement = if (v == null || !v.isFinite()) JsonNull else JsonPrimitive(v)
    private fun s(v: String?): JsonElement = if (v == null) JsonNull else JsonPrimitive(v)

    fun encode(list: List<HeightEstimate>): JsonArray = JsonArray(list.map { e -> JsonObject(linkedMapOf(
        "model_version" to s(e.modelVersion), "computed_utc_iso" to s(e.computedUtcIso), "label" to s(e.label), "confidence_level" to s("1 sigma, about 68%"),
        "height_m" to d(e.heightM), "sigma_m" to d(e.sigmaM),
        "distance_source" to s(e.distanceSource), "entered_kind" to s(e.enteredKind), "entered_distance_m" to d(e.enteredDistanceM),
        "horizontal_distance_m" to d(e.horizontalDistanceM), "distance_sigma_m" to d(e.distanceSigmaM), "camera_height_m" to d(e.cameraHeightM),
        "base_u" to d(e.baseU), "base_v" to d(e.baseV), "top_u" to d(e.topU), "top_v" to d(e.topV),
        "base_elevation_deg" to d(e.baseElevationDeg), "top_elevation_deg" to d(e.topElevationDeg),
        "camera_elevation_deg" to d(e.cameraElevationDeg), "camera_roll_deg" to d(e.cameraRollDeg),
        "horizontal_fov_deg" to d(e.horizontalFovDeg), "vertical_fov_deg" to d(e.verticalFovDeg),
        "rough" to JsonPrimitive(e.rough), "defaults_used" to JsonPrimitive(e.defaultsUsed),
        "budget" to JsonArray(e.budget.map { JsonObject(linkedMapOf("name" to s(it.name), "sigma_m" to d(it.sigmaM), "shared_with" to s(it.sharedWith), "note" to s(it.note))) }),
        "assumptions" to JsonArray(e.assumptions.map { JsonPrimitive(it) }),
        "flags" to JsonArray(e.flags.map { JsonPrimitive(it) }),
        "parameters" to JsonObject(e.parameters.mapValues { d(it.value) }),
        "parameters_source" to s("default"))) })

    /** Tolerant: unknown keys ignored; entries missing the height, sigma, distance or taps are skipped; never throws. */
    fun decode(el: JsonElement?): List<HeightEstimate> {
        val arr = el as? JsonArray ?: return emptyList()
        return arr.mapNotNull { x ->
            val o = x as? JsonObject ?: return@mapNotNull null
            fun str(k: String) = (o[k] as? JsonPrimitive)?.contentOrNull
            fun dbl(k: String) = str(k)?.toDoubleOrNull()?.takeIf { it.isFinite() }
            val h = dbl("height_m") ?: return@mapNotNull null; val sg = dbl("sigma_m") ?: return@mapNotNull null
            val src = str("distance_source") ?: return@mapNotNull null
            val dist = dbl("horizontal_distance_m") ?: return@mapNotNull null
            val bu = dbl("base_u") ?: return@mapNotNull null; val bv = dbl("base_v") ?: return@mapNotNull null
            val tu = dbl("top_u") ?: return@mapNotNull null; val tv = dbl("top_v") ?: return@mapNotNull null
            HeightEstimate(
                modelVersion = str("model_version") ?: "unknown", computedUtcIso = str("computed_utc_iso"), label = str("label"),
                heightM = h, sigmaM = sg, distanceSource = src, enteredKind = str("entered_kind"), enteredDistanceM = dbl("entered_distance_m"),
                horizontalDistanceM = dist, distanceSigmaM = dbl("distance_sigma_m"), cameraHeightM = dbl("camera_height_m"),
                baseU = bu, baseV = bv, topU = tu, topV = tv,
                baseElevationDeg = dbl("base_elevation_deg") ?: return@mapNotNull null, topElevationDeg = dbl("top_elevation_deg") ?: return@mapNotNull null,
                cameraElevationDeg = dbl("camera_elevation_deg") ?: return@mapNotNull null, cameraRollDeg = dbl("camera_roll_deg") ?: return@mapNotNull null,
                horizontalFovDeg = dbl("horizontal_fov_deg") ?: return@mapNotNull null, verticalFovDeg = dbl("vertical_fov_deg") ?: return@mapNotNull null,
                rough = str("rough") == "true", defaultsUsed = str("defaults_used") != "false",
                budget = (o["budget"] as? JsonArray)?.mapNotNull { t ->
                    val to = t as? JsonObject ?: return@mapNotNull null
                    fun tstr(k: String) = (to[k] as? JsonPrimitive)?.contentOrNull
                    HeightBudgetTerm(tstr("name") ?: return@mapNotNull null, tstr("sigma_m")?.toDoubleOrNull() ?: return@mapNotNull null, tstr("shared_with") ?: "", tstr("note"))
                } ?: emptyList(),
                assumptions = (o["assumptions"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: emptyList(),
                flags = (o["flags"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: emptyList(),
                parameters = (o["parameters"] as? JsonObject)?.mapNotNull { (k, v) -> (v as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()?.let { k to it } }?.toMap() ?: emptyMap())
        }
    }
}
