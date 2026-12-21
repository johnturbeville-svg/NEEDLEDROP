#pragma once
#include <cstddef>
#include <vector>

#include "nd/beats.h"

namespace nd {

struct KeyResult {
  int tonic = -1;  // 0 = C .. 11 = B; -1 = no key
  bool minor = false;
  double confidence = 0;  // 0..1: share of analysis blocks agreeing with the key
};

struct ChordSegment {
  double startSec;
  int root;  // 0 = C .. 11 = B; -1 = no chord
  bool minor;
};

KeyResult analyzeKey(const float* mono, size_t frames, int rate);
// Approximate chord timeline, one decision per beat (or per 0.5 s without a grid).
std::vector<ChordSegment> analyzeChords(const float* mono, size_t frames, int rate, const BeatGrid& grid);

}  // namespace nd
