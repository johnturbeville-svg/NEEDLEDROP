#pragma once
#include <cstdint>
#include <memory>
#include <string>
#include <string_view>

namespace nd {

// Streaming audio decoder. Always outputs interleaved float stereo.
class Decoder {
 public:
  virtual ~Decoder() = default;
  virtual int sampleRate() const = 0;
  virtual int64_t totalFrames() const = 0;               // -1 if unknown
  virtual int64_t read(float* out, int64_t frames) = 0;  // frames read; 0 = end; -1 = I/O error
  virtual bool seekToFrame(int64_t frame) = 0;
};

// Opens by file descriptor (the fd is not taken over; caller may close it after).
// extension: "mp3", "flac", "ogg" or "wav" (case-insensitive, optional leading dot).
std::unique_ptr<Decoder> openDecoderFd(int fd, std::string_view extension);
std::unique_ptr<Decoder> openDecoderFile(const std::string& path);  // extension taken from path

}  // namespace nd
