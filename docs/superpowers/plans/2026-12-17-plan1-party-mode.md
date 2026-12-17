# Needledrop Plan 1 — Party Mode v1 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A sideloadable Android APK that plays a user-chosen library hands-free with matched loudness, smart fades / instant starts, all play orders, live queue control, DND button, and fine-grained volume — the first party-usable build.

**Architecture:** Three units. `core/` is a portable C++17 audio library (decode, analysis, gain, limiter, transitions, two-voice engine) tested on the Linux host with GoogleTest. `domain/` is a pure Kotlin/JVM module (tracks, play orders, queue, M3U) tested with JUnit without the Android SDK. `app/` is the Android app (Kotlin, Compose, Media3, Room, WorkManager) wiring `core` via JNI + Oboe and `domain` directly. GitHub Actions runs both test suites and builds the APK.

**Tech Stack:** C++17, CMake ≥3.22, GoogleTest, dr_libs (MP3/FLAC/WAV), stb_vorbis (OGG), libebur128, speexdsp resampler, Oboe; Kotlin, Gradle (Kotlin DSL + version catalog), Jetpack Compose (Material 3, window size classes), Media3 session, Room, WorkManager, JUnit 5, Robolectric.

**Spec:** `docs/superpowers/specs/2026-12-17-needledrop-design.md`

**Out of scope for this plan (later plans):** BPM/beat grid/key/chords, beatmix transitions, latency calibration, key/BPM/chord display (shown as "—"), DJ Mode, web. Plan 2: analysis + beatmix. Plan 3: DJ Mode. Plan 4: web.

## Global Constraints

- License: GPLv3 (`LICENSE` at repo root). Every third-party library must be GPLv3-compatible.
- Android `minSdk = 29` (Android 10). `targetSdk`/`compileSdk` = latest stable at Task 1, pinned in `gradle/libs.versions.toml`.
- Application id / package: `com.needledrop`. Domain package: `com.needledrop.domain`. C++ namespace: `nd`.
- Supported files: `.mp3 .flac .ogg .wav` (Vorbis in OGG; Opus-in-OGG is treated as unsupported in v1).
- Library sources: only user-picked SAF tree URIs (folders, microSD, USB-C drive). No whole-device scan.
- Loudness target: Balanced **-14 LUFS**; Party boost **-10 LUFS**. Limiter ceiling **-1.0 dBTP**. Gain clamp **[-24, +12] dB**.
- Smart fade: start next **1.0 s** after outgoing fade start; leading silence of incoming trimmed (threshold **-60 dBFS**). Cold ending: next starts at outgoing end of audio. Never dead air.
- Volume: 0–100 scale, step size selectable **25** or **100** steps; perceptual dB curve; optional cap.
- Newest-N shuffle counts: **10, 20, 50, 100**.
- Test device: Samsung Galaxy Z Fold 8 Ultra (USB-C only, One UI).
- No network permission in the app manifest.

## Review Focus

1. **Missing / garbage tags** (no artist, no year, year "0" or "19xx-05") → title falls back to filename, artist "Unknown Artist", unparseable year = `null`, excluded from year modes. Test: Task 8 `YearTagsTest`, `QueueBuilderTest.yearModesExcludeNullYear`.
2. **Undecodable file** (0-byte, corrupt, DRM, Opus) mid-queue → engine emits `TrackFailed`, next track starts immediately, no crash. Test: Task 6 `EngineTest.failedNextTrackIsSkippedWithoutGap`.
3. **USB drive unplugged mid-party** → read errors on current voice end it as a cold ending into the next available track; unavailable tracks are skipped by the queue. Test: Task 6 `EngineTest.readErrorEndsTrackCold`; Task 9 `PartyQueueTest.unavailableTracksSkipped`.
4. **Very short or all-silence tracks** (<10 s, or no audio above -60 dBFS) → transition plan has no negative or NaN times; treated as cold. Test: Task 5 `TransitionPlanTest.shortTrackIsCold`, `allSilenceTrack`.
5. **Audio focus loss / Bluetooth disconnect** (phone call, speaker off) → pause, resume when focus returns; never blast through the phone speaker. Test: Task 11 `PlaybackPolicyTest` (Robolectric) + manual checklist in Task 13.

---

## File Structure

```
LICENSE, README.md
settings.gradle.kts, build.gradle.kts, gradle/libs.versions.toml, gradlew*
.github/workflows/ci.yml
core/
  CMakeLists.txt                      # lib nd_core + tests; FetchContent deps
  include/nd/decoder.h                # Decoder interface, openDecoder*
  include/nd/analysis.h               # LoudnessResult, EdgeAnalysis, TrackAnalysis, analyzeFast
  include/nd/gain.h                   # computeGainDb, volumeStepToGain, Limiter
  include/nd/transition.h             # TransitionPlan, planTransition
  include/nd/engine.h                 # Engine, EngineEvent
  src/decoder.cpp src/analysis.cpp src/gain.cpp src/limiter.cpp
  src/transition.cpp src/engine.cpp src/voice.cpp src/voice.h src/ring_buffer.h
  tests/ (one *_test.cpp per header) tests/signals.h (synthetic signal helpers)
  tests/fixtures/ (tiny sine.mp3 / .flac / .ogg / .wav, ≤50 KB each)
domain/  (Kotlin JVM)
  src/main/kotlin/com/needledrop/domain/{Track,PlayOrder,YearTags,QueueBuilder,Similar,PartyQueue,M3u,VolumeSettings}.kt
  src/test/kotlin/com/needledrop/domain/*Test.kt
app/
  src/main/cpp/{CMakeLists.txt, jni_bridge.cpp, oboe_output.cpp, oboe_output.h}
  src/main/kotlin/com/needledrop/
    engine/NativeEngine.kt            # JNI facade
    library/{LibraryDb,TrackEntity,AnalysisEntity,SourceEntity,PlaylistEntity}.kt
    library/{LibraryScanner,TagReader,AnalysisWorker,LibraryRepository}.kt
    playback/{PartyService,PartyPlayer,PlaybackPolicy,DndController}.kt
    ui/{MainActivity,PartyScreen,QueueScreen,OrderPicker,SettingsScreen,Onboarding}.kt
spike/dualoutput/   # throwaway Android module (Task 2)
docs/spikes/2026-12-dual-output.md
docs/testing/party-mode-v1-checklist.md
```

