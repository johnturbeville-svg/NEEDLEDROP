// One playing track: decoder + resampler feeding a ring buffer that the audio thread drains.
#pragma once
#include <array>
#include <atomic>
#include <cstdint>
#include <memory>
#include <vector>

#include "nd/analysis.h"
#include "crossover.h"
#include "nd/decoder.h"
#include "nd/transition.h"
#include "ring_buffer.h"

struct SpeexResamplerState_;
namespace RubberBand { class RubberBandStretcher; }

namespace nd {

// Slowest playback speed a stretched voice supports without allocating (beatmix needs >= ~0.94).
constexpr double kMinStretchSpeed = 0.8;

// Pre-stretch source frames at the output rate, kept so loops replay without decoder seeks.
// Allocated on the control thread.
struct VoiceHistory {
  explicit VoiceHistory(size_t frames) : buf(frames * 2, 0.0f), cap(frames) {}
  std::vector<float> buf;
  size_t cap;
};

class Voice {
 public:
  Voice(std::unique_ptr<Decoder> d, int outRate, double gainDb, const EdgeAnalysis& edges, int64_t token,
        double startOffsetSec);
  ~Voice();
  Voice(const Voice&) = delete;
  Voice& operator=(const Voice&) = delete;

  // Producer side (decode thread, or inline in tests). Not real-time safe.
  void fill();

  // Control thread, before the voice is handed to the audio thread: route playback through a
  // key-locked real-time time-stretcher (allocates; primes it so output starts exactly at the start offset).
  void enableStretch();
  bool stretched() const { return rb_ != nullptr; }

  // Loop history. makeHistory allocates (control thread); attachHistory may run on the audio thread when no
  // history is attached yet (nothing is freed there).
  static std::unique_ptr<VoiceHistory> makeHistory(double seconds, int rate);
  void attachHistory(std::unique_ptr<VoiceHistory> h) {
    hist_ = std::move(h);
    histFrom_ = srcRead_;
  }
  void enableHistory(double seconds) { attachHistory(makeHistory(seconds, outRate_)); }
  bool hasHistory() const { return hist_ != nullptr; }

  // Consumer side (audio thread). Real-time safe.
  size_t pull(float* out, size_t frames);
  bool drained() const;
  double positionSec() const;      // source position (what part of the song is playing)
  void setSpeed(double speed);     // stretched voices only: playback speed (pitch kept while key lock is on)
  void setKeyLock(bool on);        // stretched voices only; off = speed changes pitch like vinyl
  bool keyLock() const { return keyLock_; }
  // Repeats [startSec, startSec + lengthSec) of the source; false without history, when the start is older
  // than the history holds, when the loop is longer than the history, or when it already lies behind.
  bool setLoop(double startSec, double lengthSec);
  void clearLoop() { looping_ = false; }  // plays out the current pass, then carries on after the loop end
  bool looping() const { return looping_; }
  double speed() const { return speed_; }
  void setBands(float low, float high) { setEq(low, high, high); }  // beatmix bass swap
  void setEq(float low, float mid, float high) {  // linear band gains 0..2 (0 = kill); switches the crossover in
    low_ = low;
    mid_ = mid;
    high_ = high;
    xo_.activate();
  }

  // Set by the control thread before hand-off: the transition planned into this voice from the song
  // with token afterToken. The audio thread uses it only if that song is still the one playing.
  int64_t plannedAfterToken = -1;
  TransitionPlan plannedPlan;
  BeatGrid grid;  // set by the control thread before hand-off (DJ Mode: bar lengths, sync, loops)
  bool hasGrid = false;

  const EdgeAnalysis& edges() const { return edges_; }
  int64_t token() const { return token_; }
  float gain() const { return gain_; }

 private:
  std::unique_ptr<Decoder> dec_;
  int outRate_;
  float gain_;
  EdgeAnalysis edges_;
  int64_t token_;
  double startOffsetSec_;
  StereoRing ring_;
  SpeexResamplerState_* rs_ = nullptr;
  std::vector<float> in_, out_;
  std::atomic<bool> ended_{false};
  uint64_t pulled_ = 0;  // audio thread only

  size_t pullStretched(float* out, size_t frames);
  size_t readSource(float* out, size_t frames);  // ring or history (audio thread)
  bool sourceDone() const;
  std::unique_ptr<VoiceHistory> hist_;
  int64_t srcRead_ = 0;  // frames taken from the ring so far
  int64_t histFrom_ = 0;  // first source frame the history holds
  int64_t readPos_ = 0;  // next source frame to deliver (< srcRead_ while replaying history)
  int64_t loopStart_ = 0, loopEnd_ = 0;
  bool looping_ = false, keyLock_ = true;
  double fed_ = 0;      // source frames delivered, replays included
  double wrapped_ = 0;  // loop lengths already taken off the heard position
  struct Wrap { double at; int64_t len; };
  std::array<Wrap, 8> wraps_{};  // input-side wraps the output has not reached yet (stretcher latency)
  size_t wrapHead_ = 0, wrapCount_ = 0;
  std::unique_ptr<RubberBand::RubberBandStretcher> rb_;
  std::vector<float> planIn_[2], planOut_[2], tmp_;
  double speed_ = 1.0;
  double srcFrames_ = 0;  // source frames played through the stretcher
  size_t discard_ = 0;    // stretcher start delay still to drop
  bool rbFinal_ = false;
  Crossover xo_;
  float low_ = 1.0f, mid_ = 1.0f, high_ = 1.0f;
};

}  // namespace nd
