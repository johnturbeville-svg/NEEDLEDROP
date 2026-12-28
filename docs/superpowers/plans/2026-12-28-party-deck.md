# Party Deck Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** The main party screen shows two turntables (now / next), a CD-style transport, and an editable Up next list.

**Architecture:** Queue edits gain replace-by-song and play-next-at-a-position (domain). PartyPlayer owns the
15 s lock because it knows engine time, and every queue edit goes through it. The UI is two new composables
(turntables + transport inside PartyScreen, UpNextList replacing QueueScreen) and MainActivity wiring for the
library picker.

**Tech Stack:** Kotlin, Compose Material3, JUnit, Robolectric compose tests.

**Spec:** docs/superpowers/specs/2026-12-28-party-deck-design.md

## Global Constraints
- Lock: `PartyPlayer.NEXT_LOCK_SEC = 15.0`, measured to the start of the mix into the next song (engine time).
- Jumps: 10 s; hold repeats every 400 ms after 500 ms.
- Copy: "NOW PLAYING", "UP NEXT", "Replace", "Locked in", "End the party?", "End party", "Keep playing",
  "Up next", "+ Add", "Show all (N)", "Show fewer", "Replace with this", "Play next",
  "Last song: the party ends after this one".
- No C++ changes. Commits end with the session's Co-Authored-By / Claude-Session lines.

## Review Focus
1. The song changes while the picker is open: Replace must hit the chosen song, not a shifted position (T1 `replaceFollowsTheSongNotThePosition`).
2. The lock engages while the picker is open: the pick is refused (T2 `replacingTheNextSongIsRefusedNearTheMix`).
3. Replacing with a song already queued: no duplicate (T1 `replaceWithASongAlreadyQueuedMovesIt`).
4. The next song is a "keep going" pick: Replace still works (T1 `replaceTheKeepGoingPick`).
5. "+ Add" inside the lock: the locked song stays next, even a keep-going pick (T2 `addingNearTheMixQueuesAfterTheNextSong`).

---

### Task 1: Queue edits (domain)

**Files:** Modify `domain/src/main/kotlin/com/needledrop/domain/PartyQueue.kt`; Test `domain/src/test/kotlin/com/needledrop/domain/PartyQueueTest.kt`

**Interfaces — Produces:**
- `fun replace(oldId: Long, track: Track): Boolean` — the song `oldId` (in upNext, or the keep-going pick
  `peekNext()`) is swapped for `track` in its place; `track` is removed from elsewhere in upNext first; false when
  `oldId` is neither (already played or removed). Clears `similarPeek`, notifies.
- `fun playNext(track: Track, at: Int = 0)` — inserts at upNext index `at` (coerced into range after removing
  `track`). Existing callers keep `at = 0`.

- [ ] Step 1: failing tests (order `ByDateAdded(newestFirst = false)` on `library(20)`: current 1, upNext 2..20):
  - `replaceSwapsInPlace`: `replace(4, track(30))` → true; `upNext.take(4).map{it.id} == [2,3,30,5]`.
  - `replaceFollowsTheSongNotThePosition`: `advance()` then `replace(4, track(30))` → `upNext.take(3) == [3,30,5]`.
  - `replaceWithASongAlreadyQueuedMovesIt`: `replace(4, track(6))` → `upNext.take(4) == [2,3,6,5]`, `6` appears once.
  - `replaceTheKeepGoingPick`: `ShufflePlaylist(1)` advanced until upNext is empty; `val k = peekNext()!!`;
    `replace(k.id, track(30))` → true; `peekNext()?.id == 30`.
  - `replaceOfAGoneSongChangesNothing`: `replace(1, track(30))` (1 is current) → false; upNext unchanged.
  - `playNextAtInsertsThere`: `playNext(track(30), at = 1)` → `upNext.take(3) == [2,30,3]`.
- [ ] Step 2: `./gradlew -q -Pnd.android=false :domain:test --tests '*PartyQueueTest*'` → FAIL (unresolved `replace` / `at`).
- [ ] Step 3: implement both, rebuilding `upNextIds` from `upNext` like `move`/`remove` do.
- [ ] Step 4: same command → PASS. Step 5: commit "Queue: replace a song in place, play next at a position".

### Task 2: The lock and lock-aware edits (player + controller)

