#include "voice.h"

#include <algorithm>
#include <cmath>

#include "rubberband/RubberBandStretcher.h"
#include "speex_resampler.h"

namespace nd {
namespace {
constexpr size_t kChunk = 1024;
constexpr double kRingSec = 2.0;
constexpr size_t kStretchChunk = 4096;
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
      in_(kChunk * 2),
      xo_(outRate) {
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

void Voice::enableStretch() {
  using RB = RubberBand::RubberBandStretcher;
  rb_ = std::make_unique<RB>(static_cast<size_t>(outRate_), 2,
                             RB::OptionProcessRealTime | RB::OptionEngineFaster | RB::OptionChannelsTogether, 1.0);
  rb_->setMaxProcessSize(kStretchChunk);
  // Rubber Band (R2 real-time) grows its output buffers whenever the time ratio exceeds any earlier one.
  // Visit the slowest speed we may ever ask for here, on the control thread, so the audio thread never allocates.
  rb_->setTimeRatio(1.0 / kMinStretchSpeed);
  rb_->setTimeRatio(1.0);
  for (auto& v : planIn_) v.assign(kStretchChunk, 0.0f);
  for (auto& v : planOut_) v.assign(kStretchChunk, 0.0f);
  tmp_.assign(kStretchChunk * 2, 0.0f);
  // Prime with the preferred silent pad; the matching start delay is dropped from the output, so the
  // first frame heard is exactly the start offset.
  size_t pad = rb_->getPreferredStartPad();
  const float* in[2] = {planIn_[0].data(), planIn_[1].data()};
  while (pad > 0) {
    const size_t n = std::min(pad, kStretchChunk);
    rb_->process(in, n, false);
    pad -= n;
  }
  discard_ = rb_->getStartDelay();
}

void Voice::setSpeed(double speed) {
  if (!rb_ || !(speed > 0)) return;
  speed = std::max(speed, kMinStretchSpeed);  // below this Rubber Band would allocate on the audio thread
  speed_ = speed;
  rb_->setTimeRatio(1.0 / speed);
}

bool Voice::drained() const {
  const bool sourceDone = ended_.load(std::memory_order_acquire) && ring_.readable() == 0;
  if (!rb_) return sourceDone;
  return sourceDone && rbFinal_ && rb_->available() <= 0;
}

double Voice::positionSec() const {
  if (rb_) return startOffsetSec_ + srcFrames_ / outRate_;
  return startOffsetSec_ + static_cast<double>(pulled_) / outRate_;
}

size_t Voice::pullStretched(float* out, size_t frames) {
  float* const pin[2] = {planIn_[0].data(), planIn_[1].data()};
  float* const pout[2] = {planOut_[0].data(), planOut_[1].data()};
  size_t produced = 0;
  while (produced < frames) {
    const int avail = rb_->available();
    if (avail < 0) break;  // finished
    if (avail == 0) {
      if (rbFinal_) break;
      const size_t req = std::min(std::max<size_t>(rb_->getSamplesRequired(), 1), kStretchChunk);
      const size_t got = ring_.read(tmp_.data(), req);
      if (got == 0) {
        if (ended_.load(std::memory_order_acquire) && ring_.readable() == 0) {
          rb_->process(pin, 0, true);
          rbFinal_ = true;
          continue;
        }
        break;  // decoder behind: underrun, return what we have
      }
      for (size_t i = 0; i < got; ++i) {
        pin[0][i] = tmp_[2 * i];
        pin[1][i] = tmp_[2 * i + 1];
      }
      rb_->process(pin, got, false);
      continue;
    }
    if (discard_ > 0) {
      discard_ -= rb_->retrieve(pout, std::min({discard_, static_cast<size_t>(avail), kStretchChunk}));
      continue;
    }
    const size_t n = rb_->retrieve(pout, std::min({static_cast<size_t>(avail), frames - produced, kStretchChunk}));
    for (size_t i = 0; i < n; ++i) {
      out[2 * (produced + i)] = pout[0][i];
      out[2 * (produced + i) + 1] = pout[1][i];
    }
    produced += n;
    srcFrames_ += static_cast<double>(n) * speed_;
  }
  return produced;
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
  const size_t n = rb_ ? pullStretched(out, frames) : ring_.read(out, frames);
  for (size_t i = 0; i < n * 2; ++i) out[i] *= gain_;
  xo_.process(out, n, low_, mid_, high_);
  pulled_ += n;
  return n;
}

}  // namespace nd
