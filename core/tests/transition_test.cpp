#include <gtest/gtest.h>

#include <cmath>

#include "nd/analysis.h"
#include "nd/transition.h"
#include "signals.h"

namespace {
nd::EdgeAnalysis fade(double fadeStart, double end) {
  nd::EdgeAnalysis e;
  e.durationSec = end + 1;
  e.endOfAudioSec = end;
  e.fadeStartSec = fadeStart;
  e.outro = nd::Outro::Fade;
  return e;
}
nd::EdgeAnalysis cold(double end, double lead = 0) {
  nd::EdgeAnalysis e;
  e.durationSec = end + 2;
  e.endOfAudioSec = e.fadeStartSec = end;
  e.leadingSilenceSec = lead;
  return e;
}
void expectSane(const nd::TransitionPlan& p) {
  for (double v : {p.startNextAtSec, p.nextStartOffsetSec, p.fadeOutSec}) {
    EXPECT_FALSE(std::isnan(v));
    EXPECT_GE(v, 0.0);
  }
}
}  // namespace

TEST(TransitionPlan, FadeStartsNextOneSecondIn) {
  auto p = nd::planTransition(fade(50, 60), cold(30));
  EXPECT_DOUBLE_EQ(p.startNextAtSec, 51.0);
  EXPECT_DOUBLE_EQ(p.fadeOutSec, 4.0);
}

TEST(TransitionPlan, ShortFadeTailFadesOverRemainder) {
  auto p = nd::planTransition(fade(50, 52), cold(30));
  EXPECT_DOUBLE_EQ(p.startNextAtSec, 51.0);
  EXPECT_DOUBLE_EQ(p.fadeOutSec, 1.0);
}

TEST(TransitionPlan, ColdStartsAtEnd) {
  auto p = nd::planTransition(cold(40), cold(30));
  EXPECT_DOUBLE_EQ(p.startNextAtSec, 40.0);
  EXPECT_DOUBLE_EQ(p.fadeOutSec, 0.0);
}

TEST(TransitionPlan, TrimsIncomingSilence) {
  auto p = nd::planTransition(cold(40), cold(30, 1.5));
  EXPECT_DOUBLE_EQ(p.nextStartOffsetSec, 1.5);
}

TEST(TransitionPlan, shortTrackIsCold) {
  constexpr int rate = 48000;
  ndtest::VectorDecoder d(ndtest::dbFade(ndtest::sine(440, -12, 6, rate), 2, 6, -58, rate), rate);
  auto a = nd::analyzeFast(d);
  ASSERT_TRUE(a);
  auto p = nd::planTransition(a->edges, cold(30));
  expectSane(p);
  EXPECT_DOUBLE_EQ(p.fadeOutSec, 0.0);
  EXPECT_NEAR(p.startNextAtSec, a->edges.endOfAudioSec, 1e-9);
}

TEST(TransitionPlan, allSilenceTrack) {
  constexpr int rate = 48000;
  ndtest::VectorDecoder d(ndtest::silence(20, rate), rate);
  auto a = nd::analyzeFast(d);
  ASSERT_TRUE(a);
  auto p = nd::planTransition(a->edges, a->edges);
  expectSane(p);
}

TEST(TransitionPlan, NeverNegative) {
  nd::EdgeAnalysis weird = fade(-5, -1);
  expectSane(nd::planTransition(weird, cold(-3, -2)));
}

namespace {
nd::TrackTiming timed(nd::EdgeAnalysis e, double bpm, double first, double steady = 0.95) {
  nd::TrackTiming t;
  t.edges = e;
  t.grid = nd::BeatGrid{bpm, first, steady};
  t.hasGrid = true;
  return t;
}
bool onBar(double t, double first, double beat) {
  const double k = (t - first) / (4 * beat);
  return std::fabs(k - std::round(k)) < 1e-6;
}
}  // namespace

TEST(Beatmix, beatmixWhenCompatible) {
  const auto p = nd::planTransition(timed(fade(200, 210), 124, 0.3), timed(cold(240, 0.4), 126, 0.5), true);
  EXPECT_EQ(p.kind, nd::TransitionKind::Beatmix);
  EXPECT_NEAR(p.tempoRatio, 124.0 / 126.0, 1e-9);
  EXPECT_EQ(p.mixBeats, 32);
  EXPECT_NEAR(p.incomingBeatSec, 60.0 / 126, 1e-9);
}

