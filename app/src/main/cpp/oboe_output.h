// Oboe output stream that pulls audio from nd::Engine::render.
#pragma once
#include <oboe/Oboe.h>

#include <atomic>
#include <memory>
#include <mutex>

#include "nd/engine.h"

namespace nd {

class OboeOutput : public oboe::AudioStreamDataCallback, public oboe::AudioStreamErrorCallback {
 public:
  static constexpr int kSampleRate = 48000;  // Oboe resamples to the device rate if needed

  explicit OboeOutput(Engine& engine) : engine_(engine) {}
  bool start();
  void stop();
  // CLOCK_MONOTONIC ns at which the engine rendered output frame `frame` (callback time, smoothed);
  // -1 before the first callback of the current stream.
  int64_t frameTimeNs(int64_t frame) const;
  int latencyMillis();  // Oboe's estimate of write-to-speaker delay; -1 if unknown
  int deviceId();       // AudioDeviceInfo id of the routed output; 0 if unknown

  oboe::DataCallbackResult onAudioReady(oboe::AudioStream*, void* audioData, int32_t numFrames) override;
  void onErrorAfterClose(oboe::AudioStream*, oboe::Result error) override;

 private:
  bool open();
  Engine& engine_;
  std::mutex mu_;
  std::shared_ptr<oboe::AudioStream> stream_;
  bool wanted_ = false;
  // audio thread writes; smoothed (callback ns - frame ns) offset
  std::atomic<double> anchorNs_{0.0};
  std::atomic<bool> anchored_{false};
};

}  // namespace nd
