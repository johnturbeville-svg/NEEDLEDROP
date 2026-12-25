#include "media_decoder.h"

#include <media/NdkMediaCodec.h>
#include <media/NdkMediaExtractor.h>
#include <media/NdkMediaFormat.h>
#include <sys/stat.h>
#include <unistd.h>

#include <algorithm>
#include <cmath>
#include <cstring>
#include <vector>

#include "nd/alac.h"

namespace {

constexpr int64_t kTimeoutUs = 10000;
constexpr int kMaxIdlePolls = 500;  // ~5 s of "try again later" with no progress: treat the codec as stuck
constexpr int32_t kPcmFloat = 4;    // AudioFormat.ENCODING_PCM_FLOAT
constexpr const char* kPcmEncoding = "pcm-encoding";

class MediaDecoder final : public nd::Decoder {
 public:
  ~MediaDecoder() override {
    if (codec_) {
      AMediaCodec_stop(codec_);
      AMediaCodec_delete(codec_);
    }
    if (ex_) AMediaExtractor_delete(ex_);
    if (fd_ >= 0) ::close(fd_);
  }

  static std::unique_ptr<MediaDecoder> open(int fd) {
    std::unique_ptr<MediaDecoder> d(new MediaDecoder());
    d->fd_ = ::dup(fd);
    struct stat st{};
    if (d->fd_ < 0 || ::fstat(d->fd_, &st) != 0) return nullptr;
    d->ex_ = AMediaExtractor_new();
    if (!d->ex_ || AMediaExtractor_setDataSourceFd(d->ex_, d->fd_, 0, st.st_size) != AMEDIA_OK) return nullptr;
    const size_t tracks = AMediaExtractor_getTrackCount(d->ex_);
    for (size_t i = 0; i < tracks; ++i) {
      AMediaFormat* f = AMediaExtractor_getTrackFormat(d->ex_, i);
      const char* mime = nullptr;
      const bool audio = AMediaFormat_getString(f, AMEDIAFORMAT_KEY_MIME, &mime) && mime &&
                         std::strncmp(mime, "audio/", 6) == 0;
      const bool ok = audio && d->configure(i, f, mime);
      AMediaFormat_delete(f);
      // HE-AAC (implicit SBR, e.g. every ADTS .aac) declares its core rate but decodes at twice it: decode the
      // first buffer now so the output format sets the real rate before anyone reads sampleRate(). It is kept.
      if (ok && d->codec_ && !d->pump() && d->pending_.empty()) return nullptr;
      if (ok) return d;
      if (audio) return nullptr;  // first audio track only
    }
    return nullptr;
  }

  int sampleRate() const override { return rate_; }
  int64_t totalFrames() const override { return total_; }

  int64_t read(float* out, int64_t frames) override {
    int64_t got = 0;
    while (got < frames) {
      const size_t avail = (pending_.size() - pendingPos_) / 2;
      if (avail == 0) {
        pending_.clear();
        pendingPos_ = 0;
        if (error_) return got > 0 ? got : -1;
        if (outputDone_) break;
        pump();  // on false it has set error_ or outputDone_, handled above on the next pass
        continue;
      }
      if (discard_ > 0) {
        const auto drop = static_cast<size_t>(std::min<int64_t>(static_cast<int64_t>(avail), discard_));
        pendingPos_ += 2 * drop;
        discard_ -= static_cast<int64_t>(drop);
        continue;
      }
      const auto n = static_cast<size_t>(std::min<int64_t>(static_cast<int64_t>(avail), frames - got));
      std::memcpy(out + 2 * got, pending_.data() + pendingPos_, n * 2 * sizeof(float));
      pendingPos_ += 2 * n;
      got += static_cast<int64_t>(n);
    }
    return got;
  }

  bool seekToFrame(int64_t frame) override {
    if (frame < 0 || rate_ <= 0) return false;
    const auto us = static_cast<int64_t>(static_cast<double>(frame) * 1e6 / rate_);
    if (AMediaExtractor_seekTo(ex_, us, AMEDIAEXTRACTOR_SEEK_PREVIOUS_SYNC) != AMEDIA_OK) return false;
    if (codec_ && AMediaCodec_flush(codec_) != AMEDIA_OK) return false;
    inputDone_ = outputDone_ = error_ = false;
    pending_.clear();
    pendingPos_ = 0;
    // Exact position: drop decoded frames before the target, measured from the first output buffer's timestamp.
    seekTarget_ = frame;
    discard_ = 0;
    aligning_ = true;
    return true;
  }

