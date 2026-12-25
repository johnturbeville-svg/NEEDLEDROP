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
constexpr double kPitchSteps = 2000.0;  // key lock off: pitch scale in 0.05% steps (CDJ-like resolution)

// Quantized so Rubber Band's resampler only meets ratios k/2000, whose tables enableStretch pre-grows.
double vinylPitch(double speed) { return std::round(speed * kPitchSteps) / kPitchSteps; }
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
  rb_->setTimeRatio(1.0);
  for (auto& v : planIn_) v.assign(kStretchChunk, 0.0f);
  for (auto& v : planOut_) v.assign(kStretchChunk, 0.0f);
  tmp_.assign(kStretchChunk * 2, 0.0f);
  {
    // Key lock off moves the pitch scale with speed, and Rubber Band's resampler grows its tables the first
    // time it meets a ratio with a bigger numerator (or a smaller one: bigger buffers). Run silence through
    // the ratios that need the most, twice (it alternates two states), then reset: capacity is kept.
    const float* in[2] = {planIn_[0].data(), planIn_[1].data()};
    float* const out[2] = {planOut_[0].data(), planOut_[1].data()};
    rb_->setPitchOption(RB::OptionPitchHighConsistency);
    for (int pass = 0; pass < 2; ++pass)
      for (int k : {1600, 1601, 1999, 2000, 2001, 2419, 2420}) {
        const double p = k / kPitchSteps;
        rb_->setTimeRatio(1.0 / p);
        rb_->setPitchScale(p);
        for (int i = 0; i < 2; ++i) {
          rb_->process(in, kStretchChunk, false);
          while (rb_->available() > 0)
            rb_->retrieve(out, std::min(static_cast<size_t>(rb_->available()), kStretchChunk));
        }
      }
    rb_->setTimeRatio(1.0 / kMinStretchSpeed);  // the slowest speed ever asked for (see setSpeed)
    rb_->reset();
    rb_->setMaxProcessSize(kStretchChunk);
    rb_->setPitchScale(1.0);
    rb_->setPitchOption(RB::OptionPitchHighSpeed);
    rb_->setTimeRatio(1.0);
  }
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
  if (!keyLock_) rb_->setPitchScale(vinylPitch(speed));
}

void Voice::setKeyLock(bool on) {
  using RB = RubberBand::RubberBandStretcher;
  if (!rb_ || on == keyLock_) return;
  keyLock_ = on;
  if (on) {
    rb_->setPitchScale(1.0);
    rb_->setPitchOption(RB::OptionPitchHighSpeed);
  } else {  // high consistency: no resampler reset (click) when the pitch fader crosses 1.0
    rb_->setPitchOption(RB::OptionPitchHighConsistency);
    rb_->setPitchScale(vinylPitch(speed_));
  }
}

std::unique_ptr<VoiceHistory> Voice::makeHistory(double seconds, int rate) {
  return std::make_unique<VoiceHistory>(static_cast<size_t>(seconds * rate));
}

bool Voice::setLoop(double startSec, double lengthSec) {
  if (!hist_ || !(lengthSec > 0)) return false;
  const int64_t start = std::llround((startSec - startOffsetSec_) * outRate_);
  const int64_t len = std::llround(lengthSec * outRate_);
  const auto cap = static_cast<int64_t>(hist_->cap);
  if (start < histFrom_ || len > cap || start < srcRead_ - cap || start + len <= readPos_) return false;
  loopStart_ = start;
  loopEnd_ = start + len;
  looping_ = true;
  return true;
}

size_t Voice::readSource(float* out, size_t frames) {
  size_t done = 0;
  while (done < frames) {
    if (looping_ && readPos_ == loopEnd_) {
      readPos_ = loopStart_;
      if (wrapCount_ < wraps_.size()) wraps_[(wrapHead_ + wrapCount_++) % wraps_.size()] = {fed_, loopEnd_ - loopStart_};
    }
    size_t want = frames - done;
    if (looping_) want = std::min<size_t>(want, static_cast<size_t>(loopEnd_ - readPos_));
    if (readPos_ < srcRead_) {  // replay from history
      want = std::min<size_t>(want, static_cast<size_t>(srcRead_ - readPos_));
      for (size_t i = 0; i < want; ++i) {
        const size_t k = static_cast<size_t>(readPos_ + static_cast<int64_t>(i)) % hist_->cap;
        out[2 * (done + i)] = hist_->buf[2 * k];
        out[2 * (done + i) + 1] = hist_->buf[2 * k + 1];
      }
    } else {
      want = ring_.read(out + 2 * done, want);
      if (hist_) {
        for (size_t i = 0; i < want; ++i) {
          const size_t k = static_cast<size_t>(srcRead_ + static_cast<int64_t>(i)) % hist_->cap;
          hist_->buf[2 * k] = out[2 * (done + i)];
          hist_->buf[2 * k + 1] = out[2 * (done + i) + 1];
        }
      }
      srcRead_ += static_cast<int64_t>(want);
      if (want == 0) break;  // decoder behind or source finished
    }
    readPos_ += static_cast<int64_t>(want);
    done += want;
    fed_ += static_cast<double>(want);
  }
  return done;
}

bool Voice::sourceDone() const {
  return ended_.load(std::memory_order_acquire) && ring_.readable() == 0 && readPos_ >= srcRead_ && !looping_;
}

bool Voice::drained() const {
  if (!rb_) return sourceDone();
  return sourceDone() && rbFinal_ && rb_->available() <= 0;
}

double Voice::positionSec() const {
  const double heard = rb_ ? srcFrames_ : static_cast<double>(pulled_);
  return startOffsetSec_ + (heard - wrapped_) / outRate_;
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
      const size_t got = readSource(tmp_.data(), req);
      if (got == 0) {
        if (sourceDone()) {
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
  const size_t n = rb_ ? pullStretched(out, frames) : readSource(out, frames);
  for (size_t i = 0; i < n * 2; ++i) out[i] *= gain_;
  xo_.process(out, n, low_, mid_, high_);
  pulled_ += n;
  const double heard = rb_ ? srcFrames_ : static_cast<double>(pulled_);
  while (wrapCount_ > 0 && heard >= wraps_[wrapHead_].at) {  // the output has reached a loop wrap
    wrapped_ += static_cast<double>(wraps_[wrapHead_].len);
    wrapHead_ = (wrapHead_ + 1) % wraps_.size();
    --wrapCount_;
  }
  return n;
}

}  // namespace nd
