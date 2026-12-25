// Thin adapters over the vendored C decoders (implemented in third_party_decoders.cpp).
#pragma once
#include <cstdint>
#include <memory>
#include <string>

namespace nd {

class NativeDecoder {
 public:
  virtual ~NativeDecoder() = default;
  virtual int channels() const = 0;
  virtual int sampleRate() const = 0;
  virtual int64_t totalFrames() = 0;  // -1 if unknown
  virtual uint64_t read(float* interleaved, uint64_t frames) = 0;
  virtual bool seek(uint64_t frame) = 0;
};

std::unique_ptr<NativeDecoder> openMp3(const std::string& path);
std::unique_ptr<NativeDecoder> openFlac(const std::string& path);
std::unique_ptr<NativeDecoder> openOgg(const std::string& path);
std::unique_ptr<NativeDecoder> openWav(const std::string& path);

}  // namespace nd
