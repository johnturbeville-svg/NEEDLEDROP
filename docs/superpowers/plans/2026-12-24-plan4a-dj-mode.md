# DJ Mode (Plan 4a) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A two-deck DJ Mode the owner takes over from the party mix with no gap, beatmatches by eye and ear
(pitch, bend, 3-band EQ, up-faders, crossfader, loops, Sync fallback), records, and hands back with Auto or the
safety net.

**Architecture:** A new `DjMixer` (core, own file) owns two decks and is rendered by `Engine`'s existing audio loop
when DJ Mode is on; the playing `Voice` moves between the party path and deck A between two audio blocks.
Continuous controls (faders, EQ, pitch) are lock-free parameters the audio thread reads; discrete actions (load,
play, loop, sync, enter/exit) are queued commands. Kotlin gets a `DjSession` beside `PartyPlayer`, a pure
`SafetyNet`, a `SetRecorder`, a library browser and the DJ screens.

**Tech Stack:** C++17 + GoogleTest (core), Rubber Band v4 (vendored), Kotlin/JUnit5 (domain), Android Kotlin +
Compose + Robolectric/JUnit4 (app), JNI, MediaCodec/MediaMuxer/MediaStore.

**Spec:** `docs/superpowers/specs/2026-12-24-dj-mode-design.md`

## Global Constraints

- No allocation, locking or decoder seeks on the audio thread (`core/tests/realtime_alloc_test.cpp` rule).
- Party Mode behavior and all existing tests stay unchanged.
- No new dependencies (GPLv3 app; Android platform APIs only for recording).
- Every touch target ≥ 48 dp; every control has a content description.
- Pitch range ±8% / ±16% (starts ±8%); bend ±4%; loops 4, 8, 16 beats; "silent" = effective gain < 0.01 (−40 dB).
- A deck is cleared only if it has been live and stayed silent for 8 bars (32 beats at its effective tempo; 16 s
  without a grid), or when it played to its end.
- Safety net: countdown re-arms 30 s after the last touch; last resort in the live song's last 10 s, no cancel.
- Recording: M4A, AAC, 48 kHz stereo, 192 kbps, `Music/Needledrop/Recordings/` via MediaStore (minSdk 29).
- Commit trailer on every commit:
  `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>` and
  `Claude-Session: https://claude.ai/code/session_01MC6wVtnhowZCCrVen3KsQk`.
- Commands: core `cmake --build build/core -j8 && ctest --test-dir build/core`; sanitizer `build/core-san`;
  domain `./gradlew -q -Pnd.android=false :domain:test`; app
  `./gradlew -q :app:testDebugUnitTest :app:lintDebug :app:assembleDebug`.

## Rulings in this plan (from the spec's "left to the builder")

- EQ crossovers at **200 Hz** (unchanged, so the party bass swap is bit-for-bit the same) and **2.5 kHz**.
- Up-fader gain = level² ; crossfader constant-power: A = cos(x·π/2), B = sin(x·π/2), x ∈ [0, 1].
- Loops replay from a per-voice **history buffer** (20 s of resampled source) — no seeks. Releasing a loop plays
  the rest of the current pass, then continues after the loop end (this is seamless and is what "exit" means).
