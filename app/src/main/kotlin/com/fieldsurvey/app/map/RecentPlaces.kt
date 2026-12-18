package com.fieldsurvey.app.map

import android.content.Context
import com.fieldsurvey.core.PlaceSearch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject

/** The last places picked in the map's search box, kept on the phone so they can be found again with no signal. */
class RecentPlaces(context: Context) {
    companion object { const val KEEP = 12 }
    private val prefs = context.getSharedPreferences("places", Context.MODE_PRIVATE)
    private val _list = MutableStateFlow(load())
    val list: StateFlow<List<PlaceSearch.Place>> = _list

    fun add(p: PlaceSearch.Place) {
        val l = (listOf(p) + _list.value.filterNot { it.name == p.name && it.detail == p.detail }).take(KEEP)
        _list.value = l
        prefs.edit().putString("recent", JSONArray(l.map { toJson(it) }).toString()).apply()
    }

    fun clear() { _list.value = emptyList(); prefs.edit().remove("recent").apply() }

    private fun toJson(p: PlaceSearch.Place) = JSONObject().put("name", p.name).put("detail", p.detail).put("lat", p.lat).put("lon", p.lon).put("kind", p.kind)
        .apply { p.bbox?.let { b -> put("bbox", JSONArray(b.toList())) } }

    private fun load(): List<PlaceSearch.Place> = runCatching {
        val a = JSONArray(prefs.getString("recent", "[]"))
        (0 until a.length()).mapNotNull { i -> runCatching {
            val o = a.getJSONObject(i)
            val b = o.optJSONArray("bbox")?.let { j -> DoubleArray(4) { j.getDouble(it) } }
            PlaceSearch.Place(o.getString("name"), o.optString("detail"), o.getDouble("lat"), o.getDouble("lon"), o.optString("kind", "other"), b)
        }.getOrNull() }
    }.getOrDefault(emptyList())
}
