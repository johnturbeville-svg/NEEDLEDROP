#include "nd/engine.h"

#include <algorithm>
#include <cmath>
#include <cstring>

#include "dj_mixer.h"
#include "ring_buffer.h"
#include "voice.h"

namespace nd {
namespace {
constexpr double kSkipFadeSec = 1.5;
constexpr double kPlayNowFadeSec = 0.3;
constexpr int kMaxBlock = 1024;
constexpr int kSteerBlock = 256;              // tempo-ramp updates at least this often (frames)
constexpr double kDeckHistorySec = 20.0;      // DJ loops replay from this much of each deck's song
constexpr double kLateMixSec = 0.02;          // a beatmix started later than this would be out of phase
constexpr double kLateFadeSec = 2.0;          // the crossfade used instead

struct Command {
  enum Type { PlayNow, SetNext, ClearNext, DropAll, Skip, EnterDj, ExitDj, DjLoad, DjPlay, DjKeyLock, DjLoop, DjSync, DjSetGrid } type;
  Voice* voice;
  int deck = 0;
  double value = 0;
  VoiceHistory* hist = nullptr;  // EnterDj: deck A's loop history, allocated on the control thread
  BeatGrid grid{};               // DjSetGrid
};

template <typename T>
T clamped(T x, T lo, T hi) { return std::isnan(x) ? lo : std::clamp(x, lo, hi); }
}  // namespace

struct Engine::Impl final : DjHost {
  int rate;
  bool threaded;
  Limiter limiter;

  // control -> audio
  SpscQueue<Command, 64> commands;
  // audio -> control
  SpscQueue<EngineEvent, 256> rtEvents;
  SpscQueue<Voice*, 64> garbage;
  SpscQueue<VoiceHistory*, 8> histGarbage;
  // control-originated events
  std::mutex ctrlMu;
  std::deque<EngineEvent> ctrlEvents;

  std::atomic<bool> paused{false};
  std::atomic<float> masterGain{1.0f};
  std::atomic<double> position{0.0};
  std::atomic<double> nextTransition{-1.0};
  std::atomic<bool> mixing{false};  // an outgoing song is still audible (beatmix or fade-out)

  // control-side mirror of what is playing (for planning and nextTransitionAtSec)
  TrackTiming ctrlCurTiming;
  int64_t ctrlCurToken = -1;
  int64_t ctrlNextToken = -1;
  TrackTiming ctrlNextTiming;
  int ctrlNextKind = -1;
  std::atomic<bool> beatmixAllowed{true};
  bool ctrlDj = false;  // enterDj sent, DjExited not yet seen
  struct CtrlDeck {
    int64_t token = -1;
    TrackTiming timing;
  } ctrlDeck[2];

  // decode worker
  std::mutex voicesMu;
  std::vector<Voice*> live;  // all voices not yet deleted
  std::thread worker;
  std::atomic<bool> stop{false};

  // audio-thread state
  Voice* cur = nullptr;
  Voice* next = nullptr;
  struct Fade {
    Voice* v = nullptr;
    int64_t left = 0, total = 0;
    float start = 1.0f;  // gain the fade starts from
  };
  Fade fades[8];  // fade-outs in progress: rapid skips (or a skip during a mix) fade several songs at once
  // beatmix in progress: mixOut is the outgoing song, cur the incoming one
  Voice* mixOut = nullptr;
  TransitionPlan mixPlan;
  double mixOutSpeed = 1.0;
  int64_t mixLen = 0, mixPos = 0;
  bool swapped = false;
  // tempo ramp back to 1.0 after a mix (in the incoming song's source time)
  bool ramping = false;
  double rampFrom = 1.0, rampStartSrc = 0, rampEndSrc = 0;
  bool emptySent = false;
  // latency-calibration clicks
  std::atomic<double> clickBpm{0.0};
  std::atomic<int> clickGen{0};
  SpscQueue<int64_t, 256> clicks;
  int clickGenSeen = 0;
  int64_t nextClick = 0, clickAge = -1;
  std::atomic<int64_t> framesOut{0};
  // set recording
  static constexpr double kRecordRingSec = 4.0;
  StereoRing record;
  std::atomic<bool> recording{false};
  std::atomic<int64_t> recordDropped{0};
  Limiter recordLimiter;
  bool wasRecording = false;
  float recordBuf[kMaxBlock * 2];
  // speaker EQ (control side writes gains + mono, then bumps the generation)
  SpeakerEq speakerEq;
  std::atomic<float> eqGain[kEqBands] = {};
  std::atomic<bool> eqMono{false};
  std::atomic<int> eqGen{0};
  int eqGenSeen = 0;
  // last call: generation-tagged command; seconds > 0 starts a fade, <= 0 cancels
  std::atomic<double> lastCallSec{0.0};
  std::atomic<int> lastCallGen{0};
  int lastCallGenSeen = 0;
  double lastCallLevel = 1.0, lastCallStep = 0.0;  // applied gain = level^2 (gentle start, steady finish)
  // DJ Mode (audio thread): 0 party, 1 waiting for an auto-mix to end, 2 DJ
  DjMixer dj;
  int djMode = 0;
  VoiceHistory* pendingHist = nullptr;
  float mixBuf[kMaxBlock * 2];
  float voiceBuf[kMaxBlock * 2];