- Key lock off = Rubber Band pitch scale tied to speed; extremes visited on the control thread at enable.
- Cue point ("back to start") = first downbeat after leading silence when the downbeat is confident, else the
  first beat after leading silence, else the leading-silence end. (Spec says "first beat"; a confident "one" makes
  Sync's bar start line up. Cost if wrong: up to 3 beats skipped at the start.)
- Speaker-delay compensation is applied by loading the deck at **cue + delay**, so play starts instantly; "back
  to start" reloads the song.
- Safety-net timing uses the live deck's remaining time to `endOfAudioSec`: countdown shown from 40 s left,
  Auto at 20 s left (the party planner then mixes at once if its start point has passed). A looping live deck has
  no remaining time (no countdown).
- Zoomed waveform: computed at deck load (100 peaks/s), not stored.
- Library pick needs no queue change: `PartyQueue.playNext` already moves the pick to the front, keeps the
  displaced song after it, and `advance()` marks it played (pinned by a test).

## Review Focus

1. Bluetooth disconnect / focus loss in DJ Mode → both decks silent at once, and resume continues both decks
   where they were (Task 4 test `pauseSilencesBothDecks`).
2. A deck song with no beat grid → loads and plays; Sync and loops are no-ops; done rule uses 16 s
   (Task 4 `gridlessDeckClearedAfter16s`, Task 5 `gridlessDeckSyncAndLoopAreNoOps`,
   Task 9 `gridlessTrackLoadsWithoutGrid`).
3. Auto-loading an unreadable song (USB pulled) → skipped and discarded like Party Mode, next song tried
   (Task 9 `unreadableAutoLoadIsSkipped`).
4. Live deck looping near its end → no countdown while looping; countdown returns when the loop is released
   (Task 8 `loopingLiveDeckHoldsTheSafetyNet`).
5. Fast fader drags with the audio thread not rendering → the control thread never blocks
   (Task 4 `parameterSpamNeverBlocks`).

---

### Task 1: 3-band EQ in the crossover

**Files:**
- Modify: `core/src/crossover.h`, `core/src/crossover.cpp`, `core/src/voice.h`
- Test: `core/tests/crossover_test.cpp` (new)

**Interfaces:**
- Produces: `Crossover::process(float* stereo, size_t frames, float low, float mid, float high)`;
  `Voice::setEq(float low, float mid, float high)` (linear 0..2, 0 = kill; also calls `xo_.activate()`).
  `Voice::setBands(low, high)` stays and maps to `setEq(low, high, high)`.

- [ ] **Step 1: Write the failing tests** in `crossover_test.cpp` (48 kHz, 2 s sines at −12 dBFS, measure RMS
  of the last second):
  - `flatAtUnity`: gains (1,1,1) after `activate()` → 50 Hz, 1 kHz, 8 kHz each within ±0.2 dB of input.
  - `killLow` (0,1,1): 50 Hz down ≥ 40 dB; 1 kHz within ±1 dB. `killMid` (1,0,1): 1 kHz down ≥ 20 dB;
    50 Hz and 8 kHz within ±1 dB. `killHigh` (1,1,0): 8 kHz down ≥ 30 dB; 1 kHz within ±1.5 dB.
  - `boostMid` (1,2,1): 1 kHz up 6 dB ±0.7.
  - `inactiveIsBitExact`: before `activate()`, output equals input exactly.
- [ ] **Step 2: Run** `ctest --test-dir build/core -R Crossover` — Expected: build fails (no 5-arg `process`).
- [ ] **Step 3: Implement** a second LR4 split at 2.5 kHz on the high branch (high → mid + high); keep the 10 ms
  glides for all three gains; keep the `activate()` mix-in. Update `Voice::pull` to pass `low_, mid_, high_`.
- [ ] **Step 4: Run** all core tests — Expected: all pass, including every `EngineBeatmix` test (bass swap
  unchanged).
- [ ] **Step 5: Commit** `core: 3-band EQ in the crossover`.

### Task 2: Voice — key lock off, start/history for loops

**Files:**
- Modify: `core/src/voice.h`, `core/src/voice.cpp`
- Test: `core/tests/stretcher_test.cpp`, `core/tests/realtime_alloc_test.cpp`

**Interfaces:**
- Produces (control thread, before hand-off): `void Voice::enableHistory(double seconds)` (allocates a pre-stretch
  stereo history ring at output rate; also usable after hand-off when passed through a command, see Task 4);
  `void Voice::setKeyLock(bool on)` (audio thread; stretched voices only).
- Produces (audio thread): `bool Voice::setLoop(double startSec, double lengthSec)` (false if no history, or the
  start is older than the history holds, or length > capacity); `void Voice::clearLoop()`;
  `bool Voice::looping() const`; `bool Voice::hasHistory() const`.
- `positionSec()` wraps back to `startSec` at the loop end while looping.

- [ ] **Step 1: Write the failing tests**
  - `stretcher_test.cpp::keyLockOffShiftsPitch`: 440 Hz sine, stretched voice, `setSpeed(1.08)`; key lock on →
    zero-crossing frequency 440 ±1%; `setKeyLock(false)` → 475.2 ±1%.
  - `stretcher_test.cpp::loopRepeatsTheRegion`: non-stretched voice over `clickTrack(evenBeats(120, 0, 30))`,
    `enableHistory(20)`; pull 1.0 s, `setLoop(1.0, 2.0)`, pull 6 s → output click onsets every 0.5 s from 1.0 s to
    7.0 s, none missing or doubled (±2 ms); `positionSec()` stays within [1.0, 3.0) after 3.0 s.
  - `stretcher_test.cpp::loopReleaseContinuesAfterLoopEnd`: same setup, `clearLoop()` at 4.2 s → positions keep
    rising past 3.0 with no jump > 1 frame and onsets continue every 0.5 s.
  - `stretcher_test.cpp::loopWorksStretched`: as `loopRepeatsTheRegion` with `enableStretch()` and speed 1.05.
  - `realtime_alloc_test.cpp::keyLockAndLoopDoNotAllocate`: in the counting scope, toggle key lock, sweep speed
    0.8064..1.2064, set and clear loops — zero allocations.
- [ ] **Step 2: Run** `ctest --test-dir build/core -R "Stretcher|RealTime"` — Expected: build fails (new members).
- [ ] **Step 3: Implement**: route both pull paths through one `readSource(float*, n)` that reads ring or history
  and appends to history. Key lock off sets `setPitchScale(speed)` with the time ratio; `enableStretch()` also
  visits pitch scales 0.80 and 1.21 before priming.
- [ ] **Step 4: Run** all core tests and the sanitizer build — Expected: all pass.
- [ ] **Step 5: Commit** `core: voice key lock off, history and loops`.

### Task 3: Core taps — recording ring and zoomed waveform

**Files:**
- Modify: `core/include/nd/engine.h`, `core/src/engine.cpp`, `core/include/nd/analysis.h`, `core/src/analysis.cpp`
- Test: `core/tests/engine_test.cpp`, `core/tests/analysis_test.cpp`

**Interfaces:**
- Produces: `void Engine::startRecording()`, `void Engine::stopRecording()`,
  `int Engine::recordedFrames(float* outStereo, int maxFrames)`, `int64_t Engine::recordDroppedFrames() const`
  (4 s `StereoRing` written after the limiter; full ring drops and counts).
- Produces: `std::vector<float> zoomWaveform(Decoder& d, int pointsPerSec)` — peak |mono| per window, up to
  `kMaxFullAnalysisSec`.

- [ ] **Step 1: Write the failing tests**
  - `EngineTest.recordingCopiesTheOutput`: render 1 s with recording on, draining every block → drained frames
    equal the rendered output exactly; `recordDroppedFrames()` = 0.
  - `EngineTest.recordingDropsWhenNotDrained`: record 6 s without draining → `recordDroppedFrames()` ≈ 2 s of
    frames (±1 block); render output unaffected.
  - `AnalysisTest.zoomWaveformMarksClicks`: `clickTrack(evenBeats(120, 0.25, 5))` at 100 points/s → 500 ±1
    points; the points at 25, 75, 125 … are ≥ 0.3 and points midway between are ≤ 0.01.
- [ ] **Step 2: Run** the three tests — Expected: build fails.
- [ ] **Step 3: Implement** as in Interfaces.
- [ ] **Step 4: Run** all core tests — Expected: pass.
- [ ] **Step 5: Commit** `core: recording tap and zoomed waveform`.

### Task 4: DjMixer — handoff, decks, mixer, live and done

**Files:**
- Create: `core/src/dj_mixer.h`, `core/src/dj_mixer.cpp`
- Modify: `core/include/nd/engine.h`, `core/src/engine.cpp`
- Test: `core/tests/dj_mixer_test.cpp` (new; synchronous `Engine(kRate, false)` and helpers like `engine_test.cpp`)

**Interfaces:**
- Consumes: Task 1 `Voice::setEq`; Task 2 `enableHistory`, `setKeyLock`; existing `Voice`, `retire`, fades.
- Produces in `nd/engine.h`:
  ```cpp
  struct DeckStatus { int64_t token = -1; double positionSec = 0, speed = 1, gain = 0;
                      bool playing = false, live = false, everLive = false, stretched = false; int loopBeats = 0; };
  struct DjStatus { int mode = 0; DeckStatus deck[2]; };  // mode: 0 party, 1 entering (waiting for a mix), 2 DJ
  // EngineEvent::Type gains DeckDone = 4, DjEntered = 5, DjExited = 6 (existing values unchanged)
  void enterDj();   // deck A takes the playing song (after an auto-mix in progress); party next is retired
  void exitDj();    // Auto: live deck -> party current; audible other deck fades 1.5 s, silent one is dropped
  void djLoad(int deck, std::unique_ptr<Decoder> d, double gainDb, const TrackTiming& t, int64_t token, double startSec);
  void djPlay(int deck, bool playing);
  void djSetFader(int deck, float level01);       // parameter (atomic), never queued
  void djSetCrossfader(float x01);                // parameter
  void djSetEq(int deck, float low, float mid, float high);  // parameter, linear 0..2
  void djSetPitch(int deck, double ratio);        // parameter, clamped to [0.84, 1.16]
  void djBend(int deck, int dir);                 // parameter: -1, 0, +1 => speed × (1 + dir·0.04)
  void djSetKeyLock(int deck, bool on);           // command
  DjStatus djStatus() const;                      // lock-free snapshot published once per render block
  ```
- `djLoad` builds the voice on the control thread with `enableStretch()` + `enableHistory(20)` at `startSec`;
  `enterDj` allocates deck A's history on the control thread and passes it with the handoff command.
- Events: `DjEntered(tokenA)` after the handoff; `DjExited(liveToken)` (or `QueueEmpty(0)` when no deck has a
  voice); `DeckDone(token)` when a deck is cleared; `TrackFailed(token)` + nothing else for a null decoder in
  `djLoad`. On `DjExited` the control mirror sets the party current timing/token to the live deck's.
- In DJ Mode, party commands (`playNow`, `setNext`, `skip`) retire their voice and do nothing else.

- [ ] **Step 1: Write the failing tests** (`DjMixer` suite):
  - `handoffIsGapless`: party plays a 440 Hz sine; `enterDj()` mid-song → output has no sample-to-sample jump
    > 0.02 around the handoff, `djStatus().deck[0].token` = the song's token, mode 2, `DjEntered` emitted.
  - `handoffWaitsForAutoMix`: during a beatmix, `enterDj()` → mode 1 until the mix ends, then 2 with the incoming
    song on deck A.
  - `deckAAfterHandoffIgnoresPitch`: unstretched deck A, `djSetPitch(0, 1.05)` → `deck[0].speed` stays 1.0,
    `stretched` false.
  - `crossfaderAndFaders`: two DC decks (0.1); x = 0 → output ≈ deck A; x = 0.5 → each ≈ 0.707 of its level;
    x = 1 → deck B; fader level 0.5 → gain 0.25.
  - `eqKillsBassOnDeck`: deck B 50 Hz sine, `djSetEq(1, 0, 1, 1)` → down ≥ 40 dB.
  - `pitchAndBend`: deck B 120 BPM click track, `djSetPitch(1, 1.04)` → onsets every 0.5/1.04 s ±2 ms;
    `djBend(1, +1)` held → speed 1.04·1.04; `djBend(1, 0)` → back to 1.04.
  - `liveFollowsLouderDeck`: fading A down / B up crosses `live` from A to B; `everLive` sticks.
  - `testRideDoesNotClearDeckB`: B brought up to 0.3 for 2 s (never louder than A) then down → after 20 s B not
    cleared (no `DeckDone`).
  - `barCutDoesNotClearDeckA`: A live at 120 BPM, A's fader to 0 for 15 s (< 16 s = 8 bars) then back → no
    `DeckDone`; at 0 for 17 s → `DeckDone(tokenA)`.
  - `deckThatEndsIsCleared`: a 3 s song on B played to its end → `DeckDone(tokenB)`.
  - `gridlessDeckClearedAfter16s` (Review Focus 2): live gridless deck A silent 15 s → no `DeckDone`; 17 s → done.
  - `exitHandsLiveDeckBack`: B live, A audible → `exitDj()` → `DjExited(tokenB)`, A fades over 1.5 s, party
    `positionSec()` follows B with no gap; party `setNext` afterwards beatmixes from B as usual.
  - `pauseSilencesBothDecks` (Review Focus 1): `pause()` in DJ Mode → silence; `resume()` → both decks continue
    from their positions (±1 block).
  - `parameterSpamNeverBlocks` (Review Focus 5): 10 000 `djSetFader` + `djSetEq` calls with no `render()` return
    (test has a 2 s timeout guard).
  - `realtime_alloc_test.cpp::djRenderDoesNotAllocate`: render 2 s of DJ Mode with fader/EQ/pitch/bend changes —
    zero allocations.
- [ ] **Step 2: Run** `ctest --test-dir build/core -R DjMixer` — Expected: build fails.
- [ ] **Step 3: Implement** `DjMixer` (decks, parameter atomics, render into the block, live/done bookkeeping,
  status double-buffer) and wire `Engine::Impl`: DJ render path = mixer + existing fades + master gain + limiter.
- [ ] **Step 4: Run** all core tests and the sanitizer build — Expected: all pass.
- [ ] **Step 5: Commit** `core: DJ mixer with gapless handoff`.

### Task 5: DjMixer — loops, Sync, synced start

**Files:**
- Modify: `core/include/nd/engine.h`, `core/src/dj_mixer.{h,cpp}`, `core/src/engine.cpp`
- Test: `core/tests/dj_mixer_test.cpp`

**Interfaces:**
- Consumes: Task 2 `setLoop`/`clearLoop`; Task 4 decks and `DeckStatus`.
- Produces: `void djSetLoop(int deck, int beats)` (0 off, 4/8/16; loop starts at the nearest beat, or the next
  beat if the nearest is older than the history); `void djSync(int deck)`.
- Sync: pitch ratio = (bpm_other × speed_other) / bpm_deck, clamped to [0.84, 1.16]. Playing deck → phase error
  wrapped to ±½ beat (±2 beats when both downbeats are confident, aligning bars) is removed by an automatic
  ±4% bend lasting |error| / 0.04. Stopped deck → marked synced; its next `djPlay(true)` starts at the first frame
  where its beat (bar) phase equals the other deck's.

- [ ] **Step 1: Write the failing tests**
  - `loopHoldsEightBeats`: deck B 120 BPM clicks, `djSetLoop(1, 8)` at 10.1 s → loop from 10.0 s, 4 s long;
    `deck[1].positionSec` stays in [10, 14) for 12 s; `loopBeats` = 8; `djSetLoop(1, 0)` → continues past 14 s.
  - `syncMatchesTempoAndPhase`: A 124 BPM, B 126 BPM playing 0.2 beat off → `djSync(1)` → within 4 s, B's speed =
    124/126 ±0.001 and click offsets A↔B ≤ 10 ms (reuse `mixOffsets`/`expectAligned` style).
  - `syncedStartLandsOnTheBar`: both downbeats confident, B stopped at its cue, `djSync(1)`, `djPlay(1, true)` at
    an arbitrary moment → B's first click within 10 ms of one of A's bar clicks.
  - `syncClampsToRange`: A 140 BPM, B 100 BPM → speed 1.16.
  - `gridlessDeckSyncAndLoopAreNoOps` (Review Focus 2): B with `hasGrid=false` → `djSync(1)` and
    `djSetLoop(1, 8)` change nothing.
- [ ] **Step 2: Run** — Expected: build fails.
- [ ] **Step 3: Implement** as in Interfaces.
- [ ] **Step 4: Run** all core tests + sanitizer — Expected: pass.
- [ ] **Step 5: Commit** `core: DJ loops and sync`.

### Task 6: JNI and Kotlin engine API

**Files:**
- Create: `domain/src/main/kotlin/com/needledrop/domain/engine/DjTypes.kt`
- Modify: `domain/src/main/kotlin/com/needledrop/domain/engine/EngineTypes.kt`,
  `app/src/main/cpp/jni_bridge.cpp`, `app/src/main/kotlin/com/needledrop/engine/NativeEngine.kt`,
  `app/src/test/kotlin/com/needledrop/playback/PartyPlayerTest.kt` (FakeEngine compiles)
- Test: `domain/src/test/kotlin/com/needledrop/domain/engine/DjTypesTest.kt` (new)

**Interfaces:**
- Consumes: Tasks 3–5 engine methods.
- Produces (domain):
  ```kotlin
  data class DeckStatus(val token: Long, val positionSec: Double, val speed: Double, val gain: Double,
      val playing: Boolean, val live: Boolean, val everLive: Boolean, val stretched: Boolean, val loopBeats: Int)
  data class DjStatus(val mode: Int, val decks: List<DeckStatus>) {
      companion object { const val PARTY = 0; const val ENTERING = 1; const val DJ = 2
          const val PER_DECK = 9; fun fromArray(a: DoubleArray): DjStatus } }
  interface DjApi { fun enterDj(); fun exitDj()
      fun djLoad(deck: Int, fd: Int, ext: String, gainDb: Double, edges: Edges, token: Long, startSec: Double): Boolean
      fun djPlay(deck: Int, on: Boolean); fun djSetFader(deck: Int, level: Float); fun djSetCrossfader(x: Float)
      fun djSetEq(deck: Int, low: Float, mid: Float, high: Float); fun djSetPitch(deck: Int, ratio: Double)
      fun djBend(deck: Int, dir: Int); fun djSetKeyLock(deck: Int, on: Boolean); fun djSetLoop(deck: Int, beats: Int)
      fun djSync(deck: Int); fun djStatus(): DjStatus
      fun startRecording(); fun stopRecording(); fun recordedFrames(maxFrames: Int): FloatArray
      fun recordDroppedFrames(): Long }
  // EngineEvent gains DeckDone, DjEntered, DjExited (type codes 4, 5, 6) and
  // companion fun fromCode(type: Long, token: Long): EngineEvent? — NativeEngine.pollEvents decodes through it
  ```
- Status array layout: `[mode, then per deck: token, positionSec, speed, gain, playing, live, everLive, stretched,
  loopBeats]` (19 doubles). `NativeEngine` implements `DjApi`; `NativeEngine.zoomWaveform(fd: Int, ext: String,
  pointsPerSec: Int): FloatArray?` (takes ownership of fd like the other calls).

- [ ] **Step 1: Write the failing tests** `DjTypesTest`: `fromArray` round-trips a 19-value array; booleans from
  0/1; token −1 = empty deck; wrong length throws `IllegalArgumentException`; `EngineEvent.fromCode(4, 7)` =
  `DeckDone(7)`, codes 5 and 6 → `DjEntered`/`DjExited`, codes 0–3 unchanged, unknown code → null.
- [ ] **Step 2: Run** domain tests — Expected: compile failure.
- [ ] **Step 3: Implement** types, JNI functions (same `FN()`/`openOwned` patterns), `NativeEngine` overrides.
- [ ] **Step 4: Run** domain tests, app unit tests, `:app:assembleDebug` — Expected: pass.
- [ ] **Step 5: Commit** `DJ engine API over JNI`.

### Task 7: Library browser

**Files:**
- Create: `domain/src/main/kotlin/com/needledrop/domain/LibraryBrowse.kt`,
  `app/src/main/kotlin/com/needledrop/ui/LibraryScreen.kt`
- Test: `domain/src/test/kotlin/com/needledrop/domain/LibraryBrowseTest.kt`, `PartyQueueTest.kt`

**Interfaces:**
- Produces: `enum class LibrarySort { TITLE, BPM, KEY }`;
  `object LibraryBrowse { fun filter(tracks: List<Track>, query: String, sort: LibrarySort): List<Track> }`;
  `@Composable fun LibraryScreen(tracks: List<Track>, onPick: (Track) -> Unit, onBack: () -> Unit)`.

- [ ] **Step 1: Write the failing tests**
  - `LibraryBrowseTest`: only `available` tracks; query words all must match title/artist/album,
    case-insensitive ("daft one" matches "One More Time"/"Daft Punk"); BPM sort ascending, no-BPM last; KEY sort by
    `MusicNotation.camelotNumber`, A before B, no key last; TITLE sort case-insensitive; blank query = all.
  - `PartyQueueTest.libraryPickPlaysNextOnceAndKeepsDisplaced`: upNext [b, c, d]; `playNext(d)` → upNext
    [d, b, c]; after `advance()`, d is current and never returned by later `peekNext`/`advance` in this party.
- [ ] **Step 2: Run** domain tests — Expected: `LibraryBrowse` unresolved; the queue test passes already (it pins
  existing behavior — note it in the ledger).
- [ ] **Step 3: Implement** `LibraryBrowse` and `LibraryScreen` (search field, three sort chips, rows: title,
  artist, BPM via `MusicNotation.bpmLabel`, Camelot key; row tap → `onPick`).
- [ ] **Step 4: Run** domain + app tests, lint — Expected: pass.
- [ ] **Step 5: Commit** `Library browser`.

### Task 8: SafetyNet (pure)

**Files:**
- Create: `domain/src/main/kotlin/com/needledrop/domain/SafetyNet.kt`
- Test: `domain/src/test/kotlin/com/needledrop/domain/SafetyNetTest.kt`

**Interfaces:**
- Produces:
  ```kotlin
  class SafetyNet {
      sealed interface Action { data object None : Action; data class Countdown(val sec: Int) : Action; data object Auto : Action }
      fun touched(nowMs: Long)
      /** liveRemainingSec: null when there is no live deck or it is looping. */
      fun update(nowMs: Long, liveRemainingSec: Double?, otherAudible: Boolean): Action
      companion object { const val SHOW_AT_SEC = 40.0; const val AUTO_AT_SEC = 20.0
          const val LAST_RESORT_SEC = 10.0; const val REARM_MS = 30_000L }
  }
  ```

- [ ] **Step 1: Write the failing tests**
  - remaining 45 → None; 35 → Countdown(15); 20 → Auto; other deck audible → None at any remaining > 10.
  - `touched` at remaining 30 → None; still None 29 s later; Countdown again at 30 s after the touch (Auto if
    remaining ≤ 20 by then).
  - Last resort: touched 1 s ago, remaining 9.5, other silent → Auto.
  - `loopingLiveDeckHoldsTheSafetyNet` (Review Focus 4): remaining null → None; then remaining 30 → Countdown(10).
- [ ] **Step 2: Run** domain tests — Expected: unresolved `SafetyNet`.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** domain tests — Expected: pass.
- [ ] **Step 5: Commit** `Safety net for DJ Mode`.

### Task 9: DjSession

**Files:**
- Create: `app/src/main/kotlin/com/needledrop/playback/DjSession.kt`
- Modify: `app/src/main/kotlin/com/needledrop/playback/PartyPlayer.kt` (TrackAccess gains
  `suspend fun zoomWaveform(track: Track): FloatArray?`; `fun resumeAfterDj(liveToken: Long?)`),
  `LibraryTrackAccess` implementation file
- Test: `app/src/test/kotlin/com/needledrop/playback/DjSessionTest.kt` (FakeDjEngine implementing `EngineApi` and
  `DjApi`; fake clock)

**Interfaces:**
- Consumes: Task 6 `DjApi`, `DjStatus`, events; Task 8 `SafetyNet`; `PartyQueue`, `TrackAccess`, `SettingsStore`.
- Produces:
  ```kotlin
  data class DeckUi(val track: Track?, val status: DeckStatus, val music: MusicAnalysisEntity?,
                    val waveform: FloatArray?, val cueSec: Double)
  data class DjUiState(val mode: Int = DjStatus.PARTY, val decks: List<DeckUi> = emptyList(),
                       val countdownSec: Int? = null, val recording: Boolean = false,
                       val recordingSec: Int = 0, val recordingGap: Boolean = false)
  class DjSession(engine: DjApi, access: TrackAccess, queue: PartyQueue, settings: SettingsStore,
                  latencyMs: () -> Int, nowMs: () -> Long,
                  computeGainDb: (Double, Double) -> Double = NativeEngine::computeGainDb) {
      val state: StateFlow<DjUiState>
      val active: Boolean
      suspend fun enter(); suspend fun exit()
      suspend fun pump(events: List<EngineEvent>)   // events + status + auto-load + safety net
      suspend fun loadFromLibrary(deck: Int, track: Track)  // refused while that deck plays
      suspend fun backToStart(deck: Int)                     // reload at cue + delay (stopped decks only)
      fun touch()                                            // any fader / crossfader / play
      companion object { fun cueSec(a: AnalysisEntity, m: MusicAnalysisEntity?): Double }
  }
  ```
- Load rule: start = `cueSec + latencyMs()/1000` (gain via `computeGainDb` and the party loudness target).
- `DeckDone(token)` for the queue's current → `queue.advance()`; empty deck → auto-load `queue.peekNext()`
  (not already on the other deck). `exit()` makes `queue.current` the live deck's track (advance if it is
  `peekNext`, else `playNext` + `advance`), then `engine.exitDj()`; `PartyPlayer.resumeAfterDj` clears
  `preloaded` and sets state.

