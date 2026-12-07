package com.fieldsurvey.core

import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.UUID

data class CaptureFileNames(val base: String, val original: String, val overlay: String, val sidecar: String)

/**
 * File naming: `YYYYMMDD_HHMMSS[_NN]` in local time, shared by the original (.jpg), rendered overlay (_HUD.jpg) and the
 * metadata sidecar (.json). Filenames are a human convenience only; the capture id inside the JSON is the identity.
 */
object CaptureNaming {
    private val FMT = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss")
    private val NAME_RE = Regex("""^(\d{8}_\d{6}(?:_\d{2,})?)(_HUD)?\.(jpg|jpeg|json)$""", RegexOption.IGNORE_CASE)

    fun baseName(local: LocalDateTime, takenBases: Set<String>): String {
        val base = local.format(FMT)
        if (base !in takenBases) return base
        var n = 2
        while (true) {
            val candidate = base + "_" + n.toString().padStart(2, '0')
            if (candidate !in takenBases) return candidate
            n++
        }
    }

    fun files(base: String) = CaptureFileNames(base, "$base.jpg", "${base}_HUD.jpg", "$base.json")

    /** Base name of a capture file ("x.jpg", "x_HUD.jpg", "x.json"), or null if it is not one of ours. */
    fun baseOf(fileName: String): String? = NAME_RE.matchEntire(fileName)?.groupValues?.get(1)

    fun newCaptureId(): String = UUID.randomUUID().toString()
}