  Impl(int r, bool t)
      : rate(r), threaded(t), limiter(r), record(static_cast<size_t>(kRecordRingSec * r)), recordLimiter(r),
        speakerEq(r), dj(r, *this) {}

  void applyLastCall(float* out, int frames) {
    const int gen = lastCallGen.load(std::memory_order_acquire);
    if (gen != lastCallGenSeen) {
      lastCallGenSeen = gen;
      const double sec = lastCallSec.load();
      lastCallStep = sec > 0 ? -lastCallLevel / (sec * rate) : 1.0 / rate;
    }
    if (lastCallStep == 0.0 && lastCallLevel == 1.0) return;
    for (int i = 0; i < frames; ++i) {
      lastCallLevel = std::clamp(lastCallLevel + lastCallStep, 0.0, 1.0);
      const auto g = static_cast<float>(lastCallLevel * lastCallLevel);
      out[2 * i] *= g;
      out[2 * i + 1] *= g;
    }
    if (lastCallLevel >= 1.0 && lastCallStep > 0) lastCallStep = 0.0;
  }

  void recordTap(const float* out, int frames) {
    const bool on = recording.load(std::memory_order_relaxed);
    if (on && !wasRecording) recordLimiter.reset();  // a new recording never starts with the last one's tail
    wasRecording = on;
    if (!on) return;
    std::copy(out, out + 2 * frames, recordBuf);
    recordLimiter.process(recordBuf, frames);
    const size_t put = record.write(recordBuf, static_cast<size_t>(frames));
    if (put < static_cast<size_t>(frames)) recordDropped.fetch_add(static_cast<int64_t>(frames) - static_cast<int64_t>(put));
  }

  // ---- control side ----
  Voice* makeVoice(std::unique_ptr<Decoder> d, double gainDb, const TrackTiming& t, int64_t token,
                   double startOffsetSec) {
    auto* v = new Voice(std::move(d), rate, gainDb, t.edges, token, startOffsetSec);
    v->grid = t.grid;
    v->hasGrid = t.hasGrid;
    std::lock_guard<std::mutex> lk(voicesMu);
    live.push_back(v);
    return v;
  }
  void collectGarbage() {
    Voice* v = nullptr;
    while (garbage.pop(v)) {
      std::lock_guard<std::mutex> lk(voicesMu);
      live.erase(std::remove(live.begin(), live.end(), v), live.end());
      delete v;
    }
    VoiceHistory* h = nullptr;
    while (histGarbage.pop(h)) delete h;
  }
  void send(const Command& c) {
    while (!commands.push(c)) std::this_thread::yield();
  }
  void ctrlEvent(EngineEvent::Type t, int64_t token) {
    std::lock_guard<std::mutex> lk(ctrlMu);
    ctrlEvents.push_back({t, token});
  }
  void workerLoop() {
    while (!stop.load()) {
      {
        std::lock_guard<std::mutex> lk(voicesMu);
        for (Voice* v : live) v->fill();
      }
      std::this_thread::sleep_for(std::chrono::milliseconds(5));
    }
  }

  // ---- audio side ----
  void retire(Voice*& v) override {
    if (!v) return;
    while (!garbage.push(v)) {
    }  // capacity 64 >> voices in flight
    v = nullptr;
  }
  void emit(EngineEvent::Type t, int64_t token) override { rtEvents.push({t, token}); }
  void fadeOut(Voice*& v, double sec, float fromGain) override { startFade(v, sec, fromGain); }
  void dropHistory(VoiceHistory*& h) {
    if (!h) return;
    while (!histGarbage.push(h)) {
    }
    h = nullptr;
  }