**Files:** Modify `app/.../playback/PartyPlayer.kt`, `app/.../playback/PartyController.kt`;
Test `app/src/test/kotlin/com/needledrop/playback/PartyPlayerTest.kt` (FakeEngine: `var nextAt = -1.0` returned by `nextTransitionAtSec()`).

**Interfaces — Consumes:** Task 1. **Produces:**
- `PartyPlayer.nextLocked(): Boolean` = not stopped and (`lastCall` or (`nextTransitionAtSec() >= 0` and
  `nextTransitionAtSec() - positionSec() <= NEXT_LOCK_SEC`)).
- `PartyPlayer.replace(oldId: Long, t: Track): Boolean` — refused (false) when `oldId == queue.peekNext()?.id && nextLocked()`.
- `PartyPlayer.move(from: Int, to: Int): Boolean`, `remove(index: Int): Boolean` — refused when they touch upNext index 0 while locked.
- `PartyPlayer.playNext(t: Track)` — when locked: pin `queue.peekNext()` at upNext index 0 if it is not there, then `queue.playNext(t, at = 1)`; else `queue.playNext(t)`.
- `PartyController`: `replace(oldId, t)`, `move`, `remove`, `playNext` delegate to the player; `nudge(deltaSec: Double)`
  seeks to displayed position + delta (≥ 0), dropped in DJ Mode or while a nudge is loading; `stop()` (party active,
  not DJ) cancels the last-call timer and ends the party exactly like `endLastCall()`.
- `PartyUiState.nextLocked: Boolean`, `PartyUiState.lastCall: Boolean`, set in `publish()`.

- [ ] Step 1: failing tests (party started, `engine.position = 100.0`):
  - `nextLocksFifteenSecondsBeforeTheMix`: `nextAt = 116.0` → unlocked; `nextAt = 115.0` → locked; `nextAt = -1.0` → unlocked; `lastCall = true` → locked.
  - `replacingTheNextSongIsRefusedNearTheMix`: locked, `replace(next.id, x)` → false, `peekNext()` unchanged; replacing upNext[2] → true.
  - `movingIntoTheNextSlotIsRefusedNearTheMix`: locked, `move(1, 0)` → false; `move(2, 1)` → true.
  - `addingNearTheMixQueuesAfterTheNextSong`: locked, `playNext(x)` → `peekNext()` unchanged and `upNext[1] == x`;
    same with an exhausted order (next is a keep-going pick) → that pick stays next.
- [ ] Step 2: `./gradlew -q :app:testDebugUnitTest --tests '*PartyPlayerTest*'` → FAIL (unresolved).
- [ ] Step 3: implement player methods, then controller delegation, `nudge`, `stop`, and the two state fields.
- [ ] Step 4: same command → PASS. Step 5: commit "Lock the next song 15 s before its mix; stop and nudge".

### Task 3: Turntables and transport (PartyScreen)

**Files:** Modify `app/.../ui/PartyScreen.kt`, `app/.../ui/PartyUiLogic.kt`; Test new `app/src/test/kotlin/com/needledrop/ui/PartyScreenTest.kt`, `PartyUiLogicTest.kt`.

**Interfaces — Consumes:** Task 2 state fields. **Produces:** `PartyScreen` loses `onQueue`; gains
`onNudge: (Double) -> Unit = {}`, `onStop: () -> Unit = {}`, `onReplaceNext: () -> Unit = {}`,
`queue: (@Composable (Modifier) -> Unit)? = null` (rendered with `weight(1f)` under the transport; a weighted
Spacer when null). `PartyUiLogic.mixLabel(secondsToNext: Double?, kind: Int): String` replaces `nextLabel`
(delete it and its two tests).

- Layout when playing: Row of two `Turntable` cards (label, `CoverArt(track, 96.dp)`, title ≤ 2 lines, artist 1 line,
  footer) → SeekWave → music info → transport → queue slot → volume → Play order / DJ.
- Right card footer: `mixLabel` (2 → "Beatmix in m:ss", 1 → "Fade in m:ss", 0 → "Starts in m:ss", null → ""),
  "Replace" (enabled when `!nextLocked && next != null`), "Locked in" when locked and not last call. In last call
  the card shows no song and "Last song: the party ends after this one".
