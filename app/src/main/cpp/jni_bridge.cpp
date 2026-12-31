// JNI bridge for com.needledrop.engine.NativeEngine.
#include <jni.h>
#include <unistd.h>

#include <algorithm>
#include <exception>
#include <memory>
#include <optional>
#include <string>
#include <vector>

#include "nd/analysis.h"
#include "nd/decoder.h"
#include "nd/engine.h"
#include "nd/gain.h"
#include "media_decoder.h"
#include "oboe_output.h"

namespace nd { const char* version(); }

namespace {

struct Handle {
  nd::Engine engine{nd::OboeOutput::kSampleRate, /*threaded=*/true};
  nd::OboeOutput output{engine};
};

Handle* H(jlong h) { return reinterpret_cast<Handle*>(h); }

std::string str(JNIEnv* env, jstring s) {
  const char* c = env->GetStringUTFChars(s, nullptr);
  std::string out(c);
  env->ReleaseStringUTFChars(s, c);
  return out;
}

// Layout (Edges.toArray): duration, leadingSilence, endOfAudio, fadeStart, cold, [bpm, firstBeat, steadiness, hasGrid].
nd::TrackTiming timing(JNIEnv* env, jdoubleArray a) {
  nd::TrackTiming t;
  const jsize n = env->GetArrayLength(a);
  if (n < 5) return t;
  double v[10] = {};
  env->GetDoubleArrayRegion(a, 0, n >= 10 ? 10 : n >= 9 ? 9 : 5, v);
  t.edges.durationSec = v[0];
  t.edges.leadingSilenceSec = v[1];
  t.edges.endOfAudioSec = v[2];
  t.edges.fadeStartSec = v[3];
  t.edges.outro = v[4] != 0.0 ? nd::Outro::Cold : nd::Outro::Fade;
  t.grid.bpm = v[5];
  t.grid.firstBeatSec = v[6];
  t.grid.steadiness = v[7];
  t.hasGrid = n >= 9 && v[8] != 0.0 && v[5] > 0.0;
  const int phase = n >= 10 ? static_cast<int>(v[9]) : -1;
  t.grid.downbeatPhase = t.hasGrid && phase >= 0 && phase <= 3 ? phase : -1;
  return t;
}

// Takes ownership of fd (closes it); returns nullptr if it can't be decoded.
std::unique_ptr<nd::Decoder> openOwned(int fd, const std::string& ext) {
  auto d = nd::openDecoderFd(fd, ext, openMediaDecoder);
  if (fd >= 0) ::close(fd);
  return d;
}

}  // namespace

#define FN(name) Java_com_needledrop_engine_NativeEngine_##name

