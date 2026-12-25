#include <gtest/gtest.h>

#include <cmath>
#include <vector>

#include "crossover.h"
#include "signals.h"

using namespace ndtest;

namespace {
constexpr int kRate = 48000;

// RMS change in dB over the last second of a 2 s, -12 dBFS sine sent through the crossover.
double changeDb(double hz, float low, float mid, float high) {
  nd::Crossover xo(kRate);
  xo.activate();
  auto s = sine(hz, -12, 2, kRate);
  const auto in = s;
  xo.process(s.data(), s.size() / 2, low, mid, high);
  double a = 0, b = 0;
  for (size_t i = kRate; i < s.size() / 2; ++i) {
    a += in[2 * i] * in[2 * i];
    b += s[2 * i] * s[2 * i];
  }
  return 10 * std::log10(b / a);
}
}  // namespace

TEST(Crossover, flatAtUnity) {
  for (double hz : {50.0, 1000.0, 8000.0}) EXPECT_NEAR(changeDb(hz, 1, 1, 1), 0.0, 0.2) << hz;
}

TEST(Crossover, killLow) {
  EXPECT_LE(changeDb(50, 0, 1, 1), -40.0);
  EXPECT_NEAR(changeDb(1000, 0, 1, 1), 0.0, 1.0);
}

TEST(Crossover, killMid) {
  EXPECT_LE(changeDb(1000, 1, 0, 1), -20.0);
  EXPECT_NEAR(changeDb(50, 1, 0, 1), 0.0, 1.0);
  EXPECT_NEAR(changeDb(8000, 1, 0, 1), 0.0, 1.0);
}

TEST(Crossover, killHigh) {
  EXPECT_LE(changeDb(8000, 1, 1, 0), -30.0);
  EXPECT_NEAR(changeDb(1000, 1, 1, 0), 0.0, 1.5);
}

TEST(Crossover, boostMid) { EXPECT_NEAR(changeDb(1000, 1, 2, 1), 6.0, 0.7); }
