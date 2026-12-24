# DJ Mode (Plan 4a) — on-device acceptance checklist

Run on the Galaxy Z Fold with the Bluetooth speaker, **unfolded** (inner screen, landscape) and **folded**
(cover screen, portrait). Repeat the ★ rows on one ordinary phone (portrait). Mark each line **Pass** or
**Fail**; for a fail, note what you saw and the songs. Failures become bug tasks before Plan 4b.

## Install

1. Install the debug APK built from this branch (or its GitHub Release once one exists).
2. Settings → Apps → Needledrop → Battery → **Unrestricted**.
3. Calibrate the speaker delay first (Settings → Speaker delay) — every "by eye" row depends on it.

## Before you start

- Have fully analysed songs (Settings shows the full analysis done): two house/pop tracks within ~4 BPM of
  each other, one track 10–15 BPM away, one with a confident downbeat, one with no steady beat (ambient or
  rubato), and one with a long fade-out.
- Start a party and let it play into the second song.

| # | Test | Pass/Fail | Notes |
|---|------|-----------|-------|
| 1 ★ | Tap **DJ**. The song keeps playing with **no click, gap or level change**; deck A shows it as LIVE and deck B loads the party's next song. Tap DJ in the middle of an automatic blend: the screen says it is waiting, then the decks appear when the blend ends, still with no gap. | | |
| 2 ★ | On deck B: **Play**, raise B's volume and move the crossfader to the middle. Line up B's beat ticks with A's by eye using pitch and the bend buttons, then ride B in by ear with its LOW killed. Ticks that line up on screen sound together through the speaker. | | |
| 3 | Deck A (the party's song) has pitch, bend, key lock and Sync greyed out; its volume, EQ and loops work. | | |
| 4 | Key lock on: moving pitch to +8% speeds the song up without raising its key. Key lock off: the key rises with the speed, like a record. Switching key lock mid-song makes no click. | | |
| 5 | Bend − / + slow down / speed up only while held, and stop exactly on release. Pitch range ±8 and ±16 both reach their ends; the BPM shown follows. | | |
| 6 | Loops 4, 8 and 16: each starts on the beat and repeats without a click; tapping the lit loop releases it and the song carries on from where the loop ended. A loop never starts in the wrong place after a long play. | | |
| 7 | **Sync** on a playing deck: tempo matches and the beats pull into line within a few seconds. Sync on a **stopped** deck, then Play: it starts on the other deck's bar. Sync on the gridless song does nothing. | | |
| 8 | Test ride: bring B up for a few seconds and back down. B keeps its song (not cleared). Bar cut: drop A out for a bar and back in. A keeps its song. | | |
| 9 | Fade A out with its volume and leave it down: after about 8 bars A clears and loads the next queue song. The queue's "now playing" follows the live deck. | | |
| 10 ★ | **LOAD** on a stopped deck → library: search, sort by BPM and by key, pick a song. It loads on that deck, and back in Party Mode it is the next song with the displaced one after it. LOAD is disabled while that deck plays. | | |
| 11 ★ | Leave the live song alone near its end with the other deck silent: a banner counts "Auto-mixing in … s" from ~40 s left. Touch a fader: it disappears. Wait 30 s without touching: it comes back. Touch again and keep away: in the last 10 s the app performs Auto anyway and the party mixes in the next song. The music never stops. | | |
| 12 ★ | **AUTO** mid-blend (both decks audible): the live (louder) deck carries on as the party song, the other fades out over ~1.5 s, no gap. The screen returns to Party; the next transition is planned from the live song. | | |
| 13 | Turn the speaker off during DJ Mode: everything pauses and nothing plays from the phone. Speaker back on and play: both decks resume where they were. A phone call pauses and resumes the same way. | | |
| 14 ★ | **● REC** for 10 minutes, including an Auto. The Party screen shows "● REC m:ss · Stop" after Auto. Stop: the file "Needledrop yyyy-mm-dd hh.mm.m4a" is in Music/Needledrop/Recordings, plays in another music app, sounds like the speaker did, and has no gap notice. | | |
| 15 | Recording while the phone is busy (open the camera for a minute, come back): if the recording fell behind, the gap notice shows; the party itself never stutters. | | |
| 16 ★ | Every control hit with a thumb at arm's length, standing: play, cue, load, sync, bend, key lock, loops, EQ kills, faders, crossfader, AUTO, REC. None needs a second try. A back swipe on the DJ screen does nothing. | | |
| 17 | TalkBack on: every control is announced with its deck ("Play deck B", "Kill LOW, deck A", "Crossfader"). | | |
| 18 | Fold/unfold during DJ Mode: no interruption; the inner screen shows both decks' controls side by side, the cover screen shows one deck at a time (swipe or tap Deck A/B). | | |
| 19 | 20 minutes of DJ Mode on battery with the screen on: no stutter, no dropout, phone not hot. | | |
| 20 | Light a loop on the live deck and press **AUTO**: the loop releases, the song carries on and the party mixes out of it as usual. A 16-beat loop in the last few seconds of a song is refused (stays unlit). | | |
| 21 ★ | Ordinary phone turned to landscape in DJ Mode: the one-deck-at-a-time layout scrolls; nothing is cut off. Pause from the notification: the DJ screen shows "Paused · tap to resume" and the waveforms stop. | | |
| 22 | Party Mode, after this update: one beatmix between two dance tracks sounds as before (the EQ crossover changed underneath it). | | |
