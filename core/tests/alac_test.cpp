#include <gtest/gtest.h>

#include <cmath>
#include <cstdint>
#include <vector>

#include "ALACAudioTypes.h"
#include "ALACEncoder.h"
#include "nd/alac.h"

namespace {

constexpr int kRate = 44100;
constexpr int kFrames = 4096;

struct Encoded {
  std::vector<uint8_t> cookie;
  std::vector<std::vector<uint8_t>> packets;
  std::vector<int16_t> input;  // interleaved
};

// Encodes `packets` packets of a 440 Hz sine (16-bit, channels 1 or 2) with Apple's reference encoder.
Encoded encodeSine(int channels, int packets) {
  AudioFormatDescription in{};
  in.mSampleRate = kRate;
  in.mFormatID = kALACFormatLinearPCM;
  in.mFormatFlags = kALACFormatFlagIsSignedInteger | kALACFormatFlagIsPacked;
  in.mBytesPerPacket = in.mBytesPerFrame = 2 * channels;
  in.mFramesPerPacket = 1;
  in.mChannelsPerFrame = channels;
  in.mBitsPerChannel = 16;
  AudioFormatDescription out{};
  out.mSampleRate = kRate;
  out.mFormatID = kALACFormatAppleLossless;
  out.mFormatFlags = 1;  // 16-bit source data
  out.mFramesPerPacket = kFrames;
  out.mChannelsPerFrame = channels;

  ALACEncoder enc;
  enc.SetFrameSize(kFrames);
  enc.InitializeEncoder(out);
  Encoded e;
  uint32_t cookieSize = enc.GetMagicCookieSize(channels);
  e.cookie.resize(cookieSize);
  enc.GetMagicCookie(e.cookie.data(), &cookieSize);
  e.cookie.resize(cookieSize);

  for (int p = 0; p < packets; ++p) {
    std::vector<int16_t> pcm(static_cast<size_t>(kFrames * channels));
    for (int i = 0; i < kFrames; ++i) {
      const double t = static_cast<double>(p * kFrames + i) / kRate;
      for (int c = 0; c < channels; ++c)
        pcm[static_cast<size_t>(i * channels + c)] = static_cast<int16_t>(std::lround(12000 * std::sin(2 * M_PI * 440 * t + c)));
    }
    e.input.insert(e.input.end(), pcm.begin(), pcm.end());
    std::vector<uint8_t> buf(pcm.size() * 2 + kALACMaxEscapeHeaderBytes);
    int32_t bytes = static_cast<int32_t>(pcm.size() * 2);
    enc.Encode(in, in, reinterpret_cast<unsigned char*>(pcm.data()), buf.data(), &bytes);
    buf.resize(static_cast<size_t>(bytes));
    e.packets.push_back(buf);
  }
  return e;
}

}  // namespace

TEST(Alac, RoundTripsAStereoSineLosslessly) {
  const Encoded e = encodeSine(2, 3);
  auto d = nd::AlacPacketDecoder::create(e.cookie.data(), e.cookie.size());
  ASSERT_NE(d, nullptr);
  EXPECT_EQ(d->sampleRate(), kRate);
  EXPECT_EQ(d->channels(), 2);
  EXPECT_EQ(d->framesPerPacket(), kFrames);
  std::vector<float> out(kFrames * 2);
  size_t at = 0;
  for (const auto& pkt : e.packets) {
    ASSERT_EQ(d->decode(pkt.data(), pkt.size(), out.data(), kFrames), kFrames);
    for (int i = 0; i < kFrames * 2; ++i, ++at)
      ASSERT_NEAR(out[static_cast<size_t>(i)], e.input[at] / 32768.0f, 1e-6) << "sample " << at;
  }
}

TEST(Alac, MonoIsDuplicated) {
  const Encoded e = encodeSine(1, 1);
  auto d = nd::AlacPacketDecoder::create(e.cookie.data(), e.cookie.size());
  ASSERT_NE(d, nullptr);
  EXPECT_EQ(d->channels(), 1);
  std::vector<float> out(kFrames * 2);
  ASSERT_EQ(d->decode(e.packets[0].data(), e.packets[0].size(), out.data(), kFrames), kFrames);
  for (int i = 0; i < kFrames; ++i) {
    ASSERT_NEAR(out[static_cast<size_t>(2 * i)], e.input[static_cast<size_t>(i)] / 32768.0f, 1e-6);
    ASSERT_EQ(out[static_cast<size_t>(2 * i)], out[static_cast<size_t>(2 * i + 1)]);
  }
}

