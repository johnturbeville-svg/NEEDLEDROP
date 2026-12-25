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

namespace {
// Butterworth (Q = 1/sqrt 2) low- and high-pass sections at hz.
void butterworth(int rate, double hz, double (&lp)[5], double (&hp)[5]) {
  const double w = 2 * M_PI * hz / rate, c = std::cos(w), s = std::sin(w), q = M_SQRT1_2;
  const double alpha = s / (2 * q), a0 = 1 + alpha;
  const double l[5] = {(1 - c) / 2 / a0, (1 - c) / a0, (1 - c) / 2 / a0, -2 * c / a0, (1 - alpha) / a0};
  const double h[5] = {(1 + c) / 2 / a0, -(1 + c) / a0, (1 + c) / 2 / a0, -2 * c / a0, (1 - alpha) / a0};
  std::copy(l, l + 5, lp);
  std::copy(h, h + 5, hp);
}
}  // namespace

Crossover::Crossover(int rate, double lowHz, double highHz) {
  double l[5], h[5];
  butterworth(rate, lowHz, l, h);
  for (Biquad* b : {&lp_[0], &lp_[1]}) *b = {l[0], l[1], l[2], l[3], l[4]};
  for (Biquad* b : {&hp_[0], &hp_[1]}) *b = {h[0], h[1], h[2], h[3], h[4]};
  butterworth(rate, highHz, l, h);
  for (Biquad* b : {&lp2_[0], &lp2_[1], &aplp_[0], &aplp_[1]}) *b = {l[0], l[1], l[2], l[3], l[4]};
  for (Biquad* b : {&hp2_[0], &hp2_[1], &aphp_[0], &aphp_[1]}) *b = {h[0], h[1], h[2], h[3], h[4]};
  step_ = 1.0 / (0.010 * rate);
}

void Crossover::process(float* st, size_t frames, float lowGain, float midGain, float highGain) {
  for (size_t i = 0; i < frames; ++i) {
    if (mix_ < target_) mix_ = std::min(target_, mix_ + step_);
    low_ += std::clamp(lowGain - low_, -step_, step_);
    mid_ += std::clamp(midGain - mid_, -step_, step_);
    high_ += std::clamp(highGain - high_, -step_, step_);
    for (int ch = 0; ch < 2; ++ch) {
      const double x = st[2 * i + ch];
      const double lo0 = lp_[1].run(lp_[0].run(x, ch), ch);
      const double up = hp_[1].run(hp_[0].run(x, ch), ch);
      const double mid = lp2_[1].run(lp2_[0].run(up, ch), ch);
      const double hi = hp2_[1].run(hp2_[0].run(up, ch), ch);
      const double lo = aplp_[1].run(aplp_[0].run(lo0, ch), ch) + aphp_[1].run(aphp_[0].run(lo0, ch), ch);
      if (mix_ <= 0.0) continue;  // dry, bit-exact
      // LR4 bands are in phase: low + mid + high is allpass (flat magnitude).
      st[2 * i + ch] = static_cast<float>(x * (1.0 - mix_) + (lo * low_ + mid * mid_ + hi * high_) * mix_);
    }
  }
}

}  // namespace nd
