# Plan 5: Party polish — design

Status: draft for owner approval (owner answered the builder-check questions). Builds on Plan 4a (DJ Mode, branch `plan4a-dj-mode`).

## Intent

The owner reviewed the features of a popular Android music player (Poweramp) against
Needledrop and picked seven that fit a house-party DJ app. The common goal: **Needledrop
plays whatever library a guest brings and sounds right on whatever Bluetooth speaker turns
up**, with a few quality-of-life additions for running a party (covers on screen, a
last-call timer, readable in sun, and a way for a DJ to fix a song the analysis got wrong).

The owner is a former club and radio DJ. Party sound and DJ workflow decisions follow how a
working DJ would expect them to behave.

## Goals (the seven features)

1. **More formats.** M4A (AAC and ALAC), raw AAC, and Opus songs play, get analysed and
   auto-mixed, and work in DJ Mode exactly like MP3/FLAC/OGG/WAV.
2. **Skip short tracks.** Songs shorter than a threshold (default 45 s) never come up in
   automatic play orders, in the "keep going" similar-song continuation or in DJ auto-load.
3. **Speaker EQ with named presets.** A 5-band master EQ. The owner names presets
   ("Beach", "Living room"); each speaker remembers the last preset used with it and loads
   it automatically on connect. Each preset also carries a Mono on/off.
4. **Album art** on the Party screen (large, current song) and on each DJ deck (small).
5. **Last-call timer.** End the party at a set time, gracefully.
6. **Daylight theme.** High-contrast black-on-white with bigger text, toggled by a sun button.
   (Mono, the other half of the owner's item 6, is part of each EQ preset; see goal 3.)
7. **Fix a song** from a DJ deck: BPM ½ / ×2 / tap tempo, "This is the 1" (downbeat),
   key picker, set cue. Fixes survive rescans; "Reset to analysis" undoes them.

## Non-goals

- Editing titles, artists, albums or other tags.
- Cover thumbnails in the library browser or Up Next.
- Downloading missing covers from the internet (the app has no network use; keep it so).
- Fixing songs from the library or Party screen (owner chose DJ deck only).
- More than 5 EQ bands, a parametric EQ, reverb or other effects.
- APE, DSD, WavPack, CUE sheets, video files (.mp4 is not scanned).
- Hi-res output, Chromecast, Android Auto, widgets.
- Keeping a last-call timer across an app restart.

## Anti-goals (would be failures even if it "works")

- Any audible click, dropout or glitch when switching or adjusting EQ, or from the new decoders.
- Decoding (MediaCodec) on the audio thread, or any new allocation, lock or blocking call there.
- A rescan or re-analysis wiping the DJ's song fixes.
- The EQ making the speaker distort.
- Daylight mode leaving any control or text unreadable.
- Skipping a song the owner picked by hand.

## Constraints

- GPLv3 app; every bundled library must be GPLv3-compatible. No proprietary SDKs (the app
  should stay F-Droid friendly).
- minSdk 29, targetSdk 36. Engine runs at 48 kHz.
- Engine threading rules (from Plan 4a): continuous controls are atomics safe from the UI
  thread; discrete commands go through the `needledrop-player` thread's SPSC queue; the audio
  thread never allocates, locks or seeks.
- `nd::Decoder` contract (`core/include/nd/decoder.h`): streaming, interleaved float stereo,
  `read` / `seekToFrame` / `totalFrames` / `sampleRate`. Analysis (`analyzeFast`,
  `analyzeFull`), zoomed waveforms and playback all open songs through one call site
  (`app/src/main/cpp/jni_bridge.cpp`, `nd::openDecoderFd(fd, ext)`).
- Room database is at version 3 with exported schemas (`app/schemas`); any schema change is a
  real migration that keeps existing data.
- Speakers are already identified by `OutputLatencyStore.deviceKey(type, productName)` for
  per-speaker delay calibration; per-speaker EQ uses the same key.
- Test stacks: core C++ GoogleTest (host, plus ASan/UBSan build); domain JUnit5; app
  Robolectric + compose ui-test (no mocking libraries). Device behaviour goes in a manual
  checklist under `docs/testing/`.

## Approaches considered

### Decoding the new formats (owner chose: phone's decoders)

- **A. Phone's decoders — chosen.** NDK `AMediaExtractor` + `AMediaCodec` behind a new
  `nd::Decoder` implementation in the app's native layer, plus Apple's open-source ALAC
  decoder (Apache-2.0, GPLv3-compatible) for phones without a system ALAC decoder.
  Hardware-tuned, light on battery, little new code. Cost: AAC/Opus decoding can only be
  tested on a phone, not in the host test suite. The future web version doesn't need it
  (browsers decode these formats natively).
- B. Bundle open-source decoders (libopus, ALAC, FAAD2) in `core/`. Host-testable and
  identical on every phone, but about three times the new code, and FAAD2 is slower and less
  polished than the phone's AAC decoder. Rejected.

### How EQ presets relate to speakers (owner chose: named presets)

- **A. Named presets — chosen.** Presets are named and independent of speakers; each speaker
  remembers its last-used preset. The same speaker can sound right indoors and on sand; two
  speakers can share a preset.
- B. One EQ per speaker. Simpler screen, but no indoor/outdoor switching. Rejected.

## Design

### 1. More formats

- Library scan accepts `m4a`, `aac` and `opus` in addition to `mp3`, `flac`, `ogg`, `wav`
  (`LibraryRepository.SUPPORTED`). A normal rescan picks up existing files.
- In the JNI layer, songs with those extensions open through a new **MediaCodec decoder**
  (`AMediaExtractor_setDataSourceFd` + `AMediaCodec`) that implements `nd::Decoder`:
  - Output is interleaved float stereo at the file's own sample rate (the engine already
    resamples). Mono files are duplicated to both channels; more than two channels are
    downmixed to stereo.
  - `seekToFrame` must be **sample-accurate** (beat grids and cues depend on it): seek the
    extractor to the previous sync sample, then decode and discard up to the exact frame.
  - `totalFrames` comes from the track duration; return -1 if unknown.
  - It runs wherever the other decoders run today (worker threads, never the audio thread).
