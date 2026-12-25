package com.needledrop.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.needledrop.AppGraph
import com.needledrop.domain.Track
import com.needledrop.library.ArtLoader
import com.needledrop.library.AnalysisWorker
import com.needledrop.library.AndroidDocumentTree
import com.needledrop.library.LibraryRepository
import com.needledrop.library.PlaylistSummary
import com.needledrop.library.SourceEntity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class PartyViewModel(app: Application) : AndroidViewModel(app) {
    private val graph = AppGraph.get(app)
    val party = graph.party
    val state = party.state
    val dj = party.djState
    val art = ArtLoader(app, graph.library)
    val tracks: StateFlow<List<Track>> = graph.library.tracks().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val progress: StateFlow<Pair<Int, Int>> = graph.library.analysisProgress().stateIn(viewModelScope, SharingStarted.Eagerly, 0 to 0)
    val unreadable: StateFlow<Int> = graph.library.analysisFailures().stateIn(viewModelScope, SharingStarted.Eagerly, 0)
    val fullProgress: StateFlow<Pair<Int, Int>> = graph.library.fullAnalysisProgress().stateIn(viewModelScope, SharingStarted.Eagerly, 0 to 0)
    val playlists = MutableStateFlow<List<PlaylistSummary>>(emptyList())
    val sources = MutableStateFlow<List<SourceEntity>>(emptyList())
    val scanning = MutableStateFlow(false)
    val onboarded = MutableStateFlow(graph.settings.onboarded)
    private val _daylight = MutableStateFlow(graph.settings.daylight)
    val daylight: StateFlow<Boolean> = _daylight

    fun toggleDaylight() {
        _daylight.value = !_daylight.value
        graph.settings.daylight = _daylight.value
    }

    init {
        refreshLists()
        viewModelScope.launch {
            if (graph.library.retryAfterDecoderUpdate(graph.settings.analyzerVersion)) AnalysisWorker.enqueue(getApplication(), whenCharging = true)
            graph.settings.analyzerVersion = LibraryRepository.ANALYZER_VERSION
        }
    }

    private fun refreshLists() = viewModelScope.launch {
        playlists.value = graph.library.playlistSummaries()
        sources.value = graph.library.sources()
    }

    fun addSource(treeUri: String) = viewModelScope.launch {
        val (kind, name) = AndroidDocumentTree.kindAndName(getApplication(), treeUri)
        graph.library.addSource(treeUri, kind, name)
        rescan()
    }

    fun removeSource(treeUri: String) = viewModelScope.launch { graph.library.removeSource(treeUri); refreshLists() }

    fun rescan() = viewModelScope.launch {
        scanning.value = true
        try {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { graph.library.rescan() }
        } finally {
            scanning.value = false
            refreshLists()
        }
    }

    fun analyze(whenCharging: Boolean) = AnalysisWorker.enqueue(getApplication(), whenCharging)

    fun savePlaylist(name: String, ids: List<Long>) = viewModelScope.launch { graph.library.savePlaylist(name, ids); refreshLists() }

    suspend fun exportM3u(id: Long): String = graph.library.exportPlaylistM3u(id)

    fun finishOnboarding() {
        graph.settings.onboarded = true
        onboarded.value = true
    }
}
