#include <gtest/gtest.h>

#include <chrono>
#include <cmath>
#include <string>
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

// ---------------- Beatmix ----------------
namespace {
std::vector<float> onlyChannel(std::vector<float> s, int keep) {
  for (size_t i = 0; i < s.size(); ++i)
    if (static_cast<int>(i % 2) != keep) s[i] = 0.0f;
  return s;
}
nd::TrackTiming timing(nd::EdgeAnalysis e, double bpm, double first) {
  nd::TrackTiming t;
  t.edges = e;
  t.grid = nd::BeatGrid{bpm, first, 1.0};
  t.hasGrid = true;
  return t;
}
// Onset times (s) in one channel: first sample above thr after >= 100 ms below it.
std::vector<double> onsets(const std::vector<float>& s, int ch, double from, double to, float thr = 0.01f) {
  std::vector<double> r;
  size_t quiet = 0;
  for (size_t i = static_cast<size_t>(from * kRate); i < static_cast<size_t>(to * kRate) && i < s.size() / 2; ++i) {
    if (std::fabs(s[2 * i + ch]) > thr) {
      if (quiet >= static_cast<size_t>(0.1 * kRate)) r.push_back(static_cast<double>(i) / kRate);
      quiet = 0;
    } else {
      ++quiet;
    }
  }
  return r;
}
// Time of each click's peak: unlike a fixed-threshold onset, it doesn't move with gain.
std::vector<double> peaks(const std::vector<float>& s, int ch, double from, double to, float thr) {
  auto r = onsets(s, ch, from, to, thr);
  for (double& t : r) {
    size_t best = static_cast<size_t>(t * kRate);
    for (size_t i = best; i < best + static_cast<size_t>(0.03 * kRate) && i < s.size() / 2; ++i)
      if (std::fabs(s[2 * i + ch]) > std::fabs(s[2 * best + ch])) best = i;
    t = static_cast<double>(best) / kRate;
  }
  return r;
}
double rmsCh(const std::vector<float>& s, int ch, double from, double to) {
  double sum = 0;
  size_t n = 0;
  for (size_t i = static_cast<size_t>(from * kRate); i < static_cast<size_t>(to * kRate) && i < s.size() / 2; ++i, ++n)
    sum += s[2 * i + ch] * s[2 * i + ch];
  return std::sqrt(sum / std::max<size_t>(1, n));
}

struct MixSetup {
  nd::TrackTiming out = timing(cold(40), 124, 0.1);
  nd::TrackTiming in = timing(cold(80), 126, 0.2);
  nd::TransitionPlan plan = nd::planTransition(out, in, true);
  double mixStart() const { return plan.startNextAtSec; }
  double mixEnd() const { return plan.startNextAtSec + plan.mixBeats * 60.0 / 124; }
};
}  // namespace

// Offsets (s) between each incoming click (channel `in`) and the nearest outgoing click (channel `out`),
// over the overlap: incoming clicks heard from `from` until half a beat after the last outgoing click.
std::vector<double> mixOffsets(const std::vector<float>& s, int out, int in, double from, double beatSec) {
  const double to = static_cast<double>(s.size() / 2) / kRate;
  const auto o = peaks(s, out, std::max(0.0, from - beatSec), to, 0.01f);
  const auto i = peaks(s, in, from, to, 0.01f);
  std::vector<double> r;
  if (o.empty()) return r;
  for (double t : i) {
    if (t > o.back() + beatSec / 2) break;
    double best = 1e9;
    for (double l : o) best = std::min(best, std::fabs(l - t));
    r.push_back(best);
  }
  return r;
}

void expectAligned(const std::vector<double>& offs, size_t minBeats, const std::string& what) {
  ASSERT_GE(offs.size(), minBeats) << what;
  double sum = 0;
  for (size_t k = 0; k < offs.size(); ++k) {
    EXPECT_LE(offs[k], 0.020) << what << " beat " << k;
    sum += offs[k];
  }
  EXPECT_LE(sum / offs.size(), 0.005) << what;
}

