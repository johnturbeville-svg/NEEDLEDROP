# Plan 5: Party Polish Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Play guests' M4A/AAC/Opus libraries, skip short tracks and set recordings in auto-play, add named per-speaker EQ presets (with Mono), album art, a last-call timer, a daylight theme, and a DJ "Fix" sheet for BPM/downbeat/key/cue.

**Architecture:** New formats decode through the phone's MediaCodec (NDK) behind `nd::Decoder`, routed in core so routing is host-tested; Apple's ALAC decoder covers phones without one. The engine's master chain becomes mix → last-call fade → [clean recording tap + its own limiter] and → speaker EQ → mono → volume → limiter. Song fixes are a new Room table merged over analysis at read time, so every consumer (Party planner, DJ session, library) sees them.

**Tech Stack:** C++17 core (GoogleTest, ASan/UBSan), NDK `mediandk`, Kotlin (domain JUnit5; app Robolectric + compose ui-test), Room + KSP, Jetpack Compose Material 3.

**Spec:** `docs/superpowers/specs/2026-12-24-plan5-party-polish-design.md`

## Global Constraints

- GPLv3 app: bundled code must be GPLv3-compatible (Apple ALAC is Apache-2.0: OK). No proprietary SDKs, no network use.
- minSdk 29, targetSdk 36; engine at 48 kHz.
- Audio thread: never allocates, locks, seeks, or decodes. Continuous controls are atomics; discrete commands go through the SPSC `Command` queue from the `needledrop-player` thread.
- `nd::Decoder` always outputs interleaved float stereo; `read` returns frames, 0 at end, -1 on I/O error.
- Room DB goes 3 → 4 with a real migration that keeps all rows; commit the generated `app/schemas/.../4.json`.
- Tests: core GoogleTest (normal + `build/core-san`), domain JUnit5, app Robolectric/JUnit4 + compose ui-test. No mocking libraries.
- EQ: bands 60 Hz low shelf, 230 / 910 / 3600 Hz peaking, 14000 Hz high shelf; ±12 dB in 0.5 dB steps; pre-gain = −max(0, largest gain).
- Short songs: setting values Off(0)/30/45/60/90 s, default 45. Unknown duration (0) counts as long.
- Last call: play out if ≤ 120 s left, else 30 s fade; paused at the end time → end now.
- Every commit message ends with:
  ```
  Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>
  Claude-Session: https://claude.ai/code/session_01MC6wVtnhowZCCrVen3KsQk
  ```

**Commands** (used by every task):
- Core: `cmake --build build/core -j8 && ctest --test-dir build/core -j8 --output-on-failure` (configure first if missing: `cmake -S core -B build/core`). Sanitizers: same with `build/core-san` (`-DND_SANITIZE=ON`).
- Domain: `./gradlew -q -Pnd.android=false :domain:test`
- App: `./gradlew -q :app:testDebugUnitTest :app:lintDebug :app:assembleDebug`

## Review Focus

1. Uppercase or odd extensions (`.M4A`, `.Opus`) and Opus saved as `.ogg` must route to the platform decoder — tests in Task 1.
2. Every EQ band at +12 dB on a Party Boost-loud signal must never exceed the limiter ceiling, and switching presets must not click — tests in Task 4.
3. Deleting the preset the current speaker uses, or a speaker with no product name, must fall back to Flat and re-apply to the engine — tests in Task 5.
4. Last call set to a clock time earlier than now (means tomorrow), set while paused, or cancelled mid-fade (volume comes back) — tests in Tasks 4 and 7.
5. A re-analysis or rescan of a fixed song must keep the DJ's fixes — test in Task 9.

---

### Task 1: Platform decoder routing and MediaCodec decoder

**Files:**
- Modify: `core/include/nd/decoder.h`, `core/src/decoder.cpp`
- Create: `app/src/main/cpp/media_decoder.h`, `app/src/main/cpp/media_decoder.cpp`
- Modify: `app/src/main/cpp/jni_bridge.cpp`, `app/src/main/cpp/CMakeLists.txt` (add `media_decoder.cpp`; link `mediandk`)
- Modify: `app/src/main/kotlin/com/needledrop/library/LibraryRepository.kt` (`SUPPORTED`)
- Test: `core/tests/decoder_test.cpp`, `app/src/test/kotlin/com/needledrop/library/LibraryRepositoryTest.kt`

**Interfaces:**
- Produces (core):
  ```cpp
  using PlatformOpener = std::function<std::unique_ptr<Decoder>(int fd)>;
  // m4a / aac / opus (any case) -> platform(fd); mp3/flac/ogg/wav -> built-in; an .ogg/.oga the built-in
  // Vorbis decoder can't open (Opus in Ogg) -> platform(fd). Null platform -> those cases return nullptr.
  std::unique_ptr<Decoder> openDecoderFd(int fd, std::string_view extension, const PlatformOpener& platform);
  ```
  The existing two-argument `openDecoderFd` stays (no platform).
- Produces (app native): `std::unique_ptr<nd::Decoder> openMediaDecoder(int fd);` — dups the fd (caller keeps its own), `AMediaExtractor_setDataSourceFd` + `AMediaCodec`, first `audio/*` track. Used as the `PlatformOpener` in `jni_bridge.cpp`.
- `LibraryRepository.SUPPORTED = setOf("mp3", "flac", "ogg", "wav", "m4a", "aac", "opus")`

- [ ] **Step 1: Write the failing core tests** in `decoder_test.cpp`. A fake opener records the fd it got and returns a short sine `Decoder` (reuse `tests/signals.h` helpers if one fits).
  - `PlatformOpenerHandlesM4aAacOpusAnyCase`: for `"m4a"`, `".M4A"`, `"aac"`, `"Opus"` the opener is called once and the returned decoder is the fake's.
  - `OggTheBuiltInCannotOpenFallsBackToPlatform`: fd of `fixtures/sine440.wav` with extension `"ogg"` → opener called, result non-null.
  - `VorbisOggStaysBuiltIn`: `fixtures/sine440.ogg` with `"ogg"` → opener never called, result decodes 440 Hz like today.
  - `Mp3StaysBuiltIn`: `sine440.mp3` with `"mp3"` → opener never called.
  - `NullPlatformMeansNoDecoderForM4a`: `"m4a"` with an empty `PlatformOpener` → `nullptr`.
