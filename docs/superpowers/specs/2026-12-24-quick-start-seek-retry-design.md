# Quick start, seek bar and analysis retry — design

Short design for a small change. Approved in conversation on 2026-12-24.

## Why
The first real phone test showed three gaps. A former pro DJ couldn't find how to start a party: "Start the party"
opens a list, and picking from it is what starts the music. There is no way to see the time or move within a song,
like the Poweramp app he knows. And the ~1,800 songs the broken decoder marked "failed" are never analysed again,
so beatmixing has no BPM or key for them.

## Goals
1. **One-tap start.** "Start the party" starts Shuffle entire library at once. "Play order" keeps every other choice
   (and still starts the party when nothing is playing).
2. **Seek bar on the Party screen.** The existing waveform becomes the bar: elapsed time under its left end,
   time remaining (as "-m:ss") under its right end. Drag along it; while dragging the left time shows where you
   will land; the jump happens when the finger lifts (no audio scrubbing).
3. **Automatic retry.** When an update changes the decoders, songs whose analysis failed are analysed again on
   their own, the next time the phone charges.

## Non-goals
Seeking on the DJ decks (they have CUE and their own controls). Live scrubbing audio. Retrying failed songs on
every run.

## Anti-goals
A seek that breaks a mix between songs or last call's final fade. A retry that re-decodes a genuinely broken file
on every charge.

## Approaches (seek)
- **A. Restart the current song at the new spot (picked).** The engine already starts a song at any point (a DJ cue
  fix uses it) and replaces the playing one with a 0.3 s crossfade. Reuses tested code; no audio-engine change.
- B. A true in-place jump in the engine: instant, no blend, but new real-time engine code; riskier and several
  times the work for a barely audible difference.

## Rules
- The bar is disabled while a mix into the next song is playing and during last call's final fade, and when no
  song is playing.
- Jumping into a song's last part means the transition to the next song comes soon after, as it does today when a
  song starts late.
- Seeking while paused stays paused at the new spot — builder's call if the engine makes this awkward; otherwise
  playback resumes.
- Retry: an analyzer version number is stored with the app's settings. On app start, if the stored number is older
  than the app's, failed fast-pass and full-pass results are deleted, a charging-only analysis run is queued, and
  the number is updated. A genuinely broken file fails once per decoder change, not on every run.

## Left to the builder
How the player re-prepares the song at the new position; how "a mix is playing" is detected; where the version
check runs at start-up.
