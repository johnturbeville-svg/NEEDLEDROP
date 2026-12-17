// Lock-free single-producer/single-consumer containers.
#pragma once
#include <array>
#include <atomic>
#include <cstddef>
#include <cstring>
#include <vector>

namespace nd {

// Interleaved stereo float ring buffer.
class StereoRing {
 public:
  explicit StereoRing(size_t capacityFrames) : buf_((capacityFrames + 1) * 2), cap_(capacityFrames + 1) {}

  size_t readable() const {
    const size_t w = w_.load(std::memory_order_acquire), r = r_.load(std::memory_order_relaxed);
    return (w + cap_ - r) % cap_;
  }
  size_t writable() const {
    const size_t w = w_.load(std::memory_order_relaxed), r = r_.load(std::memory_order_acquire);
    return (r + cap_ - w - 1) % cap_;
  }
  size_t write(const float* in, size_t frames) {
    size_t n = std::min(frames, writable()), w = w_.load(std::memory_order_relaxed);
    for (size_t i = 0; i < n; ++i) {
      buf_[2 * w] = in[2 * i];
      buf_[2 * w + 1] = in[2 * i + 1];
      w = (w + 1) % cap_;
    }
    w_.store(w, std::memory_order_release);
    return n;
  }
  size_t read(float* out, size_t frames) {
    size_t n = std::min(frames, readable()), r = r_.load(std::memory_order_relaxed);
    for (size_t i = 0; i < n; ++i) {
      out[2 * i] = buf_[2 * r];
      out[2 * i + 1] = buf_[2 * r + 1];
      r = (r + 1) % cap_;
    }
    r_.store(r, std::memory_order_release);
    return n;
  }

 private:
  std::vector<float> buf_;
  size_t cap_;
  std::atomic<size_t> w_{0}, r_{0};
};

template <typename T, size_t N>
class SpscQueue {
 public:
  bool push(const T& v) {
    const size_t w = w_.load(std::memory_order_relaxed), next = (w + 1) % N;
    if (next == r_.load(std::memory_order_acquire)) return false;
    items_[w] = v;
    w_.store(next, std::memory_order_release);
    return true;
  }
  bool pop(T& out) {
    const size_t r = r_.load(std::memory_order_relaxed);
    if (r == w_.load(std::memory_order_acquire)) return false;
    out = items_[r];
    r_.store((r + 1) % N, std::memory_order_release);
    return true;
  }

 private:
  std::array<T, N> items_{};
  std::atomic<size_t> w_{0}, r_{0};
};

}  // namespace nd
