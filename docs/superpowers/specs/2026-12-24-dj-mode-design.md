# DJ Mode (Plan 4a) — design

Status: approved approach; design awaiting owner approval.

## Intent

The party is peaking and the owner, a former club and radio DJ who mixed by ear on a 2-channel analog
mixer with CD players, grabs the phone and takes over from the automatic party mix. The song already
playing keeps playing (it becomes deck A); he lines up the next song on deck B and mixes it in by hand.
When he's done, or walks away, the app takes the party back. The point is the craft: beatmatching by ear
with a pitch fader and nudge, the way he used to, on a phone and a Bluetooth speaker.

Success: on the Fold, with a Bluetooth speaker, he can line up and hold a 32-beat blend by eye and ear,
the handoff into DJ Mode is inaudible, and the music never stops.

## Goals (owner's choices)

- **Seamless handoff in:** entering DJ Mode moves the playing song to deck A with no gap or click.
- **Beatmatching without a headphone cue:** line up by eye on stacked scrolling waveforms with beat ticks,
  then ride deck B in by ear (quietly, bass cut) for the final touch. **Sync** is a fallback button.
- **Mixer:** two channel up-faders plus a crossfader; 3-band EQ (high, mid, low) per channel with a
  tap-to-kill button per band.
- **Pitch:** per-deck pitch fader, range switchable ±8% / ±16% (starts at ±8%).
- **Key lock:** on by default, per-deck toggle to turn it off (vinyl behavior: speed changes pitch).
- **Nudge:** hold-to-bend − / + buttons per deck; the deck returns to its fader tempo on release.
- **Loops:** 4, 8 or 16 beats, on the beat grid.
- **Loading:** the next party-queue song loads onto the idle deck automatically; the DJ can swap it by
  browsing the library (search, sort by key/BPM).
- **Handback:** an **Auto** button gives the party back to the app; plus a **safety net**: if the live
  song is about to end and no mix has been started, the app mixes the next song in by itself.
- **Record the set** to an audio file.
- **Any phone:** a full layout on the unfolded Fold and a compact layout for ordinary phones.

## Non-goals (this version)

Hot cues; filter/echo or other effects; jog wheel; headphone or phone-speaker cue (waits for the
dual-output spike results, `docs/spikes/2026-12-dual-output.md`); MIDI controllers; more than two decks;
scratching; the web version.

## Anti-goals (failure even if it works)

- The music stops, or a click or gap at the handoff in or out.
- Allocation or blocking on the audio thread (the existing `realtime_alloc_test` rule).
- Controls too small or fiddly to hit at a party (at least 48 dp touch targets; content descriptions for
  every control — accessibility is not cut).
- Party Mode gets worse: its behavior and tests stay as they are.

## Constraints from the existing code

- `nd::Engine` (`core/src/engine.cpp`) owns the audio loop: one current voice, a planned next, beatmix,
  fade slots, master gain, limiter. Oboe calls `Engine::render`.
- `Voice` (`core/src/voice.cpp`) decodes ahead into a ring on a worker thread; Rubber Band time-stretch is
  enabled per voice on the control thread (`enableStretch`), speeds down to `kMinStretchSpeed` = 0.8.
  A voice's 2-band crossover (`setBands`) does the party bass swap.
- Beat grid per song (BPM, first beat, downbeat phase) is in Room (`MusicAnalysisEntity`); the stored
  waveform is only 400 points per song (`kWaveformPoints`), too coarse to see kicks.
- Display positions are corrected for speaker delay (`LatencyCalibrator.displayPositionSec`).

## Approaches considered

- **A. A DJ mode inside `nd::Engine`.** Least code; the handoff is a mode flag. Rejected: party and DJ
  branches all through the engine's biggest file make the beatmix riskier to change.