- **Ogg files that contain Opus** (some tools save Opus as `.ogg`): if the existing Vorbis
  decoder fails to open an `.ogg`, fall back to the MediaCodec decoder.
- **ALAC:** if the phone has no decoder for `audio/alac`, decode the extractor's ALAC packets
  with the bundled Apple ALAC decoder (its "magic cookie" comes from the track format). Vendor
  it like the other third-party code, with its licence file.
- AAC encoder delay/padding: playback, analysis and waveforms all use the same decoder, so
  beat grids stay consistent even if priming samples are not trimmed. Gapless trimming for
  AAC albums is not required.
- Album art for these formats comes free with the art loader (goal 4).

### 2. Skip short tracks

- New setting **"Skip songs shorter than"**: Off, 30 s, 45 s (default), 60 s, 90 s.
- Applies to: the automatic play orders (newest, artist, album, year, shuffle), the
  "keep going" similar-song picks after a play order or playlist ends, and therefore DJ
  auto-load (which takes the queue's current/next song).
- Does **not** apply to: songs picked by hand in the library browser, and songs in an M3U
  playlist the owner chose to play (a playlist is a hand-made list). *(Builder call, see below.)*
- A song whose duration is unknown (0) is treated as long enough.
- **The app's own set recordings** (`.m4a` files that `SetRecorder` saves in
  `Music/Needledrop/Recordings`) are scanned into the library so the owner can replay a set by
  hand, but they are **never** chosen by automatic play orders, "keep going" or DJ auto-load,
  whatever their length. *(Owner decision.)* How a recording is recognised (folder path or file
  name pattern) is the builder's.
- The filter belongs in the pure-Kotlin queue logic (`domain/.../PartyQueue.kt`) so it is
  unit-tested without Android.

### 3. Speaker EQ with named presets

**Sound**

- 5 bands: **60 Hz low shelf, 230 Hz, 910 Hz, 3.6 kHz peaking, 14 kHz high shelf**, each
  **±12 dB** in 0.5 dB steps. Q for the peaking bands is the builder's (about 0.9–1.0, chosen
  so neighbouring bands overlap smoothly).
- Placed on the **master output**, after the Party crossfade / DJ mixer and before volume
  (`masterGain`) and the limiter, so it works identically in Party and DJ Mode and the limiter
  still protects the speaker.
- **Set recordings are the clean mix** *(owner decision)*: the recording tap moves to before
  the speaker EQ, Mono and volume (`masterGain`, including ducking), and gets its own limiter
  instance so hot mixes don't clip in the file. Order: mix → last-call fade → [recording tap →
  record limiter → ring] and, separately, → speaker EQ → mono → volume → output limiter →
  speaker. Side effect, intended: turning the speaker down no longer makes the recording quieter.
