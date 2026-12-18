# Plan 2 — Beatmix, Key/BPM/Chords, Latency Calibration Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Party Mode beatmixes steady-beat songs (tempo-matched with key lock, beat-aligned, bass-swap blend) and falls back to Plan 1's smart fade otherwise. It also shows key, BPM, approximate chord and a waveform, and corrects on-screen timing for Bluetooth delay with a tap-along calibration.

**Architecture:** A second, slower analysis pass in the C++ core produces a beat grid (qm-dsp TempoTrackV2 plus linear regression), a key (qm-dsp GetKeyMode), a chord timeline (beat-synchronous chroma plus triad templates) and a waveform overview. These are cached in Room by a second WorkManager pass. `planTransition` gains a Beatmix kind. The engine executes it with a Rubber Band real-time stretcher on the incoming voice, a phase-locked start, an LR4 crossover bass swap, and a tempo ramp back to 1.0 after the mix. Latency calibration plays engine-generated clicks and matches touch timestamps to the clicks' render times.

**Tech Stack:** As in Plan 1, plus vendored qm-dsp (GPLv2+, github.com/c4dm/qm-dsp, tag `qm-vamp-plugins-v1.8.0`) and Rubber Band Library (GPLv2+, github.com/breakfastquay/rubberband, tag `v4.0.0`, built from `single/RubberBandSingle.cpp`, which uses the built-in FFT and resampler).

**Spec:** `docs/superpowers/specs/2026-12-17-needledrop-design.md` (§7.1, 7.3, 7.4, 7.6, 7.7, 9, 13). Builds on Plan 1 (`docs/superpowers/plans/2026-12-17-plan1-party-mode.md`), branch `plan2-beatmix` stacked on `plan1-party-mode`.

## Global Constraints