- [ ] **Step 1: Write the failing tests** (`DjSessionTest`):
  - `enterLoadsNextOnDeckB`: after `enter()` + `DjEntered`, deck 1 is loaded with `peekNext` at
    `cueSec + latency`.
  - `cueIsFirstConfidentDownbeat`: leading silence 1.0, first beat 0.2, 120 BPM (beats 0.2, 0.7, 1.2, 1.7 …):
    phase 3 → cue 1.7; phase −1 → 1.2; no grid → 1.0.
  - `deckDoneAdvancesQueueAndReloads`: `DeckDone(A)` → `queue.current` = B's track, deck 0 loads the next song.
  - `libraryPickReplacesIdleDeck`: pick for idle deck 1 → `queue.playNext(pick)`, deck 1 reloaded with pick;
    pick refused when deck 1 `playing`.
  - `unreadableAutoLoadIsSkipped` (Review Focus 3): `openFd` null for the next song → it is discarded and the one
    after loads.
  - `gridlessTrackLoadsWithoutGrid` (Review Focus 2): a track with no full analysis loads with `music = null`
    and `cueSec` = its leading silence.
  - `countdownThenAuto`: live remaining 35 → `countdownSec` 15; remaining 20 → `exitDj` called.
  - `touchCancelsCountdown`: `touch()` → countdown null; last resort at remaining 9 still calls `exitDj`.
  - `exitMakesLiveDeckCurrent`: B live, queue current A → after `exit()`, `queue.current` is B's track.