- [ ] **Step 2: Run** core tests. Expected: FAIL (no three-argument `openDecoderFd`).
- [ ] **Step 3: Implement** the overload in `decoder.cpp`: extend `formatFor` with a `Platform` result for m4a/aac/opus; on `Format::Ogg` open failure, call `platform` when set.
- [ ] **Step 4: Run** core tests. Expected: PASS.
- [ ] **Step 5: Implement `openMediaDecoder`** (device-only code; no host test). Requirements:
  - interleaved float stereo at the file's sample rate; mono duplicated; > 2 channels downmixed (L = mean of left-side channels is the builder's choice; keep it simple: average all into mono for > 2 channels, then duplicate);
  - read PCM as float when the output format's `pcm-encoding` is float (4), else convert int16;
  - `seekToFrame` sample-accurate: `AMediaExtractor_seekTo(us, AMEDIAEXTRACTOR_SEEK_PREVIOUS_SYNC)`, `AMediaCodec_flush`, decode and discard until the target frame;
  - `totalFrames` from `AMEDIAFORMAT_KEY_DURATION` × rate, -1 if absent; I/O or codec error → `read` returns -1;
  - returns nullptr if no audio track or no decoder for its MIME (Task 2 adds the ALAC case).
- [ ] **Step 6: Route every decoder open in `jni_bridge.cpp`** (`openOwned` and any other `nd::openDecoderFd` call: playback, `analyzeFast`, `analyzeFull`, zoom waveform) through the three-argument overload with `openMediaDecoder`.
- [ ] **Step 7: Write the failing app test** `LibraryRepositoryTest.scanPicksUpM4aAacAndOpus`: a fake tree with `a.m4a`, `b.AAC`, `c.opus`, `d.mp4`, `e.mp3` → the three new files and `e.mp3` become tracks, `d.mp4` does not. Run app tests. Expected: FAIL.
- [ ] **Step 8: Update `SUPPORTED`.** Run app tests. Expected: PASS (and `assembleDebug` builds the native code with `mediandk`).
- [ ] **Step 9: Commit**
  ```bash
  git add core/include/nd/decoder.h core/src/decoder.cpp core/tests/decoder_test.cpp app/src/main/cpp app/src/main/kotlin/com/needledrop/library/LibraryRepository.kt app/src/test/kotlin/com/needledrop/library/LibraryRepositoryTest.kt
  git commit -m "Play M4A, AAC and Opus through the phone's decoders"
  ```

### Task 2: ALAC fallback