TEST(EngineBeatmix, beatmixStaysAlignedWithin20ms) {
  // across the planner's whole +-6% window, both directions
  for (auto [outBpm, inBpm] : std::vector<std::pair<double, double>>{{124, 126}, {100, 105.5}, {90, 95}, {100, 94.5}}) {
    const auto out = timing(cold(40), outBpm, 0.1), in = timing(cold(80), inBpm, 0.2);
    const auto plan = nd::planTransition(out, in, true);
    const std::string what = std::to_string(outBpm) + "->" + std::to_string(inBpm);
    ASSERT_EQ(plan.kind, nd::TransitionKind::Beatmix) << what;
    nd::Engine e(kRate, false);
    e.playNow(dec(onlyChannel(clickTrack(evenBeats(outBpm, 0.1, 40), 40, kRate), 0)), 0, out, 1);
    e.setNext(dec(onlyChannel(clickTrack(evenBeats(inBpm, 0.2, 80), 80, kRate), 1)), 0, in, 2);
    EXPECT_EQ(e.nextTransitionKind(), 2) << what;
    const auto s = renderSec(e, 41);
    expectAligned(mixOffsets(s, 0, 1, plan.startNextAtSec - 0.05, 60.0 / outBpm), plan.mixBeats - 4, what);
    bool started = false;
    for (const auto& ev : drain(e)) started |= ev.type == nd::EngineEvent::TrackStarted && ev.token == 2;
    EXPECT_TRUE(started) << what;
  }
}

// The song that came in stretched is the next mix's outgoing song: its beats must still be where we think.
TEST(EngineBeatmix, secondMixInAChainStaysAligned) {
  const auto a = timing(cold(40), 100, 0.1), b = timing(cold(70), 105.5, 0.2), c = timing(cold(60), 100, 0.15);
  nd::Engine e(kRate, false);
  e.playNow(dec(onlyChannel(clickTrack(evenBeats(100, 0.1, 40), 40, kRate), 0)), 0, a, 1);
  e.setNext(dec(onlyChannel(clickTrack(evenBeats(105.5, 0.2, 70), 70, kRate), 1)), 0, b, 2);
  auto first = renderSec(e, 41);
  bool bStarted = false;
  for (const auto& ev : drain(e)) bStarted |= ev.type == nd::EngineEvent::TrackStarted && ev.token == 2;
  ASSERT_TRUE(bStarted);
  e.setNext(dec(onlyChannel(clickTrack(evenBeats(100, 0.15, 60), 60, kRate), 0)), 0, c, 3);
  ASSERT_EQ(e.nextTransitionKind(), 2);
  const double toNext = e.nextTransitionAtSec() - e.positionSec();
  ASSERT_GT(toNext, 0);
  const auto s = renderSec(e, toNext * 1.1 + 25);
  const auto plan = nd::planTransition(b, c, true);
  expectAligned(mixOffsets(s, 1, 0, 0.0, 60.0 / 105.5), plan.mixBeats - 4, "second mix");
}

TEST(EngineBeatmix, bassSwapAtMidpoint) {
  MixSetup m;
  const double mid = (m.mixStart() + m.mixEnd()) / 2;
  {  // incoming bass is held back until the midpoint
    nd::Engine e(kRate, false);
    e.playNow(dec(silence(40, kRate)), 0, m.out, 1);
    e.setNext(dec(sine(60, -12, 80, kRate)), 0, m.in, 2);
    auto out = renderSec(e, m.mixEnd() + 0.5);
    EXPECT_LT(linToDb(rmsCh(out, 0, m.mixStart() + 0.1, mid - 0.1)) - linToDb(rmsCh(out, 0, mid + 0.1, m.mixEnd())), -30);
  }
  {  // outgoing bass is cut after the midpoint
    nd::Engine e(kRate, false);
    e.playNow(dec(sine(60, -12, 40, kRate)), 0, m.out, 1);
    e.setNext(dec(silence(80, kRate)), 0, m.in, 2);
    auto out = renderSec(e, m.mixEnd() + 0.5);
    EXPECT_LT(linToDb(rmsCh(out, 0, mid + 0.1, m.mixEnd())) - linToDb(rmsCh(out, 0, m.mixStart() + 0.1, mid - 0.1)), -30);
  }
}

