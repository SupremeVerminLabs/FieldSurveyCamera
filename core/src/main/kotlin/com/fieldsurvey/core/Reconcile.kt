package com.fieldsurvey.core

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/*
 * Multi-photo reconciliation of one feature's horizontal position (docs/UNCERTAINTY_MODEL_DESIGN.md, sections 3, 4.2, 4.3, 6.1, 7).
 *
 * Each bearing's error = a random part + a sum of SHARED offsets, one per sharing group:
 *   per photo     compass random part (E1-E3)
 *   per station   GPS east and north (E12), aiming at a different part of the feature (E14), local magnetic disturbance (E5)
 *   per phone     compass offset for one phone + calibration epoch (E4)
 *   per region    declination model error (E6)
 * Covariance = diag(random) + sum over groups sigma_g^2 s_g s_g^T. The fix is a weighted least-squares solution; the FULL covariance is pushed
 * through it (A Σ Aᵀ), so shared offsets are carried to the result and never averaged away. Everything here is ESTIMATED.
 */

/** How large the aimed-at feature is; half of the width is the 1-sigma aiming error at each station (E14). */
enum class FeatureSize(val label: String, val widthM: Double) {
    POINT("point-like (a post, a corner)", 0.5),
    SMALL_STRUCTURE("small structure (a shed, a portal)", 5.0),
    LARGE_AREA("large area (a dump, a building)", 25.0),
}

/** Named thresholds and default sigmas; all recorded with each result. Sigmas are DEFAULT ASSUMPTIONS until phone validation. */
data class ReconcileParameters(
    val localDisturbanceDeg: Double = 1.0,
    val declinationSigmaDeg: Double = 0.3,
    val defaultPositionSigmaM: Double = 10.0,
    val minStationSeparationM: Double = 10.0,
    val minCrossingDeg: Double = 10.0,
    val maxIterations: Int = 30,
    val convergeM: Double = 1e-4,
    val chi2Level: Double = 0.99,
    val linearityRangeFraction: Double = 0.5,
    val maxRangeM: Double = TargetEstimator.MAX_RANGE_M,
    /** Height stage (design 4.4): random elevation error per photo (E1, E2). DEFAULT ASSUMPTION. */
    val elevationRandomDeg: Double = 0.2,
    /** Elevation zero offset shared by one phone and calibration (E7). DEFAULT ASSUMPTION, the same default as single-photo height. */
    val elevationOffsetDeg: Double = 0.5,
    /** When a photo has no recorded vertical accuracy, its altitude sigma is this many times its horizontal sigma (E13). */
    val altitudeSigmaFactor: Double = 2.0,
    /** Photos aimed steeper than this (up or down) are left out of the height. */
    val maxHeightElevationDeg: Double = 80.0,
    /** A photo whose height misses the combined height by more than this many expected sigmas is named. */
    val heightResidualLimit: Double = 3.0,
) {
    fun asMap(): Map<String, Double> = mapOf(
        "local_disturbance_deg" to localDisturbanceDeg, "declination_sigma_deg" to declinationSigmaDeg,
        "default_position_sigma_m" to defaultPositionSigmaM, "min_station_separation_m" to minStationSeparationM,
        "min_crossing_deg" to minCrossingDeg, "max_iterations" to maxIterations.toDouble(), "converge_m" to convergeM,
        "chi2_level" to chi2Level, "linearity_range_fraction" to linearityRangeFraction, "max_range_m" to maxRangeM,
        "elevation_random_deg" to elevationRandomDeg, "elevation_offset_deg" to elevationOffsetDeg, "altitude_sigma_factor" to altitudeSigmaFactor,
        "max_height_elevation_deg" to maxHeightElevationDeg, "height_residual_limit" to heightResidualLimit,
    )
}

/** One photo's bearing, reduced to the numbers the model needs. Built from a record by [Reconcile.inputOf], or directly in tests. */
data class ReconcileObservation(
    val id: String,
    val filename: String,
    val latitude: Double, val longitude: Double,
    /** The receiver's horizontal accuracy; null = unknown (a default is used and flagged). */
    val positionSigmaM: Double?,
    val bearingTrueDeg: Double,
    val bearing: BearingSigma,
    /** Phone + calibration epoch; photos with the same key share one compass offset. null = unknown phone. */
    val deviceGroup: String?,
    val deviceLabel: String = "unknown phone",
    val lastKnownLocation: Boolean = false,
    val magneticBand: MagneticBand = MagneticBand.NOT_MEASURED,
    val accuracyLabel: String? = null,
    val epochId: String? = null,
    /** Corrected camera elevation (degrees) when MEASURED; used only for the height stage. */
    val elevationDeg: Double? = null,
    /** The photo's GPS altitude above mean sea level, metres. */
    val stationMslM: Double? = null,
    /** The receiver's vertical accuracy; null = unknown (a default is used and flagged). */
    val altitudeSigmaM: Double? = null,
)

/** Why a photo was left out, and who decided (the rules or the user). */
data class Exclusion(val reason: String, val byUser: Boolean)

/** User choices: photos to leave out (with a reason), and flagged photos the user chose to include. */
data class ReconcileOverrides(
    val excluded: Map<String, String> = emptyMap(),
    val includeLastKnown: Set<String> = emptySet(),
    val includeAbnormal: Set<String> = emptySet(),
)

enum class ReconcileFlag(val text: String) {
    DEFAULTS_USED("Uncertainty uses default sensor assumptions, not validated on this phone"),
    NO_CHECK("Two photos always cross: there is no check that either one is right"),
    DISAGREE("Photos disagree more than the model allows; the random part was enlarged"),
    LAST_KNOWN_INCLUDED("A photo with an old (last-known) position is included"),
    ABNORMAL_INCLUDED("A photo taken in an abnormal magnetic field is included"),
    CHECK_NEARBY("A photo was taken where the magnetic field was unusual (check nearby)"),
    UNKNOWN_PHONE("Photos with no recorded phone are treated as one phone"),
    POSITION_DEFAULTED("A photo has no GPS accuracy; a default was used"),
    SAME_STATION("Several photos come from one spot; they count as one station for GPS, aiming and local disturbance"),
}

/** One term of the uncertainty budget: a 2x2 covariance in metres (east/north) and its 1-sigma semi-major axis. */
data class BudgetTerm(
    val name: String,
    /** True when more photos (from more stations) can reduce it; false for shared offsets. */
    val reducibleByMorePhotos: Boolean,
    val covEE: Double, val covEN: Double, val covNN: Double,
    /** For a shared offset: where a +1 sigma offset moves the fix, metres east/north. Null for random and multi-group terms. */
    val shiftEastM: Double? = null, val shiftNorthM: Double? = null,
) {
    val semiMajorM: Double get() = Ellipse.of(covEE, covEN, covNN).semiMajor
}

