// Counts heap allocations made by the calling thread while audio-thread code runs.
// Needs the linker's malloc wrapping (non-sanitizer Linux builds); skipped otherwise.
#include <gtest/gtest.h>

#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstdlib>
#include <memory>
#include <new>
#include <thread>

#include "nd/analysis.h"
#include "signals.h"
#include "nd/engine.h"
#include "voice.h"

using namespace ndtest;

#ifdef ND_ALLOC_COUNTING
namespace {
thread_local bool tCounting = false;
thread_local long tAllocs = 0;
thread_local size_t tLargest = 0;
void note(size_t n) {
  if (!tCounting) return;
  ++tAllocs;
  tLargest = std::max(tLargest, n);
}
}  // namespace
extern "C" {
void* __real_malloc(size_t);
int __real_posix_memalign(void**, size_t, size_t);
void* __wrap_malloc(size_t n) {
  note(n);
  return __real_malloc(n);
}
int __wrap_posix_memalign(void** p, size_t a, size_t n) {
  note(n);
  return __real_posix_memalign(p, a, n);
}
}
// libstdc++'s operator new calls malloc from inside the shared library, out of --wrap's reach: replace it.
void* operator new(size_t n) {
  note(n);
  if (void* p = __real_malloc(n ? n : 1)) return p;
  throw std::bad_alloc();
}
void operator delete(void* p) noexcept { std::free(p); }
void operator delete(void* p, size_t) noexcept { std::free(p); }
#endif

namespace {
constexpr int kRate = 48000;

struct Counting {
#ifdef ND_ALLOC_COUNTING
  Counting() { tAllocs = 0; tLargest = 0; tCounting = true; }
  ~Counting() { tCounting = false; }
  long count() const { return tAllocs; }
  size_t largest() const { return tLargest; }
#else
  long count() const { return 0; }
  size_t largest() const { return 0; }
#endif
};
}  // namespace

// The beatmix starts (setSpeed) and steers on the audio thread: every speed the planner allows must be
// reachable without growing Rubber Band's buffers there.
TEST(RealTime, stretchSpeedChangesDoNotAllocate) {
#ifndef ND_ALLOC_COUNTING
  GTEST_SKIP() << "allocation counting needs the wrapped-malloc build";
#endif
  for (double speed : {0.94, 0.9, 0.85, 1.06, 1.12, 1.0}) {
    nd::Voice v(std::make_unique<VectorDecoder>(sine(440, -12, 6, kRate), kRate), kRate, 0, nd::EdgeAnalysis{}, 1, 0);
    v.enableStretch();
    std::vector<float> buf(512 * 2);
    long allocs = 0;
    for (int i = 0; i < 600; ++i) {  // to the end of the song, including the final flush
      v.fill();
      Counting c;
      if (i == 20) v.setSpeed(speed);
      if (i > 20) v.setSpeed(speed * (1.0 + 0.004 * ((i % 7) - 3) / 3.0));  // steering-sized nudges
      v.pull(buf.data(), 512);
      allocs += c.count();
    }
    EXPECT_EQ(allocs, 0) << "speed " << speed;
  }
}

// DJ decks change key lock, speed (pitch fader x bend) and loops on the audio thread.
TEST(RealTime, keyLockAndLoopDoNotAllocate) {
#ifndef ND_ALLOC_COUNTING
  GTEST_SKIP() << "allocation counting needs the wrapped-malloc build";
#endif
  nd::Voice v(std::make_unique<VectorDecoder>(sine(440, -12, 30, kRate), kRate), kRate, 0, nd::EdgeAnalysis{}, 1, 0);
  v.enableStretch();
  v.enableHistory(20);
  std::vector<float> buf(512 * 2);
  long allocs = 0;
  for (int i = 0; i < 2400; ++i) {
    v.fill();
    Counting c;
    if (i % 300 == 50) v.setKeyLock((i / 300) % 2 == 1);
    v.setSpeed(0.8064 + 0.4 * ((i % 200) / 199.0));
    if (i % 400 == 100) v.setLoop(v.positionSec(), 2.0);
    if (i % 400 == 300) v.clearLoop();
    v.pull(buf.data(), 512);
    allocs += c.count();
  }
  EXPECT_EQ(allocs, 0);
}

