#include <gtest/gtest.h>

#include <chrono>
#include <cmath>
#include <future>
#include <vector>

#include "nd/engine.h"
#include "signals.h"

using namespace ndtest;

namespace {
constexpr int kRate = 48000;
constexpr int kBlock = 256;
constexpr double kBlockSec = static_cast<double>(kBlock) / kRate;
const double kSineRms = 0.1 / std::sqrt(2.0);  // a -20 dBFS sine
using Ev = nd::EngineEvent;

std::unique_ptr<nd::Decoder> dec(std::vector<float> s) { return std::make_unique<VectorDecoder>(std::move(s), kRate); }

nd::TrackTiming plain(double end) {
  nd::TrackTiming t;
  t.edges.durationSec = t.edges.endOfAudioSec = t.edges.fadeStartSec = end;
  t.edges.outro = nd::Outro::Cold;
  return t;
}
nd::TrackTiming gridded(double end, double bpm, double first = 0) {
  nd::TrackTiming t = plain(end);
  t.grid = nd::BeatGrid{bpm, first, 1.0};
  t.hasGrid = true;
  return t;
}
std::vector<float> onlyChannel(std::vector<float> s, int keep) {
  for (size_t i = 0; i < s.size(); ++i)
    if (static_cast<int>(i % 2) != keep) s[i] = 0.0f;
  return s;
}
std::vector<float> renderSec(nd::Engine& e, double seconds) {
  std::vector<float> out(static_cast<size_t>(seconds * kRate) * 2);
  for (size_t f = 0; f < out.size() / 2; f += kBlock) {
    const int n = static_cast<int>(std::min<size_t>(kBlock, out.size() / 2 - f));
    e.render(out.data() + f * 2, n);
  }
  return out;
}
std::vector<Ev> drain(nd::Engine& e) {
  std::vector<Ev> v;
  Ev ev{};
  while (e.pollEvent(ev)) v.push_back(ev);
  return v;
}
bool has(const std::vector<Ev>& evs, Ev::Type t, int64_t token) {
  for (const auto& ev : evs)
    if (ev.type == t && ev.token == token) return true;
  return false;
}
double rmsCh(const std::vector<float>& s, int ch, double from, double to) {
  double sum = 0;
  size_t n = 0;
  for (size_t i = static_cast<size_t>(from * kRate); i < static_cast<size_t>(to * kRate) && i < s.size() / 2; ++i, ++n)
    sum += s[2 * i + ch] * s[2 * i + ch];
  return std::sqrt(sum / std::max<size_t>(1, n));
}
// Click onsets: first sample above thr after >= 100 ms below it.
std::vector<double> onsets(const std::vector<float>& s, int ch, float thr = 0.05f) {
  std::vector<double> r;
  size_t quiet = static_cast<size_t>(kRate);
  for (size_t i = 0; i < s.size() / 2; ++i) {
    if (std::fabs(s[2 * i + ch]) > thr) {
      if (quiet >= static_cast<size_t>(0.1 * kRate)) r.push_back(static_cast<double>(i) / kRate);
      quiet = 0;
    } else {
      ++quiet;
    }
  }
  return r;
}

// The party plays `song` (token 1); DJ Mode then takes it onto deck A.
void enterWith(nd::Engine& e, std::vector<float> song, const nd::TrackTiming& t) {
  e.playNow(dec(std::move(song)), 0, t, 1);
  renderSec(e, 0.2);
  e.enterDj();
  renderSec(e, 0.05);
  drain(e);
}
// Deck B (token 2), loaded at its start and playing.
void playB(nd::Engine& e, std::vector<float> song, const nd::TrackTiming& t) {
  e.djLoad(1, dec(std::move(song)), 0, t, 2, 0);
  e.djPlay(1, true);
}
}  // namespace