 private:
  MediaDecoder() = default;

  bool configure(size_t track, AMediaFormat* f, const char* mime) {
    int32_t rate = 0, ch = 0;
    int64_t durUs = -1;
    if (!AMediaFormat_getInt32(f, AMEDIAFORMAT_KEY_SAMPLE_RATE, &rate) || rate <= 0) return false;
    if (!AMediaFormat_getInt32(f, AMEDIAFORMAT_KEY_CHANNEL_COUNT, &ch) || ch <= 0) return false;
    if (AMediaFormat_getInt64(f, AMEDIAFORMAT_KEY_DURATION, &durUs) && durUs > 0)
      total_ = static_cast<int64_t>(std::llround(static_cast<double>(durUs) * rate / 1e6));
    rate_ = rate;
    channels_ = ch;
    codec_ = AMediaCodec_createDecoderByType(mime);
    if (!codec_) return std::strcmp(mime, "audio/alac") == 0 && configureAlac(track, f);
    AMediaFormat_setInt32(f, kPcmEncoding, kPcmFloat);  // a request; the output format says what we got
    if (AMediaCodec_configure(codec_, f, nullptr, nullptr, 0) != AMEDIA_OK) return false;
    if (AMediaCodec_start(codec_) != AMEDIA_OK) return false;
    AMediaExtractor_selectTrack(ex_, track);
    return true;
  }

  // Phones without a system ALAC decoder: decode the extractor's packets with Apple's decoder.
  bool configureAlac(size_t track, AMediaFormat* f) {
    void* cookie = nullptr;
    size_t size = 0;
    if (!AMediaFormat_getBuffer(f, "csd-0", &cookie, &size) || !cookie) return false;
    alac_ = nd::AlacPacketDecoder::create(static_cast<const uint8_t*>(cookie), size);
    if (!alac_) return false;
    AMediaExtractor_selectTrack(ex_, track);
    return true;
  }

  bool pumpAlac() {
    const ssize_t n = AMediaExtractor_getSampleSize(ex_);
    if (n < 0) {
      outputDone_ = true;
      return false;
    }
    packet_.resize(static_cast<size_t>(n));
    if (AMediaExtractor_readSampleData(ex_, packet_.data(), packet_.size()) != n) {
      error_ = true;
      return false;
    }
    const int64_t pts = AMediaExtractor_getSampleTime(ex_);
    const int frames = alac_->framesPerPacket();
    const size_t base = pending_.size();
    pending_.resize(base + static_cast<size_t>(frames) * 2);
    const int got = alac_->decode(packet_.data(), packet_.size(), pending_.data() + base, frames);
    if (got < 0) {
      pending_.resize(base);
      error_ = true;
      return false;
    }
    pending_.resize(base + static_cast<size_t>(got) * 2);
    if (aligning_) {
      const auto start = static_cast<int64_t>(std::llround(static_cast<double>(pts < 0 ? 0 : pts) * rate_ / 1e6));
      discard_ = std::max<int64_t>(0, seekTarget_ - start);
      aligning_ = false;
    }
    AMediaExtractor_advance(ex_);
    return true;
  }

  // Feeds input and takes at most one output buffer. False when nothing more will come (end or error).
  bool pump() {
    if (alac_) return pumpAlac();
    for (int idle = 0; idle < kMaxIdlePolls; ++idle) {
      if (!inputDone_) feed();
      AMediaCodecBufferInfo info{};
      const ssize_t o = AMediaCodec_dequeueOutputBuffer(codec_, &info, kTimeoutUs);
      if (o >= 0) {
        size_t size = 0;
        uint8_t* buf = AMediaCodec_getOutputBuffer(codec_, static_cast<size_t>(o), &size);
        if (buf && info.size > 0) {
          if (aligning_) {
            const auto start = static_cast<int64_t>(std::llround(static_cast<double>(info.presentationTimeUs) * rate_ / 1e6));
            discard_ = std::max<int64_t>(0, seekTarget_ - start);
            aligning_ = false;
          }
          append(buf + info.offset, static_cast<size_t>(info.size));
        }
        AMediaCodec_releaseOutputBuffer(codec_, static_cast<size_t>(o), false);
        if (info.flags & AMEDIACODEC_BUFFER_FLAG_END_OF_STREAM) outputDone_ = true;
        return !outputDone_ || !pending_.empty();
      }
      if (o == AMEDIACODEC_INFO_OUTPUT_FORMAT_CHANGED) {
        AMediaFormat* f = AMediaCodec_getOutputFormat(codec_);
        int32_t v = 0;
        if (AMediaFormat_getInt32(f, AMEDIAFORMAT_KEY_CHANNEL_COUNT, &v) && v > 0) channels_ = v;
        if (AMediaFormat_getInt32(f, AMEDIAFORMAT_KEY_SAMPLE_RATE, &v) && v > 0 && v != rate_) {
          if (total_ > 0) total_ = std::llround(static_cast<double>(total_) * v / rate_);
          rate_ = v;  // frames, seeks and timestamps all count at the rate actually decoded
        }
        floatPcm_ = AMediaFormat_getInt32(f, kPcmEncoding, &v) && v == kPcmFloat;
        AMediaFormat_delete(f);
        continue;
      }
      if (o == AMEDIACODEC_INFO_TRY_AGAIN_LATER || o == AMEDIACODEC_INFO_OUTPUT_BUFFERS_CHANGED) continue;
      error_ = true;
      return false;
    }
    error_ = true;  // stuck
    return false;
  }

