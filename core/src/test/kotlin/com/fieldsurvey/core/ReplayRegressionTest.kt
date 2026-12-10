package com.fieldsurvey.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.util.Locale

/**
 * Sensor-replay regression harness. Each fixture in `src/test/resources/replay/` is a sensor log (the same CSV the app records) with
 * `probe` events marking where to evaluate the measurement chain. [ReplayEngine] runs each probe through the shipped code
 * (selection -> pose -> user offsets -> declination -> target estimate) and the text it produces is compared with a committed
 * `<name>.golden.txt`. A change that silently alters validated behaviour therefore fails here, and a deliberate change has to
 * regenerate the golden files in the same commit, where a reviewer can read the diff.
 *
 * Probes that carry `truth=` (values built independently in tools/make_replay_fixtures.py) are also checked against that truth,
 * so the golden files cannot simply enshrine a wrong answer for those cases.
 *
 * Regenerate after an intended change:  REPLAY_UPDATE=1 REPLAY_GOLDEN_DIR=core/src/test/resources/replay  (then run this test class)
 */
class ReplayRegressionTest {
    private fun resource(path: String): String =
        javaClass.getResource(path)?.readText() ?: throw AssertionError("missing test resource $path")

    private fun fixtures(): List<String> = resource("/replay/index.txt").lines().map { it.trim() }.filter { it.isNotEmpty() }

    @Test fun everyFixtureIsListedParsesCleanlyAndHasProbes() {
        val listed = fixtures().toSet()
        assertTrue(listed.size >= 7)
        for (name in listed) {
            val log = SensorLogParser.parse(resource("/replay/$name.csv"))
            assertEquals("$name: malformed lines", 0, log.skippedLines)
            assertTrue("$name: no orientation samples", log.orientation.isNotEmpty())
            assertTrue("$name: no probes", ReplayEngine.probes(log).isNotEmpty())
        }
    }

    @Test fun independentlyBuiltTruthMatchesTheReplayedPose() {
        var checked = 0
        for (name in fixtures()) {
            val log = SensorLogParser.parse(resource("/replay/$name.csv"))
            for (p in ReplayEngine.probes(log)) {
                val t = p.truth ?: continue
                val pose = log.poseAt(p.ns, p.rotation)!!
                assertEquals("$name/${p.name} bearing", 0.0, Angles.normalize180(t[0] - pose.bearingDeg!!), 1e-3)
                assertEquals("$name/${p.name} elevation", t[1], pose.elevationDeg, 1e-3)
                assertEquals("$name/${p.name} roll", t[2], pose.rollDeg!!, 1e-3)
                checked++
            }
        }
        assertTrue("expected several truth probes, got $checked", checked >= 8)
    }

    @Test fun independentlyBuiltHeightTruthMatchesTheReplayedHeight() {
        var checked = 0
        for (name in fixtures()) {
            val log = SensorLogParser.parse(resource("/replay/$name.csv"))
            for (p in ReplayEngine.probes(log)) {
                val truth = p.height?.truthM ?: continue
                val r = ReplayEngine.heightOf(log, p) as? HeightResult.Ok ?: throw AssertionError("$name/${p.name}: expected a height, got ${ReplayEngine.heightOf(log, p)}")
                assertEquals("$name/${p.name} height", truth, r.estimate.heightM, 2e-3)
                checked++
            }
        }
        assertTrue("expected several height truth probes, got $checked", checked >= 5)
    }

    @Test fun replayMatchesTheCommittedGoldenOutput() {
        val update = System.getenv("REPLAY_UPDATE") == "1"
        val dir = System.getenv("REPLAY_GOLDEN_DIR")?.let { File(it) }
        val failures = ArrayList<String>()
        for (name in fixtures()) {
            val log = SensorLogParser.parse(resource("/replay/$name.csv"))
            val actual = ReplayEngine.render(name, log)
            if (update) { requireNotNull(dir) { "set REPLAY_GOLDEN_DIR" }; File(dir, "$name.golden.txt").writeText(actual); continue }
            val golden = javaClass.getResource("/replay/$name.golden.txt")?.readText()
            when {
                golden == null -> failures += "$name: no golden file (generate with REPLAY_UPDATE=1)"
                golden != actual -> failures += "$name: output changed\n" + firstDifference(golden, actual)
            }
        }
        if (failures.isNotEmpty()) fail("Replay output differs from the committed golden files. If this is an intended behaviour change, " +
            "regenerate them in the same commit.\n" + failures.joinToString("\n"))
    }

