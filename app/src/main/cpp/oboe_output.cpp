#include "oboe_output.h"

#include <android/log.h>
#include <time.h>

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
  anchored_.store(false);  // callback timing changes with the device
  const oboe::Result r = b.openStream(stream_);
  if (r != oboe::Result::OK) {
    LOGW("openStream failed: %s", oboe::convertToText(r));
    return false;
  }
  const oboe::Result started = stream_->requestStart();
  if (started != oboe::Result::OK) {
    LOGW("requestStart failed: %s", oboe::convertToText(started));
    stream_->close();
    stream_.reset();  // so the next start() retries from scratch
    return false;
  }
  return true;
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

namespace {
constexpr double kAnchorSmoothing = 0.05;  // EMA over ~20 callbacks: steadies scheduling jitter
int64_t monotonicNs() {
  timespec ts;
  clock_gettime(CLOCK_MONOTONIC, &ts);
  return static_cast<int64_t>(ts.tv_sec) * 1000000000LL + ts.tv_nsec;
}
}  // namespace

int64_t OboeOutput::frameTimeNs(int64_t frame) const {
  if (!anchored_.load()) return -1;
  return static_cast<int64_t>(static_cast<double>(frame) * 1e9 / kSampleRate + anchorNs_.load());
}

int OboeOutput::latencyMillis() {
  std::lock_guard<std::mutex> lk(mu_);
  if (!stream_) return -1;
  auto r = stream_->calculateLatencyMillis();
  return r ? static_cast<int>(r.value() + 0.5) : -1;
}

int OboeOutput::deviceId() {
  std::lock_guard<std::mutex> lk(mu_);
  return stream_ ? stream_->getDeviceId() : 0;
}

oboe::DataCallbackResult OboeOutput::onAudioReady(oboe::AudioStream*, void* audioData, int32_t numFrames) {
  const double off = static_cast<double>(monotonicNs()) - static_cast<double>(engine_.framesRendered()) * 1e9 / kSampleRate;
  if (anchored_.load(std::memory_order_relaxed)) {
    const double a = anchorNs_.load(std::memory_order_relaxed);
    anchorNs_.store(a + kAnchorSmoothing * (off - a));
  } else {
    anchorNs_.store(off);
    anchored_.store(true);
  }
  engine_.render(static_cast<float*>(audioData), numFrames);
  return oboe::DataCallbackResult::Continue;
}

void OboeOutput::onErrorAfterClose(oboe::AudioStream* closed, oboe::Result error) {
  // Typically ErrorDisconnected: the output device changed (Bluetooth connected/disconnected).
  // Reopen on the new default device; the engine keeps its state.
  LOGW("stream closed: %s; reopening", oboe::convertToText(error));
  std::lock_guard<std::mutex> lk(mu_);
  if (stream_.get() != closed) return;  // a stream we already stopped/replaced ourselves
  stream_.reset();
  if (wanted_) open();
}

}  // namespace nd