  void startFade(Voice*& from, double sec, float startGain = 1.0f) {
    if (!from) return;
    // free slots sort first; with none free, the quietest fade (lowest current gain) is dropped
    auto gain = [](const Fade& f) { return f.v ? f.start * static_cast<double>(f.left) / f.total : -1.0; };
    Fade* slot = std::min_element(std::begin(fades), std::end(fades),
                                  [&](const Fade& a, const Fade& b) { return gain(a) < gain(b); });
    retire(slot->v);
    slot->v = from;
    from = nullptr;
    slot->total = slot->left = std::max<int64_t>(1, static_cast<int64_t>(sec * rate));
    slot->start = startGain;
  }

  // Drops what is playing at once: a stop, or a play-now while paused (a fade would wait and play on resume).
  void dropPlaying() {
    retire(mixOut);
    ramping = false;
    for (auto& f : fades) retire(f.v);
    retire(cur);
    limiter.reset();  // its 5 ms look-ahead still holds the old song
  }

  // Stop a beatmix in progress (skip / play now): both songs fade out quickly.
  void abortMix() {
    if (!mixOut) return;
    startFade(mixOut, kPlayNowFadeSec);
    ramping = false;
  }

  TransitionPlan planFor(const Voice& c, const Voice& n) const {
    if (n.plannedAfterToken == c.token()) return n.plannedPlan;
    return planTransition(c.edges(), n.edges());
  }

  void startMix(const TransitionPlan& p) {
    mixOut = cur;
    cur = nullptr;
    mixPlan = p;
    mixOutSpeed = mixOut->speed();
    mixLen = std::max<int64_t>(1, static_cast<int64_t>(p.fadeOutSec / mixOutSpeed * rate));
    mixPos = 0;
    swapped = false;
    ramping = false;
    mixOut->setBands(1.0f, 1.0f);
    next->setBands(0.0f, 1.0f);
    next->setSpeed(p.tempoRatio * mixOutSpeed);
    promoteNext();
  }

  void finishMix() {
    retire(mixOut);
    ramping = cur != nullptr;
    if (cur) {
      rampFrom = cur->speed();
      rampStartSrc = cur->positionSec();
      rampEndSrc = rampStartSrc + kMixBeats * mixPlan.incomingBeatSec;
    }
  }

  void promoteNext() {
    cur = next;
    next = nullptr;
    emptySent = false;
    nextTransition.store(-1.0);
    if (cur) {
      emit(EngineEvent::TrackStarted, cur->token());
      emit(EngineEvent::NeedNext, cur->token());
    }
  }

  void handleCommands() {
    Command c{};
    while (commands.pop(c)) {
      switch (c.type) {
        case Command::PlayNow:
          if (djMode == 2) {
            retire(c.voice);
            break;
          }
          if (paused.load()) {
            dropPlaying();
          } else {
            abortMix();
            startFade(cur, kPlayNowFadeSec);
          }
          retire(next);
          next = c.voice;
          promoteNext();
          break;
        case Command::SetNext:
          if (djMode == 2) {
            retire(c.voice);
            break;
          }
          retire(next);
          next = c.voice;
          if (!cur) promoteNext();  // idle (queue ran dry or skip without next): start now
          break;
        case Command::ClearNext:
          if (djMode != 2) retire(next);
          break;
        case Command::DropAll:
          if (djMode == 2) break;
          dropPlaying();
          retire(next);
          emptySent = true;  // a stop, not a queue that ran dry
          break;
        case Command::Skip:
          if (djMode == 2) break;
          if (mixOut) {
            abortMix();
            startFade(cur, kPlayNowFadeSec);
          } else {
            startFade(cur, kSkipFadeSec);
          }
          if (next) promoteNext();
          break;
        case Command::EnterDj:
          if (djMode != 0) {
            dropHistory(c.hist);
            break;
          }
          djMode = 1;  // the handoff happens at the first block with no auto-mix in progress
          pendingHist = c.hist;
          break;
        case Command::ExitDj:
          if (djMode == 1) {  // left before it began: the party never stopped
            djMode = 0;
            dropHistory(pendingHist);
            dj.dropAll();
            emit(EngineEvent::DjExited, cur ? cur->token() : -1);
          } else if (djMode == 2 && !dj.exit()) {
            finishExit(nullptr);
          }
          break;
        case Command::DjLoad:
          if (djMode == 0) retire(c.voice); else dj.load(c.deck, c.voice);
          break;
        case Command::DjPlay:
          if (djMode != 0) dj.play(c.deck, c.value != 0);
          break;
        case Command::DjKeyLock:
          if (djMode != 0) dj.keyLock(c.deck, c.value != 0);
          break;
        case Command::DjLoop:
          if (djMode != 0) dj.loop(c.deck, static_cast<int>(c.value));
          break;
        case Command::DjSync:
          if (djMode != 0) dj.sync(c.deck);
          break;
        case Command::DjSetGrid:
          if (djMode != 0) dj.setGrid(c.deck, c.grid);
          break;
      }
    }
  }