    @Test fun theHarnessActuallyDetectsAChange() {
        // Guards the guard: a one-degree heading offset or a dropped staleness edge must change the rendered text.
        val log = SensorLogParser.parse(resource("/replay/corrections_and_target.csv"))
        val base = ReplayEngine.render("x", log)
        assertTrue(base != ReplayEngine.render("x", log, extraHeadingOffsetDeg = 1.0))
        val edges = SensorLogParser.parse(resource("/replay/timing_edges.csv"))
        assertTrue(ReplayEngine.render("x", edges).contains("edge=BEFORE_OLDEST") && ReplayEngine.render("x", edges).contains("edge=AFTER_NEWEST"))
    }

    private fun firstDifference(golden: String, actual: String): String {
        val g = golden.lines(); val a = actual.lines()
        for (i in 0 until maxOf(g.size, a.size)) if (g.getOrNull(i) != a.getOrNull(i))
            return "  line ${i + 1}\n    golden: ${g.getOrNull(i)}\n    actual: ${a.getOrNull(i)}"
        return "  (no line difference)"
    }
}

/** Test-side driver: reads `probe` events and evaluates the shipped measurement chain at each. Pure, deterministic, no Android. */
object ReplayEngine {
    class Probe(val ns: Long, val name: String, val rotation: ScreenRotation, val truth: List<Double>?,
                val calib: CalibrationOffsets, val declinationDeg: Double?, val cameraHeightM: Double?, val knownAltM: Double?,
                val height: HeightSpec? = null)

    /** A photographic-height probe: the camera optics, the four tap coordinates and one distance source, plus an independently built expected height. */
    class HeightSpec(val hFov: Double, val vFov: Double, val imagePx: Int, val taps: List<Double>, val distance: HeightDistance, val truthM: Double?)

    private fun kv(text: String): Map<String, String> =
        text.removePrefix("probe").trim().split(' ').filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') }

    fun probes(log: SensorLog): List<Probe> = log.events.filter { it.text.startsWith("probe") }.map { e ->
        val m = kv(e.text)
        fun triple(k: String) = m[k]?.split('/')?.map { it.toDouble() }
        val c = triple("calib")
        Probe(e.elapsedNs, m.getValue("name"), ScreenRotation.valueOf(m.getValue("rot")), triple("truth"),
            if (c == null) CalibrationOffsets.NONE else CalibrationOffsets(c[0], c[1], c[2]),
            m["decl"]?.toDouble(), m["camh"]?.toDouble(), m["alt"]?.toDouble(), heightSpec(m))
    }

    private fun heightSpec(m: Map<String, String>): HeightSpec? {
        val taps = m["htaps"]?.split('/')?.map { it.toDouble() } ?: return null
        val distance = m["hcamh"]?.let { HeightDistance.GroundPlane(it.toDouble()) }
            ?: HeightDistance.UserEntered(m.getValue("hdist").toDouble(), if (m.getValue("hkind") == "S") RangeKind.SLANT else RangeKind.HORIZONTAL, m["hsig"]?.toDouble())
        return HeightSpec(m.getValue("hfov").toDouble(), m.getValue("vfov").toDouble(), m.getValue("himg").toInt(), taps, distance, m["htruth"]?.toDouble())
    }

    /** The height for a probe, chained from the same raw pose, offsets and refusal rules the app uses. */
    fun heightOf(log: SensorLog, p: Probe): HeightResult? {
        val h = p.height ?: return null
        val pose = log.poseAt(p.ns, p.rotation)!!
        val ce = p.calib.correctElevation(pose.elevationDeg); val cr = p.calib.correctRoll(pose.rollDeg)
            ?: return HeightResult.Refused(listOf("roll undefined (camera nearly vertical)"))
        return PhotoHeight.estimate(PhotoHeight.Input(ce, cr, h.hFov, h.vFov, h.imagePx), h.taps[0], h.taps[1], h.taps[2], h.taps[3], h.distance)
    }

    private fun f(v: Double?): String = if (v == null) "-" else String.format(Locale.ROOT, "%.4f", v)