---

### Task 1: Repo skeleton, licenses, CI

**Files:**
- Create: `LICENSE` (GPLv3 text), `README.md`, `.gitignore`, Gradle files above, `core/CMakeLists.txt`, `core/tests/smoke_test.cpp`, `domain/build.gradle.kts`, `domain/src/test/kotlin/com/needledrop/domain/SmokeTest.kt`, `app/build.gradle.kts`, `app/src/main/AndroidManifest.xml`, `app/src/main/kotlin/com/needledrop/ui/MainActivity.kt` (blank Compose "Needledrop" text), `.github/workflows/ci.yml`

**Interfaces:**
- Produces: Gradle modules `:app`, `:domain`; CMake target `nd_core` (static lib) and `nd_core_tests`; CI artifact `needledrop-debug.apk`.

- [ ] **Step 1:** Write `core/tests/smoke_test.cpp` with `TEST(Smoke, Runs) { EXPECT_EQ(1 + 1, 2); }` and `domain` `SmokeTest` asserting `1 + 1 == 2`.
- [ ] **Step 2:** `core/CMakeLists.txt`: C++17, `-Wall -Wextra -Werror`, FetchContent GoogleTest (github.com), `nd_core` from `src/*.cpp` (empty placeholder `src/version.cpp` with `const char* nd::version()` returning `"0.1.0"`), `enable_testing()` + `gtest_discover_tests`.
- [ ] **Step 3:** Run `cmake -S core -B build/core && cmake --build build/core && ctest --test-dir build/core` → `100% tests passed`.
- [ ] **Step 4:** Gradle: `:domain` uses `kotlin("jvm")` + JUnit 5; `:app` uses AGP + Compose, `minSdk 29`, `externalNativeBuild { cmake { path = "src/main/cpp/CMakeLists.txt" } }` (that file just `add_subdirectory(../../../../core core)` for now), manifest without INTERNET permission.
- [ ] **Step 5:** Run `./gradlew :domain:test` → `BUILD SUCCESSFUL`. (`:app` needs the Android SDK; it is verified in CI only.)
- [ ] **Step 6:** `ci.yml` on push/PR: job `core` (ubuntu, cmake+ctest), job `android` (setup-java 17, android SDK action, `./gradlew :domain:test :app:testDebugUnitTest :app:assembleDebug`, upload `app/build/outputs/apk/debug/*.apk` as artifact `needledrop-debug.apk`).
- [ ] **Step 7:** Commit, push, confirm both CI jobs green and the APK artifact exists (`gh run list`, `gh run view --log-failed` if red).

### Task 2: Spike — dual output + lock-screen volume (throwaway)

**Files:** Create `spike/dualoutput/` (own Gradle module `:spike-dualoutput`, applicationId `com.needledrop.spike`), `docs/spikes/2026-12-dual-output.md`.

No TDD (spike). Single screen with:
- [ ] **Step 1:** A list of `AudioManager.getDevices(GET_DEVICES_OUTPUTS)` (type name + id).
- [ ] **Step 2:** Button "Play both": two `AudioTrack`s (USAGE_MEDIA) — 440 Hz tone routed with `setPreferredDevice(bluetoothA2dp)`, 880 Hz tone with `setPreferredDevice(usbHeadset or wiredHeadset)`; also an Oboe/AAudio variant using `setDeviceId` behind a second button.
- [ ] **Step 3:** A `MediaSession` set to remote playback with a `VolumeProvider` (max 100) that shows the current value on screen, to test hardware volume keys with the screen locked.
- [ ] **Step 4:** CI uploads `needledrop-spike.apk`. Owner installs on the Fold and records in `docs/spikes/2026-12-dual-output.md`: does each tone come out of the right device simultaneously (AudioTrack / AAudio)? Do volume keys change the value with screen locked, on cover screen and inner screen?
- [ ] **Step 5:** Commit the results doc. Result feeds Plan 3 (DJ Mode cueing) and Task 11 (volume provider). If the lock-screen volume provider fails, Task 11 falls back to in-app volume + standard media volume when locked, and the checklist records it.

### Task 3: Decoders

