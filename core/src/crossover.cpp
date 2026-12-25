#include "crossover.h"

#include <algorithm>
#include <cmath>

namespace nd {

double Crossover::Biquad::run(double x, int ch) {
  const double y = b0 * x + z1[ch];
  z1[ch] = b1 * x - a1 * y + z2[ch];
  z2[ch] = b2 * x - a2 * y;
  return y;
}

Crossover::Crossover(int rate, double hz) {
  const double w = 2 * M_PI * hz / rate, c = std::cos(w), s = std::sin(w), q = M_SQRT1_2;
  const double alpha = s / (2 * q), a0 = 1 + alpha;
  const Biquad lp{(1 - c) / 2 / a0, (1 - c) / a0, (1 - c) / 2 / a0, -2 * c / a0, (1 - alpha) / a0};
  const Biquad hp{(1 + c) / 2 / a0, -(1 + c) / a0, (1 + c) / 2 / a0, -2 * c / a0, (1 - alpha) / a0};
  lp_[0] = lp_[1] = lp;
  hp_[0] = hp_[1] = hp;
  step_ = 1.0 / (0.010 * rate);
}

void Crossover::process(float* st, size_t frames, float lowGain, float highGain) {
  for (size_t i = 0; i < frames; ++i) {
    if (mix_ < target_) mix_ = std::min(target_, mix_ + step_);
    low_ += std::clamp(lowGain - low_, -step_, step_);
    high_ += std::clamp(highGain - high_, -step_, step_);
    for (int ch = 0; ch < 2; ++ch) {
      const double x = st[2 * i + ch];
      const double lo = lp_[1].run(lp_[0].run(x, ch), ch);
      const double hi = hp_[1].run(hp_[0].run(x, ch), ch);
      if (mix_ <= 0.0) continue;  // dry, bit-exact
      // LR4 bands are in phase: low + high is allpass (flat magnitude).
      st[2 * i + ch] = static_cast<float>(x * (1.0 - mix_) + (lo * low_ + hi * high_) * mix_);
    }
  }
}

}  // namespace nd
