#include <gtest/gtest.h>

#include <cmath>

#include "nd/gain.h"
#include "signals.h"

using namespace ndtest;

TEST(Gain, LoudTrackTurnedDown) { EXPECT_DOUBLE_EQ(nd::computeGainDb({-7.0, -0.1}, nd::kBalancedLufs), -7.0); }
TEST(Gain, QuietTrackTurnedUp) { EXPECT_DOUBLE_EQ(nd::computeGainDb({-20.0, -1.0}, nd::kBalancedLufs), 6.0); }
TEST(Gain, PartyBoostTarget) { EXPECT_DOUBLE_EQ(nd::computeGainDb({-14.0, -1.0}, nd::kPartyBoostLufs), 4.0); }
TEST(Gain, ClampedHigh) { EXPECT_DOUBLE_EQ(nd::computeGainDb({-40.0, -10.0}, nd::kBalancedLufs), 12.0); }
TEST(Gain, ClampedLow) { EXPECT_DOUBLE_EQ(nd::computeGainDb({20.0, 0.0}, nd::kBalancedLufs), -24.0); }

TEST(Volume, FullIsUnity) { EXPECT_FLOAT_EQ(nd::volumeStepToGain(100, 100, 100), 1.0f); }
TEST(Volume, ZeroIsMute) { EXPECT_FLOAT_EQ(nd::volumeStepToGain(0, 100, 100), 0.0f); }
TEST(Volume, HalfIsMinus25dB) {
  EXPECT_NEAR(nd::volumeStepToGain(50, 100, 100), std::pow(10.0, -25.0 / 20.0), 1e-4);
}
TEST(Volume, TwentyFiveStepScale) {
  EXPECT_FLOAT_EQ(nd::volumeStepToGain(13, 25, 25), nd::volumeStepToGain(52, 100, 100));
}
TEST(Volume, CapLimits) { EXPECT_FLOAT_EQ(nd::volumeStepToGain(100, 100, 80), nd::volumeStepToGain(80, 100, 100)); }
TEST(Volume, StepsEquallySpacedInDb) {
  const double d1 = linToDb(nd::volumeStepToGain(31, 100, 100)) - linToDb(nd::volumeStepToGain(30, 100, 100));
  const double d2 = linToDb(nd::volumeStepToGain(91, 100, 100)) - linToDb(nd::volumeStepToGain(90, 100, 100));
  EXPECT_NEAR(d1, d2, 1e-3);
}

TEST(Limiter, NeverExceedsCeiling) {
  constexpr int rate = 48000;
  nd::Limiter lim(rate);
  auto s = sine(997, +6.0, 2.0, rate);
  lim.process(s.data(), static_cast<int>(s.size() / 2));
  const size_t skip = static_cast<size_t>(lim.latencyFrames()) * 2;
  EXPECT_LE(peak(s.data() + skip, s.size() - skip), static_cast<float>(dbToLin(-1.0) + 1e-3));
}

TEST(Limiter, TransparentBelowCeiling) {
  constexpr int rate = 48000;
  nd::Limiter lim(rate);
  const auto in = sine(997, -10.0, 1.0, rate);
  auto out = in;
  lim.process(out.data(), static_cast<int>(out.size() / 2));
  const size_t lat = static_cast<size_t>(lim.latencyFrames());
  for (size_t i = lat; i < in.size() / 2; ++i) {
    ASSERT_NEAR(out[2 * i], in[2 * (i - lat)], 1e-4) << i;
  }
}

TEST(Limiter, ProcessesInSmallBlocks) {
  constexpr int rate = 48000;
  nd::Limiter lim(rate);
  auto s = sine(997, +6.0, 1.0, rate);
  for (size_t off = 0; off < s.size() / 2; off += 64) {
    const int n = static_cast<int>(std::min<size_t>(64, s.size() / 2 - off));
    lim.process(s.data() + off * 2, n);
  }
  const size_t skip = static_cast<size_t>(lim.latencyFrames()) * 2;
  EXPECT_LE(peak(s.data() + skip, s.size() - skip), static_cast<float>(dbToLin(-1.0) + 1e-3));
}