- [ ] **Step 2: Run** `./gradlew -q :app:testDebugUnitTest --tests '*DjSessionTest*'` — Expected: compile failure.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** app unit tests — Expected: pass.
- [ ] **Step 5: Commit** `DJ session: decks, queue, safety net`.

### Task 10: SetRecorder

**Files:**
- Create: `app/src/main/kotlin/com/needledrop/playback/SetRecorder.kt`
- Test: `app/src/test/kotlin/com/needledrop/playback/SetRecorderTest.kt`

**Interfaces:**
- Consumes: Task 6 `startRecording`, `recordedFrames`, `recordDroppedFrames`, `stopRecording`.
- Produces: `class SetRecorder(context: Context, engine: DjApi)` with `fun start(): Boolean`, `fun stop()`,
  `val recording: Boolean`, `val elapsedSec: Int`, `val hadGap: Boolean`; companion
  `fun fileName(t: java.time.LocalDateTime): String` = `"Needledrop yyyy-MM-dd HH.mm.m4a"`,
  `fun toPcm16(src: FloatArray, dst: ShortArray)` (clamps to ±1).
- Own thread drains every 20 ms, AAC LC 192 kbps 48 kHz stereo via MediaCodec → MediaMuxer on the MediaStore
  item (`RELATIVE_PATH` `Music/Needledrop/Recordings`, `IS_PENDING` 1 until `stop()`).

