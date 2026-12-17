# Needledrop — Design

Date: 2026-12-17 · Status: draft for approval

## 1. Intent

Needledrop is a free, open-source DJ app for Android (first) and the web (later).
Its owner is a former professional club and radio DJ (2-channel analog mixer +
CD players, not vinyl) who wants to play music for friends at house parties,
the beach, and similar casual settings.

The core idea: **hand it a playlist or the whole library and it sounds like a good
DJ is running it** — every song at the same perceived loudness, no dead air, smart
transitions, flexible shuffles. Plus a manual two-deck mode for when the owner
wants to mix by hand.

Success = the owner can put the phone in a bag, connect a Bluetooth speaker, and
let it run for hours where a 1976 Chicago track, Dave Matthews, and Dua Lipa
play back to back at matched loudness with transitions a pro wouldn't wince at.

## 2. Goals

- Party Mode (auto-player) with loudness matching, smart transitions, and many
  play orders.
- DJ Mode (manual two decks) in version 1, as a separate mode/screen.
- Key, BPM, and approximate chord display.
- Works offline, entirely on-device. No accounts, no server.
- Android first; web version later sharing the same audio core.

## 3. Non-goals

- Streaming services (Spotify, Apple Music, Tidal, etc.). Local files only.
- Vinyl/turntable emulation, jog-wheel scratching visuals.
- Four decks, cloud sync, accounts, social features.
- Stem separation (possible far-future feature; not in v1).
- iOS.

## 4. Anti-goals (would be a failure even if it "works")

- Audible volume jumps between songs.
- Dead air or awkward silence between songs.
- Trainwreck beatmixes (forcing a beatmix on tracks whose tempo drifts).
- Android killing playback mid-party (battery optimization, audio focus loss).
- Notification sounds blaring through the party speaker.
- A pro DJ finding the timing sloppy (laggy controls, beat grids off).

## 5. Constraints

- **Music sources:** MP3, FLAC, OGG (Vorbis; Opus-in-OGG nice to have), WAV.
- **Library locations (user-selected only):** folders the user picks, a microSD
  card, a USB-C flash drive. NOT a whole-phone scan. Accessed via Android's
  Storage Access Framework (persisted tree-URI permissions). USB drive may be
  plugged/unplugged; library must handle missing volumes gracefully (mark
  tracks unavailable, keep their analysis).
- **Primary output:** Bluetooth speaker (≈150–300 ms latency). Everything that
  depends on timing must compensate (see 7.7).
- **License:** open source, GPL-compatible (GPLv3 recommended), so GPL audio
  libraries can be reused.
- **Cost:** free app; no paid backend.
- **Development:** code is written and built in a cloud environment without a
  physical phone. GitHub Actions builds an installable APK on each change; the
  owner sideloads and tests on their own phone. (Play Store release is later.)

## 6. Approaches considered

| | Approach | Trade-off |
|---|---|---|
| **A (chosen)** | Native Android UI (Kotlin + Jetpack Compose) over a shared C++ audio/analysis core (Oboe on Android; same core compiled to WebAssembly + AudioWorklet for web later) | UI built twice (Android, web), but the UI is the cheap part; audio quality and behavior identical on both platforms |
| B | Flutter UI for both platforms over the same C++ core | One UI codebase, but weak web performance for real-time waveforms and awkward C++ interop on web |
| C | Port Mixxx (desktop Qt app) to Android | Big feature head start, but desktop UI needs redoing for phones and it has no party/auto mode |

Owner chose **A**.

## 7. Features — Party Mode (auto-player)

### 7.1 Library analysis (one-time per track, cached)
For every track, in the background, store:
- Integrated loudness (LUFS, EBU R128) and true peak.
- BPM, beat grid, beat-steadiness score (how much tempo drifts).
- Musical key (shown in standard notation and Camelot, e.g. "A minor / 8A").
- Chord timeline (approximate).
- Intro: leading silence length; outro: fade-start point, silence tail, and
  whether the ending is a fade or a cold stop.
- Phrase/section hints for mix points (nice to have in v1 for beatmix).

Analysis runs as an Android foreground/background job, resumable, preferring
charging + idle; progress visible. Expect ~1–3 s per track. Expected library size:
2,000–10,000 tracks (a few hours for the first scan). Two passes: a fast pass
(loudness, intro/outro) for the whole library first, then BPM/grid/key/chords. Results keyed by a
file fingerprint so moved/renamed files don't re-analyze.

