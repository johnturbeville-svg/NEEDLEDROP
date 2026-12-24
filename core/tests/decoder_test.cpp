#include <gtest/gtest.h>

#include <cstdio>
#include <fcntl.h>
#include <fstream>
#include <grp.h>
#include <sys/stat.h>
#include <sys/wait.h>
#include <string>
#include <unistd.h>
#include <vector>

#include "nd/decoder.h"
#include "signals.h"


namespace {

std::string fixture(const char* name) { return std::string(ND_FIXTURES_DIR) + "/" + name; }

std::vector<float> readAll(nd::Decoder& d) {
  std::vector<float> all;
  std::vector<float> buf(4096 * 2);
  for (;;) {
    const int64_t n = d.read(buf.data(), 4096);
    if (n <= 0) break;
    all.insert(all.end(), buf.begin(), buf.begin() + n * 2);
  }
  return all;
}

void expectSine(const char* name) {
  auto d = nd::openDecoderFile(fixture(name));
  ASSERT_NE(d, nullptr) << name;
  EXPECT_EQ(d->sampleRate(), 44100);
  EXPECT_NEAR(static_cast<double>(d->totalFrames()), 88200.0, 1152.0 * 2);
  const auto all = readAll(*d);
  EXPECT_NEAR(static_cast<double>(all.size() / 2), 88200.0, 1152.0 * 2);
  EXPECT_NEAR(ndtest::linToDb(ndtest::peak(all.data(), all.size())), -6.0, 0.5) << name;
}

std::string tempPath(const char* ext) {
  return std::string(::testing::TempDir()) + "nd_dec_" + std::to_string(::getpid()) + ext;
}

}  // namespace

TEST(DecoderTest, WavDecodesSine) { expectSine("sine440.wav"); }
TEST(DecoderTest, FlacDecodesSine) { expectSine("sine440.flac"); }
TEST(DecoderTest, Mp3DecodesSine) { expectSine("sine440.mp3"); }
TEST(DecoderTest, OggDecodesSine) { expectSine("sine440.ogg"); }

TEST(DecoderTest, FdVariantDecodes) {
  const int fd = ::open(fixture("sine440.flac").c_str(), O_RDONLY);
  ASSERT_GE(fd, 0);
  auto d = nd::openDecoderFd(fd, "flac");
  ::close(fd);  // decoder dup()s the fd
  ASSERT_NE(d, nullptr);
  EXPECT_GT(readAll(*d).size(), 80000u * 2);
}

// Android hands the app an fd for a file the app may not open by path (a folder-picker document): every
// decoder must read through that fd, never re-open the file. Here the file is locked after opening and, as
// root ignores permissions, the decode runs in a child that has dropped to an unprivileged user.
bool decodesThroughFdOnly(const char* name, const char* ext) {
  const std::string path = tempPath(ext);
  {
    std::ifstream in(fixture(name), std::ios::binary);
    std::ofstream out(path, std::ios::binary);
    out << in.rdbuf();
  }
  const int fd = ::open(path.c_str(), O_RDONLY);
  if (fd < 0) return false;
  ::chmod(path.c_str(), 0);
  const pid_t pid = ::fork();
  if (pid == 0) {
    if (::geteuid() == 0 && (::setgroups(0, nullptr) != 0 || ::setresgid(65534, 65534, 65534) != 0 ||
                             ::setresuid(65534, 65534, 65534) != 0)) ::_exit(2);
    auto d = nd::openDecoderFd(fd, ext + 1);
    ::_exit(d && readAll(*d).size() > 80000u * 2 ? 0 : 1);
  }
  int status = -1;
  ::waitpid(pid, &status, 0);
  ::close(fd);
  ::chmod(path.c_str(), 0600);
  std::remove(path.c_str());
  return WIFEXITED(status) && WEXITSTATUS(status) == 0;
}

TEST(DecoderTest, DecodesAnFdItMayNotReopen) {
  EXPECT_TRUE(decodesThroughFdOnly("sine440.mp3", ".mp3"));
  EXPECT_TRUE(decodesThroughFdOnly("sine440.flac", ".flac"));
  EXPECT_TRUE(decodesThroughFdOnly("sine440.ogg", ".ogg"));
  EXPECT_TRUE(decodesThroughFdOnly("sine440.wav", ".wav"));
}

TEST(DecoderTest, MonoIsDuplicatedToStereo) {
  const std::string path = tempPath(".wav");
  {
    // 0.1 s mono 16-bit WAV with a ramp
    const int n = 4410;
    std::vector<int16_t> pcm(n);
    for (int i = 0; i < n; ++i) pcm[i] = static_cast<int16_t>(i * 5);
    FILE* f = std::fopen(path.c_str(), "wb");
    ASSERT_NE(f, nullptr);
    auto le32 = [&](uint32_t v) { std::fwrite(&v, 4, 1, f); };
    auto le16 = [&](uint16_t v) { std::fwrite(&v, 2, 1, f); };
    std::fwrite("RIFF", 1, 4, f); le32(36 + n * 2); std::fwrite("WAVEfmt ", 1, 8, f);
    le32(16); le16(1); le16(1); le32(44100); le32(44100 * 2); le16(2); le16(16);
    std::fwrite("data", 1, 4, f); le32(n * 2); std::fwrite(pcm.data(), 2, n, f);
    std::fclose(f);
  }
  auto d = nd::openDecoderFile(path);
  ASSERT_NE(d, nullptr);
  const auto all = readAll(*d);
  ASSERT_EQ(all.size(), 4410u * 2);
  for (size_t i = 0; i < 4410; ++i) ASSERT_FLOAT_EQ(all[2 * i], all[2 * i + 1]);
  EXPECT_GT(all[2 * 100], 0.0f);
  std::remove(path.c_str());
}