TEST(Beatmix, mixEndsAtOutroAndStartsOnABar) {
  const double beat = 60.0 / 124;
  for (auto out : {fade(200, 210), cold(205)}) {
    const auto p = nd::planTransition(timed(out, 124, 0.3), timed(cold(240), 124, 0.0), true);
    ASSERT_EQ(p.kind, nd::TransitionKind::Beatmix);
    const double outroEnd = out.outro == nd::Outro::Fade ? out.fadeStartSec : out.endOfAudioSec;
    const double mixEnd = p.startNextAtSec + p.mixBeats * beat;
    EXPECT_LE(mixEnd, outroEnd + 1e-9);
    EXPECT_GT(mixEnd, outroEnd - 4 * beat);
    EXPECT_TRUE(onBar(p.startNextAtSec, 0.3, beat));
    EXPECT_NEAR(p.fadeOutSec, p.mixBeats * beat, 1e-9);
  }
}

TEST(Beatmix, incomingStartsOnItsFirstBarAfterSilence) {
  const double beat = 60.0 / 126;
  const auto p = nd::planTransition(timed(fade(200, 210), 124, 0.3), timed(cold(240, 2.0), 126, 0.5), true);
  ASSERT_EQ(p.kind, nd::TransitionKind::Beatmix);
  EXPECT_NEAR(p.nextStartOffsetSec, 0.5 + 4 * beat, 1e-9);  // 0.5 is before the silence ends; next bar is 2.40
}

TEST(Beatmix, halfTimeFolds) {
  const auto p = nd::planTransition(timed(fade(200, 210), 85, 0.3), timed(cold(240), 170, 0.5), true);
  EXPECT_EQ(p.kind, nd::TransitionKind::Beatmix);
  EXPECT_NEAR(p.tempoRatio, 1.0, 1e-9);
  EXPECT_NEAR(p.incomingBeatSec, 60.0 / 85, 1e-9);
}

TEST(Beatmix, tooFarApartFades) {
  const auto p = nd::planTransition(timed(fade(200, 210), 124, 0.3), timed(cold(240), 140, 0.5), true);
  EXPECT_EQ(p.kind, nd::TransitionKind::Fade);
  EXPECT_NEAR(p.startNextAtSec, 201.0, 1e-9);
  EXPECT_NEAR(p.tempoRatio, 1.0, 0);
}

TEST(Beatmix, unsteadyFallsBackToFade) {
  EXPECT_EQ(nd::planTransition(timed(fade(200, 210), 124, 0.3, 0.6), timed(cold(240), 124, 0.5), true).kind,
            nd::TransitionKind::Fade);
  EXPECT_EQ(nd::planTransition(timed(fade(200, 210), 124, 0.3), timed(cold(240), 124, 0.5, 0.6), true).kind,
            nd::TransitionKind::Fade);
}

TEST(Beatmix, noGridFallsBackToFade) {
  auto in = timed(cold(240), 124, 0.5);
  in.hasGrid = false;
  EXPECT_EQ(nd::planTransition(timed(fade(200, 210), 124, 0.3), in, true).kind, nd::TransitionKind::Fade);
  EXPECT_EQ(nd::planTransition(timed(fade(200, 210), 124, 0.3), timed(cold(240), 124, 0.5), false).kind,
            nd::TransitionKind::Fade);
  EXPECT_EQ(nd::planTransition(timed(cold(205), 124, 0.3), timed(cold(240), 124, 0.5), false).kind,
            nd::TransitionKind::Cold);
}

TEST(Beatmix, notEnoughRoomUses16ThenFades) {
  const double beat = 60.0 / 120;
  // outgoing grid starts at 0; outro end at 12 s = 24 beats -> 16-beat mix
  auto p = nd::planTransition(timed(cold(12), 120, 0.0), timed(cold(240), 120, 0.0), true);
  EXPECT_EQ(p.kind, nd::TransitionKind::Beatmix);
  EXPECT_EQ(p.mixBeats, 16);
  EXPECT_NEAR(p.startNextAtSec, 12 - 16 * beat, 1e-9);
  // 6 s = 12 beats -> no room
  EXPECT_EQ(nd::planTransition(timed(cold(6), 120, 0.0), timed(cold(240), 120, 0.0), true).kind,
            nd::TransitionKind::Cold);
}
