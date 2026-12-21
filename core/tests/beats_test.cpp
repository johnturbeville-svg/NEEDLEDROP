#include <gtest/gtest.h>

#include <cmath>

#include "nd/beats.h"
#include "signals.h"

using namespace ndtest;

namespace {
constexpr int kRate = 44100;

nd::BeatGrid gridOf(const std::vector<float>& stereo) {
  const auto m = mono(stereo);
  return nd::analyzeBeats(m.data(), m.size(), kRate);
}

void expectSteady(double bpm, double first) {
  const auto g = gridOf(clickTrack(evenBeats(bpm, first, 60), 60, kRate));
  EXPECT_NEAR(g.bpm, bpm, 0.05) << bpm;
  const double period = 60.0 / bpm;
  const double phase = std::fmod(g.firstBeatSec - first + 10 * period, period);
  EXPECT_LT(std::min(phase, period - phase), 0.01) << "first beat " << g.firstBeatSec;
  EXPECT_GE(g.steadiness, 0.9);
}
}  // namespace

TEST(BeatGrid, steady120) { expectSteady(120, 0.25); }

TEST(BeatGrid, steady128and95_5) {
  expectSteady(128, 0.1);
  expectSteady(95.5, 0.4);
}

TEST(BeatGrid, driftingTempoIsUnsteady) {
  std::vector<double> beats;
  for (double t = 0.2; t < 90;) {
    beats.push_back(t);
    t += 60.0 / (112 + 16 * t / 90);
  }
  EXPECT_LT(gridOf(clickTrack(beats, 90, kRate)).steadiness, nd::kMinSteadiness);
}

TEST(BeatGrid, silenceHasNoTempo) {
  const auto g = gridOf(silence(30, kRate));
  EXPECT_EQ(g.bpm, 0);
  EXPECT_EQ(g.steadiness, 0);
}

TEST(BeatGrid, shortTrackHasNoTempo) {
  EXPECT_EQ(gridOf(clickTrack(evenBeats(120, 0.1, 3), 3, kRate)).bpm, 0);
}

TEST(BeatGrid, noiseHasNoSteadyBeat) {
  std::vector<float> n(30 * kRate * 2);
  uint32_t x = 12345;
  for (auto& v : n) { x = x * 1664525u + 1013904223u; v = 0.2f * (static_cast<float>(x >> 8) / 8388608.0f - 1.0f); }
  EXPECT_LT(gridOf(n).steadiness, nd::kMinSteadiness);
}
