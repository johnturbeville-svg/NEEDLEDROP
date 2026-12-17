#include "oboe_output.h"

#include <android/log.h>

#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, "NeedledropAudio", __VA_ARGS__)

namespace nd {

bool OboeOutput::open() {
  oboe::AudioStreamBuilder b;
  b.setDirection(oboe::Direction::Output)
      ->setPerformanceMode(oboe::PerformanceMode::LowLatency)
      ->setSharingMode(oboe::SharingMode::Exclusive)  // Oboe falls back to Shared when unavailable
      ->setFormat(oboe::AudioFormat::Float)
      ->setChannelCount(oboe::ChannelCount::Stereo)
      ->setSampleRate(kSampleRate)
      ->setSampleRateConversionQuality(oboe::SampleRateConversionQuality::Medium)
      ->setUsage(oboe::Usage::Media)
      ->setContentType(oboe::ContentType::Music)
      ->setDataCallback(this)
      ->setErrorCallback(this);
  const oboe::Result r = b.openStream(stream_);
  if (r != oboe::Result::OK) {
    LOGW("openStream failed: %s", oboe::convertToText(r));
    return false;
  }
  return stream_->requestStart() == oboe::Result::OK;
}

bool OboeOutput::start() {
  std::lock_guard<std::mutex> lk(mu_);
  wanted_ = true;
  if (stream_) return true;
  return open();
}

void OboeOutput::stop() {
  std::lock_guard<std::mutex> lk(mu_);
  wanted_ = false;
  if (stream_) {
    stream_->stop();
    stream_->close();
    stream_.reset();
  }
}

oboe::DataCallbackResult OboeOutput::onAudioReady(oboe::AudioStream*, void* audioData, int32_t numFrames) {
  engine_.render(static_cast<float*>(audioData), numFrames);
  return oboe::DataCallbackResult::Continue;
}

void OboeOutput::onErrorAfterClose(oboe::AudioStream*, oboe::Result error) {
  // Typically ErrorDisconnected: the output device changed (Bluetooth connected/disconnected).
  // Reopen on the new default device; the engine keeps its state.
  LOGW("stream closed: %s; reopening", oboe::convertToText(error));
  std::lock_guard<std::mutex> lk(mu_);
  stream_.reset();
  if (wanted_) open();
}

}  // namespace nd
