#pragma once
#include <cstddef>

namespace nd {

// Constant-tempo beat grid fitted to the tracked beats. bpm 0 = no usable tempo.
struct BeatGrid {
  double bpm = 0;
  double firstBeatSec = 0;  // earliest grid beat at or after 0
  double steadiness = 0;    // 0..1: 1 = metronomic; below kMinSteadiness never beatmix
  int downbeatPhase = -1;   // grid beat index (mod 4) of the bar's "one"; -1 = not confident or no grid
  double downbeatConfidence = 0;  // 0..1 (diagnostics); below kMinDownbeatConfidence the phase is -1
};

constexpr double kMinSteadiness = 0.7;
// Measured on test signals at 100-150 BPM with the "one" on each of the 4 beats: chord change every bar
// 0.42-0.75. Truly ambiguous at most 0.28 (two chords alternating every 2 beats ~0.01, 3/4 waltz <= 0.22,
// plain clicks <= 0.28). 0.35 sits between.
constexpr double kMinDownbeatConfidence = 0.35;

BeatGrid analyzeBeats(const float* mono, size_t frames, int rate);

}  // namespace nd
