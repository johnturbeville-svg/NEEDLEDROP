#pragma once
#include <cstddef>

namespace nd {

// Constant-tempo beat grid fitted to the tracked beats. bpm 0 = no usable tempo.
struct BeatGrid {
  double bpm = 0;
  double firstBeatSec = 0;  // earliest grid beat at or after 0
  double steadiness = 0;    // 0..1: 1 = metronomic; below kMinSteadiness never beatmix
};

constexpr double kMinSteadiness = 0.7;

BeatGrid analyzeBeats(const float* mono, size_t frames, int rate);

}  // namespace nd
