// One playing track: decoder + resampler feeding a ring buffer that the audio thread drains.
#pragma once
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

  // Consumer side (audio thread). Real-time safe.
  size_t pull(float* out, size_t frames);
  bool drained() const;
  double positionSec() const;      // source position (what part of the song is playing)
  void setSpeed(double speed);     // stretched voices only: playback speed, pitch preserved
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
