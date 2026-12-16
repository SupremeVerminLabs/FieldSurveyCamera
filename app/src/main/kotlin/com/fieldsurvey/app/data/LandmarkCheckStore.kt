package com.fieldsurvey.app.data

import android.content.Context
import com.fieldsurvey.core.LandmarkCheck
import com.fieldsurvey.core.LandmarkCheckJson
import com.fieldsurvey.core.LandmarkChecks
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File

/**
 * Every landmark compass check, applied or not, stored as landmark_checks.json in app storage (atomic write, like features.json).
 * Several checks at different places are the only honest basis for replacing the default compass sigmas (docs/UNCERTAINTY_MODEL_DESIGN.md section 9).
 */
class LandmarkCheckStore(context: Context) {
    private val file = File(context.filesDir, "landmark_checks.json")
    private val _checks = MutableStateFlow(load())
    val checks: StateFlow<List<LandmarkCheck>> = _checks

    private fun load(): List<LandmarkCheck> {
        val r = com.fieldsurvey.core.SafeFile.read(file, emptyList()) { LandmarkCheckJson.decode(it) }
        if (r.error != null) DiagnosticLog.add("landmark_checks.json unreadable (${r.error}); " + (r.setAsideAs?.let { "kept as ${it.name}, starting empty" } ?: "could not set it aside"))
        return r.value
    }

    @Synchronized private fun save(list: List<LandmarkCheck>) {
        runCatching { com.fieldsurvey.core.SafeFile.writeAtomic(file, LandmarkCheckJson.encode(list)) }.onFailure { DiagnosticLog.add("landmark_checks.json not saved: ${it.message}") }
        _checks.value = list
    }

    @Synchronized fun add(check: LandmarkCheck) { save(_checks.value + check) }
    @Synchronized fun markApplied(id: String, epochId: String?) { save(LandmarkChecks.markApplied(_checks.value, id, epochId)) }
}