data class Ellipse(val semiMajor: Double, val semiMinor: Double, /** bearing of the major axis, degrees from north */ val orientationDeg: Double) {
    fun scaled(k: Double) = Ellipse(semiMajor * k, semiMinor * k, orientationDeg)

    companion object {
        /** 2-D 95% region = 1-sigma ellipse scaled by sqrt(chi2(2, 0.95)). */
        const val K95 = 2.447746830680816

        fun of(ee: Double, en: Double, nn: Double): Ellipse {
            val tr = ee + nn; val det = ee * nn - en * en
            val disc = sqrt(max(0.0, tr * tr / 4 - det))
            val l1 = tr / 2 + disc; val l2 = max(0.0, tr / 2 - disc)
            // eigenvector of l1: (en, l1 - ee) in (east, north); bearing = atan2(east, north)
            val ang = if (abs(en) < 1e-12 && ee >= nn) 90.0 else if (abs(en) < 1e-12) 0.0 else Math.toDegrees(atan2(en, l1 - ee))
            return Ellipse(sqrt(max(0.0, l1)), sqrt(l2), Angles.normalize360(ang) % 180.0)
        }
    }
}

/** A snapshot of one input as used (or left out), so the result can be checked or recomputed later (section 8.1). */
data class ReconcileInput(
    val observation: ReconcileObservation,
    val station: Int?,
    val randomSigmaDeg: Double,
    val sharedSigmaDeg: Double,
    val positionSigmaUsedM: Double?,
    val residualDeg: Double?,
    val normalizedResidual: Double?,
    val exclusion: Exclusion?,
) { val included: Boolean get() = exclusion == null }

data class ReconcileEstimate(
    val modelVersion: String,
    val latitude: Double, val longitude: Double,
    val covEE: Double, val covEN: Double, val covNN: Double,
    val budget: List<BudgetTerm>,
    val chi2: Double?, val dof: Int, val inflation: Double,
    val flags: Set<ReconcileFlag>,
    val inputs: List<ReconcileInput>,
    val stations: Int,
    val medianRangeM: Double,
    val featureSize: FeatureSize,
    val parameters: Map<String, Double>,
    val defaultsUsed: Boolean,
    val computedUtcIso: String?,
    /** Height above sea level of the aimed-at point (design 4.4), or null with [heightNote] saying why. */
    val height: ReconcileHeight? = null,
    val heightNote: String? = null,
) {
    val ellipse1Sigma: Ellipse get() = Ellipse.of(covEE, covEN, covNN)
    val ellipse95: Ellipse get() = ellipse1Sigma.scaled(Ellipse.K95)
}

/** One photo's own height for the aimed-at point, and how far it is from the combined height. */
data class ReconcileHeightInput(
    val id: String, val filename: String,
    val heightMslM: Double, val rangeM: Double, val elevationDeg: Double, val stationMslM: Double,
    val residualM: Double, val expectedSigmaM: Double,
)

/**
 * ESTIMATED height above mean sea level of the point at the photos' centre, from the reconciled position (design 4.4).
 * Each photo gives: station altitude + range x tan(elevation) + curvature less refraction. The range comes from the reconciled fix, so the
 * compass terms of the fix reach the height too; they are carried through the same linear map, never dropped. 1-sigma throughout.
 */
data class ReconcileHeight(
    val heightMslM: Double, val sigmaM: Double,
    /** Largest first. [HeightBudgetTerm.note] says when more photos will not reduce a term. */
    val budget: List<HeightBudgetTerm>,
    val inputs: List<ReconcileHeightInput>,
    val flags: List<String>,
    val assumptions: List<String>,
)

sealed interface ReconcileResult {
    data class Ok(val estimate: ReconcileEstimate) : ReconcileResult
    data class Refused(val reason: String, val inputs: List<ReconcileInput> = emptyList()) : ReconcileResult
}

object Reconcile {
    const val MODEL_VERSION = "umodel-1"

    /** Builds an observation from a record, or the reason it cannot be used at all (no user override can fix these). */
    fun inputOf(r: CaptureRecord): Pair<ReconcileObservation?, String?> {
        val lat = r.location.latitude; val lon = r.location.longitude
        if (lat == null || lon == null) return null to "no position"
        if (r.orientation.bearingStatus != BearingStatus.MEASURED.name) return null to "bearing not measured (camera near vertical)"
        if (r.validity.bearing == DataStatus.STALE.name) return null to "orientation was stale at capture"
        val b = r.orientation.trueBearingCorrectedDeg ?: return null to "no true bearing (no declination)"
        val acc = CompassAccuracy.values().firstOrNull { it.label.equals(r.orientation.sensorAccuracyLabel, ignoreCase = true) }
        val devKey = r.device?.key
        return ReconcileObservation(
            id = r.captureId, filename = r.originalFilename, latitude = lat, longitude = lon,
            positionSigmaM = r.location.horizontalAccuracyM?.takeIf { it.isFinite() && it > 0 },
            bearingTrueDeg = b, bearing = BearingSigma.defaultFor(acc),
            deviceGroup = devKey?.let { it + "|" + (r.calibration.epochId ?: "no-epoch") },
            deviceLabel = r.device?.label ?: "unknown phone",
            lastKnownLocation = r.location.isLastKnown, magneticBand = r.orientation.magnetic?.band ?: MagneticBand.NOT_MEASURED,
            accuracyLabel = r.orientation.sensorAccuracyLabel, epochId = r.calibration.epochId,
            elevationDeg = r.orientation.elevationCorrectedDeg?.takeIf { it.isFinite() && r.validity.elevation == DataStatus.MEASURED.name },
            stationMslM = r.location.altitudeMslM?.takeIf { it.isFinite() },
            altitudeSigmaM = r.location.verticalAccuracyM?.takeIf { it.isFinite() && it > 0 },
        ) to null
    }

    /**
     * Like [inputOf], but the bearing (and elevation) is the direction of a point TAPPED in the photo at (u, v) in the upright image, not the
     * photo's centre. Tapping the same thing in each photo removes most of the aiming error, so it pairs with [FeatureSize.POINT]. The pixel
     * direction adds the lens model's residual distortion (typically under 1 % of the field, ViewGeometry); it is not modelled separately.
     */
    fun inputOfTapped(r: CaptureRecord, u: Double, v: Double): Pair<ReconcileObservation?, String?> {
        val (o, why) = inputOf(r)
        if (o == null) return null to why
        if (!u.isFinite() || !v.isFinite() || abs(u) > 1.0 || abs(v) > 1.0) return null to "the tapped point lies outside the image"
        val d = ViewGeometry.forRecord(r, u, v) ?: return null to "no field of view or elevation recorded, so a tapped point has no direction"
        return o.copy(bearingTrueDeg = d.first, elevationDeg = o.elevationDeg?.let { d.second }) to null
    }