TEST(DjMixer, handoffIsGapless) {
  nd::Engine e(kRate, false);
  e.playNow(dec(sine(440, -12, 10, kRate)), 0, plain(10), 7);
  auto out = renderSec(e, 1.0);
  e.enterDj();
  const auto after = renderSec(e, 1.0);
  out.insert(out.end(), after.begin(), after.end());
  float worst = 0;
  for (size_t i = 1; i < out.size() / 2; ++i) worst = std::max(worst, std::fabs(out[2 * i] - out[2 * i - 2]));
  EXPECT_LT(worst, 0.02f);  // the sine itself moves at most 0.0145 per sample
  EXPECT_NEAR(rmsCh(out, 0, 1.0, 2.0), rmsCh(out, 0, 0.5, 1.0), 1e-4);
  const auto st = e.djStatus();
  EXPECT_EQ(st.mode, 2);
  EXPECT_EQ(st.deck[0].token, 7);
  EXPECT_TRUE(st.deck[0].playing);
  EXPECT_TRUE(st.deck[0].live);
  EXPECT_TRUE(has(drain(e), Ev::DjEntered, 7));
}

TEST(DjMixer, handoffWaitsForAutoMix) {
  const auto out = gridded(40, 124, 0.1), in = gridded(80, 126, 0.2);
  const auto plan = nd::planTransition(out, in, true);
  ASSERT_EQ(plan.kind, nd::TransitionKind::Beatmix);
  const double mixSec = plan.mixBeats * 60.0 / 124;
  nd::Engine e(kRate, false);
  e.playNow(dec(clickTrack(evenBeats(124, 0.1, 40), 40, kRate)), 0, out, 1);
  e.setNext(dec(clickTrack(evenBeats(126, 0.2, 80), 80, kRate)), 0, in, 2);
  renderSec(e, plan.startNextAtSec + 2);
  e.enterDj();
  renderSec(e, 0.1);
  EXPECT_EQ(e.djStatus().mode, 1);
  renderSec(e, mixSec - 2.6);  // just before the mix ends
  EXPECT_EQ(e.djStatus().mode, 1);
  renderSec(e, 1.0);
  const auto st = e.djStatus();
  EXPECT_EQ(st.mode, 2);
  EXPECT_EQ(st.deck[0].token, 2);
  EXPECT_TRUE(has(drain(e), Ev::DjEntered, 2));
}

TEST(DjMixer, deckAAfterHandoffIgnoresPitch) {
  nd::Engine e(kRate, false);
  enterWith(e, sine(440, -12, 10, kRate), plain(10));
  const double p0 = e.djStatus().deck[0].positionSec;
  e.djSetPitch(0, 1.05);
  e.djBend(0, 1);
  e.djSetKeyLock(0, false);
  renderSec(e, 1.0);
  const auto d = e.djStatus().deck[0];
  EXPECT_EQ(d.speed, 1.0);
  EXPECT_FALSE(d.stretched);
  EXPECT_NEAR(d.positionSec - p0, 1.0, kBlockSec);
}

TEST(DjMixer, crossfaderAndFaders) {
  nd::Engine e(kRate, false);
  enterWith(e, onlyChannel(sine(300, -20, 30, kRate), 0), plain(30));
  playB(e, onlyChannel(sine(300, -20, 30, kRate), 1), plain(30));
  e.djSetFader(0, 1);
  e.djSetFader(1, 1);
  auto level = [&](float x) {
    e.djSetCrossfader(x);
    const auto s = renderSec(e, 0.5);
    return std::make_pair(rmsCh(s, 0, 0.3, 0.5) / kSineRms, rmsCh(s, 1, 0.3, 0.5) / kSineRms);
  };
  const auto [a0, b0] = level(0);
  EXPECT_NEAR(a0, 1.0, 0.01);
  EXPECT_LT(b0, 1e-6);
  const auto [a5, b5] = level(0.5f);
  EXPECT_NEAR(a5, 0.7071, 0.01);
  EXPECT_NEAR(b5, 0.7071, 0.05);  // deck B runs through the stretcher
  const auto [a1, b1] = level(1);
  EXPECT_LT(a1, 1e-6);
  EXPECT_NEAR(b1, 1.0, 0.05);
  e.djSetFader(1, 0.5f);
  const auto [ah, bh] = level(1);
  EXPECT_LT(ah, 1e-6);
  EXPECT_NEAR(bh, 0.25, 0.0125);
  EXPECT_NEAR(e.djStatus().deck[1].gain, 0.25, 1e-6);
}

