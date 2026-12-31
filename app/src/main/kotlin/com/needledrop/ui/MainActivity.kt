package com.needledrop.ui

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.adaptive.currentWindowAdaptiveInfo
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.window.core.layout.WindowWidthSizeClass
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.unit.dp
import com.needledrop.domain.Track
import com.needledrop.domain.PlayOrder
import com.needledrop.domain.engine.DjStatus
import com.needledrop.library.PlaylistSummary
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val vm: PartyViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            val daylight by vm.daylight.collectAsState()
            NdTheme(daylight) {
                Surface(Modifier.fillMaxSize().safeDrawingPadding()) { App(vm) }
            }
        }
    }
}

private enum class Screen { Party, Settings, Calibrate, Dj, Library }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun App(vm: PartyViewModel) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val s by vm.state.collectAsState()
    val tracks by vm.tracks.collectAsState()
    val progress by vm.progress.collectAsState()
    val fullProgress by vm.fullProgress.collectAsState()
    val unreadable by vm.unreadable.collectAsState()
    val sources by vm.sources.collectAsState()
    val playlists by vm.playlists.collectAsState()
    val scanning by vm.scanning.collectAsState()
    val onboarded by vm.onboarded.collectAsState()
    var screen by remember { mutableStateOf(Screen.Party) }
    val djs by vm.dj.collectAsState()
    val daylight by vm.daylight.collectAsState()
    var libraryDeck by remember { mutableStateOf(0) }
    // DJ Mode ended (Auto, safety net, or the party): back to the party. Reads the live value, not the collected
    // one, which can still say PARTY for a frame after the DJ button.
    LaunchedEffect(djs.mode, screen) {
        if ((screen == Screen.Dj || screen == Screen.Library) && vm.dj.value.mode == DjStatus.PARTY) screen = Screen.Party
    }
    var showOrder by remember { mutableStateOf(false) }
    var pick by remember { mutableStateOf<Pick?>(null) }  // the library, open to choose a song for the party
    val eq by vm.party.eq.collectAsState()
    var eqSheet by remember { mutableStateOf<Boolean?>(null) }  // null: hidden; true: from Settings (rename / delete)
    var showLastCall by remember { mutableStateOf(false) }
    val eqSheetHost = @Composable {
        eqSheet?.let { manage -> ModalBottomSheet(onDismissRequest = { eqSheet = null }) { EqSheet(eq, vm.party, manage) } }
        if (showLastCall) ModalBottomSheet(onDismissRequest = { showLastCall = false }) {
            LastCallSheet(s.lastCallAtMs, System::currentTimeMillis,
                onSet = { vm.party.setLastCall(it); showLastCall = false }, onCancel = { vm.party.cancelLastCall(); showLastCall = false })
        }
    }
    var exporting by remember { mutableStateOf<PlaylistSummary?>(null) }
    val scope = rememberCoroutineScope()

    val notif = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    LaunchedEffect(Unit) { if (Build.VERSION.SDK_INT >= 33) notif.launch(Manifest.permission.POST_NOTIFICATIONS) }

    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
        if (uri != null) {
            ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            vm.addSource(uri.toString())
        }
    }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("audio/x-mpegurl")) { uri: Uri? ->
        val p = exporting
        if (uri != null && p != null) scope.launch {
            val text = vm.exportM3u(p.id)
            ctx.contentResolver.openOutputStream(uri)?.use { it.write(text.toByteArray()) }
        }
        exporting = null
    }

    if (!onboarded) {
        Onboarding(sources, progress, scanning, { pickFolder.launch(null) }, vm::analyze, vm::finishOnboarding)
        return
    }

    if (screen == Screen.Calibrate) {
        BackHandler { vm.party.cancelCalibration(); screen = Screen.Settings }
        CalibrationScreen(
            outputName = s.outputName,
            onStart = { vm.party.startCalibration() },
            onFinish = { taps -> vm.party.finishCalibration(taps).await() },
            onSave = { ms -> vm.party.saveCalibration(ms); screen = Screen.Settings },
            onCancel = { vm.party.cancelCalibration(); screen = Screen.Settings },
        )
        return
    }

    if (screen == Screen.Library) {
        BackHandler { screen = Screen.Dj }
        LibraryScreen(tracks, onPick = { vm.party.djLoad(libraryDeck, it); screen = Screen.Dj }, onBack = { screen = Screen.Dj },
            pickLabel = "Load on deck ${"AB"[libraryDeck]}")
        return
    }

    if (screen == Screen.Dj) {
        BackHandler {}  // leaving DJ Mode is Auto, never an accidental back swipe
        DjScreen(djs, s.displayLatencyMs, vm.party, onLoad = { libraryDeck = it; screen = Screen.Library },
            onAuto = { vm.party.exitDj() }, playing = s.playing, eqName = eq.selected.name, onEq = { eqSheet = false },
            loadArt = vm.art::load, lastCallAtMs = s.lastCallAtMs, onLastCall = { showLastCall = true },
            daylight = daylight, onDaylight = vm::toggleDaylight)
        eqSheetHost()
        return
    }

    if (screen == Screen.Settings) {
        BackHandler { screen = Screen.Party }
        SettingsScreen(
            s.partyBoost, s.volume, sources, progress, fullProgress, scanning, playlists,
            onPartyBoost = { vm.party.setPartyBoost(it) },
            onSteps = { vm.party.setVolumeSteps(it) },
            onCap = { vm.party.setVolumeCap(it) },
            onAddSource = { pickFolder.launch(null) },
            onRemoveSource = vm::removeSource,
            onRescan = { vm.rescan() },
            onAnalyze = vm::analyze,
            onExport = { exporting = it; export.launch("${it.name}.m3u8") },
            onBack = { screen = Screen.Party },
            speakerDelay = PartyUiLogic.speakerDelayLabel(s.displayLatencyMs, s.latencyCalibrated, s.outputName),
            onCalibrate = { screen = Screen.Calibrate },
            beatmix = s.beatmix,
            onBeatmix = { vm.party.setBeatmix(it) },
            minSongSec = s.minSongSec,
            onMinSongSec = { vm.party.setMinSongSec(it) },
            eqName = eq.selected.name,
            onSpeakerEq = { eqSheet = true },
            unreadable = unreadable,
        )
        eqSheetHost()
        return
    }

    pick?.let { p ->
        BackHandler { pick = null }
        LibraryScreen(tracks, onPick = { p.onPick(it); pick = null }, onBack = { pick = null }, pickLabel = p.label)
        return
    }

    val wide = currentWindowAdaptiveInfo().windowSizeClass.windowWidthSizeClass != WindowWidthSizeClass.COMPACT
    val replace = { old: Track -> pick = Pick("Replace with this") { vm.party.replace(old.id, it) } }
    val queue = @Composable { m: Modifier, collapsible: Boolean ->
        UpNextList(s.upNext, s.nextLocked, onAdd = { pick = Pick("Play next") { vm.party.playNext(it) } },
            onMove = { t, step -> vm.party.move(t.id, step) }, onRemove = { vm.party.remove(it.id) }, onReplace = replace,
            onSave = { name -> vm.savePlaylist(name, s.upNext.map { it.id }) }, modifier = m, collapsible = collapsible)
    }
    val party = @Composable { m: Modifier ->
        PartyScreen(
            s,
            onStart = { vm.party.start(PlayOrder.ShuffleLibrary) },
            onSeek = { vm.party.seek(it) },
            onPlayPause = { vm.party.togglePause() },
            onSkip = { vm.party.skip() },
            onVolumeDown = { vm.party.volumeDown() },
            onVolumeUp = { vm.party.volumeUp() },
            onDnd = {
                when (PartyUiLogic.dndAction(vm.party.dnd.hasAccess(), s.dndOn)) {
                    DndAction.Toggle -> vm.party.toggleDnd()
                    DndAction.OpenSettings -> ctx.startActivity(SystemIntents.dndAccess())
                }
            },
            onOrder = { showOrder = true },
            onSettings = { screen = Screen.Settings },
            modifier = m,
            onDj = { vm.party.enterDj(); screen = Screen.Dj },
            onStopRecording = { vm.party.toggleRecording() },
            eqName = eq.selected.name,
            onEq = { eqSheet = false },
            loadArt = vm.art::load,
            onLastCall = { showLastCall = true },
            daylight = daylight,
            onDaylight = vm::toggleDaylight,
            onNudge = { vm.party.nudge(it) },
            onStop = { vm.party.stop() },
            onReplaceNext = { s.next?.let(replace) },
            queue = if (wide) null else ({ qm -> queue(qm, true) }),
        )
    }

    if (wide) {
        Row(Modifier.fillMaxSize()) {
            party(Modifier.weight(1f))
            VerticalDivider()
            queue(Modifier.weight(1f).padding(16.dp), false)
        }
    } else {
        party(Modifier)
    }

    eqSheetHost()
    if (showOrder) ModalBottomSheet(onDismissRequest = { showOrder = false }) {
        OrderPicker(tracks, playlists, onPick = {
            if (s.active) vm.party.switchOrder(it) else vm.party.start(it)
            showOrder = false
        })
    }
}

/** What the library is open for: its row action [label] and what a picked song does. */
private class Pick(val label: String, val onPick: (Track) -> Unit)
