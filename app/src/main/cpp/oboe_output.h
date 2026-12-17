// Oboe output stream that pulls audio from nd::Engine::render.
#pragma once
#include <oboe/Oboe.h>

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

  oboe::DataCallbackResult onAudioReady(oboe::AudioStream*, void* audioData, int32_t numFrames) override;
  void onErrorAfterClose(oboe::AudioStream*, oboe::Result error) override;

 private:
  bool open();
  Engine& engine_;
  std::mutex mu_;
  std::shared_ptr<oboe::AudioStream> stream_;
  bool wanted_ = false;
};

}  // namespace nd
