#include "nd/alac.h"

#include <cstring>

#include "ALACBitUtilities.h"
#include "ALACDecoder.h"

namespace nd {

class AlacProbe : public ALACDecoder {
 public:
  bool decodedAudio() const { return mActiveElements != 0; }
};

namespace {
constexpr size_t kConfigBytes = 24;  // sizeof(ALACSpecificConfig)
constexpr size_t kPad = 256;  // fixed-size header reads (up to 2 x 31 predictor coefficients) may run past a short packet
constexpr int kMaxChannels = 8;

float sampleAt(const uint8_t* p, int bits) {
  switch (bits) {
    case 16: {
      int16_t s;
      std::memcpy(&s, p, 2);
      return static_cast<float>(s) / 32768.0f;
    }
    case 20:  // left-aligned in 24 bits
    case 24: {
      const int32_t v = static_cast<int32_t>((static_cast<uint32_t>(p[2]) << 24) | (static_cast<uint32_t>(p[1]) << 16) |
                                             (static_cast<uint32_t>(p[0]) << 8)) >> 8;
      return static_cast<float>(v) / 8388608.0f;
    }
    default: {
      int32_t s;
      std::memcpy(&s, p, 4);
      return static_cast<float>(static_cast<double>(s) / 2147483648.0);
    }
  }
}
}  // namespace

AlacPacketDecoder::~AlacPacketDecoder() = default;

std::unique_ptr<AlacPacketDecoder> AlacPacketDecoder::create(const uint8_t* cookie, size_t len) {
  if (!cookie || len < kConfigBytes) return nullptr;
  std::vector<uint8_t> padded(cookie, cookie + len);
  padded.resize(len + kPad, 0);
  std::unique_ptr<AlacPacketDecoder> d(new AlacPacketDecoder());
  d->dec_ = std::make_unique<AlacProbe>();
  if (d->dec_->Init(padded.data(), static_cast<uint32_t>(len)) != 0) return nullptr;
  const ALACSpecificConfig& c = d->dec_->mConfig;
  const int bits = c.bitDepth;
  if (c.numChannels < 1 || c.numChannels > kMaxChannels || c.sampleRate == 0 || c.frameLength == 0 ||
      c.frameLength > 65536 || (bits != 16 && bits != 20 && bits != 24 && bits != 32))
    return nullptr;
  d->rate_ = static_cast<int>(c.sampleRate);
  d->channels_ = c.numChannels;
  d->frames_ = static_cast<int>(c.frameLength);
  d->bits_ = bits;
  d->pcm_.resize(static_cast<size_t>(d->frames_) * static_cast<size_t>(d->channels_) * 4);
  return d;
}

int AlacPacketDecoder::decode(const uint8_t* packet, size_t len, float* out, int maxFrames) {
  if (!packet || len == 0) return -1;
  packet_.assign(packet, packet + len);
  packet_.resize(len + kPad, 0);
  BitBuffer bits;
  BitBufferInit(&bits, packet_.data(), static_cast<uint32_t>(len));
  uint32_t got = 0;
  if (dec_->Decode(&bits, pcm_.data(), static_cast<uint32_t>(frames_), static_cast<uint32_t>(channels_), &got) != 0)
    return -1;
  // No audio element, or reading past the packet: truncated or corrupt (the decoder would hand out garbage).
  if (!dec_->decodedAudio() || bits.cur > bits.end || (bits.cur == bits.end && bits.bitIndex > 0)) return -1;
  if (got == 0 || got > static_cast<uint32_t>(frames_) || static_cast<int>(got) > maxFrames) return -1;
  const int bytes = bits_ == 16 ? 2 : (bits_ == 32 ? 4 : 3);
  for (uint32_t f = 0; f < got; ++f) {
    const uint8_t* p = pcm_.data() + static_cast<size_t>(f) * static_cast<size_t>(channels_ * bytes);
    if (channels_ == 1) {
      out[2 * f] = out[2 * f + 1] = sampleAt(p, bits_);
    } else if (channels_ == 2) {
      out[2 * f] = sampleAt(p, bits_);
      out[2 * f + 1] = sampleAt(p + bytes, bits_);
    } else {
      float l = 0, r = 0;
      int nl = 0, nr = 0;
      for (int c = 0; c < channels_; ++c) {
        const float s = sampleAt(p + c * bytes, bits_);
        if (c % 2 == 0) { l += s; ++nl; } else { r += s; ++nr; }
      }
      out[2 * f] = l / static_cast<float>(nl);
      out[2 * f + 1] = r / static_cast<float>(nr);
    }
  }
  return static_cast<int>(got);
}

}  // namespace nd
