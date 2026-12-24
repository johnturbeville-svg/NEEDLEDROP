#include <gtest/gtest.h>

#include <cmath>
#include <vector>

#include "nd/speaker_eq.h"
#include "signals.h"

using namespace ndtest;

namespace {
constexpr int kRate = 48000;

// Runs a steady stereo sine through the EQ (after setting gains) and returns the output, 1 s long.
std::vector<float> run(nd::SpeakerEq& eq, double hz, double dbfs, double seconds = 1.0) {
  auto s = sine(hz, dbfs, seconds, kRate);
  for (size_t f = 0; f < s.size() / 2; f += 256) {
    const int n = static_cast<int>(std::min<size_t>(256, s.size() / 2 - f));
    eq.process(s.data() + f * 2, n);
  }
  return s;
}

double rmsDbFrom(const std::vector<float>& s, double fromSec) {
  const size_t a = static_cast<size_t>(fromSec * kRate);
  double sum = 0;
  size_t n = 0;
  for (size_t i = a; i < s.size() / 2; ++i, ++n) sum += s[2 * i] * s[2 * i];
  return linToDb(std::sqrt(sum / static_cast<double>(n)));
}

// Gain in dB the EQ applies to a sine of hz, measured after the ramp and filter settle.
double gainAt(const float gains[nd::kEqBands], double hz) {
  nd::SpeakerEq eq(kRate);
  eq.setTarget(gains, false);
  const auto out = run(eq, hz, -20, 1.0);
  return rmsDbFrom(out, 0.5) - rmsDbFrom(sine(hz, -20, 1.0, kRate), 0.5);
}
}  // namespace

TEST(SpeakerEq, FlatIsTransparent) {
  nd::SpeakerEq eq(kRate);
  const float flat[nd::kEqBands] = {0, 0, 0, 0, 0};
  eq.setTarget(flat, false);
  const auto in = sine(440, -6, 0.5, kRate);
  auto out = in;
  for (size_t f = 0; f < out.size() / 2; f += 256) eq.process(out.data() + f * 2, static_cast<int>(std::min<size_t>(256, out.size() / 2 - f)));
  EXPECT_EQ(out, in);
}

TEST(SpeakerEq, EachBandHitsItsGain) {
  const double at[nd::kEqBands] = {25, 230, 910, 3600, 20000};
  const double tol[nd::kEqBands] = {1.0, 0.5, 0.5, 0.5, 1.0};
  for (int b = 0; b < nd::kEqBands; ++b) {
    float boost[nd::kEqBands] = {0, 0, 0, 0, 0};
    boost[b] = 6;
    EXPECT_NEAR(gainAt(boost, at[b]), 0.0, tol[b]) << "band " << b << " +6 dB (with -6 dB pre-gain)";
    float cut[nd::kEqBands] = {0, 0, 0, 0, 0};
    cut[b] = -6;
    EXPECT_NEAR(gainAt(cut, at[b]), -6.0, tol[b]) << "band " << b << " -6 dB";
  }
}

TEST(SpeakerEq, MonoSumsChannels) {
  nd::SpeakerEq eq(kRate);
  const float flat[nd::kEqBands] = {0, 0, 0, 0, 0};
  eq.setTarget(flat, true);
  auto s = sine(440, -6, 0.5, kRate);
  for (size_t i = 0; i < s.size() / 2; ++i) s[2 * i + 1] = 0;  // left only
  const auto in = s;
  for (size_t f = 0; f < s.size() / 2; f += 256) eq.process(s.data() + f * 2, static_cast<int>(std::min<size_t>(256, s.size() / 2 - f)));
  for (size_t i = kRate / 4; i < s.size() / 2; ++i) {  // after the mono crossfade
    ASSERT_NEAR(s[2 * i], 0.5f * in[2 * i], 1e-5);
    ASSERT_NEAR(s[2 * i + 1], 0.5f * in[2 * i], 1e-5);
  }
}

TEST(SpeakerEq, PresetSwitchDoesNotClick) {
  nd::SpeakerEq eq(kRate);
  const float flat[nd::kEqBands] = {0, 0, 0, 0, 0}, up[nd::kEqBands] = {12, 12, 12, 12, 12},
              down[nd::kEqBands] = {-12, -12, -12, -12, -12};
  auto s = sine(1000, -6, 3.0, kRate);
  const float steadyStep = static_cast<float>(dbToLin(-6) * 2 * M_PI * 1000 / kRate);
  eq.setTarget(flat, false);
  for (size_t f = 0; f < s.size() / 2; f += 256) {
    if (f == static_cast<size_t>(kRate)) eq.setTarget(up, false);
    if (f == static_cast<size_t>(2 * kRate)) eq.setTarget(down, false);
    eq.process(s.data() + f * 2, static_cast<int>(std::min<size_t>(256, s.size() / 2 - f)));
  }
  float worst = 0;
  for (size_t i = 1; i < s.size() / 2; ++i) worst = std::max(worst, std::fabs(s[2 * i] - s[2 * (i - 1)]));
  EXPECT_LE(worst, 1.5f * steadyStep);
}
