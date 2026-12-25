#include "voice.h"

#include <algorithm>
#include <cmath>

#include "speex_resampler.h"

namespace nd {
namespace {
constexpr size_t kChunk = 1024;
constexpr double kRingSec = 2.0;
}  // namespace

Voice::Voice(std::unique_ptr<Decoder> d, int outRate, double gainDb, const EdgeAnalysis& edges, int64_t token,
             double startOffsetSec)
    : dec_(std::move(d)),
      outRate_(outRate),
      gain_(static_cast<float>(std::pow(10.0, gainDb / 20.0))),
      edges_(edges),
      token_(token),
      startOffsetSec_(std::max(0.0, startOffsetSec)),
      ring_(static_cast<size_t>(kRingSec * outRate)),
      in_(kChunk * 2) {
  const int inRate = dec_->sampleRate();
  if (inRate != outRate) {
    int err = 0;
    rs_ = speex_resampler_init(2, static_cast<spx_uint32_t>(inRate), static_cast<spx_uint32_t>(outRate), 5, &err);
    speex_resampler_skip_zeros(rs_);
    out_.resize((kChunk * static_cast<size_t>(outRate) / static_cast<size_t>(inRate) + 64) * 2);
  }
  const auto startFrame = static_cast<int64_t>(startOffsetSec_ * inRate);
  if (startFrame > 0 && !dec_->seekToFrame(startFrame)) {
    // fall back to reading and discarding
    int64_t left = startFrame;
    while (left > 0) {
      const int64_t n = dec_->read(in_.data(), std::min<int64_t>(left, kChunk));
      if (n <= 0) break;
      left -= n;
    }
  }
}

Voice::~Voice() {
  if (rs_) speex_resampler_destroy(rs_);
}

void Voice::fill() {
  while (!ended_.load(std::memory_order_relaxed)) {
    const size_t room = ring_.writable();
    const size_t needOut = rs_ ? out_.size() / 2 : kChunk;
    if (room < needOut) return;
    const int64_t n = dec_->read(in_.data(), kChunk);
    if (n <= 0) {  // end of file or read error: either way the track ends here
      ended_.store(true, std::memory_order_release);
      return;
    }
    if (!rs_) {
      ring_.write(in_.data(), static_cast<size_t>(n));
      continue;
    }
    spx_uint32_t inLen = static_cast<spx_uint32_t>(n);
    spx_uint32_t outLen = static_cast<spx_uint32_t>(out_.size() / 2);
    speex_resampler_process_interleaved_float(rs_, in_.data(), &inLen, out_.data(), &outLen);
    ring_.write(out_.data(), outLen);
  }
}

size_t Voice::pull(float* out, size_t frames) {
  const size_t n = ring_.read(out, frames);
  for (size_t i = 0; i < n * 2; ++i) out[i] *= gain_;
  pulled_ += n;
  return n;
}

}  // namespace nd
