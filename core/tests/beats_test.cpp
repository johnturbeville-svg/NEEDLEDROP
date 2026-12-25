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
  EXPECT_EQ(g.downbeatPhase, -1);
}

TEST(BeatGrid, shortTrackHasNoTempo) {
  EXPECT_EQ(gridOf(clickTrack(evenBeats(120, 0.1, 3), 3, kRate)).bpm, 0);
}

TEST(BeatGrid, noiseHasNoSteadyBeat) {
  std::vector<float> n(30 * kRate * 2);
  uint32_t x = 12345;
  for (auto& v : n) { x = x * 1664525u + 1013904223u; v = 0.2f * (static_cast<float>(x >> 8) / 8388608.0f - 1.0f); }
  EXPECT_LT(gridOf(n).steadiness, nd::kMinSteadiness);
  EXPECT_EQ(gridOf(n).bpm, 0);  // shown as "—", not a made-up tempo
  EXPECT_EQ(gridOf(n).downbeatPhase, -1);
}

// Syllable-like bursts at random lengths and gaps (a podcast / spoken word): no tempo.
TEST(BeatGrid, speechHasNoTempo) {
  std::vector<float> s(40 * kRate * 2, 0.0f);
  uint32_t x = 777, y = 999;
  auto rnd = [&] { y = y * 1664525u + 1013904223u; return (y >> 8) / 16777216.0; };
  size_t i = 0;
  const size_t n = s.size() / 2;
  while (i < n) {
    const size_t len = static_cast<size_t>((0.08 + 0.22 * rnd()) * kRate);
    const double f0 = 100 + 80 * rnd();
    for (size_t j = 0; j < len && i < n; ++j, ++i) {
      double v = 0;
      for (int h = 1; h < 8; ++h) v += std::sin(2 * M_PI * f0 * h * i / kRate) / h;
      x = x * 1664525u + 1013904223u;
      v += 0.3 * ((x >> 8) / 8388608.0 - 1.0);
      s[2 * i] = s[2 * i + 1] = static_cast<float>(0.15 * std::sin(M_PI * j / len) * v);
    }
    i += static_cast<size_t>((0.03 + 0.4 * rnd()) * kRate);
  }
  EXPECT_EQ(gridOf(s).bpm, 0);
}

// A live drummer drifts, so no beatmix, but the display still gets a tempo.
TEST(BeatGrid, driftingTempoStillShowsBpm) {
  std::vector<double> beats;
  for (double t = 0.2; t < 90;) {
    beats.push_back(t);
    t += 60.0 / (112 + 16 * t / 90);
  }
  const auto g = gridOf(clickTrack(beats, 90, kRate));
  EXPECT_GT(g.bpm, 108);
  EXPECT_LT(g.bpm, 132);
}

TEST(BeatGrid, beatUnderNoiseKeepsTempo) {
  auto c = clickTrack(evenBeats(120, 0.25, 40), 40, kRate);
  uint32_t x = 4242;
  for (auto& v : c) { x = x * 1664525u + 1013904223u; v += 0.1f * (static_cast<float>(x >> 8) / 8388608.0f - 1.0f); }
  EXPECT_NEAR(gridOf(c).bpm, 120, 0.5);
}

// ---- downbeats ----
TEST(BeatGrid, chordChangesMarkTheOne) {
  const auto g = gridOf(barMusic(120, 0.25, 60, kRate, 4, 0));
  EXPECT_EQ(g.downbeatPhase, 0);
  EXPECT_GE(g.downbeatConfidence, nd::kMinDownbeatConfidence);
}

TEST(BeatGrid, pickupGivesPhase3) {
  EXPECT_EQ(gridOf(barMusic(120, 0.25, 60, kRate, 4, 3)).downbeatPhase, 3);
}

TEST(BeatGrid, twoBeatHarmonyIsNotConfident) {  // two chords alternating every 2 beats: either could be the "one"
  EXPECT_EQ(gridOf(barMusic(120, 0.25, 60, kRate, 2, 0, 2)).downbeatPhase, -1);
}

TEST(BeatGrid, waltzIsNotConfident) {
  EXPECT_EQ(gridOf(barMusic(120, 0.25, 60, kRate, 3, 0)).downbeatPhase, -1);
}

TEST(BeatGrid, plainClicksAreNotConfident) {
  EXPECT_EQ(gridOf(clickTrack(evenBeats(120, 0.25, 60), 60, kRate)).downbeatPhase, -1);
}

// Review fix: confidence must hold across tempos and bar positions, not just at 120 BPM.
TEST(BeatGrid, downbeatAcrossTempos) {
  for (double bpm : {100.0, 108.0, 118.0, 124.0, 128.0, 135.0, 150.0})
    for (int start = 0; start < 4; ++start) {
      const auto g = gridOf(barMusic(bpm, 0.25, 60, kRate, 4, start));
      EXPECT_EQ(g.downbeatPhase, start) << bpm << " BPM, start " << start << ", confidence " << g.downbeatConfidence;
    }
}

TEST(BeatGrid, ambiguousStaysUnsureAcrossTempos) {
  for (double bpm : {100.0, 118.0, 128.0, 150.0}) {
    // two chords alternating every 2 beats: either change could be the "one"
    EXPECT_EQ(gridOf(barMusic(bpm, 0.25, 60, kRate, 2, 0, 2)).downbeatPhase, -1) << bpm << " BPM, 2-beat";
    EXPECT_EQ(gridOf(barMusic(bpm, 0.25, 60, kRate, 3, 0)).downbeatPhase, -1) << bpm << " BPM, waltz";
    EXPECT_EQ(gridOf(clickTrack(evenBeats(bpm, 0.25, 60), 60, kRate)).downbeatPhase, -1) << bpm << " BPM, clicks";
  }
}
