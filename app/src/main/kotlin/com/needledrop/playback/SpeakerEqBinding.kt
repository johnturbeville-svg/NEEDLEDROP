package com.needledrop.playback

import com.needledrop.domain.EqPreset
import com.needledrop.domain.SpeakerEqLibrary
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

data class EqUiState(val presets: List<EqPreset>, val selectedId: String) {
    val selected: EqPreset get() = presets.firstOrNull { it.id == selectedId } ?: SpeakerEqLibrary.FLAT
}

interface EqControls {
    fun eqSelect(id: String)
    fun eqGain(band: Int, db: Float)
    fun eqMono(on: Boolean)
    fun eqNew()
    fun eqRename(id: String, name: String): Boolean
    fun eqDelete(id: String)
}

/**
 * Keeps the speaker EQ in step with the output: each speaker gets the preset it last used, every edit is saved
 * and re-applied at once. Called from the UI and player threads, hence synchronized.
 */
class SpeakerEqBinding(
    private var library: SpeakerEqLibrary,
    private val save: (SpeakerEqLibrary) -> Unit,
    private val apply: (EqPreset) -> Unit,
    private val newId: () -> String,
) : EqControls {
    private var key: String? = null  // null: no speaker yet, or one without a name (picks last this session only)
    private var keyKnown = false
    private var selectedId = SpeakerEqLibrary.FLAT.id
    private val _state = MutableStateFlow(EqUiState(library.presets, selectedId))
    val state: StateFlow<EqUiState> = _state

    /** Lock-free (the published state): the engine's first setup calls this while holding its own lock. */
    fun current(): EqPreset = _state.value.selected

    /** The output's speaker; call only while the output is on (off keeps the last speaker). */
    @Synchronized fun onSpeaker(speakerKey: String?) {
        if (keyKnown && speakerKey == key) return
        key = speakerKey
        keyKnown = true
        selectedId = library.presetFor(speakerKey).id
        changed(saveIt = false)
    }

    @Synchronized override fun eqSelect(id: String) {
        if (library.preset(id) == null) return
        selectedId = id
        library = library.select(key, id)
        changed()
    }

    @Synchronized override fun eqGain(band: Int, db: Float) { library = library.setGain(selectedId, band, db); changed() }

    @Synchronized override fun eqMono(on: Boolean) { library = library.setMono(selectedId, on); changed() }

    @Synchronized override fun eqNew() {
        val id = newId()
        library = library.create(copyOf = selectedId, id = id)
        eqSelect(id)
    }

    @Synchronized override fun eqRename(id: String, name: String): Boolean {
        library = library.rename(id, name) ?: return false
        changed()
        return true
    }

    @Synchronized override fun eqDelete(id: String) {
        library = library.delete(id)
        if (selectedId == id) selectedId = SpeakerEqLibrary.FLAT.id
        changed()
    }

    private fun changed(saveIt: Boolean = true) {
        if (saveIt) save(library)
        _state.value = EqUiState(library.presets, selectedId)  // before apply: an engine created meanwhile reads it
        apply(current())
    }
}
