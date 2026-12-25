# Plan 3: Downbeats and Phrases Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A beatmix lands the incoming song's "one" on the outgoing song's "one", and lines up 8-bar phrases where they fit. The now-playing screen shows the beat in the bar.

**Architecture:** The full analysis pass adds a downbeat phase per song, using qm-dsp `DownBeat` on the tracker's own beats. The phase is stored as −1 unless confident. It travels in `BeatGrid` to the planner, which computes bar and phrase lines from it. Room v3 adds the columns and re-runs the full pass for songs that have a tempo but no phase yet. The engine is unchanged.

**Tech Stack:** As in Plan 2. Adds qm-dsp `dsp/tempotracking/DownBeat` and `maths/KLDivergence` from the pinned tag `qm-vamp-plugins-v1.8.0` (GPLv2+).

**Spec:** `docs/superpowers/specs/2026-12-21-downbeats-design.md` (with its "Builder's calls"). It builds on `docs/superpowers/plans/2026-12-17-plan2-beatmix.md`, on branch `plan3-downbeats` stacked on `plan2-beatmix`.

## Global Constraints

- Plan 1 and 2 constraints still hold:
  - GPLv3, local files only, no INTERNET permission, minSdk 29.
  - C++17 with `-Wall -Wextra -Werror` on our sources; vendored code built with `-w`.
  - No locks, allocation, I/O or logging on the audio thread.
  - The commit trailer.
- No trainwrecks: downbeat uncertainty never turns a beat-aligned beatmix into a fade or a worse mix. Not confident means Plan 2 behaviour (bar phase 0 from the first grid beat).
- 4/4 only. Other meters must come out not confident (phase −1).
- Mix lengths stay 32 beats, then 16. Phrase preference never shortens a mix, and moves the mix end earlier by at most 32 outgoing beats.
- Phrase = 32 beats (8 bars) of the song's own grid, counted from its first downbeat.
- An incoming bar is 4 of its own grid beats, also when its tempo is folded (half/double time).
- The analysis stores `downbeatPhase` (0..3, the grid beat index mod 4 of the "one", or −1) and `downbeatConfidence` (0..1, diagnostics only).

## Review Focus

1. Harmony that changes every 2 beats is ambiguous between two phases and must come out not confident. Test: `BeatGrid.twoBeatHarmonyIsNotConfident` (Task 1).
2. A song whose first beat is a pickup (the "one" is grid beat 1, 2 or 3) must get that phase, not 0. Test: `BeatGrid.pickupGivesPhase3` (Task 1).
3. A confident song mixed with a not-confident one: still a beatmix, aligned as in Plan 2, never a fade. Test: `Downbeats.oneSideUnsureKeepsPlan2Alignment` (Task 4).
4. Half/double-time pairs with confident downbeats: the incoming "one" lands on an outgoing "one". Test: `Downbeats.foldedPairAlignsDownbeats` (Task 4).
5. Upgrading a v2 library: songs with a tempo are queued for the top-up. Failed or tempo-less songs aren't re-run forever, and progress reaches n/n. Test: `LibraryRepositoryTest.downbeatTopUpRunsOnceForTempoSongs` (Task 3).

---

### Task 1: Downbeat phase in the core analysis

**Files:**
- Vendor: `core/third_party/qm-dsp/dsp/tempotracking/DownBeat.{h,cpp}` and `core/third_party/qm-dsp/maths/KLDivergence.{h,cpp}` from the pinned tag. Update `core/third_party/README.md`'s file list.
- Modify: `core/include/nd/beats.h`, `core/src/beats.cpp`, `core/tests/signals.h`, `core/tests/beats_test.cpp`

**Interfaces:**
- Produces:
  - `BeatGrid` gains `int downbeatPhase = -1;` (grid beat index mod 4 of the "one"; −1 = not confident or no grid) and `double downbeatConfidence = 0;`.
  - `constexpr double kMinDownbeatConfidence` in `beats.h`.
  - `analyzeBeats` signature unchanged.
- Test signal helper in `signals.h`: `std::vector<float> barMusic(double bpm, double firstBeat, double seconds, int rate, int beatsPerChange, int firstChangeBeat)`. It plays a click on every beat plus a sustained triad (use the existing `triad`) that changes chord every `beatsPerChange` beats, starting at beat index `firstChangeBeat`. Cycle through 4 different triads, so that changes are real spectral changes.

