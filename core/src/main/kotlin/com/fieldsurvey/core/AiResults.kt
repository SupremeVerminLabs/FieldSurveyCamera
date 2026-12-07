package com.fieldsurvey.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** An object an AI model located in a photo: upright-image position u (right) / v (up), -1..1. */
data class AiObject(val label: String, val u: Double, val v: Double, val confidence: Double?)

/**
 * Result of the optional PC-side analysis (tools/analyze_export.py), stored as `<base>_AI.json` next to the photo.
 * AI output is an ANNOTATION: it never changes the record; positions become estimates only via the app's geometry.
 */
data class AiResult(
    val captureId: String, val model: String?, val createdUtc: String?,
    val description: String?, val tags: List<String>, val objects: List<AiObject>, val voiceTranscript: String?,
    /** The model's own cautions (things it was unsure about). */
    val notes: String? = null,
)

object AiResults {
    const val SCHEMA = "fieldsurvey-ai/1"
    const val MAX_DESCRIPTION = 2000
    const val MAX_LABEL = 80
    const val MAX_TRANSCRIPT = 10_000
    const val MAX_NOTES = 2000
    const val MAX_OBJECTS = 50
    const val MAX_TAGS = 16
    const val MAX_TAG = 32

    /** Tag text safe for the record: trimmed, lowercase, no control characters or ';' (the CSV tag separator), <= 32 chars. */
    fun sanitizeTag(t: String): String? =
        t.filter { !it.isISOControl() && it != ';' }.trim().lowercase().replace(Regex("\\s+"), " ").take(MAX_TAG).trim().ifEmpty { null }

    private fun clip(s: String?, max: Int) = s?.filter { !it.isISOControl() || it == '\n' }?.trim()?.take(max)?.ifEmpty { null }

    fun parse(text: String): AiResult? {
        val o = try { Json.parseToJsonElement(text) as? JsonObject } catch (e: Exception) { null } ?: return null
        fun s(k: String, src: JsonObject = o) = (src[k] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
        fun num(k: String, src: JsonObject) = (src[k] as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()
        if (s("schema") != SCHEMA) return null
        val id = s("capture_id")?.takeIf { it.length <= 100 } ?: return null
        val objs = (o["objects"] as? JsonArray)?.asSequence()?.mapNotNull { e ->
            val x = e as? JsonObject ?: return@mapNotNull null
            val u = num("u", x) ?: return@mapNotNull null; val v = num("v", x) ?: return@mapNotNull null
            if (u !in -1.0..1.0 || v !in -1.0..1.0) return@mapNotNull null
            AiObject(clip(s("label", x), MAX_LABEL) ?: "object", u, v, num("confidence", x)?.takeIf { it in 0.0..1.0 })
        }?.take(MAX_OBJECTS)?.toList() ?: emptyList()
        val tags = (o["tags"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.contentOrNull?.let(::sanitizeTag) }
            ?.distinct()?.take(MAX_TAGS) ?: emptyList()
        return AiResult(id, clip(s("model"), 100), clip(s("created_utc"), 40), clip(s("description"), MAX_DESCRIPTION), tags, objs,
            clip(s("voice_transcript"), MAX_TRANSCRIPT), clip(s("notes"), MAX_NOTES))
    }
}