    /** One photo with the same thing tapped in it. */
    data class Tapped(val record: CaptureRecord, val u: Double, val v: Double)

    /** [reconcile] for points tapped in each photo (see [inputOfTapped]). */
    fun reconcileTapped(
        taps: List<Tapped>, featureSize: FeatureSize = FeatureSize.POINT, overrides: ReconcileOverrides = ReconcileOverrides(),
        params: ReconcileParameters = ReconcileParameters(), computedUtcIso: String? = null,
    ): ReconcileResult = runAll(taps.map { it.record to inputOfTapped(it.record, it.u, it.v) }, featureSize, overrides, params, computedUtcIso)

    private fun runAll(
        built: List<Pair<CaptureRecord, Pair<ReconcileObservation?, String?>>>, featureSize: FeatureSize, overrides: ReconcileOverrides,
        params: ReconcileParameters, computedUtcIso: String?,
    ): ReconcileResult {
        val unusable = ArrayList<ReconcileInput>(); val obs = ArrayList<ReconcileObservation>()
        for ((r, built1) in built) {
            val (o, why) = built1
            if (o != null) obs += o
            else unusable += ReconcileInput(ReconcileObservation(r.captureId, r.originalFilename, r.location.latitude ?: 0.0, r.location.longitude ?: 0.0,
                null, r.orientation.trueBearingCorrectedDeg ?: 0.0, BearingSigma.defaultFor(null), null), null, 0.0, 0.0, null, null, null, Exclusion(why!!, false))
        }
        return when (val res = solve(obs, featureSize, overrides, params, computedUtcIso)) {
            is ReconcileResult.Ok -> ReconcileResult.Ok(res.estimate.copy(inputs = res.estimate.inputs + unusable))
            is ReconcileResult.Refused -> res.copy(inputs = res.inputs + unusable)
        }
    }

    // ---- local plane -----------------------------------------------------------------------------------------------------
    private class Plane(val lat0: Double, val lon0: Double) {
        private val mN = GeoLocal.meridianRadius(lat0)
        private val mE = GeoLocal.primeVerticalRadius(lat0) * cos(Math.toRadians(lat0))
        fun x(lon: Double) = Math.toRadians(lon - lon0) * mE
        fun y(lat: Double) = Math.toRadians(lat - lat0) * mN
        fun lat(y: Double) = lat0 + Math.toDegrees(y / mN)
        fun lon(x: Double) = lon0 + Math.toDegrees(x / mE)
    }

    /** A sharing group: one unknown offset with [sigma] that moves every bearing by sens[i] * offset (radians). */
    private class Group(val name: String, val category: String, val reducible: Boolean, val sigma: Double, val sens: DoubleArray, val inflatable: Boolean,
                        /** For a GPS group: the station it moves and the axis (0 east, 1 north); -1 otherwise. */
                        val station: Int = -1, val axis: Int = -1)

    private class Obs(val x: Double, val y: Double, var bearingRad: Double, val randomRad: Double, val station: Int, val posSigma: Double)

    private class Fit(val x: Double, val y: Double, val a: Array<DoubleArray>, val residuals: DoubleArray, val weights: DoubleArray, val ranges: DoubleArray)

    /** Wilson-Hilferty approximation of the chi-square quantile (accurate to ~1% for dof >= 1). */
    fun chi2Quantile(dof: Int, p: Double): Double {
        val z = normalQuantile(p); val k = dof.toDouble()
        val t = 1 - 2 / (9 * k) + z * sqrt(2 / (9 * k))
        return k * t * t * t
    }

    /** Acklam's rational approximation to the standard normal quantile. */
    internal fun normalQuantile(p: Double): Double {
        require(p > 0 && p < 1)
        val a = doubleArrayOf(-39.69683028665376, 220.9460984245205, -275.9285104469687, 138.3577518672690, -30.66479806614716, 2.506628277459239)
        val b = doubleArrayOf(-54.47609879822406, 161.5858368580409, -155.6989798598866, 66.80131188771972, -13.28068155288572)
        val c = doubleArrayOf(-0.007784894002430293, -0.3223964580411365, -2.400758277161838, -2.549732539343734, 4.374664141464968, 2.938163982698783)
        val d = doubleArrayOf(0.007784695709041462, 0.3224671290700398, 2.445134137142996, 3.754408661907416)
        val lo = 0.02425
        return when {
            p < lo -> { val q = sqrt(-2 * Math.log(p)); (((((c[0] * q + c[1]) * q + c[2]) * q + c[3]) * q + c[4]) * q + c[5]) / ((((d[0] * q + d[1]) * q + d[2]) * q + d[3]) * q + 1) }
            p > 1 - lo -> { val q = sqrt(-2 * Math.log(1 - p)); -(((((c[0] * q + c[1]) * q + c[2]) * q + c[3]) * q + c[4]) * q + c[5]) / ((((d[0] * q + d[1]) * q + d[2]) * q + d[3]) * q + 1) }
            else -> { val q = p - 0.5; val r = q * q; (((((a[0] * r + a[1]) * r + a[2]) * r + a[3]) * r + a[4]) * r + a[5]) * q / (((((b[0] * r + b[1]) * r + b[2]) * r + b[3]) * r + b[4]) * r + 1) }
        }
    }

    private fun mul(a: Array<DoubleArray>, b: Array<DoubleArray>): Array<DoubleArray> =
        Array(a.size) { i -> DoubleArray(b[0].size) { k -> var t = 0.0; for (j in b.indices) t += a[i][j] * b[j][k]; t } }
    private fun transpose(a: Array<DoubleArray>): Array<DoubleArray> = Array(a[0].size) { i -> DoubleArray(a.size) { k -> a[k][i] } }