TEST(DjMixer, eqKillsBassOnDeck) {
  nd::Engine e(kRate, false);
  enterWith(e, silence(30, kRate), plain(30));
  playB(e, sine(50, -20, 30, kRate), plain(30));
  e.djSetFader(1, 1);
  e.djSetCrossfader(1);
  const double open = rmsCh(renderSec(e, 1.0), 0, 0.5, 1.0);
  e.djSetEq(1, 0, 1, 1);
  const double killed = rmsCh(renderSec(e, 1.0), 0, 0.5, 1.0);
  EXPECT_LE(linToDb(killed) - linToDb(open), -40.0);
}

TEST(DjMixer, pitchAndBend) {
  nd::Engine e(kRate, false);
  enterWith(e, silence(30, kRate), plain(30));
  e.djSetPitch(1, 1.04);
  playB(e, clickTrack(evenBeats(120, 0.25, 20), 20, kRate), gridded(20, 120, 0.25));
  e.djSetFader(1, 1);
  e.djSetCrossfader(1);
  const auto on = onsets(renderSec(e, 8.0), 0);
  ASSERT_GE(on.size(), 15u);
  // tempo from the whole run; single clicks may move by a few ms (stretcher transient smearing)
  EXPECT_NEAR((on.back() - on.front()) / static_cast<double>(on.size() - 1), 0.5 / 1.04, 0.0005);
  for (size_t k = 1; k < on.size(); ++k) EXPECT_NEAR(on[k] - on[k - 1], 0.5 / 1.04, 0.004) << k;
  EXPECT_DOUBLE_EQ(e.djStatus().deck[1].speed, 1.04);
  e.djBend(1, 1);
  renderSec(e, 0.1);
  EXPECT_NEAR(e.djStatus().deck[1].speed, 1.04 * 1.04, 1e-9);
  e.djBend(1, 0);
  renderSec(e, 0.1);
  EXPECT_NEAR(e.djStatus().deck[1].speed, 1.04, 1e-9);
}

TEST(DjMixer, liveFollowsLouderDeck) {
  nd::Engine e(kRate, false);
  enterWith(e, onlyChannel(sine(300, -20, 30, kRate), 0), plain(30));
  playB(e, onlyChannel(sine(300, -20, 30, kRate), 1), plain(30));
  e.djSetFader(1, 1);
  e.djSetCrossfader(0.3f);
  renderSec(e, 0.1);
  auto st = e.djStatus();
  EXPECT_TRUE(st.deck[0].live);
  EXPECT_FALSE(st.deck[1].live);
  EXPECT_FALSE(st.deck[1].everLive);
  e.djSetCrossfader(0.7f);
  renderSec(e, 0.1);
  st = e.djStatus();
  EXPECT_FALSE(st.deck[0].live);
  EXPECT_TRUE(st.deck[1].live);
  EXPECT_TRUE(st.deck[0].everLive);
  EXPECT_TRUE(st.deck[1].everLive);
}

TEST(DjMixer, testRideDoesNotClearDeckB) {
  nd::Engine e(kRate, false);
  enterWith(e, sine(300, -20, 60, kRate), plain(60));
  playB(e, sine(200, -20, 60, kRate), plain(60));
  e.djSetCrossfader(0.5f);
  e.djSetFader(1, 0.3f);  // audible, never louder than A
  renderSec(e, 2.0);
  e.djSetFader(1, 0);
  renderSec(e, 20.0);
  EXPECT_FALSE(has(drain(e), Ev::DeckDone, 2));
  const auto st = e.djStatus();
  EXPECT_EQ(st.deck[1].token, 2);
  EXPECT_FALSE(st.deck[1].everLive);
}

