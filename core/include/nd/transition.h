#pragma once
#include "nd/analysis.h"
#include "nd/beats.h"

namespace nd {

constexpr double kFadeLeadInSec = 1.0;   // start next track this long after the fade begins
constexpr double kMaxFadeOutSec = 4.0;
constexpr double kBeatmixTolerance = 0.06;  // max tempo change for a beatmix (after half/double folding)
constexpr int kMixBeats = 32;               // 8 bars
constexpr int kMinMixBeats = 16;            // 4 bars, when the outgoing song has no room for 8

struct TrackTiming {
  EdgeAnalysis edges;
  BeatGrid grid;
  bool hasGrid = false;  // false until the full analysis pass has run
};

enum class TransitionKind { Cold, Fade, Beatmix };

struct TransitionPlan {
  TransitionKind kind = TransitionKind::Cold;
  double startNextAtSec = 0;      // position in the outgoing track where the next one starts
  double nextStartOffsetSec = 0;  // where to start the incoming track (leading silence trimmed / first bar)
  double fadeOutSec = 0;          // outgoing fade-down length after the next starts (the whole mix for Beatmix)
  double tempoRatio = 1.0;        // incoming playback speed, key-locked; 1.0 unless Beatmix
  int mixBeats = 0;               // Beatmix only: 32 or 16
  double incomingBeatSec = 0;     // Beatmix only: incoming beat period in its own time after folding
};

TransitionPlan planTransition(const TrackTiming& out, const TrackTiming& in, bool beatmixAllowed);
// Plan 1 behaviour (no beat information): smart fade or cold start.
TransitionPlan planTransition(const EdgeAnalysis& outgoing, const EdgeAnalysis& incoming);

}  // namespace nd
