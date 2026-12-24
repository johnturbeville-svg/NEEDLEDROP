#include "third_party_decoders.h"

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

class Mp3 final : public NativeDecoder {
 public:
  bool open(const std::string& p) { return ok_ = drmp3_init_file(&d_, p.c_str(), nullptr); }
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
  drmp3 d_{};
  bool ok_ = false;
};

class Flac final : public NativeDecoder {
 public:
  bool open(const std::string& p) { return (d_ = drflac_open_file(p.c_str(), nullptr)) != nullptr; }
  ~Flac() override { if (d_) drflac_close(d_); }
  int channels() const override { return d_->channels; }
  int sampleRate() const override { return static_cast<int>(d_->sampleRate); }
  int64_t totalFrames() override { return d_->totalPCMFrameCount ? static_cast<int64_t>(d_->totalPCMFrameCount) : -1; }
  uint64_t read(float* o, uint64_t f) override { return drflac_read_pcm_frames_f32(d_, f, o); }
  bool seek(uint64_t f) override { return drflac_seek_to_pcm_frame(d_, f); }

 private:
  drflac* d_ = nullptr;
};

class Wav final : public NativeDecoder {
 public:
  bool open(const std::string& p) { return ok_ = drwav_init_file(&d_, p.c_str(), nullptr); }
  ~Wav() override { if (ok_) drwav_uninit(&d_); }
  int channels() const override { return d_.channels; }
  int sampleRate() const override { return static_cast<int>(d_.sampleRate); }
  int64_t totalFrames() override { return static_cast<int64_t>(d_.totalPCMFrameCount); }
  uint64_t read(float* o, uint64_t f) override { return drwav_read_pcm_frames_f32(&d_, f, o); }
  bool seek(uint64_t f) override { return drwav_seek_to_pcm_frame(&d_, f); }

 private:
  drwav d_{};
  bool ok_ = false;
};

class Ogg final : public NativeDecoder {
 public:
  bool open(const std::string& p) {
    int err = 0;
    d_ = stb_vorbis_open_filename(p.c_str(), &err, nullptr);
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
  stb_vorbis* d_ = nullptr;
  stb_vorbis_info info_{};
};

template <typename T>
std::unique_ptr<NativeDecoder> openAs(const std::string& p) {
  auto d = std::make_unique<T>();
  if (!d->open(p)) return nullptr;
  return d;
}

}  // namespace

std::unique_ptr<NativeDecoder> openMp3(const std::string& p) { return openAs<Mp3>(p); }
std::unique_ptr<NativeDecoder> openFlac(const std::string& p) { return openAs<Flac>(p); }
std::unique_ptr<NativeDecoder> openOgg(const std::string& p) { return openAs<Ogg>(p); }
std::unique_ptr<NativeDecoder> openWav(const std::string& p) { return openAs<Wav>(p); }

}  // namespace nd
