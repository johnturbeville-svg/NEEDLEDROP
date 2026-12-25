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
// Below this an unsteady result is noise or speech, not a beat. Steady results always keep their tempo:
// steadiness already proves a beat, and a weak-onset song that can beatmix must not lose it.
constexpr double kMinBeatStrength = 0.4;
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

  // Beat strength: how well the onset curve repeats one tracked beat period later (local autocorrelation,
  // following the tracker's period so a drifting live drummer still counts). Noise ~0.04, speech ~0.25,
  // clicks 0.77-0.99.
  double strength = 0;
  {
    double mean = 0;
    for (double v : df) mean += v;
    mean /= static_cast<double>(df.size());
    double num = 0, den = 0;
    for (size_t t = 0; t < df.size(); ++t) {
      const auto p = static_cast<size_t>(std::lround(periods[t]));
      const double a = df[t] - mean;
      den += a * a;
      if (p > 0 && t + p < df.size()) num += a * (df[t + p] - mean);
    }
    strength = den > 0 ? num / den : 0;
  }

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
  g.firstBeatSec = std::max(0.0, c - std::floor(c / s) * s);  // rounding can give -1e-17
  g.steadiness = std::clamp(1.0 - rmsMs / kMaxResidualMs, 0.0, 1.0);
  if (g.steadiness < kMinSteadiness && strength < kMinBeatStrength) return none;
  return g;
}

}  // namespace nd
