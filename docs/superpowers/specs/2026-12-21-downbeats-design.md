# Downbeats and phrases: design (Plan 3)

Owner approved this design on 2026-12-21 ("run with it"). It builds on Plan 2 (`docs/superpowers/plans/2026-12-17-plan2-beatmix.md`), on branch `plan3-downbeats` stacked on `plan2-beatmix`.

## Intent

A beatmix should sound like a DJ did it: the incoming song's "one" lands on the outgoing song's "one", and where the music allows, its 8-bar phrases line up too. The owner was a club and radio DJ and will hear a bar landing mid-phrase.

Today the planner treats every 4th beat after the first detected beat as a bar line (`core/src/transition.cpp`, `barAtOrAfter` and the mix-end calculation). That first beat is wherever the beat tracker started, so it is a real downbeat only about 1 time in 4. The final Plan 2 review flagged this (finding #5).

## Goals

- Detect each song's downbeat phase (which beat of 4 is the "one") with a confidence.
- When both songs' downbeats are confident, the mix starts on a bar line of the outgoing song, and the incoming song enters on its own bar line.
- Phrase alignment, approximated: count 8-bar (32-beat) blocks from the first confident downbeat. The mix ends on an outgoing phrase boundary and the incoming song enters on a phrase boundary, when the counting fits the song (see Rules).
- The now-playing screen shows the beat within the bar (1-2-3-4), latency-corrected, so the owner can check by ear.

## Non-goals

- Time signatures other than 4/4 (3/4 and 6/8 songs get a low confidence and fall back as below).
- Detecting real song sections (verse/chorus) from audio.
- Changing mix length, the bass swap, the tempo rules or the fade rules from Plan 2.

## Anti-goals

- **No trainwrecks**, as in spec §4. Downbeat uncertainty must never turn a good beat-aligned mix into a bad one. Low confidence means falling back to today's beat-aligned beatmix, not to a fade. A mid-bar entry is untidy, not a trainwreck.
- No new library: qm-dsp is already vendored. Its `DownBeat` class is not in our vendored subset yet; the plan adds `dsp/tempotracking/DownBeat.{h,cpp}` (and anything it needs that's missing) from the same pinned tag (`qm-vamp-plugins-v1.8.0`, GPLv2+), and updates `core/third_party/README.md`.

## Approaches considered

1. **qm-dsp `DownBeat` (chosen).** It comes from the library we already ship (one more file to vendor). It decimates the audio, measures the spectral change across each beat, and picks which of the 4 beat positions in a bar shows the most change, as one phase for the whole song. Confidence comes from how far the winning phase's score beats the runner-up. It uses the beat positions we already compute. Cost: one more pass over audio we already decode in the full analysis.
2. **Own low-frequency onset vote:** score each bar phase by kick/bass energy on the beat. Simple, but it is new code to tune, and it is weak on songs whose bar starts are marked by harmony, not kick.
3. **A learned downbeat model (e.g. madmom-style networks):** most accurate, but it means a new heavy dependency and runtime, against the project's small-native-core design. Rejected.

## Rules (decided)

- **Analysis.** The full pass adds `downbeatPhase` (0..3, which grid beat is the first "one") and `downbeatConfidence` (0..1), computed only when the song has a beat grid. A song with no grid gets phase −1 and confidence 0.
- **Confident** means confidence ≥ a threshold that the plan fixes from test signals (the builder's call, documented with its reasoning).
- **Planner** (`planTransition`):
  - Both confident: the bar lines are `firstBeat + (phase + 4k) × beat`. The mix end is the last outgoing bar line at or before the outro, as today but with the true phase. The incoming entry point is its first bar line at or after its leading silence.
  - Phrases: when both are confident, prefer an outgoing mix end on a phrase boundary (a multiple of 32 beats from the first downbeat), and an incoming entry on a phrase boundary, if that keeps the mix inside the outro rules and the incoming song long enough. Otherwise use plain bar alignment.
  - Either song not confident: today's behaviour (beat-aligned, first grid beat as phase 0).
  - Never worse than Plan 2: same mix lengths (32, then 16 beats), and the same fade fallback rules.
- **Database:** Room v3 adds the two columns to `music_analysis`. The migration keeps all existing rows and marks them for a downbeat-only top-up, so the library isn't fully re-analysed from scratch where that can be avoided. If a top-up has to re-decode the file anyway, that is the builder's call.
- **Display:** the now-playing line gains "Beat 3/4" (or "—" when not confident), driven by the latency-corrected position.
- **Engine:** unchanged. Planning already happens on the control thread, and the audio thread just follows the plan.

## Builder's calls (made after the design review; owner can override)

1. **Beat positions fed to `DownBeat`:** the tracker's actual beats (kept internally by the analysis), not ones regenerated from the fitted grid. The phase stored is then the grid beat nearest the first detected downbeat, mod 4.
2. **Half/double-time pairs:** each song's bar is 4 of its own grid beats. The rule is that the incoming song's downbeat lands on an outgoing downbeat. With a 70-vs-140 BPM fold, an incoming bar then spans two outgoing bars, which is musically right.
3. **Phrases** (corrected while planning):
   - The incoming song enters on its first "one" after its leading silence, which is normally the start of its intro phrase. It never jumps ahead to a later phrase, because that would skip a whole intro phrase.
   - The outgoing mix end moves to a phrase boundary when one is at most 32 beats earlier and leaves room for the same mix length. A 32-beat mix that ends on a phrase boundary also starts on one, so the incoming intro phrase lines up with an outgoing phrase.
   - Phrase preference never shortens the mix (32 beats stays 32).
4. **Upgrade (v2→v3):** the new columns are nullable; NULL means "downbeat not analysed yet". Those songs are re-run through the normal full analysis (re-decoded), so the results match a fresh pass. The full-analysis queue picks up rows with a NULL downbeat after songs with no full analysis at all.
5. **Beat display:** computed in Kotlin from the current song's stored grid and phase and the latency-corrected source position (the engine reports source time, so stretching doesn't matter). It follows whichever song is "current", which switches to the incoming song when the engine reports it started. No new engine accessors.

## Constraints

- Everything from Plans 1 and 2 still holds: GPLv3, local files only, minSdk 29, C++17 with `-Werror` on our sources, no allocation or locks on the audio thread, and the commit trailer.
- The downbeat pass runs in the full-analysis worker, under the same 20-minute and memory limits.

## Left to the builder

- The confidence formula and threshold (from qm-dsp's per-beat spectral-difference scores), and the decimation factor.
- Test signals. Synthetic bars with an accented "one" (louder or harmonically different first beat), a song that starts on beat 3, a 3/4 waltz (must come out not confident), noise (no grid, so no downbeat), and planner cases for confident, not confident and phrase-fit versus no-fit.
- An on-device checklist addition: owner-picked dance pairs where the "one" lands together.
