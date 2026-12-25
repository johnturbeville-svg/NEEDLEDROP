// Linkwitz-Riley 4th-order three-band split (200 Hz, 2.5 kHz): the beatmix bass swap and the DJ EQ.
// The low band runs through the 2.5 kHz allpass too, so low + mid + high sums flat.
#pragma once
#include <cstddef>

namespace nd {

class Crossover {
 public:
  explicit Crossover(int rate, double lowHz = 200.0, double highHz = 2500.0);
  // In place. Until activate(), output is exactly the input (filters still run so their state is warm);
  // after it, output glides over 10 ms to low * lowGain + mid * midGain + high * highGain;
  // band gain changes also glide (10 ms per unit of gain). Real-time safe.
  void process(float* stereo, size_t frames, float lowGain, float midGain, float highGain);
  void activate() { target_ = 1.0; }

 private:
  struct Biquad {
    double b0, b1, b2, a1, a2;
    double z1[2] = {0, 0}, z2[2] = {0, 0};
    double run(double x, int ch);
  };
  Biquad lp_[2], hp_[2];      // low split: two cascaded Butterworth sections each = LR4
  Biquad lp2_[2], hp2_[2];    // high split of the upper branch (mid / high)
  Biquad aplp_[2], aphp_[2];  // same high split on the low band, summed = its allpass (phase match)
  double mix_ = 0.0, target_ = 0.0, step_ = 0.0;
  double low_ = 1.0, mid_ = 1.0, high_ = 1.0;  // current band gains, gliding to the requested ones (no clicks)
};

}  // namespace nd
