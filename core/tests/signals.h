// Test-only synthetic signal helpers (interleaved float stereo).
#pragma once
#include <algorithm>
#include <cmath>
#include <cstring>
#include <vector>

#include "nd/decoder.h"

namespace ndtest {

inline double dbToLin(double db) { return std::pow(10.0, db / 20.0); }
inline double linToDb(double v) { return 20.0 * std::log10(std::max(v, 1e-12)); }

inline std::vector<float> sine(double hz, double dbfs, double seconds, int rate) {
  const auto frames = static_cast<size_t>(seconds * rate);
  std::vector<float> out(frames * 2);
  const double amp = dbToLin(dbfs);
  for (size_t i = 0; i < frames; ++i) {
    const float v = static_cast<float>(amp * std::sin(2.0 * M_PI * hz * static_cast<double>(i) / rate));
    out[2 * i] = v;
    out[2 * i + 1] = v;
  }
  return out;
}

inline std::vector<float> silence(double seconds, int rate) {
  return std::vector<float>(static_cast<size_t>(seconds * rate) * 2, 0.0f);
}

// Applies a fade that is linear in dB from 0 dB at startSec to endDb at endSec,
// and silences everything after endSec.
inline std::vector<float> dbFade(std::vector<float> v, double startSec, double endSec, double endDb, int rate) {
  const size_t frames = v.size() / 2;
  for (size_t i = 0; i < frames; ++i) {
    const double t = static_cast<double>(i) / rate;
    double g = 1.0;
    if (t >= endSec) g = 0.0;
    else if (t > startSec) g = dbToLin(endDb * (t - startSec) / (endSec - startSec));
    v[2 * i] = static_cast<float>(v[2 * i] * g);
    v[2 * i + 1] = static_cast<float>(v[2 * i + 1] * g);
  }
  return v;
}

template <typename... Vs>
std::vector<float> concat(const std::vector<float>& first, const Vs&... rest) {
  std::vector<float> out = first;
  (out.insert(out.end(), rest.begin(), rest.end()), ...);
  return out;
}

inline float peak(const float* s, size_t n) {
  float p = 0.0f;
  for (size_t i = 0; i < n; ++i) p = std::max(p, std::fabs(s[i]));
  return p;
}

class VectorDecoder : public nd::Decoder {
 public:
  VectorDecoder(std::vector<float> samples, int rate, int64_t failAfterFrames = -1)
      : s_(std::move(samples)), rate_(rate), failAfter_(failAfterFrames) {}
  int sampleRate() const override { return rate_; }
  int64_t totalFrames() const override { return static_cast<int64_t>(s_.size() / 2); }
  int64_t read(float* out, int64_t frames) override {
    if (failAfter_ >= 0 && pos_ >= failAfter_) return -1;
    int64_t avail = totalFrames() - pos_;
    if (failAfter_ >= 0) avail = std::min(avail, failAfter_ - pos_);
    const int64_t n = std::max<int64_t>(0, std::min(frames, avail));
    std::memcpy(out, s_.data() + pos_ * 2, static_cast<size_t>(n) * 2 * sizeof(float));
    pos_ += n;
    return n;
  }
  bool seekToFrame(int64_t frame) override {
    if (frame < 0 || frame > totalFrames()) return false;
    pos_ = frame;
    return true;
  }

 private:
  std::vector<float> s_;
  int rate_;
  int64_t failAfter_;
  int64_t pos_ = 0;
};


// Stereo 10 ms decaying-sine clicks at the given times.
inline std::vector<float> clickTrack(const std::vector<double>& beatTimesSec, double totalSec, int rate, double freqHz = 1000) {
  std::vector<float> v(static_cast<size_t>(totalSec * rate) * 2, 0.0f);
  const int len = rate / 100;
  for (double t : beatTimesSec) {
    const size_t start = static_cast<size_t>(t * rate);
    for (int i = 0; i < len && start + i < v.size() / 2; ++i) {
      const float x = static_cast<float>(0.8 * std::exp(-5.0 * i / len) * std::sin(2 * M_PI * freqHz * i / rate));
      v[2 * (start + i)] += x;
      v[2 * (start + i) + 1] += x;
    }
  }
  return v;
}

inline std::vector<double> evenBeats(double bpm, double firstSec, double totalSec) {
  std::vector<double> b;
  for (double t = firstSec; t < totalSec; t += 60.0 / bpm) b.push_back(t);
  return b;
}

inline std::vector<float> mono(const std::vector<float>& stereo) {
  std::vector<float> m(stereo.size() / 2);
  for (size_t i = 0; i < m.size(); ++i) m[i] = 0.5f * (stereo[2 * i] + stereo[2 * i + 1]);
  return m;
}

// Stereo triad: root, third, fifth plus each an octave up, total about -18 dBFS.
inline std::vector<float> triad(int rootMidi, bool minor, double seconds, int rate) {
  const int notes[] = {rootMidi, rootMidi + (minor ? 3 : 4), rootMidi + 7};
  std::vector<float> v(static_cast<size_t>(seconds * rate) * 2, 0.0f);
  const double amp = dbToLin(-18) / 6;
  for (int n : notes)
    for (int oct = 0; oct < 2; ++oct) {
      const double hz = 440.0 * std::pow(2.0, (n + 12 * oct - 69) / 12.0);
      for (size_t i = 0; i < v.size() / 2; ++i) {
        const float x = static_cast<float>(amp * std::sin(2 * M_PI * hz * i / rate));
        v[2 * i] += x;
        v[2 * i + 1] += x;
      }
    }
  return v;
}
// Clicks on every beat plus a sustained triad that changes every `beatsPerChange` beats, the changes falling
// on beat indices firstChangeBeat + k * beatsPerChange (cycling C, F, G, Am): harmony marks the bar.
inline std::vector<float> barMusic(double bpm, double firstBeat, double seconds, int rate, int beatsPerChange,
                                   int firstChangeBeat, int chordCycle = 4) {
  const auto beats = evenBeats(bpm, firstBeat, seconds);
  auto v = clickTrack(beats, seconds, rate);
  const int roots[] = {60, 65, 67, 57};
  const bool minor[] = {false, false, false, true};
  std::vector<double> changes = {0.0};
  for (size_t k = static_cast<size_t>(firstChangeBeat); k < beats.size(); k += static_cast<size_t>(beatsPerChange))
    if (beats[k] > 0) changes.push_back(beats[k]);
  changes.push_back(seconds);
  for (size_t c = 0; c + 1 < changes.size(); ++c) {
    const size_t chord = c % static_cast<size_t>(chordCycle);
    const auto seg = triad(roots[chord], minor[chord], changes[c + 1] - changes[c], rate);
    const size_t at = static_cast<size_t>(changes[c] * rate) * 2;
    for (size_t i = 0; i < seg.size() && at + i < v.size(); ++i) v[at + i] += seg[i];
  }
  return v;
}
}  // namespace ndtest
