#pragma once
#include "nd/analysis.h"

namespace nd {

constexpr double kFadeLeadInSec = 1.0;   // start next track this long after the fade begins
constexpr double kMaxFadeOutSec = 4.0;

struct TransitionPlan {
  double startNextAtSec = 0;      // position in the outgoing track where the next one starts
  double nextStartOffsetSec = 0;  // where to start the incoming track (leading silence trimmed)
  double fadeOutSec = 0;          // outgoing fade-down length after the next starts
};

TransitionPlan planTransition(const EdgeAnalysis& outgoing, const EdgeAnalysis& incoming);

}  // namespace nd