- [ ] **Step 1: Write the failing tests** in `beats_test.cpp`:
  - `BeatGrid.chordChangesMarkTheOne`: `barMusic(120, 0.25, 60, kRate, 4, 0)` gives `downbeatPhase == 0` and `downbeatConfidence >= nd::kMinDownbeatConfidence`.
  - `BeatGrid.pickupGivesPhase3`: `barMusic(120, 0.25, 60, kRate, 4, 3)` gives `downbeatPhase == 3`.
  - `BeatGrid.twoBeatHarmonyIsNotConfident`: `beatsPerChange = 2` gives `downbeatPhase == -1`.
  - `BeatGrid.waltzIsNotConfident`: `beatsPerChange = 3` gives `downbeatPhase == -1`.
  - `BeatGrid.plainClicksAreNotConfident`: `clickTrack(evenBeats(120, 0.25, 60), 60, kRate)` (no harmony) gives `downbeatPhase == -1`.
  - The existing noise and silence tests also assert `downbeatPhase == -1`.
- [ ] **Step 2: Run** `cmake --build build/core -j8 && ./build/core/nd_core_tests --gtest_filter='BeatGrid.*'`. Expected: FAIL (no `downbeatPhase` member).
- [ ] **Step 3: Implement in `beats.cpp`.**
  - After the grid fit, and only when the grid is kept, run `DownBeat`:
    - Construct it with the original rate, decimation factor 16 and df increment `kStep`.
    - Call `setBeatsPerBar(4)`.
    - Feed the mono audio in `kStep` blocks via `pushAudioBlock`, then call `findDownBeats` with the tracker's beats (the same indices `beats` already holds, in df-increment units after the +2 offset the fit uses).
  - **Confidence:** from `getBeatSD`, average the values for each of the 4 phases (the same grouping `DownBeat` uses). Confidence = `(best − second) / best`, or 0 when `best <= 0`.
  - **Phase:** map the first returned downbeat's time to the nearest grid beat index, `round((t − firstBeatSec) / s)`, mod 4. Store it only if confidence ≥ `kMinDownbeatConfidence`, otherwise −1.
  - **Threshold:** choose `kMinDownbeatConfidence` from the confidences the five tests produce. Print them once while developing, and write the measured values in a comment next to the constant.
- [ ] **Step 4: Run** the whole core suite and the sanitizer build:
  - `ctest --test-dir build/core`
  - `cmake --build build/core-san -j8 && ctest --test-dir build/core-san`
  - Expected: all pass.
- [ ] **Step 5: Commit** "core: downbeat phase with confidence (qm-dsp DownBeat)".

### Task 2: Carry the phase through JNI and Kotlin types

**Files:**
- Modify: `app/src/main/cpp/jni_bridge.cpp` (`nativeAnalyzeFull` layout; `timing()` reads the phase), `domain/.../engine/EngineTypes.kt` (`FullAnalysis`, `Edges`), `domain/src/test/.../engine/EngineTypesTest.kt`

**Interfaces:**
- Consumes: Task 1 `BeatGrid.downbeatPhase` and `downbeatConfidence`.
- Produces:
  - `FullAnalysis` gains `val downbeatPhase: Int` and `val downbeatConfidence: Double`. New array layout:
    `bpm, firstBeat, steadiness, downbeatPhase, downbeatConfidence, tonic, minor, keyConfidence, nChords, (start, root, minor) × n, 400 waveform values`.
    Update the KDoc layout line.
  - `Edges` gains `val downbeatPhase: Int = -1`. `toArray()` appends it as the 10th value. JNI `timing()` accepts 5, 9 or 10 values; with 10 it sets `t.grid.downbeatPhase` when `hasGrid`.

- [ ] **Step 1: Write the failing tests:**
  - `EngineTypesTest.fullAnalysisReadsDownbeat`: an array with phase 2 and confidence 0.4 round-trips.
  - The existing layout-size test is updated to the new layout.
  - `EngineTypesTest.edgesCarryDownbeat`: `toArray()` has 10 values and the last is the phase.
- [ ] **Step 2: Run** `./gradlew -q -Pnd.android=false :domain:test`. Expected: FAIL.
- [ ] **Step 3: Implement** the layouts in Kotlin and in `jni_bridge.cpp`.
- [ ] **Step 4: Run** the domain tests and `./gradlew -q :app:assembleDebug`. Expected: PASS.
- [ ] **Step 5: Commit** "carry downbeat phase through JNI".

### Task 3: Room v3 and the downbeat top-up

