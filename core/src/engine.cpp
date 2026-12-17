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

  // control-side mirror of what is playing (for nextTransitionAtSec)
  EdgeAnalysis ctrlCurEdges;
  int64_t ctrlNextToken = -1;
  EdgeAnalysis ctrlNextEdges;

  // decode worker
  std::mutex voicesMu;
  std::vector<Voice*> live;  // all voices not yet deleted
  std::thread worker;
  std::atomic<bool> stop{false};

  // audio-thread state
  Voice* cur = nullptr;
  Voice* next = nullptr;
  Voice* fading = nullptr;
  int64_t fadeLeft = 0, fadeTotal = 0;
  bool emptySent = false;
  float mixBuf[kMaxBlock * 2];
  float voiceBuf[kMaxBlock * 2];

  Impl(int r, bool t) : rate(r), threaded(t), limiter(r) {}

  // ---- control side ----
  Voice* makeVoice(std::unique_ptr<Decoder> d, double gainDb, const EdgeAnalysis& e, int64_t token) {
    auto* v = new Voice(std::move(d), rate, gainDb, e, token, e.leadingSilenceSec);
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
    retire(fading);
    if (!from) return;
    fading = from;
    from = nullptr;
    fadeTotal = fadeLeft = std::max<int64_t>(1, static_cast<int64_t>(sec * rate));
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
          startFade(cur, kSkipFadeSec);
          if (next) promoteNext();
          break;
      }
    }
  }

  void mixFading(float* out, int n) {
    if (!fading) return;
    const size_t got = fading->pull(voiceBuf, static_cast<size_t>(n));
    for (size_t i = 0; i < got; ++i) {
      const float g = static_cast<float>(std::max<int64_t>(0, fadeLeft - static_cast<int64_t>(i))) / fadeTotal;
      out[2 * i] += voiceBuf[2 * i] * g;
      out[2 * i + 1] += voiceBuf[2 * i + 1] * g;
    }
    fadeLeft -= n;
    if (fadeLeft <= 0 || fading->drained()) retire(fading);
  }

  void renderBlock(float* out, int frames) {
    std::memset(out, 0, sizeof(float) * 2 * static_cast<size_t>(frames));
    int done = 0;
    while (done < frames) {
      int n = frames - done;
      if (cur && next) {
        const TransitionPlan p = planTransition(cur->edges(), next->edges());
        const double until = p.startNextAtSec - cur->positionSec();
        if (until <= 0) {
          const double fadeSec = p.fadeOutSec;
          if (fadeSec > 0) startFade(cur, fadeSec); else retire(cur);
          promoteNext();
          continue;
        }
        n = std::min<int>(n, std::max(1, static_cast<int>(std::ceil(until * rate))));
      }
      float* o = out + 2 * done;
      bool ended = false;
      if (cur) {
        const size_t got = cur->pull(voiceBuf, static_cast<size_t>(n));
        for (size_t i = 0; i < got * 2; ++i) o[i] += voiceBuf[i];
        if (got < static_cast<size_t>(n) && cur->drained()) {
          // track ended (cold end, short read, or read error): next starts right here
          ended = true;
          retire(cur);
          if (next) {
            // mix the fade only over the frames covered so far; the rest belongs to the next pass
            mixFading(o, static_cast<int>(got));
            promoteNext();
            done += static_cast<int>(got);
            continue;
          }
        }
      }
      mixFading(o, n);
      if (ended && !emptySent) {
        emit(EngineEvent::QueueEmpty, 0);
        emptySent = true;
      }
      done += n;
    }
    position.store(cur ? cur->positionSec() : 0.0);
    if (cur && next) nextTransition.store(planTransition(cur->edges(), next->edges()).startNextAtSec);
    const float mg = masterGain.load();
    for (int i = 0; i < frames * 2; ++i) out[i] *= mg;
    limiter.process(out, frames);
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

void Engine::playNow(std::unique_ptr<Decoder> d, double gainDb, const EdgeAnalysis& e, int64_t token) {
  impl_->collectGarbage();
  if (!d) {
    impl_->ctrlEvent(EngineEvent::TrackFailed, token);
    impl_->ctrlEvent(EngineEvent::NeedNext, token);
    return;
  }
  impl_->ctrlCurEdges = e;
  impl_->ctrlNextToken = -1;
  impl_->nextTransition.store(-1.0);
  impl_->send({Command::PlayNow, impl_->makeVoice(std::move(d), gainDb, e, token)});
}

void Engine::setNext(std::unique_ptr<Decoder> d, double gainDb, const EdgeAnalysis& e, int64_t token) {
  impl_->collectGarbage();
  if (!d) {
    impl_->ctrlEvent(EngineEvent::TrackFailed, token);
    impl_->ctrlEvent(EngineEvent::NeedNext, token);
    return;
  }
  impl_->ctrlNextToken = token;
  impl_->ctrlNextEdges = e;
  impl_->nextTransition.store(planTransition(impl_->ctrlCurEdges, e).startNextAtSec);
  impl_->send({Command::SetNext, impl_->makeVoice(std::move(d), gainDb, e, token)});
}

void Engine::clearNext() {
  impl_->ctrlNextToken = -1;
  impl_->nextTransition.store(-1.0);
  impl_->send({Command::ClearNext, nullptr});
}

void Engine::skip() { impl_->send({Command::Skip, nullptr}); }
void Engine::pause() { impl_->paused.store(true); }
void Engine::resume() { impl_->paused.store(false); }
void Engine::setMasterGain(float g) { impl_->masterGain.store(std::max(0.0f, g)); }
double Engine::positionSec() const { return impl_->position.load(); }
double Engine::nextTransitionAtSec() const { return impl_->nextTransition.load(); }

void Engine::render(float* out, int frames) {
  Impl& m = *impl_;
  m.handleCommands();
  if (m.paused.load()) {
    std::memset(out, 0, sizeof(float) * 2 * static_cast<size_t>(frames));
    return;
  }
  int done = 0;
  while (done < frames) {
    const int n = std::min(kMaxBlock, frames - done);
    if (!m.threaded) {
      for (Voice* v : {m.cur, m.next, m.fading})
        if (v) v->fill();
    }
    m.renderBlock(out + 2 * done, n);
    done += n;
  }
}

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
    impl_->ctrlCurEdges = impl_->ctrlNextEdges;
    impl_->ctrlNextToken = -1;
  }
  return true;
}

}  // namespace nd
