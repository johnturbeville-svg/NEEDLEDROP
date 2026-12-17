#include "nd/transition.h"

#include <algorithm>
#include <cmath>

namespace nd {
namespace {
double nonNeg(double v) { return std::isfinite(v) ? std::max(0.0, v) : 0.0; }
}  // namespace

TransitionPlan planTransition(const EdgeAnalysis& out, const EdgeAnalysis& in) {
  TransitionPlan p;
  const double end = nonNeg(out.endOfAudioSec);
  p.nextStartOffsetSec = nonNeg(in.leadingSilenceSec);
  if (out.outro == Outro::Fade) {
    p.startNextAtSec = std::min(nonNeg(out.fadeStartSec) + kFadeLeadInSec, end);
    p.fadeOutSec = std::min(end - p.startNextAtSec, kMaxFadeOutSec);
  } else {
    p.startNextAtSec = end;
    p.fadeOutSec = 0.0;
  }
  p.fadeOutSec = nonNeg(p.fadeOutSec);
  return p;
}

}  // namespace nd