**Files:**
- Modify: `app/.../library/LibraryDb.kt` (entity, DAO, `version = 3`, `MIGRATION_2_3`), `LibraryRepository.kt`, `AppGraph` (register the migration), `app/schemas/.../3.json` (generated)
- Test: `LibraryMigrationTest.kt`, `LibraryRepositoryTest.kt`

**Interfaces:**
- Consumes: Task 2 `FullAnalysis.downbeatPhase` and `downbeatConfidence`.
- Produces:
  - `MusicAnalysisEntity` gains `val downbeatPhase: Int? = null` and `val downbeatConfidence: Double? = null`. NULL means not analysed yet; `from()` always fills both.
  - `MIGRATION_2_3`: `ALTER TABLE music_analysis ADD COLUMN downbeatPhase INTEGER` and `ADD COLUMN downbeatConfidence REAL`.
  - `pendingFullAnalysis(limit)` returns songs with no `music_analysis` row first. Then come songs whose row has `failed = 0 AND bpm > 0 AND downbeatPhase IS NULL`, under the same mounted/present/fast-pass conditions, ordered by id.
  - `fullAnalyzedCount()` counts rows except those with `failed = 0 AND bpm > 0 AND downbeatPhase IS NULL`.

- [ ] **Step 1: Write the failing tests:**
  - `LibraryMigrationTest.v2ToV3KeepsMusicAndQueuesTopUp`: a v2 DB with one music row (bpm 124) and one failed row. After the migration, both rows exist with `downbeatPhase == null`, and the bpm row's other fields are unchanged.
  - `LibraryRepositoryTest.downbeatTopUpRunsOnceForTempoSongs`:
    - Seed three music rows: bpm 124 with NULL phase, bpm 0 with NULL phase, and failed.
    - `pendingFullAnalysis` returns only the bpm-124 song.
    - After `analyzeFullNow` on it, the queue is empty, the progress first value equals the second, and the stored phase is non-null.
- [ ] **Step 2: Run** `./gradlew -q :app:testDebugUnitTest --tests '*Library*'`. Expected: FAIL.
- [ ] **Step 3: Implement.** Build once so the v3 schema JSON is generated, and commit it. Keep `MIGRATION_1_2` working (a 1→3 upgrade runs both).
- [ ] **Step 4: Run** the app unit tests. Expected: PASS.
- [ ] **Step 5: Commit** "library: Room v3, downbeat columns and top-up".

### Task 4: Bar- and phrase-aligned beatmix planning

**Files:**
- Modify: `core/src/transition.cpp`
- Test: `core/tests/transition_test.cpp` (new suite `Downbeats`)

**Interfaces:**
- Consumes: Task 1 `BeatGrid.downbeatPhase` (−1 = not confident).
- Produces: no API change. `planTransition(const TrackTiming&, const TrackTiming&, bool)` follows these rules:
  - **Bar lines:** each song's bar lines are `firstBeatSec + (phase + 4k) × ownGridBeat`, where `phase = max(0, downbeatPhase)` and `ownGridBeat = 60 / grid.bpm` (its own, unfolded beat).
  - **Mix end:** the last outgoing bar line at or before the outro end, as in Plan 2.
  - **Incoming entry:** its first bar line at or after the leading silence, as in Plan 2 but with the true phase and its own grid beat.
  - **Phrases** (outgoing only, when its `downbeatPhase >= 0`). Phrase lines are bar lines with `k` a multiple of 8. Move the mix end back to the latest phrase line at or before the bar-line mix end, if that is at most 32 outgoing beats earlier and still leaves room for the same mix length. Otherwise keep the bar line. A 32-beat mix that ends on a phrase line also starts on one. The incoming song enters on its first "one" (normally the start of its intro phrase), so the phrases line up.
  - Mix length (32, then 16), fallbacks, `tempoRatio` and fades are unchanged.