- **Automatic headroom:** the EQ applies a pre-gain equal to minus its largest boost (e.g.
  +6 dB bass → −6 dB pre-gain), so boosting never drives the limiter into pumping. Cuts need
  no headroom. *(Builder call; easy to change.)*
- **Mono** (per preset): after the EQ, both channels become (L+R)/2.
- **Click-free:** band changes and preset switches ramp smoothly (gains interpolated over about
  50 ms, or per-block coefficient interpolation); mono switches with a short crossfade. EQ gains
  are continuous controls (atomics), like the DJ EQ.
- **Flat** is bit-transparent or near enough that no one can hear it (filters bypassed when
  all gains are 0 and mono is off).

**Presets and speakers**

- A preset = name + five gains + mono flag. A built-in **Flat** preset always exists; it
  cannot be renamed, deleted or edited.
- Each speaker (`deviceKey`) remembers the preset last selected while it was the output. When
  the output changes, the remembered preset loads; an unknown speaker gets Flat. The phone's
  own speaker and wired outputs work the same way (they have their own keys).
- Deleting a preset that speakers remember sends those speakers back to Flat.
- Names: 1–24 characters, unique (case-insensitive), trimmed.
- Stored on the phone outside the music database (like the speaker-delay store), since it is
  device settings, not library data. Format is the builder's.

**Screens**

