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

// Each reads through its own dup of fd and never re-opens the file; the caller keeps (and closes) fd.
std::unique_ptr<NativeDecoder> openMp3(int fd);
std::unique_ptr<NativeDecoder> openFlac(int fd);
std::unique_ptr<NativeDecoder> openOgg(int fd);
std::unique_ptr<NativeDecoder> openWav(int fd);

}  // namespace nd
