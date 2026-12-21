#include "nd/beats.h"

#include <algorithm>
#include <cmath>
#include <vector>

#include "dsp/onsets/DetectionFunction.h"
#include "dsp/tempotracking/TempoTrackV2.h"

namespace nd {
namespace {
constexpr int kStep = 512;
constexpr int kFrame = 1024;
constexpr size_t kMinBeats = 16;
constexpr double kMaxResidualMs = 50.0;  // residual RMS at which steadiness reaches 0
}  // namespace

BeatGrid analyzeBeats(const float* mono, size_t frames, int rate) {
  BeatGrid none;
  if (!mono || rate <= 0 || frames < static_cast<size_t>(kFrame)) return none;

  DFConfig cfg{};
  cfg.stepSize = kStep;
  cfg.frameLength = kFrame;
  cfg.DFType = DF_COMPLEXSD;
  cfg.dbRise = 3;
  cfg.adaptiveWhitening = false;
  cfg.whiteningRelaxCoeff = -1;
  cfg.whiteningFloor = -1;
  DetectionFunction det(cfg);

  std::vector<double> df, buf(kFrame);
  double energy = 0;
  for (size_t pos = 0; pos + kFrame <= frames; pos += kStep) {
    for (int i = 0; i < kFrame; ++i) {
      buf[i] = mono[pos + i];
      energy += buf[i] * buf[i];
    }
    df.push_back(det.processTimeDomain(buf.data()));
  }
  if (df.size() < 4 || energy / (df.size() * kFrame) < 1e-8) return none;  // silence
  df.erase(df.begin(), df.begin() + 2);  // first frames carry no history (as in qm's own beat tracker)

  TempoTrackV2 tt(static_cast<float>(rate), kStep);
  std::vector<double> periods(df.size()), tempi, beats;  // qm writes into a pre-sized period vector
  tt.calculateBeatPeriod(df, periods, tempi);
  tt.calculateBeats(df, periods, beats);
  if (beats.size() < kMinBeats) return none;

  // Least-squares fit: time = c + s * index.
  const double toSec = static_cast<double>(kStep) / rate;
  const double n = static_cast<double>(beats.size());
  double sx = 0, sy = 0, sxx = 0, sxy = 0;
  for (size_t i = 0; i < beats.size(); ++i) {
    const double x = static_cast<double>(i), y = (beats[i] + 2) * toSec;
    sx += x; sy += y; sxx += x * x; sxy += x * y;
  }
  const double s = (n * sxy - sx * sy) / (n * sxx - sx * sx);
  const double c = (sy - s * sx) / n;
  if (!(s > 0)) return none;
  double ss = 0;
  for (size_t i = 0; i < beats.size(); ++i) {
    const double r = (beats[i] + 2) * toSec - (c + s * static_cast<double>(i));
    ss += r * r;
  }
  const double rmsMs = std::sqrt(ss / n) * 1000.0;

  BeatGrid g;
  g.bpm = 60.0 / s;
  g.firstBeatSec = c - std::floor(c / s) * s;
  g.steadiness = std::clamp(1.0 - rmsMs / kMaxResidualMs, 0.0, 1.0);
  return g;
}

}  // namespace nd