- [ ] **Step 1: Write the failing tests**: `fileName(2026-12-24T22:15)` = `"Needledrop 2026-12-24 22.15.m4a"`;
  `toPcm16([0, 1, -1, 1.5, -2])` = `[0, 32767, -32767, 32767, -32767]`.
- [ ] **Step 2: Run** — Expected: compile failure.
- [ ] **Step 3: Implement** (encoder path is verified on the device checklist; Robolectric has no MediaCodec).
- [ ] **Step 4: Run** app unit tests, lint — Expected: pass.
- [ ] **Step 5: Commit** `Set recording to M4A`.

### Task 11: DJ screens and wiring

**Files:**
- Create: `app/src/main/kotlin/com/needledrop/ui/DjScreen.kt`, `app/src/main/kotlin/com/needledrop/ui/DjUiLogic.kt`
- Modify: `app/src/main/kotlin/com/needledrop/playback/PartyController.kt`, `.../ui/PartyScreen.kt`,
  `.../ui/MainActivity.kt`, `.../ui/PartyViewModel.kt`
- Test: `app/src/test/kotlin/com/needledrop/ui/DjUiLogicTest.kt`

**Interfaces:**
- Consumes: Task 9 `DjSession`/`DjUiState`, Task 10 `SetRecorder`, Task 7 `LibraryScreen`.
- Produces:
  ```kotlin
  object DjUiLogic {
      data class Tick(val sec: Double, val bar: Boolean)
      fun beatTicks(firstBeatSec: Double, bpm: Double, downbeatPhase: Int, fromSec: Double, toSec: Double): List<Tick>
      fun pitchRatio(fader: Float /* -1..1 */, rangePercent: Int /* 8 | 16 */): Double  // 1 + fader·range/100
      fun effectiveBpm(bpm: Double, speed: Double): String        // one decimal, "—" when no BPM
      fun wide(widthDp: Int): Boolean                              // >= 600
      const val WINDOW_SEC = 8.0                                   // 4 s either side of the playhead
  }
  ```
