package com.needledrop.playback

import android.content.Context
import com.needledrop.domain.EqPreset
import com.needledrop.domain.SpeakerEqLibrary
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** Speaker EQ presets in SharedPreferences "speaker_eq" as one JSON string. Flat is built in, never stored. */
class SpeakerEqStore(context: Context) {
    private val prefs = context.getSharedPreferences("speaker_eq", Context.MODE_PRIVATE)

    fun load(): SpeakerEqLibrary {
        val raw = prefs.getString(KEY, null) ?: return SpeakerEqLibrary.EMPTY
        return try {
            val o = JSONObject(raw)
            val arr = o.getJSONArray("presets")
            val presets = (0 until arr.length()).map { i ->
                val p = arr.getJSONObject(i)
                val g = p.getJSONArray("gains")
                if (g.length() != SpeakerEqLibrary.BANDS) return SpeakerEqLibrary.EMPTY
                EqPreset(p.getString("id"), p.getString("name"),
                    (0 until g.length()).map { g.getDouble(it).toFloat().coerceIn(-SpeakerEqLibrary.MAX_DB, SpeakerEqLibrary.MAX_DB) },
                    p.getBoolean("mono"))
            }.filter { it.id != SpeakerEqLibrary.FLAT.id }
            val ids = presets.map { it.id }.toSet()
            val map = o.getJSONObject("bySpeaker")
            val bySpeaker = map.keys().asSequence().associateWith { map.getString(it) }.filterValues { it in ids }
            SpeakerEqLibrary(listOf(SpeakerEqLibrary.FLAT) + presets, bySpeaker)
        } catch (e: JSONException) {
            SpeakerEqLibrary.EMPTY
        }
    }

    fun save(l: SpeakerEqLibrary) {
        val presets = JSONArray()
        l.presets.filter { it.id != SpeakerEqLibrary.FLAT.id }.forEach { p ->
            presets.put(JSONObject().put("id", p.id).put("name", p.name).put("mono", p.mono)
                .put("gains", JSONArray().also { a -> p.gainsDb.forEach { a.put(it.toDouble()) } }))
        }
        val o = JSONObject().put("presets", presets).put("bySpeaker", JSONObject(l.bySpeaker))
        prefs.edit().putString(KEY, o.toString()).apply()
    }

    private companion object { const val KEY = "library" }
}
