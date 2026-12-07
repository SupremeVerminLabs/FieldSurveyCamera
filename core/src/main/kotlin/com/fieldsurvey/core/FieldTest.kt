package com.fieldsurvey.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Guided hardware test mode: the checklist as data, the tester's verdicts, and the report that is sent back.
 * Nothing here is measured by the app: a verdict is what a person saw, a number is what they typed.
 */
enum class TestVerdict { PENDING, PASS, FAIL, SKIP }

/** One thing to check. [numberLabel] asks for a typed value (e.g. "bearing error (°)"); null = no number. */
data class TestStep(val id: String, val group: String, val title: String, val how: String, val expected: String, val numberLabel: String? = null)

data class StepOutcome(val id: String, val verdict: TestVerdict, val note: String = "", val number: Double? = null, val atUtcIso: String? = null)

data class TestSession(val startedUtcIso: String, val outcomes: Map<String, StepOutcome> = emptyMap()) {
    fun verdict(id: String): TestVerdict = outcomes[id]?.verdict ?: TestVerdict.PENDING
    fun with(o: StepOutcome): TestSession = copy(outcomes = outcomes + (o.id to o))
    fun count(v: TestVerdict, plan: List<TestStep> = TestPlan.steps): Int = plan.count { verdict(it.id) == v }
    fun done(plan: List<TestStep> = TestPlan.steps): Int = plan.count { verdict(it.id) != TestVerdict.PENDING }
}

object TestPlan {
    private fun s(id: String, group: String, title: String, how: String, expected: String, numberLabel: String? = null) = TestStep(id, group, title, how, expected, numberLabel)

    val steps: List<TestStep> = listOf(
        s("bearing_portrait", "Measurement", "Compass bearing, portrait", "Centre a landmark whose true bearing you know from a map; read the HUD bearing.", "Within about 3° of the map bearing.", "bearing error (°, app minus map)"),
        s("bearing_landscape", "Measurement", "Compass bearing, both landscapes", "Repeat with the phone turned left and right, then with auto-rotate off.", "Same reading in every hold, within about 3°.", "worst error (°)"),
        s("level", "Measurement", "Level elevation and roll", "Lay the phone against a level edge, camera pointing horizontally.", "Elevation and roll about 0°; the horizon line turns green.", "elevation reading (°)"),
        s("horizon", "Measurement", "Horizon line across the full width", "Point at a distant flat horizon.", "The drawn line lies on the real horizon across the whole width, not only the centre."),
        s("orientation", "Measurement", "Photo orientation", "Take a photo in each of the four ways to hold the phone.", "All four upright in the app's gallery and in the phone's gallery."),
        s("altitude", "Measurement", "Sea-level altitude", "Compare the app's MSL altitude with a topo map or benchmark.", "Within about 10 m (note the accuracy shown).", "error (m, app minus map)"),
        s("lens_list", "Camera", "Lens list", "Nothing to do: the Diagnostics Camera section is included in the report automatically.", "Report contains the camera section."),
        s("zoom", "Camera", "Zoom handover", "Pinch from widest to longest zoom; tap each zoom chip.", "Lenses switch without freezing or jumping badly."),
        s("pro", "Camera", "Pro controls", "Change ISO, shutter, manual focus (∞) and white balance one at a time.", "Each visibly changes the preview."),
        s("resolution", "Camera", "Resolution and speed", "Take one photo at 12 MP and one at the highest size offered.", "Both save; timing lines are included in the report automatically."),
        s("fov", "Camera", "Field of view 4:3 vs 16:9", "Take one 4:3 and one 16:9 photo of the same scene; compare in the detail screen.", "Horizontal field of view equal; 16:9 vertical smaller."),
        s("tags_voice", "Field workflow", "Tags and voice notes", "Pick tags, take two photos, record a voice note, play it back, then edit the title.", "Tags and voice note are still attached after the title edit."),
        s("tap_measure", "Field workflow", "Tap to measure", "In a photo's detail, tap a landmark of known bearing; use the size tool on an object of known size.", "Bearing within about 3°; size within about 10%.", "size error (%)"),
        s("pins", "Field workflow", "Map pins and Guide", "Import a My Maps KML; look at the pins through the camera; try Guide.", "Pins sit on the real features; Guide points the right way."),
        s("orbit", "Field workflow", "Orbit 3-angle", "Walk around a small object with the 3-angle preset.", "Three automatic photos; a failed shot is retried."),
        s("video", "Field workflow", "Video", "Record 20 s while panning and pinch-zooming; check Gallery > ⋮ > Videos.", "Recording does not stop when zooming; video and track file are listed."),
        s("night", "Field workflow", "Night mode", "Turn on night mode.", "Display red and dim."),
        s("calibrate", "Field workflow", "Calibrate on a landmark", "Import a pin for a landmark you can see at least 50 m away, tap Guide, put the crosshair on the REAL landmark (not its pin), More > Calibrate, apply.", "The pin now sits on the real landmark; the proposal showed its uncertainty."),
        s("repeat_overlay", "Repeat Photo", "Ghost overlay and zoom restore", "Gallery > a photo (taken at 3x if possible) > Repeat this photo.", "Overlay is upright and translucent; lens and zoom come back."),
        s("repeat_align", "Repeat Photo", "Overlay lines up across the frame", "Stand where the reference was taken and frame it.", "Distant edges in the overlay sit on the live ones across the whole frame (also at 16:9 vs 4:3 and in landscape)."),
        s("repeat_link", "Repeat Photo", "Repeat is linked", "Take the repeat; open its detail.", "Detail shows 'Repeat of ...' and the REPEAT block."),
        s("repeat_guide", "Repeat Photo", "Guide to the reference spot", "In Repeat mode tap 'Guide to spot' and walk toward it.", "A marker is created at the reference position and the HUD guides you to it."),
        s("kmz", "Export", "KMZ in Google Earth", "Include a photo taken rolled about 15° clockwise.", "Photos float in 3D at the right place; the rolled one leans the same way."),
        s("zip", "Export", "ZIP bundle", "Export a few photos as ZIP and open it on a PC.", "Originals plus a readable .json for each."),
    )