- **B. A separate DJ mixer driven by the same audio loop — chosen by the owner.** A new `DjMixer` (own
  file, own tests) owns two decks, faders, 3-band EQ, loops and sync. `Engine` keeps the render loop and,
  on handoff, moves the playing `Voice` to the mixer between two audio blocks (no gap); Auto moves the
  live deck's voice back as the party's current song.
- **C. Two engines mixed together.** Rejected: no gapless handoff, two limiters.

## Design

### Engine and mixer (core)

- `DjMixer` lives in `core/src/dj_mixer.{h,cpp}`, owned by `Engine::Impl`. In DJ Mode `renderBlock`
  renders the mixer instead of the party path; master gain and the limiter still apply after it.
- **Handoff in:** a command moves `cur` to deck A on the audio thread. An auto-mix in progress finishes
  first (the DJ button shows "after this mix" until then). The party `next` voice, if any, is retired.
  Fade-outs already in progress keep fading.
- **Deck A after the handoff keeps its normal tempo** until that song ends or is replaced: its pitch,
  bend, key lock and sync are disabled (greyed) because the party voice may not be time-stretched and
  switching it mid-song would glitch. The DJ matches deck B to deck A, which is how beatmatching works
  anyway. Every song loaded into either deck afterwards is time-stretched from the start.
- **Per deck:** play/pause; "back to start" (the first beat after leading silence); pitch fader with the
  ±8/16% range button; key lock; bend; loop 4/8/16; effective BPM shown.
- **Bend:** while held, speed × (1 ± 4%) — builder may tune the amount; release returns to the fader.
- **Key lock off:** speed changes pitch like vinyl. How (Rubber Band pitch scale tied to speed, or
  resampling) is the builder's call, under the no-audio-thread-allocation rule.
- **3-band EQ:** extend `Crossover` to three bands (low/mid/high, crossovers around 250 Hz and 2.5 kHz,
  builder may tune), each band −∞…+6 dB, kill = −∞. Party Mode's bass swap keeps working.
