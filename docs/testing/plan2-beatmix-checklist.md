# Plan 2 (beatmix, key/BPM/chords, speaker delay): on-device checklist

Run this on the Galaxy Z Fold with the Bluetooth speaker. Mark each line **Pass** or **Fail**. For a fail, note what you saw and which songs were playing. Failures become bug tasks before Plan 3.

## Install

1. Open the GitHub Release for `v0.2.0` on the phone and download `needledrop-debug.apk`.
2. Install it over v0.1.0. Don't uninstall first, because item 10 checks the upgrade.

## Before you start

- Settings → "Beats & key" progress must reach n/N for the songs you'll use. The full pass runs after the fast pass and is slower, so leave the phone charging.
- Gather some test songs:
  - two 4-on-the-floor dance tracks a few BPM apart (e.g. 124 and 126);
  - a 1970s live-drummer track (e.g. Chicago);
  - a ~70 BPM song and a ~140 BPM song;
  - a song with clear chord changes you know.
- Settings → Speaker delay → **Calibrate** with the Bluetooth speaker connected, at party volume.

| # | Test | Pass/Fail | Notes |
|---|------|-----------|-------|
| 1 | Two dance tracks within a few BPM beatmix. "Beatmix into …" shows before it starts. The kicks stay locked through all 8 bars, with no flamming. There's no audible pitch change, and the bass swaps cleanly halfway with no doubled bass. | | |
| 2 | The 1970s live-drummer track fades into the next song (the label says "Next:", not "Beatmix into"). | | |
| 3 | A half-time/double-time pair (~70 → ~140 BPM) mixes in time. | | |
| 4 | Skip during a beatmix: both songs fade out quickly, the next song starts cleanly, nothing stays stretched, and there's no silence. | | |
| 5 | Settings → Transitions → **Fades only**: the same dance pair from item 1 now fades. Switch back to Smart and it beatmixes again. | | |
| 6 | Now playing shows Key ("A minor / 8A" style), BPM and "Chord ≈ …". After calibration, the chord changes roughly in time with what you hear (within about half a beat). | | |
| 7 | Calibrate twice with the same speaker: the two results are within ±30 ms. | | |
| 8 | The waveform's played part matches what you hear (check at a big drop or a break). | | |
| 9 | Full analysis of the whole library finishes overnight while charging. | | |
| 10 | The upgrade from v0.1.0 kept the library, playlists and fast analysis (no rescan needed). | | |

## Things to listen for (not pass/fail, but tell me)

- **Stretch quality:** the incoming song is time-stretched with Rubber Band's lighter real-time engine. If vocals or hi-hats sound smeared or phasey during a mix, note the songs. A higher-quality engine is a one-line switch, at about 3× the CPU.
- **Calibration bias:** the tap pad includes the screen's touch delay (typically 20–40 ms). If the beat display feels consistently early or late after calibrating, note which and by roughly how much.

## Plan 3: downbeats and phrases (v0.3.0)

After installing v0.3.0, open the app and start an analysis (now, or overnight while charging). The library progress drops below n/n after the upgrade: those are the songs with a tempo that need their downbeats found.

| # | Check | Pass? | Notes |
|---|-------|-------|-------|
| 1 | Two dance tracks with clear 8-bar intros: the incoming song's "one" lands on the outgoing song's "one", and its intro phrase starts with an outgoing phrase (the mix ends where the outgoing song would start a new 8 bars). | | |
| 2 | A track that starts with a pickup (a beat or two before the first "one") still lands its "one" correctly. | | |
| 3 | Now playing shows "Beat 1/4 … 4/4". After calibration, "Beat 1/4" matches the "one" you hear. | | |
| 4 | A waltz or free-time song shows "Beat —" and still mixes or fades exactly as in Plan 2. | | |
| 5 | The upgrade re-analyses only the songs with a tempo, overnight, and progress reaches n/n. Library, playlists and earlier analysis are kept. | | |
| 6 | Tell me roughly what share of your dance tracks show a beat number vs "Beat —". If many clear four-on-the-floor tracks show "—", the confidence threshold is too strict and I'll retune it. | | |