    /** [extraHeadingOffsetDeg] exists only so the harness can prove it notices a change. */
    fun render(name: String, log: SensorLog, extraHeadingOffsetDeg: Double = 0.0): String {
        val sb = StringBuilder("# replay golden: $name (generated by ReplayRegressionTest; do not edit by hand)\n")
        for (p in probes(log)) {
            val sel = log.selectAt(p.ns)!!
            val pose = log.poseAt(p.ns, p.rotation)!!
            sb.append("${p.name} | rot=${p.rotation} edge=${sel.edge} interp=${sel.interpolated} offsetMs=${f(sel.nearestOffsetNs / 1e6)}")
                .append(" gapMs=${f(sel.bracketGapNs?.let { it / 1e6 })} timingUncMs=${f(sel.timingUncertaintyMs)} acc=${CompassAccuracy.fromAndroid(sel.accuracy)}\n")
            sb.append("  raw b=${f(pose.bearingDeg)} e=${f(pose.elevationDeg)} r=${f(pose.rollDeg)} status=${pose.bearingStatus}\n")
            val off = CalibrationOffsets(p.calib.headingDeg + extraHeadingOffsetDeg, p.calib.elevationDeg, p.calib.rollDeg)
            val cb = off.correctHeading(pose.bearingDeg); val ce = off.correctElevation(pose.elevationDeg); val cr = off.correctRoll(pose.rollDeg)
            val tb = Declination.trueBearing(cb, p.declinationDeg)
            sb.append("  corrected b=${f(cb)} e=${f(ce)} r=${f(cr)} calib=${f(p.calib.headingDeg)}/${f(p.calib.elevationDeg)}/${f(p.calib.rollDeg)} decl=${f(p.declinationDeg)} trueB=${f(tb)}\n")
            heightOf(log, p)?.let { sb.append(heightLine(it)) }
            val fix = log.fixes.filter { it.elapsedNs <= p.ns }.maxByOrNull { it.elapsedNs }
            if (fix == null || p.cameraHeightM == null) continue
            sb.append("  fix lat=${String.format(Locale.ROOT, "%.6f", fix.latitude)} lon=${String.format(Locale.ROOT, "%.6f", fix.longitude)} mslM=${f(fix.altMslM)} hAccM=${f(fix.accuracyM)} ageS=${f((p.ns - fix.elapsedNs) / 1e9)}\n")
            if (pose.bearingStatus != BearingStatus.MEASURED || tb == null) { sb.append("  target: no usable bearing\n"); continue }
            val obs = Observation(fix.latitude, fix.longitude, fix.altMslM, tb, ce, TargetEstimator.bearingSigmaFor(CompassAccuracy.fromAndroid(sel.accuracy)),
                0.5, fix.accuracyM, null)
            sb.append(target("ground", TargetEstimator.groundPlane(obs, p.cameraHeightM)))
            if (p.knownAltM != null) sb.append(target("known", TargetEstimator.knownElevation(obs, p.knownAltM)))
        }
        return sb.toString()
    }

    private fun heightLine(r: HeightResult): String = when (r) {
        is HeightResult.Refused -> "  height: refused (${r.reasons.joinToString("; ")})\n"
        is HeightResult.Ok -> r.estimate.let { e ->
            "  height: h=${f(e.heightM)} sigma=${f(e.sigmaM)} distM=${f(e.horizontalDistanceM)} distSigM=${f(e.distanceSigmaM)} src=${e.distanceSource} rough=${e.rough} flags=${e.flags.size}\n" +
                "    budget: " + e.budget.joinToString(", ") { "${it.name}=${f(it.sigmaM)}" } + "\n"
        }
    }

    private fun target(label: String, r: TargetResult): String = when (r) {
        is TargetResult.NotApplicable -> "  target[$label]: not applicable (${r.reason})\n"
        is TargetResult.Ok -> r.estimate.let {
            "  target[$label]: lat=${String.format(Locale.ROOT, "%.6f", it.latitude)} lon=${String.format(Locale.ROOT, "%.6f", it.longitude)} " +
                "alt=${f(it.altitudeMslM)} rangeM=${f(it.horizontalRangeM)} slantM=${f(it.slantRangeM)} uncM=${f(it.uncertaintyM)} method=${it.method}\n"
        }
    }
}