**Files:** Create `core/include/nd/decoder.h`, `core/src/decoder.cpp`, `core/tests/decoder_test.cpp`, `core/tests/signals.h`, `core/tests/fixtures/sine440_{mp3,flac,ogg,wav}` (2 s, 44.1 kHz stereo, -6 dBFS; generated once with ffmpeg and committed). Modify `core/CMakeLists.txt` (FetchContent dr_libs, stb_vorbis).

**Interfaces:**
- Produces:
```cpp
namespace nd {
class Decoder {  // always outputs interleaved float stereo
 public:
  virtual ~Decoder() = default;
  virtual int sampleRate() const = 0;
  virtual int64_t totalFrames() const = 0;           // -1 if unknown
  virtual int64_t read(float* out, int64_t frames) = 0;  // returns frames read; 0 = end; -1 = I/O error
  virtual bool seekToFrame(int64_t frame) = 0;
};
std::unique_ptr<Decoder> openDecoderFd(int fd, std::string_view extension);  // dup()s fd; nullptr on failure
std::unique_ptr<Decoder> openDecoderFile(const std::string& path);           // extension from path
}
```
- `signals.h` (test-only): `std::vector<float> sine(double hz, double dbfs, double seconds, int rate)`, `silence(seconds, rate)`, `linearFade(vec, startSec, endSec, rate)`, `concat(...)`, and `class VectorDecoder : public Decoder` wrapping a vector (with optional `failAfterFrames` to return -1).