- `PartyController`: owns `DjSession` + `SetRecorder`; loop pumps `dj.pump(engine.pollEvents())` when
  `dj.active`, else `player.pump()`; output stays on while `dj.active`; DJ control methods each call `dj.touch()`
  where the spec says (faders, crossfader, play). Recording keeps going across Auto and stops in `partyOver()`
  and `endSession()`.
- `MainActivity`: `Screen.Dj`, `Screen.Library` (with target deck); Party screen shows a **DJ** button while the
  party is active; DJ screen's **Auto** returns to Party.
- `DjScreen`: wide and compact layouts per the spec sketch; stacked waveforms (same time scale, heard position
  = `LatencyCalibrator.displayPositionSec`, extrapolated per frame from position + speed), beat ticks (bar ticks
  heavier when confident), countdown banner, REC with elapsed time and gap notice; deck A's pitch/bend/key
  lock/sync greyed when `stretched` is false.

- [ ] **Step 1: Write the failing tests** `DjUiLogicTest`: ticks for 120 BPM first beat 0.25 in [1.0, 3.0] =
  1.25, 1.75, …, 2.75; bar = true where (index − phase) % 4 == 0, all false for phase −1; `pitchRatio(0.5f, 8)` =
  1.04, `pitchRatio(-1f, 16)` = 0.84; `effectiveBpm(124.0, 1.016)` = "126.0"; `wide(599)` false, `wide(600)` true.
- [ ] **Step 2: Run** — Expected: compile failure.
- [ ] **Step 3: Implement** logic, screens and wiring.
- [ ] **Step 4: Run** all suites (core, sanitizer, domain, app tests, lint, assembleDebug) — Expected: pass.
- [ ] **Step 5: Commit** `DJ screens`.

### Task 12: Device checklist

**Files:**
- Create: `docs/testing/plan4a-dj-checklist.md`

- [ ] **Step 1: Write** numbered checks for the Fold (unfolded and cover screen) and one ordinary phone, each with
  the expected result: gapless handoff; line up by eye then ride in by ear on Bluetooth; key lock on/off by ear;
  bend and pitch range; loops 4/8/16 on the beat; Sync on a playing and a stopped deck; test ride and bar cut
  don't lose songs; 8-bar clear; library pick; countdown, touch-cancel, re-arm, last resort; Auto mid-blend;
  Bluetooth disconnect in DJ Mode; record 10 minutes, file plays in another app, survives Auto; every control hit
  with a thumb at arm's length.
- [ ] **Step 2: Commit** `Plan 4a device checklist`.