- Transport: ⏪10, play/pause (72 dp), 10⏩, ⏭, ⏹ with content descriptions "Back 10 seconds", "Forward 10 seconds",
  "Skip to the next song", "Stop the party". ⏪/⏩ enabled when `seekable`; hold repeats via a pressed-state
  LaunchedEffect (500 ms, then every 400 ms), and the click at release does not add a jump after repeats.
  ⏹ opens an AlertDialog: "End the party?" / "End party" / "Keep playing".
- CoverArt placeholder: a drawn record (dark disc, grooves, label, spindle hole) instead of "♪".

- [ ] Step 1: failing tests: `turntablesShowNowAndNext`, `replaceIsLockedNearTheMix` (disabled + "Locked in"; enabled → click calls `onReplaceNext`),
  `stopAsksFirst` (no call until "End party"), `tapJumpsTenSeconds` (−10.0 / +10.0), `holdKeepsJumping`
  (down, `mainClock.advanceTimeBy(1000)` → 2 calls; up → still 2), `jumpsOffWhenNotSeekable`,
  `lastCallShowsNoNextSong`; `mixLabelNamesTheMix` in PartyUiLogicTest.
- [ ] Step 2: `./gradlew -q :app:testDebugUnitTest --tests '*PartyScreenTest*' --tests '*PartyUiLogicTest*'` → FAIL.
- [ ] Step 3: implement. Step 4: same command → PASS. Step 5: commit "Party screen: turntables and transport".

### Task 4: Up next list and picker wiring

**Files:** Create `app/.../ui/UpNextList.kt`; Delete `app/.../ui/QueueScreen.kt`; Modify `app/.../ui/MainActivity.kt`;
Test new `app/src/test/kotlin/com/needledrop/ui/UpNextListTest.kt`.

**Interfaces — Consumes:** Tasks 2–3. **Produces:**
`UpNextList(upNext: List<Track>, nextLocked: Boolean, onAdd: () -> Unit, onMove: (Int, Int) -> Unit, onRemove: (Int) -> Unit, onReplace: (Track) -> Unit, onSave: (String) -> Unit, modifier: Modifier = Modifier, collapsible: Boolean = true)`.
Rows are `upNext.drop(1)` (upNext[0] is on the right turntable); callbacks use upNext indices. Buttons per row with
descriptions "Move <title> up/down", "Replace <title>", "Remove <title>"; ↑ on the top row disabled when locked; ↓ on
the last row disabled. Collapsed: 5 rows plus "Show all (N)"/"Show fewer" when more; expanded or not collapsible:
all rows, then the save-as-playlist field. Empty: "Nothing else queued: the party keeps going with similar songs."
MainActivity: a `pick` state (label + action) shows `LibraryScreen` (Back cancels); "+ Add" → "Play next" →
`playNext`; Replace (turntable or row) → "Replace with this" → `replace(old.id, it)`. Compact: list in PartyScreen's
`queue` slot; wide: right pane `collapsible = false`. Remove `showQueue` and its sheet.

- [ ] Step 1: failing tests: `showsFiveAfterTheNextThenAll` (8 songs: T0 hidden, T1–T5 shown, T6 hidden; "Show all (7)" → T6, T7),
  `rowButtonsUseQueuePositions` (T2: up → (2,1), down → (2,3), replace → T2, remove → 2),
  `topRowCannotBecomeNextWhenLocked`, `addOpensThePicker`, `sidePaneShowsEverythingAndSave`.
- [ ] Step 2: `./gradlew -q :app:testDebugUnitTest --tests '*UpNextListTest*'` → FAIL.
- [ ] Step 3: implement + wire. Step 4: same command → PASS, then `./gradlew -q :app:assembleDebug` → BUILD OK.
- [ ] Step 5: commit "Up next on the party screen: reorder, replace, add".

### Task 5: Device checklist and full check

- [ ] Add rows 21–24 to `docs/testing/plan5-checklist.md`: turntables + art/record; ⏪/⏩ tap and hold; Stop confirm then Start
  reshuffles (also with a last call set); Replace next / row replace / lock in the last 15 s before the mix.
- [ ] Run `./gradlew -q -Pnd.android=false :domain:test && ./gradlew -q :app:testDebugUnitTest :app:lintDebug :app:assembleDebug` → all pass, lint clean.
- [ ] Commit "Checklist rows for the party deck".