TEST(EngineBeatmix, tempoRampsBackAfterMix) {
  MixSetup m;
  nd::Engine e(kRate, false);
  e.playNow(dec(silence(40, kRate)), 0, m.out, 1);
  e.setNext(dec(onlyChannel(clickTrack(evenBeats(126, 0.2, 80), 80, kRate), 1)), 0, m.in, 2);
  const double settled = m.mixEnd() + 32 * 60.0 / 124 + 1;
  auto out = renderSec(e, settled + 8);
  const auto r = onsets(out, 1, settled, settled + 8);
  ASSERT_GE(r.size(), 10u);
  for (size_t i = 1; i < r.size(); ++i) EXPECT_NEAR(r[i] - r[i - 1], 60.0 / 126, 0.002) << i;
}

TEST(EngineBeatmix, skipDuringBeatmixStartsNextCleanly) {
  MixSetup m;
  nd::Engine e(kRate, false);
  e.playNow(dec(sine(440, -12, 40, kRate)), 0, m.out, 1);
  e.setNext(dec(sine(550, -12, 80, kRate)), 0, m.in, 2);
  renderSec(e, m.mixStart() + 4);
  e.setNext(dec(sine(660, -12, 30, kRate)), 0, cold(30), 3);
  e.skip();
  auto out = renderSec(e, 2.0);
  for (double t = 0; t < 1.95; t += 0.01) ASSERT_GT(rmsDb(out, t, 0.01), -50) << "gap at " << t;
  EXPECT_LT(rmsCh(out, 0, 0.5, 1.5) / rmsCh(out, 0, 0.0, 0.01), 10.0);  // sanity: still one song's level
  drain(e);
  EXPECT_EQ(e.liveVoiceCount(), 1u);
}

TEST(EngineBeatmix, beatmixDisallowedFades) {
  MixSetup m;
  nd::Engine e(kRate, false);
  e.setBeatmixAllowed(false);
  e.playNow(dec(sine(440, -12, 40, kRate)), 0, timing(fade(30, 40), 124, 0.1), 1);
  e.setNext(dec(sine(550, -12, 80, kRate)), 0, m.in, 2);
  EXPECT_EQ(e.nextTransitionKind(), 1);
  EXPECT_NEAR(e.nextTransitionAtSec(), 31.0, 1e-9);
}

TEST(EngineClicks, clicksAreReportedAtTheirFrames) {
  nd::Engine e(kRate, false);
  e.playNow(dec(sine(440, -12, 40, kRate)), 0, cold(40), 1);
  renderSec(e, 1.0);
  const double posBefore = e.positionSec();
  const int64_t start = e.framesRendered();
  EXPECT_EQ(start, static_cast<int64_t>(kRate));
  e.startClicks(120);
  auto out = renderSec(e, 3.0);
  int64_t frames[16];
  const int n = e.clickFrames(frames, 16);
  ASSERT_EQ(n, 6);
  for (int i = 0; i < n; ++i) EXPECT_EQ(frames[i], start + i * 24000) << i;
  // a click sounds at each reported frame, and the music is paused in between
  for (int i = 0; i < n; ++i) {
    const size_t f = static_cast<size_t>(frames[i] - start);
    EXPECT_GT(rmsCh(out, 0, f / double(kRate), f / double(kRate) + 0.005), 0.05) << i;
    EXPECT_LT(rmsCh(out, 0, f / double(kRate) + 0.1, f / double(kRate) + 0.45), 1e-6) << i;
  }
  EXPECT_NEAR(e.positionSec(), posBefore, 1e-9);
  e.stopClicks();
  out = renderSec(e, 0.5);
  EXPECT_GT(rmsCh(out, 0, 0.1, 0.5), 0.05);  // music resumes
  EXPECT_GT(e.positionSec(), posBefore + 0.4);
  EXPECT_EQ(e.clickFrames(frames, 16), 0);
}

// Rapid skips put several songs in fade-out at once; none may be cut off mid-fade (a hard drop clicks).
TEST(EngineTest, rapidSkipsNeverCutAFadeShort) {
  nd::Engine e(kRate, false);
  // songs 2..5 open with a second of silence, so no song's start can mask a cut-off fade
  auto flat = [](double lead) {
    return dec(concat(silence(lead, kRate), std::vector<float>(static_cast<size_t>(20 * kRate) * 2, 0.1f)));
  };
  e.playNow(flat(0), 0, cold(20), 1);
  std::vector<float> out;
  auto play = [&](double sec) { out = concat(out, renderSec(e, sec)); };
  play(0.1);
  for (int64_t t = 2; t <= 5; ++t) {
    e.setNext(flat(1.0), 0, cold(21), t);
    e.skip();
    play(0.05);
  }
  play(0.5);
  float worstDrop = 0;
  for (size_t i = 1; i < out.size() / 2; ++i) worstDrop = std::max(worstDrop, out[2 * (i - 1)] - out[2 * i]);
  EXPECT_LT(worstDrop, 0.01f);
}

