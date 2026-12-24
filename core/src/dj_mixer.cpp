#include "dj_mixer.h"

#include <algorithm>
#include <cmath>

namespace nd {

void DjMixer::reset() {
  fader[0] = 1.0f;
  fader[1] = 0.0f;
  xfader = 0.0f;
  for (auto& d : eq)
    for (auto& b : d) b = 1.0f;
  for (int d = 0; d < 2; ++d) {
    pitch[d] = 1.0;
    bend[d] = 0;
  }
}

float DjMixer::targetGain(int d) const {
  const float f = fader[d].load(std::memory_order_relaxed);
  const double x = xfader.load(std::memory_order_relaxed) * M_PI / 2;
  return f * f * static_cast<float>(d == 0 ? std::cos(x) : std::sin(x));
}

double DjMixer::barsLimitSec(const Deck& k) const {
  if (!k.v->hasGrid || k.v->grid.bpm <= 0) return 16.0;
  return 32 * 60.0 / (k.v->grid.bpm * k.v->speed());  // 8 bars at the deck's effective tempo
}

void DjMixer::clear(int d) {
  host_.emit(EngineEvent::DeckDone, deck_[d].v->token());
  drop(d);
}

void DjMixer::drop(int d) {
  host_.retire(deck_[d].v);
  deck_[d] = Deck{};
}

void DjMixer::enter(Voice* a) {
  if (deck_[0].v) drop(0);  // a song loaded onto A while waiting for the mix
  deck_[0].v = a;
  deck_[0].playing = deck_[0].everLive = a != nullptr;
  deck_[0].locked = true;
  keyLock_[0] = keyLock_[1] = true;
  if (deck_[1].v) deck_[1].v->setKeyLock(true);
  for (int d = 0; d < 2; ++d) gain_[d] = targetGain(d);
  live_ = 0;
  exiting_ = false;
}

void DjMixer::dropAll() {
  for (int d = 0; d < 2; ++d)
    if (deck_[d].v) drop(d);
  exiting_ = false;
}

void DjMixer::load(int d, Voice* v) {
  if (exiting_) {
    host_.retire(v);
    return;
  }
  Deck& k = deck_[d];
  if (k.v && k.playing && gain_[d] >= kSilent) {
    host_.fadeOut(k.v, 0.3, gain_[d]);
  } else if (k.v) {
    host_.retire(k.v);
  }
  k = Deck{};
  k.v = v;
  v->setKeyLock(keyLock_[d]);
}

namespace {
double wrapPos(double x, double m) { return x - m * std::floor(x / m); }  // [0, m)
}  // namespace

bool DjMixer::bars(const Deck& a, const Deck& b) {
  auto sure = [](const Deck& k) { return k.v->grid.downbeatPhase >= 0 && k.v->grid.downbeatPhase <= 3; };
  return sure(a) && sure(b);
}

double DjMixer::phase(const Deck& k, double m) {
  const BeatGrid& g = k.v->grid;
  const double beats = (k.v->positionSec() - g.firstBeatSec) * g.bpm / 60.0 - (m == 4 ? g.downbeatPhase : 0);
  return wrapPos(beats, m);
}

void DjMixer::play(int d, bool on) {
  Deck& k = deck_[d];
  if (!k.v || exiting_) return;
  k.startIn = 0;
  const Deck& o = deck_[1 - d];
  if (on && !k.playing && k.syncStart && hasBeats(o) && o.playing) {
    const double m = bars(k, o) ? 4 : 1;
    const double ahead = wrapPos(phase(k, m) - phase(o, m), m);  // beats the other deck plays before ours
    k.startIn = std::llround(ahead * 60.0 / (o.v->grid.bpm * o.v->speed()) * rate_);
  }
  if (on) k.syncStart = false;
  k.playing = on;
}

void DjMixer::loop(int d, int beats) {
  Deck& k = deck_[d];
  if (!hasBeats(k)) return;
  if (beats <= 0) {
    k.v->clearLoop();
    k.loopBeats = 0;
    return;
  }
  const BeatGrid& g = k.v->grid;
  const double p = 60.0 / g.bpm, len = beats * p;
  const double end = k.v->edges().endOfAudioSec;  // a loop past the audio would play silence and never wrap
  const double nearest = g.firstBeatSec + std::round((k.v->positionSec() - g.firstBeatSec) / p) * p;
  for (double s : {k.loopBeats > 0 ? k.loopStart : nearest, nearest, nearest + p}) {
    if (end > 0 && s + len > end) continue;
    if (k.v->setLoop(s, len)) {
      k.loopStart = s;
      k.loopBeats = beats;
      return;
    }
  }
}

void DjMixer::setGrid(int d, const BeatGrid& g) {
  Deck& k = deck_[d];
  if (!k.v) return;
  k.v->grid = g;
  k.v->hasGrid = g.bpm > 0;
}

void DjMixer::sync(int d) {
  Deck& k = deck_[d];
  const Deck& o = deck_[1 - d];
  if (!hasBeats(k) || !hasBeats(o) || k.locked || !k.v->stretched()) return;
  const double target = o.v->grid.bpm * o.v->speed() / k.v->grid.bpm;
  const double ratio = std::clamp(target, kMinPitch, kMaxPitch);
  pitch[d].store(ratio);
  k.autoBendLeft = 0;
  if (ratio != target) return;  // tempo cannot match, so neither can the beats
  if (!k.playing) {
    k.syncStart = true;
    return;
  }
  if (!o.playing) return;
  const double m = bars(k, o) ? 4 : 1;
  double e = wrapPos(phase(k, m) - phase(o, m), m);
  if (e >= m / 2) e -= m;  // [-m/2, m/2): positive = ours is ahead, slow down
  k.autoBend = e > 0 ? -1 : 1;
  k.autoBendLeft = std::llround(std::fabs(e) * 60.0 / (o.v->grid.bpm * o.v->speed()) / kBend * rate_);
}

void DjMixer::keyLock(int d, bool on) {
  keyLock_[d] = on;
  if (deck_[d].v && !deck_[d].locked) deck_[d].v->setKeyLock(on);
}

bool DjMixer::exit() {
  if (exiting_) return true;
  const int o = 1 - live_;
  const int l = deck_[live_].v ? live_ : (deck_[o].v ? o : -1);
  if (l < 0) return false;
  exiting_ = true;
  exitLive_ = l;
  if (deck_[l].loopBeats > 0) {  // the party can't mix out of a loop: the song carries on
    deck_[l].v->clearLoop();
    deck_[l].loopBeats = 0;
  }
  exitPos_ = 0;
  exitLen_ = static_cast<int64_t>(kExitSec * rate_);
  if (!deck_[l].playing) {  // a paused live deck fades in from silence
    deck_[l].playing = true;
    gain_[l] = 0;
  }
  const int other = 1 - l;
  if (deck_[other].v && (!deck_[other].playing || gain_[other] < kSilent)) drop(other);  // silent: dropped now
  for (int d = 0; d < 2; ++d) exitFrom_[d] = gain_[d];
  std::copy(std::begin(deck_[l].eq), std::end(deck_[l].eq), exitEq_);
  return true;
}

bool DjMixer::render(float* out, int n, float* buf, Voice*& handback) {
  double x = 0;
  if (exiting_) {
    exitPos_ += n;
    x = std::min(1.0, static_cast<double>(exitPos_) / static_cast<double>(exitLen_));
  }
  for (int d = 0; d < 2; ++d) {
    Deck& k = deck_[d];
    float target, eqNow[3];
    if (exiting_) {  // live deck glides to full gain and flat EQ, the other one to silence
      const bool l = d == exitLive_;
      target = exitFrom_[d] + ((l ? 1.0f : 0.0f) - exitFrom_[d]) * static_cast<float>(x);
      for (int b = 0; b < 3; ++b) eqNow[b] = l ? exitEq_[b] + (1.0f - exitEq_[b]) * static_cast<float>(x) : k.eq[b];
    } else {
      target = targetGain(d);
      for (int b = 0; b < 3; ++b) eqNow[b] = eq[d][b].load(std::memory_order_relaxed);
    }
    const float g0 = gain_[d];
    gain_[d] = target;
    if (!k.v) continue;
    if (!k.locked && k.v->stretched()) {
      const int b = k.autoBendLeft > 0 ? k.autoBend : bend[d].load(std::memory_order_relaxed);
      const double s = pitch[d].load(std::memory_order_relaxed) * (1.0 + kBend * b);
      if (s != k.v->speed()) k.v->setSpeed(s);
    }
    if (!std::equal(std::begin(eqNow), std::end(eqNow), std::begin(k.eq))) {
      k.v->setEq(eqNow[0], eqNow[1], eqNow[2]);
      std::copy(std::begin(eqNow), std::end(eqNow), k.eq);
    }
    if (!k.playing) continue;
    const auto wait = static_cast<size_t>(std::min<int64_t>(k.startIn, n));  // synced start inside this block
    k.startIn -= static_cast<int64_t>(wait);
    if (wait == static_cast<size_t>(n)) continue;
    k.autoBendLeft = std::max<int64_t>(0, k.autoBendLeft - n);
    const size_t want = static_cast<size_t>(n) - wait;
    const size_t got = k.v->pull(buf, want);
    const float step = (target - g0) / static_cast<float>(n);  // ramp across the block: no zipper noise
    for (size_t i = 0; i < got; ++i) {
      const size_t f = wait + i;
      const float g = g0 + step * static_cast<float>(f + 1);
      out[2 * f] += buf[2 * i] * g;
      out[2 * f + 1] += buf[2 * i + 1] * g;
    }
    if (got < want && k.v->drained()) clear(d);  // played to its end
  }

  if (exiting_) {
    if (exitPos_ < exitLen_) return false;
    if (deck_[1 - exitLive_].v) drop(1 - exitLive_);  // faded to silence by now
    handback = deck_[exitLive_].v;
    deck_[exitLive_] = Deck{};
    exiting_ = false;
    return true;
  }
  const int o = 1 - live_;
  if (deck_[o].v && (!deck_[live_].v || gain_[o] > gain_[live_])) live_ = o;
  if (deck_[live_].v) deck_[live_].everLive = true;
  for (int d = 0; d < 2; ++d) {  // the owner's rule: only a deck that has been live, silent for 8 bars
    Deck& k = deck_[d];
    if (!k.v) continue;
    if (k.everLive && gain_[d] < kSilent) {
      k.quietSec += static_cast<double>(n) / rate_;
      if (k.quietSec >= barsLimitSec(k)) clear(d);
    } else {
      k.quietSec = 0;
    }
  }
  return false;
}

void DjMixer::publish(int mode) {
  DjStatus& s = status_.back();
  s.mode = mode;
  for (int d = 0; d < 2; ++d) {
    const Deck& k = deck_[d];
    DeckStatus& o = s.deck[d];
    o = DeckStatus{};
    o.gain = gain_[d];
    if (!k.v) continue;
    o.token = k.v->token();
    o.positionSec = k.v->positionSec();
    o.speed = k.v->speed();
    o.playing = k.playing;
    o.live = d == (exiting_ ? exitLive_ : live_);
    o.everLive = k.everLive;
    o.stretched = k.v->stretched() && !k.locked;
    o.loopBeats = k.loopBeats;
  }
  status_.publish();
}

double DjMixer::livePosition() const {
  const Voice* v = deck_[exiting_ ? exitLive_ : live_].v;
  return v ? v->positionSec() : 0.0;
}

}  // namespace nd
