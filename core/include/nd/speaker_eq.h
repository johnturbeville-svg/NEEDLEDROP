#pragma once

namespace nd {

constexpr int kEqBands = 5;
constexpr float kEqBandHz[kEqBands] = {60, 230, 910, 3600, 14000};  // low shelf, 3 peaking, high shelf
constexpr float kEqMaxDb = 12.0f;

// Speaker EQ + mono for the output path. Audio-thread object: no allocation after construction.
class SpeakerEq {
 public:
  explicit SpeakerEq(int sampleRate);
  // Gains clamped to +-12 dB. Changes (and mono on/off) glide over ~50 ms so switching presets never clicks.
  void setTarget(const float gainsDb[kEqBands], bool mono);
  // Pre-gain = -max(0, largest gain) keeps boosts from clipping. Exactly transparent while flat with mono off.
  void process(float* stereo, int frames);

 private:
  struct Biquad {
    double b0 = 1, b1 = 0, b2 = 0, a1 = 0, a2 = 0;
    double s1[2] = {0, 0}, s2[2] = {0, 0};
  };
  void design(int band, double db);
  void applyGains(double t);

  double rate_;
  int rampLen_;
  double cur_[kEqBands] = {}, from_[kEqBands] = {}, to_[kEqBands] = {};
  int rampLeft_ = 0;
  double preGain_ = 1.0;
  double mono_ = 0, monoTo_ = 0, monoStep_;
  Biquad bq_[kEqBands];
};

}  // namespace nd
