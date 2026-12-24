#include "nd/analysis.h"

#include <algorithm>
#include <cmath>
#include <memory>
#include <vector>

#include "ebur128.h"

namespace nd {
namespace {

constexpr double kWindowSec = 0.1;
constexpr double kSilenceDb = -60.0;
constexpr double kLookbackSec = 45.0;
constexpr double kMinTrackSec = 10.0;

struct Ebur128Deleter {
  void operator()(ebur128_state* s) const { ebur128_destroy(&s); }
};

double toDb(double lin) { return 20.0 * std::log10(std::max(lin, 1e-12)); }

}  // namespace

EdgeAnalysis analyzeEdgesFromEnvelope(const std::vector<double>& env, double win, double durationSec) {
  EdgeAnalysis e;
  e.durationSec = durationSec;
  const int n = static_cast<int>(env.size());
  int first = -1, last = -1;
  for (int i = 0; i < n; ++i) {
    if (env[i] > kSilenceDb) {
      if (first < 0) first = i;
      last = i;
    }
  }
  if (first < 0) {  // all silence
    e.leadingSilenceSec = e.endOfAudioSec = e.fadeStartSec = durationSec;
    e.outro = Outro::Cold;
    return e;
  }
  const int endIdx = last + 1;  // exclusive
  e.leadingSilenceSec = first * win;
  e.endOfAudioSec = std::min(endIdx * win, durationSec);
  e.fadeStartSec = e.endOfAudioSec;
  e.outro = Outro::Cold;
  if (durationSec < kMinTrackSec) return e;

  std::vector<double> body(env.begin() + first, env.begin() + endIdx);
  std::nth_element(body.begin(), body.begin() + body.size() / 2, body.end());
  const double ref = body[body.size() / 2];

  // 1 s centered moving average of the dB envelope, within [first, endIdx).
  const int half = static_cast<int>(std::lround(0.5 / win));
  std::vector<double> s(n, kSilenceDb);
  for (int i = first; i < endIdx; ++i) {
    const int a = std::max(first, i - half), b = std::min(endIdx, i + half);
    double sum = 0;
    for (int j = a; j < b; ++j) sum += env[j];
    s[i] = sum / std::max(1, b - a);
  }

  const int tail = std::max(1, static_cast<int>(std::lround(1.5 / win)));
  double tailMean = 0;
  int tailN = 0;
  for (int i = std::max(first, endIdx - tail); i < endIdx; ++i, ++tailN) tailMean += s[i];
  tailMean /= std::max(1, tailN);
  if (tailMean >= ref - 6.0) return e;  // cold ending

  // Earliest index from which S stays below ref-3 dB and keeps falling (1 dB tolerance).
  const int lookStart = std::max(first, endIdx - static_cast<int>(std::lround(kLookbackSec / win)));
  int start = endIdx;
  double runningMin = s[endIdx - 1];
  for (int i = endIdx - 1; i >= lookStart; --i) {
    if (s[i] >= ref - 3.0) break;
    if (s[i] + 1.0 < runningMin) break;  // level rises again after i: not part of a fade
    runningMin = std::min(runningMin, s[i]);
    start = i;
  }
  if (start >= endIdx) return e;  // no fade region found: treat as cold
  e.outro = Outro::Fade;
  e.fadeStartSec = start * win;
  return e;
}

std::optional<TrackAnalysis> analyzeFast(Decoder& d) {
  const int rate = d.sampleRate();
  if (rate <= 0) return std::nullopt;
  std::unique_ptr<ebur128_state, Ebur128Deleter> st(
      ebur128_init(2, static_cast<unsigned long>(rate), EBUR128_MODE_I | EBUR128_MODE_TRUE_PEAK));
  if (!st) return std::nullopt;

  const int64_t winFrames = std::max<int64_t>(1, static_cast<int64_t>(rate * kWindowSec));
  std::vector<float> buf(static_cast<size_t>(winFrames) * 2);
  std::vector<double> env;
  int64_t total = 0;
  for (;;) {
    int64_t got = 0;
    while (got < winFrames) {
      const int64_t n = d.read(buf.data() + got * 2, winFrames - got);
      if (n < 0) return std::nullopt;
      if (n == 0) break;
      got += n;
    }
    if (got == 0) break;
    ebur128_add_frames_float(st.get(), buf.data(), static_cast<size_t>(got));
    double sumSq = 0;
    for (int64_t i = 0; i < got; ++i) {
      const double m = 0.5 * (static_cast<double>(buf[2 * i]) + buf[2 * i + 1]);
      sumSq += m * m;
    }
    env.push_back(toDb(std::sqrt(sumSq / static_cast<double>(got))));
    total += got;
    if (got < winFrames) break;
  }
  if (total == 0) return std::nullopt;

  TrackAnalysis r;
  double lufs = -HUGE_VAL;
  if (ebur128_loudness_global(st.get(), &lufs) == EBUR128_SUCCESS && std::isfinite(lufs))
    r.loudness.integratedLufs = std::max(lufs, -70.0);
  double peak = 0;
  for (unsigned c = 0; c < 2; ++c) {
    double p = 0;
    if (ebur128_true_peak(st.get(), c, &p) == EBUR128_SUCCESS) peak = std::max(peak, p);
  }
  r.loudness.truePeakDbtp = peak > 0 ? std::max(toDb(peak), -120.0) : -120.0;
  r.edges = analyzeEdgesFromEnvelope(env, kWindowSec, static_cast<double>(total) / rate);
  return r;
}

std::optional<FullAnalysis> analyzeFull(Decoder& d) {
  const int rate = d.sampleRate();
  if (rate <= 0) return std::nullopt;
  // Samples are kept only up to the analysis limit; the waveform is built from small block peaks, so a
  // three-hour DJ set costs about a megabyte instead of gigabytes.
  constexpr int64_t kPeakBlock = 256;
  const auto maxKeep = static_cast<int64_t>(kMaxFullAnalysisSec * rate);
  const int64_t known = d.totalFrames();
  bool keep = !(known > maxKeep);
  std::vector<float> mono;
  if (keep && known > 0) mono.reserve(static_cast<size_t>(known));
  std::vector<float> peaks;
  float blockPeak = 0;
  int64_t total = 0;
  std::vector<float> buf(8192 * 2);
  for (;;) {
    const int64_t n = d.read(buf.data(), 8192);
    if (n < 0) return std::nullopt;
    if (n == 0) break;
    for (int64_t i = 0; i < n; ++i, ++total) {
      const float m = 0.5f * (buf[2 * i] + buf[2 * i + 1]);
      blockPeak = std::max(blockPeak, std::min(1.0f, std::fabs(m)));
      if (total % kPeakBlock == kPeakBlock - 1) { peaks.push_back(blockPeak); blockPeak = 0; }
      if (keep) {
        if (total >= maxKeep) { keep = false; std::vector<float>().swap(mono); }
        else mono.push_back(m);
      }
    }
  }
  if (total == 0) return std::nullopt;
  if (total % kPeakBlock != 0) peaks.push_back(blockPeak);

  FullAnalysis r;
  r.waveform.assign(kWaveformPoints, 0.0f);
  for (size_t i = 0; i < peaks.size(); ++i) {
    float& w = r.waveform[i * kWaveformPoints / peaks.size()];
    w = std::max(w, peaks[i]);
  }
  if (!keep) return r;  // longer than kMaxFullAnalysisSec: waveform only
  r.grid = analyzeBeats(mono.data(), mono.size(), rate);
  r.key = analyzeKey(mono.data(), mono.size(), rate);
  r.chords = analyzeChords(mono.data(), mono.size(), rate, r.grid);
  return r;
}

std::vector<float> zoomWaveform(Decoder& d, int pointsPerSec) {
  std::vector<float> w;
  const int rate = d.sampleRate();
  if (rate <= 0 || pointsPerSec <= 0) return w;
  const int64_t window = std::max<int64_t>(1, rate / pointsPerSec);
  const auto maxFrames = static_cast<int64_t>(kMaxFullAnalysisSec * rate);
  std::vector<float> buf(8192 * 2);
  float peak = 0;
  int64_t total = 0;
  while (total < maxFrames) {
    const int64_t n = d.read(buf.data(), std::min<int64_t>(8192, maxFrames - total));
    if (n <= 0) break;
    for (int64_t i = 0; i < n; ++i, ++total) {
      peak = std::max(peak, std::min(1.0f, std::fabs(0.5f * (buf[2 * i] + buf[2 * i + 1]))));
      if (total % window == window - 1) { w.push_back(peak); peak = 0; }
    }
  }
  if (total % window != 0) w.push_back(peak);
  return w;
}

}  // namespace nd