    /** Eigenvalues and eigenvectors (columns) of a small symmetric matrix, by cyclic Jacobi rotations. */
    internal fun jacobiEigen(m: Array<DoubleArray>): Pair<DoubleArray, Array<DoubleArray>> {
        val n = m.size; val a = Array(n) { m[it].copyOf() }; val v = Array(n) { i -> DoubleArray(n) { k -> if (i == k) 1.0 else 0.0 } }
        repeat(100) {
            var off = 0.0; for (i in 0 until n) for (k in i + 1 until n) off += a[i][k] * a[i][k]
            if (off < 1e-30) return DoubleArray(n) { a[it][it] } to v
            for (p in 0 until n) for (q in p + 1 until n) {
                if (abs(a[p][q]) < 1e-300) continue
                val theta = (a[q][q] - a[p][p]) / (2 * a[p][q])
                val t = (if (theta >= 0) 1.0 else -1.0) / (abs(theta) + sqrt(theta * theta + 1))
                val c = 1 / sqrt(t * t + 1); val sn = t * c
                for (k in 0 until n) { val akp = a[k][p]; val akq = a[k][q]; a[k][p] = c * akp - sn * akq; a[k][q] = sn * akp + c * akq }
                for (k in 0 until n) { val apk = a[p][k]; val aqk = a[q][k]; a[p][k] = c * apk - sn * aqk; a[q][k] = sn * apk + c * aqk }
                for (k in 0 until n) { val vkp = v[k][p]; val vkq = v[k][q]; v[k][p] = c * vkp - sn * vkq; v[k][q] = sn * vkp + c * vkq }
            }
        }
        return DoubleArray(n) { a[it][it] } to v
    }

    private fun wrapPi(a: Double): Double { var r = (a + Math.PI) % (2 * Math.PI); if (r < 0) r += 2 * Math.PI; return r - Math.PI }

    /** Per-observation weighting variance: everything that differs between stations (shared rotations excluded, as in 4.2). */
    private fun weightVar(o: Obs, r: Double, halfWidth: Double, localRad: Double): Double {
        val pos = o.posSigma / r; val aim = halfWidth / r
        return o.randomRad * o.randomRad + pos * pos + aim * aim + localRad * localRad
    }

    private fun gaussNewton(obs: List<Obs>, x0: Double, y0: Double, halfWidth: Double, localRad: Double, p: ReconcileParameters): Fit? {
        var x = x0; var y = y0
        repeat(p.maxIterations) { iter ->
            val n = obs.size
            val j = Array(n) { DoubleArray(2) }; val res = DoubleArray(n); val w = DoubleArray(n); val rr = DoubleArray(n)
            for ((i, o) in obs.withIndex()) {
                val dx = x - o.x; val dy = y - o.y; val r2 = dx * dx + dy * dy; val r = sqrt(r2)
                if (r < 1e-6) return null
                rr[i] = r
                j[i][0] = dy / r2; j[i][1] = -dx / r2
                res[i] = wrapPi(o.bearingRad - atan2(dx, dy))
                w[i] = 1.0 / weightVar(o, r, halfWidth, localRad)
            }
            var n00 = 0.0; var n01 = 0.0; var n11 = 0.0; var g0 = 0.0; var g1 = 0.0
            for (i in 0 until n) { n00 += w[i] * j[i][0] * j[i][0]; n01 += w[i] * j[i][0] * j[i][1]; n11 += w[i] * j[i][1] * j[i][1]; g0 += w[i] * j[i][0] * res[i]; g1 += w[i] * j[i][1] * res[i] }
            val det = n00 * n11 - n01 * n01
            if (!det.isFinite() || abs(det) < 1e-30) return null
            val i00 = n11 / det; val i01 = -n01 / det; val i11 = n00 / det
            val dxs = i00 * g0 + i01 * g1; val dys = i01 * g0 + i11 * g1
            // damp huge first steps so a poor start cannot jump through a station
            val step = hypot(dxs, dys); val maxStep = max(1.0, rr.minOrNull()!! * 0.5)
            val s = if (step > maxStep) maxStep / step else 1.0
            x += dxs * s; y += dys * s
            if (step * s < p.convergeM && s == 1.0) {
                val a = Array(2) { DoubleArray(n) }
                for (i in 0 until n) { a[0][i] = (i00 * j[i][0] + i01 * j[i][1]) * w[i]; a[1][i] = (i01 * j[i][0] + i11 * j[i][1]) * w[i] }
                // residuals at the final point
                val fres = DoubleArray(n); val fr = DoubleArray(n)
                for ((i, o) in obs.withIndex()) { val dx = x - o.x; val dy = y - o.y; fr[i] = hypot(dx, dy); fres[i] = wrapPi(o.bearingRad - atan2(dx, dy)) }
                return Fit(x, y, a, fres, w, fr)
            }
            if (iter == p.maxIterations - 1) return null
        }
        return null
    }

    /** Intersection of two bearing lines; null if parallel. */
    private fun intersect(a: Obs, b: Obs): Pair<Double, Double>? {
        val ax = sin(a.bearingRad); val ay = cos(a.bearingRad); val bx = sin(b.bearingRad); val by = cos(b.bearingRad)
        val det = ax * (-by) - ay * (-bx)
        if (abs(det) < 1e-9) return null
        val t = ((b.x - a.x) * (-by) - (b.y - a.y) * (-bx)) / det
        return (a.x + t * ax) to (a.y + t * ay)
    }

    private fun crossingDeg(a: Obs, b: Obs): Double {
        val d = abs(Math.toDegrees(wrapPi(a.bearingRad - b.bearingRad)))
        return minOf(d, 180.0 - d)
    }

    fun reconcile(
        records: List<CaptureRecord>, featureSize: FeatureSize = FeatureSize.POINT, overrides: ReconcileOverrides = ReconcileOverrides(),
        params: ReconcileParameters = ReconcileParameters(), computedUtcIso: String? = null,
    ): ReconcileResult = runAll(records.map { it to inputOf(it) }, featureSize, overrides, params, computedUtcIso)

