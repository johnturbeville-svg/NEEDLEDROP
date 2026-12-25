#pragma once
#include <vector>

#include "nd/analysis.h"

namespace nd {

constexpr double kBalancedLufs = -14.0;
constexpr double kPartyBoostLufs = -10.0;
constexpr double kCeilingDbtp = -1.0;
constexpr double kMinGainDb = -24.0;
constexpr double kMaxGainDb = 12.0;

// Gain that brings the track to targetLufs, clamped to [kMinGainDb, kMaxGainDb].
double computeGainDb(const LoudnessResult& loudness, double targetLufs);

// Perceptual volume: step 0 = mute; otherwise -50 dB * (1 - min(step, capStep) / totalSteps).
float volumeStepToGain(int step, int totalSteps, int capStep);

// Stereo-linked look-ahead peak limiter. Real-time safe after construction.
class Limiter {
 public:
  explicit Limiter(int sampleRate, double ceilingDbtp = kCeilingDbtp, double lookaheadMs = 5.0,
                   double releaseMs = 80.0);
  void process(float* interleavedStereo, int frames);
  int latencyFrames() const { return lookahead_; }
  void reset();

 private:
  float ceiling_;
  int lookahead_;
  double releaseCoef_;
  double gain_ = 1.0;
  std::vector<float> delay_;  // stereo ring, lookahead_ frames
  int delayPos_ = 0;
  // Sliding-window minimum of required gain over lookahead_+1 frames (monotonic ring queue).
  std::vector<float> qVal_;
  std::vector<long long> qIdx_;
  int qHead_ = 0, qSize_ = 0;
  long long frameIndex_ = 0;
};

}  // namespace nd
