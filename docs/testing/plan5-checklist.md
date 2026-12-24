# Party polish (Plan 5) — on-device acceptance checklist

Run on the Galaxy Z Fold with the Bluetooth speaker, **unfolded** and **folded**. Rows 8 and 9 need a second
Bluetooth speaker. Mark each line **Pass** or **Fail**; for a fail, note what you saw and the songs. Failures
become bug tasks before the next plan.

## Install

1. Install the debug APK built from this branch (or its GitHub Release once one exists).
2. Settings → Apps → Needledrop → Battery → **Unrestricted**.
3. Calibrate the speaker delay first (Settings → Speaker delay): rows 14 and 16 depend on it.

## Before you start

- Add to a music folder and let the full analysis finish: an AAC `.m4a` (iTunes purchase or ripped), an ALAC
  `.m4a` (Apple Lossless rip), an `.opus`, an Opus file renamed to `.ogg`, a raw `.aac` (ADTS) file, an HE-AAC file, a song
  under 30 s, a song with embedded cover art, a folder holding `folder.jpg` with untagged songs, a song with
  neither, and a dance track whose BPM shows half or double what you hear.
- Record a short DJ set (DJ Mode → REC → STOP REC) so a recording exists.
- Settings → Skip songs shorter than **45 s** (the default).

| # | Test | Pass/Fail | Notes |
|---|------|-----------|-------|
| 1 | **AAC `.m4a`**: plays; seeking works (in DJ Mode, CUE lands on the cue point); BPM and key show in the library; Party Mode beatmixes into and out of it; it loads on a deck. | | |
| 2 | **ALAC `.m4a`**: same as row 1. | | |
| 3 | **Opus `.opus`**: same as row 1. | | |
| 4 | **Opus saved as `.ogg`**: same as row 1. | | |
| 5 | **`.aac` (ADTS)**: plays and gets a BPM and key. | | |
| 5b | **HE-AAC** (an ADTS `.aac` or `.m4a` saved as HE-AAC / AAC+, e.g. a 48–64 kbps export): plays at the right pitch and speed, its length in the library matches other players, and its BPM is not half the real tempo. | | |
| 6 | The set recording shows in the library and plays when picked by hand. It never comes up in shuffle, keep-going or a DJ deck's auto-load (play a few hours' worth of skips). | | |
| 7 | The under-30 s song never auto-plays with the 45 s setting. Picked by hand, it plays. In a playlist, it plays. | | |
| 8 | EQ: make **Beach** (+6 dB at 60 Hz, Mono on) on speaker 1 and leave speaker 2 on **Flat**. Switching between the speakers loads each one's preset by itself. Switching presets and dragging sliders while music plays never clicks or pops. | | |
| 9 | Record a minute of DJ set on Flat and a minute on Beach: the two recordings sound the same (the EQ is for the room, not the recording). | | |
| 10 | All five bands at +12 dB, volume at 100: louder bass and treble, but no crackle or distortion beyond normal limiting. | | |
| 11 | Covers: the embedded-art song shows its cover; the untagged songs in the `folder.jpg` folder show that picture; the song with neither shows the ♪ placeholder. Changing songs never makes the layout jump. | | |
| 12 | Last call **30 min** with more than 2 minutes left in the song at the end time: the song fades over 30 s, the party ends and Do Not Disturb turns off. | | |
| 13 | Last call timed so 2 minutes or less of the song remain at the end time: the song plays out, no next song starts, the party ends. | | |
| 14 | Last call in DJ Mode mid-blend with a loop running: the loop releases, play/CUE/LOAD lock (LOAD reads "Last call"), the other deck fades away over 30 s. **Cancel last call** unlocks everything. | | |
| 15 | Daylight mode (☀) outdoors in direct sun: every screen is readable, and the folded DJ layout is still usable with the 1.2× text. | | |
| 16 | On the half/double-tempo track in DJ Mode, tap **FIX** → **×2** (or **½**), then **This is the 1** on a bar's first beat: the bar ticks line up with what you hear. Back in Party Mode, it now beatmixes. | | |
| 17 | The fixes from row 16 (and a **Set cue here**) survive Settings → Rescan and a force-stop and restart of the app. **Reset to analysis** brings back the original values. | | |
| 18 | **Start the party** plays at once (shuffling the whole library); **Play order** still offers the other orders. | | |
| 19 | Seek bar: the times under the waveform match the song; drag and lift jumps there with a short blend (a tap jumps too, so a brush of the waveform moves the song); the next beatmix still lands on the phrase; it is greyed out while a mix into the next song plays and during last call; a song whose beats aren't analysed yet still shows a flat bar that seeks. | | |
| 20 | After installing over a build whose songs failed analysis: on first launch, Settings → Fast pass drops the "(N couldn't be read)" note and its done count falls by that many; after the next charge the count climbs back, and only truly broken files show as "couldn't be read". | | |