  void mixFading(float* out, int n) {
    for (Fade& f : fades) {
      if (!f.v) continue;
      const size_t got = f.v->pull(voiceBuf, static_cast<size_t>(n));
      for (size_t i = 0; i < got; ++i) {
        const float g = f.start * (static_cast<float>(std::max<int64_t>(0, f.left - static_cast<int64_t>(i))) / f.total);
        out[2 * i] += voiceBuf[2 * i] * g;
        out[2 * i + 1] += voiceBuf[2 * i + 1] * g;
      }
      f.left -= n;
      if (f.left <= 0 || f.v->drained()) retire(f.v);
    }
  }

  // Outgoing half of a beatmix over frames [mixPos, mixPos + n): equal-power fade-out.
  void mixOutgoing(float* out, int n) {
    if (!mixOut) return;
    const size_t got = mixOut->pull(mixBuf, static_cast<size_t>(n));
    for (size_t i = 0; i < got; ++i) {
      const double x = std::min(1.0, static_cast<double>(mixPos + static_cast<int64_t>(i)) / mixLen);
      const float g = static_cast<float>(std::cos(x * M_PI / 2));
      out[2 * i] += mixBuf[2 * i] * g;
      out[2 * i + 1] += mixBuf[2 * i + 1] * g;
    }
  }

  float incomingGain(int64_t i) const {
    if (!mixOut) return 1.0f;
    const double x = std::min(1.0, static_cast<double>(mixPos + i) / mixLen);
    return static_cast<float>(std::sin(x * M_PI / 2));
  }

  // Keeps the incoming song's beats on the outgoing song's beats; afterwards eases its tempo back to 1.0.
  void steerTempo() {
    if (!cur) return;
    // During a mix the incoming speed stays as startMix set it. No phase lock: Rubber Band holds the ratio
    // accurately, and re-setting it every block made the real output run fast (beats drifted up to ~20 ms).
    if (!mixOut && ramping) {
      const double x = std::clamp((cur->positionSec() - rampStartSrc) / (rampEndSrc - rampStartSrc), 0.0, 1.0);
      cur->setSpeed(rampFrom + (1.0 - rampFrom) * x);
      if (x >= 1.0) ramping = false;
    }
  }

  void renderParty(float* out, int frames) {
    std::memset(out, 0, sizeof(float) * 2 * static_cast<size_t>(frames));
    int done = 0;
    while (done < frames) {
      int n = std::min(frames - done, kSteerBlock);
      if (cur && next && !mixOut) {
        const TransitionPlan p = planFor(*cur, *next);
        const double until = p.startNextAtSec - cur->positionSec();
        if (until <= 0) {
          const bool late = -until > kLateMixSec;  // next song arrived after its start (e.g. a late DJ handback)
          if (p.kind == TransitionKind::Beatmix && next->stretched() && !late) {
            startMix(p);
          } else {
            // a missed beatmix can't line up any more: a short crossfade, not a mix out of phase
            const double fade = p.kind == TransitionKind::Beatmix ? std::min(p.fadeOutSec, kLateFadeSec) : p.fadeOutSec;
            if (fade > 0) startFade(cur, fade); else retire(cur);
            promoteNext();
          }
          continue;
        }
        n = std::min<int>(n, std::max(1, static_cast<int>(std::ceil(until / cur->speed() * rate))));
      }
      if (mixOut) {  // stop exactly at the bass swap and at the end of the mix
        const int64_t mid = mixLen / 2;
        const int64_t edge = (!swapped && mixPos < mid) ? mid : mixLen;
        n = static_cast<int>(std::min<int64_t>(n, std::max<int64_t>(1, edge - mixPos)));
      }
      steerTempo();
      float* o = out + 2 * done;
      bool ended = false;
      if (cur) {
        const size_t got = cur->pull(voiceBuf, static_cast<size_t>(n));
        for (size_t i = 0; i < got; ++i) {
          const float g = incomingGain(static_cast<int64_t>(i));
          o[2 * i] += voiceBuf[2 * i] * g;
          o[2 * i + 1] += voiceBuf[2 * i + 1] * g;
        }
        if (got < static_cast<size_t>(n) && cur->drained()) {
          // track ended (cold end, short read, or read error): next starts right here
          ended = true;
          retire(cur);
          if (next) {
            // mix the fades only over the frames covered so far; the rest belongs to the next pass
            mixOutgoing(o, static_cast<int>(got));
            mixFading(o, static_cast<int>(got));
            if (mixOut) mixPos += static_cast<int64_t>(got);
            promoteNext();
            done += static_cast<int>(got);
            continue;
          }
        }
      }
      mixOutgoing(o, n);
      mixFading(o, n);
      if (mixOut) {
        mixPos += n;
        if (!swapped && mixPos >= mixLen / 2) {
          swapped = true;
          mixOut->setBands(0.0f, 1.0f);
          if (cur) cur->setBands(1.0f, 1.0f);
        }
        if (mixPos >= mixLen || mixOut->drained()) finishMix();
      }
      if (ended && !emptySent && !mixOut) {
        emit(EngineEvent::QueueEmpty, 0);
        emptySent = true;
      }
      done += n;
    }
    publishState();
  }

