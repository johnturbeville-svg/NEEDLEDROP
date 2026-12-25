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

constexpr int kPhraseBeats = 32;  // 8 bars

// First bar line (grid beat index phase + 4k, k >= 0) at or after t.
double barAtOrAfter(double first, double beat, int phase, double t) {
  const double origin = first + phase * beat;
  const double k = std::ceil((t - origin) / (4 * beat) - 1e-9);
  return origin + std::max(0.0, k) * 4 * beat;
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
  // Bar lines start at the song's "one" when its downbeat is confident; otherwise at the first grid beat (Plan 2).
  const bool outSure = out.grid.downbeatPhase >= 0 && out.grid.downbeatPhase <= 3;
  const double outOrigin = out.grid.firstBeatSec + (outSure ? out.grid.downbeatPhase : 0) * outBeat;
  // Last outgoing bar line at or before the outro end.
  const double bars = std::floor((outroEnd - outOrigin) / (4 * outBeat) + 1e-9);
  if (bars < 0) return fallback;
  double mixEnd = outOrigin + bars * 4 * outBeat;

  int beats = 0;
  for (int b : {kMixBeats, kMinMixBeats})
    if (mixEnd - b * outBeat >= out.grid.firstBeatSec - 1e-9) { beats = b; break; }
  if (beats == 0) return fallback;

  const bool inSure = in.grid.downbeatPhase >= 0 && in.grid.downbeatPhase <= 3;
  if (outSure && inSure) {
    // Both songs have bars: end on the latest outgoing phrase line (at most one phrase back) if the same mix still
    // fits before it, so the incoming intro phrase starts with an outgoing phrase. Phrases count from the outgoing
    // song's first "one" after its leading silence (the grid itself is extrapolated back into the silence).
    const double phraseLen = kPhraseBeats * outBeat;
    const double phraseOrigin =
        barAtOrAfter(out.grid.firstBeatSec, outBeat, out.grid.downbeatPhase, nonNeg(out.edges.leadingSilenceSec));
    if (phraseOrigin <= mixEnd + 1e-9) {
      const double phrase = phraseOrigin + std::floor((mixEnd - phraseOrigin) / phraseLen + 1e-9) * phraseLen;
      if (mixEnd - phrase <= phraseLen + 1e-9 && phrase - beats * outBeat >= out.grid.firstBeatSec - 1e-9)
        mixEnd = phrase;
    }
  }

  // The incoming song enters on its first "one" after its silence: bars of 4 of its own beats (also when its tempo
  // is folded). Not confident: Plan 2's bars of 4 mix beats from its first beat.
  const double inStart = inSure ? barAtOrAfter(in.grid.firstBeatSec, 60.0 / in.grid.bpm, in.grid.downbeatPhase,
                                               nonNeg(in.edges.leadingSilenceSec))
                                : barAtOrAfter(in.grid.firstBeatSec, inBeat, 0, nonNeg(in.edges.leadingSilenceSec));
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
