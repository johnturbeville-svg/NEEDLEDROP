# Quick start, seek bar and analysis retry Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** One tap starts the party, the Party screen's waveform becomes a Poweramp-style seek bar with elapsed/remaining time, and songs whose analysis failed are retried once after a decoder update.

**Architecture:** A seek restarts the current song at the chosen second through the existing `playNow` path (the engine's 0.3 s crossfade), so the only engine change is a read-only `mixing()` query used to grey the bar out while an outgoing song is still audible. The retry is a version gate at app start that deletes failed analysis rows so the existing background worker picks those songs up again.

**Tech Stack:** C++17 core + GoogleTest, JNI, Kotlin, Jetpack Compose Material3, Room, Robolectric, JUnit.

**Spec:** `docs/superpowers/specs/2026-12-24-quick-start-seek-retry-design.md`

## Global Constraints

- No new dependencies; no database schema change (stays version 4).
- The audio thread never allocates, locks or decodes; `mixing()` is an atomic read.
- Seek happens when the finger lifts, never while dragging (no audio scrubbing).
- Copy: elapsed as `m:ss` under the bar's left end, remaining as `-m:ss` under its right end (`DjUiLogic.clock`).
- Every commit ends with the session's Co-Authored-By / Claude-Session trailer.
- Commands: core `cmake --build build/core -j8 && ctest --test-dir build/core -j8 --output-on-failure` (and `build/core-san`); domain `./gradlew -q -Pnd.android=false :domain:test`; app `./gradlew -q :app:testDebugUnitTest :app:lintDebug :app:assembleDebug`.

## Review Focus

1. A song with no beat analysis yet has no waveform: the bar must still show (flat) and still seek — Task 3 `seekBarWithoutAWaveformStillSeeks`.
2. The engine drops its preloaded next song on `playNow`: after a seek the next song must be loaded again — Task 2 `seekReloadsTheNextSong`.
3. Tag durations can be 0 or wrong (VBR MP3): the bar's length must come from the analysis — Task 2 `durationComesFromTheAnalysis`.
4. Seeking during a mix, a skip fade or last call must do nothing — Task 1 `mixingWhileTheOutgoingSongIsAudible`, Task 2 `noSeekDuringAMix` / `noSeekInLastCall`.
5. The worker's unique work uses REPLACE: the start-up retry must run once per analyzer version and queue work only when it deleted something, so it never replaces an "Analyze now" run for nothing — Task 4 `failedSongsAreRetriedOnceAfterADecoderUpdate`.

---

### Task 1: Engine reports a mix in progress

**Files:**
- Modify: `core/include/nd/engine.h`, `core/src/engine.cpp`, `app/src/main/cpp/jni_bridge.cpp`, `domain/src/main/kotlin/com/needledrop/domain/engine/EngineTypes.kt`, `app/src/main/kotlin/com/needledrop/engine/NativeEngine.kt`
- Test: `core/tests/engine_test.cpp`, `app/src/test/kotlin/com/needledrop/playback/PartyPlayerTest.kt` (FakeEngine)

**Interfaces:**
- Produces: `bool nd::Engine::mixing() const` — true while an outgoing song is still audible (a beatmix's `mixOut`, or any voice in `fades`: crossfade, skip, playNow). Kotlin `EngineApi.mixing(): Boolean`; `FakeEngine.mixing` is a `var` (default false).

- [ ] **Step 1: Write the failing test** in `engine_test.cpp`:
```cpp
TEST(EngineTest, mixingWhileTheOutgoingSongIsAudible) {
  nd::Engine e(kRate, false);
  e.playNow(dec(sine(440, -12, 10, kRate)), 0, cold(10), 1);
  e.setNext(dec(sine(440, -12, 10, kRate)), 0, cold(10), 2);
  renderSec(e, 1.0);
  EXPECT_FALSE(e.mixing());
  e.skip();  // 1.5 s fade-out of song 1 under song 2
  renderSec(e, 0.5);
  EXPECT_TRUE(e.mixing());
  renderSec(e, 1.5);
  EXPECT_FALSE(e.mixing());
}
```
- [ ] **Step 2: Run it** — core command. Expected: compile error, `mixing` is not a member of `nd::Engine`.
- [ ] **Step 3: Implement** an `std::atomic<bool> mixing{false}` in the engine impl, stored at the end of each render (`mixOut != nullptr` or any fade still holding a voice); `Engine::mixing()` loads it. JNI `FN(nativeMixing)(JNIEnv*, jclass, jlong h) -> jboolean`; `NativeEngine.mixing()` calls it; add `fun mixing(): Boolean` to `EngineApi` with the doc line above; `FakeEngine`: `var mixing = false; override fun mixing() = mixing`.
- [ ] **Step 4: Run** core and sanitizer suites, then the app command. Expected: all pass (177 core tests).
- [ ] **Step 5: Commit** "Engine: report when a mix between songs is playing".

### Task 2: Seek in the party player and controller

**Files:**
- Modify: `app/src/main/kotlin/com/needledrop/playback/PartyPlayer.kt`, `app/src/main/kotlin/com/needledrop/playback/PartyController.kt`
- Test: `app/src/test/kotlin/com/needledrop/playback/PartyPlayerTest.kt`

**Interfaces:**
- Consumes: `EngineApi.mixing()` (Task 1).
- Produces: `PartyPlayer.seek(sec: Double): Boolean` (suspend; false when refused), `PartyPlayer.canSeek(): Boolean`, `PartyPlayer.currentDurationSec: Double?` (read-only); `PartyController.seek(sec: Double): Job`; `PartyUiState.durationSec: Double? = null`, `PartyUiState.seekable: Boolean = false`. `TrackAccess.prepare(...)` gains `startSec: Double? = null` (before `why`; `gainDb` stays the trailing lambda).

- [ ] **Step 1: Write the failing tests** (fixture: `analysis()` gives duration 200, end of audio 199):
```kotlin
@Test fun seekRestartsTheSongAtTheSpot() = runTest {
    player.start(PlayOrder.ByDateAdded(false))
    assertTrue(player.seek(90.0))
    assertEquals(FakeEngine.Load("now", 1, 6.0, Edges(200.0, 90.0, 199.0, 190.0, false)), engine.loads.last())
}
@Test fun seekPastTheEndStopsOneSecondShort() = runTest {
    player.start(PlayOrder.ByDateAdded(false)); player.seek(500.0)
    assertEquals(198.0, engine.loads.last().edges.leadingSilenceSec, 0.0)
}
@Test fun seekWhilePausedResumes() = runTest {
    player.start(PlayOrder.ByDateAdded(false)); player.pause(); player.seek(30.0)
    assertEquals(PartyPlayer.State.PLAYING, player.state)
}
@Test fun noSeekDuringAMix() = runTest {
    player.start(PlayOrder.ByDateAdded(false)); engine.mixing = true
    assertFalse(player.canSeek()); assertFalse(player.seek(30.0)); assertEquals(1, engine.loads.size)
}
@Test fun noSeekInLastCall() = runTest {
    player.start(PlayOrder.ByDateAdded(false)); player.lastCall = true
    assertFalse(player.seek(30.0))
}
@Test fun seekReloadsTheNextSong() = runTest {
    player.start(PlayOrder.ByDateAdded(false))
    engine.events += EngineEvent.NeedNext(1); player.pump()
    player.seek(60.0)
    engine.events += EngineEvent.NeedNext(1); player.pump()
    assertEquals(FakeEngine.Load("next", 2, 6.0, Edges(200.0, 0.5, 199.0, 190.0, false)), engine.loads.last())
}
@Test fun durationComesFromTheAnalysis() = runTest {
    player.start(PlayOrder.ByDateAdded(false))
    assertEquals(200.0, player.currentDurationSec)
}
```
- [ ] **Step 2: Run** `./gradlew -q :app:testDebugUnitTest --tests 'com.needledrop.playback.PartyPlayerTest'`. Expected: compile errors (`seek`, `canSeek`, `currentDurationSec`).
- [ ] **Step 3: Implement.** `prepare`: `startSec?.coerceIn(0.0, max(0.0, a.endOfAudioSec - 1.0))` wins over the cue and leading silence. `canSeek() = state != STOPPED && !lastCall && queue.current != null && !engine.mixing()`. `seek`: if `!canSeek()` return false; prepare `queue.current` with `startSec`; on null return false (the queue is not advanced); `playNow` with the track id as token, re-apply master gain, `resume()` if paused (state PLAYING), set `preloaded = null` (the engine dropped its next; NeedNext refills it), update `currentEndSec` and `currentDurationSec`. `currentDurationSec` mirrors `currentEndSec`: set from `p.edges.durationSec` in `playCurrent`, from a `preloadedDurationSec` on TrackStarted. Controller: `fun seek(sec: Double) = scope.launch { if (!djActive()) player.seek(sec); publish() }`; `publish()` sets `durationSec = player.currentDurationSec` and `seekable = _state.value.active && !djActive() && player.canSeek()` (check `active` first so publishing never creates the engine).
- [ ] **Step 4: Run** the app command. Expected: all pass.
- [ ] **Step 5: Commit** "Seek within the playing song from the party player".

### Task 3: Seek bar on the Party screen and one-tap start

**Files:**
- Modify: `app/src/main/kotlin/com/needledrop/ui/Waveform.kt`, `app/src/main/kotlin/com/needledrop/ui/PartyScreen.kt`, `app/src/main/kotlin/com/needledrop/ui/MainActivity.kt`
- Test: Create `app/src/test/kotlin/com/needledrop/ui/SeekWaveTest.kt`

**Interfaces:**
- Consumes: `PartyUiState.durationSec`, `PartyUiState.seekable`, `PartyController.seek` (Task 2).
- Produces: `@Composable fun SeekWave(peaks: FloatArray, positionSec: Double, durationSec: Double, enabled: Boolean, onSeek: (Double) -> Unit, modifier: Modifier = Modifier)` in `Waveform.kt`; `PartyScreen(..., onSeek: (Double) -> Unit = {})`.

- [ ] **Step 1: Write the failing tests** (`SeekWaveTest`, Robolectric + compose rule like `WaveformTest`):
```kotlin
@Test fun showsElapsedAndRemaining() {   // 83 s into a 244 s song
    rule.setContent { SeekWave(FloatArray(50) { 0.5f }, 83.0, 244.0, true, {}) }
    rule.onNodeWithText("1:23").assertExists(); rule.onNodeWithText("-2:41").assertExists()
}
@Test fun dragSeeksWhenTheFingerLifts() {
    var to = -1.0
    rule.setContent { SeekWave(FloatArray(50) { 0.5f }, 0.0, 200.0, true, { to = it }) }
    rule.onNodeWithTag(Waveform.TAG).performTouchInput { down(centerLeft); moveTo(center); assertEquals(-1.0, to, 0.0); up() }
    assertEquals(100.0, to, 5.0)
}
@Test fun setProgressSeeks() {   // the accessibility action TalkBack uses
    var to = -1.0
    rule.setContent { SeekWave(FloatArray(50) { 0.5f }, 0.0, 200.0, true, { to = it }) }
    rule.onNodeWithTag(Waveform.TAG).performSemanticsAction(SemanticsActions.SetProgress) { it(0.25f) }
    assertEquals(50.0, to, 0.01)
}
@Test fun disabledIgnoresTouches() {
    var to = -1.0
    rule.setContent { SeekWave(FloatArray(50) { 0.5f }, 0.0, 200.0, false, { to = it }) }
    rule.onNodeWithTag(Waveform.TAG).performTouchInput { down(centerLeft); moveTo(center); up() }
    assertEquals(-1.0, to, 0.0)
}
@Test fun seekBarWithoutAWaveformStillSeeks() {
    var to = -1.0
    rule.setContent { SeekWave(FloatArray(0), 0.0, 200.0, true, { to = it }) }
    rule.onNodeWithTag(Waveform.TAG).performSemanticsAction(SemanticsActions.SetProgress) { it(0.5f) }
    assertEquals(100.0, to, 0.01)
}
```
- [ ] **Step 2: Run** `./gradlew -q :app:testDebugUnitTest --tests 'com.needledrop.ui.SeekWaveTest'`. Expected: compile error, `SeekWave` unresolved.
- [ ] **Step 3: Implement** `SeekWave`: a `Column` of the existing `Waveform` (empty peaks → draw a flat bar, e.g. 120 zero peaks) and a times `Row` (left elapsed, right remaining, both from the shown second). While dragging, progress and the left time follow the finger; `onSeek(fraction × durationSec)` fires on drag end and on tap. When enabled, add a `setProgress` semantics action calling `onSeek`; when disabled, no gestures and no action. `PartyScreen`: replace the waveform block with `SeekWave` whenever `s.durationSec != null` (peaks from `s.music?.waveform` matching the current track, else empty), `enabled = s.seekable`; under "Start the party" add `Text("Shuffles your whole library. Play order has more choices.", style = bodySmall)`. `MainActivity`: `onStart = { vm.party.start(PlayOrder.ShuffleLibrary) }`, `onSeek = { vm.party.seek(it) }`.
- [ ] **Step 4: Run** the app command. Expected: all pass.
- [ ] **Step 5: Commit** "Party screen: one-tap start and a seek bar with elapsed and remaining time".

### Task 4: Retry failed analysis after a decoder update

**Files:**
- Modify: `app/src/main/kotlin/com/needledrop/library/LibraryDb.kt`, `app/src/main/kotlin/com/needledrop/library/LibraryRepository.kt`, `app/src/main/kotlin/com/needledrop/ui/PartyViewModel.kt`, `app/src/main/kotlin/com/needledrop/playback/Adapters.kt`
- Test: `app/src/test/kotlin/com/needledrop/library/LibraryRepositoryTest.kt`

**Interfaces:**
- Produces: `LibraryRepository.ANALYZER_VERSION = 2` (companion; "bump when a decoder or analysis change can make a failed song readable"); `suspend fun LibraryRepository.retryAfterDecoderUpdate(storedVersion: Int): Boolean` — when `storedVersion < ANALYZER_VERSION`, deletes failed rows from `analysis` and `music_analysis` in one transaction and returns true if it deleted any; otherwise touches nothing and returns false. DAO `deleteFailedAnalysis(): Int`, `deleteFailedMusic(): Int`. `PrefsSettingsStore.analyzerVersion: Int` (key `analyzerVersion`, default 0; not on the `SettingsStore` interface).

- [ ] **Step 1: Write the failing test:**
```kotlin
@Test fun failedSongsAreRetriedOnceAfterADecoderUpdate() = runTest {
    // tracks a, b, c scanned; a and b fast-pass failed, c fine; a's full pass failed
    // (insert with the test's existing track helpers and dao.upsertAnalysis / dao.upsertMusic)
    assertTrue(repo.retryAfterDecoderUpdate(0))
    assertEquals(listOf(a, b), repo.pendingAnalysis(10))
    assertEquals(null, dao.music(a))
    assertNotNull(dao.analysis(c))
    dao.upsertAnalysis(AnalysisEntity(a, failed = true))
    assertFalse(repo.retryAfterDecoderUpdate(LibraryRepository.ANALYZER_VERSION))
    assertNotNull(dao.analysis(a))
}
```
- [ ] **Step 2: Run** `./gradlew -q :app:testDebugUnitTest --tests 'com.needledrop.library.LibraryRepositoryTest'`. Expected: compile error, `retryAfterDecoderUpdate` unresolved.
- [ ] **Step 3: Implement** the DAO deletes (`DELETE FROM analysis WHERE failed`, `DELETE FROM music_analysis WHERE failed`), the repository function, the prefs property, and in `PartyViewModel` init: `viewModelScope.launch { if (graph.library.retryAfterDecoderUpdate(prefs.analyzerVersion)) AnalysisWorker.enqueue(getApplication(), whenCharging = true); prefs.analyzerVersion = LibraryRepository.ANALYZER_VERSION }` (use the app's existing `PrefsSettingsStore` instance).
- [ ] **Step 4: Run** the app command. Expected: all pass.
- [ ] **Step 5: Commit** "Retry songs whose analysis failed, once after a decoder update".

### Task 5: Checklist rows and final verification

- [ ] Add to `docs/testing/plan5-checklist.md`: **19** "Start the party plays at once (shuffle); Play order still offers the other orders." **20** "Seek bar: times match the song; drag and lift jumps there with a short blend; greyed out during a mix and during last call's final fade; a song without beats analysed yet still shows a flat bar that seeks." **21** "After installing over a build whose songs failed analysis, Settings → Fast pass shows the failed count falling after the next charge."
- [ ] Run core, sanitizer, domain and app commands. Expected: all pass. Commit "Checklist rows for quick start, seek and retry".