    fun solve(
        all: List<ReconcileObservation>, featureSize: FeatureSize = FeatureSize.POINT, overrides: ReconcileOverrides = ReconcileOverrides(),
        params: ReconcileParameters = ReconcileParameters(), computedUtcIso: String? = null,
    ): ReconcileResult {
        val flags = LinkedHashSet<ReconcileFlag>()
        // ---- rule and user exclusions (6.1) ----
        val exclusions = LinkedHashMap<String, Exclusion>()
        for (o in all) {
            val userReason = overrides.excluded[o.id]
            if (userReason != null) { exclusions[o.id] = Exclusion(userReason, true); continue }
            if (o.lastKnownLocation && o.id !in overrides.includeLastKnown) { exclusions[o.id] = Exclusion("position is an old last-known fix (can be included)", false); continue }
            if (o.magneticBand == MagneticBand.ABNORMAL && o.id !in overrides.includeAbnormal) { exclusions[o.id] = Exclusion("abnormal magnetic field (can be included)", false); continue }
            if (!o.bearingTrueDeg.isFinite()) { exclusions[o.id] = Exclusion("bearing is not a number", false) }
        }
        val used = all.filter { it.id !in exclusions }
        fun snapshot(extra: Map<String, Triple<Int, Double, Double?>> = emptyMap(), stationOf: Map<String, Int> = emptyMap(), posUsed: Map<String, Double> = emptyMap()) =
            all.map { o -> ReconcileInput(o, stationOf[o.id], o.bearing.randomDeg, o.bearing.sharedDeg, posUsed[o.id],
                extra[o.id]?.second, extra[o.id]?.third, exclusions[o.id]) }
        if (used.size < 2) return ReconcileResult.Refused("Needs at least 2 usable photos; ${used.size} left after exclusions", snapshot())
        if (used.any { it.lastKnownLocation }) flags += ReconcileFlag.LAST_KNOWN_INCLUDED
        if (used.any { it.magneticBand == MagneticBand.ABNORMAL }) flags += ReconcileFlag.ABNORMAL_INCLUDED
        if (used.any { it.magneticBand == MagneticBand.CHECK_NEARBY }) flags += ReconcileFlag.CHECK_NEARBY
        if (used.any { it.positionSigmaM == null }) flags += ReconcileFlag.POSITION_DEFAULTED
        if (used.any { it.deviceGroup == null }) flags += ReconcileFlag.UNKNOWN_PHONE

        // ---- plane, stations (photos within max(10 m, 2x the larger sigma) of a station's first photo share it) ----
        val plane = Plane(used.map { it.latitude }.average(), used.map { it.longitude }.average())
        val pos = used.map { (it.positionSigmaM ?: params.defaultPositionSigmaM) }
        val px = used.map { plane.x(it.longitude) }; val py = used.map { plane.y(it.latitude) }
        val stationOfIdx = IntArray(used.size) { -1 }; val heads = ArrayList<Int>()
        for (i in used.indices) {
            val s = heads.indexOfFirst { h -> hypot(px[i] - px[h], py[i] - py[h]) <= max(params.minStationSeparationM, 2 * max(pos[i], pos[h])) }
            if (s >= 0) stationOfIdx[i] = s else { stationOfIdx[i] = heads.size; heads += i }
        }
        val nStations = heads.size
        val stationMap = used.indices.associate { used[it].id to stationOfIdx[it] }
        val posMap = used.indices.associate { used[it].id to pos[it] }
        if (nStations < 2) return ReconcileResult.Refused("All photos are from one spot: one spot gives a direction, not a position", snapshot(stationOf = stationMap, posUsed = posMap))
        if (nStations < used.size) flags += ReconcileFlag.SAME_STATION
        // a station's GPS sigma is its least accurate photo's (its photos share one GPS error)
        val stationSigma = DoubleArray(nStations) { s -> used.indices.filter { stationOfIdx[it] == s }.maxOf { pos[it] } }
        val o = used.indices.map { i -> Obs(px[i], py[i], Math.toRadians(used[i].bearingTrueDeg), Math.toRadians(used[i].bearing.randomDeg), stationOfIdx[i], stationSigma[stationOfIdx[i]]) }

        // ---- geometry ----
        var best: Pair<Int, Int>? = null; var bestAngle = -1.0
        for (i in o.indices) for (k in i + 1 until o.size) if (o[i].station != o[k].station) {
            val c = crossingDeg(o[i], o[k]); if (c > bestAngle) { bestAngle = c; best = i to k }
        }
        if (best == null || bestAngle < params.minCrossingDeg)
            return ReconcileResult.Refused("Geometry too weak: the lines cross at most ${"%.1f".format(bestAngle.coerceAtLeast(0.0))}° (need ${params.minCrossingDeg.toInt()}°)", snapshot(stationOf = stationMap, posUsed = posMap))
        val start = intersect(o[best.first], o[best.second])
            ?: return ReconcileResult.Refused("Geometry too weak: the best pair of lines is parallel", snapshot(stationOf = stationMap, posUsed = posMap))
        // the best-crossing pair must meet in front of both cameras
        for (i in listOf(best.first, best.second)) {
            if ((start.first - o[i].x) * sin(o[i].bearingRad) + (start.second - o[i].y) * cos(o[i].bearingRad) <= 0)
                return ReconcileResult.Refused("The lines cross behind the camera of ${used[i].filename}", snapshot(stationOf = stationMap, posUsed = posMap))
        }
        val halfWidth = featureSize.widthM / 2
        val localRad = Math.toRadians(params.localDisturbanceDeg)
        val fit = gaussNewton(o, start.first, start.second, halfWidth, localRad, params)
            ?: return ReconcileResult.Refused("The solution did not converge; the uncertainty cannot be stated reliably", snapshot(stationOf = stationMap, posUsed = posMap))

        // behind a station: the fitted direction differs from the measured one by more than 90°
        for (i in o.indices) if (abs(fit.residuals[i]) > Math.PI / 2)
            return ReconcileResult.Refused("The fix lies behind the camera of ${used[i].filename}", snapshot(stationOf = stationMap, posUsed = posMap))
        if (fit.ranges.max() > params.maxRangeM)
            return ReconcileResult.Refused("The fix is more than ${(params.maxRangeM / 1000).toInt()} km away", snapshot(stationOf = stationMap, posUsed = posMap))

        // ---- sharing groups (sensitivities at the solution) ----
        val n = o.size
        val groups = ArrayList<Group>()
        for (s in 0 until nStations) {
            val members = o.indices.filter { o[it].station == s }
            val e = DoubleArray(n); val nn = DoubleArray(n); val aim = DoubleArray(n); val loc = DoubleArray(n)
            for (i in members) {
                val dx = fit.x - o[i].x; val dy = fit.y - o[i].y; val r2 = dx * dx + dy * dy
                e[i] = -dy / r2; nn[i] = dx / r2; aim[i] = 1.0 / sqrt(r2); loc[i] = 1.0
            }
            groups += Group("GPS east, station ${s + 1}", "gps", true, stationSigma[s], e, true, s, 0)
            groups += Group("GPS north, station ${s + 1}", "gps", true, stationSigma[s], nn, true, s, 1)
            if (halfWidth > 0) groups += Group("aiming, station ${s + 1}", "aim", true, halfWidth, aim, true)
            if (localRad > 0) groups += Group("local disturbance, station ${s + 1}", "local", true, localRad, loc, true)
        }
        val devKeys = used.map { it.deviceGroup ?: "unknown" }.distinct()
        for (k in devKeys) {
            val members = used.indices.filter { (used[it].deviceGroup ?: "unknown") == k }
            val sens = DoubleArray(n).also { a -> members.forEach { a[it] = 1.0 } }
            val sigma = Math.toRadians(members.maxOf { used[it].bearing.sharedDeg })
            groups += Group("shared compass offset, ${used[members.first()].deviceLabel}", "compass", false, sigma, sens, false)
        }
        if (params.declinationSigmaDeg > 0) groups += Group("declination model", "decl", false, Math.toRadians(params.declinationSigmaDeg), DoubleArray(n) { 1.0 }, false)

        // ---- consistency (4.3) ----
        // Residuals r = (I - J A) e, so Cov(r) = (I - J A) Σ (I - J A)ᵀ with the FULL Σ. Testing r against Cov(r) (pseudo-inverse) means a known
        // source of disagreement, such as two phones with different compass offsets, is not mistaken for photos that disagree.
        val sigmaFull = Array(n) { i -> DoubleArray(n) { k -> if (i == k) o[i].randomRad * o[i].randomRad else 0.0 } }
        for (g in groups) for (i in 0 until n) if (g.sens[i] != 0.0) for (k in 0 until n) sigmaFull[i][k] += g.sigma * g.sigma * g.sens[i] * g.sens[k]
        val jac = Array(n) { i -> val dx = fit.x - o[i].x; val dy = fit.y - o[i].y; val r2 = dx * dx + dy * dy; doubleArrayOf(dy / r2, -dx / r2) }
        val proj = Array(n) { i -> DoubleArray(n) { k -> (if (i == k) 1.0 else 0.0) - (jac[i][0] * fit.a[0][k] + jac[i][1] * fit.a[1][k]) } }
        val covR = mul(mul(proj, sigmaFull), transpose(proj))
        val residualSigma = DoubleArray(n) { sqrt(max(0.0, covR[it][it])) }
        var chi2: Double? = null; var inflation = 1.0; var dof = 0
        val (vals, vecs) = jacobiEigen(covR)
        val maxVal = vals.maxOrNull() ?: 0.0
        val keep = vals.indices.filter { vals[it] > maxVal * 1e-9 }
        dof = keep.size
        if (n <= 2 || dof == 0) { flags += ReconcileFlag.NO_CHECK; dof = 0 }
        else {
            chi2 = keep.sumOf { j -> val proj1 = (0 until n).sumOf { vecs[it][j] * fit.residuals[it] }; proj1 * proj1 / vals[j] }
            if (chi2 > chi2Quantile(dof, params.chi2Level)) { flags += ReconcileFlag.DISAGREE; inflation = sqrt(chi2 / dof) }
        }

        // ---- covariance A Σ Aᵀ, kept term by term ----
        val a = fit.a
        val infl2 = inflation * inflation
        var tEE = 0.0; var tEN = 0.0; var tNN = 0.0
        val budget = ArrayList<BudgetTerm>()
        // random (diagonal)
        run {
            var ee = 0.0; var en = 0.0; var nn = 0.0
            for (i in 0 until n) { val v = o[i].randomRad * o[i].randomRad * infl2; ee += a[0][i] * a[0][i] * v; en += a[0][i] * a[1][i] * v; nn += a[1][i] * a[1][i] * v }
            budget += BudgetTerm("random compass (per photo)", true, ee, en, nn); tEE += ee; tEN += en; tNN += nn
        }
        val byCategory = LinkedHashMap<String, DoubleArray>()
        for (g in groups) {
            var sx = 0.0; var sy = 0.0
            for (i in 0 until n) { sx += a[0][i] * g.sens[i]; sy += a[1][i] * g.sens[i] }
            val f = if (g.inflatable) infl2 else 1.0
            val ee = g.sigma * g.sigma * sx * sx * f; val en = g.sigma * g.sigma * sx * sy * f; val nn = g.sigma * g.sigma * sy * sy * f
            tEE += ee; tEN += en; tNN += nn
            if (g.reducible) byCategory.getOrPut(g.category) { DoubleArray(3) }.let { it[0] += ee; it[1] += en; it[2] += nn }
            else budget += BudgetTerm(g.name, false, ee, en, nn, shiftEastM = g.sigma * sx, shiftNorthM = g.sigma * sy)
        }
        val catName = mapOf("gps" to "GPS position", "aim" to "aiming (${featureSize.label})", "local" to "local magnetic disturbance (assumed)")
        for ((cat, c) in byCategory) budget += BudgetTerm(catName[cat] ?: cat, true, c[0], c[1], c[2])
        budget.sortByDescending { it.semiMajorM }

        // ---- linearity: a +1 sigma change of any single input must not move the fix by more than half the median range ----
        val median = fit.ranges.sorted().let { s -> if (s.size % 2 == 1) s[s.size / 2] else (s[s.size / 2 - 1] + s[s.size / 2]) / 2 }
        val limit = params.linearityRangeFraction * median
        val perturbations = ArrayList<DoubleArray>()
        for (i in 0 until n) perturbations += DoubleArray(n).also { it[i] = sqrt(1.0 / fit.weights[i]) }
        for (g in groups) if (!g.reducible || g.category == "local") perturbations += DoubleArray(n) { g.sens[it] * g.sigma }
        for (d in perturbations) {
            val po = o.mapIndexed { i, ob -> Obs(ob.x, ob.y, ob.bearingRad + d[i], ob.randomRad, ob.station, ob.posSigma) }
            val pf = gaussNewton(po, fit.x, fit.y, halfWidth, localRad, params)
            if (pf == null || hypot(pf.x - fit.x, pf.y - fit.y) > limit)
                return ReconcileResult.Refused("A one-sigma change of a single input moves the fix too far; the uncertainty cannot be stated reliably", snapshot(stationOf = stationMap, posUsed = posMap))
        }

        val resMap = used.indices.associate { i ->
            used[i].id to Triple(stationOfIdx[i], Math.toDegrees(fit.residuals[i]), if (residualSigma[i] > 0) fit.residuals[i] / residualSigma[i] else null)
        }
        // local disturbance, aiming and declination sigmas are always defaults today, so the banner shows until they are measured
        val defaults = true
        flags += ReconcileFlag.DEFAULTS_USED
        val (height, heightNote) = heightStage(used, o, fit, groups, inflation, stationOfIdx, stationSigma, flags, params, halfWidth, localRad)
        return ReconcileResult.Ok(ReconcileEstimate(
            modelVersion = MODEL_VERSION, latitude = plane.lat(fit.y), longitude = plane.lon(fit.x),
            covEE = tEE, covEN = tEN, covNN = tNN, budget = budget, chi2 = chi2, dof = dof, inflation = inflation,
            flags = flags, inputs = snapshot(resMap, stationMap, posMap), stations = nStations, medianRangeM = median,
            featureSize = featureSize, parameters = params.asMap() + ("feature_width_m" to featureSize.widthM),
            defaultsUsed = defaults, computedUtcIso = computedUtcIso, height = height, heightNote = heightNote,
        ))
    }

