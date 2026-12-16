package com.fieldsurvey.app.data

import android.content.Context
import com.fieldsurvey.core.Feature
import com.fieldsurvey.core.FeatureJson
import com.fieldsurvey.core.Features
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File

/**
 * Features (sites, structures, portals) that photos are grouped under, stored as features.json in app storage, like markers.json.
 * A photo's own sidecar also carries the feature id and the name it had when assigned, so losing this file never orphans a photo
 * (see [Features.recoverMissing]).
 */
class FeatureStore(context: Context) {
    private val file = File(context.filesDir, "features.json")
    private val _features = MutableStateFlow(load())
    val features: StateFlow<List<Feature>> = _features

    private fun load(): List<Feature> {
        val r = com.fieldsurvey.core.SafeFile.read(file, emptyList()) { FeatureJson.decode(it) }
        if (r.error != null) DiagnosticLog.add("features.json unreadable (${r.error}); " + (r.setAsideAs?.let { "kept as ${it.name}, starting empty" } ?: "could not set it aside"))
        return r.value
    }

    @Synchronized private fun save(list: List<Feature>) {
        runCatching { com.fieldsurvey.core.SafeFile.writeAtomic(file, FeatureJson.encode(list)) }.onFailure { DiagnosticLog.add("features.json not saved: ${it.message}") }
        _features.value = list
    }

    /** Creates a feature; null when the name is blank. */
    @Synchronized fun create(name: String, description: String? = null, project: String? = null): Feature? {
        val f = Features.create(name, java.time.Instant.now().toString(), description, project) ?: return null
        save(_features.value + f); return f
    }

    @Synchronized fun update(f: Feature) { save(_features.value.map { if (it.id == f.id) f else it }) }
    @Synchronized fun remove(id: String) { save(Features.withoutFeature(_features.value, id)) }

    /** Saves a multi-photo estimate under its feature. The result is stored with its input snapshot and never recomputed silently. */
    @Synchronized fun addEstimate(featureId: String, e: com.fieldsurvey.core.StoredReconcile) {
        save(_features.value.map { if (it.id == featureId) it.copy(estimates = it.estimates + e) else it })
    }
    @Synchronized fun removeEstimate(featureId: String, estimateId: String) {
        save(_features.value.map { if (it.id == featureId) it.copy(estimates = it.estimates.filterNot { x -> x.id == estimateId }) else it })
    }

    /** Adds any feature that photos refer to but this file lacks (rebuilt from the photos' name snapshots). Returns how many. */
    @Synchronized fun recover(records: List<com.fieldsurvey.core.CaptureRecord>): Int {
        val missing = Features.recoverMissing(records, _features.value)
        if (missing.isNotEmpty()) save(_features.value + missing)
        return missing.size
    }
}
