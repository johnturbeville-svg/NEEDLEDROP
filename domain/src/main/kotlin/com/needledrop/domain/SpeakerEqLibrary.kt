package com.needledrop.domain

import kotlin.math.roundToInt

/** A named speaker EQ: five band gains in dB (60 / 230 / 910 / 3600 / 14000 Hz) and mono. */
data class EqPreset(val id: String, val name: String, val gainsDb: List<Float>, val mono: Boolean)

/** The user's EQ presets and which one each speaker (output device key) last used. Immutable. */
data class SpeakerEqLibrary(val presets: List<EqPreset>, val bySpeaker: Map<String, String>) {
    companion object {
        const val BANDS = 5
        const val MAX_DB = 12f
        const val MAX_NAME = 24
        val FLAT = EqPreset("flat", "Flat", List(BANDS) { 0f }, mono = false)
        val EMPTY = SpeakerEqLibrary(listOf(FLAT), emptyMap())
    }

    fun preset(id: String): EqPreset? = presets.firstOrNull { it.id == id }

    fun presetFor(speakerKey: String?): EqPreset = speakerKey?.let { bySpeaker[it] }?.let(::preset) ?: FLAT

    fun select(speakerKey: String?, presetId: String): SpeakerEqLibrary =
        if (speakerKey == null || preset(presetId) == null) this else copy(bySpeaker = bySpeaker + (speakerKey to presetId))

    fun create(copyOf: String, id: String): SpeakerEqLibrary {
        val src = preset(copyOf) ?: FLAT
        val taken = presets.map { it.name.lowercase() }.toSet()
        val n = generateSequence(1) { it + 1 }.first { "preset $it" !in taken }
        return copy(presets = presets + src.copy(id = id, name = "Preset $n"))
    }

    fun rename(id: String, name: String): SpeakerEqLibrary? {
        val clean = name.trim()
        if (id == FLAT.id || preset(id) == null || clean.isEmpty() || clean.length > MAX_NAME) return null
        if (presets.any { it.id != id && it.name.equals(clean, ignoreCase = true) }) return null
        return edit(id) { it.copy(name = clean) }
    }

    fun delete(id: String): SpeakerEqLibrary =
        if (id == FLAT.id) this else copy(presets = presets.filter { it.id != id }, bySpeaker = bySpeaker.filterValues { it != id })

    fun setGain(id: String, band: Int, db: Float): SpeakerEqLibrary {
        if (band !in 0 until BANDS) return this
        val snapped = (db.coerceIn(-MAX_DB, MAX_DB) * 2).roundToInt() / 2f
        return edit(id) { p -> p.copy(gainsDb = p.gainsDb.toMutableList().also { it[band] = snapped }) }
    }

    fun setMono(id: String, on: Boolean): SpeakerEqLibrary = edit(id) { it.copy(mono = on) }

    private fun edit(id: String, f: (EqPreset) -> EqPreset): SpeakerEqLibrary =
        if (id == FLAT.id) this else copy(presets = presets.map { if (it.id == id) f(it) else it })
}