  void publishState() {
    position.store(cur ? cur->positionSec() : 0.0);
    bool fading = mixOut != nullptr;
    for (const auto& f : fades) fading = fading || f.v != nullptr;
    mixing.store(fading);
    if (cur && next) nextTransition.store(planFor(*cur, *next).startNextAtSec);
  }

  // The party's song moves to deck A between two blocks: nothing is re-read, so there is no gap.
  void enterDjNow() {
    Voice* a = cur;
    cur = nullptr;
    if (a && !a->hasHistory()) {
      a->attachHistory(std::unique_ptr<VoiceHistory>(pendingHist));  // nothing freed: a had none
      pendingHist = nullptr;
    }
    dropHistory(pendingHist);
    retire(next);
    ramping = false;  // deck A keeps the tempo it has
    nextTransition.store(-1.0);
    dj.enter(a);
    djMode = 2;
    emit(EngineEvent::DjEntered, a ? a->token() : -1);
  }

  void finishExit(Voice* v) {
    djMode = 0;
    cur = v;
    emptySent = false;
    emit(EngineEvent::DjExited, v ? v->token() : -1);
    if (!v) {
      emit(EngineEvent::QueueEmpty, 0);
      emptySent = true;
    }
  }

  void renderDj(float* out, int frames) {
    std::memset(out, 0, sizeof(float) * 2 * static_cast<size_t>(frames));
    Voice* back = nullptr;
    const bool handedBack = dj.render(out, frames, voiceBuf, back);
    mixFading(out, frames);  // party fade-outs in progress at the handoff keep fading
    position.store(dj.livePosition());
    if (handedBack) finishExit(back);
  }