- Everything from Plan 1's Global Constraints still holds: GPLv3, local files only, no INTERNET permission, minSdk 29, C++17 `-Wall -Wextra -Werror` on our sources, vendored code built with `-w`, and the commit trailer.
- Anti-goal (spec §4): **no trainwreck beatmixes.** When in doubt, fade. Beatmix requires full analysis of both songs, steadiness ≥ 0.7 on both, and a BPM match within ±6% after half/double-time folding.
- Spec §7.3: when beatmix is not chosen, Plan 1's smart fade and cold-ending rules apply unchanged. No gap ever.
- Spec §7.1: two passes. The fast pass (Plan 1) covers the whole library first; the full pass (BPM/grid/key/chords) runs after it. Results are keyed by the existing fingerprint.
- Spec §7.6: chord is labelled approximate (UI prefix "≈"). Key format is `"A minor / 8A"`.
- Audio thread: no locks, allocation, I/O or logging in `Engine::render` or anything it calls. Stretchers are allocated on the control thread.
- Bluetooth reconnect stays paused (owner decision, spec §7.7). Do not add auto-resume.
- Beatmix numbers (builder's call, fixed here): BPM tolerance ±6%; mix length 32 beats (8 bars), shortened to 16 if the room isn't there, else fade; bass swap at the mix midpoint; tempo ramp back to ratio 1.0 over 32 beats after the mix; phase-lock correction clamped to ±0.5% of ratio.

## Review Focus

1. A song whose tempo changes partway (live drummer, intro at a different tempo) must fall back to fade, never beatmix. Test: `beatGrid.driftingTempoIsUnsteady` in Task 1, and `planner.unsteadyFallsBackToFade` in Task 5.
2. Skip, or switching the next song, during a beatmix must cut cleanly with no stuck stretched voice and no silence. Test: `engine.skipDuringBeatmixStartsNextCleanly` in Task 6.
3. Beat alignment must not drift over a full 32-beat mix, even when Rubber Band output timing jitters. Test: `engine.beatmixStaysAlignedWithin20ms` in Task 6.
4. Silence, noise or a spoken-word track must give "no key / no BPM", not garbage, and must not crash. Tests: `beatGrid.silenceHasNoTempo`, `key.noiseIsLowConfidence` and `chords.silenceIsNoChord` in Tasks 1–2; the UI shows "—".
5. A DB upgrade from Plan 1 (v1 schema) must keep the library and fast analysis. Test: `LibraryMigrationTest.v1ToV2KeepsTracksAndAnalysis` in Task 4.

---

### Task 1: Beat grid analysis (core)

**Files:**
- Create: `core/third_party/qm-dsp/` (vendor only what's needed: `dsp/tempotracking/TempoTrackV2.*`, `dsp/onsets/DetectionFunction.*`, `dsp/onsets/PeakPicking.*`, `dsp/keydetection/GetKeyMode.*`, `dsp/chromagram/*`, `dsp/rateconversion/Decimator.*`, `dsp/signalconditioning/*`, `dsp/transforms/FFT.*`, `dsp/phasevocoder/*`, `maths/*`, `base/*`, `ext/kissfft/*`, COPYING). Record the commit in `core/third_party/README.md`.
- Create: `core/include/nd/beats.h`, `core/src/beats.cpp`, `core/tests/beats_test.cpp`
- Modify: `core/CMakeLists.txt` (add the qm sources to `nd_third_party` with `-w` and the include dir `third_party/qm-dsp`; add kissfft's `kiss_fft.c` and `kiss_fftr.c`), `core/tests/signals.h` (add `clickTrack`)

**Interfaces:**
- Produces:
  ```cpp
  namespace nd {
  struct BeatGrid { double bpm = 0; double firstBeatSec = 0; double steadiness = 0; };  // bpm 0 = no tempo
  BeatGrid analyzeBeats(const float* mono, size_t frames, int rate);
  constexpr double kMinSteadiness = 0.7;
  }
  ```
  `ndtest::clickTrack(std::vector<double> beatTimesSec, double totalSec, int rate, double freqHz = 1000)` makes stereo 10 ms decaying sine clicks at the given times.

- [ ] **Step 1: Write failing tests** in `beats_test.cpp`:
  - `steady120`: clicks every 0.5 s starting at 0.25 s, 60 s long → `bpm` within 0.05 of 120, `firstBeatSec` within 0.01 of 0.25 (mod 0.5), `steadiness >= 0.9`.
  - `steady128and95_5`: the same checks at 128 and 95.5 BPM.
  - `driftingTempoIsUnsteady`: tempo ramps linearly 112→128 BPM over 90 s → `steadiness < 0.7`.
  - `silenceHasNoTempo`: 30 s of silence → `bpm == 0`, `steadiness == 0`.
  - `shortTrackHasNoTempo`: 3 s of clicks → `bpm == 0` (fewer than 16 beats).
- [ ] **Step 2: Run** `cmake --build build/core -j8 && ctest --test-dir build/core -R Beat`. Expected: FAIL (does not compile).
- [ ] **Step 3: Implement `analyzeBeats`.** Run qm `DetectionFunction` (type `DF_COMPLEXSD`, step 512 / frame 1024 at the input rate) and `TempoTrackV2::calculateBeatPeriod` plus `calculateBeats`, which gives beat times. If there are fewer than 16 beats, return the default. Otherwise fit beat index → time by least squares: slope s, intercept c. Set `bpm = 60/s`. Set `firstBeatSec` = the earliest beat time on the fitted line that is ≥ 0. Set `steadiness = clamp(1 − rmsResidualMs/50, 0, 1)`.
- [ ] **Step 4: Run** the same command. Expected: 5/5 PASS, and all earlier core tests still pass.
- [ ] **Step 5: Commit** "core: beat grid analysis (qm-dsp + regression)".

### Task 2: Key and chord analysis (core)

**Files:**
- Create: `core/include/nd/tonal.h`, `core/src/tonal.cpp`, `core/tests/tonal_test.cpp`
- Modify: `core/tests/signals.h` (add `triad(rootMidi, minor, sec, rate)`: three sines plus octaves, −18 dBFS)

**Interfaces:**
- Consumes: `BeatGrid` (Task 1).
- Produces:
  ```cpp
  namespace nd {
  struct KeyResult { int tonic = -1; bool minor = false; double confidence = 0; };  // tonic 0=C..11=B, -1 = none
  struct ChordSegment { double startSec; int root; bool minor; };                   // root -1 = no chord
  KeyResult analyzeKey(const float* mono, size_t frames, int rate);
  std::vector<ChordSegment> analyzeChords(const float* mono, size_t frames, int rate, const BeatGrid& grid);
  }
  ```

- [ ] **Step 1: Write failing tests:**
  - `key.cMajorProgression`: C–F–G–C triads, 4 s each, repeated 4× → tonic 0, major, confidence ≥ 0.5.
  - `key.aMinorProgression`: Am–Dm–E–Am → tonic 9, minor.
  - `key.noiseIsLowConfidence`: white noise → tonic −1.
  - `chords.followsProgression`: C–Am–F–G, 2 s each, with a 120 BPM grid → segment starts within 0.5 s of 0/2/4/6 and roots 0, 9 (minor), 5, 7.
  - `chords.silenceIsNoChord`: → a single segment with root −1.
  - `chords.noGridUsesHalfSecondFrames`: grid bpm 0 still returns segments.
- [ ] **Step 2: Run** `ctest --test-dir build/core -R "key|chords"`. Expected: FAIL.
- [ ] **Step 3: Implement.**
  - **Key:** use qm `GetKeyMode` (block decimation 8; tuning 440). Map its 1..24 result to tonic/minor. Confidence is the margin between the best and second-best key-profile correlation; return tonic −1 when the margin is < 0.05 or the RMS level is < −50 dBFS.
  - **Chords:** use a qm `Chromagram` (min 65 Hz, max 2093 Hz, 12 bins/octave) averaged over each beat. With no grid, use 0.5 s frames.
  - Score 24 binary triad templates plus "no chord" (a frame whose energy is below −50 dBFS, or whose best cosine similarity is < 0.6).
  - Smooth with a 3-frame median over labels, then merge equal neighbours and drop segments shorter than 2 frames into their predecessor.
- [ ] **Step 4: Run.** Expected: 6/6 PASS.
- [ ] **Step 5: Commit** "core: key and approximate chord analysis".

### Task 3: Full analysis entry point + JNI

**Files:**
- Modify: `core/include/nd/analysis.h`, `core/src/analysis.cpp`, `core/tests/analysis_test.cpp`, `app/src/main/cpp/jni_bridge.cpp`, `app/src/main/kotlin/com/needledrop/engine/NativeEngine.kt`, `domain/src/main/kotlin/com/needledrop/domain/engine/EngineTypes.kt`, `domain/src/test/.../EngineTypesTest.kt`

**Interfaces:**
- Consumes: Tasks 1–2.
- Produces:
  ```cpp
  struct FullAnalysis { BeatGrid grid; KeyResult key; std::vector<ChordSegment> chords; std::vector<float> waveform; };  // waveform: 400 peak values 0..1
  std::optional<FullAnalysis> analyzeFull(Decoder& decoder);   // nullopt when undecodable
  ```
  The JNI function `nativeAnalyzeFull(fd: Int, ext: String): DoubleArray?` returns a flat layout: `[bpm, firstBeat, steadiness, tonic, minor(0/1), keyConf, nChords, (start, root, minor)×n, 400 waveform values]`.
  In Kotlin (domain), `data class FullAnalysis(val bpm: Double, val firstBeatSec: Double, val steadiness: Double, val keyTonic: Int, val keyMinor: Boolean, val chords: List<Chord>, val waveform: FloatArray)` with `companion fun fromArray(a: DoubleArray): FullAnalysis?`, and `data class Chord(val startSec: Double, val root: Int, val minor: Boolean)`. `NativeEngine.analyzeFull(fd, ext): FullAnalysis?` closes the fd, as `analyzeFast` does.

- [ ] **Step 1: Write failing tests:**
  - `analysis.fullOnFixtureFiles`: the `sine440.*` fixtures give a result with `waveform.size() == 400`, and `bpm == 0` (a sine has no beat).
  - `analysis.fullDownmixesAndHandlesShortRead`: a VectorDecoder that fails mid-file → nullopt.
  - Domain `EngineTypesTest.fullAnalysisRoundTrip`: a hand-built array round-trips; a truncated array → null.
- [ ] **Step 2: Run** the core and domain tests. Expected: FAIL.
- [ ] **Step 3: Implement** `analyzeFull`. Decode the whole file to mono at its native rate. Reject files over 20 minutes by returning a result with `bpm = 0` and the key/chords skipped; only the waveform is filled. Each waveform value is the peak absolute value over 1/400 of the track. Then add the JNI glue and the Kotlin parsing.
- [ ] **Step 4: Run** `ctest --test-dir build/core && ./gradlew -q -Pnd.android=false :domain:test && ./gradlew -q :app:assembleDebug`. Expected: all pass.
- [ ] **Step 5: Commit** "core+jni: full analysis (beats, key, chords, waveform)".

### Task 4: Library storage, migration and second analysis pass (app)

**Files:**
- Modify: `app/src/main/kotlin/com/needledrop/library/LibraryDb.kt` (version 2; new table), `LibraryRepository.kt`, `AnalysisWorker.kt`, `app/build.gradle.kts` (Room schema export to `app/schemas`, plus `room-testing` as a test dependency)
- Create: `app/src/test/kotlin/com/needledrop/library/LibraryMigrationTest.kt`; extend `LibraryRepositoryTest.kt`

**Interfaces:**
- Consumes: `FullAnalysis` (Task 3).
- Produces:
  - `@Entity("music_analysis") MusicAnalysisEntity(trackId PK, failed, bpm, firstBeatSec, steadiness, keyTonic, keyMinor, chords: String /* "start:root:minor;…" */, waveform: ByteArray /* 400 bytes, value×255 */)`
  - `MIGRATION_1_2` (create table only)
  - `LibraryRepository.musicFor(trackId): MusicAnalysisEntity?`
  - `LibraryRepository.analyzeFullNow(trackId): MusicAnalysisEntity?`
  - `LibraryRepository.pendingFullAnalysis(limit): List<Long>`: tracks that are present and mounted, have a successful fast analysis, and have no music row
  - `fullAnalysisProgress(): Flow<Pair<Int, Int>>`
  - `LibraryRepository` takes an injected `fullAnalyzer: (Int, String) -> FullAnalysis?`

- [ ] **Step 1: Write failing tests:**
  - `LibraryMigrationTest.v1ToV2KeepsTracksAndAnalysis` (Room `MigrationTestHelper`; requires exporting the v1 schema JSON. Generate it from the `plan1-party-mode` head before bumping the version, and commit it).
  - `fullPassRunsOnlyAfterFastPass`
  - `fullPassSkipsUnmounted`
  - `undecodableFullMarksFailedOnce`
  - `chordsRoundTripThroughStorage`
- [ ] **Step 2: Run** `./gradlew -q :app:testDebugUnitTest --tests '*Library*'`. Expected: FAIL.
- [ ] **Step 3: Implement.** The worker loop:
  - Drain `pendingAnalysis` first, then `pendingFullAnalysis`, with the same stop-when-no-progress rule.
  - Show the progress line in Settings as "Fast pass n/N · Beats & key n/N".
- [ ] **Step 4: Run** the same command. Expected: PASS.
- [ ] **Step 5: Commit** "app: store full analysis; second WorkManager pass; DB v2".

### Task 5: Beatmix planner (core, pure)

**Files:**
- Modify: `core/include/nd/transition.h`, `core/src/transition.cpp`, `core/tests/transition_test.cpp`

**Interfaces:**
- Consumes: `BeatGrid`.
- Produces:
  ```cpp
  struct TrackTiming { EdgeAnalysis edges; BeatGrid grid; bool hasGrid = false; };
  enum class TransitionKind { Cold, Fade, Beatmix };
  struct TransitionPlan {                 // existing fields keep their meaning
    TransitionKind kind = TransitionKind::Cold;
    double startNextAtSec = 0, nextStartOffsetSec = 0, fadeOutSec = 0;
    double tempoRatio = 1.0;              // incoming playback speed (key-locked); 1.0 unless Beatmix
    int mixBeats = 0;                     // 32 or 16
    double incomingBeatSec = 0;           // incoming beat period in its own time after half/double folding
  };
  TransitionPlan planTransition(const TrackTiming& out, const TrackTiming& in, bool beatmixAllowed);
  ```
  Keep the old `planTransition(EdgeAnalysis, EdgeAnalysis)` as a wrapper that calls `hasGrid=false`.
  Constants: `kBeatmixTolerance = 0.06`, `kMixBeats = 32`, `kMinMixBeats = 16`.

- [ ] **Step 1: Write failing tests:**
  - `beatmixWhenCompatible`: out 124 BPM, in 126 BPM, both steadiness 0.95 → kind Beatmix, `tempoRatio == 124/126` (±1e-9), `mixBeats == 32`.
  - `mixEndsAtOutroAndStartsOnABar`: the mix ends at or before `fadeStartSec` (fade outro) or `endOfAudioSec` (cold); `startNextAtSec` = `firstBeatSec + k·4·beat` for an integer k.
  - `incomingStartsOnItsFirstBarAfterSilence`: `nextStartOffsetSec` = the first `firstBeatSec + 4j·beat` ≥ `leadingSilenceSec`.
  - `halfTimeFolds`: out 85 BPM, in 170 BPM → Beatmix, `tempoRatio` ≈ 1.0, `incomingBeatSec` ≈ 60/85.
  - `tooFarApartFades`: 124 vs 140 → Fade (Plan 1 values).
  - `unsteadyFallsBackToFade`: steadiness 0.6 on either → Fade.
  - `noGridFallsBackToFade` (`hasGrid=false`), and `beatmixAllowed=false` → Fade.
  - `notEnoughRoomUses16ThenFades`: if the outgoing has <32 but ≥16 beats before its outro end → 16; <16 → Fade.
  - Every Plan 1 transition test still passes through the wrapper.
- [ ] **Step 2: Run** `ctest --test-dir build/core -R Transition`. Expected: FAIL.
- [ ] **Step 3: Implement.** Fold the incoming BPM by ×2 or ÷2 when that brings it within tolerance. `tempoRatio = outBpm / inBpmFolded`. The mix end is the last outgoing bar line ≤ the outro end. `startNextAtSec` = mix end − mixBeats·outBeat.
- [ ] **Step 4: Run.** Expected: PASS.
- [ ] **Step 5: Commit** "core: beatmix transition planner".

### Task 6: Engine beatmix execution (core)

**Files:**
- Create: `core/third_party/rubberband/` (vendor `single/`, `src/`, `rubberband/`, COPYING), `core/src/stretcher.{h,cpp}`, `core/src/crossover.{h,cpp}`
- Modify: `core/CMakeLists.txt` (add `RubberBandSingle.cpp` to `nd_third_party`), `core/src/voice.{h,cpp}`, `core/src/engine.cpp`, `core/include/nd/engine.h`, `core/tests/engine_test.cpp`, new `core/tests/stretcher_test.cpp`

**Interfaces:**
- Consumes: `TransitionPlan`/`TrackTiming` (Task 5).
- Produces:
  - `Engine::playNow` and `setNext` take `const TrackTiming&` in place of `EdgeAnalysis` (keep the old overloads, which wrap with `hasGrid=false`).
  - `Engine::setBeatmixAllowed(bool)` (atomic).
  - `Engine::nextTransitionKind() -> int` (0 Cold, 1 Fade, 2 Beatmix, −1 none) for the UI.
  - `class Stretcher { Stretcher(int rate); void setRatio(double); size_t process(Voice& src, float* out, size_t frames); double sourcePosSec() const; }`, real-time, R2 "faster" engine, pitch preserved. Allocation happens only in the constructor, which runs on the control thread.
  - `class Crossover { void process(float* stereo, size_t frames, float lowGain, float highGain); }`: LR4 at 200 Hz.

- [ ] **Step 1: Write failing tests:**
  - `stretcher.keyLockKeepsPitch`: 440 Hz at ratio 1.05 → the output frequency (zero-crossing count) is within 1% of 440, and the duration scales by 1/1.05 within 1%.
  - `stretcher.startsOnTime`: the first output frame corresponds to source 0 (prime with `getPreferredStartPad`, discard `getStartDelay`): a click at source 0.5 s appears at output 0.5/ratio s ±3 ms.
  - `engine.beatmixStaysAlignedWithin20ms`: out = 124 BPM clicks in the LEFT channel only, in = 126 BPM clicks in the RIGHT channel only, both with full grids. Render through the mix. Every right-channel click onset during the mix is within 20 ms of the nearest left onset (owner: allow 20 ms of wiggle room), and the mean absolute offset over the mix is ≤ 5 ms (catches steady drift).
  - `engine.bassSwapAtMidpoint`: incoming = 60 Hz sine + clicks. Its 60 Hz energy in the first half of the mix is < −30 dB relative to the second half. The outgoing's 60 Hz is cut after the midpoint.
  - `engine.tempoRampsBackAfterMix`: 32 beats after the mix end, the incoming plays at ratio 1.0 (its clicks are spaced 60/126 s ±2 ms).
  - `engine.skipDuringBeatmixStartsNextCleanly`: skip mid-mix → the outgoing and incoming both fade over 0.3 s, the queued next starts, no gap > 50 ms, and the stretched voice is garbage-collected (live voices return to 1).
  - `engine.beatmixDisallowedFades`.
  - All existing engine tests still pass.
- [ ] **Step 2: Run** `ctest --test-dir build/core`. Expected: the new tests FAIL.
- [ ] **Step 3: Implement.**
  - In `setNext`, when the control-side plan is Beatmix, the control thread builds a `Stretcher` and attaches it to the incoming voice.
  - In `renderBlock`:
    - At `startNextAtSec`, start the incoming at `nextStartOffsetSec` and switch the mix state to Mixing (no Plan 1 fade).
    - Over `mixBeats`, apply an equal-power volume crossfade.
    - Bass swap: the incoming's low gain is 0 until the midpoint, then 1. The outgoing's low gain is 1 until the midpoint, then 0.
    - Each block, apply phase lock: `err = expectedInPos − stretcher.sourcePosSec()`, and set the ratio to `plan.tempoRatio × (1 + clamp(err × 0.5, ±0.005))`.
    - After the mix: retire the outgoing, emit `TrackStarted` at the mix start (unchanged contract), then ramp the ratio to 1.0 linearly over 32 incoming beats.
  - `positionSec()` reports the source position of the current voice.
- [ ] **Step 4: Run** the full core tests plus the sanitizer build `build/core-san`. Expected: all pass, clean.
- [ ] **Step 5: Commit** "core: beatmix execution with key-locked time-stretch".

### Task 7: Wire beatmix into the party player (app + domain)

**Files:**
- Modify: `domain/.../engine/EngineTypes.kt` (`Edges` gains `bpm`, `firstBeatSec`, `steadiness`, `hasGrid`, all with defaults), `domain/.../Track.kt` (`bpm: Double? = null`, `keyTonic: Int? = null`, `keyMinor: Boolean = false`), `domain/.../Similar.kt`, `app/.../playback/PartyPlayer.kt`, `Adapters.kt`, `PartyController.kt`, `jni_bridge.cpp`, `NativeEngine.kt`, tests in `PartyPlayerTest.kt` and `SimilarTest.kt`

**Interfaces:**
- Consumes: Tasks 4 and 6.
- Produces:
  - `TrackAccess.musicFor(trackId): MusicAnalysisEntity?`
  - `SettingsStore.beatmix: Boolean` (default true)
  - `PartyController.setBeatmix(on)`
  - `EngineApi.setBeatmixAllowed(on)` and `EngineApi.nextTransitionKind(): Int`

- [ ] **Step 1: Write failing tests:**
  - `PartyPlayerTest.fullAnalysisPassesGrid`: with a music row, the loaded `Edges.hasGrid` is true and the bpm matches.
  - `noFullAnalysisMeansNoGrid`
  - `beatmixSettingReachesEngine`
  - `SimilarTest.prefersMixableTempo`: among same-tier candidates, it picks one within ±6% BPM of the last song when one exists.
  - `SimilarTest.keyCompatibleBreaksTies`: prefers Camelot neighbours (same number ±1, or same number with A/B switched).
- [ ] **Step 2: Run** the domain and app unit tests. Expected: FAIL.
- [ ] **Step 3: Implement.** Similar keeps the Plan 1 tiers. Within the chosen tier, it narrows to candidates with mixable tempo, then to key-compatible candidates, at each step only if any remain. LibraryRepository fills `Track.bpm` and `Track.key*` from the music table (LEFT JOIN in `trackRows`).
- [ ] **Step 4: Run.** Expected: PASS, and `assembleDebug` succeeds.
- [ ] **Step 5: Commit** "app: beatmix in Party Mode; tempo/key-aware continuation".

### Task 8: Latency calibration

**Files:**
- Modify: `core/include/nd/engine.h`, `core/src/engine.cpp`, `core/tests/engine_test.cpp`, `app/src/main/cpp/oboe_output.{h,cpp}`, `jni_bridge.cpp`, `NativeEngine.kt`
- Create: `domain/src/main/kotlin/com/needledrop/domain/LatencyCalibrator.kt` + test, `app/.../playback/OutputLatencyStore.kt`, `app/.../ui/CalibrationScreen.kt`

**Interfaces:**
- Produces:
  - `Engine::startClicks(double bpm)` and `Engine::stopClicks()`. Clicks are mixed over silence, and the music is paused while clicking.
  - `Engine::clickFrames(int64_t* out, int max) -> int`: the output-frame index of each click rendered, via an SPSC queue.
  - `OboeOutput` records `(framesWritten, CLOCK_MONOTONIC ns)` at each callback. `nativeClickTimesNs(h): LongArray` converts click frames to monotonic ns.
  - `object LatencyCalibrator { fun estimateMs(clickNs: List<Long>, tapNs: List<Long>): Int? }`: each tap is matched to its nearest click. Taps whose offset is more than 100 ms from the median are rejected. The result is the median offset when there are ≥ 8 valid taps and it lies in 0..1000 ms; otherwise null.
  - `OutputLatencyStore.get(deviceKey): Int?` and `set(deviceKey, ms)`, where `deviceKey = "${type}:${productName}"` of the active output `AudioDeviceInfo`.
  - `PartyUiState.displayLatencyMs`.

- [ ] **Step 1: Write failing tests:**
  - `engine.clicksAreReportedAtTheirFrames`: a 120 BPM click every 24000 frames.
  - `LatencyCalibrator`: exact 180 ms taps → 180; 12 taps with 2 wild outliers → median of the rest; 5 taps → null; negative median → null.
- [ ] **Step 2: Run.** Expected: FAIL.
- [ ] **Step 3: Implement.**
  - Calibration screen: Settings → "Speaker delay: 180 ms (JBL Flip 6)". The button "Calibrate" plays 120 BPM clicks for 12 s. The user taps a big pad, and taps are timed with `MotionEvent.eventTimeNanos`.
  - Show the result with Save / Try again.
  - Fallback when uncalibrated: Oboe `calculateLatencyMillis()`.
  - The displayed position everywhere is `max(0, position − latency)`.
- [ ] **Step 4: Run** all unit tests. Expected: PASS.
- [ ] **Step 5: Commit** "latency calibration per output device".

### Task 9: Now-playing display

**Files:**
- Modify: `app/.../ui/PartyUiLogic.kt`, `PartyScreen.kt`, `PartyController.kt` (publish key/BPM/chord/waveform/transition kind), `app/src/test/.../ui/PartyUiLogicTest.kt`
- Create: `domain/src/main/kotlin/com/needledrop/domain/MusicNotation.kt` + test, `app/.../ui/Waveform.kt`

**Interfaces:**
- Produces:
  - `MusicNotation.keyLabel(tonic: Int?, minor: Boolean): String` → `"A minor / 8A"`, or `"—"` when the tonic is null or −1.
  - `MusicNotation.camelot(tonic, minor): String`
  - `MusicNotation.chordLabel(root, minor): String` → `"≈ F#m"`, or `"≈ —"` for no chord.
  - `MusicNotation.bpmLabel(bpm: Double?)` → `"124"`, or `"—"` when null or 0.
  - `PartyUiLogic.chordAt(chords: List<Chord>, sec: Double): Chord?`
  - `PartyUiLogic.nextLabel` gains `kind`: "Beatmix into Levitating in 0:32" / "Next: Levitating in 0:32".

- [ ] **Step 1: Write failing tests:**
  - All 24 Camelot codes. Use the standard wheel: C major = 8B, A minor = 8A, G major = 9B, E minor = 9A, F major = 7B, D minor = 7A. The rest follow the wheel; assert the full table.
  - Sharps spelled as sharps ("F#", not "Gb").
  - `chordAt` boundaries: exactly at a start → that chord; before the first → null.
  - The waveform composable test: progress 0.5 → the played part is drawn up to the midpoint (semantics `progress` = 0.5).
- [ ] **Step 2: Run.** Expected: FAIL.
- [ ] **Step 3: Implement.** The placeholder line becomes `Key A minor / 8A   BPM 124   Chord ≈ Am`, updated every 50 ms using the latency-corrected position. Add the waveform with progress under the title. Album art stays deferred (Plan 1 ruling).
- [ ] **Step 4: Run** all unit tests and `assembleDebug`. Expected: PASS.
- [ ] **Step 5: Commit** "now playing: key, BPM, chord, waveform, transition type".

### Task 10: Settings, checklist and release

**Files:**
- Modify: `SettingsScreen.kt` (a "Transitions: Smart (beatmix when possible) / Fades only" switch; the latency row from Task 8; two-pass progress from Task 4)
- Create: `docs/testing/plan2-beatmix-checklist.md`

- [ ] **Step 1: Write the checklist.** Owner runs it on the Fold, each item pass/fail:
  1. Two 4-on-the-floor dance tracks within a few BPM beatmix; beats stay locked through the 8 bars; no audible pitch change.
  2. A 1970s live-drummer track fades instead.
  3. A half-time/double-time pair mixes correctly.
  4. Skip during a mix is clean.
  5. Fades-only setting works.
  6. Key/BPM/chord shown, and the chord changes roughly on time after calibration.
  7. Calibration result is stable within ±30 ms across two runs.
  8. Waveform progress matches what you hear.
  9. Full analysis of the whole library finishes overnight while charging.
  10. Upgrade from v0.1.0 keeps the library.
- [ ] **Step 2: Run** all suites (core, sanitizer, domain, app, assembleDebug). Expected: all pass. Commit "docs: Plan 2 on-device checklist".
- [ ] **Step 3:** The owner tags `v0.2.0` (this session's git proxy can't push tags); CI attaches the APK.