// DJ Mode renders two decks with every control moving: the mixer must not allocate either.
TEST(RealTime, djRenderDoesNotAllocate) {
#ifndef ND_ALLOC_COUNTING
  GTEST_SKIP() << "allocation counting needs the wrapped-malloc build";
#endif
  nd::TrackTiming t;
  t.edges.durationSec = t.edges.endOfAudioSec = t.edges.fadeStartSec = 30;
  t.edges.outro = nd::Outro::Cold;
  nd::Engine e(kRate, true);  // the worker decodes, so only the audio thread is counted
  std::vector<float> buf(256 * 2);
  e.playNow(std::make_unique<VectorDecoder>(sine(440, -12, 30, kRate), kRate), 0, t, 1);
  for (int i = 0; i < 20; ++i) e.render(buf.data(), 256);
  e.enterDj();
  e.djLoad(1, std::make_unique<VectorDecoder>(sine(330, -12, 30, kRate), kRate), 0, t, 2, 0);
  e.djPlay(1, true);
  for (int i = 0; i < 20; ++i) {
    e.render(buf.data(), 256);
    std::this_thread::sleep_for(std::chrono::milliseconds(2));
  }
  long allocs = 0;
  for (int i = 0; i < 2 * kRate / 256; ++i) {
    e.djSetFader(1, static_cast<float>(i % 50) / 49.0f);
    e.djSetCrossfader(static_cast<float>(i % 70) / 69.0f);
    e.djSetEq(1, static_cast<float>(i % 3) * 0.5f, 1.0f, 2.0f - static_cast<float>(i % 3) * 0.5f);
    e.djSetPitch(1, 0.84 + 0.32 * ((i % 90) / 89.0));
    e.djBend(1, (i / 40) % 3 - 1);
    if (i % 100 == 50) e.djSetKeyLock(1, (i / 100) % 2 == 1);
    const float g = static_cast<float>(i % 25) - 12.0f;
    const float eq[nd::kEqBands] = {g, -g, g * 0.5f, 3, -3};
    e.setSpeakerEq(eq, i % 200 < 100);
    if (i == 10) e.lastCallFade(30.0);
    if (i == 300) e.cancelLastCallFade();
    Counting c;
    e.render(buf.data(), 256);
    allocs += c.count();
  }
  EXPECT_EQ(allocs, 0);
}

namespace {
// A long 120 BPM click stream generated on the fly (no samples held), like a 3-hour DJ set.
class LongDecoder : public nd::Decoder {
 public:
  LongDecoder(double seconds, int rate, bool lengthKnown) : n_(static_cast<int64_t>(seconds * rate)), rate_(rate), known_(lengthKnown) {}
  int sampleRate() const override { return rate_; }
  int64_t totalFrames() const override { return known_ ? n_ : -1; }
  int64_t read(float* out, int64_t frames) override {
    const int64_t k = std::min(frames, n_ - pos_);
    for (int64_t i = 0; i < k; ++i, ++pos_) out[2 * i] = out[2 * i + 1] = (pos_ % (rate_ / 2)) < 40 ? 0.5f : 0.0f;
    return k;
  }
  bool seekToFrame(int64_t) override { return false; }

 private:
  int64_t n_, pos_ = 0;
  int rate_;
  bool known_;
};
}  // namespace

// Full analysis must not hold a whole DJ set in memory: at 44.1 kHz three hours of mono is ~1.9 GB.
TEST(Memory, fullAnalysisOfLongFileIsBounded) {
#ifndef ND_ALLOC_COUNTING
  GTEST_SKIP() << "allocation counting needs the wrapped-malloc build";
#endif
  constexpr int rate = 4000;
  const size_t limitBytes = static_cast<size_t>(nd::kMaxFullAnalysisSec * rate) * sizeof(float);
  for (bool known : {true, false}) {
    LongDecoder d(3 * 3600, rate, known);
    Counting c;
    auto r = nd::analyzeFull(d);
    const size_t largest = c.largest();
    ASSERT_TRUE(r.has_value());
    EXPECT_LE(largest, limitBytes * 2) << (known ? "length known" : "length unknown");
    EXPECT_EQ(r->grid.bpm, 0);  // too long: waveform only
    // the waveform still covers the whole file: clicks everywhere, so every column has a peak
    EXPECT_GT(*std::min_element(r->waveform.begin(), r->waveform.end()), 0.4f);
  }
}
