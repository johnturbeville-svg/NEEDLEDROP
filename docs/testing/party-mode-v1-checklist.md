# Party Mode v1 — on-device acceptance checklist

Run on the Galaxy Z Fold with the Bluetooth speaker. Mark each line **Pass** or **Fail**; for a fail, note what you saw (and the song if relevant). Failures become bug tasks before Plan 2 starts.

## Install

1. On the phone, open the GitHub Release for `v0.1.0` and download `needledrop-debug.apk`.
2. Open it; allow "Install unknown apps" for your browser when asked.
3. Open Needledrop and go through onboarding.

## Before you start

- Settings → Apps → Needledrop → Battery → **Unrestricted**.
- Put a few test songs where you can find them: Chicago (1976), Dave Matthews, Dua Lipa, a song with a long fade-out, a song with a cold ending, and one deliberately broken file (e.g. rename a `.txt` to `.mp3`).

| # | Test | Pass/Fail | Notes |
|---|------|-----------|-------|
| 1 | Add a phone folder, the microSD and a USB-C stick. Analysis completes and progress is shown. | | |
| 2 | Chicago (1976) → Dave Matthews → Dua Lipa sound equally loud, in Balanced and in Party boost. | | |
| 3 | Fade-out song: next song starts ~1 s into the fade. Cold-ending song: next starts instantly. No song starts with dead air. | | |
| 4 | Every play order works, including Newest 10/20/50/100; artist, album and year pickers; the "No year tag" row shows. | | |
| 5 | Skip, play next, reorder, remove, switch order mid-song — the next transition uses the new next song. | | |
| 6 | A playlist ends → keeps going with similar songs. | | |
| 7 | Volume: 25-step and 100-step modes; hardware keys work unlocked and locked; the cap stops volume going higher. | | |
| 8 | Mute alerts on: a test text makes no sound. Off: the previous mode comes back. | | |
| 9 | Screen locked 30 min in a bag on battery: still playing. | | |
| 10 | Turn the speaker off: playback pauses and does **not** play out of the phone. A phone call pauses it; it resumes after. | | |
| 11 | Unplug the USB stick while a song from it plays: the next song starts, no crash. | | |
| 12 | Fold, unfold and flex mid-song: no interruption. Cover screen shows Up next as a sheet; inner screen shows it side by side. | | |
| 13 | The broken file is skipped without dead air. | | |

## Also please fill in

The dual-output spike results: `docs/spikes/2026-12-dual-output.md` (install `needledrop-spike.apk` from the same CI run). It decides whether DJ Mode can cue in headphones while the speaker plays.
