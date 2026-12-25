#include "nd/tonal.h"

#include <algorithm>
#include <array>
#include <cmath>

#include "dsp/chromagram/Chromagram.h"
#include "dsp/keydetection/GetKeyMode.h"

namespace nd {
namespace {
constexpr double kSilenceRms = 0.00316;  // -50 dBFS
constexpr double kMinKeyMargin = 0.05;   // best vs. second-best mean key strength
constexpr double kMinChordCos = 0.6;

double midiHz(int m) { return 440.0 * std::pow(2.0, (m - 69) / 12.0); }

double rms(const float* x, size_t n) {
  double s = 0;
  for (size_t i = 0; i < n; ++i) s += static_cast<double>(x[i]) * x[i];
  return n ? std::sqrt(s / n) : 0.0;
}
}  // namespace

KeyResult analyzeKey(const float* mono, size_t frames, int rate) {
  KeyResult none;
  if (!mono || rate <= 0 || rms(mono, frames) < kSilenceRms) return none;
  GetKeyMode km(GetKeyMode::Config(rate, 440.0f));
  const size_t block = static_cast<size_t>(km.getBlockSize()), hop = static_cast<size_t>(km.getHopSize());
  std::vector<double> buf(block);
  std::array<int, 24> votes{};
  std::array<double, 24> strength{};
  int blocks = 0;
  for (size_t pos = 0; pos + block <= frames; pos += hop) {
    for (size_t i = 0; i < block; ++i) buf[i] = mono[pos + i];
    const int k = km.process(buf.data());  // 1..12 major C..B, 13..24 minor C..B
    if (k >= 1 && k <= 24) ++votes[k - 1];
    const double* s = km.getKeyStrengths();
    for (int i = 0; i < 24; ++i) strength[i] += s[i];
    ++blocks;
  }
  if (blocks == 0) return none;
  std::array<int, 24> order{};
  for (int i = 0; i < 24; ++i) order[i] = i;
  std::sort(order.begin(), order.end(), [&](int a, int b) { return strength[a] > strength[b]; });
  if ((strength[order[0]] - strength[order[1]]) / blocks < kMinKeyMargin) return none;
  const int best = static_cast<int>(std::max_element(votes.begin(), votes.end()) - votes.begin());
  return {best % 12, best >= 12, static_cast<double>(votes[best]) / blocks};
}

std::vector<ChordSegment> analyzeChords(const float* mono, size_t frames, int rate, const BeatGrid& grid) {
  std::vector<ChordSegment> out;
  if (!mono || rate <= 0 || frames == 0) return {{0.0, -1, false}};
  ChromaConfig cfg{};
  cfg.FS = rate;
  cfg.min = midiHz(36);  // C2, so chroma bin 0 is C
  cfg.max = midiHz(96);  // C7
  cfg.BPO = 12;
  cfg.CQThresh = 0.0054;
  cfg.normalise = MathUtilities::NormaliseNone;
  Chromagram chroma(cfg);
  const size_t frame = static_cast<size_t>(chroma.getFrameSize());
  const size_t hop = 2048;

  // Segment boundaries: beats, or 0.5 s steps without a grid.
  const double step = grid.bpm > 0 ? 60.0 / grid.bpm : 0.5;
  const double origin = grid.bpm > 0 ? grid.firstBeatSec - std::ceil(grid.firstBeatSec / step) * step : 0.0;
  const double total = static_cast<double>(frames) / rate;
  const size_t nSeg = static_cast<size_t>(std::ceil((total - origin) / step));
  std::vector<std::array<double, 12>> sum(nSeg, std::array<double, 12>{});
  std::vector<double> energy(nSeg, 0.0);
  std::vector<int> count(nSeg, 0);

  std::vector<double> buf(frame);
  for (size_t pos = 0; pos < frames; pos += hop) {
    double e = 0;
    for (size_t i = 0; i < frame; ++i) {
      const size_t j = pos + i;
      buf[i] = j < frames ? mono[j] : 0.0;
      e += buf[i] * buf[i];
    }
    const double centre = (pos + frame / 2.0) / rate;
    const long seg = static_cast<long>(std::floor((std::min(centre, total - 1e-9) - origin) / step));
    if (seg < 0 || static_cast<size_t>(seg) >= nSeg) continue;
    const double* c = chroma.process(buf.data());
    for (int b = 0; b < 12; ++b) sum[seg][b] += c[b];
    energy[seg] += e / frame;
    ++count[seg];
  }

  std::vector<int> label(nSeg, -1);  // 0..11 major, 12..23 minor, -1 none
  for (size_t s = 0; s < nSeg; ++s) {
    if (count[s] == 0 || std::sqrt(energy[s] / count[s]) < kSilenceRms) continue;
    double norm = 0;
    for (double v : sum[s]) norm += v * v;
    if (norm <= 0) continue;
    double best = kMinChordCos;
    for (int t = 0; t < 24; ++t) {
      const int root = t % 12;
      const int third = (root + (t >= 12 ? 3 : 4)) % 12, fifth = (root + 7) % 12;
      const double cos = (sum[s][root] + sum[s][third] + sum[s][fifth]) / (std::sqrt(norm) * std::sqrt(3.0));
      if (cos > best) { best = cos; label[s] = t; }
    }
  }
  // 3-frame median smoothing over labels (majority of three).
  std::vector<int> smooth = label;
  for (size_t s = 1; s + 1 < nSeg; ++s)
    if (label[s - 1] == label[s + 1] && label[s] != label[s - 1]) smooth[s] = label[s - 1];
  // Merge equal neighbours; segments of one frame fold into their predecessor.
  for (size_t s = 0; s < nSeg; ++s) {
    const double start = std::max(0.0, origin + s * step);
    const int l = smooth[s];
    const bool lonely = s + 1 < nSeg && smooth[s + 1] != l && !out.empty();
    if (!out.empty() && (lonely || l == (out.back().root < 0 ? -1 : out.back().root + (out.back().minor ? 12 : 0)))) continue;
    out.push_back({start, l < 0 ? -1 : l % 12, l >= 12});
  }
  if (out.empty()) out.push_back({0.0, -1, false});
  return out;
}

}  // namespace nd
