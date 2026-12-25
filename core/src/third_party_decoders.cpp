#include "third_party_decoders.h"

#include <cerrno>
#include <cstdio>
#include <fcntl.h>
#include <sys/stat.h>
#include <unistd.h>

#if defined(__GNUC__)
#pragma GCC diagnostic push
#pragma GCC diagnostic ignored "-Wall"
#pragma GCC diagnostic ignored "-Wextra"
#pragma GCC diagnostic ignored "-Wunused-parameter"
#pragma GCC diagnostic ignored "-Wunused-function"
#pragma GCC diagnostic ignored "-Wsign-compare"
#pragma GCC diagnostic ignored "-Wimplicit-fallthrough"
#pragma GCC diagnostic ignored "-Wmissing-field-initializers"
#pragma GCC diagnostic ignored "-Wshadow"
#endif
#include "../third_party/dr_libs/dr_mp3.h"
#include "../third_party/dr_libs/dr_flac.h"
#include "../third_party/dr_libs/dr_wav.h"
#define STB_VORBIS_HEADER_ONLY
#include "../third_party/stb/stb_vorbis.c"
#if defined(__GNUC__)
#pragma GCC diagnostic pop
#endif

namespace nd {
namespace {

// Reads through its own dup of the caller's fd at its own position (pread), so the caller may close its fd and
// two decoders on one fd never disturb each other. Never re-opens the file by path: Android lets the app read a
// folder-picker document only through the fd it was handed (a path re-open is refused).
class FdSource {
 public:
  explicit FdSource(int fd) : fd_(fd >= 0 ? ::fcntl(fd, F_DUPFD_CLOEXEC, 0) : -1) {
    struct stat st {};
    if (fd_ >= 0 && ::fstat(fd_, &st) == 0) size_ = st.st_size;
  }
  ~FdSource() { if (fd_ >= 0) ::close(fd_); }
  FdSource(const FdSource&) = delete;
  FdSource& operator=(const FdSource&) = delete;
  bool ok() const { return fd_ >= 0; }
  size_t read(void* out, size_t n) {
    size_t done = 0;
    while (done < n) {
      const ssize_t r = ::pread(fd_, static_cast<char*>(out) + done, n - done, pos_);
      if (r < 0 && errno == EINTR) continue;
      if (r <= 0) break;  // end, or the file became unreadable (USB drive removed)
      done += static_cast<size_t>(r);
      pos_ += r;
    }
    return done;
  }
  // origin: 0 start, 1 current, 2 end (the dr_libs enums all use this order)
  bool seek(int64_t offset, int origin) {
    const int64_t p = origin == 0 ? offset : origin == 1 ? pos_ + offset : size_ + offset;
    if (p < 0) return false;
    pos_ = p;
    return true;
  }
  int64_t tell() const { return pos_; }

 private:
  int fd_;
  int64_t pos_ = 0;
  int64_t size_ = 0;
};

static_assert(DRMP3_SEEK_SET == 0 && DRMP3_SEEK_CUR == 1 && DRMP3_SEEK_END == 2, "dr_mp3 seek order");
static_assert(DRFLAC_SEEK_SET == 0 && DRFLAC_SEEK_CUR == 1 && DRFLAC_SEEK_END == 2, "dr_flac seek order");
static_assert(DRWAV_SEEK_SET == 0 && DRWAV_SEEK_CUR == 1 && DRWAV_SEEK_END == 2, "dr_wav seek order");

size_t onRead(void* u, void* out, size_t n) { return static_cast<FdSource*>(u)->read(out, n); }
template <typename Origin>
uint32_t onSeek(void* u, int offset, Origin origin) {
  return static_cast<FdSource*>(u)->seek(offset, static_cast<int>(origin)) ? 1 : 0;
}
template <typename Int64>
uint32_t onTell(void* u, Int64* cursor) {
  *cursor = static_cast<Int64>(static_cast<FdSource*>(u)->tell());
  return 1;
}

class Mp3 final : public NativeDecoder {
 public:
  explicit Mp3(int fd) : src_(fd) {}
  bool open() {
    return ok_ = src_.ok() && drmp3_init(&d_, onRead, onSeek<drmp3_seek_origin>, onTell<drmp3_int64>, nullptr, &src_, nullptr);
  }
  ~Mp3() override { if (ok_) drmp3_uninit(&d_); }
  int channels() const override { return static_cast<int>(d_.channels); }
  int sampleRate() const override { return static_cast<int>(d_.sampleRate); }
  int64_t totalFrames() override {
    const uint64_t pos = d_.currentPCMFrame;
    const auto n = static_cast<int64_t>(drmp3_get_pcm_frame_count(&d_));
    drmp3_seek_to_pcm_frame(&d_, pos);
    return n;
  }
  uint64_t read(float* o, uint64_t f) override { return drmp3_read_pcm_frames_f32(&d_, f, o); }
  bool seek(uint64_t f) override { return drmp3_seek_to_pcm_frame(&d_, f); }

