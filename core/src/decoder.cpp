#include "nd/decoder.h"

#include <algorithm>
#include <cctype>
#include <fcntl.h>
#include <unistd.h>
#include <string>
#include <vector>

#include "third_party_decoders.h"

namespace nd {
namespace {

enum class Format { Mp3, Flac, Ogg, Wav, Platform, Unknown };

Format formatFor(std::string_view ext) {
  std::string e(ext);
  if (!e.empty() && e[0] == '.') e.erase(0, 1);
  std::transform(e.begin(), e.end(), e.begin(), [](unsigned char c) { return std::tolower(c); });
  if (e == "mp3") return Format::Mp3;
  if (e == "flac") return Format::Flac;
  if (e == "ogg" || e == "oga") return Format::Ogg;
  if (e == "wav" || e == "wave") return Format::Wav;
  if (e == "m4a" || e == "aac" || e == "opus") return Format::Platform;
  return Format::Unknown;
}

// Wraps a native-channel backend and converts its output to stereo.
class StereoDecoder final : public Decoder {
 public:
  explicit StereoDecoder(std::unique_ptr<NativeDecoder> n) : n_(std::move(n)) {}

  int sampleRate() const override { return n_->sampleRate(); }

  int64_t totalFrames() const override {
    if (total_ == -2) total_ = n_->totalFrames();
    return total_;
  }

  int64_t read(float* out, int64_t frames) override {
    const int ch = n_->channels();
    int64_t got;
    if (ch == 2) {
      got = static_cast<int64_t>(n_->read(out, static_cast<uint64_t>(frames)));
    } else {
      tmp_.resize(static_cast<size_t>(frames) * static_cast<size_t>(ch));
      got = static_cast<int64_t>(n_->read(tmp_.data(), static_cast<uint64_t>(frames)));
      for (int64_t i = 0; i < got; ++i) {
        const float* f = tmp_.data() + i * ch;
        if (ch == 1) {
          out[2 * i] = out[2 * i + 1] = f[0];
        } else {  // >2: average even channels into L, odd into R
          float l = 0, r = 0;
          int nl = 0, nr = 0;
          for (int c = 0; c < ch; ++c) {
            if (c % 2 == 0) { l += f[c]; ++nl; } else { r += f[c]; ++nr; }
          }
          out[2 * i] = l / static_cast<float>(nl);
          out[2 * i + 1] = r / static_cast<float>(nr);
        }
      }
    }
    if (got == 0 && frames > 0) {
      // A short read well before the known end means the file became unreadable
      // (e.g. USB drive removed).
      const int64_t total = totalFrames();
      if (total > 0 && pos_ < total - 4096) return -1;
    }
    pos_ += got;
    return got;
  }

  bool seekToFrame(int64_t frame) override {
    if (frame < 0) return false;
    if (!n_->seek(static_cast<uint64_t>(frame))) return false;
    pos_ = frame;
    return true;
  }

 private:
  std::unique_ptr<NativeDecoder> n_;
  std::vector<float> tmp_;
  mutable int64_t total_ = -2;
  int64_t pos_ = 0;
};

std::unique_ptr<Decoder> open(int fd, Format f) {
  std::unique_ptr<NativeDecoder> n;
  switch (f) {
    case Format::Mp3: n = openMp3(fd); break;
    case Format::Flac: n = openFlac(fd); break;
    case Format::Ogg: n = openOgg(fd); break;
    case Format::Wav: n = openWav(fd); break;
    case Format::Platform:
    case Format::Unknown: return nullptr;
  }
  if (!n || n->channels() < 1 || n->sampleRate() <= 0) return nullptr;
  return std::make_unique<StereoDecoder>(std::move(n));
}

}  // namespace

std::unique_ptr<Decoder> openDecoderFd(int fd, std::string_view extension) {
  if (fd < 0) return nullptr;
  return open(fd, formatFor(extension));  // never by path: Android may refuse the app a path re-open
}

std::unique_ptr<Decoder> openDecoderFd(int fd, std::string_view extension, const PlatformOpener& platform) {
  if (fd < 0) return nullptr;
  const Format f = formatFor(extension);
  if (f == Format::Platform) return platform ? platform(fd) : nullptr;
  auto d = openDecoderFd(fd, extension);
  if (!d && f == Format::Ogg && platform) return platform(fd);  // Opus saved as .ogg
  return d;
}

std::unique_ptr<Decoder> openDecoderFile(const std::string& path) {
  const auto dot = path.find_last_of('.');
  if (dot == std::string::npos) return nullptr;
  const int fd = ::open(path.c_str(), O_RDONLY | O_CLOEXEC);
  if (fd < 0) return nullptr;
  auto d = open(fd, formatFor(std::string_view(path).substr(dot + 1)));
  ::close(fd);  // the decoder keeps its own dup
  return d;
}

}  // namespace nd
