// One playing track: decoder + resampler feeding a ring buffer that the audio thread drains.
#pragma once
#include <atomic>
#include <cstdint>
#include <memory>
#include <vector>

#include "nd/analysis.h"
#include "nd/decoder.h"
#include "ring_buffer.h"

struct SpeexResamplerState_;

namespace nd {

class Voice {
 public:
  Voice(std::unique_ptr<Decoder> d, int outRate, double gainDb, const EdgeAnalysis& edges, int64_t token,
        double startOffsetSec);
  ~Voice();
  Voice(const Voice&) = delete;
  Voice& operator=(const Voice&) = delete;

  // Producer side (decode thread, or inline in tests). Not real-time safe.
  void fill();

  // Consumer side (audio thread). Real-time safe.
  size_t pull(float* out, size_t frames);
  bool drained() const { return ended_.load(std::memory_order_acquire) && ring_.readable() == 0; }
  double positionSec() const { return startOffsetSec_ + static_cast<double>(pulled_) / outRate_; }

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
};

}  // namespace nd
