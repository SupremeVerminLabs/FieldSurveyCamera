package com.fieldsurvey.core

import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

sealed class ImportPlan {
    /** Save as `<base>.jpg` + `<base>.json` holding [json]. */
    data class Add(val base: String, val record: CaptureRecord, val json: String) : ImportPlan()
    object Duplicate : ImportPlan()
    data class Refused(val reason: String) : ImportPlan()
}

/**
 * Decides what to do with a record read out of an imported JPEG. The record is untrusted: its file name is used only
 * if it has our own naming pattern, and an existing photo is never overwritten. The file's current name is ignored,
 * because PCs and cloud folders rename copies.
 */
object PhotoImport {
    fun plan(json: String, knownIds: Set<String>, takenBases: Set<String>): ImportPlan {
        val record = try { CaptureJson.decode(json) }
        catch (e: InvalidRecordException) { return ImportPlan.Refused(e.message ?: "invalid survey data") }
        catch (e: UnsupportedSchemaException) { return ImportPlan.Refused("made by a newer version of the app") }
        if (record.captureId in knownIds) return ImportPlan.Duplicate

        val own = CaptureNaming.baseOf(record.originalFilename)?.takeIf { record.originalFilename == "$it.jpg" }
        val base = if (own != null && own !in takenBases) own
        else CaptureNaming.baseName(own?.let { timeIn(it) } ?: LocalDateTime.ofInstant(Instant.ofEpochMilli(record.time.epochMs), ZoneId.systemDefault()), takenBases)
        val name = "$base.jpg"
        if (name == record.originalFilename) return ImportPlan.Add(base, record, json)

        // only the file names change; editing the JSON tree keeps any keys this version does not know
        val tree = Json.parseToJsonElement(json).jsonObject
        var changed = JsonObject(tree + ("original_filename" to JsonPrimitive(name)))
        var out = record.copy(originalFilename = name)
        if (own != null && record.user.voiceNoteFile == "${own}_VOICE.m4a") {
            val voice = "${base}_VOICE.m4a"
            changed = JsonObject(changed + ("user" to JsonObject(tree.getValue("user").jsonObject + ("voice_note_file" to JsonPrimitive(voice)))))
            out = out.copy(user = out.user.copy(voiceNoteFile = voice))
        }
        return ImportPlan.Add(base, out, Json { prettyPrint = true }.encodeToString(JsonElement.serializer(), changed))
    }

    private fun timeIn(base: String): LocalDateTime? =
        try { LocalDateTime.parse(base.take(15), java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss")) }
        catch (e: java.time.format.DateTimeParseException) { null }
}
