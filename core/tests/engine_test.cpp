#include <gtest/gtest.h>

#include <chrono>
#include <cmath>
#include <thread>
#include <vector>

#include "nd/engine.h"
#include "signals.h"

using namespace ndtest;

namespace {
constexpr int kRate = 48000;
constexpr int kBlock = 256;

std::unique_ptr<nd::Decoder> dec(std::vector<float> s, int rate = kRate, int64_t failAfter = -1) {
  return std::make_unique<VectorDecoder>(std::move(s), rate, failAfter);
}

nd::EdgeAnalysis cold(double end, double lead = 0) {
  nd::EdgeAnalysis e;
  e.durationSec = end;
  e.endOfAudioSec = e.fadeStartSec = end;
  e.leadingSilenceSec = lead;
  e.outro = nd::Outro::Cold;
  return e;
}
nd::EdgeAnalysis fade(double start, double end) {
  nd::EdgeAnalysis e = cold(end);
  e.fadeStartSec = start;
  e.outro = nd::Outro::Fade;
  return e;
}

// Synchronous (non-threaded) engine so tests are deterministic.
std::vector<float> renderSec(nd::Engine& e, double seconds) {
  std::vector<float> out(static_cast<size_t>(seconds * kRate) * 2);
  for (size_t f = 0; f < out.size() / 2; f += kBlock) {
    const int n = static_cast<int>(std::min<size_t>(kBlock, out.size() / 2 - f));
    e.render(out.data() + f * 2, n);
  }
  return out;
}

double rmsDb(const std::vector<float>& s, double fromSec, double lenSec) {
  const size_t a = static_cast<size_t>(fromSec * kRate), n = static_cast<size_t>(lenSec * kRate);
  double sum = 0;
  for (size_t i = a; i < a + n && i < s.size() / 2; ++i) sum += s[2 * i] * s[2 * i];
  return linToDb(std::sqrt(sum / n));
}

double firstNonSilentSecAfter(const std::vector<float>& s, double fromSec) {
  for (size_t i = static_cast<size_t>(fromSec * kRate); i < s.size() / 2; ++i)
    if (std::fabs(s[2 * i]) > 1e-4f) return static_cast<double>(i) / kRate;
  return -1;
}

std::vector<nd::EngineEvent> drain(nd::Engine& e) {
  std::vector<nd::EngineEvent> v;
  nd::EngineEvent ev{};
  while (e.pollEvent(ev)) v.push_back(ev);
  return v;
}
}  // namespace

TEST(EngineTest, coldEndingHasNoGap) {
  nd::Engine e(kRate, /*threaded=*/false);
  e.playNow(dec(sine(440, -12, 5, kRate)), 0, cold(5), 1);
  e.setNext(dec(concat(silence(0.5, kRate), sine(440, -12, 5, kRate))), 0, cold(5.5, 0.5), 2);
  auto out = renderSec(e, 9.5);
  for (double t = 1.0; t < 9.0; t += 0.05) ASSERT_GT(rmsDb(out, t, 0.05), -40.0) << "gap at " << t;
}

TEST(EngineTest, fadeTransitionStartsOneSecondAfterFadeStart) {
  nd::Engine e(kRate, false);
  // outgoing: tone until 50 s, then (stand-in for a fade) silence until 60 s
  e.playNow(dec(concat(sine(440, -12, 50, kRate), silence(10, kRate))), 0, fade(50, 60), 1);
  e.setNext(dec(sine(440, -12, 5, kRate)), 0, cold(5), 2);
  auto out = renderSec(e, 53);
  EXPECT_NEAR(firstNonSilentSecAfter(out, 50.01), 51.0, 0.05);
}

TEST(EngineTest, gainApplied) {
  nd::Engine e(kRate, false);
  e.playNow(dec(sine(440, -20, 2, kRate)), 6.0, cold(2), 1);
  auto out = renderSec(e, 1.5);
  EXPECT_NEAR(linToDb(peak(out.data() + kRate, out.size() - kRate)), -14.0, 0.2);
}

TEST(EngineTest, masterGainApplied) {
  nd::Engine e(kRate, false);
  e.setMasterGain(0.5f);
  e.playNow(dec(sine(440, -20, 2, kRate)), 0.0, cold(2), 1);
  auto out = renderSec(e, 1.5);
  EXPECT_NEAR(linToDb(peak(out.data() + kRate, out.size() - kRate)), -26.0, 0.2);
}

TEST(EngineTest, limiterCatchesBoostedPeaks) {
  nd::Engine e(kRate, false);
  e.playNow(dec(sine(440, -3, 2, kRate)), 12.0, cold(2), 1);
  auto out = renderSec(e, 1.5);
  EXPECT_LE(peak(out.data() + kRate / 2, out.size() - kRate), static_cast<float>(dbToLin(-1.0) + 1e-3));
}

TEST(EngineTest, failedNextTrackIsSkippedWithoutGap) {
  nd::Engine e(kRate, false);
  e.playNow(dec(sine(440, -12, 2, kRate)), 0, cold(2), 1);
  drain(e);
  e.setNext(nullptr, 0, cold(1), 2);
  auto ev = drain(e);
  ASSERT_GE(ev.size(), 2u);
  EXPECT_EQ(ev[0].type, nd::EngineEvent::TrackFailed);
  EXPECT_EQ(ev[0].token, 2);
  EXPECT_EQ(ev[1].type, nd::EngineEvent::NeedNext);
  e.setNext(dec(sine(440, -12, 2, kRate)), 0, cold(2), 3);
  auto out = renderSec(e, 3.5);
  for (double t = 0.5; t < 3.4; t += 0.05) ASSERT_GT(rmsDb(out, t, 0.05), -40.0) << "gap at " << t;
}

