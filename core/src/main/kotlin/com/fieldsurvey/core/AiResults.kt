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
)

object AiResults {
    const val SCHEMA = "fieldsurvey-ai/1"

    fun parse(text: String): AiResult? {
        val o = try { Json.parseToJsonElement(text) as? JsonObject } catch (e: Exception) { null } ?: return null
        fun s(k: String, src: JsonObject = o) = (src[k] as? JsonPrimitive)?.contentOrNull
        if (s("schema") != SCHEMA) return null
        val id = s("capture_id") ?: return null
        val objs = (o["objects"] as? JsonArray)?.mapNotNull { e ->
            val x = e as? JsonObject ?: return@mapNotNull null
            val u = s("u", x)?.toDoubleOrNull() ?: return@mapNotNull null; val v = s("v", x)?.toDoubleOrNull() ?: return@mapNotNull null
            if (u !in -1.0..1.0 || v !in -1.0..1.0) return@mapNotNull null
            AiObject(s("label", x) ?: "object", u, v, s("confidence", x)?.toDoubleOrNull())
        } ?: emptyList()
        val tags = (o["tags"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: emptyList()
        return AiResult(id, s("model"), s("created_utc"), s("description"), tags, objs, s("voice_transcript"))
    }
}