TEST(DjMixer, barCutDoesNotClearDeckA) {
  nd::Engine e(kRate, false);
  enterWith(e, sine(300, -20, 60, kRate), gridded(60, 120));
  e.djSetFader(0, 0);
  renderSec(e, 15.0);  // 7.5 bars at 120 BPM
  e.djSetFader(0, 1);
  renderSec(e, 1.0);
  EXPECT_FALSE(has(drain(e), Ev::DeckDone, 1));
  e.djSetFader(0, 0);
  renderSec(e, 17.0);
  EXPECT_TRUE(has(drain(e), Ev::DeckDone, 1));
  EXPECT_EQ(e.djStatus().deck[0].token, -1);
}

TEST(DjMixer, deckThatEndsIsCleared) {
  nd::Engine e(kRate, false);
  enterWith(e, sine(300, -20, 30, kRate), plain(30));
  playB(e, sine(200, -20, 3, kRate), plain(3));
  renderSec(e, 3.5);
  EXPECT_TRUE(has(drain(e), Ev::DeckDone, 2));
  EXPECT_EQ(e.djStatus().deck[1].token, -1);
}

TEST(DjMixer, gridlessDeckClearedAfter16s) {
  nd::Engine e(kRate, false);
  enterWith(e, sine(300, -20, 60, kRate), plain(60));
  e.djSetFader(0, 0);
  renderSec(e, 15.0);
  EXPECT_FALSE(has(drain(e), Ev::DeckDone, 1));
  renderSec(e, 2.0);
  EXPECT_TRUE(has(drain(e), Ev::DeckDone, 1));
}

TEST(DjMixer, exitHandsLiveDeckBack) {
  nd::Engine e(kRate, false);
  enterWith(e, onlyChannel(sine(300, -20, 60, kRate), 0), plain(60));
  playB(e, onlyChannel(clickTrack(evenBeats(120, 0.25, 60), 60, kRate), 1), gridded(60, 120, 0.25));
  e.djSetFader(1, 1);
  e.djSetCrossfader(0.75f);  // B live, A still audible
  const double aBefore = rmsCh(renderSec(e, 2.0), 0, 1.5, 2.0);
  auto st = e.djStatus();
  ASSERT_TRUE(st.deck[1].live);
  ASSERT_GT(aBefore, 0.3 * kSineRms);
  const double posB = st.deck[1].positionSec;
  EXPECT_NEAR(e.positionSec(), posB, 1e-9);  // the party position follows the live deck

  e.exitDj();
  const auto s = renderSec(e, 2.0);
  const double mid = rmsCh(s, 0, 0.6, 0.9) / aBefore;  // linear 1.5 s fade from where A was
  EXPECT_GT(mid, 0.3);
  EXPECT_LT(mid, 0.7);
  EXPECT_LT(rmsCh(s, 0, 1.6, 2.0), 1e-6);
  EXPECT_TRUE(has(drain(e), Ev::DjExited, 2));
  EXPECT_EQ(e.djStatus().mode, 0);
  EXPECT_NEAR(e.positionSec(), posB + 2.0, kBlockSec);

  e.setNext(dec(onlyChannel(clickTrack(evenBeats(122, 0.2, 60), 60, kRate), 0)), 0, gridded(60, 122, 0.2), 3);
  EXPECT_EQ(e.nextTransitionKind(), 2);
  renderSec(e, e.nextTransitionAtSec() - e.positionSec() + 0.5);
  EXPECT_TRUE(has(drain(e), Ev::TrackStarted, 3));
}