### 7.2 Loudness normalization
- Default target: **-14 LUFS** ("Balanced").
- **Party boost** toggle: louder target (builder's call, around -10 LUFS).
- Loud tracks are turned down (clean gain). Quiet tracks are turned up; when the
  needed gain would exceed true-peak headroom, a transparent look-ahead
  limiter (true-peak ceiling ≈ -1 dBTP) catches peaks. No other compression.
- Gain applied in the C++ engine in floating point.

### 7.3 Transitions ("Smart" default)
Per pair of consecutive tracks:
1. **Beatmix** when both tracks have steady beats (high steadiness score) and
   BPMs within a compatible range (builder's call, ~±6%, half/double-time
   allowed): tempo-match the incoming track with key lock (pitch preserved),
   align beats/phrases, crossfade with EQ-style blend over N bars.
2. **Otherwise, smart fade:** when the outgoing track's fade-out begins, wait
   ~1 s, start the next track at full level (leading silence trimmed), and
   fade the outgoing one down.
3. **Cold ending:** start the next track immediately as the last one stops.
   No gap ever.

Older live-drummer tracks (e.g. 1970s) will naturally fall into rule 2.

### 7.4 Play orders / shuffles
- Shuffle this playlist.
- Shuffle entire library.
- Shuffle the 10 / 20 / 50 / 100 **most recently added** songs.
- Play by **date added**: newest→oldest, oldest→newest.
- Play by **release year**: newest→oldest, oldest→newest.
- Shuffle all songs by an artist (pick artist).
- Shuffle all songs on an album (pick album).
- Shuffle all songs from a year (pick year).

Date added = when the file entered the Needledrop library (first seen), falling
back to the file's modified date. Release year = the file's year tag; tracks
without a year are excluded from year-based modes and listed so the user can
see them.

**Playlists:** created and edited inside the app, plus `.m3u`/`.m3u8` files found in
the chosen folders (read; in-app playlists can be exported to `.m3u8` so they carry
to the web version). Relative paths in `.m3u` resolve against the file's folder.

**When a play order runs out:** keep going with similar songs from the whole
library (similarity by BPM, key, release era, genre tag — builder's call). Never
dead air.

**Shuffle rules (builder's call, approved as default):** avoid the same artist
back to back; avoid repeating a song within the session.

**Live control in Party Mode (full):** skip, "play next" requests, reorder and
remove upcoming songs, switch play order mid-party. The transition scheduler must
re-plan the next transition whenever the up-next track changes.

**Unanalyzed tracks:** if a track comes up before its full analysis is done, a
fast just-in-time pass (loudness + intro/outro only) runs while the current song
plays; beatmix is skipped for that transition (smart fade instead).

### 7.5 Do-not-disturb button
One button silences phone ringer, text tones, and notification sounds during
the party (Android Do Not Disturb; needs one-time "Do Not Disturb access"
permission). Restores the previous state when toggled off or when the session
ends.

### 7.6 Now-playing display
Title, artist, album art, waveform with progress, **key, BPM, current chord
(labelled approximate)**, next track, time until transition.

### 7.7 Reliability at a party
- Foreground media service with a notification + lock-screen controls.
- Ask user to exempt Needledrop from battery optimization.
- Keep playing through screen lock; handle Bluetooth disconnect: pause, and
  **stay paused on reconnect** (owner decision 2026-12-17: a speaker reconnecting
  must never start music on its own; the user presses play).
- **Output latency compensation:** a one-time "tap along" calibration per output
  device (stored per Bluetooth device) so displayed position and any timing
  match what the room hears.

### 7.8 Volume control
- In-app volume on a 0–100 scale with selectable step size: **25 steps** or
  **100 steps**.
- Hardware volume buttons control Needledrop's volume (including with the screen
  locked, via a media-session volume provider) instead of Android's ~15-step
  media volume. Android media volume is held at max while Needledrop controls
  gain internally.
- Steps follow a perceptual (dB) curve so each press sounds like the same change.
- Optional **volume cap**.

## 8. Features — DJ Mode (manual, separate screen)

Modeled on two CD players into a 2-channel mixer:
- Two decks: play/pause, CDJ-style cue (hold to preview, release to return),
  pitch fader (±8/16/50%) with key lock, pitch bend/nudge, sync (optional,
  off by default), 4–8 hot cues saved per track, auto loops.
- Mixer: channel faders, crossfader, 3-band EQ with kills, gain/trim, filter
  knob per channel, level meters.
- A few beat-synced effects (echo, reverb, flanger).
- Stacked scrolling waveforms with beat grid; one-tap "set downbeat" fix.
- Key/BPM display, harmonic-compatibility hint between decks.
- Library browser with search, sort by BPM/key, prepare list, track history.
- Loudness normalization applies here too (as auto-gain on load).
- **Headphone cue:** attempt simultaneous output (master → Bluetooth speaker,
  cue → wired/USB-C headphones). Phone support varies, so this is gated on a
  spike (section 11). If unsupported, DJ Mode works without cueing (sync +
  waveforms + key/BPM).

Switching between Party Mode and DJ Mode is an explicit mode change: the
current mode stops (or finishes the current song — builder's call) and the other
takes over.

## 9. Architecture (decided at the level of approach A)

- **Android app:** Kotlin, Jetpack Compose, MVVM. Room (SQLite) for library +
  analysis cache. Media3/MediaSession for system integration (lock screen,
  notification, Bluetooth buttons, volume provider).
- **Audio core (C++17, shared):** decoding, two-deck engine, mixer, gain,
  limiter, time-stretch, transition scheduler, analysis. Android output via Oboe
  (AAudio, low-latency, exclusive where possible). Exposed to Kotlin via JNI.
- **Web (later):** same core compiled with Emscripten to WebAssembly, run in an
  AudioWorklet; TypeScript UI; File System Access API for local folders;
  `setSinkId` for separate cue output where the browser supports it.
- **Candidate libraries (all GPL-compatible):** libebur128 (loudness), libKeyFinder
  (key), Queen Mary / Mixxx beat tracking (BPM, grid), Rubber Band (time-stretch
  with key lock), Chordino/NNLS-Chroma (chords), decoders: dr_libs (MP3/FLAC/WAV),
  libvorbis/stb_vorbis (OGG). Final choices are the builder's, subject to license
  and Android build feasibility.

## 10. Build order

1. Project skeleton, CI producing an APK.
2. Spike: dual output (Bluetooth + headphones) on the owner's phone.
3. Library: folder/SD/USB selection, scanning, tags.
4. Audio core: decode + single-deck playback via Oboe; volume system (7.8).
5. Analysis: loudness → normalization + limiter.
6. Analysis: intro/outro detection → smart fade transitions.
7. Play orders (7.4), DND button, reliability (7.7).
   **→ First party-usable build.**
8. BPM/grid/key/chords → beatmix transitions + now-playing display.
9. DJ Mode.
10. Web version.

## 11. Open risks

- Simultaneous Bluetooth + wired output varies by phone (spike first).
- Hardware volume buttons with screen locked vary by manufacturer.
- Chord detection accuracy (~60–80% on dense pop mixes).
- USB/Bluetooth latency quirks on some Android versions.
- Name "Needledrop" overlaps with the music-review brand "The Needle Drop";
  trademark check before public release.

## 12. Pending from owner

- ~~Phone~~ → owner's test device: **Samsung Galaxy Z Fold 8 Ultra** (foldable,
  USB-C only — no headphone jack; Samsung One UI). Minimum supported Android stays
  10 (API 29) so friends' phones work.

### Foldable layouts (builder's proposal, approved with design)
- **Cover screen (folded):** Party Mode now-playing + controls; phone-sized layout.
- **Inner screen (unfolded):** Party Mode with up-next queue beside now-playing;
  DJ Mode full two-deck layout.
- **Flex mode (half-folded, tabletop):** DJ Mode splits like a controller —
  waveforms on the top half, decks/mixer controls on the bottom half.
- Survive fold/unfold without interrupting audio (audio lives in the service,
  not the activity).

### Samsung-specific risks
- One UI "Sleeping apps" / battery management can kill background playback;
  onboarding must guide the user to set Needledrop to "Unrestricted".
- Headphone cue needs USB-C headphones (or a USB-C dongle) while master goes to
  Bluetooth; simultaneous routing is the spike in section 10 step 2.
- ~~GitHub account~~ → repository: github.com/johnturbeville-svg/NEEDLEDROP.

## 13. Left to the builder

Exact library choices; Party boost target and limiter tuning; beatmix BPM
tolerance and mix length; UI visual design details; database schema; analysis
scheduling details; fingerprinting method.
