#include <gtest/gtest.h>

#include "nd/tonal.h"
#include "signals.h"

using namespace ndtest;

namespace {
constexpr int kRate = 44100;
// MIDI roots in octave 4: C=60, D=62, E=64, F=65, G=67, A=57 (A3)
std::vector<float> progression(std::initializer_list<std::pair<int, bool>> chords, double secEach, int repeats) {
  std::vector<float> out;
  for (int r = 0; r < repeats; ++r)
    for (auto [root, minor] : chords) {
      auto t = triad(root, minor, secEach, kRate);
      out.insert(out.end(), t.begin(), t.end());
    }
  return out;
}
nd::KeyResult keyOf(const std::vector<float>& st) {
  auto m = mono(st);
  return nd::analyzeKey(m.data(), m.size(), kRate);
}
std::vector<nd::ChordSegment> chordsOf(const std::vector<float>& st, nd::BeatGrid g) {
  auto m = mono(st);
  return nd::analyzeChords(m.data(), m.size(), kRate, g);
}
}  // namespace

TEST(Key, cMajorProgression) {
  const auto k = keyOf(progression({{60, false}, {65, false}, {67, false}, {60, false}}, 4, 4));
  EXPECT_EQ(k.tonic, 0);
  EXPECT_FALSE(k.minor);
  EXPECT_GE(k.confidence, 0.5);
}

TEST(Key, aMinorProgression) {
  const auto k = keyOf(progression({{57, true}, {62, true}, {64, false}, {57, true}}, 4, 4));
  EXPECT_EQ(k.tonic, 9);
  EXPECT_TRUE(k.minor);
}

TEST(Key, noiseIsLowConfidence) {
  std::vector<float> n(30 * kRate * 2);
  uint32_t x = 777;
  for (auto& v : n) { x = x * 1664525u + 1013904223u; v = 0.2f * (static_cast<float>(x >> 8) / 8388608.0f - 1.0f); }
  EXPECT_EQ(keyOf(n).tonic, -1);
}

TEST(Chords, followsProgression) {
  nd::BeatGrid g{120, 0, 1};
  const auto segs = chordsOf(progression({{60, false}, {57, true}, {65, false}, {67, false}}, 2, 1), g);
  ASSERT_EQ(segs.size(), 4u);
  const int roots[] = {0, 9, 5, 7};
  const bool minors[] = {false, true, false, false};
  for (int i = 0; i < 4; ++i) {
    EXPECT_NEAR(segs[i].startSec, 2.0 * i, 0.5) << i;
    EXPECT_EQ(segs[i].root, roots[i]) << i;
    EXPECT_EQ(segs[i].minor, minors[i]) << i;
  }
}

TEST(Chords, silenceIsNoChord) {
  const auto segs = chordsOf(silence(10, kRate), nd::BeatGrid{});
  ASSERT_EQ(segs.size(), 1u);
  EXPECT_EQ(segs[0].root, -1);
}

TEST(Chords, noGridUsesHalfSecondFrames) {
  const auto segs = chordsOf(progression({{60, false}, {67, false}}, 2, 1), nd::BeatGrid{});
  ASSERT_EQ(segs.size(), 2u);
  EXPECT_EQ(segs[1].root, 7);
}
