#include "nd/gain.h"

#include <algorithm>
#include <cmath>

namespace nd {

double computeGainDb(const LoudnessResult& l, double targetLufs) {
  return std::clamp(targetLufs - l.integratedLufs, kMinGainDb, kMaxGainDb);
}

float volumeStepToGain(int step, int totalSteps, int capStep) {
  if (step <= 0 || totalSteps <= 0) return 0.0f;
  const int s = std::min({step, capStep, totalSteps});
  if (s <= 0) return 0.0f;
  const double frac = static_cast<double>(s) / totalSteps;
  return static_cast<float>(std::pow(10.0, (-50.0 * (1.0 - frac)) / 20.0));
}

}  // namespace nd