- [ ] **Step 1:** Tests `DecoderTest.<Format>DecodesSine` for each fixture: sampleRate 44100, totalFrames within ±1152 of 88200 (MP3 padding), peak of decoded samples within ±0.5 dB of -6 dBFS. `DecoderTest.MonoIsDuplicatedToStereo` (mono WAV written in-test via dr_wav). `DecoderTest.ZeroByteFileReturnsNull`, `DecoderTest.GarbageBytesReturnNull`, `DecoderTest.UnknownExtensionReturnsNull`.
- [ ] **Step 2:** Run `ctest --test-dir build/core -R Decoder` → FAIL (not defined).
- [ ] **Step 3:** Implement with dr_mp3/dr_flac/dr_wav and stb_vorbis using fd-based read callbacks (`pread` on a dup'd fd). Downmix >2 channels by averaging into L/R; duplicate mono.
- [ ] **Step 4:** Run → PASS.
- [ ] **Step 5:** Commit.

### Task 4: Fast analysis (loudness + edges)

**Files:** Create `core/include/nd/analysis.h`, `core/src/analysis.cpp`, `core/tests/analysis_test.cpp`. Modify CMake (FetchContent libebur128).

**Interfaces:**
- Consumes: `nd::Decoder`.
- Produces:
```cpp
namespace nd {
struct LoudnessResult { double integratedLufs; double truePeakDbtp; };
enum class Outro { Fade, Cold };
struct EdgeAnalysis {
  double durationSec, leadingSilenceSec, endOfAudioSec, fadeStartSec;  // fadeStartSec == endOfAudioSec when Cold
  Outro outro;
};
struct TrackAnalysis { LoudnessResult loudness; EdgeAnalysis edges; };
std::optional<TrackAnalysis> analyzeFast(Decoder&);  // single pass; nullopt on decode error or zero frames
}
```

Edge algorithm (single pass, 100 ms RMS envelope in dBFS of the mono sum):
```
silence threshold        = -60 dBFS
leadingSilenceSec        = first window > threshold
endOfAudioSec            = end of last window > threshold
body reference R         = median envelope over [leading, endOfAudio]
look at the final min(45 s, length) before endOfAudio, smoothed with a 1 s moving average S:
  Cold  if mean of S over the final 1.5 s before endOfAudio >= R - 6 dB
  Fade  otherwise; fadeStartSec = earliest t in that window such that
        S stays below R - 3 dB from t to endOfAudio and S is non-increasing (±1 dB tolerance) afterwards
track shorter than 10 s or all windows below threshold → Cold, fadeStart = endOfAudio (= duration if all silent)
```

- [ ] **Step 1:** Tests (synthetic via `VectorDecoder`, 48 kHz):
  - `Loudness.MinusTwentyDbfsSineIsAbout23Lufs`: 1 kHz stereo sine at -20 dBFS, 10 s → `integratedLufs` within ±0.2 of -23.0; `truePeakDbtp` within ±0.3 of -20.0.
  - `Edges.LeadingSilence`: 1.5 s silence + 30 s sine → `leadingSilenceSec` within ±0.1 of 1.5.
  - `Edges.LinearFadeDetected`: 60 s sine at -12 dBFS, linear-in-dB fade to -70 dBFS over the last 10 s → `Outro::Fade`, `fadeStartSec` within ±1.0 of 50.0.
  - `Edges.ColdEnding`: 40 s sine then 2 s silence → `Outro::Cold`, `endOfAudioSec` within ±0.1 of 40.0.
  - `Edges.ShortTrackIsCold`: 6 s sine → Cold.
  - `Edges.AllSilence`: 20 s silence → Cold, `leadingSilenceSec == endOfAudioSec`, no NaN.
  - `Analysis.DecodeErrorReturnsNullopt`: `VectorDecoder` with `failAfterFrames` → nullopt.
- [ ] **Step 2:** Run → FAIL.
- [ ] **Step 3:** Implement with libebur128 (`EBUR128_MODE_I | EBUR128_MODE_TRUE_PEAK`) and the edge algorithm above.
- [ ] **Step 4:** Run → PASS.
- [ ] **Step 5:** Commit.

### Task 5: Gain, limiter, volume curve, transition planning

**Files:** Create `core/include/nd/gain.h`, `core/src/gain.cpp`, `core/src/limiter.cpp`, `core/include/nd/transition.h`, `core/src/transition.cpp`, `core/tests/gain_test.cpp`, `core/tests/transition_test.cpp`.

**Interfaces:**
- Consumes: `LoudnessResult`, `EdgeAnalysis`.
- Produces:
```cpp
namespace nd {
constexpr double kBalancedLufs = -14.0, kPartyBoostLufs = -10.0, kCeilingDbtp = -1.0;
double computeGainDb(const LoudnessResult&, double targetLufs);   // target - integrated, clamped [-24, +12]
float volumeStepToGain(int step, int totalSteps, int capStep);    // linear gain
class Limiter {  // stereo, look-ahead peak limiter
 public:
  Limiter(int sampleRate, double ceilingDbtp = kCeilingDbtp, double lookaheadMs = 5.0, double releaseMs = 80.0);
  void process(float* interleavedStereo, int frames);
  int latencyFrames() const;
};
struct TransitionPlan { double startNextAtSec; double nextStartOffsetSec; double fadeOutSec; };
TransitionPlan planTransition(const EdgeAnalysis& outgoing, const EdgeAnalysis& incoming);
}
```
Volume curve: `step <= 0 → 0`; `s = min(step, capStep) / totalSteps`; `dB = -50 * (1 - s)`; gain = `10^(dB/20)`.
Transition rule: Fade → `startNext = min(fadeStart + 1.0, endOfAudio)`, `fadeOut = min(endOfAudio - startNext, 4.0)`; Cold → `startNext = endOfAudio`, `fadeOut = 0`; always `nextStartOffsetSec = incoming.leadingSilenceSec`; clamp all to `>= 0`.

- [ ] **Step 1:** Tests:
  - `Gain.LoudTrackTurnedDown`: -7 LUFS, target -14 → -7.0.
  - `Gain.QuietTrackTurnedUp`: -20 LUFS → +6.0. `Gain.ClampedHigh`: -40 → +12.0. `Gain.ClampedLow`: +20 → -24.0.
  - `Volume.FullIsUnity` (100/100/100 → 1.0f), `Volume.ZeroIsMute`, `Volume.HalfIsMinus25dB` (50/100 → 10^(-25/20) ±1e-4), `Volume.TwentyFiveStepScale` (13/25 equals 52/100), `Volume.CapLimits` (100/100 cap 80 == 80/100).
  - `Limiter.NeverExceedsCeiling`: sine at +6 dBFS through limiter (after `latencyFrames()` warm-up) → max |sample| ≤ 10^(-1/20) + 1e-3.
  - `Limiter.TransparentBelowCeiling`: sine at -10 dBFS → output equals input delayed by `latencyFrames()` within 1e-4.
  - `TransitionPlan.FadeStartsNextOneSecondIn`: fadeStart 50, end 60 → startNext 51.0, fadeOut 4.0.
  - `TransitionPlan.ColdStartsAtEnd`: Cold, end 40 → startNext 40.0, fadeOut 0.
  - `TransitionPlan.TrimsIncomingSilence`: incoming leading 1.5 → nextStartOffset 1.5.
  - `TransitionPlan.shortTrackIsCold` / `allSilenceTrack`: edges from Task 4's short/all-silent cases → no negative, no NaN.
- [ ] **Step 2:** Run → FAIL. **Step 3:** Implement. **Step 4:** Run → PASS. **Step 5:** Commit.

### Task 6: Two-voice engine

**Files:** Create `core/include/nd/engine.h`, `core/src/engine.cpp`, `core/src/voice.{h,cpp}`, `core/src/ring_buffer.h`, `core/tests/engine_test.cpp`. Modify CMake (FetchContent speexdsp; build only its resampler).

**Interfaces:**
- Consumes: `Decoder`, `EdgeAnalysis`, `planTransition`, `Limiter`, `computeGainDb`.
- Produces:
```cpp
namespace nd {
struct EngineEvent { enum Type { TrackStarted, NeedNext, TrackFailed, QueueEmpty } type; int64_t token; };
class Engine {
 public:
  explicit Engine(int outputSampleRate);
  // token = caller's track id, echoed in events
  void playNow(std::unique_ptr<Decoder>, double gainDb, const EdgeAnalysis&, int64_t token);
  void setNext(std::unique_ptr<Decoder>, double gainDb, const EdgeAnalysis&, int64_t token); // replaces any pending next
  void clearNext();
  void skip();                    // 1.5 s fade-out of current, next starts immediately
  void pause(); void resume();
  void setMasterGain(float linear);
  double positionSec() const; double nextTransitionAtSec() const;   // -1 when none
  void render(float* outStereo, int frames);   // real-time safe: no locks, no allocation, no I/O
  bool pollEvent(EngineEvent& ev);             // non-RT thread
};
}
```
Each `Voice` owns a decode thread filling a lock-free SPSC ring (2 s of output-rate stereo), resampling to the output rate. Engine sends `NeedNext` when the current track starts (so the app preloads), fires the transition at `planTransition(...).startNextAtSec`, applies per-track gain and fade, master gain, then the `Limiter` on the master bus. A voice whose decoder returns -1, or whose decoder for `setNext` was null, ends as a Cold ending; a failed next emits `TrackFailed` and then `NeedNext` immediately, outputting silence for at most the time until the app calls `setNext` (target < 100 ms).

- [ ] **Step 1:** Tests (offline: call `render` in 256-frame blocks on the test thread; `VectorDecoder` inputs; output rate 48000):
  - `EngineTest.coldEndingHasNoGap`: A = 5 s sine then cold stop, B = 0.5 s silence + 5 s sine. Short-term RMS (50 ms windows) of the output never drops below -40 dBFS between 1 s and 9 s.
  - `EngineTest.fadeTransitionStartsOneSecondAfterFadeStart`: A = 60 s with fade from 50 s; B onset detected in output at 51.0 ± 0.05 s.
  - `EngineTest.gainApplied`: track at -20 dBFS with gainDb +6 → output peak -14 dBFS ±0.2.
  - `EngineTest.failedNextTrackIsSkippedWithoutGap`: `setNext(nullptr,…)` → `TrackFailed` then `NeedNext` events; after `setNext(C)` within the same render block, C plays.
  - `EngineTest.readErrorEndsTrackCold`: A with `failAfterFrames` at 3 s → B starts at 3.0 ± 0.05 s.
  - `EngineTest.skipFadesAndStartsNext`, `EngineTest.pauseOutputsSilence`, `EngineTest.queueEmptyEventWhenNoNext`.
- [ ] **Step 2:** Run → FAIL. **Step 3:** Implement. **Step 4:** Run → PASS (also run under `-fsanitize=address,undefined` via a `ND_SANITIZE` CMake option; add that job to CI).
- [ ] **Step 5:** Commit.

### Task 7: Android audio output + JNI bridge

**Files:** Create `app/src/main/cpp/{jni_bridge.cpp, oboe_output.h, oboe_output.cpp}`, `app/src/main/kotlin/com/needledrop/engine/NativeEngine.kt`, `app/src/test/kotlin/com/needledrop/engine/NativeEngineContractTest.kt`. Modify `app/src/main/cpp/CMakeLists.txt` (Oboe via FetchContent or prefab).

**Interfaces:**
- Consumes: `nd::Engine`, `nd::analyzeFast`, `nd::openDecoderFd`.
- Produces (Kotlin):
```kotlin
data class Edges(val durationSec: Double, val leadingSilenceSec: Double, val endOfAudioSec: Double, val fadeStartSec: Double, val coldEnding: Boolean)
data class FastAnalysis(val integratedLufs: Double, val truePeakDbtp: Double, val edges: Edges)
sealed interface EngineEvent { val token: Long
  data class TrackStarted(override val token: Long): EngineEvent
  data class NeedNext(override val token: Long): EngineEvent
  data class TrackFailed(override val token: Long): EngineEvent
  data class QueueEmpty(override val token: Long): EngineEvent }
interface EngineApi {   // NativeEngine implements; tests fake it
  fun playNow(fd: Int, ext: String, gainDb: Double, edges: Edges, token: Long): Boolean
  fun setNext(fd: Int, ext: String, gainDb: Double, edges: Edges, token: Long): Boolean
  fun clearNext(); fun skip(); fun pause(); fun resume(); fun setMasterGain(linear: Float)
  fun positionSec(): Double; fun nextTransitionAtSec(): Double; fun pollEvents(): List<EngineEvent>
}
class NativeEngine : EngineApi {
  fun start(): Boolean; fun stop()
  fun playNow(fd: Int, ext: String, gainDb: Double, edges: Edges, token: Long): Boolean
  fun setNext(fd: Int, ext: String, gainDb: Double, edges: Edges, token: Long): Boolean
  fun clearNext(); fun skip(); fun pause(); fun resume()
  fun setMasterGain(linear: Float)
  fun positionSec(): Double; fun nextTransitionAtSec(): Double
  fun pollEvents(): List<EngineEvent>
  companion object { fun analyzeFast(fd: Int, ext: String): FastAnalysis?; fun computeGainDb(lufs: Double, target: Double): Double
                     fun volumeStepToGain(step: Int, totalSteps: Int, capStep: Int): Float }
}
```
Oboe stream: output, float, stereo, `PerformanceMode::LowLatency`, `SharingMode::Exclusive` with fallback to Shared, usage Media, content Music; on `onErrorAfterClose` (device change, e.g. Bluetooth connect) reopen the stream on the new default device without resetting the engine. `fd` is detached from a `ParcelFileDescriptor` by Kotlin and owned by native.

- [ ] **Step 1:** `NativeEngineContractTest` (JVM, no native): mapping of raw native event ints to `EngineEvent` (pure Kotlin function `EngineEvent.fromNative(type: Int, token: Long)`), and `Edges` construction rejecting negative values.
- [ ] **Step 2:** Run `./gradlew :app:testDebugUnitTest` → FAIL. **Step 3:** Implement bridge + Kotlin facade. **Step 4:** Run → PASS; CI `assembleDebug` green.
- [ ] **Step 5:** Commit.

### Task 8: Domain — tracks, tags, play orders, shuffles

**Files:** Create `domain/src/main/kotlin/com/needledrop/domain/{Track.kt, YearTags.kt, PlayOrder.kt, QueueBuilder.kt, Similar.kt}`, tests `YearTagsTest.kt`, `QueueBuilderTest.kt`, `SimilarTest.kt`.

**Interfaces:**
- Produces:
```kotlin
data class Track(val id: Long, val uri: String, val title: String, val artist: String, val album: String,
  val year: Int?, val genre: String?, val durationMs: Long, val dateAddedMs: Long, val available: Boolean)
object YearTags { fun parse(raw: String?): Int? }   // "1976", "1976-05-01", "1976/05" → 1976; null/""/"0"/"abc"/<1900/>2100 → null
object TrackDefaults { const val UNKNOWN_ARTIST = "Unknown Artist"; fun titleFromFileName(name: String): String }
sealed interface PlayOrder {
  data class ShufflePlaylist(val playlistId: Long): PlayOrder
  data object ShuffleLibrary: PlayOrder
  data class ShuffleNewest(val count: Int): PlayOrder        // 10, 20, 50, 100
  data class ByDateAdded(val newestFirst: Boolean): PlayOrder
  data class ByReleaseYear(val newestFirst: Boolean): PlayOrder
  data class ShuffleArtist(val artist: String): PlayOrder
  data class ShuffleAlbum(val artist: String, val album: String): PlayOrder
  data class ShuffleYear(val year: Int): PlayOrder
}
object QueueBuilder {
  fun build(order: PlayOrder, library: List<Track>, playlists: Map<Long, List<Long>>, random: Random): List<Track>
  fun spreadArtists(tracks: List<Track>, random: Random): List<Track>   // no same artist adjacent when possible
}
object Similar { fun pick(last: Track, library: List<Track>, played: Set<Long>, random: Random): Track? }
```
All builders drop `available == false`. Shuffle modes apply `spreadArtists`; ordered modes (`ByDateAdded`, `ByReleaseYear`) do not reshuffle and break ties by artist, album, title. `ByReleaseYear`/`ShuffleYear` exclude `year == null`. `Similar.pick` (v1, before BPM/key exist): prefer unplayed tracks with same genre and |year − last.year| ≤ 5, then same genre, then |year diff| ≤ 5, then any unplayed; never the same artist as `last` if another candidate exists; null when nothing unplayed.

- [ ] **Step 1:** Tests: `YearTagsTest` (every case listed above); `QueueBuilderTest.shuffleNewestTakesMostRecentN` (for each of 10/20/50/100 on a 150-track fixture: exactly those N ids), `.byDateAddedNewestFirst`, `.byReleaseYearOldestFirst`, `.yearModesExcludeNullYear`, `.shuffleArtistOnlyThatArtist`, `.shuffleAlbumOnlyThatAlbum`, `.playlistUsesPlaylistIds`, `.unavailableExcluded`, `.spreadArtistsNoAdjacentDuplicates` (fixture 3 artists × 10 tracks, 100 random seeds), `.spreadArtistsImpossibleCaseStillReturnsAll` (1 artist); `SimilarTest` (each preference tier; never returns played; avoids same artist).
- [ ] **Step 2:** `./gradlew :domain:test` → FAIL. **Step 3:** Implement. **Step 4:** → PASS. **Step 5:** Commit.

### Task 9: Domain — live party queue, M3U, volume settings

**Files:** Create `domain/src/main/kotlin/com/needledrop/domain/{PartyQueue.kt, M3u.kt, VolumeSettings.kt}`, tests `PartyQueueTest.kt`, `M3uTest.kt`, `VolumeSettingsTest.kt`.

**Interfaces:**
- Consumes: Task 8 types.
- Produces:
```kotlin
class PartyQueue(private val libraryProvider: () -> List<Track>, private val playlists: () -> Map<Long, List<Long>>, private val random: Random) {
  val current: Track?; val upNext: List<Track>; val order: PlayOrder?
  fun start(order: PlayOrder)            // builds queue, current = first
  fun advance(): Track?                  // current = next available; when list exhausted → Similar.pick(...) ("keep going"); null only if library has nothing unplayed
  fun skip(): Track?                     // same as advance, marks skipped
  fun playNext(track: Track)             // inserts at upNext[0]
  fun move(from: Int, to: Int); fun remove(index: Int)
  fun switchOrder(order: PlayOrder)      // keeps current, rebuilds upNext excluding played
  fun peekNext(): Track?                 // what the engine should preload
  fun addListener(l: (PartyQueue) -> Unit)  // fired on any change to current/upNext
}
object M3u { fun parse(text: String, baseDir: String): List<String>; fun write(paths: List<String>): String }  // #EXTM3U/#EXTINF ignored on read, written on write; relative paths resolved against baseDir; blank and comment lines skipped; CRLF tolerated; UTF-8 BOM stripped
data class VolumeSettings(val steps: Int /*25|100*/, val level: Int /*0..steps*/, val capPercent: Int? /*null = no cap*/) {
  fun up(): VolumeSettings; fun down(): VolumeSettings; fun withSteps(newSteps: Int): VolumeSettings  // keeps same percentage, rounded
  val percent: Int; val capStep: Int }
```
- [ ] **Step 1:** Tests: `PartyQueueTest.advanceFollowsOrder`, `.exhaustedOrderKeepsGoingWithSimilar`, `.noRepeatsWithinSession`, `.playNextInsertsFirst`, `.moveAndRemove`, `.switchOrderKeepsCurrent`, `.unavailableTracksSkipped` (track flips to unavailable after start → advance skips it), `.listenerFiresOnChange`; `M3uTest` (relative + absolute paths, BOM, CRLF, comments, round-trip write→parse); `VolumeSettingsTest` (up/down bounds, `withSteps(25)` from 52/100 → 13/25, cap blocks `up()` past cap).
- [ ] **Step 2–4:** FAIL → implement → PASS. **Step 5:** Commit.

### Task 10: Library — sources, scanning, analysis storage, background analysis

**Files:** Create `app/src/main/kotlin/com/needledrop/library/{LibraryDb.kt, SourceEntity.kt, TrackEntity.kt, AnalysisEntity.kt, PlaylistEntity.kt, TagReader.kt, LibraryScanner.kt, AnalysisWorker.kt, LibraryRepository.kt}`, Robolectric tests `LibraryRepositoryTest.kt`, `LibraryScannerTest.kt`.

**Interfaces:**
- Consumes: `NativeEngine.analyzeFast`, `NativeEngine.computeGainDb`, domain `Track`, `M3u`, `YearTags`, `TrackDefaults`.
- Produces:
```kotlin
class LibraryRepository(db: LibraryDb, resolver: ContentResolver) {
  suspend fun addSource(treeUri: Uri)          // takePersistableUriPermission; kind = FOLDER | SD_CARD | USB (from volume)
  suspend fun removeSource(treeUri: Uri)
  suspend fun rescan()                          // walks all sources via DocumentFile
  fun tracks(): Flow<List<Track>>               // available = source mounted && file exists
  suspend fun analysisFor(trackId: Long): AnalysisEntity?
  suspend fun analyzeNow(trackId: Long): AnalysisEntity?   // just-in-time path
  suspend fun playlists(): Map<Long, List<Long>>
  suspend fun savePlaylist(name: String, trackIds: List<Long>): Long; suspend fun exportPlaylistM3u(id: Long, target: Uri)
  fun analysisProgress(): Flow<Pair<Int, Int>>  // analyzed, total
}
```
Rules: tracks keyed by fingerprint = `sha1(first 64 KiB + last 64 KiB + fileSize)`; on rescan, a known fingerprint at a new URI updates the URI (no re-analysis, keeps `dateAddedMs`). `dateAddedMs` = first time seen, falling back to the file's last-modified time for the initial import. Missing source → its tracks `available = false`, rows and analysis kept. `.m3u/.m3u8` files found while scanning become read-only playlists. Tags via `MediaMetadataRetriever` on the fd; title fallback `TrackDefaults.titleFromFileName`, artist fallback `UNKNOWN_ARTIST`. `AnalysisWorker`: WorkManager unique work, constraints `requiresCharging = true` (user can also run it now, without constraints), processes unanalyzed tracks in batches of 20, resumable, reports progress.

- [ ] **Step 1:** Robolectric tests with an in-memory Room DB and a fake `DocumentTree` abstraction (wrap DocumentFile behind `interface DocumentTree { fun walk(): Sequence<DocEntry> }` so tests can fake it): `.movedFileKeepsAnalysisAndDateAdded`, `.missingSourceMarksUnavailable`, `.remountedSourceRestoresAvailability`, `.m3uBecomesPlaylist`, `.unsupportedExtensionsIgnored`, `.missingTagsUseFallbacks`.
- [ ] **Step 2–4:** FAIL → implement → PASS. **Step 5:** Commit.

### Task 11: Playback service, policy, volume keys, DND

**Files:** Create `app/src/main/kotlin/com/needledrop/playback/{PartyService.kt, PartyPlayer.kt, PlaybackPolicy.kt, DndController.kt}`, tests `PlaybackPolicyTest.kt`, `PartyPlayerTest.kt`, `DndControllerTest.kt` (Robolectric).

**Interfaces:**
- Consumes: `EngineApi`/`NativeEngine` (incl. `NativeEngine.volumeStepToGain`), `LibraryRepository`, `PartyQueue`, `VolumeSettings`.
- Produces:
```kotlin
class PartyPlayer(engine: EngineApi, repo: LibraryRepository, queue: PartyQueue, settings: SettingsStore)
  // reacts to EngineEvent: NeedNext → ensure analysis (analyzeNow if missing), compute gain with target (Balanced/PartyBoost), engine.setNext(peekNext)
  // TrackFailed → queue.advance(), retry; QueueEmpty → stop
  // on queue listener change of peekNext → engine.clearNext() + setNext(new)
class PlaybackPolicy { fun onFocusChange(change: Int): Action; fun onBecomingNoisy(): Action }   // Action = Pause | Resume | Duck(-) | None
class DndController(nm: NotificationManager) { fun hasAccess(): Boolean; fun enable(); fun disable(); val enabled: StateFlow<Boolean> }
interface SettingsStore { val partyBoost: Flow<Boolean>; val volume: Flow<VolumeSettings>; suspend fun update(...) }  // DataStore-backed
```
`PartyService`: Media3 `MediaSessionService`, foreground with a media notification; exposes a custom `SimpleBasePlayer` whose `DeviceInfo` is `PLAYBACK_TYPE_REMOTE` with `maxVolume = VolumeSettings.steps` so hardware keys (including locked) step Needledrop's volume (per Task 2 result; else fallback noted there). System `STREAM_MUSIC` set to max when the session starts. DND: `enable()` saves the current interruption filter and sets `INTERRUPTION_FILTER_ALARMS` (media + alarms only); `disable()` restores it; the service calls `disable()` when the session ends. Audio focus: `AUDIOFOCUS_LOSS`/`LOSS_TRANSIENT` → Pause, `GAIN` after transient → Resume; `ACTION_AUDIO_BECOMING_NOISY` (Bluetooth disconnect) → Pause, no auto-resume to the phone speaker.

- [ ] **Step 1:** Tests: `PlaybackPolicyTest` (each focus change → expected Action; becoming noisy → Pause); `PartyPlayerTest` with a fake `EngineApi`: `.needNextLoadsPeekWithTargetGain`, `.partyBoostUsesMinus10`, `.missingAnalysisRunsJustInTime`, `.trackFailedAdvances`, `.queueChangeReplacesPreloadedNext`; `DndControllerTest` (enable saves + sets ALARMS; disable restores previous; no access → enable is a no-op returning false).
- [ ] **Step 2–4:** FAIL → implement → PASS. **Step 5:** Commit.

### Task 12: Party Mode UI, onboarding, foldable layouts

**Files:** Create `app/src/main/kotlin/com/needledrop/ui/{MainActivity.kt, PartyScreen.kt, QueueScreen.kt, OrderPicker.kt, SettingsScreen.kt, Onboarding.kt, PartyViewModel.kt}`, tests `PartyViewModelTest.kt`, `OrderPickerTest.kt` (Compose UI test on Robolectric).

**Interfaces:**
- Consumes: `PartyService` (via `MediaController`), `PartyQueue` state, `LibraryRepository`, `DndController`, `SettingsStore`.
- Produces: screens only.

Content:
- **Onboarding (first run):** pick music folders / SD / USB (SAF `OpenDocumentTree`, repeatable); battery: request `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` and show Samsung instructions ("Settings → Apps → Needledrop → Battery → Unrestricted") when `Build.MANUFACTURER == "samsung"`; DND access (optional, skippable); start analysis now or when charging, with progress.
- **Party screen:** art, title, artist, progress bar, "Next: <title> in m:ss" (from `nextTransitionAtSec`), key/BPM/chord placeholders "—", play/pause, skip, DND toggle, volume −/+ with value "NN" (0–100), order picker button.
- **Order picker:** all `PlayOrder` variants; Newest-N chips 10/20/50/100; artist/album/year pickers (year list shows only years present; a "No year tag (N songs)" row lists excluded tracks).
- **Queue screen:** up-next list with drag-reorder, swipe-remove, "play next" from library search.
- **Settings:** Party boost toggle, volume steps 25/100, volume cap (off/50–100), library sources (add/remove/rescan), analysis progress, export playlist.
- **Layouts:** compact width (cover screen) = Party screen only, queue as a bottom sheet; expanded width (inner screen) = Party screen and queue side by side. Use `currentWindowAdaptiveInfo()`. Fold/unfold must not restart playback (state lives in the service).

- [ ] **Step 1:** Tests: `PartyViewModelTest` (`.nextLabelFormatsTime`, `.volumeUpUsesSelectedSteps`, `.dndToggleWithoutAccessOpensSettingsIntent`); `OrderPickerTest` (`.newestChipsAre10_20_50_100`, `.yearListExcludesNullAndShowsCount`).
- [ ] **Step 2–4:** FAIL → implement → PASS; CI green; APK artifact builds.
- [ ] **Step 5:** Commit.

### Task 13: On-device acceptance checklist + v0.1.0 release

**Files:** Create `docs/testing/party-mode-v1-checklist.md`. Modify `.github/workflows/ci.yml` (on tag `v*`: attach APK to a GitHub Release).

- [ ] **Step 1:** Write the checklist (owner runs it on the Fold with the Bluetooth speaker), each line pass/fail:
  1. Add a folder, the microSD and a USB-C stick; analysis completes; progress shown.
  2. Chicago (1976) → Dave Matthews → Dua Lipa sound equally loud (Balanced and Party boost).
  3. Fade-out song: next starts ~1 s into the fade; cold-ending song: next starts instantly; no song starts with dead air.
  4. Every play order and Newest 10/20/50/100; artist/album/year pickers; "No year tag" row.
  5. Skip, play next, reorder, remove, switch order mid-song — the next transition uses the new next song.
  6. Playlist ends → keeps going with similar songs.
  7. Volume: 25 and 100 step modes, hardware keys unlocked and locked, cap works.
  8. DND on: a test text makes no sound; DND off restores the previous mode.
  9. Screen locked for 30 min in a bag on battery: still playing (Samsung "Unrestricted" set).
  10. Turn the speaker off: playback pauses, does not play out of the phone. Phone call: pauses, resumes after.
  11. Unplug the USB stick mid-song from it: next song starts, no crash.
  12. Fold/unfold and flex mid-song: no interruption; cover vs inner layouts correct.
  13. A corrupt file in the library is skipped without dead air.
- [ ] **Step 2:** Tag `v0.1.0`, push; confirm the Release has the APK.
- [ ] **Step 3:** Owner runs the checklist; failures become bug tasks (use superpowers:systematic-debugging) before Plan 2.
