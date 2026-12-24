#include "nd/speaker_eq.h"

#include <algorithm>
#include <cmath>

namespace nd {
namespace {
constexpr double kRampSec = 0.05;
constexpr int kChunk = 16;  // coefficients are recomputed every kChunk frames while gliding
constexpr double kPeakQ = 0.9;
constexpr double kShelfQ = 0.70710678118654752;
}  // namespace

SpeakerEq::SpeakerEq(int sampleRate)
    : rate_(sampleRate), rampLen_(std::max(1, static_cast<int>(kRampSec * sampleRate))), monoStep_(1.0 / rampLen_) {}

void SpeakerEq::setTarget(const float gainsDb[kEqBands], bool mono) {
  bool changed = false;
  for (int b = 0; b < kEqBands; ++b) {
    const double g = std::clamp(static_cast<double>(gainsDb[b]), -static_cast<double>(kEqMaxDb), static_cast<double>(kEqMaxDb));
    changed |= g != to_[b];
    to_[b] = g;
  }
  monoTo_ = mono ? 1.0 : 0.0;
  if (!changed) return;
  std::copy(cur_, cur_ + kEqBands, from_);
  rampLeft_ = rampLen_;
}

// RBJ Audio EQ Cookbook biquads.
void SpeakerEq::design(int band, double db) {
  Biquad& q = bq_[band];
  const double A = std::pow(10.0, db / 40.0), w = 2.0 * M_PI * kEqBandHz[band] / rate_;
  const double c = std::cos(w), s = std::sin(w);
  double b0, b1, b2, a0, a1, a2;
  if (band == 0 || band == kEqBands - 1) {
    const double sq = 2.0 * std::sqrt(A) * (s / (2.0 * kShelfQ));
    const double sign = band == 0 ? 1.0 : -1.0;  // low shelf : high shelf
    b0 = A * ((A + 1) - sign * (A - 1) * c + sq);
    b1 = sign * 2.0 * A * ((A - 1) - sign * (A + 1) * c);
    b2 = A * ((A + 1) - sign * (A - 1) * c - sq);
    a0 = (A + 1) + sign * (A - 1) * c + sq;
    a1 = -sign * 2.0 * ((A - 1) + sign * (A + 1) * c);
    a2 = (A + 1) + sign * (A - 1) * c - sq;
  } else {
    const double al = s / (2.0 * kPeakQ);
    b0 = 1 + al * A, b1 = -2 * c, b2 = 1 - al * A;
    a0 = 1 + al / A, a1 = -2 * c, a2 = 1 - al / A;
  }
  q.b0 = b0 / a0, q.b1 = b1 / a0, q.b2 = b2 / a0, q.a1 = a1 / a0, q.a2 = a2 / a0;
}

void SpeakerEq::applyGains(double t) {
  double top = 0;
  for (int b = 0; b < kEqBands; ++b) {
    const double g = t >= 1.0 ? to_[b] : from_[b] + (to_[b] - from_[b]) * t;
    if (g != cur_[b]) design(b, g);
    cur_[b] = g;
    top = std::max(top, g);
  }
  preGain_ = std::pow(10.0, -top / 20.0);
}

void SpeakerEq::process(float* x, int frames) {
  for (int start = 0; start < frames; start += kChunk) {
    const int n = std::min(kChunk, frames - start);
    if (rampLeft_ > 0) {
      rampLeft_ = std::max(0, rampLeft_ - n);
      applyGains(1.0 - static_cast<double>(rampLeft_) / rampLen_);
    }
    bool active[kEqBands], any = false;
    for (int b = 0; b < kEqBands; ++b) {
      // At 0 dB a band's coefficients are exactly identity, which flushes its old state to exactly zero within two
      // samples; it parks only then (cutting that state off would click).
      const Biquad& q = bq_[b];
      const bool ringing = q.s1[0] != 0.0 || q.s1[1] != 0.0 || q.s2[0] != 0.0 || q.s2[1] != 0.0;
      active[b] = cur_[b] != 0.0 || to_[b] != 0.0 || ringing;
      any |= active[b];
    }
    if (!any && mono_ == 0.0 && monoTo_ == 0.0) continue;
    float* p = x + 2 * start;
    for (int i = 0; i < n; ++i) {
      double ch[2] = {p[2 * i], p[2 * i + 1]};
      if (any) {
        for (int c = 0; c < 2; ++c) {
          double v = ch[c] * preGain_;
          for (int b = 0; b < kEqBands; ++b) {
            if (!active[b]) continue;
            Biquad& q = bq_[b];
            const double y = q.b0 * v + q.s1[c];
            q.s1[c] = q.b1 * v - q.a1 * y + q.s2[c];
            q.s2[c] = q.b2 * v - q.a2 * y;
            v = y;
          }
          ch[c] = v;
        }
      }
      if (mono_ != monoTo_) mono_ = mono_ < monoTo_ ? std::min(monoTo_, mono_ + monoStep_) : std::max(monoTo_, mono_ - monoStep_);
      if (mono_ > 0.0) {
        const double m = 0.5 * (ch[0] + ch[1]);
        ch[0] += (m - ch[0]) * mono_;
        ch[1] += (m - ch[1]) * mono_;
      }
      p[2 * i] = static_cast<float>(ch[0]);
      p[2 * i + 1] = static_cast<float>(ch[1]);
    }
  }
}

}  // namespace nd
