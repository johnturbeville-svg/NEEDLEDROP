#include <gtest/gtest.h>

#include <cmath>

#include "nd/analysis.h"
#include "signals.h"

using namespace ndtest;

namespace {
constexpr int kRate = 48000;

nd::TrackAnalysis analyze(std::vector<float> s, int64_t failAfter = -1) {
  VectorDecoder d(std::move(s), kRate, failAfter);
  auto r = nd::analyzeFast(d);
  EXPECT_TRUE(r.has_value());
  return r.value_or(nd::TrackAnalysis{});
}
}  // namespace

// EBU Tech 3341 case 1: stereo 1 kHz sine at X dBFS per channel reads X LUFS.
TEST(Loudness, MinusTwentyDbfsStereoSineIsMinus20Lufs) {
  auto r = analyze(sine(1000, -20, 10, kRate));
  EXPECT_NEAR(r.loudness.integratedLufs, -20.0, 0.2);
  EXPECT_NEAR(r.loudness.truePeakDbtp, -20.0, 0.3);
}

TEST(Edges, LeadingSilence) {
  auto r = analyze(concat(silence(1.5, kRate), sine(440, -12, 30, kRate)));
  EXPECT_NEAR(r.edges.leadingSilenceSec, 1.5, 0.1);
  EXPECT_NEAR(r.edges.durationSec, 31.5, 0.01);
}

TEST(Edges, LinearFadeDetected) {
  auto s = dbFade(sine(440, -12, 60, kRate), 50.0, 60.0, -58.0, kRate);
  auto r = analyze(s);
  EXPECT_EQ(r.edges.outro, nd::Outro::Fade);
  EXPECT_NEAR(r.edges.fadeStartSec, 50.0, 1.0);
  EXPECT_LE(r.edges.fadeStartSec, r.edges.endOfAudioSec);
}

TEST(Edges, ColdEnding) {
  auto r = analyze(concat(sine(440, -12, 40, kRate), silence(2, kRate)));
  EXPECT_EQ(r.edges.outro, nd::Outro::Cold);
  EXPECT_NEAR(r.edges.endOfAudioSec, 40.0, 0.1);
  EXPECT_DOUBLE_EQ(r.edges.fadeStartSec, r.edges.endOfAudioSec);
}

TEST(Edges, ShortTrackIsCold) {
  auto r = analyze(dbFade(sine(440, -12, 6, kRate), 2.0, 6.0, -58.0, kRate));
  EXPECT_EQ(r.edges.outro, nd::Outro::Cold);
}

TEST(Edges, AllSilence) {
  auto r = analyze(silence(20, kRate));
  EXPECT_EQ(r.edges.outro, nd::Outro::Cold);
  EXPECT_DOUBLE_EQ(r.edges.leadingSilenceSec, r.edges.endOfAudioSec);
  EXPECT_FALSE(std::isnan(r.edges.fadeStartSec));
  EXPECT_FALSE(std::isnan(r.loudness.integratedLufs));
}

TEST(Analysis, DecodeErrorReturnsNullopt) {
  VectorDecoder d(sine(440, -12, 10, kRate), kRate, kRate * 3);
  EXPECT_FALSE(nd::analyzeFast(d).has_value());
}

TEST(Analysis, ZeroFramesReturnsNullopt) {
  VectorDecoder d({}, kRate);
  EXPECT_FALSE(nd::analyzeFast(d).has_value());
}

namespace {
std::string fixturePath(const char* name) { return std::string(ND_FIXTURES_DIR) + "/" + name; }
}  // namespace

TEST(FullAnalysis, fullOnFixtureFiles) {
  for (const char* f : {"sine440.wav", "sine440.flac", "sine440.mp3", "sine440.ogg"}) {
    auto d = nd::openDecoderFile(fixturePath(f));
    ASSERT_TRUE(d) << f;
    auto r = nd::analyzeFull(*d);
    ASSERT_TRUE(r.has_value()) << f;
    EXPECT_EQ(r->waveform.size(), 400u) << f;
    EXPECT_EQ(r->grid.bpm, 0) << f;  // a sine has no beat
    EXPECT_NEAR(*std::max_element(r->waveform.begin(), r->waveform.end()), 0.5f, 0.05f) << f;
  }
}

TEST(FullAnalysis, fullDownmixesAndHandlesShortRead) {
  VectorDecoder d(sine(440, -12, 10, kRate), kRate, kRate * 3);
  EXPECT_FALSE(nd::analyzeFull(d).has_value());
}

TEST(FullAnalysis, over20MinutesOnlyGetsWaveform) {
  constexpr int low = 4000;
  VectorDecoder d(sine(440, -12, 21 * 60, low), low);
  auto r = nd::analyzeFull(d);
  ASSERT_TRUE(r.has_value());
  EXPECT_EQ(r->waveform.size(), 400u);
  EXPECT_EQ(r->grid.bpm, 0);
  EXPECT_EQ(r->key.tonic, -1);
  EXPECT_TRUE(r->chords.empty());
}

TEST(AnalysisTest, zoomWaveformMarksClicks) {
  VectorDecoder d(clickTrack(evenBeats(120, 0.25, 5), 5, kRate), kRate);
  const auto w = nd::zoomWaveform(d, 100);
  ASSERT_NEAR(static_cast<double>(w.size()), 500.0, 1.0);
  for (int i = 25; i < 500; i += 50) EXPECT_GE(w[i], 0.3f) << i;
  for (int i = 50; i < 500; i += 50) EXPECT_LE(w[i], 0.01f) << i;
}