  void renderBlock(float* out, int frames) {
    if (djMode == 1 && !mixOut) enterDjNow();
    if (djMode == 2) renderDj(out, frames); else renderParty(out, frames);
    applyLastCall(out, frames);
    recordTap(out, frames);
    const int eg = eqGen.load(std::memory_order_acquire);
    if (eg != eqGenSeen) {
      eqGenSeen = eg;
      float g[kEqBands];
      for (int b = 0; b < kEqBands; ++b) g[b] = eqGain[b].load(std::memory_order_relaxed);
      speakerEq.setTarget(g, eqMono.load(std::memory_order_relaxed));
    }
    speakerEq.process(out, frames);
    const float mg = masterGain.load();
    for (int i = 0; i < frames * 2; ++i) out[i] *= mg;
    limiter.process(out, frames);
    dj.publish(djMode);
  }
};

Engine::Engine(int outputSampleRate, bool threaded) : impl_(std::make_unique<Impl>(outputSampleRate, threaded)) {
  if (threaded) impl_->worker = std::thread([this] { impl_->workerLoop(); });
}

Engine::~Engine() {
  impl_->stop.store(true);
  if (impl_->worker.joinable()) impl_->worker.join();
  std::lock_guard<std::mutex> lk(impl_->voicesMu);
  for (Voice* v : impl_->live) delete v;
  Command c{};
  while (impl_->commands.pop(c)) delete c.hist;
  delete impl_->pendingHist;
  VoiceHistory* h = nullptr;
  while (impl_->histGarbage.pop(h)) delete h;
}

namespace {
TrackTiming noGrid(const EdgeAnalysis& e) {
  TrackTiming t;
  t.edges = e;
  return t;
}
}  // namespace

void Engine::playNow(std::unique_ptr<Decoder> d, double gainDb, const EdgeAnalysis& e, int64_t token, double startSec) {
  playNow(std::move(d), gainDb, noGrid(e), token, startSec);
}

void Engine::setNext(std::unique_ptr<Decoder> d, double gainDb, const EdgeAnalysis& e, int64_t token) {
  setNext(std::move(d), gainDb, noGrid(e), token);
}

void Engine::playNow(std::unique_ptr<Decoder> d, double gainDb, const TrackTiming& t, int64_t token, double startSec) {
  impl_->collectGarbage();
  if (!d) {
    impl_->ctrlEvent(EngineEvent::TrackFailed, token);
    impl_->ctrlEvent(EngineEvent::NeedNext, token);
    return;
  }
  impl_->ctrlCurTiming = t;
  impl_->ctrlCurToken = token;
  impl_->ctrlNextToken = -1;
  impl_->ctrlNextKind = -1;
  impl_->nextTransition.store(-1.0);
  const double start = startSec >= 0 ? startSec : t.edges.leadingSilenceSec;
  impl_->send({Command::PlayNow, impl_->makeVoice(std::move(d), gainDb, t, token, start)});
}

void Engine::setNext(std::unique_ptr<Decoder> d, double gainDb, const TrackTiming& t, int64_t token) {
  impl_->collectGarbage();
  if (!d) {
    impl_->ctrlEvent(EngineEvent::TrackFailed, token);
    impl_->ctrlEvent(EngineEvent::NeedNext, token);
    return;
  }
  const TransitionPlan p = planTransition(impl_->ctrlCurTiming, t, impl_->beatmixAllowed.load());
  const bool beatmix = p.kind == TransitionKind::Beatmix && impl_->ctrlCurToken >= 0;
  Voice* v = impl_->makeVoice(std::move(d), gainDb, t, token,
                              beatmix ? p.nextStartOffsetSec : t.edges.leadingSilenceSec);
  if (beatmix) v->enableStretch();
  v->plannedAfterToken = impl_->ctrlCurToken;
  v->plannedPlan = p;
  impl_->ctrlNextToken = token;
  impl_->ctrlNextTiming = t;
  impl_->ctrlNextKind = static_cast<int>(beatmix ? TransitionKind::Beatmix : p.kind);
  impl_->nextTransition.store(p.startNextAtSec);
  impl_->send({Command::SetNext, v});
}

void Engine::setBeatmixAllowed(bool allowed) { impl_->beatmixAllowed.store(allowed); }
int Engine::nextTransitionKind() const { return impl_->ctrlNextToken >= 0 ? impl_->ctrlNextKind : -1; }
size_t Engine::liveVoiceCount() const {
  std::lock_guard<std::mutex> lk(impl_->voicesMu);
  return impl_->live.size();
}

void Engine::clearNext() {
  impl_->ctrlNextToken = -1;
  impl_->ctrlNextKind = -1;
  impl_->nextTransition.store(-1.0);
  impl_->send({Command::ClearNext, nullptr});
}

void Engine::dropAll() {
  impl_->ctrlNextToken = -1;
  impl_->ctrlNextKind = -1;
  impl_->nextTransition.store(-1.0);
  impl_->send({Command::DropAll, nullptr});
}

void Engine::skip() { impl_->send({Command::Skip, nullptr}); }
void Engine::pause() { impl_->paused.store(true); }
void Engine::resume() { impl_->paused.store(false); }
void Engine::setMasterGain(float g) { impl_->masterGain.store(std::max(0.0f, g)); }
void Engine::setSpeakerEq(const float gainsDb[kEqBands], bool mono) {
  for (int b = 0; b < kEqBands; ++b) impl_->eqGain[b].store(gainsDb[b], std::memory_order_relaxed);
  impl_->eqMono.store(mono, std::memory_order_relaxed);
  impl_->eqGen.fetch_add(1, std::memory_order_release);
}
void Engine::lastCallFade(double seconds) {
  impl_->lastCallSec.store(std::max(seconds, 0.001));
  impl_->lastCallGen.fetch_add(1, std::memory_order_release);
}
void Engine::cancelLastCallFade() {
  impl_->lastCallSec.store(0.0);
  impl_->lastCallGen.fetch_add(1, std::memory_order_release);
}
double Engine::positionSec() const { return impl_->position.load(); }
double Engine::nextTransitionAtSec() const { return impl_->nextTransition.load(); }
bool Engine::mixing() const { return impl_->mixing.load(); }

namespace {
constexpr double kClickHz = 1000.0;
constexpr double kClickSec = 0.02;
constexpr float kClickLevel = 0.5f;
}  // namespace

void Engine::render(float* out, int frames) {
  Impl& m = *impl_;
  m.handleCommands();
  const int64_t first = m.framesOut.load(std::memory_order_relaxed);
  m.framesOut.store(first + frames, std::memory_order_release);
  const double bpm = m.clickBpm.load();
  if (bpm > 0) {
    const int gen = m.clickGen.load();
    if (gen != m.clickGenSeen) {
      m.clickGenSeen = gen;
      m.nextClick = first;
      m.clickAge = -1;
    }
    const int64_t period = static_cast<int64_t>(std::llround(m.rate * 60.0 / bpm));
    const int64_t len = static_cast<int64_t>(kClickSec * m.rate);
    const float g = m.masterGain.load();
    for (int i = 0; i < frames; ++i) {
      const int64_t f = first + i;
      if (f == m.nextClick) {
        m.clicks.push(f);
        m.clickAge = 0;
        m.nextClick += period;
      }
      float s = 0;
      if (m.clickAge >= 0 && m.clickAge < len) {
        const double t = static_cast<double>(m.clickAge) / m.rate;
        s = g * kClickLevel * static_cast<float>((1.0 - t / kClickSec) * std::sin(2 * M_PI * kClickHz * t));
        ++m.clickAge;
      }
      out[2 * i] = out[2 * i + 1] = s;
    }
    return;
  }
  if (m.paused.load()) {
    std::memset(out, 0, sizeof(float) * 2 * static_cast<size_t>(frames));
    if (m.djMode == 0) m.publishState();  // a jump while paused shows its new spot
    return;
  }
  int done = 0;
  while (done < frames) {
    const int n = std::min(kMaxBlock, frames - done);
    if (!m.threaded) {
      for (Voice* v : {m.cur, m.next, m.mixOut})
        if (v) v->fill();
      for (auto& f : m.fades)
        if (f.v) f.v->fill();
      for (int d = 0; d < 2; ++d)
        if (Voice* v = m.dj.voice(d)) v->fill();
    }
    m.renderBlock(out + 2 * done, n);
    done += n;
  }
}

void Engine::enterDj() {
  if (impl_->ctrlDj) return;
  impl_->collectGarbage();
  impl_->ctrlDj = true;
  impl_->ctrlDeck[0].token = impl_->ctrlDeck[1].token = -1;
  impl_->dj.reset();
  impl_->send({Command::EnterDj, nullptr, 0, 0, Voice::makeHistory(kDeckHistorySec, impl_->rate).release()});
}

void Engine::exitDj() { impl_->send({Command::ExitDj, nullptr}); }

void Engine::djLoad(int deck, std::unique_ptr<Decoder> d, double gainDb, const TrackTiming& t, int64_t token,
                    double startSec) {
  impl_->collectGarbage();
  if (!d) {
    impl_->ctrlEvent(EngineEvent::TrackFailed, token);
    return;
  }
  if (deck != 0 && deck != 1) return;
  Voice* v = impl_->makeVoice(std::move(d), gainDb, t, token, std::max(0.0, startSec));
  v->enableStretch();
  v->enableHistory(kDeckHistorySec);
  impl_->ctrlDeck[deck] = {token, t};
  impl_->send({Command::DjLoad, v, deck});
}

void Engine::djPlay(int deck, bool playing) {
  if (deck == 0 || deck == 1) impl_->send({Command::DjPlay, nullptr, deck, playing ? 1.0 : 0.0});
}

void Engine::djSetKeyLock(int deck, bool on) {
  if (deck == 0 || deck == 1) impl_->send({Command::DjKeyLock, nullptr, deck, on ? 1.0 : 0.0});
}

void Engine::djSetFader(int deck, float level) {
  if (deck == 0 || deck == 1) impl_->dj.fader[deck].store(clamped(level, 0.0f, 1.0f));
}

void Engine::djSetCrossfader(float x) { impl_->dj.xfader.store(clamped(x, 0.0f, 1.0f)); }

void Engine::djSetEq(int deck, float low, float mid, float high) {
  if (deck != 0 && deck != 1) return;
  const float g[3] = {low, mid, high};
  for (int b = 0; b < 3; ++b) impl_->dj.eq[deck][b].store(clamped(g[b], 0.0f, 2.0f));
}

void Engine::djSetPitch(int deck, double ratio) {
  if (deck == 0 || deck == 1) impl_->dj.pitch[deck].store(clamped(ratio, 0.84, 1.16));
}

void Engine::djBend(int deck, int dir) {
  if (deck == 0 || deck == 1) impl_->dj.bend[deck].store(std::clamp(dir, -1, 1));
}

void Engine::djSetLoop(int deck, int beats) {
  const bool size = beats == 0 || beats == 4 || beats == 8 || beats == 16;
  if ((deck == 0 || deck == 1) && size) impl_->send({Command::DjLoop, nullptr, deck, static_cast<double>(beats)});
}

void Engine::djSync(int deck) {
  if (deck == 0 || deck == 1) impl_->send({Command::DjSync, nullptr, deck});
}

void Engine::djSetGrid(int deck, const BeatGrid& g) {
  if (deck != 0 && deck != 1) return;
  impl_->ctrlDeck[deck].timing.grid = g;  // the party plans from this after DJ Mode
  impl_->ctrlDeck[deck].timing.hasGrid = g.bpm > 0;
  Command c{Command::DjSetGrid, nullptr, deck};
  c.grid = g;
  impl_->send(c);
}

DjStatus Engine::djStatus() const { return impl_->dj.status(); }

void Engine::startClicks(double bpm) {
  int64_t f;
  while (impl_->clicks.pop(f)) {
  }
  impl_->clickGen.fetch_add(1);
  impl_->clickBpm.store(bpm);
}

void Engine::stopClicks() {
  impl_->clickBpm.store(0.0);
  int64_t f;
  while (impl_->clicks.pop(f)) {
  }
}

int Engine::clickFrames(int64_t* out, int max) {
  int n = 0;
  while (n < max && impl_->clicks.pop(out[n])) ++n;
  return n;
}

void Engine::startRecording() {
  float scratch[256 * 2];
  while (impl_->record.read(scratch, 256) > 0) {
  }
  impl_->recordDropped.store(0);
  impl_->recording.store(true);
}

void Engine::stopRecording() { impl_->recording.store(false); }

int Engine::recordedFrames(float* out, int max) {
  return max > 0 ? static_cast<int>(impl_->record.read(out, static_cast<size_t>(max))) : 0;
}

int64_t Engine::recordDroppedFrames() const { return impl_->recordDropped.load(); }

int64_t Engine::framesRendered() const { return impl_->framesOut.load(std::memory_order_acquire); }

bool Engine::pollEvent(EngineEvent& ev) {
  impl_->collectGarbage();
  {
    std::lock_guard<std::mutex> lk(impl_->ctrlMu);
    if (!impl_->ctrlEvents.empty()) {
      ev = impl_->ctrlEvents.front();
      impl_->ctrlEvents.pop_front();
      return true;
    }
  }
  if (!impl_->rtEvents.pop(ev)) return false;
  if (ev.type == EngineEvent::DjEntered && ev.token >= 0 && ev.token == impl_->ctrlCurToken)
    impl_->ctrlDeck[0] = {ev.token, impl_->ctrlCurTiming};
  if (ev.type == EngineEvent::DjExited) {  // the live deck is the party's current song now
    impl_->ctrlDj = false;
    for (const auto& k : impl_->ctrlDeck)
      if (k.token >= 0 && k.token == ev.token) {
        impl_->ctrlCurTiming = k.timing;
        impl_->ctrlCurToken = k.token;
        impl_->ctrlNextToken = -1;
        impl_->ctrlNextKind = -1;
      }
    if (ev.token < 0) {
      impl_->ctrlCurToken = -1;
      impl_->ctrlNextToken = -1;
      impl_->ctrlNextKind = -1;
    }
  }
  if (ev.type == EngineEvent::TrackStarted && ev.token == impl_->ctrlNextToken) {
    impl_->ctrlCurTiming = impl_->ctrlNextTiming;
    impl_->ctrlCurToken = ev.token;
    impl_->ctrlNextToken = -1;
    impl_->ctrlNextKind = -1;
  }
  return true;
}

}  // namespace nd