TEST(DecoderTest, ZeroByteFileReturnsNull) {
  const std::string path = tempPath(".mp3");
  FILE* f = std::fopen(path.c_str(), "wb");
  std::fclose(f);
  EXPECT_EQ(nd::openDecoderFile(path), nullptr);
  std::remove(path.c_str());
}

TEST(DecoderTest, GarbageBytesReturnNull) {
  for (const char* ext : {".mp3", ".flac", ".ogg", ".wav"}) {
    const std::string path = tempPath(ext);
    FILE* f = std::fopen(path.c_str(), "wb");
    for (int i = 0; i < 5000; ++i) std::fputc((i * 7919) & 0xff, f);
    std::fclose(f);
    auto d = nd::openDecoderFile(path);
    // mp3 decoders resync on garbage; accept null or a decoder that yields no audio
    if (d) EXPECT_LT(readAll(*d).size(), 2000u) << ext;
    std::remove(path.c_str());
  }
}

TEST(DecoderTest, UnknownExtensionReturnsNull) {
  EXPECT_EQ(nd::openDecoderFile(fixture("sine440.wav") + ".txt"), nullptr);
  const int fd = ::open(fixture("sine440.wav").c_str(), O_RDONLY);
  EXPECT_EQ(nd::openDecoderFd(fd, "aac"), nullptr);
  ::close(fd);
}

TEST(DecoderTest, SeekToFrame) {
  auto d = nd::openDecoderFile(fixture("sine440.wav"));
  ASSERT_NE(d, nullptr);
  ASSERT_TRUE(d->seekToFrame(44100));
  const auto rest = readAll(*d);
  EXPECT_EQ(rest.size(), 44100u * 2);
}

// A beatmix starts the incoming song exactly at a bar line, so a seek must land on the exact sample.
TEST(DecoderTest, SeekLandsOnExactFrame) {
  for (const char* name : {"sine440.wav", "sine440.flac", "sine440.mp3", "sine440.ogg"}) {
    auto ref = nd::openDecoderFile(fixture(name));
    ASSERT_NE(ref, nullptr) << name;
    const auto all = readAll(*ref);
    constexpr int64_t kAt = 30001;  // not on any codec frame boundary
    auto d = nd::openDecoderFile(fixture(name));
    ASSERT_TRUE(d->seekToFrame(kAt)) << name;
    std::vector<float> got(256 * 2);
    ASSERT_EQ(d->read(got.data(), 256), 256) << name;
    for (int i = 0; i < 256 * 2; ++i) ASSERT_NEAR(got[i], all[kAt * 2 + i], 1e-3) << name << " sample " << i;
  }
}

// ---- Platform (MediaCodec) routing ----
namespace {
class FakeDecoder final : public nd::Decoder {
 public:
  int sampleRate() const override { return 48000; }
  int64_t totalFrames() const override { return 10; }
  int64_t read(float*, int64_t) override { return 0; }
  bool seekToFrame(int64_t) override { return true; }
};

struct FakePlatform {
  int calls = 0;
  nd::Decoder* last = nullptr;
  nd::PlatformOpener opener() {
    return [this](int fd) -> std::unique_ptr<nd::Decoder> {
      ++calls;
      EXPECT_GE(fd, 0);
      auto d = std::make_unique<FakeDecoder>();
      last = d.get();
      return d;
    };
  }
};

int openFixture(const char* name) { return ::open(fixture(name).c_str(), O_RDONLY); }
}  // namespace

TEST(PlatformDecoder, PlatformOpenerHandlesM4aAacOpusAnyCase) {
  for (const char* ext : {"m4a", ".M4A", "aac", "Opus"}) {
    FakePlatform p;
    const int fd = openFixture("sine440.wav");
    auto d = nd::openDecoderFd(fd, ext, p.opener());
    ::close(fd);
    EXPECT_EQ(p.calls, 1) << ext;
    EXPECT_EQ(d.get(), p.last) << ext;
  }
}

TEST(PlatformDecoder, OggTheBuiltInCannotOpenFallsBackToPlatform) {
  FakePlatform p;
  const int fd = openFixture("sine440.wav");
  auto d = nd::openDecoderFd(fd, "ogg", p.opener());
  ::close(fd);
  EXPECT_EQ(p.calls, 1);
  ASSERT_NE(d, nullptr);
  EXPECT_EQ(d.get(), p.last);
}

TEST(PlatformDecoder, VorbisOggStaysBuiltIn) {
  FakePlatform p;
  const int fd = openFixture("sine440.ogg");
  auto d = nd::openDecoderFd(fd, "ogg", p.opener());
  ::close(fd);
  EXPECT_EQ(p.calls, 0);
  ASSERT_NE(d, nullptr);
  EXPECT_EQ(d->sampleRate(), 44100);
  const auto all = readAll(*d);
  EXPECT_NEAR(static_cast<double>(all.size() / 2), 88200.0, 1152.0 * 2);
}

TEST(PlatformDecoder, Mp3StaysBuiltIn) {
  FakePlatform p;
  const int fd = openFixture("sine440.mp3");
  auto d = nd::openDecoderFd(fd, "mp3", p.opener());
  ::close(fd);
  EXPECT_EQ(p.calls, 0);
  EXPECT_NE(d, nullptr);
}

TEST(PlatformDecoder, NullPlatformMeansNoDecoderForM4a) {
  const int fd = openFixture("sine440.wav");
  auto d = nd::openDecoderFd(fd, "m4a", nd::PlatformOpener{});
  ::close(fd);
  EXPECT_EQ(d, nullptr);
}