- **Faders:** channel up-faders and crossfader combine multiplicatively per channel; crossfader curve is
  a smooth constant-power blend (builder's call on the exact curve; no "cut" curve setting in v1).
- **Loops:** a loop of 4/8/16 beats starts at the nearest beat on the grid and repeats until released.
  The loop region must play without decoder seeks on the audio thread (e.g. the control thread decodes
  the region into a buffer when the loop is set). Mechanism is the builder's call.
- **Sync (fallback):** sets deck B's tempo to deck A's effective BPM and aligns its beats (bars when
  both downbeats are confident, as in Plan 3). If deck B is stopped, it starts on deck A's next bar when
  played; if playing, the phase is corrected with an automatic short bend.
- **Which deck is live:** the deck with the greater effective gain (channel fader × crossfader; EQ not
  counted). Now Playing and the queue's "current" follow the live deck. "Silent" means effective gain
  below −40 dB (so a deck left at a whisper counts as silent).
- **When a deck is done (owner's rule):** only a deck that has been the live one can be cleared, and only
  when it has stayed silent for 8 bars (on its own beat grid; 16 s if it has none) or has played to its
  end. Then its voice is retired, the queue advances and the next song auto-loads onto it. A test ride of
  deck B that is pulled back, or a bar cut on deck A, never loses a song.
- **Play makes up for the speaker delay:** pressing play starts a deck at its cue point plus the
  calibrated speaker delay (the uncalibrated estimate when there is none), so a deck started on the beat
  the DJ hears lands on that beat. The core's play command carries the start position; Rubber Band's
  priming at a cue point must still drop exactly its start delay (as `Voice::enableStretch` does now).

### Handback

- **Auto:** the live deck's voice becomes the party's current song (it keeps playing, no gap). The other
  deck, if audible, fades out over 1.5 s; if silent, it is dropped. The party then preloads its next
  song as usual and plans transitions from the live song.
- **Safety net:** when the live deck is within the party planner's transition window of its end and the
  other deck is silent, a banner shows a countdown ("Auto-mixing in 20 s"); touching any fader,
  crossfader or play button cancels it. When it reaches zero the app performs Auto and lets the party
  planner mix in the next song (beatmix when it can).
- **After a cancel (owner's rule):** the countdown re-arms after 30 s with no touches. **Last resort:** in
  the live song's last 10 s with the other deck silent, the app always performs Auto, with no cancel, so
  the music never stops.
- Pause/resume, Bluetooth disconnect, audio focus and Do Not Disturb behave as in Party Mode.

### Loading and the queue

- When a deck goes idle, the next party-queue song loads onto it (time-stretched, analysis as for
  Party Mode; a song with no beat grid loads but has no ticks, loop or sync).
- A **Load** control opens a **new library browser screen** (the app has none today: only the queue and
  order picker) with search and sort by BPM and key, to swap the idle deck's song. Loading over a
  playing deck is not allowed.
- **Queue effect of a library pick:** the picked song becomes the party's next (`PartyQueue.playNext`),
  the queue song it displaced stays next in line after it, and the pick is marked played so the party
  order does not bring it back later.

### Screens

Unfolded Fold, landscape:

```
┌ A  Am 124.0 ▁▃▇▅▂▇█▅▃ |  |  |  |  (live) ┐
│ B  C  126.2 ▂▅▇▃▁▅▇▆▂ |  |  |  |         │ ← ticks line up = on beat
├ A: PITCH ±8 [−][+] 🔒 LOOP 4·8·16 │ HI MID LOW │ HI MID LOW │ B: … ┤
│ [SYNC] [AUTO] [● REC]             │ ▮A    ▮B   ◀━━━●━━━▶ xfader     │
└───────────────────────────────────┴──────────────────────────────┘
```

- **Stacked waveforms** scroll right-to-left around a fixed playhead, at the same time scale for both
  decks, with beat ticks (bar lines heavier when the downbeat is confident) from the beat grid. They
  show what the listener hears (speaker delay subtracted). They must be fine enough to see individual
  kicks: a zoomed waveform computed when a song loads (or stored in Room), builder's call.
- **Ordinary phones (portrait):** the stacked waveforms and the mixer (EQ, up-faders, crossfader) are
  always visible; the per-deck controls (pitch, bend, key lock, loop, load) show one deck at a time,
  swiped between A and B.
- The Party screen gets a **DJ** button to enter DJ Mode; DJ Mode has **Auto** to leave it.

### Recording

- **● REC** records the master output (after limiter) to M4A (AAC, 48 kHz stereo, ~192 kbps) using
  Android's MediaCodec/MediaMuxer — no new dependency — saved to `Music/Needledrop/Recordings/` via
  MediaStore, named by date and time.
- The engine copies the output into a lock-free ring; a Kotlin thread drains and encodes it. A full ring
  drops audio from the recording (never blocks the audio thread) and the file is marked as having a gap
  in the UI notice.
- Recording continues across Auto handback until stopped or the party ends; the UI shows elapsed time.

## Left to the builder

Exact bend amount, EQ crossover frequencies and crossfader curve; loop mechanism; key-lock-off
mechanism; zoomed-waveform source (computed vs stored); Compose layout details within the sketches;
how DjMixer is unit-tested (follow `engine_test.cpp` style: synchronous engine, synthetic signals).

## Calls I made (owner to check)

- Deck A keeps its normal tempo after the handoff (owner agreed in the playback).
- An auto-mix in progress finishes before DJ Mode takes over.
- Safety-net countdown cancels on any touch of faders/crossfader/play.
- Auto drops a silent idle deck and fades an audible one over 1.5 s.
- Recording format and location above; recording continues after Auto.
- Bend ±4%; per-deck "back to start" goes to the first beat after leading silence.
- "Silent" = effective gain below −40 dB; the 8-bar rule falls back to 16 s for songs with no beat grid.
- Play compensates for the speaker delay (cue point + calibrated delay).
- A library pick plays next, keeps the displaced queue song after it, and is not repeated later.