TEST(DjMixer, pauseSilencesBothDecks) {
  nd::Engine e(kRate, false);
  enterWith(e, onlyChannel(sine(300, -20, 30, kRate), 0), plain(30));
  playB(e, onlyChannel(sine(300, -20, 30, kRate), 1), plain(30));
  e.djSetFader(1, 1);
  e.djSetCrossfader(0.5f);
  renderSec(e, 1.0);
  const auto st0 = e.djStatus();
  e.pause();
  const auto s = renderSec(e, 0.5);
  EXPECT_EQ(rmsCh(s, 0, 0, 0.5) + rmsCh(s, 1, 0, 0.5), 0.0);
  e.resume();
  renderSec(e, 0.5);
  const auto st1 = e.djStatus();
  for (int d = 0; d < 2; ++d) EXPECT_NEAR(st1.deck[d].positionSec - st0.deck[d].positionSec, 0.5, kBlockSec) << d;
}

TEST(DjMixer, parameterSpamNeverBlocks) {
  nd::Engine e(kRate, false);
  enterWith(e, sine(300, -20, 30, kRate), plain(30));
  auto spam = std::async(std::launch::async, [&e] {
    for (int i = 0; i < 10000; ++i) {
      e.djSetFader(i % 2, static_cast<float>(i % 100) / 99.0f);
      e.djSetEq(i % 2, 1.0f, static_cast<float>(i % 3) / 2.0f, 1.0f);
    }
  });
  ASSERT_EQ(spam.wait_for(std::chrono::seconds(2)), std::future_status::ready);
}

TEST(DjMixer, loopHoldsEightBeats) {
  nd::Engine e(kRate, false);
  enterWith(e, silence(40, kRate), plain(40));
  playB(e, clickTrack(evenBeats(120, 0, 40), 40, kRate), gridded(40, 120));
  while (e.djStatus().deck[1].positionSec < 10.1) renderSec(e, 0.01);
  e.djSetLoop(1, 8);  // nearest beat 10.0, 8 beats = 4 s
  double lo = 1e9, hi = 0;
  for (int i = 0; i < 120; ++i) {
    renderSec(e, 0.1);
    lo = std::min(lo, e.djStatus().deck[1].positionSec);
    hi = std::max(hi, e.djStatus().deck[1].positionSec);
  }
  EXPECT_GE(lo, 10.0);
  EXPECT_LT(lo, 10.5);  // it went round
  EXPECT_LT(hi, 14.0);
  EXPECT_GT(hi, 13.5);
  EXPECT_EQ(e.djStatus().deck[1].loopBeats, 8);
  e.djSetLoop(1, 0);
  renderSec(e, 6.0);
  EXPECT_GT(e.djStatus().deck[1].positionSec, 14.5);
  EXPECT_EQ(e.djStatus().deck[1].loopBeats, 0);
}

TEST(DjMixer, setGridMovesBeatsWithoutReload) {
  nd::Engine e(kRate, false);
  enterWith(e, silence(40, kRate), plain(40));
  playB(e, clickTrack(evenBeats(120, 0, 40), 40, kRate), gridded(40, 120));
  while (e.djStatus().deck[1].positionSec < 10.1) renderSec(e, 0.01);
  const int64_t token = e.djStatus().deck[1].token;
  e.djSetLoop(1, 4);  // nearest beat 10.0, 4 beats at 120 = 2 s
  double hi = 0;
  for (int i = 0; i < 40; ++i) { renderSec(e, 0.1); hi = std::max(hi, e.djStatus().deck[1].positionSec); }
  EXPECT_LT(hi, 12.0);
  EXPECT_GT(hi, 11.5);
  e.djSetLoop(1, 0);
  nd::BeatGrid g;
  g.bpm = 60;
  g.firstBeatSec = 0;
  g.steadiness = 1;
  g.downbeatPhase = 0;
  e.djSetGrid(1, g);
  const double before = e.djStatus().deck[1].positionSec;
  renderSec(e, 0.1);
  EXPECT_NEAR(e.djStatus().deck[1].positionSec - before, 0.1, 0.03);  // no reload: the song carries on
  EXPECT_EQ(e.djStatus().deck[1].token, token);
  const double at = e.djStatus().deck[1].positionSec;
  e.djSetLoop(1, 4);  // 4 beats at 60 = 4 s from the nearest whole second
  double lo = 1e9;
  hi = 0;
  for (int i = 0; i < 100; ++i) {
    renderSec(e, 0.1);
    lo = std::min(lo, e.djStatus().deck[1].positionSec);
    hi = std::max(hi, e.djStatus().deck[1].positionSec);
  }
  const double start = std::round(at);
  EXPECT_NEAR(lo, start, 0.15);
  EXPECT_NEAR(hi, start + 4.0, 0.15);
}

