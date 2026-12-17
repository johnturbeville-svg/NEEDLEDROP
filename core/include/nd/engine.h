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

  void playNow(std::unique_ptr<Decoder> d, double gainDb, const EdgeAnalysis& edges, int64_t token);
  // Replaces any pending next. A null decoder emits TrackFailed(token) then NeedNext.
  void setNext(std::unique_ptr<Decoder> d, double gainDb, const EdgeAnalysis& edges, int64_t token);
  void clearNext();
  void skip();  // 1.5 s fade-out of current; next starts immediately
  void pause();
  void resume();
  void setMasterGain(float linear);
  double positionSec() const;          // position in the current track; 0 when idle
  double nextTransitionAtSec() const;  // in the current track's timeline; -1 when no next is set

  void render(float* outStereo, int frames);  // real-time safe when threaded
  bool pollEvent(EngineEvent& ev);

  struct Impl;

 private:
  std::unique_ptr<Impl> impl_;
};

}  // namespace nd