TEST(EngineTest, recordingCopiesTheOutput) {
  nd::Engine e(kRate, false);
  e.playNow(dec(sine(440, -12, 5, kRate)), 0, cold(5), 1);
  e.startRecording();
  std::vector<float> rendered, recorded, block(kBlock * 2), got(4096 * 2);
  for (int b = 0; b < kRate / kBlock; ++b) {
    e.render(block.data(), kBlock);
    rendered.insert(rendered.end(), block.begin(), block.end());
    for (int n; (n = e.recordedFrames(got.data(), 4096)) > 0;) recorded.insert(recorded.end(), got.begin(), got.begin() + n * 2);
  }
  EXPECT_EQ(recorded, rendered);
  EXPECT_EQ(e.recordDroppedFrames(), 0);
}

namespace {
std::vector<float> recordSec(nd::Engine& e, double seconds, std::vector<float>* outRendered = nullptr) {
  std::vector<float> recorded, block(kBlock * 2), got(4096 * 2);
  for (int b = 0; b < static_cast<int>(seconds * kRate / kBlock); ++b) {
    e.render(block.data(), kBlock);
    if (outRendered) outRendered->insert(outRendered->end(), block.begin(), block.end());
    for (int n; (n = e.recordedFrames(got.data(), 4096)) > 0;) recorded.insert(recorded.end(), got.begin(), got.begin() + n * 2);
  }
  return recorded;
}
}  // namespace

TEST(EngineTest, RecordingIsPreEqAndPreVolume) {
  nd::Engine plain(kRate, false);
  plain.playNow(dec(sine(440, -12, 3, kRate)), 0, cold(3), 1);
  plain.startRecording();
  const auto a = recordSec(plain, 1.0);
  nd::Engine shaped(kRate, false);
  const float up[nd::kEqBands] = {12, 12, 12, 12, 12};
  shaped.setSpeakerEq(up, true);
  shaped.setMasterGain(0.2f);
  shaped.playNow(dec(sine(440, -12, 3, kRate)), 0, cold(3), 1);
  shaped.startRecording();
  std::vector<float> heard;
  const auto b = recordSec(shaped, 1.0, &heard);
  ASSERT_EQ(a.size(), b.size());
  for (size_t i = 0; i < a.size(); ++i) ASSERT_NEAR(a[i], b[i], 1e-4) << i;
  EXPECT_LT(rmsDb(heard, 0.5, 0.4), rmsDb(a, 0.5, 0.4) - 6.0);  // the speaker path did change
}

TEST(EngineTest, RecordingNeverClips) {
  nd::Engine e(kRate, false);
  e.playNow(dec(sine(440, 6, 3, kRate)), 0, cold(3), 1);  // +6 dBFS: way over full scale
  e.startRecording();
  const auto rec = recordSec(e, 1.0);
  EXPECT_LE(peak(rec.data(), rec.size()), static_cast<float>(dbToLin(nd::kCeilingDbtp)) + 1e-3f);
}

TEST(EngineTest, AllBandsMaxedNeverExceedsCeiling) {
  nd::Engine e(kRate, false);
  const float up[nd::kEqBands] = {12, 12, 12, 12, 12};
  e.setSpeakerEq(up, false);
  e.playNow(dec(sine(100, 0, 3, kRate)), 0, cold(3), 1);
  const auto out = renderSec(e, 2.0);
  EXPECT_LE(peak(out.data(), out.size()), static_cast<float>(dbToLin(nd::kCeilingDbtp)) + 1e-3f);
}