TEST(DjMixer, syncMatchesTempoAndPhase) {
  nd::Engine e(kRate, false);
  enterWith(e, onlyChannel(clickTrack(evenBeats(124, 0, 60), 60, kRate), 0), gridded(60, 124));
  const double beatA = 60.0 / 124, beatB = 60.0 / 126;
  const double phA = std::fmod(e.djStatus().deck[0].positionSec / beatA, 1.0);
  const double firstB = beatB * (1.0 - std::fmod(phA + 0.2, 1.0));  // B starts 0.2 beat ahead of A
  playB(e, onlyChannel(clickTrack(evenBeats(126, firstB, 40), 40, kRate), 1), gridded(40, 126, firstB));
  e.djSetFader(1, 1);
  e.djSetCrossfader(0.5f);
  e.djSync(1);
  renderSec(e, 4.0);
  EXPECT_NEAR(e.djStatus().deck[1].speed, 124.0 / 126, 0.001);
  const auto s = renderSec(e, 3.0);
  const auto a = onsets(s, 0, 0.03f), b = onsets(s, 1, 0.03f);
  ASSERT_GE(b.size(), 5u);
  for (double t : b) {
    double best = 1e9;
    for (double u : a) best = std::min(best, std::fabs(u - t));
    EXPECT_LE(best, 0.010) << t;
  }
}

TEST(DjMixer, syncedStartLandsOnTheBar) {
  nd::TrackTiming ta = gridded(60, 124, 0.1), tb = gridded(40, 126, 0.3);
  ta.grid.downbeatPhase = 1;  // A's "one" is its 2nd beat
  tb.grid.downbeatPhase = 2;
  nd::Engine e(kRate, false);
  enterWith(e, onlyChannel(clickTrack(evenBeats(124, 0.1, 60), 60, kRate), 0), ta);
  const double cueB = 0.3 + 2 * 60.0 / 126 - 0.1;  // just before B's first "one"
  e.djLoad(1, dec(onlyChannel(clickTrack(evenBeats(126, 0.3, 40), 40, kRate), 1)), 0, tb, 2, cueB);
  e.djSetFader(1, 1);
  e.djSetCrossfader(0.5f);
  e.djSync(1);
  renderSec(e, 0.737);  // any moment
  const double pA = e.djStatus().deck[0].positionSec;
  e.djPlay(1, true);
  const auto b = onsets(renderSec(e, 3.0), 1, 0.03f);
  ASSERT_FALSE(b.empty());
  const double beatA = 60.0 / 124;
  double best = 1e9;
  for (int k = 0; k < 40; ++k) best = std::min(best, std::fabs(0.1 + (1 + 4 * k) * beatA - pA - b[0]));
  EXPECT_LE(best, 0.010);
  EXPECT_NEAR(e.djStatus().deck[1].speed, 124.0 / 126, 1e-9);
}

TEST(DjMixer, syncClampsToRange) {
  nd::Engine e(kRate, false);
  enterWith(e, clickTrack(evenBeats(140, 0, 60), 60, kRate), gridded(60, 140));
  e.djLoad(1, dec(clickTrack(evenBeats(100, 0, 30), 30, kRate)), 0, gridded(30, 100), 2, 0);
  e.djSync(1);
  renderSec(e, 0.1);
  EXPECT_NEAR(e.djStatus().deck[1].speed, 1.16, 1e-9);
}