 private:
  FdSource src_;
  drmp3 d_{};
  bool ok_ = false;
};

class Flac final : public NativeDecoder {
 public:
  explicit Flac(int fd) : src_(fd) {}
  bool open() {
    return src_.ok() && (d_ = drflac_open(onRead, onSeek<drflac_seek_origin>, onTell<drflac_int64>, &src_, nullptr)) != nullptr;
  }
  ~Flac() override { if (d_) drflac_close(d_); }
  int channels() const override { return d_->channels; }
  int sampleRate() const override { return static_cast<int>(d_->sampleRate); }
  int64_t totalFrames() override { return d_->totalPCMFrameCount ? static_cast<int64_t>(d_->totalPCMFrameCount) : -1; }
  uint64_t read(float* o, uint64_t f) override { return drflac_read_pcm_frames_f32(d_, f, o); }
  bool seek(uint64_t f) override { return drflac_seek_to_pcm_frame(d_, f); }

 private:
  FdSource src_;
  drflac* d_ = nullptr;
};

class Wav final : public NativeDecoder {
 public:
  explicit Wav(int fd) : src_(fd) {}
  bool open() { return ok_ = src_.ok() && drwav_init(&d_, onRead, onSeek<drwav_seek_origin>, onTell<drwav_int64>, &src_, nullptr); }
  ~Wav() override { if (ok_) drwav_uninit(&d_); }
  int channels() const override { return d_.channels; }
  int sampleRate() const override { return static_cast<int>(d_.sampleRate); }
  int64_t totalFrames() override { return static_cast<int64_t>(d_.totalPCMFrameCount); }
  uint64_t read(float* o, uint64_t f) override { return drwav_read_pcm_frames_f32(&d_, f, o); }
  bool seek(uint64_t f) override { return drwav_seek_to_pcm_frame(&d_, f); }

 private:
  FdSource src_;
  drwav d_{};
  bool ok_ = false;
};

class Ogg final : public NativeDecoder {
 public:
  explicit Ogg(int fd) : fd_(fd) {}
  // shortcut: stb_vorbis reads only through a FILE*, whose dup shares the caller's file position; fine while each
  // fd feeds one decoder at a time (the app closes its fd right after opening). Move to pread if that changes.
  bool open() {
    const int dupFd = fd_ >= 0 ? ::fcntl(fd_, F_DUPFD_CLOEXEC, 0) : -1;
    FILE* f = dupFd >= 0 ? ::fdopen(dupFd, "rb") : nullptr;
    if (!f) {
      if (dupFd >= 0) ::close(dupFd);
      return false;
    }
    std::fseek(f, 0, SEEK_SET);
    int err = 0;
    d_ = stb_vorbis_open_file(f, 1, &err, nullptr);  // owns f from here: closes it on failure too
    if (!d_) return false;
    info_ = stb_vorbis_get_info(d_);
    return true;
  }
  ~Ogg() override { if (d_) stb_vorbis_close(d_); }
  int channels() const override { return info_.channels; }
  int sampleRate() const override { return static_cast<int>(info_.sample_rate); }
  int64_t totalFrames() override {
    const unsigned n = stb_vorbis_stream_length_in_samples(d_);
    return n ? static_cast<int64_t>(n) : -1;
  }
  uint64_t read(float* o, uint64_t f) override {
    const int ch = info_.channels;
    uint64_t done = 0;
    while (done < f) {
      const int want = static_cast<int>(std::min<uint64_t>(f - done, 4096));
      const int got = stb_vorbis_get_samples_float_interleaved(d_, ch, o + done * ch, want * ch);
      if (got <= 0) break;
      done += static_cast<uint64_t>(got);
    }
    return done;
  }
  // stb_vorbis_seek_frame would only reach the start of the Vorbis frame holding f
  bool seek(uint64_t f) override { return stb_vorbis_seek(d_, static_cast<unsigned>(f)) != 0; }

 private:
  int fd_;
  stb_vorbis* d_ = nullptr;
  stb_vorbis_info info_{};
};

template <typename T>
std::unique_ptr<NativeDecoder> openAs(int fd) {
  auto d = std::make_unique<T>(fd);
  if (!d->open()) return nullptr;
  return d;
}

}  // namespace

std::unique_ptr<NativeDecoder> openMp3(int fd) { return openAs<Mp3>(fd); }
std::unique_ptr<NativeDecoder> openFlac(int fd) { return openAs<Flac>(fd); }
std::unique_ptr<NativeDecoder> openOgg(int fd) { return openAs<Ogg>(fd); }
std::unique_ptr<NativeDecoder> openWav(int fd) { return openAs<Wav>(fd); }

}  // namespace nd
