#pragma once
#include <optional>
#include <vector>

#include "nd/decoder.h"

namespace nd {

struct LoudnessResult {
  double integratedLufs = -70.0;  // floored at -70 for silent tracks
  double truePeakDbtp = -120.0;   // floored at -120 for silent tracks
};

enum class Outro { Fade, Cold };

struct EdgeAnalysis {
  double durationSec = 0;
  double leadingSilenceSec = 0;
  double endOfAudioSec = 0;
  double fadeStartSec = 0;  // == endOfAudioSec when Cold
  Outro outro = Outro::Cold;
};

struct TrackAnalysis {
  LoudnessResult loudness;
  EdgeAnalysis edges;
};

// Single pass over the decoder (from its current position). nullopt on decode error or no audio frames.
std::optional<TrackAnalysis> analyzeFast(Decoder& decoder);

// Exposed for testing: edge analysis from a 100 ms RMS envelope in dBFS.
EdgeAnalysis analyzeEdgesFromEnvelope(const std::vector<double>& envelopeDb, double windowSec, double durationSec);

}  // namespace nd