TEST(DjMixer, gridlessDeckSyncAndLoopAreNoOps) {
  nd::Engine e(kRate, false);
  enterWith(e, clickTrack(evenBeats(124, 0, 60), 60, kRate), gridded(60, 124));
  playB(e, sine(300, -20, 30, kRate), plain(30));
  e.djSync(1);
  e.djSetLoop(1, 8);
  renderSec(e, 5.0);
  const auto d = e.djStatus().deck[1];
  EXPECT_EQ(d.speed, 1.0);
  EXPECT_EQ(d.loopBeats, 0);
  EXPECT_NEAR(d.positionSec, 5.0, kBlockSec);
}

TEST(DjMixer, autoWhileLoopingReleasesTheLoop) {
  nd::Engine e(kRate, false);
  enterWith(e, silence(40, kRate), plain(40));
  playB(e, clickTrack(evenBeats(120, 0, 40), 40, kRate), gridded(40, 120));
  e.djSetFader(1, 1);
  e.djSetCrossfader(1);  // B live
  while (e.djStatus().deck[1].positionSec < 10.1) renderSec(e, 0.01);
  e.djSetLoop(1, 4);
  renderSec(e, 0.5);
  ASSERT_EQ(e.djStatus().deck[1].loopBeats, 4);
  e.exitDj();
  renderSec(e, 6.0);
  EXPECT_EQ(e.djStatus().mode, 0);
  EXPECT_GT(e.positionSec(), 14.5);  // the party's song carried on past the loop instead of repeating it
}

TEST(DjMixer, loopPastTheEndIsRefused) {
  nd::Engine e(kRate, false);
  enterWith(e, silence(40, kRate), plain(40));
  playB(e, clickTrack(evenBeats(120, 0, 12), 12, kRate), gridded(12, 120));
  while (e.djStatus().deck[1].positionSec < 9.1) renderSec(e, 0.01);
  e.djSetLoop(1, 16);  // 8 s from 9.0 would run past the end at 12 s
  renderSec(e, 0.1);
  EXPECT_EQ(e.djStatus().deck[1].loopBeats, 0);
  e.djSetLoop(1, 4);  // 2 s fits
  renderSec(e, 0.1);
  EXPECT_EQ(e.djStatus().deck[1].loopBeats, 4);
}

// The safety net can hand back after the planner's beatmix start: a beatmix can't line up any more.
TEST(DjMixer, lateHandbackFadesInsteadOfBeatmixing) {
  nd::Engine e(kRate, false);
  enterWith(e, onlyChannel(clickTrack(evenBeats(120, 0.25, 60), 60, kRate), 0), gridded(60, 120, 0.25));
  e.exitDj();
  renderSec(e, 2.0);
  ASSERT_EQ(e.djStatus().mode, 0);
  auto next = [] { return dec(onlyChannel(clickTrack(evenBeats(122, 0.2, 60), 60, kRate), 1)); };
  e.setNext(next(), 0, gridded(60, 122, 0.2), 3);
  ASSERT_EQ(e.nextTransitionKind(), 2);
  const double at = e.nextTransitionAtSec();
  e.clearNext();
  renderSec(e, at - e.positionSec() + 1.0);
  e.setNext(next(), 0, gridded(60, 122, 0.2), 3);
  const auto s = renderSec(e, 4.0);
  EXPECT_TRUE(has(drain(e), Ev::TrackStarted, 3));
  EXPECT_LT(rmsCh(s, 0, 3.0, 4.0), 1e-4);  // the outgoing song is gone after a short crossfade
  EXPECT_GT(rmsCh(s, 1, 3.0, 4.0), 0.01);  // the incoming song plays
}
