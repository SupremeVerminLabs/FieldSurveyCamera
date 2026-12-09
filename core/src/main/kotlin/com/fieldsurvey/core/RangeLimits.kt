package com.fieldsurvey.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull

/** What a range rule applies to: one marker, a group (the marker's source: an imported file, "manual", a photo), or a tag (location type). */
enum class RangeScope { MARKER, GROUP, TAG }

/** [on] = true limits the matching markers to [limitM] (null = the shared default); false = always show them, overriding a broader rule. */
data class RangeRule(val scope: RangeScope, val key: String, val on: Boolean, val limitM: Double?)

/**
 * Optional "hide pins farther than X" for the AR view and the heading tape. Nothing is limited unless a rule says so.
 * The most specific rule wins: individual marker, then group, then tag. The marker being guided to is never hidden.
 */
data class RangeLimits(val defaultLimitM: Double = DEFAULT_LIMIT_M, val rules: List<RangeRule> = emptyList()) {
    private fun norm(s: String) = s.trim().lowercase()

    private fun find(scope: RangeScope, key: String?): RangeRule? =
        if (key == null) null else rules.firstOrNull { it.scope == scope && norm(it.key) == norm(key) }

    /** The rule that decides for [m], or null when no rule mentions it. */
    fun ruleFor(m: Marker): RangeRule? = find(RangeScope.MARKER, m.id) ?: find(RangeScope.GROUP, groupKey(m)) ?: find(RangeScope.TAG, m.tag)

    /** Distance limit in metres that applies to [m], or null when it is not limited. */
    fun limitFor(m: Marker): Double? = ruleFor(m)?.takeIf { it.on }?.let { it.limitM ?: defaultLimitM }

    fun isVisible(m: Marker, distanceM: Double, active: Boolean): Boolean {
        if (active) return true
        val limit = limitFor(m) ?: return true
        return distanceM <= limit
    }

    fun withRule(r: RangeRule): RangeLimits = copy(rules = rules.filterNot { it.scope == r.scope && norm(it.key) == norm(r.key) } + r)
    fun withoutRule(scope: RangeScope, key: String): RangeLimits = copy(rules = rules.filterNot { it.scope == scope && norm(it.key) == norm(key) })

    companion object {
        /** The group a marker belongs to. Every "pin this photo's spot" marker has its own source string, so they all fold into one group. */
        const val PHOTO_GROUP = "photo-spots"
        fun groupKey(m: Marker): String = if (m.source.startsWith(PhotoPin.SOURCE_PREFIX)) PHOTO_GROUP else m.source

        /** 5 miles, a sensible first value for a hiking-scale survey. */
        const val DEFAULT_LIMIT_M = 8046.72
    }
}

object RangeLimitsJson {
    fun encode(r: RangeLimits): String = JsonObject(linkedMapOf(
        "default_m" to JsonPrimitive(r.defaultLimitM),
        "rules" to JsonArray(r.rules.map { x ->
            JsonObject(linkedMapOf("scope" to JsonPrimitive(x.scope.name), "key" to JsonPrimitive(x.key), "on" to JsonPrimitive(x.on),
                "limit_m" to (x.limitM?.let { JsonPrimitive(it) } ?: JsonNull)))
        }),
    )).toString()

    /** Never throws: unreadable or hand-edited input falls back to "no limits". Non-positive or non-finite distances are ignored. */
    fun decode(s: String): RangeLimits = try {
        val o = Json.parseToJsonElement(s) as? JsonObject
        if (o == null) RangeLimits() else {
            fun dist(e: kotlinx.serialization.json.JsonElement?) = (e as? JsonPrimitive)?.doubleOrNull?.takeIf { it.isFinite() && it > 0 }
            RangeLimits(
                dist(o["default_m"]) ?: RangeLimits.DEFAULT_LIMIT_M,
                (o["rules"] as? JsonArray)?.mapNotNull { e ->
                    val r = e as? JsonObject ?: return@mapNotNull null
                    val scope = RangeScope.values().firstOrNull { it.name == (r["scope"] as? JsonPrimitive)?.contentOrNull } ?: return@mapNotNull null
                    val key = (r["key"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                    RangeRule(scope, key, (r["on"] as? JsonPrimitive)?.booleanOrNull ?: return@mapNotNull null, dist(r["limit_m"]))
                } ?: emptyList(),
            )
        }
    } catch (e: Exception) { RangeLimits() }
}
