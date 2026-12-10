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

    private fun load(): List<LandmarkCheck> = try { if (file.exists()) LandmarkCheckJson.decode(file.readText()) else emptyList() } catch (e: Exception) {
        DiagnosticLog.add("landmark_checks.json unreadable: ${e.message}"); emptyList()
    }

    @Synchronized private fun save(list: List<LandmarkCheck>) {
        val part = File(file.path + ".part")
        part.writeText(LandmarkCheckJson.encode(list)); part.renameTo(file)
        _checks.value = list
    }

    @Synchronized fun add(check: LandmarkCheck) { save(_checks.value + check) }
    @Synchronized fun markApplied(id: String, epochId: String?) { save(LandmarkChecks.markApplied(_checks.value, id, epochId)) }
}
