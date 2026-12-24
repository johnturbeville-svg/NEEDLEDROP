#include "nd/engine.h"

#include <algorithm>
#include <cmath>
#include <cstring>

#include "ring_buffer.h"
#include "voice.h"

namespace nd {
namespace {
constexpr double kSkipFadeSec = 1.5;
constexpr double kPlayNowFadeSec = 0.3;
constexpr int kMaxBlock = 1024;
constexpr int kSteerBlock = 256;              // tempo-ramp updates at least this often (frames)

struct Command {
  enum Type { PlayNow, SetNext, ClearNext, Skip } type;
  Voice* voice;
};
}  // namespace

struct Engine::Impl {
  int rate;
  bool threaded;
  Limiter limiter;

  // control -> audio
  SpscQueue<Command, 64> commands;
  // audio -> control
  SpscQueue<EngineEvent, 256> rtEvents;
  SpscQueue<Voice*, 64> garbage;
  // control-originated events
  std::mutex ctrlMu;
  std::deque<EngineEvent> ctrlEvents;

  std::atomic<bool> paused{false};
  std::atomic<float> masterGain{1.0f};
  std::atomic<double> position{0.0};
  std::atomic<double> nextTransition{-1.0};

  // control-side mirror of what is playing (for planning and nextTransitionAtSec)
  TrackTiming ctrlCurTiming;
  int64_t ctrlCurToken = -1;
  int64_t ctrlNextToken = -1;
  TrackTiming ctrlNextTiming;
  int ctrlNextKind = -1;
  std::atomic<bool> beatmixAllowed{true};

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
  float mixBuf[kMaxBlock * 2];
  float voiceBuf[kMaxBlock * 2];

  Impl(int r, bool t) : rate(r), threaded(t), limiter(r), record(static_cast<size_t>(kRecordRingSec * r)) {}

  // ---- control side ----
  Voice* makeVoice(std::unique_ptr<Decoder> d, double gainDb, const EdgeAnalysis& e, int64_t token,
                   double startOffsetSec) {
    auto* v = new Voice(std::move(d), rate, gainDb, e, token, startOffsetSec);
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
  void retire(Voice*& v) {
    if (!v) return;
    while (!garbage.push(v)) {
    }  // capacity 64 >> voices in flight
    v = nullptr;
  }
  void emit(EngineEvent::Type t, int64_t token) { rtEvents.push({t, token}); }

  void startFade(Voice*& from, double sec) {
    if (!from) return;
    // free slots sort first; with none free, the quietest fade (lowest left/total gain) is dropped
    auto gain = [](const Fade& f) { return f.v ? static_cast<double>(f.left) / f.total : -1.0; };
    Fade* slot = std::min_element(std::begin(fades), std::end(fades),
                                  [&](const Fade& a, const Fade& b) { return gain(a) < gain(b); });
    retire(slot->v);
    slot->v = from;
    from = nullptr;
    slot->total = slot->left = std::max<int64_t>(1, static_cast<int64_t>(sec * rate));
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
          abortMix();
          startFade(cur, kPlayNowFadeSec);
          retire(next);
          next = c.voice;
          promoteNext();
          break;
        case Command::SetNext:
          retire(next);
          next = c.voice;
          if (!cur) promoteNext();  // idle (queue ran dry or skip without next): start now
          break;
        case Command::ClearNext:
          retire(next);
          break;
        case Command::Skip:
          if (mixOut) {
            abortMix();
            startFade(cur, kPlayNowFadeSec);
          } else {
            startFade(cur, kSkipFadeSec);
          }
          if (next) promoteNext();
          break;
      }
    }
  }

  void mixFading(float* out, int n) {
    for (Fade& f : fades) {
      if (!f.v) continue;
      const size_t got = f.v->pull(voiceBuf, static_cast<size_t>(n));
      for (size_t i = 0; i < got; ++i) {
        const float g = static_cast<float>(std::max<int64_t>(0, f.left - static_cast<int64_t>(i))) / f.total;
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

  void renderBlock(float* out, int frames) {
    std::memset(out, 0, sizeof(float) * 2 * static_cast<size_t>(frames));
    int done = 0;
    while (done < frames) {
      int n = std::min(frames - done, kSteerBlock);
      if (cur && next && !mixOut) {
        const TransitionPlan p = planFor(*cur, *next);
        const double until = p.startNextAtSec - cur->positionSec();
        if (until <= 0) {
          if (p.kind == TransitionKind::Beatmix && next->stretched()) {
            startMix(p);
          } else {
            if (p.fadeOutSec > 0) startFade(cur, p.fadeOutSec); else retire(cur);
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
    position.store(cur ? cur->positionSec() : 0.0);
    if (cur && next) nextTransition.store(planFor(*cur, *next).startNextAtSec);
    const float mg = masterGain.load();
    for (int i = 0; i < frames * 2; ++i) out[i] *= mg;
    limiter.process(out, frames);
    if (recording.load(std::memory_order_relaxed)) {
      const size_t put = record.write(out, static_cast<size_t>(frames));
      if (put < static_cast<size_t>(frames)) recordDropped.fetch_add(static_cast<int64_t>(frames) - static_cast<int64_t>(put));
    }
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
}

namespace {
TrackTiming noGrid(const EdgeAnalysis& e) {
  TrackTiming t;
  t.edges = e;
  return t;
}
}  // namespace

void Engine::playNow(std::unique_ptr<Decoder> d, double gainDb, const EdgeAnalysis& e, int64_t token) {
  playNow(std::move(d), gainDb, noGrid(e), token);
}

void Engine::setNext(std::unique_ptr<Decoder> d, double gainDb, const EdgeAnalysis& e, int64_t token) {
  setNext(std::move(d), gainDb, noGrid(e), token);
}

void Engine::playNow(std::unique_ptr<Decoder> d, double gainDb, const TrackTiming& t, int64_t token) {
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
  impl_->send({Command::PlayNow, impl_->makeVoice(std::move(d), gainDb, t.edges, token, t.edges.leadingSilenceSec)});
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
  Voice* v = impl_->makeVoice(std::move(d), gainDb, t.edges, token,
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

void Engine::skip() { impl_->send({Command::Skip, nullptr}); }
void Engine::pause() { impl_->paused.store(true); }
void Engine::resume() { impl_->paused.store(false); }
void Engine::setMasterGain(float g) { impl_->masterGain.store(std::max(0.0f, g)); }
double Engine::positionSec() const { return impl_->position.load(); }
double Engine::nextTransitionAtSec() const { return impl_->nextTransition.load(); }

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
    }
    m.renderBlock(out + 2 * done, n);
    done += n;
  }
}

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
  if (ev.type == EngineEvent::TrackStarted && ev.token == impl_->ctrlNextToken) {
    impl_->ctrlCurTiming = impl_->ctrlNextTiming;
    impl_->ctrlCurToken = ev.token;
    impl_->ctrlNextToken = -1;
    impl_->ctrlNextKind = -1;
  }
  return true;
}

}  // namespace nd
