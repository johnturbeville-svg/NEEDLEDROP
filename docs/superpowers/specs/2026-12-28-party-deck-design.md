# Party deck: turntables, transport and an editable queue (short design)

## Intent
Run the party at a glance from the main screen: what is playing, what is next, and change the queue fast,
with the transport a CD-player DJ expects. Approved by the owner on 2026-12-28.

## What the owner decided
- The **main party screen** gets the layout. DJ Mode stays the hands-on two-deck mixer, unchanged.
- Two turntables at the top: **left = playing now, right = up next**, each with cover art, title and artist.
  A song without art shows a record graphic.
- The right turntable has **Replace**. It locks 15 s before the mix into that song starts.
- Transport: **⏪ 10 s, play/pause, 10 s ⏩, Skip, Stop**. A tap jumps 10 s; holding keeps jumping.
  Stop asks "End the party?" first.
- Below: **Up next**, the five songs after the next one. **Show all** expands the list in place and scrolls.
  Each row has **↑ ↓ ⇄ (replace) ✕**. Replace opens the library; the picked song takes that exact spot and
  the old one drops out. (Replace targets the song, not its position, so a song change while picking
  cannot replace the wrong one.)

## Approaches
- **A. Main party screen (picked):** the layout fits Party Mode, where one song plays and one waits.
- B. Replace DJ Mode: loses faders, cue, sync and loops; its decks swap roles at every mix, so
  "left = now" does not hold.
- C. Both: two versions of one idea to maintain, and the same DJ Mode mismatch.

## My calls (builder)
- ⏪/⏩ are seeks (the seek bar's short blend), so holding sounds like a CD player's search.
  Hold repeats every 0.4 s after 0.5 s. A jump asked for while one is still loading is dropped.
  They follow the seek bar's rules: off during a mix between songs, last call and DJ Mode.
- The 15 s lock covers everything that would change the next song: Replace on the right turntable
  and ↑ on the top row. A replace picked after the lock engaged is refused, and changes nothing. "+ Add" (play next) puts the song after the next one instead.
- "+ Add" on the Up next header opens the library and replaces the old "find a song to play next" search.
  "Save as playlist" moves to the end of the expanded list. The separate Up next button and sheet go away;
  on the unfolded screen the right pane shows the full list.
- Stop ends the party the way last call does (alerts back on, audio focus released, recording stopped)
  and cancels a pending last call. Start then begins a fresh shuffle.
- When the play order has run out, the "keep going" pick shows on the right turntable and can be replaced;
  the list is empty then.

## Non-goals
DJ Mode layout, spinning records, drag to reorder, row numbers.

## Anti-goal
A queue change that leaves the next mix with nothing loaded (a cold cut): hence the lock.
