#include <gtest/gtest.h>

#include <cmath>

#include "signals.h"
#include "voice.h"

using namespace ndtest;

namespace {
constexpr int kRate = 48000;

std::vector<float> pullAll(nd::Voice& v, size_t maxFrames) {
  std::vector<float> out, buf(512 * 2);
  while (out.size() / 2 < maxFrames) {
    v.fill();
    const size_t got = v.pull(buf.data(), 512);
    out.insert(out.end(), buf.begin(), buf.begin() + got * 2);
    if (got == 0 && v.drained()) break;
  }
  return out;
}

double zeroCrossHz(const std::vector<float>& s, double fromSec, double lenSec) {
  int crossings = 0;
  const size_t a = static_cast<size_t>(fromSec * kRate), b = a + static_cast<size_t>(lenSec * kRate);
  for (size_t i = a + 1; i < b && i < s.size() / 2; ++i)
    if ((s[2 * (i - 1)] < 0) != (s[2 * i] < 0)) ++crossings;
  return crossings / 2.0 / lenSec;
}
}  // namespace

TEST(Stretcher, keyLockKeepsPitch) {
  nd::Voice v(std::make_unique<VectorDecoder>(sine(440, -12, 10, kRate), kRate), kRate, 0, nd::EdgeAnalysis{}, 1, 0);
  v.enableStretch();
  v.setSpeed(1.05);
  const auto out = pullAll(v, 20 * kRate);
  EXPECT_NEAR(zeroCrossHz(out, 1.0, 5.0), 440.0, 4.4);
  EXPECT_NEAR(out.size() / 2.0 / kRate, 10.0 / 1.05, 10.0 / 1.05 * 0.01);
}

TEST(Stretcher, startsOnTime) {
  const double speed = 0.95;
  nd::Voice v(std::make_unique<VectorDecoder>(clickTrack({0.5}, 3, kRate), kRate), kRate, 0, nd::EdgeAnalysis{}, 1, 0);
  v.enableStretch();
  v.setSpeed(speed);
  const auto out = pullAll(v, 2 * kRate);
  size_t i = 0;
  while (i < out.size() / 2 && std::fabs(out[2 * i]) < 0.05f) ++i;
  EXPECT_NEAR(static_cast<double>(i) / kRate, 0.5 / speed, 0.003);
}

TEST(Stretcher, positionIsSourceTime) {
  nd::Voice v(std::make_unique<VectorDecoder>(sine(440, -12, 10, kRate), kRate), kRate, 0, nd::EdgeAnalysis{}, 1, 2.0);
  v.enableStretch();
  v.setSpeed(0.9);
  pullAll(v, static_cast<size_t>(4.5 * kRate));  // 4.5 s of output at 0.9x = 4.05 s of source
  EXPECT_NEAR(v.positionSec(), 2.0 + 4.05, 0.01);
}

TEST(Crossover, unityGainsAreFlat) {
  for (double hz : {60.0, 200.0, 1000.0}) {
    auto s = sine(hz, -12, 1.0, kRate);
    nd::Crossover xo(kRate);
    xo.activate();
    xo.process(s.data(), s.size() / 2, 1.0f, 1.0f, 1.0f);
    EXPECT_NEAR(peak(s.data() + kRate, s.size() / 2), dbToLin(-12), dbToLin(-12) * 0.06) << hz;  // within 0.5 dB
  }
}

TEST(Crossover, lowOffRemovesBass) {
  auto s = sine(60, -12, 1.0, kRate);
  nd::Crossover xo(kRate);
  xo.activate();
  xo.process(s.data(), s.size() / 2, 0.0f, 1.0f, 1.0f);
  EXPECT_LT(linToDb(peak(s.data() + kRate, s.size() / 2)), -12 - 30);
}

TEST(Crossover, inactiveIsBitExact) {
  auto s = sine(60, -12, 0.2, kRate);
  const auto orig = s;
  nd::Crossover xo(kRate);
  xo.process(s.data(), s.size() / 2, 0.0f, 0.0f, 0.0f);
  EXPECT_EQ(s, orig);
}
