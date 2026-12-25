// DJ Mode: two decks, up-faders, crossfader, 3-band EQ, pitch and bend, rendered by Engine's audio loop.
#pragma once
#include <atomic>
#include <cstdint>

#include "nd/engine.h"
#include "voice.h"

namespace nd {

// Single writer, single reader, lock-free: the writer fills back() and publishes; the reader gets the newest.
template <typename T>
class TripleBuffer {
 public:
  T& back() { return buf_[back_]; }
  void publish() { back_ = mid_.exchange(back_ | kFresh, std::memory_order_acq_rel) & 3; }
  const T& read() {
    if (mid_.load(std::memory_order_relaxed) & kFresh) front_ = mid_.exchange(front_, std::memory_order_acq_rel) & 3;
    return buf_[front_];
  }

 private:
  static constexpr int kFresh = 4;
  T buf_[3]{};
  std::atomic<int> mid_{1};
  int back_ = 0, front_ = 2;
};

// What the mixer needs from the engine on the audio thread.
struct DjHost {
  virtual void retire(Voice*& v) = 0;
  virtual void emit(EngineEvent::Type t, int64_t token) = 0;
  virtual void fadeOut(Voice*& v, double sec, float fromGain) = 0;

 protected:
  ~DjHost() = default;
};

class DjMixer {
 public:
  static constexpr float kSilent = 0.01f;  // -40 dB effective gain
  static constexpr double kBend = 0.04;
  static constexpr double kExitSec = 1.5;
  static constexpr double kMinPitch = 0.84, kMaxPitch = 1.16;

  DjMixer(int rate, DjHost& host) : rate_(rate), host_(host) { reset(); }

  // Parameters: written by the control thread, read by the audio thread every block.
  std::atomic<float> fader[2], xfader, eq[2][3];
  std::atomic<double> pitch[2];
  std::atomic<int> bend[2];
  void reset();  // deck A up, deck B down, crossfader on A, flat EQ, pitch 1: sounds exactly like the party

  // Audio thread.
  void enter(Voice* a);  // deck A takes the party's song, which keeps its tempo
  void load(int deck, Voice* v);
  void dropAll();  // retires both decks' songs, no events (DJ Mode left before it began)
  void play(int deck, bool on);
  void keyLock(int deck, bool on);
  void loop(int deck, int beats);
  void setGrid(int deck, const BeatGrid& g);
  void sync(int deck);
  bool exit();  // starts the handback glide; false (nothing started) when no deck has a song
  // Adds n frames into out (buf: scratch of n stereo frames). When the handback glide ends, returns true
  // and hands the live deck's voice over in `handback` (nullptr if it ended meanwhile).
  bool render(float* out, int n, float* buf, Voice*& handback);
  void publish(int mode);
  double livePosition() const;
  Voice* voice(int deck) const { return deck_[deck].v; }

  DjStatus status() { return status_.read(); }  // control thread

 private:
  struct Deck {
    Voice* v = nullptr;
    bool playing = false, locked = false, everLive = false;
    double quietSec = 0;
    float eq[3] = {1, 1, 1};  // what the voice has been set to
    int loopBeats = 0;
    double loopStart = 0;
    bool syncStart = false;   // synced while stopped: the next play waits for the matching beat
    int64_t startIn = 0;      // frames until a synced start
    int autoBend = 0;         // sync's phase correction: bend direction and frames left
    int64_t autoBendLeft = 0;
  };
  static bool hasBeats(const Deck& k) { return k.v && k.v->hasGrid && k.v->grid.bpm > 0; }
  static bool bars(const Deck& a, const Deck& b);
  static double phase(const Deck& k, double modulo);  // beats (or bars of 4 beats) into the grid
  float targetGain(int d) const;
  double barsLimitSec(const Deck& k) const;
  void clear(int d);  // DeckDone, then drop
  void drop(int d);

  int rate_;
  DjHost& host_;
  Deck deck_[2];
  float gain_[2] = {0, 0};  // effective gain at the end of the last block (ramps across a block)
  bool keyLock_[2] = {true, true};
  int live_ = 0;
  bool exiting_ = false;
  int exitLive_ = 0;
  int64_t exitPos_ = 0, exitLen_ = 0;
  float exitFrom_[2] = {0, 0}, exitEq_[3] = {1, 1, 1};
  TripleBuffer<DjStatus> status_;
};

}  // namespace nd
