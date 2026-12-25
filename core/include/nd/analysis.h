#pragma once
#include <optional>
#include <vector>

#include "nd/beats.h"
#include "nd/decoder.h"
#include "nd/tonal.h"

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

// Second, slower pass: beat grid, key, approximate chords and a 400-point waveform overview.
constexpr int kWaveformPoints = 400;
constexpr double kMaxFullAnalysisSec = 20 * 60;  // longer files (DJ sets, audiobooks) get only the waveform
struct FullAnalysis {
  BeatGrid grid;
  KeyResult key;
  std::vector<ChordSegment> chords;
  std::vector<float> waveform;  // peak |sample| per 1/400 of the track, 0..1
};
std::optional<FullAnalysis> analyzeFull(Decoder& decoder);

// Peak |mono| per 1/pointsPerSec window (the DJ deck's scrolling waveform), up to kMaxFullAnalysisSec.
// Empty when nothing decodes.
std::vector<float> zoomWaveform(Decoder& decoder, int pointsPerSec);

// Exposed for testing: edge analysis from a 100 ms RMS envelope in dBFS.
EdgeAnalysis analyzeEdgesFromEnvelope(const std::vector<double>& envelopeDb, double windowSec, double durationSec);

}  // namespace nd
