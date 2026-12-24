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

TEST(Stretcher, keyLockOffShiftsPitch) {
  nd::Voice v(std::make_unique<VectorDecoder>(sine(440, -12, 10, kRate), kRate), kRate, 0, nd::EdgeAnalysis{}, 1, 0);
  v.enableStretch();
  v.setSpeed(1.08);
  auto on = pullAll(v, 3 * kRate);
  EXPECT_NEAR(zeroCrossHz(on, 1.0, 1.5), 440.0, 4.4);
  v.setKeyLock(false);
  const auto off = pullAll(v, 3 * kRate);
  EXPECT_NEAR(zeroCrossHz(off, 1.0, 1.5), 475.2, 4.75);
}

namespace {
// Pulls `sec` of output in 512-frame blocks, calling `at(tSec)` before each block.
template <typename F>
std::vector<float> pullTimed(nd::Voice& v, double sec, F at) {
  std::vector<float> out, buf(512 * 2);
  while (out.size() / 2 < static_cast<size_t>(sec * kRate)) {
    at(static_cast<double>(out.size() / 2) / kRate);
    v.fill();
    const size_t got = v.pull(buf.data(), 512);
    out.insert(out.end(), buf.begin(), buf.begin() + got * 2);
    if (got == 0 && v.drained()) break;
  }
  return out;
}

std::vector<double> clickOnsets(const std::vector<float>& s, double fromSec, double toSec) {
  std::vector<double> r;
  double lastHot = -1;  // a click is a 1 kHz burst: hot samples within 0.1 s belong to the same click
  for (size_t i = static_cast<size_t>(fromSec * kRate); i < s.size() / 2 && i < static_cast<size_t>(toSec * kRate); ++i) {
    if (std::fabs(s[2 * i]) <= 0.05f) continue;
    const double t = static_cast<double>(i) / kRate;
    if (lastHot < 0 || t - lastHot > 0.1) r.push_back(t);
    lastHot = t;
  }
  return r;
}

// Onsets every `period` s from `first` to `last` (inclusive), none missing or doubled.
void expectEvery(const std::vector<double>& on, double first, double last, double period, double tol) {
  const size_t n = static_cast<size_t>(std::lround((last - first) / period)) + 1;
  ASSERT_EQ(on.size(), n);
  for (size_t k = 0; k < n; ++k) EXPECT_NEAR(on[k], first + k * period, tol) << "onset " << k;
}

std::unique_ptr<nd::Voice> clickVoice(bool stretch) {
  auto v = std::make_unique<nd::Voice>(
      std::make_unique<VectorDecoder>(clickTrack(evenBeats(120, 0, 30), 30, kRate), kRate), kRate, 0,
      nd::EdgeAnalysis{}, 1, 0);
  if (stretch) v->enableStretch();
  v->enableHistory(20);
  return v;
}
}  // namespace

TEST(Stretcher, loopRepeatsTheRegion) {
  auto v = clickVoice(false);
  bool set = false;
  double maxPosAfter3 = 0, minPosAfter3 = 1e9;
  const auto out = pullTimed(*v, 7.0, [&](double t) {
    if (!set && t >= 1.0) { ASSERT_TRUE(v->setLoop(1.0, 2.0)); set = true; }
    if (t > 3.05) { maxPosAfter3 = std::max(maxPosAfter3, v->positionSec()); minPosAfter3 = std::min(minPosAfter3, v->positionSec()); }
  });
  EXPECT_TRUE(v->looping());
  expectEvery(clickOnsets(out, 0.9, 6.95), 1.0, 6.5, 0.5, 0.002);
  EXPECT_GE(minPosAfter3, 1.0);
  EXPECT_LT(maxPosAfter3, 3.0);
}

TEST(Stretcher, loopReleaseContinuesAfterLoopEnd) {
  auto v = clickVoice(false);
  bool set = false, cleared = false;
  double last = -1, worstJump = 0;
  const auto out = pullTimed(*v, 7.0, [&](double t) {
    if (!set && t >= 1.0) { v->setLoop(1.0, 2.0); set = true; }
    if (!cleared && t >= 4.2) {
      v->clearLoop();
      cleared = true;
      last = v->positionSec();
    } else if (cleared) {
      const double p = v->positionSec();
      worstJump = std::max(worstJump, std::fabs(p - last - 512.0 / kRate));
      last = p;
    }
  });
  EXPECT_FALSE(v->looping());
  EXPECT_GT(v->positionSec(), 3.5);
  EXPECT_LT(worstJump, 1.5 / kRate);
  expectEvery(clickOnsets(out, 0.9, 6.95), 1.0, 6.5, 0.5, 0.002);
}

TEST(Stretcher, loopWorksStretched) {
  auto v = clickVoice(true);
  v->setSpeed(1.05);
  bool set = false;
  const auto out = pullTimed(*v, 7.0, [&](double t) {
    if (!set && v->positionSec() >= 1.0) { ASSERT_TRUE(v->setLoop(1.5, 2.0)); set = true; }
  });
  // clicks every 0.5 s of source = 0.5/1.05 s of output, through the loop and back round
  const auto on = clickOnsets(out, 1.6 / 1.05, 6.9);
  ASSERT_GE(on.size(), 10u);
  for (size_t k = 1; k < on.size(); ++k) EXPECT_NEAR(on[k] - on[k - 1], 0.5 / 1.05, 0.004) << k;
  EXPECT_TRUE(v->looping());
  EXPECT_GE(v->positionSec(), 1.5);
  EXPECT_LT(v->positionSec(), 3.5);
}

TEST(Stretcher, loopNeedsHistory) {
  nd::Voice v(std::make_unique<VectorDecoder>(sine(440, -12, 5, kRate), kRate), kRate, 0, nd::EdgeAnalysis{}, 1, 0);
  EXPECT_FALSE(v.hasHistory());
  EXPECT_FALSE(v.setLoop(0.5, 1.0));
}

// DJ Mode attaches history to the party's song mid-play: a loop cannot reach back before that.
TEST(Stretcher, loopCannotStartBeforeHistoryAttach) {
  nd::Voice v(std::make_unique<VectorDecoder>(sine(440, -12, 10, kRate), kRate), kRate, 0, nd::EdgeAnalysis{}, 1, 0);
  pullTimed(v, 2.0, [](double) {});
  v.attachHistory(nd::Voice::makeHistory(20, kRate));
  pullTimed(v, 0.5, [](double) {});
  EXPECT_FALSE(v.setLoop(1.5, 1.5));
  EXPECT_TRUE(v.setLoop(2.1, 1.0));
}