    fun groups(): List<String> = steps.map { it.group }.distinct()
    fun stepsIn(group: String): List<TestStep> = steps.filter { it.group == group }
}

object TestSessionJson {
    private val pretty = Json { prettyPrint = true }

    fun toJson(s: TestSession): JsonObject = JsonObject(linkedMapOf(
        "started_utc_iso" to JsonPrimitive(s.startedUtcIso),
        "outcomes" to JsonArray(s.outcomes.values.sortedBy { it.id }.map { o ->
            JsonObject(linkedMapOf(
                "id" to JsonPrimitive(o.id), "verdict" to JsonPrimitive(o.verdict.name.lowercase()), "note" to JsonPrimitive(o.note),
                "number" to (o.number?.takeIf { it.isFinite() }?.let { JsonPrimitive(it) } ?: JsonNull),
                "at_utc_iso" to (o.atUtcIso?.let { JsonPrimitive(it) } ?: JsonNull),
            ))
        }),
    ))

    fun encode(s: TestSession): String = pretty.encodeToString(JsonElement.serializer(), toJson(s))

    /** Unreadable input gives null (the caller starts a fresh session); unknown verdicts are dropped, never guessed. */
    fun decode(text: String): TestSession? = try {
        val o = Json.parseToJsonElement(text) as? JsonObject ?: return null
        val started = (o["started_utc_iso"] as? JsonPrimitive)?.contentOrNull ?: return null
        val list = (o["outcomes"] as? JsonArray)?.mapNotNull { e ->
            val x = e as? JsonObject ?: return@mapNotNull null
            val id = (x["id"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
            val v = TestVerdict.values().firstOrNull { it.name.equals((x["verdict"] as? JsonPrimitive)?.contentOrNull, true) } ?: return@mapNotNull null
            StepOutcome(id, v, (x["note"] as? JsonPrimitive)?.contentOrNull ?: "", (x["number"] as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()?.takeIf { it.isFinite() },
                (x["at_utc_iso"] as? JsonPrimitive)?.contentOrNull)
        } ?: emptyList()
        TestSession(started, list.associateBy { it.id })
    } catch (e: Exception) { null }
}

object TestReport {
    /** The lines Vermin asked for from the Diagnostics log: capture timing. */
    fun timingLines(diagnostics: String): List<String> = diagnostics.lines().filter { it.contains("timing:") }

    /** The text of one "== Section ==" of the diagnostics report (without the heading), or empty. */
    fun section(diagnostics: String, name: String): String {
        val lines = diagnostics.lines()
        val start = lines.indexOfFirst { it.trim() == "== $name ==" }
        if (start < 0) return ""
        val end = (start + 1 until lines.size).firstOrNull { lines[it].startsWith("== ") } ?: lines.size
        return lines.subList(start + 1, end).joinToString("\n").trim()
    }

    fun json(session: TestSession, device: Map<String, String>, plan: List<TestStep> = TestPlan.steps): String {
        val base = TestSessionJson.toJson(session)
        val steps = JsonArray(plan.map { st ->
            val o = session.outcomes[st.id]
            JsonObject(linkedMapOf(
                "id" to JsonPrimitive(st.id), "group" to JsonPrimitive(st.group), "title" to JsonPrimitive(st.title),
                "verdict" to JsonPrimitive((o?.verdict ?: TestVerdict.PENDING).name.lowercase()), "note" to JsonPrimitive(o?.note ?: ""),
                "number_label" to (st.numberLabel?.let { JsonPrimitive(it) } ?: JsonNull),
                "number" to (o?.number?.takeIf { it.isFinite() }?.let { JsonPrimitive(it) } ?: JsonNull),
            ))
        })
        val out = JsonObject(linkedMapOf(
            "report" to JsonPrimitive("FieldSurveyCamera hardware test"),
            "started_utc_iso" to base["started_utc_iso"]!!,
            "device" to JsonObject(device.mapValues { JsonPrimitive(it.value) }),
            "summary" to JsonObject(linkedMapOf(
                "pass" to JsonPrimitive(session.count(TestVerdict.PASS, plan)), "fail" to JsonPrimitive(session.count(TestVerdict.FAIL, plan)),
                "skip" to JsonPrimitive(session.count(TestVerdict.SKIP, plan)), "pending" to JsonPrimitive(session.count(TestVerdict.PENDING, plan)),
            )),
            "steps" to steps,
        ))
        return Json { prettyPrint = true }.encodeToString(JsonElement.serializer(), out)
    }

    fun text(session: TestSession, device: Map<String, String>, plan: List<TestStep> = TestPlan.steps): String = buildString {
        appendLine("FieldSurveyCamera hardware test")
        device.forEach { (k, v) -> appendLine("$k: $v") }
        appendLine("Started (UTC): ${session.startedUtcIso}")
        appendLine("PASS ${session.count(TestVerdict.PASS, plan)}   FAIL ${session.count(TestVerdict.FAIL, plan)}   SKIP ${session.count(TestVerdict.SKIP, plan)}   NOT DONE ${session.count(TestVerdict.PENDING, plan)}")
        for (g in plan.map { it.group }.distinct()) {
            appendLine(); appendLine("== $g ==")
            for (st in plan.filter { it.group == g }) {
                val o = session.outcomes[st.id]
                val v = (o?.verdict ?: TestVerdict.PENDING).let { if (it == TestVerdict.PENDING) "NOT DONE" else it.name }
                append("[$v] ${st.title}")
                o?.number?.let { append("  ${st.numberLabel ?: "value"}: $it") }
                if (!o?.note.isNullOrBlank()) append("  — ${o!!.note}")
                appendLine()
            }
        }
    }
}