    /**
     * Height of the aimed-at point (design 4.4). Every error source is a separate term: random elevation per photo, the elevation offset per
     * phone, GPS altitude per station, and every term of the horizontal fix, pushed through the fix's linear map A (and, for GPS, through the
     * station's own shift, which changes the range directly). Terms are summed as signed shifts within a group, then in quadrature.
     */
    private fun heightStage(
        used: List<ReconcileObservation>, o: List<Obs>, fit: Fit, groups: List<Group>, inflation: Double,
        stationOfIdx: IntArray, stationSigma: DoubleArray, flags: Set<ReconcileFlag>, p: ReconcileParameters, halfWidth: Double, localRad: Double,
    ): Pair<ReconcileHeight?, String?> {
        val n = o.size
        val withData = (0 until n).filter { used[it].elevationDeg?.isFinite() == true && used[it].stationMslM?.isFinite() == true }
        if (withData.isEmpty()) return null to "No height: no photo has both a measured elevation angle and a sea-level altitude"
        val hi = withData.filter { abs(used[it].elevationDeg!!) <= p.maxHeightElevationDeg }
        if (hi.isEmpty()) return null to "No height: every photo was aimed within ${(90 - p.maxHeightElevationDeg).toInt()}° of straight up or down"
        val curv = (1 - TargetEstimator.REFRACTION_K) / (2 * TargetEstimator.EARTH_RADIUS_M)
        val ux = DoubleArray(n); val uy = DoubleArray(n); val k = DoubleArray(n); val dEl = DoubleArray(n); val h = DoubleArray(n)
        for (i in hi) {
            val dx = fit.x - o[i].x; val dy = fit.y - o[i].y; val d = hypot(dx, dy)
            val e = Math.toRadians(used[i].elevationDeg!!); val t = tan(e); val c = cos(e)
            ux[i] = dx / d; uy[i] = dy / d
            k[i] = t + 2 * d * curv            // dh/d(range)
            dEl[i] = d / (c * c)               // dh/d(elevation), per radian
            h[i] = used[i].stationMslM!! + d * t + d * d * curv
        }
        val nSt = stationSigma.size
        var altDefaulted = false
        val zSig = DoubleArray(nSt) { s ->
            hi.filter { stationOfIdx[it] == s }.maxOfOrNull { i -> used[i].altitudeSigmaM ?: run { altDefaulted = true; p.altitudeSigmaFactor * stationSigma[s] } } ?: 0.0
        }
        val er = Math.toRadians(p.elevationRandomDeg)
        val varI = DoubleArray(n) { i -> if (i in hi) (dEl[i] * er).let { it * it } + zSig[stationOfIdx[i]].let { it * it } else 0.0 }
        val wRaw = DoubleArray(n) { i -> if (i in hi && varI[i] > 0) 1 / varI[i] else 0.0 }
        val wSum = wRaw.sum()
        if (!(wSum > 0) || !wSum.isFinite()) return null to "No height: its uncertainty cannot be stated"
        val w = DoubleArray(n) { wRaw[it] / wSum }
        val height = hi.sumOf { w[it] * h[it] }

        class Acc(var sumSq: Double = 0.0, val sharedWith: String, val note: String?)
        val terms = LinkedHashMap<String, Acc>()
        fun add(name: String, delta: Double, sharedWith: String, note: String?) { terms.getOrPut(name) { Acc(sharedWith = sharedWith, note = note) }.sumSq += delta * delta }
        val notReduced = "more photos will not reduce this"
        for (i in hi) add("Elevation angle, random", w[i] * dEl[i] * er, "each photo", "±${p.elevationRandomDeg}° per photo, default")
        for (key in hi.map { used[it].deviceGroup ?: "unknown" }.distinct()) {
            val m = hi.filter { (used[it].deviceGroup ?: "unknown") == key }
            add("Elevation zero offset, ${used[m.first()].deviceLabel}", Math.toRadians(p.elevationOffsetDeg) * m.sumOf { w[it] * dEl[it] },
                "this phone and calibration", "±${p.elevationOffsetDeg}° default; $notReduced")
        }
        for (s in 0 until nSt) add("GPS altitude", zSig[s] * hi.filter { stationOfIdx[it] == s }.sumOf { w[it] }, "each spot", "the receiver's vertical accuracy" + if (altDefaulted) " (or a default)" else "")
        // the fix: H moves by g . (shift of the fix) for every bearing term
        val gx = hi.sumOf { w[it] * k[it] * ux[it] }; val gy = hi.sumOf { w[it] * k[it] * uy[it] }
        for (j in 0 until n) { val v = o[j].randomRad * inflation; add("Range from the fix: random compass", gx * fit.a[0][j] * v + gy * fit.a[1][j] * v, "each photo", null) }
        for (g in groups) {
            var sx = 0.0; var sy = 0.0
            for (j in 0 until n) { sx += fit.a[0][j] * g.sens[j]; sy += fit.a[1][j] * g.sens[j] }
            val f = if (g.inflatable) inflation else 1.0
            var delta = g.sigma * f * (gx * sx + gy * sy)
            if (g.station >= 0) delta += g.sigma * f * hi.filter { stationOfIdx[it] == g.station }.sumOf { w[it] * k[it] * (if (g.axis == 0) ux[it] else uy[it]) }
            when (g.category) {
                "compass" -> add("Range from the fix: ${g.name}", delta, "this phone and calibration", notReduced)
                "decl" -> add("Range from the fix: declination model", delta, "this region", notReduced)
                "gps" -> add("Range from the fix: GPS position", delta, "each spot", null)
                "aim" -> add("Range from the fix: aiming", delta, "each spot", null)
                else -> add("Range from the fix: local magnetic disturbance (assumed)", delta, "each spot", null)
            }
        }
        val budget = terms.map { (name, a) -> HeightBudgetTerm(name, sqrt(a.sumSq), a.sharedWith, a.note) }.filter { it.sigmaM > 0 }.sortedByDescending { it.sigmaM }
        val sigma = sqrt(budget.sumOf { it.sigmaM * it.sigmaM })
        if (!sigma.isFinite() || !height.isFinite()) return null to "No height: its uncertainty cannot be stated"

        val inputs = hi.map { i ->
            ReconcileHeightInput(used[i].id, used[i].filename, h[i], fit.ranges[i], used[i].elevationDeg!!, used[i].stationMslM!!, h[i] - height, sqrt(varI[i]))
        }
        val hf = ArrayList<String>()
        // The fix moves along a curve when every bearing rotates together, so the height can move unevenly. Re-solve at +-1 sigma of each shared
        // compass offset; when the two sides differ a lot, say so (the +- shown stays the first-order figure).
        for (g in groups.filter { it.category == "compass" }) {
            fun at(sign: Double): Double? {
                val po = o.mapIndexed { i, ob -> Obs(ob.x, ob.y, ob.bearingRad + sign * g.sigma * g.sens[i], ob.randomRad, ob.station, ob.posSigma) }
                val pf = gaussNewton(po, fit.x, fit.y, halfWidth, localRad, p) ?: return null
                return hi.sumOf { i -> val d = hypot(pf.x - o[i].x, pf.y - o[i].y); w[i] * (used[i].stationMslM!! + d * tan(Math.toRadians(used[i].elevationDeg!!)) + d * d * curv) }
            }
            val up = at(1.0) ?: continue; val down = at(-1.0) ?: continue
            val a1 = abs(up - height); val a2 = abs(down - height)
            if (maxOf(a1, a2) >= 0.05 && abs(a1 - a2) > 0.25 * maxOf(a1, a2))
                hf += "The ${g.name} moves the height unevenly: about ${UncertaintyFormat.sigma(a1)} m one way and ${UncertaintyFormat.sigma(a2)} m the other for ±1σ; the ± shown is the first-order figure"
        }
        if (hi.size == 1) hf += "One photo gives the height: there is no check on it"
        inputs.filter { hi.size > 1 && it.expectedSigmaM > 0 && abs(it.residualM) > p.heightResidualLimit * it.expectedSigmaM }.forEach {
            hf += "${it.filename} gives a height ${UncertaintyFormat.sigma(abs(it.residualM))} m ${if (it.residualM > 0) "above" else "below"} the combined value (expected ±${UncertaintyFormat.sigma(it.expectedSigmaM)} m)"
        }
        if (ReconcileFlag.DISAGREE in flags) hf += "The photos disagree on the position, so the range (and the height) is less certain"
        if (altDefaulted) hf += "A photo has no GPS vertical accuracy; ${p.altitudeSigmaFactor}× its horizontal accuracy was used"
        val left = n - hi.size
        if (left > 0) hf += "$left photo(s) left out of the height (no measured elevation or altitude, or aimed too steeply)"
        if (fit.ranges.max() > 1000) hf += "Over 1 km: earth curvature and standard refraction (k = ${TargetEstimator.REFRACTION_K}) are applied; real refraction varies with the weather"
        val assumptions = listOf(
            "Every photo's centre was on the same point of the feature",
            "Sea-level altitude is the phone's GPS altitude (usually 1.5 to 2 times less certain than its horizontal position)",
            "Earth curvature and standard refraction (k = ${TargetEstimator.REFRACTION_K}) are applied",
        )
        return ReconcileHeight(height, sigma, budget, inputs, hf, assumptions) to null
    }
}