**Files:**
- Create: `core/third_party/alac/` (vendored from https://github.com/macosforge/alac `codec/`: decoder and encoder sources + `LICENSE`), `core/include/nd/alac.h`, `core/src/alac.cpp`
- Modify: `core/CMakeLists.txt` (decoder sources into `nd_third_party`; encoder sources into the test target only), `core/third_party/README.md`, `app/src/main/cpp/media_decoder.cpp`
- Test: `core/tests/alac_test.cpp`

**Interfaces:**
- Produces:
  ```cpp
  class AlacPacketDecoder {
   public:
    // cookie = ALAC magic cookie (ALACSpecificConfig, with or without 'frma'/'alac' atom headers). Null if invalid.
    static std::unique_ptr<AlacPacketDecoder> create(const uint8_t* cookie, size_t len);
    int sampleRate() const; int channels() const; int framesPerPacket() const;
    // One packet -> interleaved float stereo (mono duplicated). Returns frames, or -1 on a corrupt packet.
    int decode(const uint8_t* packet, size_t len, float* outStereo, int maxFrames);
  };
  ```
- Consumes: `openMediaDecoder` from Task 1.

- [ ] **Step 1: Vendor** the ALAC sources and licence; add them to the build; record source URL and commit hash in `third_party/README.md`.
- [ ] **Step 2: Write the failing tests** in `alac_test.cpp` using the vendored `ALACEncoder` (16-bit, 44100 Hz):
  - `RoundTripsAStereoSineLosslessly`: encode 3 packets of a stereo 440 Hz sine; `create(cookie)` reports 44100 / 2 / 4096; decoded samples equal the input × (1/32768) within 1e-6.
  - `MonoIsDuplicated`: mono sine → left == right == input.
  - `CorruptPacketReturnsMinusOne`: a packet of 16 random bytes → -1, no crash (also under ASan).
  - `BadCookieReturnsNull`: 3-byte cookie → nullptr.
- [ ] **Step 3: Run** core tests. Expected: FAIL (no `nd/alac.h`).
- [ ] **Step 4: Implement** `AlacPacketDecoder` over Apple's `ALACDecoder` (Init with the cookie, Decode into a preallocated int buffer, convert to float stereo; supports 16/20/24-bit).
- [ ] **Step 5: Run** core and sanitizer tests. Expected: PASS.
- [ ] **Step 6: Use it in `openMediaDecoder`:** when the track MIME is `audio/alac` and `AMediaCodec_createDecoderByType` fails, read packets with `AMediaExtractor_readSampleData` and decode with `AlacPacketDecoder` (cookie from `csd-0`). Seeking: seek the extractor, then discard decoded frames up to the target. Run app build. Expected: `assembleDebug` succeeds.
- [ ] **Step 7: Commit**
  ```bash
  git add core/third_party/alac core/third_party/README.md core/CMakeLists.txt core/include/nd/alac.h core/src/alac.cpp core/tests/alac_test.cpp app/src/main/cpp/media_decoder.cpp
  git commit -m "Bundle Apple's ALAC decoder for phones without one"
  ```

### Task 3: Skip short tracks and set recordings in auto-play

**Files:**
- Create: `domain/src/main/kotlin/com/needledrop/domain/AutoPick.kt`
- Modify: `domain/.../Track.kt` (add `val isRecording: Boolean = false`), `domain/.../QueueBuilder.kt`, `domain/.../Similar.kt`, `domain/.../PartyQueue.kt`
- Modify: `app/.../playback/PartyPlayer.kt` (`SettingsStore.minSongSec`), `app/.../playback/Adapters.kt` (`PrefsSettingsStore.minSongSec`), `app/.../library/LibraryRepository.kt` (`tracks()` sets `isRecording`), `app/.../playback/PartyController.kt` (queue gets the setting), `app/.../ui/SettingsScreen.kt` + `MainActivity.kt` (chips)
- Test: `domain/src/test/.../AutoPickTest.kt`, `QueueBuilderTest.kt`, `SimilarTest.kt`, `PartyQueueTest.kt`; `app/src/test/.../ui/SettingsScreenTest.kt`; `PartyPlayerTest.kt` (`FakeSettings`)

**Interfaces:**
- Produces:
  ```kotlin
  object AutoPick {
      val MIN_SONG_CHOICES = listOf(0, 30, 45, 60, 90)   // seconds, 0 = off
      const val DEFAULT_MIN_SONG_SEC = 45
      /** May an automatic order, "keep going" or DJ auto-load choose this song? */
      fun eligible(t: Track, minSongMs: Long): Boolean
      /** relPath of a file SetRecorder made: a "Needledrop/Recordings/" path segment pair, or a name like "Needledrop 2026-12-24 21.30.m4a". */
      fun isRecording(relPath: String): Boolean
  }
  QueueBuilder.build(order, library, playlists, random, minSongMs: Long = 0)
  Similar.pick(last, library, played, random, minSongMs: Long = 0)
  PartyQueue(libraryProvider, playlists, random, minSongMs: () -> Long = { 0 })
  interface SettingsStore { ...; var minSongSec: Int }   // PrefsSettingsStore default 45
  ```

- [ ] **Step 1: Write the failing domain tests.**
  - `AutoPickTest`: 44 s not eligible at 45 000 ms; 45 s eligible; durationMs 0 eligible; minSongMs 0 makes 5 s eligible; `isRecording=true` never eligible (even 3 h long).
  - `AutoPickTest.isRecording`: true for `"Needledrop/Recordings/Needledrop 2026-12-24 21.30.m4a"`, `"Music/Needledrop/Recordings/x.m4a"`, `"Needledrop 2026-12-24 21.30.m4a"`; false for `"Needledrop/song.m4a"`, `"Recordings/x.mp3"`.
  - `QueueBuilderTest.automaticOrdersSkipShortSongsAndRecordings`: library/shuffle/newest/year/artist orders omit a 20 s song and a recording at minSongMs 45 000.
  - `QueueBuilderTest.playlistKeepsShortSongs`: `ShufflePlaylist` containing the 20 s song keeps it.
  - `SimilarTest.keepGoingSkipsShortSongs`: `pick` never returns the 20 s song or a recording.
  - `PartyQueueTest.handPickedShortSongStillPlays`: `playNext(short)` → `peekNext() == short`.
- [ ] **Step 2: Run** domain tests. Expected: FAIL (no `AutoPick`).
- [ ] **Step 3: Implement** `AutoPick`; filter in `QueueBuilder.build` (every order except `ShufflePlaylist`), `Similar.pick`, and pass `minSongMs()` from `PartyQueue` to both.
- [ ] **Step 4: Run** domain tests. Expected: PASS.
- [ ] **Step 5: Wire the app:** `SettingsStore.minSongSec` (+ `FakeSettings` with 0 so existing tests are unchanged), `PrefsSettingsStore` key `"minSongSec"` default 45 and clamped to `MIN_SONG_CHOICES`; `LibraryRepository.tracks()` sets `isRecording = AutoPick.isRecording(relPath)`; `PartyController` builds `PartyQueue(..., minSongMs = { settings.minSongSec * 1000L })`.
- [ ] **Step 6: Write the failing UI test** `SettingsScreenTest.shortSongChipsSelectValue`: chips "Off", "30 s", "45 s", "60 s", "90 s" under "Skip songs shorter than"; "45 s" shown selected for 45; tapping "60 s" calls `onMinSongSec(60)`. Run app tests. Expected: FAIL.
- [ ] **Step 7: Add the chips** to `SettingsScreen` (`minSongSec: Int`, `onMinSongSec: (Int) -> Unit`) and wire them in `MainActivity`. Run app tests. Expected: PASS.
- [ ] **Step 8: Commit**
  ```bash
  git add domain app/src/main/kotlin app/src/test/kotlin
  git commit -m "Skip short songs and set recordings in automatic play"
  ```

### Task 4: Engine master chain — speaker EQ, mono, last-call fade, clean recording

**Files:**
- Create: `core/include/nd/speaker_eq.h`, `core/src/speaker_eq.cpp`
- Modify: `core/include/nd/engine.h`, `core/src/engine.cpp`, `app/src/main/cpp/jni_bridge.cpp`, `app/.../engine/NativeEngine.kt`, `domain/.../engine/EngineTypes.kt` (`EngineApi`)
- Test: `core/tests/speaker_eq_test.cpp`, `core/tests/engine_test.cpp`, `core/tests/realtime_alloc_test.cpp`; update `FakeEngine` in `app/src/test/.../PartyPlayerTest.kt`

**Interfaces:**
- Produces (core):
  ```cpp
  constexpr int kEqBands = 5;
  constexpr float kEqBandHz[kEqBands] = {60, 230, 910, 3600, 14000};
  constexpr float kEqMaxDb = 12.0f;
  class SpeakerEq {   // audio-thread object; no allocation after construction
   public:
    explicit SpeakerEq(int sampleRate);
    void setTarget(const float gainsDb[kEqBands], bool mono);  // clamped to ±12; changes ramp in ~50 ms
    void process(float* stereo, int frames);                    // pre-gain = -max(0, max gain); bypass when flat
  };
  // Engine (lock-free, safe from the UI thread):
  void setSpeakerEq(const float gainsDb[kEqBands], bool mono);
  void lastCallFade(double seconds);   // ramps the whole output (and the recording) to silence over seconds, then holds 0
  void cancelLastCallFade();           // ramps back to unity within 1 s
  ```
  `renderBlock` order: mix → last-call gain → copy to the recording path (own `Limiter recordLimiter`, then ring) → `SpeakerEq` → `masterGain` → output `limiter`.
- Produces (Kotlin `EngineApi`): `fun setSpeakerEq(gainsDb: FloatArray, mono: Boolean)`, `fun lastCallFade(seconds: Double)`, `fun cancelLastCallFade()`.

- [ ] **Step 1: Write the failing `speaker_eq_test.cpp`** (48 kHz, steady sines, measure RMS after the ramp settles):
  - `FlatIsTransparent`: all 0 dB, mono off → output equals input exactly.
  - `EachBandHitsItsGain`: each band alone at +6 dB gives 0 dB (+6 − 6 dB pre-gain) and alone at −6 dB gives −6 dB (no pre-gain for cuts), measured at the peaking bands' centres (±0.5 dB) and for the shelves at 25 Hz / 20 kHz (±1 dB).
  - `MonoSumsChannels`: L = sine, R = 0 → both channels = 0.5 × sine.
  - `PresetSwitchDoesNotClick`: steady 1 kHz at −6 dBFS, switch from flat to all +12 then to all −12; max |Δ sample| between consecutive samples stays ≤ 1.5 × the steady-state max of the sine's own step.
- [ ] **Step 2: Write the failing engine tests** in `engine_test.cpp` (unthreaded engine):
  - `RecordingIsPreEqAndPreVolume`: record a song with flat EQ and gain 1, then again with all +12 dB and `setMasterGain(0.2)`; the two recordings match within 1e-4.
  - `RecordingNeverClips`: a song at +6 dBFS peak → recorded samples stay ≤ the limiter ceiling (`kCeilingDbtp`).
  - `AllBandsMaxedNeverExceedsCeiling`: all +12 dB on a full-scale signal → output ≤ ceiling.
  - `LastCallFadeReachesSilence`: `lastCallFade(30)`; RMS at 15 s is between 10% and 60% of the start; from 30 s on, output is exactly 0; the recording is also silent after 30 s.
  - `CancelLastCallRestoresLevel`: fade 10 s in, cancel; within 1 s the level is back to the start ±0.5 dB.
  - `realtime_alloc_test`: rendering with EQ active, mono on and a fade running allocates nothing.
- [ ] **Step 3: Run** core tests. Expected: FAIL (no `nd/speaker_eq.h`).
- [ ] **Step 4: Implement** `SpeakerEq` (RBJ biquads: low shelf, 3 peaking Q ≈ 0.9, high shelf; coefficient interpolation or gain ramp over ~50 ms; mono with a short crossfade) and the engine changes (atomics for the five gains + mono + fade target/generation; `recordLimiter` + a preallocated record buffer).
- [ ] **Step 5: Run** core and sanitizer tests. Expected: PASS.
- [ ] **Step 6: Expose to Kotlin:** JNI `nativeSetSpeakerEq(h, FloatArray, Boolean)`, `nativeLastCallFade(h, Double)`, `nativeCancelLastCallFade(h)`; `EngineApi` methods; `NativeEngine` overrides; `FakeEngine` records the calls (`eq`, `fadeSec`, `fadeCancelled`). Run app tests. Expected: PASS.
- [ ] **Step 7: Commit**
  ```bash
  git add core app/src/main/cpp app/src/main/kotlin/com/needledrop/engine domain/src/main/kotlin/com/needledrop/domain/engine app/src/test/kotlin/com/needledrop/playback/PartyPlayerTest.kt
  git commit -m "Engine: speaker EQ, mono, last-call fade and a clean recording tap"
  ```

### Task 5: Named EQ presets per speaker

**Files:**
- Create: `domain/src/main/kotlin/com/needledrop/domain/SpeakerEqLibrary.kt`, `app/.../playback/SpeakerEqStore.kt`, `app/.../ui/EqSheet.kt`
- Modify: `app/.../playback/PartyController.kt`, `app/.../ui/PartyViewModel.kt`, `PartyScreen.kt`, `DjScreen.kt`, `SettingsScreen.kt`, `MainActivity.kt`
- Test: `domain/src/test/.../SpeakerEqLibraryTest.kt`, `app/src/test/.../playback/SpeakerEqStoreTest.kt`, `app/src/test/.../ui/EqSheetTest.kt`

**Interfaces:**
- Produces (domain, immutable):
  ```kotlin
  data class EqPreset(val id: String, val name: String, val gainsDb: List<Float>, val mono: Boolean)
  data class SpeakerEqLibrary(val presets: List<EqPreset>, val bySpeaker: Map<String, String>) {
      companion object { val FLAT: EqPreset /* id "flat", "Flat", five 0f, mono false */; val EMPTY: SpeakerEqLibrary /* [FLAT], {} */ }
      fun presetFor(speakerKey: String?): EqPreset            // remembered preset, else FLAT
      fun select(speakerKey: String?, presetId: String): SpeakerEqLibrary   // null key: no change to bySpeaker
      fun create(copyOf: String, id: String): SpeakerEqLibrary // name "Preset N" (lowest unused N >= 1)
      fun rename(id: String, name: String): SpeakerEqLibrary?  // null if FLAT, blank, >24 chars after trim, or a case-insensitive duplicate
      fun delete(id: String): SpeakerEqLibrary                 // FLAT undeletable; speakers using it go back to FLAT
      fun setGain(id: String, band: Int, db: Float): SpeakerEqLibrary  // clamped ±12, snapped to 0.5; FLAT unchanged
      fun setMono(id: String, on: Boolean): SpeakerEqLibrary   // FLAT unchanged
  }
  ```
- Produces (app): `class SpeakerEqStore(context)` with `fun load(): SpeakerEqLibrary` / `fun save(l: SpeakerEqLibrary)` (SharedPreferences `"speaker_eq"`, one JSON string via `org.json`).
- Produces (UI): `data class EqUiState(val presets: List<EqPreset>, val selectedId: String)`;
  ```kotlin
  interface EqControls { fun eqSelect(id: String); fun eqGain(band: Int, db: Float); fun eqMono(on: Boolean); fun eqNew()
                         fun eqRename(id: String, name: String): Boolean; fun eqDelete(id: String) }
  @Composable fun EqChip(name: String, onClick: () -> Unit)
  @Composable fun EqSheet(s: EqUiState, controls: EqControls, manage: Boolean)  // manage = Settings: adds rename/delete
  ```
  `PartyController` implements `EqControls`, exposes `eq: StateFlow<EqUiState>` and `PartyUiState.eqName: String`.
- Consumes: `EngineApi.setSpeakerEq` (Task 4); `PartyController.deviceKey()`.

- [ ] **Step 1: Write the failing `SpeakerEqLibraryTest`:** unknown speaker → FLAT; `select("bt:JBL", id)` then `presetFor("bt:JBL")` → that preset; `select(null, id)` leaves `bySpeaker` unchanged; `create` names "Preset 1" then "Preset 2" (and reuses "Preset 1" after it is renamed); `rename` rejects FLAT, `"  "`, 25 chars, and `"beach"` when "Beach" exists, accepts `"  Beach  "` as "Beach"; `delete` of a preset two speakers use sends both to FLAT; `setGain(id, 0, 12.3f)` → 12.0, `setGain(id, 1, 3.26f)` → 3.5 (nearest 0.5), on FLAT → no change; `setMono` on FLAT → no change.
- [ ] **Step 2: Run** domain tests. Expected: FAIL. **Step 3: Implement.** **Step 4: Run.** Expected: PASS.
- [ ] **Step 5: Write the failing `SpeakerEqStoreTest`** (Robolectric): save a library with two presets and a speaker map, `load()` in a new store instance returns an equal value; empty prefs → `SpeakerEqLibrary.EMPTY`; corrupt JSON → `EMPTY` (no crash). Run. Expected: FAIL. Implement. Run. Expected: PASS.
- [ ] **Step 6: Controller binding.** When `refreshLatency()` sees a different `deviceKey()`, apply `presetFor(key)` with `engine.setSpeakerEq`; every `EqControls` change saves the store and re-applies the selected preset to the engine. While the output is off, `eqSelect` uses the last known key (null if none: applies for this session only). Deleting the selected preset re-applies FLAT.
- [ ] **Step 7: Write the failing `EqSheetTest`:** five sliders labelled "60 Hz", "230 Hz", "910 Hz", "3.6 kHz", "14 kHz"; with Flat selected, sliders and the Mono switch are disabled and "New preset" is shown; tapping a preset row calls `eqSelect(id)`; "Rename"/"Delete" exist only when `manage = true`; Flat shows neither. Run. Expected: FAIL.
- [ ] **Step 8: Implement** `EqChip` ("EQ: <name>") on `PartyScreen` and `DjScreen` opening `EqSheet(manage = false)` in a bottom sheet; "Speaker EQ" row in `SettingsScreen` opening `EqSheet(manage = true)`. Run app tests. Expected: PASS.
- [ ] **Step 9: Commit**
  ```bash
  git add domain app/src/main/kotlin app/src/test/kotlin
  git commit -m "Named speaker EQ presets that follow each speaker"
  ```

### Task 6: Album art

**Files:**
- Create: `app/.../library/ArtLoader.kt`
- Modify: `app/.../library/LibraryRepository.kt` (art location), `app/.../ui/PartyScreen.kt`, `app/.../ui/DjScreen.kt`, `app/.../ui/PartyViewModel.kt`
- Test: `app/src/test/.../library/ArtLoaderTest.kt`

**Interfaces:**
- Produces:
  ```kotlin
  class ArtLoader(context: Context, repo: LibraryRepository) {
      suspend fun load(track: Track): ImageBitmap?    // IO dispatcher; embedded picture, else folder image; cached
      companion object {
          const val MAX_PX = 512
          const val CACHE_ENTRIES = 6
          /** Prefers cover > folder > front; .jpg/.jpeg/.png; any letter case; null if none. */
          fun folderImage(names: List<String>): String?
          /** Largest power-of-two inSampleSize keeping the long side >= MAX_PX (1 when already small). */
          fun sampleSize(width: Int, height: Int): Int
      }
  }
  suspend fun LibraryRepository.artLocation(trackId: Long): Pair<String, String>?   // (source treeUri, relPath)
  ```
- [ ] **Step 1: Write the failing `ArtLoaderTest`:** `folderImage(listOf("Folder.JPG", "cover.png"))` → `"cover.png"`; `listOf("front.jpeg", "FOLDER.jpg")` → `"FOLDER.jpg"`; `listOf("back.jpg", "cover.gif")` → null; `sampleSize(3000, 3000)` → 4 (750 px ≥ 512); `sampleSize(1100, 600)` → 2; `sampleSize(400, 400)` → 1.
- [ ] **Step 2: Run.** Expected: FAIL. **Step 3: Implement** the companion functions and `load`: `MediaMetadataRetriever.setDataSource(fd)` + `embeddedPicture`; else list the song's folder through the source tree (`DocumentFile.fromTreeUri` + relPath parent segments) and decode `folderImage(...)`; decode with `sampleSize`; `LruCache` of `CACHE_ENTRIES` keyed by track id. **Step 4: Run.** Expected: PASS.
- [ ] **Step 5: Show it:** Party screen: a square cover above the title for `s.current` (placeholder icon of the same size when null, so layout never jumps). DJ deck: a 48 dp cover left of the title. Load via `LaunchedEffect(track.id)` from an `ArtLoader` held by `PartyViewModel`. Run app tests (existing screen tests must stay green). Expected: PASS.
- [ ] **Step 6: Commit**
  ```bash
  git add app/src/main/kotlin app/src/test/kotlin
  git commit -m "Album art on the Party screen and DJ decks"
  ```

### Task 7: Last-call timer

**Files:**
- Create: `domain/src/main/kotlin/com/needledrop/domain/LastCall.kt`, `app/.../ui/LastCallSheet.kt`
- Modify: `app/.../playback/PartyPlayer.kt`, `app/.../playback/DjSession.kt`, `app/.../playback/PartyController.kt`, `PartyScreen.kt`, `DjScreen.kt`, `MainActivity.kt`
- Test: `domain/src/test/.../LastCallTest.kt`, `app/src/test/.../playback/PartyPlayerTest.kt`, `DjSessionTest.kt`, `app/src/test/.../ui/LastCallSheetTest.kt`

**Interfaces:**
- Produces (domain):
  ```kotlin
  object LastCall {
      const val PLAY_OUT_MAX_SEC = 120.0
      const val FADE_SEC = 30.0
      val LENGTH_CHOICES_MIN = listOf(30, 60, 120, 180)
      /** Next occurrence of hour:minute after now (earlier than or equal to now -> tomorrow). */
      fun endAt(now: ZonedDateTime, hour: Int, minute: Int): ZonedDateTime
  }
  class LastCallTimer {
      enum class Phase { OFF, ARMED, PLAYING_OUT, FADING }
      enum class Action { NONE, PLAY_OUT, FADE, END }
      val phase: Phase; val endAtMs: Long?
      fun set(endAtMs: Long)   // -> ARMED
      fun cancel()             // -> OFF
      /** remainingSec: time left in the current (Party) or live (DJ) song; null = nothing playing. */
      fun tick(nowMs: Long, paused: Boolean, remainingSec: Double?): Action
  }
  ```
  `tick` rules: before the end time → NONE. At/after it from ARMED: paused or null remaining → END; remaining ≤ 120 → PLAY_OUT (phase PLAYING_OUT); else FADE (phase FADING, fade start = now). PLAYING_OUT: remaining null or ≤ 0 → END. FADING: now ≥ fade start + 30 s → END. Each of PLAY_OUT/FADE/END is returned once; END returns the timer to OFF.
- Produces (playback):
  - `PartyPlayer.lastCall: Boolean` — while true, no next song is preloaded (`clearNext` once when set) and `QueueEmpty` stops instead of advancing; `fun remainingSec(): Double?` (current song's `endOfAudioSec` − `engine.positionSec()`); `fun stop()` (pause engine, state STOPPED).
  - `DjSession.lastCall(fadeOthers: Boolean)` — locks play/load (`loadFromLibrary` and controller `djPlay(on = true)` refused), stops auto-load and the safety net, releases loops (`djSetLoop(d, 0)`), and if `fadeOthers` ramps the non-live deck's fader to 0 over 30 s from `pump`; `cancelLastCall()` undoes the lock; `liveRemainingSec(): Double?`; `abandon()` — ends DJ Mode for last call without resuming the party (`onExit` not called). `DjUiState.lastCall: Boolean`.
  - `PartyController`: `setLastCall(endAtMs: Long)`, `cancelLastCall()`, `PartyUiState.lastCallAtMs: Long?`. Each loop tick calls `timer.tick(...)` with Party or DJ inputs; PLAY_OUT → `player.lastCall = true` / `dj.lastCall(fadeOthers = true)`; FADE → the same + `engine.lastCallFade(30.0)`; END → `dj.abandon()` if active, `player.stop()`, `partyOver()` (recording stops, Do Not Disturb off, focus released). Cancel → `engine.cancelLastCallFade()`, `player.lastCall = false` (preloads again), `dj.cancelLastCall()`.
- Consumes: `EngineApi.lastCallFade` / `cancelLastCallFade` (Task 4).

- [ ] **Step 1: Write the failing `LastCallTest`:** `endAt(21:00, 2, 0)` → next day 02:00; `endAt(01:00, 2, 0)` → same day 02:00; `endAt(02:00, 2, 0)` → next day; timer: NONE before end; at end with remaining 90 → PLAY_OUT then NONE until remaining ≤ 0 → END; remaining 200 → FADE then END exactly 30 s later; paused → END at once; null remaining → END; `cancel()` during FADING → phase OFF, later ticks NONE; PLAY_OUT never returned twice.
- [ ] **Step 2: Run** domain tests. Expected: FAIL. **Step 3: Implement.** **Step 4: Run.** Expected: PASS.
- [ ] **Step 5: Write the failing playback tests:**
  - `PartyPlayerTest.lastCallStopsPreloadingAndEndsOnQueueEmpty`: preloaded next exists; `lastCall = true` → `engine.clearNext` called; `NeedNext` → nothing loaded; `QueueEmpty` → state STOPPED, no new `playNow`.
  - `PartyPlayerTest.cancelLastCallPreloadsAgain`: after `lastCall = false`, the next `NeedNext` preloads.
  - `PartyPlayerTest.remainingSecUsesEndOfAudio`: song endOfAudio 200, engine position 150 → 50.0.
  - `DjSessionTest.lastCallLocksAndReleasesLoops`: two decks loaded, deck A looping; `lastCall(true)` → `djSetLoop(0, 0)`, `loadFromLibrary` returns false, no auto-load on `DeckDone`, safety net never fires; pumping 30 s of fake time ramps the non-live deck's fader to 0; `cancelLastCall()` → `loadFromLibrary` works again.
  - `DjSessionTest.abandonDoesNotResumeParty`: `abandon()` → `active == false`, `onExit` not invoked.
- [ ] **Step 6: Run** app tests. Expected: FAIL. **Step 7: Implement** the playback changes and controller wiring. **Step 8: Run.** Expected: PASS.
- [ ] **Step 9: Write the failing `LastCallSheetTest`:** sheet offers "30 min", "1 h", "2 h", "3 h" and "Pick a time"; tapping "1 h" calls `onSet(now + 3 600 000)` with an injected clock; when armed, the chip reads "Last call 1:00:00" from `lastCallAtMs` and the sheet shows "Cancel last call" which calls `onCancel()`. Run. Expected: FAIL.
- [ ] **Step 10: Implement** `LastCallChip` + `LastCallSheet` (Material 3 `TimePicker` for "Pick a time", using `LastCall.endAt`), on the Party screen and the DJ screen; DJ play/load buttons disabled and labelled "Last call" while `DjUiState.lastCall`. Run app tests. Expected: PASS.
- [ ] **Step 11: Commit**
  ```bash
  git add domain app/src/main/kotlin app/src/test/kotlin
  git commit -m "Last-call timer: play out or fade, then end the party"
  ```

### Task 8: Daylight theme

**Files:**
- Create: `app/.../ui/Theme.kt`
- Modify: `app/.../playback/Adapters.kt` (`PrefsSettingsStore.daylight`), `PartyViewModel.kt`, `MainActivity.kt`, `PartyScreen.kt`, `DjScreen.kt`, `Waveform.kt`
- Test: `app/src/test/.../ui/ThemeTest.kt`

**Interfaces:**
- Produces:
  ```kotlin
  val LocalDaylight = staticCompositionLocalOf { false }
  const val DAYLIGHT_TEXT_SCALE = 1.2f
  @Composable fun NdTheme(daylight: Boolean, content: @Composable () -> Unit)  // dark = today's darkColorScheme()
  fun contrastRatio(a: Color, b: Color): Double   // WCAG relative-luminance ratio
  @Composable fun SunButton(daylight: Boolean, onToggle: () -> Unit)   // content description "Daylight mode"
  ```
  `PartyViewModel.daylight: StateFlow<Boolean>`, `fun toggleDaylight()` (persists `PrefsSettingsStore.daylight`, key `"daylight"`, default false).
- [ ] **Step 1: Write the failing `ThemeTest`** (compose, Robolectric): inside `NdTheme(daylight = true)`, `contrastRatio(onBackground, background) >= 7.0`, same for `onSurface/surface` and `primary/background`; `typography.bodyLarge.fontSize` = the default's × 1.2; `LocalDaylight.current == true`; `NdTheme(false)` uses the dark scheme; clicking `SunButton` calls `onToggle`.
- [ ] **Step 2: Run.** Expected: FAIL. **Step 3: Implement** `Theme.kt`; `MainActivity` wraps `App` in `NdTheme(vm.daylight)`; `SunButton` in the Party and DJ top rows; `Waveform` and DJ bar ticks use ~1.5× stroke width and deck A/B colours chosen for white (each ≥ 4.5:1 against white) when `LocalDaylight` is true. **Step 4: Run** app tests (existing screen tests stay green). Expected: PASS.
- [ ] **Step 5: Commit**
  ```bash
  git add app/src/main/kotlin app/src/test/kotlin
  git commit -m "Daylight theme with a sun button"
  ```

### Task 9: Song fix storage (overrides)

**Files:**
- Create: `app/.../library/Overrides.kt`
- Modify: `app/.../library/LibraryDb.kt` (entity, DAO, `MIGRATION_3_4`, version 4, `trackRows` query), DB builder in `AppGraph.kt` (add migration), `LibraryRepository.kt`, `app/.../playback/PartyPlayer.kt` (`TrackAccess`, `prepare`, `Prepared`), `Adapters.kt`, `DjSession.kt` (cue)
- Create: `app/schemas/com.needledrop.library.LibraryDb/4.json` (generated by the build)
- Test: `app/src/test/.../library/OverridesTest.kt`, `LibraryMigrationTest.kt`, `LibraryRepositoryTest.kt`, `PartyPlayerTest.kt`, `DjSessionTest.kt`

**Interfaces:**
- Produces:
  ```kotlin
  @Entity(tableName = "track_overrides")
  data class TrackOverrideEntity(@PrimaryKey val trackId: Long, val bpm: Double? = null, val firstBeatSec: Double? = null,
      val downbeatPhase: Int? = null, val keyTonic: Int? = null, val keyMinor: Boolean? = null, val cueSec: Double? = null,
      val gridFixed: Boolean = false)
  // DAO: override(id), upsertOverride(o), deleteOverride(id), deleteOrphanOverrides()
  object Overrides {
      /** Override fields win; gridFixed -> steadiness 1.0 and failed false; no music row + a grid or key override -> a synthesized row. */
      fun merge(trackId: Long, m: MusicAnalysisEntity?, o: TrackOverrideEntity?): MusicAnalysisEntity?
  }
  interface TrackAccess { ...
      suspend fun overrideFor(trackId: Long): TrackOverrideEntity?
      suspend fun saveOverride(o: TrackOverrideEntity)
      suspend fun clearOverride(trackId: Long) }
  // Prepared gains: val cueOverride: Double?
  ```
  `LibraryRepository.musicFor(id)` returns `Overrides.merge(...)`; `trackRows` uses `COALESCE` of override bpm/key over analysis; orphan overrides are deleted wherever `deleteOrphanMusic()` runs. `prepare()`: `edges.leadingSilenceSec = cueOverride ?: a.leadingSilenceSec`. `DjSession.load`/slot: `cue = p.cueOverride ?: cueSec(a, m)`.
- [ ] **Step 1: Write the failing `OverridesTest`:** no override → same row; bpm override 128 over analysis 64 → 128, other fields kept; `gridFixed` over steadiness 0.3 → 1.0; failed analysis + bpm/firstBeat/phase override with `gridFixed` → `failed = false` row with those values; null music + key-only override → row with that key, bpm 0, failed false; key-only override does not change steadiness.
- [ ] **Step 2: Write the failing `LibraryMigrationTest.migrate3To4KeepsRowsAndAddsOverrides`:** v3 DB with one track and its analysis rows → after `MIGRATION_3_4` rows intact and `track_overrides` exists (schema validated).
- [ ] **Step 3: Write the failing repository/playback tests:**
  - `LibraryRepositoryTest.overridesSurviveReanalysis`: save an override, run `analyzeFullNow` → `musicFor` still shows the override bpm; `tracks()` shows the override bpm and key.
  - `LibraryRepositoryTest.removingASourceDeletesItsOverrides`.
  - `PartyPlayerTest.cueOverrideBecomesPartyStart`: override cue 12.0 → `playNow` edges leading silence 12.0.
  - `DjSessionTest.cueOverrideWinsOnLoad`: override cue 12.0 → `djLoad` start = 12.0 + latency.
- [ ] **Step 4: Run** app tests. Expected: FAIL. **Step 5: Implement** (including `FakeAccess` overrides storage in `PartyPlayerTest.kt`). Build once so KSP writes `4.json`. **Step 6: Run** app tests. Expected: PASS.
- [ ] **Step 7: Commit**
  ```bash
  git add app/src/main/kotlin app/src/test/kotlin app/schemas
  git commit -m "Store DJ song fixes as overrides that survive rescans"
  ```

### Task 10: Fix sheet on the DJ deck

**Files:**
- Create: `domain/src/main/kotlin/com/needledrop/domain/SongFix.kt`, `app/.../ui/FixSheet.kt`
- Modify: `domain/.../MusicNotation.kt` (`fromCamelot`), `core/include/nd/engine.h`, `core/src/engine.cpp`, `app/src/main/cpp/jni_bridge.cpp`, `domain/.../engine/DjTypes.kt` (`DjApi`), `NativeEngine.kt`, `DjSession.kt`, `PartyController.kt` (`DjControls`), `DjScreen.kt`
- Test: `domain/src/test/.../SongFixTest.kt`, `MusicNotationTest.kt`, `core/tests/engine_test.cpp`, `DjSessionTest.kt` (+ `FakeDjEngine`), `app/src/test/.../ui/FixSheetTest.kt`, `DjScreenTest.kt` (`FakeControls`)

**Interfaces:**
- Produces (domain):
  ```kotlin
  object SongFix {
      data class Grid(val bpm: Double, val firstBeatSec: Double, val downbeatPhase: Int)  // phase -1 = unknown
      fun double(g: Grid): Grid   // every old downbeat stays a downbeat; firstBeat = earliest new beat >= 0
      fun halve(g: Grid): Grid    // the earliest old downbeat (and every 2nd after) stays a downbeat; phase -1 keeps firstBeat
      fun thisIsTheOne(bpm: Double, heardSec: Double): Grid  // a beat at heardSec, which is the bar's "one"
      fun tapBpm(tapsMs: List<Long>): Double?  // taps after the last >2000 ms gap; >= 4 needed; mean of last 8 intervals
      fun snapCue(sec: Double, g: Grid?): Double  // nearest grid beat (>= 0), exact without a grid
  }
  fun MusicNotation.fromCamelot(code: String): Pair<Int, Boolean>?   // "8A" -> (9 /*A*/, true); "8B" -> (0, false)
  ```
- Produces (core): `void djSetGrid(int deck, const BeatGrid& g);` — a queued `Command::DjSetGrid` carrying the grid by value; updates the deck voice's grid (`hasGrid = bpm > 0`) and the control-side `ctrlDeck[d].timing`. Kotlin: `DjApi.djSetGrid(deck: Int, bpm: Double, firstBeatSec: Double, downbeatPhase: Int)`.
- Produces (session/UI): `DjSession` suspend funs `fixHalve(d)`, `fixDouble(d)`, `fixBpm(d, bpm)`, `fixThisIsTheOne(d)`, `fixKey(d, tonic, minor)`, `fixCueHere(d)`, `fixReset(d)` — each writes the override (grid edits set `gridFixed = true`), re-reads the merged music into the slot, and calls `engine.djSetGrid` when the grid changed. "Heard" position = the same latency-compensated position the deck waveform draws. `DjControls` gains `djFixHalve(d)`, `djFixDouble(d)`, `djFixBpm(d, bpm)`, `djFixOne(d)`, `djFixKey(d, tonic, minor)`, `djFixCue(d)`, `djFixReset(d)` (non-suspending; the controller launches the session call). `@Composable fun FixSheet(deck: DeckUi, d: Int, party: DjControls, nowMs: () -> Long)` keeps tap times locally and calls `djFixBpm` once `tapBpm` returns non-null.
- [ ] **Step 1: Write the failing `SongFixTest`** (exact values):
  - `double(Grid(60.0, 0.5, 1))` → `Grid(120.0, 0.0, 3)` (downbeats 1.5, 3.5, 5.5 … include old 1.5, 5.5, 9.5).
  - `halve(Grid(60.0, 0.5, 1))` → `Grid(30.0, 1.5, 0)` (downbeats 1.5, 9.5).
  - `double(Grid(100.0, 0.2, -1))` → bpm 200, firstBeat 0.2, phase -1; `halve(Grid(100.0, 0.2, -1))` → bpm 50, firstBeat 0.2, phase -1.
  - `thisIsTheOne(120.0, 10.3)` → `Grid(120.0, 0.3, 0)`; `thisIsTheOne(120.0, 10.8)` → `Grid(120.0, 0.3, 1)` (±1e-9).
  - `tapBpm(listOf(0, 500, 1000, 1500))` → 120.0; `listOf(0, 500, 1000)` → null; `listOf(0, 500, 1000, 3500, 4000, 4500, 5000)` → 120.0; 13 taps whose first 4 intervals are 600 ms and last 8 are 500 ms → 120.0 (only the last 8 count).
  - `snapCue(10.26, Grid(120.0, 0.3, 0))` → 10.3; `snapCue(10.26, null)` → 10.26; `snapCue(0.05, Grid(120.0, 0.3, 0))` → 0.3 (the earliest beat; never negative).
  - `MusicNotationTest.fromCamelotRoundTrips`: for all 24 keys `fromCamelot(camelot(t, m)) == (t, m)`; `"13A"`, `"8C"`, `""` → null.
- [ ] **Step 2: Run** domain tests. Expected: FAIL. **Step 3: Implement.** **Step 4: Run.** Expected: PASS.
- [ ] **Step 5: Write the failing core test** `engine_test.cpp` `DjSetGridMovesBeatsWithoutReload`: load a deck with grid (120, 0.0, 0), loop 4 beats → loop length 2 s; `djSetGrid(deck, {60, 0.0, 1, 0})`, set the loop again → loop length 4 s, deck position continuous (no reload, token unchanged). Run. Expected: FAIL. Implement the command. Run core + sanitizer. Expected: PASS.
- [ ] **Step 6: Write the failing `DjSessionTest` cases:** `fixDoubleWritesOverrideAndUpdatesDeck` (override saved with `gridFixed`, `FakeDjEngine.grids[d]` updated, slot music bpm doubled); `fixThisIsTheOneUsesHeardPosition` (deck position 10.55 s, latency 250 ms, speed 1 → anchor 10.3); `fixCueHereSnapsToBeat`; `fixKeyDoesNotTouchGrid` (no `djSetGrid` call, `gridFixed` false); `fixResetClearsOverride` (override deleted, deck grid back to analysis). Run. Expected: FAIL.
- [ ] **Step 7: Implement** JNI `nativeDjSetGrid`, `DjApi.djSetGrid`, `NativeEngine`, `FakeDjEngine.grids`, the `DjSession` fix functions, and `PartyController`'s `DjControls` methods. Run. Expected: PASS.
- [ ] **Step 8: Write the failing `FixSheetTest`:** shows BPM ("128"), "½", "×2", "Tap", "This is the 1", a Camelot grid of 24 buttons, "Set cue here", "Reset to analysis"; "This is the 1" and "Set cue here" disabled when the deck is not playing; four "Tap" clicks 500 ms apart (injected clock) call `djFixBpm(d, 120.0)`; tapping "8A" calls `djFixKey(d, 9, true)`. Add a "Fix" button per deck in `DjScreenTest` that opens the sheet. Run. Expected: FAIL.
- [ ] **Step 9: Implement** `FixSheet` and the deck "Fix" button (disabled with no song loaded). Run app tests. Expected: PASS.
- [ ] **Step 10: Commit**
  ```bash
  git add domain core app/src/main app/src/test
  git commit -m "Fix a song from the DJ deck: BPM, downbeat, key and cue"
  ```

### Task 11: Device checklist and final verification

**Files:**
- Create: `docs/testing/plan5-checklist.md`

- [ ] **Step 1: Write the checklist** in the style of `docs/testing/plan4a-dj-checklist.md`, one row each:
  1. AAC `.m4a`: plays, seeks (DJ back-to-start lands on the cue), analysed (BPM/key shown), beatmixes in Party Mode, loads on a deck.
  2. ALAC `.m4a`: same as 1.
  3. Opus `.opus`: same as 1. 4. Opus saved as `.ogg`: same as 1. 5. `.aac` (ADTS): plays and analyses.
  6. A set recording appears in the library, plays by hand, never comes up in shuffle/keep-going/auto-load.
  7. A 30 s song never auto-plays at 45 s; picked by hand it plays.
  8. EQ: "Beach" (+6 bass, mono) on speaker 1, Flat on speaker 2; switching speakers loads each automatically; preset switches and slider drags never click.
  9. EQ on a set recording: recording sounds identical with Flat and Beach.
  10. All bands +12 at full volume: no distortion beyond normal limiting.
  11. Cover from embedded art; cover from `folder.jpg`; placeholder with neither; layout doesn't jump.
  12. Last call "in 30 min" with > 2 min left in the song at the end time: 30 s fade, party ends, Do Not Disturb off.
  13. Last call with ≤ 2 min left: song plays out, no next song, party ends.
  14. Last call in DJ Mode mid-blend with a loop running: loop releases, buttons lock, other deck fades; cancel unlocks.
  15. Daylight mode outdoors in direct sun: every screen readable, compact DJ layout usable at 1.2× text.
  16. Fix sheet on a mis-analysed song: ×2 then "This is the 1" makes bar ticks line up by ear; Party Mode then beatmixes it.
  17. Fixes survive a library rescan and an app restart.
- [ ] **Step 2: Run every suite.** Run: core, sanitizer, domain and app commands from the top. Expected: all pass, lint clean, `assembleDebug` succeeds.
- [ ] **Step 3: Commit**
  ```bash
  git add docs/testing/plan5-checklist.md
  git commit -m "Plan 5 device checklist"
  ```
