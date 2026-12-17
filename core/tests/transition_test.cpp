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