TEST(EngineTest, readErrorEndsTrackCold) {
  nd::Engine e(kRate, false);
  e.playNow(dec(sine(440, -12, 10, kRate), kRate, 3 * kRate), 0, cold(10), 1);
  e.setNext(dec(concat(silence(0.0, kRate), sine(880, -12, 3, kRate))), 0, cold(3), 2);
  auto out = renderSec(e, 5);
  for (double t = 0.5; t < 4.9; t += 0.05) ASSERT_GT(rmsDb(out, t, 0.05), -40.0) << "gap at " << t;
  bool started2 = false;
  for (auto& ev : drain(e)) if (ev.type == nd::EngineEvent::TrackStarted && ev.token == 2) started2 = true;
  EXPECT_TRUE(started2);
}

TEST(EngineTest, skipFadesAndStartsNext) {
  nd::Engine e(kRate, false);
  e.playNow(dec(sine(440, -12, 20, kRate)), 0, cold(20), 1);
  e.setNext(dec(concat(silence(0.0, kRate), sine(440, -12, 20, kRate))), 0, cold(20), 2);
  renderSec(e, 1.0);
  drain(e);
  e.skip();
  renderSec(e, 0.1);
  bool started2 = false;
  for (auto& ev : drain(e)) if (ev.type == nd::EngineEvent::TrackStarted && ev.token == 2) started2 = true;
  EXPECT_TRUE(started2);
  EXPECT_LT(e.positionSec(), 0.5);  // position now follows track 2
}

TEST(EngineTest, pauseOutputsSilence) {
  nd::Engine e(kRate, false);
  e.playNow(dec(sine(440, -12, 5, kRate)), 0, cold(5), 1);
  renderSec(e, 0.5);
  e.pause();
  auto out = renderSec(e, 0.5);
  EXPECT_EQ(peak(out.data(), out.size()), 0.0f);
  e.resume();
  auto out2 = renderSec(e, 0.5);
  EXPECT_GT(peak(out2.data() + kRate / 4, out2.size() / 2), 0.1f);
}

TEST(EngineTest, queueEmptyEventWhenNoNext) {
  nd::Engine e(kRate, false);
  e.playNow(dec(sine(440, -12, 1, kRate)), 0, cold(1), 7);
  renderSec(e, 1.5);
  bool empty = false;
  for (auto& ev : drain(e)) if (ev.type == nd::EngineEvent::QueueEmpty) empty = true;
  EXPECT_TRUE(empty);
}

TEST(EngineTest, startedAndNeedNextEventsOnPlay) {
  nd::Engine e(kRate, false);
  e.playNow(dec(sine(440, -12, 1, kRate)), 0, cold(1), 9);
  renderSec(e, 0.1);
  auto ev = drain(e);
  ASSERT_GE(ev.size(), 2u);
  EXPECT_EQ(ev[0].type, nd::EngineEvent::TrackStarted);
  EXPECT_EQ(ev[1].type, nd::EngineEvent::NeedNext);
  EXPECT_EQ(ev[1].token, 9);
}

TEST(EngineTest, nextTransitionTimeReported) {
  nd::Engine e(kRate, false);
  e.playNow(dec(sine(440, -12, 60, kRate)), 0, fade(50, 60), 1);
  EXPECT_DOUBLE_EQ(e.nextTransitionAtSec(), -1.0);
  e.setNext(dec(sine(440, -12, 5, kRate)), 0, cold(5), 2);
  EXPECT_DOUBLE_EQ(e.nextTransitionAtSec(), 51.0);
}

TEST(EngineTest, resamplesToOutputRate) {
  nd::Engine e(kRate, false);
  e.playNow(dec(sine(440, -12, 1.0, 44100), 44100), 0, cold(1.0), 1);
  auto out = renderSec(e, 1.5);
  size_t nonSilent = 0;
  for (size_t i = 0; i < out.size() / 2; ++i) if (std::fabs(out[2 * i]) > 1e-3f) ++nonSilent;
  EXPECT_NEAR(static_cast<double>(nonSilent), 48000.0 * 0.99, 600.0);  // sine zero crossings excluded
}

TEST(EngineTest, threadedModePlays) {
  nd::Engine e(kRate, true);
  e.playNow(dec(sine(440, -12, 2, kRate)), 0, cold(2), 1);
  std::this_thread::sleep_for(std::chrono::milliseconds(200));  // let the decode thread fill
  std::vector<float> out(kBlock * 2);
  e.render(out.data(), kBlock);
  EXPECT_GT(peak(out.data(), out.size()), 0.1f);
}

TEST(EngineTest, fadingVoiceIsNotMixedTwiceWhenTrackEndsMidBlock) {
  nd::Engine e(kRate, false);
  e.playNow(dec(std::vector<float>(10 * kRate * 2, 0.25f)), 0, cold(10), 1);
  renderSec(e, 1.0);
  // B fails (read error / USB unplug) mid-block while A is still fading out; C follows.
  e.playNow(dec(silence(2, kRate), kRate, /*failAfter=*/5040), 0, cold(2), 2);
  e.setNext(dec(silence(5, kRate)), 0, cold(5), 3);
  auto out = renderSec(e, 0.5);
  for (size_t i = 1; i < out.size() / 2; ++i)
    ASSERT_LE(std::fabs(out[2 * i]), std::fabs(out[2 * (i - 1)]) + 1e-4f) << "fade jumped up at frame " << i;
}
