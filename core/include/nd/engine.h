#pragma once
#include <atomic>
#include <condition_variable>
#include <cstdint>
#include <deque>
#include <memory>
#include <mutex>
#include <thread>
#include <vector>

#include "nd/analysis.h"
#include "nd/decoder.h"
#include "nd/gain.h"
#include "nd/speaker_eq.h"
#include "nd/transition.h"

namespace nd {

class Voice;

struct EngineEvent {
  enum Type { TrackStarted, NeedNext, TrackFailed, QueueEmpty, DeckDone, DjEntered, DjExited } type;
  int64_t token;
};

struct DeckStatus {
  int64_t token = -1;  // -1 = empty deck
  double positionSec = 0, speed = 1;
  double gain = 0;  // effective gain: fader^2 x crossfader (EQ not counted)
  bool playing = false, live = false, everLive = false;
  bool stretched = false;  // pitch, bend, key lock and sync apply (false for the song taken from the party)
  int loopBeats = 0;
};
struct DjStatus {
  int mode = 0;  // 0 party, 1 entering (waiting for an auto-mix to finish), 2 DJ
  DeckStatus deck[2];
};

// Two-voice party engine. Control methods are called from one control thread;
// render() from the audio thread. threaded=false decodes inline in render() (tests only).
class Engine {
 public:
  explicit Engine(int outputSampleRate, bool threaded = true);
  ~Engine();
  Engine(const Engine&) = delete;
  Engine& operator=(const Engine&) = delete;

  // startSec >= 0 starts there (a seek) instead of at the leading silence; timing still plans the next mix.
  void playNow(std::unique_ptr<Decoder> d, double gainDb, const TrackTiming& timing, int64_t token, double startSec = -1.0);
  // Replaces any pending next. A null decoder emits TrackFailed(token) then NeedNext.
  // The transition (cold / fade / beatmix) is planned here from the current and next timings.
  void setNext(std::unique_ptr<Decoder> d, double gainDb, const TrackTiming& timing, int64_t token);
  // Plan 1 overloads: no beat information (never beatmix).
  void playNow(std::unique_ptr<Decoder> d, double gainDb, const EdgeAnalysis& edges, int64_t token, double startSec = -1.0);
  void setNext(std::unique_ptr<Decoder> d, double gainDb, const EdgeAnalysis& edges, int64_t token);
  void setBeatmixAllowed(bool allowed);  // applies to transitions planned from now on
  void clearNext();
  void dropAll();  // drops every song at once, no fade: the party is over
  void skip();  // 1.5 s fade-out of current; next starts immediately
  void pause();
  void resume();
  void setMasterGain(float linear);
  // Output path only (the set recording stays clean). Lock-free; changes glide over ~50 ms.
  void setSpeakerEq(const float gainsDb[kEqBands], bool mono);
  // Last call: the whole output and the recording fade to silence over `seconds`, then hold at 0.
  void lastCallFade(double seconds);
  void cancelLastCallFade();  // back to full level within 1 s
  double positionSec() const;          // position in the current track; 0 when idle
  double nextTransitionAtSec() const;  // in the current track's timeline; -1 when no next is set
  bool mixing() const;                 // true while an outgoing song is still audible (a mix or a fade-out)
  int nextTransitionKind() const;      // 0 cold, 1 fade, 2 beatmix; -1 when no next is set
  size_t liveVoiceCount() const;       // voices not yet freed (diagnostics/tests)

  // Latency calibration: clicks over silence (music holds its place) until stopClicks().
  void startClicks(double bpm);
  void stopClicks();
  // Output-frame index of each click rendered since startClicks, oldest first; returns how many were written.
  int clickFrames(int64_t* out, int max);
  int64_t framesRendered() const;  // total output frames rendered (audio clock)
  // Set recording: the clean mix (after the last-call fade, before speaker EQ / mono / volume) goes through its
  // own limiter into a 4 s ring the control side drains.
  // A full ring drops audio from the recording, never blocks the audio thread.
  void startRecording();
  void stopRecording();
  int recordedFrames(float* outStereo, int maxFrames);  // drains up to maxFrames; returns how many
  int64_t recordDroppedFrames() const;                  // since startRecording

  // DJ Mode. Entering moves the playing song onto deck A with no gap (after an auto-mix in progress) and
  // retires the party's next; on entry deck A's fader is up, deck B's down, the crossfader on A, EQ flat.
  // While in DJ Mode, playNow / setNext / skip / clearNext do nothing (their voice is retired).
  void enterDj();
  // Auto: over 1.5 s the live deck glides to full gain and flat EQ and the other deck fades out; then the
  // live deck becomes the party's current song and DjExited(token) is emitted (DjExited(-1) then
  // QueueEmpty(0) when no deck has a song).
  void exitDj();
  // A null decoder emits TrackFailed(token) only. Loading onto a playing audible deck fades the old song.
  void djLoad(int deck, std::unique_ptr<Decoder> d, double gainDb, const TrackTiming& t, int64_t token,
              double startSec);
  void djPlay(int deck, bool playing);
  // Parameters: lock-free, never queued, read by the audio thread every block.
  void djSetFader(int deck, float level01);
  void djSetCrossfader(float x01);
  void djSetEq(int deck, float low, float mid, float high);  // linear 0..2 (0 = kill)
  void djSetPitch(int deck, double ratio);                   // clamped to [0.84, 1.16]
  void djBend(int deck, int dir);                            // -1, 0, +1: speed x (1 + dir * 0.04)
  void djSetKeyLock(int deck, bool on);
  // Loop of 0 (off), 4, 8 or 16 beats from the nearest beat (the next one if the nearest is older than the
  // deck's 20 s history); while looping, a new size keeps the loop's start when it can. No-op without a grid.
  void djSetLoop(int deck, int beats);
  // Matches the deck's tempo to the other deck's effective tempo (clamped to the pitch range) and its beats
  // (bars when both downbeats are confident): a playing deck bends at 4% until aligned; a stopped deck starts
  // on the other deck's matching beat (bar) when next played. No-op without both grids or on the taken song.
  void djSync(int deck);
  // The DJ fixed the song's beat grid: bars, loops and sync follow it from now on (the song keeps playing).
  void djSetGrid(int deck, const BeatGrid& g);
  DjStatus djStatus() const;  // snapshot published once per render block

  void render(float* outStereo, int frames);  // real-time safe when threaded
  bool pollEvent(EngineEvent& ev);

  struct Impl;

 private:
  std::unique_ptr<Impl> impl_;
};

}  // namespace nd