- An **"EQ: Beach" chip** on the Party screen and the DJ screen. Tapping it opens a sheet:
  preset list (tap to select, which also makes it this speaker's remembered preset), five
  vertical band sliders with dB readout for the selected preset, the Mono switch, and
  "New preset". With Flat selected, the sliders are disabled and "New preset" is the way
  forward. Changes are heard live and saved as you go.
- **Settings → Speaker EQ** opens the same editor with rename and delete added.
- New preset starts as a copy of the currently selected one, named "Preset N" until renamed.

### 4. Album art

- Source, in order: the song's embedded cover (`MediaMetadataRetriever.getEmbeddedPicture`
  on the song's file descriptor); else an image file in the song's folder named `cover`,
  `folder` or `front` (`.jpg`, `.jpeg` or `.png`, any letter case).
- Shown large on the Party screen for the song playing, and small next to the title on each
  DJ deck. No art → a neutral placeholder; layout does not jump when art arrives.
- Loaded off the main thread, downsampled to at most 512 px on the long side, kept in a small
  in-memory cache (enough for the current, next and two deck songs). No disk cache.

### 5. Last-call timer

- Set from the Party screen: **an end time** (time picker, e.g. 2:00 AM; a time earlier than
  now means tomorrow) **or a length** (30 min, 1 h, 2 h, 3 h). A length becomes an end time
  when set.
- A **"Last call 1:23:45" chip** shows the countdown on the Party screen and the DJ screen;
  tapping it offers change or cancel. *(DJ screen placement is a builder call.)*
- **At the end time (Party Mode):**
  - No new song starts; any planned transition is cancelled.
  - If the current song has **2 minutes or less** left, it plays to its end.
  - If it has **more than 2 minutes** left, the music **fades out over 30 s**, starting at the
    end time.
  - If a crossfade is already in progress at the end time, the incoming song counts as the
    current song for the rule above.
  - Then the party ends the normal way (`partyOver`): playback stops and Do Not Disturb is
    turned off, so phone alerts come back.
  - If the party is paused at the end time, it ends immediately.
- **At the end time (DJ Mode): last call wins** *(owner decision)*, like a hard curfew:
  - Auto-load and the safety net stop; any loop is released; play and load are locked
    (buttons disabled, labelled as last call).
  - The live (louder) deck finishes if it has 2 minutes or less left, else the whole output
    fades over 30 s. Mid-blend, the louder deck is the live one and the other deck fades out
    over 30 s.
  - Then the party ends. Cancelling last call (from the chip) unlocks everything and restores
    normal behaviour.
- The fade is an engine-side ramp (sample-accurate, no zipper noise), not UI-stepped volume.
- The timer runs on wall-clock time (Bluetooth drops and pauses don't stop it). It lives in
  memory only.
- The finish-or-fade decision is a pure function (time left in song, threshold) so it is
  unit-tested.

### 6. Daylight theme

- A **sun button** on the Party and DJ screens toggles it; the choice is remembered.
- Applies to the whole app while on: near-black text and controls on white, text contrast at
  least 7:1, text about 1.2× larger, thicker waveform strokes and bar ticks, deck A/B colours
  re-chosen to stay distinct on white.
- Every screen must remain usable at the larger text size, including the compact
  (one-hand) DJ layout.

### 7. Fix a song (DJ deck)

- A **"Fix"** button on each deck opens a sheet for that deck's song:
  - **BPM:** shows the current value; **½** and **×2** buttons; **tap tempo** (tap along at
    least 4 times; BPM from the average of the last 8 intervals; a pause of more than 2 s
    starts a new count).
  - **"This is the 1":** while the deck plays, tap on the first beat of a bar. The beat grid
    is re-anchored so a beat lands exactly at the **heard** position (the deck's
    latency-compensated position, the same one the waveform shows) and that beat becomes a
    downbeat. This fixes both grid offset and bar phase.
  - **Key:** a Camelot wheel (1A–12B); selecting one sets the key.
  - **Set cue here:** sets the cue to the deck's heard position, **snapped to the nearest
    beat** when the song has a beat grid (so auto-mixes still start on a beat), exact when it
    has none. *(Builder call.)*
  - **Reset to analysis:** removes all of this song's fixes.
- **½ / ×2 keep the downbeats where they are in time:** an old downbeat must still be a
  downbeat after the change (choose the new grid anchor and bar phase accordingly).
- **Takes effect immediately** on the loaded deck (bar ticks, waveform grid, Sync, loops,
  BPM and key display), so the engine needs a way to update a loaded deck's grid without
  reloading. Party Mode uses the fixed values for future transitions.
- **Storage:** fixes are stored per song as overrides, separately from analysis results
  (new table; Room migration 3 → 4). Each field (BPM, grid anchor, downbeat phase, key, cue)
  is optional; a missing field falls back to analysis. Wherever BPM, key, beat grid or cue are
  read (DJ session, Party transition planner, library display and harmonic sorting), the
  override wins. Rescans and re-analysis never touch overrides.
- **A hand-fixed grid is trusted** *(owner decision)*: once the DJ has fixed a song's BPM or
  downbeat (½, ×2, tap tempo or "This is the 1"), Party Mode treats the song as steady and may
  beatmix it, even if analysis rated it unsteady (`steadiness` < 0.7) or found no grid. Key and
  cue fixes alone don't change this. The override row records that the grid is hand-fixed.

## Testing

- **Core (host):** recording tap is pre-EQ / pre-volume (a boosted EQ and lowered volume
  leave the recorded signal unchanged) and its limiter keeps it below full scale; EQ response at each band centre within ±0.5 dB of the set gain; Flat
  passes audio unchanged; mono sums correctly; switching presets stays click-free (bounded
  sample-to-sample jump on a steady sine); last-call fade ramps to silence in 30 s; deck grid
  update moves bar ticks without reloading. Decoder routing by extension, including the Ogg
  fallback, is tested with the existing decoders.
- **Domain / app (JVM):** short-track filter (in automatic orders, not in hand picks or
  playlists, unknown duration kept); set recordings never auto-chosen; hand-fixed grid passes
  the planner's steadiness gate; DJ last call (loops released, play/load locked, blend handling,
  cancel restores); preset store (speaker remembers last preset, unknown
  speaker gets Flat, deleting a preset falls back to Flat, name rules); finish-or-fade rule;
  tap tempo; ½ / ×2 downbeat preservation; "This is the 1" re-anchoring; Camelot mapping;
  override merge; Room 3 → 4 migration keeps existing rows.
- **UI (Robolectric compose):** EQ chip and sheet, Fix sheet, last-call chip, sun toggle.
- **Device checklist** (`docs/testing/plan5-checklist.md`): one row per new format (AAC, ALAC,
  Opus-in-.opus, Opus-in-.ogg) covering play, seek, analysis and DJ load; EQ audibly correct and
  click-free on two different speakers with auto-switching; covers from embedded art and from
  `folder.jpg`; daylight theme readable outdoors; last call both branches (play out and fade);
  Fix sheet on a real mis-analysed song.

## Left to the builder

- Peaking-band Q, filter topology, ramp lengths within the stated limits.
- MediaCodec decoder structure, buffering and error mapping (I/O error → `read` returns -1).
- Preset storage format; art cache size; exact chip and sheet layouts within the existing
  visual style.
- Task order, as long as each task ships tested.

## Calls made by the designer (owner may overturn)

- Playlists the owner chose play their short songs; only automatic orders skip them.
- Automatic EQ headroom (pre-gain = −largest boost).
- Last-call countdown also shown on the DJ screen.
- Set-cue snaps to the beat when a grid exists.
- `.aac` is scanned too (free with the same decoder); `.mp4` is not (would pull in videos).