extern "C" {

JNIEXPORT jstring JNICALL FN(nativeVersion)(JNIEnv* env, jclass) { return env->NewStringUTF(nd::version()); }

JNIEXPORT jlong JNICALL FN(nativeCreate)(JNIEnv*, jclass) { return reinterpret_cast<jlong>(new Handle()); }

JNIEXPORT void JNICALL FN(nativeDestroy)(JNIEnv*, jclass, jlong h) {
  H(h)->output.stop();
  delete H(h);
}

JNIEXPORT jboolean JNICALL FN(nativeStart)(JNIEnv*, jclass, jlong h) { return H(h)->output.start(); }
JNIEXPORT void JNICALL FN(nativeStop)(JNIEnv*, jclass, jlong h) { H(h)->output.stop(); }

JNIEXPORT jboolean JNICALL FN(nativePlayNow)(JNIEnv* env, jclass, jlong h, jint fd, jstring ext, jdouble gainDb,
                                             jdoubleArray e, jlong token, jdouble startSec) {
  auto d = openOwned(fd, str(env, ext));
  const bool ok = d != nullptr;
  H(h)->engine.playNow(std::move(d), gainDb, timing(env, e), token, startSec);
  return ok;
}

JNIEXPORT jboolean JNICALL FN(nativeSetNext)(JNIEnv* env, jclass, jlong h, jint fd, jstring ext, jdouble gainDb,
                                             jdoubleArray e, jlong token) {
  auto d = openOwned(fd, str(env, ext));
  const bool ok = d != nullptr;
  H(h)->engine.setNext(std::move(d), gainDb, timing(env, e), token);
  return ok;
}

JNIEXPORT void JNICALL FN(nativeClearNext)(JNIEnv*, jclass, jlong h) { H(h)->engine.clearNext(); }
JNIEXPORT void JNICALL FN(nativeDropAll)(JNIEnv*, jclass, jlong h) { H(h)->engine.dropAll(); }
JNIEXPORT void JNICALL FN(nativeSkip)(JNIEnv*, jclass, jlong h) { H(h)->engine.skip(); }
JNIEXPORT void JNICALL FN(nativePause)(JNIEnv*, jclass, jlong h) { H(h)->engine.pause(); }
JNIEXPORT void JNICALL FN(nativeResume)(JNIEnv*, jclass, jlong h) { H(h)->engine.resume(); }
JNIEXPORT void JNICALL FN(nativeStartClicks)(JNIEnv*, jclass, jlong h, jdouble bpm) { H(h)->engine.startClicks(bpm); }
JNIEXPORT void JNICALL FN(nativeStopClicks)(JNIEnv*, jclass, jlong h) { H(h)->engine.stopClicks(); }
// Monotonic ns of each click rendered since nativeStartClicks (drains them); clicks rendered before the
// stream's first callback can't be timed and are dropped.
JNIEXPORT jlongArray JNICALL FN(nativeClickTimesNs)(JNIEnv* env, jclass, jlong h) {
  int64_t frames[256];
  const int n = H(h)->engine.clickFrames(frames, 256);
  jlong out[256];
  int m = 0;
  for (int i = 0; i < n; ++i) {
    const int64_t ns = H(h)->output.frameTimeNs(frames[i]);
    if (ns >= 0) out[m++] = ns;
  }
  jlongArray arr = env->NewLongArray(m);
  if (arr && m > 0) env->SetLongArrayRegion(arr, 0, m, out);
  return arr;
}
JNIEXPORT jint JNICALL FN(nativeOutputLatencyMs)(JNIEnv*, jclass, jlong h) { return H(h)->output.latencyMillis(); }
JNIEXPORT jint JNICALL FN(nativeOutputDeviceId)(JNIEnv*, jclass, jlong h) { return H(h)->output.deviceId(); }
JNIEXPORT void JNICALL FN(nativeSetBeatmixAllowed)(JNIEnv*, jclass, jlong h, jboolean on) {
  H(h)->engine.setBeatmixAllowed(on);
}
JNIEXPORT jint JNICALL FN(nativeNextTransitionKind)(JNIEnv*, jclass, jlong h) { return H(h)->engine.nextTransitionKind(); }
JNIEXPORT void JNICALL FN(nativeSetMasterGain)(JNIEnv*, jclass, jlong h, jfloat g) { H(h)->engine.setMasterGain(g); }
JNIEXPORT void JNICALL FN(nativeSetSpeakerEq)(JNIEnv* env, jclass, jlong h, jfloatArray gains, jboolean mono) {
  if (env->GetArrayLength(gains) != nd::kEqBands) return;
  float g[nd::kEqBands];
  env->GetFloatArrayRegion(gains, 0, nd::kEqBands, g);
  H(h)->engine.setSpeakerEq(g, mono);
}
JNIEXPORT void JNICALL FN(nativeLastCallFade)(JNIEnv*, jclass, jlong h, jdouble sec) { H(h)->engine.lastCallFade(sec); }
JNIEXPORT void JNICALL FN(nativeCancelLastCallFade)(JNIEnv*, jclass, jlong h) { H(h)->engine.cancelLastCallFade(); }
JNIEXPORT jdouble JNICALL FN(nativePositionSec)(JNIEnv*, jclass, jlong h) { return H(h)->engine.positionSec(); }
JNIEXPORT jdouble JNICALL FN(nativeNextTransitionAtSec)(JNIEnv*, jclass, jlong h) {
  return H(h)->engine.nextTransitionAtSec();
}

JNIEXPORT jboolean JNICALL FN(nativeMixing)(JNIEnv*, jclass, jlong h) { return H(h)->engine.mixing(); }

// Returns [type0, token0, type1, token1, ...].
JNIEXPORT jlongArray JNICALL FN(nativePollEvents)(JNIEnv* env, jclass, jlong h) {
  std::vector<jlong> v;
  nd::EngineEvent ev{};
  while (H(h)->engine.pollEvent(ev)) {
    v.push_back(static_cast<jlong>(ev.type));
    v.push_back(static_cast<jlong>(ev.token));
  }
  jlongArray out = env->NewLongArray(static_cast<jsize>(v.size()));
  if (!v.empty()) env->SetLongArrayRegion(out, 0, static_cast<jsize>(v.size()), v.data());
  return out;
}

// ---- DJ Mode ----
JNIEXPORT void JNICALL FN(nativeEnterDj)(JNIEnv*, jclass, jlong h) { H(h)->engine.enterDj(); }
JNIEXPORT void JNICALL FN(nativeExitDj)(JNIEnv*, jclass, jlong h) { H(h)->engine.exitDj(); }
JNIEXPORT jboolean JNICALL FN(nativeDjLoad)(JNIEnv* env, jclass, jlong h, jint deck, jint fd, jstring ext,
                                            jdouble gainDb, jdoubleArray e, jlong token, jdouble startSec) {
  auto d = openOwned(fd, str(env, ext));
  const bool ok = d != nullptr;
  H(h)->engine.djLoad(deck, std::move(d), gainDb, timing(env, e), token, startSec);
  return ok;
}
JNIEXPORT void JNICALL FN(nativeDjPlay)(JNIEnv*, jclass, jlong h, jint deck, jboolean on) { H(h)->engine.djPlay(deck, on); }
JNIEXPORT void JNICALL FN(nativeDjSetFader)(JNIEnv*, jclass, jlong h, jint deck, jfloat v) { H(h)->engine.djSetFader(deck, v); }
JNIEXPORT void JNICALL FN(nativeDjSetCrossfader)(JNIEnv*, jclass, jlong h, jfloat x) { H(h)->engine.djSetCrossfader(x); }
JNIEXPORT void JNICALL FN(nativeDjSetEq)(JNIEnv*, jclass, jlong h, jint deck, jfloat lo, jfloat mid, jfloat hi) {
  H(h)->engine.djSetEq(deck, lo, mid, hi);
}
JNIEXPORT void JNICALL FN(nativeDjSetPitch)(JNIEnv*, jclass, jlong h, jint deck, jdouble r) { H(h)->engine.djSetPitch(deck, r); }
JNIEXPORT void JNICALL FN(nativeDjBend)(JNIEnv*, jclass, jlong h, jint deck, jint dir) { H(h)->engine.djBend(deck, dir); }
JNIEXPORT void JNICALL FN(nativeDjSetKeyLock)(JNIEnv*, jclass, jlong h, jint deck, jboolean on) {
  H(h)->engine.djSetKeyLock(deck, on);
}
JNIEXPORT void JNICALL FN(nativeDjSetLoop)(JNIEnv*, jclass, jlong h, jint deck, jint beats) { H(h)->engine.djSetLoop(deck, beats); }
JNIEXPORT void JNICALL FN(nativeDjSync)(JNIEnv*, jclass, jlong h, jint deck) { H(h)->engine.djSync(deck); }
JNIEXPORT void JNICALL FN(nativeDjSetGrid)(JNIEnv*, jclass, jlong h, jint deck, jdouble bpm, jdouble first, jint phase,
                                           jdouble steadiness) {
  nd::BeatGrid g;
  g.bpm = bpm;
  g.firstBeatSec = first;
  g.downbeatPhase = phase;
  g.steadiness = steadiness;
  H(h)->engine.djSetGrid(deck, g);
}

// Layout documented in domain DjStatus.fromArray.
JNIEXPORT jdoubleArray JNICALL FN(nativeDjStatus)(JNIEnv* env, jclass, jlong h) {
  const nd::DjStatus s = H(h)->engine.djStatus();
  double v[19] = {static_cast<double>(s.mode)};
  for (int d = 0; d < 2; ++d) {
    const nd::DeckStatus& k = s.deck[d];
    double* o = v + 1 + 9 * d;
    o[0] = static_cast<double>(k.token);
    o[1] = k.positionSec;
    o[2] = k.speed;
    o[3] = k.gain;
    o[4] = k.playing;
    o[5] = k.live;
    o[6] = k.everLive;
    o[7] = k.stretched;
    o[8] = k.loopBeats;
  }
  jdoubleArray out = env->NewDoubleArray(19);
  if (out) env->SetDoubleArrayRegion(out, 0, 19, v);
  return out;
}

JNIEXPORT void JNICALL FN(nativeStartRecording)(JNIEnv*, jclass, jlong h) { H(h)->engine.startRecording(); }
JNIEXPORT void JNICALL FN(nativeStopRecording)(JNIEnv*, jclass, jlong h) { H(h)->engine.stopRecording(); }
JNIEXPORT jlong JNICALL FN(nativeRecordDroppedFrames)(JNIEnv*, jclass, jlong h) { return H(h)->engine.recordDroppedFrames(); }
// Interleaved stereo; at most maxFrames (capped at the 4 s ring).
JNIEXPORT jfloatArray JNICALL FN(nativeRecordedFrames)(JNIEnv* env, jclass, jlong h, jint maxFrames) {
  const int cap = std::clamp<int>(maxFrames, 0, 4 * nd::OboeOutput::kSampleRate);
  std::vector<float> buf(static_cast<size_t>(cap) * 2);
  const int n = H(h)->engine.recordedFrames(buf.data(), cap);
  jfloatArray out = env->NewFloatArray(n * 2);
  if (out && n > 0) env->SetFloatArrayRegion(out, 0, n * 2, buf.data());
  return out;
}

// Peak per 1/pointsPerSec window, or null if nothing decodes. Takes ownership of fd.
JNIEXPORT jfloatArray JNICALL FN(nativeZoomWaveform)(JNIEnv* env, jclass, jint fd, jstring ext, jint pointsPerSec) {
  auto d = openOwned(fd, str(env, ext));
  if (!d) return nullptr;
  std::vector<float> w;
  try {
    w = nd::zoomWaveform(*d, pointsPerSec);
  } catch (const std::exception&) {
    return nullptr;
  }
  if (w.empty()) return nullptr;
  jfloatArray out = env->NewFloatArray(static_cast<jsize>(w.size()));
  if (out) env->SetFloatArrayRegion(out, 0, static_cast<jsize>(w.size()), w.data());
  return out;
}

// Returns [lufs, truePeak, duration, leadingSilence, endOfAudio, fadeStart, cold] or null.
JNIEXPORT jdoubleArray JNICALL FN(nativeAnalyzeFast)(JNIEnv* env, jclass, jint fd, jstring ext) {
  auto d = openOwned(fd, str(env, ext));
  if (!d) return nullptr;
  auto a = nd::analyzeFast(*d);
  if (!a) return nullptr;
  const double v[7] = {a->loudness.integratedLufs, a->loudness.truePeakDbtp,  a->edges.durationSec,
                       a->edges.leadingSilenceSec, a->edges.endOfAudioSec,    a->edges.fadeStartSec,
                       a->edges.outro == nd::Outro::Cold ? 1.0 : 0.0};
  jdoubleArray out = env->NewDoubleArray(7);
  env->SetDoubleArrayRegion(out, 0, 7, v);
  return out;
}

JNIEXPORT jdoubleArray JNICALL FN(nativeAnalyzeFull)(JNIEnv* env, jclass, jint fd, jstring ext) {
  auto d = openOwned(fd, str(env, ext));
  if (!d) return nullptr;
  std::optional<nd::FullAnalysis> a;
  try {
    a = nd::analyzeFull(*d);
  } catch (const std::exception&) {  // e.g. bad_alloc on a huge file: mark it failed, don't kill the app
    return nullptr;
  }
  if (!a) return nullptr;
  // Layout documented in domain FullAnalysis.fromArray.
  std::vector<double> v = {a->grid.bpm,  a->grid.firstBeatSec,  a->grid.steadiness,
                           static_cast<double>(a->grid.downbeatPhase), a->grid.downbeatConfidence,
                           static_cast<double>(a->key.tonic), a->key.minor ? 1.0 : 0.0, a->key.confidence,
                           static_cast<double>(a->chords.size())};
  for (const auto& c : a->chords) {
    v.push_back(c.startSec);
    v.push_back(c.root);
    v.push_back(c.minor ? 1.0 : 0.0);
  }
  for (float w : a->waveform) v.push_back(w);
  jdoubleArray out = env->NewDoubleArray(static_cast<jsize>(v.size()));
  env->SetDoubleArrayRegion(out, 0, static_cast<jsize>(v.size()), v.data());
  return out;
}

JNIEXPORT jdouble JNICALL FN(nativeComputeGainDb)(JNIEnv*, jclass, jdouble lufs, jdouble target) {
  nd::LoudnessResult l;
  l.integratedLufs = lufs;
  return nd::computeGainDb(l, target);
}

JNIEXPORT jfloat JNICALL FN(nativeVolumeStepToGain)(JNIEnv*, jclass, jint step, jint total, jint cap) {
  return nd::volumeStepToGain(step, total, cap);
}

}  // extern "C"
