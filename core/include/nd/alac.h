#pragma once
#include <cstddef>
#include <cstdint>
#include <memory>
#include <vector>

namespace nd {

class AlacProbe;  // ALACDecoder that also reports which audio elements a packet held

// Apple Lossless packets -> float stereo, for phones whose MediaCodec has no ALAC decoder.
class AlacPacketDecoder {
 public:
  // cookie = the ALAC magic cookie (ALACSpecificConfig, with or without 'frma' / 'alac' atom headers).
  // Null if it is not a valid ALAC configuration.
  static std::unique_ptr<AlacPacketDecoder> create(const uint8_t* cookie, size_t len);
  ~AlacPacketDecoder();
  int sampleRate() const { return rate_; }
  int channels() const { return channels_; }
  int framesPerPacket() const { return frames_; }
  // One packet -> interleaved float stereo (mono duplicated; more than two channels: even -> L, odd -> R).
  // Returns frames written, or -1 for a corrupt packet or one longer than maxFrames.
  int decode(const uint8_t* packet, size_t len, float* outStereo, int maxFrames);

 private:
  AlacPacketDecoder() = default;
  std::unique_ptr<AlacProbe> dec_;
  int rate_ = 0, channels_ = 0, frames_ = 0, bits_ = 0;
  std::vector<uint8_t> pcm_;     // decoder output, packed at bits_ per sample
  std::vector<uint8_t> packet_;  // packet copy with zero padding (the bit reader may look a few bytes ahead)
};

}  // namespace nd
