#include "nd/transition.h"

#include <algorithm>
#include <cmath>

namespace nd {
namespace {
double nonNeg(double v) { return std::isfinite(v) ? std::max(0.0, v) : 0.0; }

bool usable(const TrackTiming& t) {
  return t.hasGrid && std::isfinite(t.grid.bpm) && t.grid.bpm > 0 && std::isfinite(t.grid.firstBeatSec) &&
         t.grid.steadiness >= kMinSteadiness;
}

// Incoming BPM folded by x2 or /2 when that brings it within tolerance of the outgoing one; 0 if none does.
double foldedBpm(double out, double in) {
  for (double f : {1.0, 2.0, 0.5}) {
    const double b = in * f;
    if (std::fabs(out / b - 1.0) <= kBeatmixTolerance) return b;
  }
  return 0.0;
}

// First bar line (first beat + 4k beats) at or after t.
double barAtOrAfter(double first, double beat, double t) {
  const double k = std::ceil((t - first) / (4 * beat) - 1e-9);
  return first + std::max(0.0, k) * 4 * beat;
}
}  // namespace

TransitionPlan planTransition(const EdgeAnalysis& out, const EdgeAnalysis& in) {
  TransitionPlan p;
  const double end = nonNeg(out.endOfAudioSec);
  p.nextStartOffsetSec = nonNeg(in.leadingSilenceSec);
  if (out.outro == Outro::Fade) {
    p.kind = TransitionKind::Fade;
    p.startNextAtSec = std::min(nonNeg(out.fadeStartSec) + kFadeLeadInSec, end);
    p.fadeOutSec = std::min(end - p.startNextAtSec, kMaxFadeOutSec);
  } else {
    p.kind = TransitionKind::Cold;
    p.startNextAtSec = end;
    p.fadeOutSec = 0.0;
  }
  p.fadeOutSec = nonNeg(p.fadeOutSec);
  return p;
}

TransitionPlan planTransition(const TrackTiming& out, const TrackTiming& in, bool beatmixAllowed) {
  const TransitionPlan fallback = planTransition(out.edges, in.edges);
  if (!beatmixAllowed || !usable(out) || !usable(in)) return fallback;
  const double inBpm = foldedBpm(out.grid.bpm, in.grid.bpm);
  if (inBpm <= 0) return fallback;

  const double outBeat = 60.0 / out.grid.bpm, inBeat = 60.0 / inBpm;
  const double outroEnd = nonNeg(out.edges.outro == Outro::Fade ? out.edges.fadeStartSec : out.edges.endOfAudioSec);
  // Last outgoing bar line at or before the outro end.
  const double bars = std::floor((outroEnd - out.grid.firstBeatSec) / (4 * outBeat) + 1e-9);
  if (bars < 0) return fallback;
  const double mixEnd = out.grid.firstBeatSec + bars * 4 * outBeat;

  int beats = 0;
  for (int b : {kMixBeats, kMinMixBeats})
    if (mixEnd - b * outBeat >= out.grid.firstBeatSec - 1e-9) { beats = b; break; }
  if (beats == 0) return fallback;

  const double inStart = barAtOrAfter(in.grid.firstBeatSec, inBeat, nonNeg(in.edges.leadingSilenceSec));
  if (inStart + beats * inBeat > nonNeg(in.edges.endOfAudioSec)) return fallback;  // incoming too short to mix

  TransitionPlan p;
  p.kind = TransitionKind::Beatmix;
  p.mixBeats = beats;
  p.startNextAtSec = mixEnd - beats * outBeat;
  p.nextStartOffsetSec = inStart;
  p.fadeOutSec = beats * outBeat;
  p.tempoRatio = out.grid.bpm / inBpm;
  p.incomingBeatSec = inBeat;
  return p;
}

}  // namespace nd
