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
#include "nd/transition.h"

namespace nd {

class Voice;

struct EngineEvent {
  enum Type { TrackStarted, NeedNext, TrackFailed, QueueEmpty } type;
  int64_t token;
};

// Two-voice party engine. Control methods are called from one control thread;
// render() from the audio thread. threaded=false decodes inline in render() (tests only).
class Engine {
 public:
  explicit Engine(int outputSampleRate, bool threaded = true);
  ~Engine();
  Engine(const Engine&) = delete;
  Engine& operator=(const Engine&) = delete;

  void playNow(std::unique_ptr<Decoder> d, double gainDb, const TrackTiming& timing, int64_t token);
  // Replaces any pending next. A null decoder emits TrackFailed(token) then NeedNext.
  // The transition (cold / fade / beatmix) is planned here from the current and next timings.
  void setNext(std::unique_ptr<Decoder> d, double gainDb, const TrackTiming& timing, int64_t token);
  // Plan 1 overloads: no beat information (never beatmix).
  void playNow(std::unique_ptr<Decoder> d, double gainDb, const EdgeAnalysis& edges, int64_t token);
  void setNext(std::unique_ptr<Decoder> d, double gainDb, const EdgeAnalysis& edges, int64_t token);
  void setBeatmixAllowed(bool allowed);  // applies to transitions planned from now on
  void clearNext();
  void skip();  // 1.5 s fade-out of current; next starts immediately
  void pause();
  void resume();
  void setMasterGain(float linear);
  double positionSec() const;          // position in the current track; 0 when idle
  double nextTransitionAtSec() const;  // in the current track's timeline; -1 when no next is set
  int nextTransitionKind() const;      // 0 cold, 1 fade, 2 beatmix; -1 when no next is set
  size_t liveVoiceCount() const;       // voices not yet freed (diagnostics/tests)

  // Latency calibration: clicks over silence (music holds its place) until stopClicks().
  void startClicks(double bpm);
  void stopClicks();
  // Output-frame index of each click rendered since startClicks, oldest first; returns how many were written.
  int clickFrames(int64_t* out, int max);
  int64_t framesRendered() const;  // total output frames rendered (audio clock)
  // Set recording: the final output (after the limiter) is copied into a 4 s ring the control side drains.
  // A full ring drops audio from the recording, never blocks the audio thread.
  void startRecording();
  void stopRecording();
  int recordedFrames(float* outStereo, int maxFrames);  // drains up to maxFrames; returns how many
  int64_t recordDroppedFrames() const;                  // since startRecording

  void render(float* outStereo, int frames);  // real-time safe when threaded
  bool pollEvent(EngineEvent& ev);

  struct Impl;

 private:
  std::unique_ptr<Impl> impl_;
};

}  // namespace nd