/** Plain-language wording (section 7). Never "accurate", "confirmed" or "verified". */
object ReconcileText {
    const val LEVEL = "1σ, about 68%"
    const val AGREEMENT_CAVEAT = "Photos agreeing does not show the compass is right: a shared offset moves every line together."

    fun summary(e: ReconcileEstimate): String {
        val total = e.ellipse1Sigma.semiMajor
        return "ESTIMATED position ±${UncertaintyFormat.sigma(total)} m ($LEVEL), from ${e.inputs.count { it.included }} photos at ${e.stations} spots. " +
            "95% ellipse ${UncertaintyFormat.sigma(e.ellipse95.semiMajor)} × ${UncertaintyFormat.sigma(e.ellipse95.semiMinor)} m."
    }

    fun budgetLines(e: ReconcileEstimate): List<String> = e.budget.filter { it.semiMajorM >= 0.05 }.map { t ->
        "${t.name}: ${UncertaintyFormat.sigma(t.semiMajorM)} m" + if (t.reducibleByMorePhotos) "" else " (more photos will not reduce this)"
    }

    fun residualLines(e: ReconcileEstimate): List<String> = e.inputs.map { i ->
        when {
            i.exclusion != null -> "${i.observation.filename}: left out by ${if (i.exclusion.byUser) "you" else "the rules"}: ${i.exclusion.reason}"
            i.residualDeg != null && i.normalizedResidual != null -> {
                val expected = abs(i.residualDeg / i.normalizedResidual).takeIf { it.isFinite() }
                "${i.observation.filename}: misses the combined fix by ${"%.1f".format(abs(i.residualDeg))}°" + (expected?.let { ", expected ±${"%.1f".format(it)}°" } ?: "")
            }
            else -> i.observation.filename
        }
    }