TEST(Alac, CorruptPacketReturnsMinusOne) {
  const Encoded e = encodeSine(2, 1);
  auto d = nd::AlacPacketDecoder::create(e.cookie.data(), e.cookie.size());
  ASSERT_NE(d, nullptr);
  const uint8_t junk[16] = {0xff, 0x13, 0x77, 0x01, 0xfe, 0xaa, 0x55, 0x00, 0x42, 0x99, 0x10, 0xee, 0x3c, 0xc3, 0x81, 0x7f};
  std::vector<float> out(kFrames * 2);
  EXPECT_EQ(d->decode(junk, sizeof junk, out.data(), kFrames), -1);
}

TEST(Alac, BadCookieReturnsNull) {
  const uint8_t tiny[3] = {1, 2, 3};
  EXPECT_EQ(nd::AlacPacketDecoder::create(tiny, sizeof tiny), nullptr);
}

// ---- Malformed packets (untrusted files): each must be refused without touching memory outside the buffers ----
namespace {

// ALACSpecificConfig: 4096 frames, version 0, `bits`-bit, pb 40, mb 10, kb 14, `channels`, maxRun 255, 44.1 kHz.
std::vector<uint8_t> cookieFor(int bits, int channels) {
  return {0, 0, 0x10, 0, 0, static_cast<uint8_t>(bits), 40, 10, 14, static_cast<uint8_t>(channels), 0, 255,
          0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0xAC, 0x44};
}

struct BitWriter {
  std::vector<uint8_t> bytes;
  size_t bit = 0;
  void put(uint32_t v, int n) {
    for (int i = n - 1; i >= 0; --i, ++bit) {
      if (bit / 8 >= bytes.size()) bytes.push_back(0);
      if ((v >> i) & 1) bytes[bit / 8] |= static_cast<uint8_t>(0x80 >> (bit % 8));
    }
  }
  // A single-channel element header: tag, instance 0, 12 unused zero bits, partial-frame and escape flags.
  void sce(bool partial, uint32_t samples) {
    put(0, 3);
    put(0, 4);
    put(0, 12);
    put((partial ? 8u : 0u) | 1u, 4);  // escape: uncompressed samples follow
    if (partial) put(samples, 32);
  }
};

int decodeWith(const std::vector<uint8_t>& cookie, const std::vector<uint8_t>& pkt) {
  auto d = nd::AlacPacketDecoder::create(cookie.data(), cookie.size());
  if (!d) return -2;
  std::vector<float> out(kFrames * 2);
  return d->decode(pkt.data(), pkt.size(), out.data(), kFrames);
}

}  // namespace

TEST(Alac, PartialFrameLongerThanTheFrameIsRefused) {
  BitWriter w;
  w.sce(true, 8192);  // twice the cookie's 4096 frames
  w.bytes.resize(20000, 0);
  EXPECT_EQ(-1, decodeWith(cookieFor(16, 1), w.bytes));
}

TEST(Alac, EscapeSamplesPastThePacketAreRefused) {
  BitWriter w;
  w.sce(false, 0);  // 4096 uncompressed 16-bit samples announced, 16 bytes given
  w.bytes.resize(16, 0);
  EXPECT_EQ(-1, decodeWith(cookieFor(16, 1), w.bytes));
}

TEST(Alac, ElementsBeyondTheChannelsAreIgnored) {
  BitWriter w;
  for (int e = 0; e < 2; ++e) {  // two mono elements in a mono stream: the second must not be written anywhere
    w.sce(false, 0);
    for (int i = 0; i < kFrames; ++i) { w.put(0, 16); w.put(0, 16); }
  }
  w.put(7, 3);  // end
  EXPECT_EQ(kFrames, decodeWith(cookieFor(32, 1), w.bytes));  // the sanitizer build checks nothing was overrun
}
