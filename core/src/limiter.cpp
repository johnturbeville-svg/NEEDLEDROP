#include <algorithm>
#include <cmath>

#include "nd/gain.h"

namespace nd {

Limiter::Limiter(int sampleRate, double ceilingDbtp, double lookaheadMs, double releaseMs)
    : ceiling_(static_cast<float>(std::pow(10.0, ceilingDbtp / 20.0))),
      lookahead_(std::max(1, static_cast<int>(std::lround(sampleRate * lookaheadMs / 1000.0)))),
      releaseCoef_(1.0 - std::exp(-1.0 / (sampleRate * releaseMs / 1000.0))),
      delay_(static_cast<size_t>(lookahead_) * 2, 0.0f),
      qVal_(static_cast<size_t>(lookahead_) + 2),
      qIdx_(static_cast<size_t>(lookahead_) + 2) {}

void Limiter::reset() {
  std::fill(delay_.begin(), delay_.end(), 0.0f);
  delayPos_ = 0;
  qHead_ = qSize_ = 0;
  frameIndex_ = 0;
  gain_ = 1.0;
}

void Limiter::process(float* s, int frames) {
  const int cap = static_cast<int>(qVal_.size());
  for (int i = 0; i < frames; ++i) {
    const float l = s[2 * i], r = s[2 * i + 1];
    const float pk = std::max(std::fabs(l), std::fabs(r));
    const float need = pk > ceiling_ ? ceiling_ / pk : 1.0f;

    // push `need` into the monotonic (increasing) queue
    while (qSize_ > 0 && qVal_[(qHead_ + qSize_ - 1) % cap] >= need) --qSize_;
    qVal_[(qHead_ + qSize_) % cap] = need;
    qIdx_[(qHead_ + qSize_) % cap] = frameIndex_;
    ++qSize_;
    // drop entries older than the window (frames whose output already left the delay line)
    while (qIdx_[qHead_] < frameIndex_ - lookahead_) { qHead_ = (qHead_ + 1) % cap; --qSize_; }
    const double target = qVal_[qHead_];

    gain_ = target < gain_ ? target : gain_ + (target - gain_) * releaseCoef_;

    // output the delayed frame
    const float dl = delay_[2 * delayPos_], dr = delay_[2 * delayPos_ + 1];
    delay_[2 * delayPos_] = l;
    delay_[2 * delayPos_ + 1] = r;
    delayPos_ = (delayPos_ + 1) % lookahead_;
    const float g = static_cast<float>(gain_);
    s[2 * i] = dl * g;
    s[2 * i + 1] = dr * g;
    ++frameIndex_;
  }
}

}  // namespace nd