- [ ] **Step 1: Write the failing tests** (`Downbeats` suite; times in seconds, 120 BPM = 0.5 s beats unless stated):
  - `Downbeats.outgoingPhaseMovesMixEnd`: out first beat 0.1, phase 1. The mix end minus `(0.1 + 0.5)` is a multiple of 2.0 (a bar).
  - `Downbeats.incomingEntersOnItsOne`: in first beat 0.2, phase 2, leading silence 0. `nextStartOffsetSec == 0.2 + 2 × 0.5`.
  - `Downbeats.incomingNeverSkipsItsIntro`: in phase 0, first beat 0.2, leading silence 1.0. Entry is at 2.2, the first "one" after the silence, never a later phrase line.
  - `Downbeats.phraseNeverShortensMix`: an outgoing song whose nearest phrase line leaves no room for 32 beats keeps `mixBeats == 32` and the bar-line end.
  - `Downbeats.outgoingPhraseAtMostOnePhraseEarlier`: the mix end lies on a phrase line when one is within 32 beats before the bar-line end; otherwise it lies on the bar-line end.
  - `Downbeats.oneSideUnsureKeepsPlan2Alignment`: the outgoing song confident (phase 1), the incoming phase −1. The kind is Beatmix, and the incoming entry equals the Plan 2 result for the same input with phase 0.
  - `Downbeats.foldedPairAlignsDownbeats`: out 140 BPM, phase 0; in 70 BPM, phase 1, first beat 0.3. The entry `== 0.3 + (1 + 4k) × (60/70)` for some integer k ≥ 0.
- [ ] **Step 2: Run** `./build/core/nd_core_tests --gtest_filter='Downbeats.*:Beatmix.*:Planner*'`. Expected: the new tests fail and the old ones pass.
- [ ] **Step 3: Implement** the rules in `transition.cpp`. Replace `barAtOrAfter`'s implicit phase 0 with the song's phase and own grid beat.
- [ ] **Step 4: Run** the full core suite and the sanitizer build. Expected: all pass. The Plan 2 `EngineBeatmix.*` tests are unchanged and still green, because their grids have phase −1.
- [ ] **Step 5: Commit** "core: bar- and phrase-aligned beatmix planning".

### Task 5: Phase into the player, and the beat display

**Files:**
- Modify: `app/.../playback/PartyPlayer.kt` (Edges gets the phase), `PartyController.kt` (`NowPlayingMusic` gains `firstBeatSec`, `downbeatPhase`), `app/.../ui/PartyUiLogic.kt` (`musicInfo`)
- Test: `PartyPlayerTest.kt`, `PartyUiLogicTest.kt`

**Interfaces:**
- Consumes: Task 3 entity fields and Task 2 `Edges.downbeatPhase`.
- Produces:
  - `PartyUiLogic.beatInBar(bpm: Double?, firstBeatSec: Double, downbeatPhase: Int?, positionSec: Double): Int?` returns 1..4, or null when there's no tempo, the phase is null or below 0, or the position is before the first beat.
  - The `musicInfo` line becomes `"Key A minor / 8A   BPM 124   Beat 3/4   Chord ≈ Am"`. With no beat, the part reads `"Beat —"`.

- [ ] **Step 1: Write the failing tests:**
  - `PartyPlayerTest.downbeatReachesEngine`: a music row with phase 2 gives `edges.downbeatPhase == 2`. A NULL phase gives −1.
  - `PartyUiLogicTest.beatInBar`, with 120 BPM, first beat 0.25 and phase 1:
    - at 0.75 → 1;
    - at 1.25 → 2;
    - at 0.25 → 4;
    - at 0.1 → null;
    - phase −1 → null.
  - `PartyUiLogicTest.musicInfoShowsBeat`: the exact strings above.
- [ ] **Step 2: Run** `./gradlew -q :app:testDebugUnitTest`. Expected: FAIL.
- [ ] **Step 3: Implement.** `beatInBar` = `((floor((pos − first) / beat) − phase) mod 4 + 4) mod 4 + 1`. The position is the latency-corrected `displayPositionSec`.
- [ ] **Step 4: Run** all unit tests and `assembleDebug`. Expected: PASS.
- [ ] **Step 5: Commit** "now playing: beat in bar; downbeat phase to the engine".

### Task 6: Checklist and full verification

**Files:**
- Modify: `docs/testing/plan2-beatmix-checklist.md`. Add a "Plan 3" section:
  1. Two dance tracks with clear 8-bar intros: the incoming "one" and its intro phrase land on the outgoing bar and phrase.
  2. A track that starts with a pickup still lands its "one" correctly.
  3. "Beat 1/4…4/4" on the now-playing screen matches what you hear after calibration.
  4. A waltz or a free-time song shows "Beat —" and still mixes or fades as in Plan 2.
  5. The upgrade re-analyses only songs with a tempo, overnight, and progress reaches n/n.

- [ ] **Step 1: Write** the checklist section.
- [ ] **Step 2: Run** every suite: core, sanitizer, domain, app unit tests and `assembleDebug`. Expected: all pass.
- [ ] **Step 3: Commit** "docs: Plan 3 on-device checklist". The owner tags `v0.3.0` after merge.