    fun flagLines(e: ReconcileEstimate): List<String> = e.flags.map { it.text } + AGREEMENT_CAVEAT

    private const val FT_PER_M = 1.0 / 0.3048

    /** The height of the aimed-at point (design 4.4), or why there is none. Imperial leads with feet and always keeps the metric value. */
    fun heightSummary(e: ReconcileEstimate, units: UnitSystem = UnitSystem.METRIC): String? {
        val h = e.height ?: return e.heightNote
        val metric = "${UncertaintyFormat.value(h.heightMslM, h.sigmaM)} m ±${UncertaintyFormat.sigma(h.sigmaM)} m"
        val head = if (units == UnitSystem.METRIC) "Height above sea level ≈ $metric ($LEVEL)"
            else "Height above sea level ≈ ${UncertaintyFormat.value(h.heightMslM * FT_PER_M, h.sigmaM * FT_PER_M)} ft ±${UncertaintyFormat.sigma(h.sigmaM * FT_PER_M)} ft ($LEVEL); metric $metric"
        return "$head, of the point at the photos' centre. ESTIMATED from ${h.inputs.size} photo${if (h.inputs.size == 1) "" else "s"}."
    }

    fun heightBudgetLines(e: ReconcileEstimate, units: UnitSystem = UnitSystem.METRIC): List<String> = e.height?.budget?.filter { it.sigmaM >= 0.05 }?.map { t ->
        val v = if (units == UnitSystem.METRIC) "±${UncertaintyFormat.sigma(t.sigmaM)} m" else "±${UncertaintyFormat.sigma(t.sigmaM * FT_PER_M)} ft (±${UncertaintyFormat.sigma(t.sigmaM)} m)"
        "${t.name}: $v" + (t.note?.let { " ($it)" } ?: "")
    } ?: emptyList()
}
