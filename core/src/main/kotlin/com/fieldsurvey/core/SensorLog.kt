package com.fieldsurvey.core

/**
 * Raw sensor recording for field tests: orientation samples, GPS fixes and free-text events (a test step, a shutter press) on one
 * monotonic clock (elapsedRealtimeNanos), as plain CSV. A recording from the phone can be parsed here and replayed through the same
 * pose code the app uses, so a wrong reading seen in the field becomes an automated test without another trip.
 *
 *   # FieldSurveyCamera sensor log v1
 *   ori,<ns>,<w>,<x>,<y>,<z>,<accuracy>
 *   loc,<ns>,<lat>,<lon>,<altMsl|>,<altEllipsoid|>,<hAcc|>
 *   evt,<ns>,<text>            (commas in text become ';')
 */
object SensorLogFormat {
    const val HEADER = "# FieldSurveyCamera sensor log v1"

    fun orientation(s: OrientationSample): String =
        "ori,${s.timestampNs},${s.quaternion.w},${s.quaternion.x},${s.quaternion.y},${s.quaternion.z},${s.accuracy}"

    fun location(f: LocationFix): String =
        "loc,${f.fixElapsedRealtimeNs},${f.latitude},${f.longitude},${f.altitudeMslM ?: ""},${f.altitudeM ?: ""},${f.horizontalAccuracyM ?: ""}"

    fun event(elapsedNs: Long, text: String): String = "evt,$elapsedNs,${text.replace(',', ';').replace('\n', ' ').replace('\r', ' ')}"
}

data class LogFix(val elapsedNs: Long, val latitude: Double, val longitude: Double, val altMslM: Double?, val altEllipsoidM: Double?, val accuracyM: Double?)
data class LogEvent(val elapsedNs: Long, val text: String)

data class SensorLog(val orientation: List<OrientationSample>, val fixes: List<LogFix>, val events: List<LogEvent>, val skippedLines: Int) {
    val durationS: Double? get() = if (orientation.size < 2) null else (orientation.last().timestampNs - orientation.first().timestampNs) / 1e9

    /** Orientation at [targetNs] exactly as a capture would select it (interpolated between neighbours, edges reported), or null if empty. */
    fun selectAt(targetNs: Long): SampleSelection? {
        if (orientation.isEmpty()) return null
        val h = SensorHistory(capacity = orientation.size)
        orientation.forEach { h.add(it) }
        return h.select(targetNs)
    }

    /** Camera pose at [targetNs] for a given display rotation, through the same code the live HUD and captures use. */
    fun poseAt(targetNs: Long, rotation: ScreenRotation): CameraPose? =
        selectAt(targetNs)?.let { CameraPose.compute(it.quaternion.normalized().toRotationMatrix(), rotation) }
}

object SensorLogParser {
    /** Bounded and forgiving: malformed lines are counted and skipped, never guessed; at most [maxLines] lines are read. */
    fun parse(text: String, maxLines: Int = 5_000_000): SensorLog {
        val ori = ArrayList<OrientationSample>(); val fixes = ArrayList<LogFix>(); val events = ArrayList<LogEvent>()
        var skipped = 0; var n = 0
        for (raw in text.lineSequence()) {
            if (++n > maxLines) break
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#")) continue
            val p = line.split(',')
            try {
                when (p[0]) {
                    "ori" -> {
                        require(p.size >= 7)
                        val q = Quaternion(p[2].toDouble(), p[3].toDouble(), p[4].toDouble(), p[5].toDouble())
                        require(listOf(q.w, q.x, q.y, q.z).all { it.isFinite() })
                        ori += OrientationSample(p[1].toLong(), q, p[6].toInt())
                    }
                    "loc" -> {
                        require(p.size >= 7)
                        val lat = p[2].toDouble(); val lon = p[3].toDouble()
                        require(lat.isFinite() && lon.isFinite() && lat in -90.0..90.0 && lon in -180.0..180.0)
                        fun opt(i: Int) = p[i].takeIf { it.isNotBlank() }?.toDouble()?.takeIf { it.isFinite() }
                        fixes += LogFix(p[1].toLong(), lat, lon, opt(4), opt(5), opt(6))
                    }
                    "evt" -> { require(p.size >= 3); events += LogEvent(p[1].toLong(), p.drop(2).joinToString(",")) }
                    else -> skipped++
                }
            } catch (e: RuntimeException) { skipped++ }
        }
        return SensorLog(ori, fixes, events, skipped)
    }
}