  void feed() {
    const ssize_t i = AMediaCodec_dequeueInputBuffer(codec_, kTimeoutUs);
    if (i < 0) return;
    size_t cap = 0;
    uint8_t* buf = AMediaCodec_getInputBuffer(codec_, static_cast<size_t>(i), &cap);
    const ssize_t n = buf ? AMediaExtractor_readSampleData(ex_, buf, cap) : -1;
    if (n < 0) {
      AMediaCodec_queueInputBuffer(codec_, static_cast<size_t>(i), 0, 0, 0, AMEDIACODEC_BUFFER_FLAG_END_OF_STREAM);
      inputDone_ = true;
      return;
    }
    const int64_t pts = AMediaExtractor_getSampleTime(ex_);
    AMediaCodec_queueInputBuffer(codec_, static_cast<size_t>(i), 0, static_cast<size_t>(n), pts < 0 ? 0 : pts, 0);
    AMediaExtractor_advance(ex_);
  }

  // Interleaved PCM (int16 or float, any channel count) -> interleaved float stereo, same downmix as the
  // built-in decoders: mono duplicated; more than two channels: even channels averaged into L, odd into R.
  void append(const uint8_t* data, size_t bytes) {
    const size_t sampleBytes = floatPcm_ ? 4 : 2;
    const size_t frames = bytes / (sampleBytes * static_cast<size_t>(channels_));
    const size_t base = pending_.size();
    pending_.resize(base + frames * 2);
    float* out = pending_.data() + base;
    auto sample = [&](size_t idx) -> float {
      if (floatPcm_) {
        float f;
        std::memcpy(&f, data + idx * 4, 4);
        return f;
      }
      int16_t s;
      std::memcpy(&s, data + idx * 2, 2);
      return static_cast<float>(s) / 32768.0f;
    };
    for (size_t fr = 0; fr < frames; ++fr) {
      const size_t at = fr * static_cast<size_t>(channels_);
      if (channels_ == 1) {
        out[2 * fr] = out[2 * fr + 1] = sample(at);
      } else if (channels_ == 2) {
        out[2 * fr] = sample(at);
        out[2 * fr + 1] = sample(at + 1);
      } else {
        float l = 0, r = 0;
        int nl = 0, nr = 0;
        for (int c = 0; c < channels_; ++c) {
          if (c % 2 == 0) { l += sample(at + c); ++nl; } else { r += sample(at + c); ++nr; }
        }
        out[2 * fr] = l / static_cast<float>(nl);
        out[2 * fr + 1] = r / static_cast<float>(nr);
      }
    }
  }

  int fd_ = -1;
  AMediaExtractor* ex_ = nullptr;
  AMediaCodec* codec_ = nullptr;
  int rate_ = 0, channels_ = 0;
  int64_t total_ = -1;
  bool floatPcm_ = false, inputDone_ = false, outputDone_ = false, error_ = false;
  std::unique_ptr<nd::AlacPacketDecoder> alac_;  // set instead of codec_ for ALAC without a system decoder
  std::vector<uint8_t> packet_;
  std::vector<float> pending_;  // decoded interleaved stereo not yet handed out
  size_t pendingPos_ = 0;
  bool aligning_ = false;
  int64_t seekTarget_ = 0, discard_ = 0;
};

}  // namespace

std::unique_ptr<nd::Decoder> openMediaDecoder(int fd) {
  if (fd < 0) return nullptr;
  return MediaDecoder::open(fd);
}
