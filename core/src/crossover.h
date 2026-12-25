// Linkwitz-Riley 4th-order two-band split (200 Hz) for the beatmix bass swap. Low + high sums flat.
#pragma once
#include <cstddef>

namespace nd {

class Crossover {
 public:
  explicit Crossover(int rate, double hz = 200.0);
  // In place. Until activate(), output is exactly the input (filters still run so their state is warm);
  // after it, output glides over 10 ms to low * lowGain + high * highGain;
  // band gain changes also glide over 10 ms. Real-time safe.
  void process(float* stereo, size_t frames, float lowGain, float highGain);
  void activate() { target_ = 1.0; }

 private:
  struct Biquad {
    double b0, b1, b2, a1, a2;
    double z1[2] = {0, 0}, z2[2] = {0, 0};
    double run(double x, int ch);
  };
  Biquad lp_[2], hp_[2];  // two cascaded Butterworth sections each = LR4
  double mix_ = 0.0, target_ = 0.0, step_ = 0.0;
  double low_ = 1.0, high_ = 1.0;  // current band gains, gliding to the requested ones (no clicks)
};

}  // namespace nd