TEST(EngineTest, LastCallFadeReachesSilence) {
  nd::Engine e(kRate, false);
  e.playNow(dec(sine(440, -12, 40, kRate)), 0, cold(40), 1);
  const auto before = renderSec(e, 1.0);
  e.startRecording();  // aligned with the fade's start, like `heard`
  e.lastCallFade(30.0);
  std::vector<float> heard;
  const auto rec = recordSec(e, 32.0, &heard);
  const double start = std::pow(10.0, rmsDb(before, 0.5, 0.4) / 20.0);
  const double mid = std::pow(10.0, rmsDb(heard, 15.0, 0.2) / 20.0);
  EXPECT_GT(mid, 0.1 * start);
  EXPECT_LT(mid, 0.6 * start);
  for (size_t i = static_cast<size_t>(30.05 * kRate); i < heard.size() / 2; ++i) ASSERT_EQ(heard[2 * i], 0.0f) << i;
  for (size_t i = static_cast<size_t>(30.05 * kRate); i < rec.size() / 2; ++i) ASSERT_EQ(rec[2 * i], 0.0f) << i;
}

TEST(EngineTest, CancelLastCallRestoresLevel) {
  nd::Engine e(kRate, false);
  e.playNow(dec(sine(440, -12, 20, kRate)), 0, cold(20), 1);
  const auto before = renderSec(e, 1.0);
  e.lastCallFade(30.0);
  renderSec(e, 10.0);
  e.cancelLastCallFade();
  const auto after = renderSec(e, 2.0);
  EXPECT_NEAR(rmsDb(after, 1.0, 0.5), rmsDb(before, 0.5, 0.4), 0.5);
}

TEST(EngineTest, recordingDropsWhenNotDrained) {
  nd::Engine e(kRate, false);
  e.playNow(dec(sine(440, -12, 10, kRate)), 0, cold(10), 1);
  e.startRecording();
  const auto out = renderSec(e, 6.0);
  EXPECT_NEAR(static_cast<double>(e.recordDroppedFrames()), 2.0 * kRate, kBlock);
  EXPECT_GT(rmsDb(out, 5.0, 0.5), -20.0);  // playback unaffected
  e.stopRecording();
}

TEST(EngineTest, mixingWhileTheOutgoingSongIsAudible) {
  nd::Engine e(kRate, false);
  e.playNow(dec(sine(440, -12, 10, kRate)), 0, cold(10), 1);
  e.setNext(dec(sine(440, -12, 10, kRate)), 0, cold(10), 2);
  renderSec(e, 1.0);
  EXPECT_FALSE(e.mixing());
  e.skip();  // 1.5 s fade-out of song 1 under song 2
  renderSec(e, 0.5);
  EXPECT_TRUE(e.mixing());
  renderSec(e, 1.5);
  EXPECT_FALSE(e.mixing());
}

TEST(EngineTest, playNowStartsWhereToldAndKeepsTheEdges) {  // a seek: the edges still plan the next mix
  nd::Engine e(kRate, false);
  e.playNow(dec(sine(440, -12, 10, kRate)), 0, cold(10), 1, 5.0);
  renderSec(e, 0.5);
  EXPECT_NEAR(e.positionSec(), 5.5, 0.05);
}

TEST(EngineTest, dropAllStopsEverySongAtOnce) {  // Start after Stop must not play the old song's fade-out
  nd::Engine e(kRate, false);
  e.playNow(dec(sine(440, -12, 10, kRate)), 0, cold(10), 1);
  renderSec(e, 1.0);
  e.dropAll();
  e.pause();
  renderSec(e, 0.1);
  e.playNow(dec(silence(5, kRate)), 0, cold(5), 2);
  e.resume();
  auto out = renderSec(e, 0.5);
  EXPECT_LT(rmsDb(out, 0.0, 0.5), -80.0);
}

TEST(EngineTest, playNowWhilePausedWaitsSilentlyAtTheNewSpot) {  // a jump while paused stays paused, then plays clean
  nd::Engine e(kRate, false);
  e.playNow(dec(sine(440, -12, 10, kRate)), 0, cold(10), 1);
  renderSec(e, 1.0);
  e.pause();
  e.playNow(dec(silence(10, kRate)), 0, cold(10), 2, 3.0);
  renderSec(e, 0.1);
  EXPECT_NEAR(e.positionSec(), 3.0, 0.05);
  e.resume();
  auto out = renderSec(e, 0.5);
  EXPECT_LT(rmsDb(out, 0.0, 0.5), -80.0);
}
