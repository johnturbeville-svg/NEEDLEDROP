# Vendored third-party code

All GPLv3-compatible. Copied unmodified except where noted.

| Library | Files | License | Upstream commit |
|---|---|---|---|
| dr_libs (mackron) | dr_mp3.h, dr_flac.h, dr_wav.h | Public domain / MIT-0 | dfbebc36e7a17a0f9511798c1bd77d96f0e74413 |
| stb_vorbis (nothings/stb) | stb_vorbis.c | Public domain / MIT | 21866938dc8288aec83f31bb02e655a0d3847cd7 |
| libebur128 (jiixyj) | ebur128.c/.h, ebur128/once.*, queue/sys/queue.h | MIT (queue.h: BSD-3) | 1f3fc73c9526c462405613e4fedca5d0f9fad9fc |
| speexdsp (xiph) | resample.c + headers | BSD-3-Clause | 7a158783df74efe7c2d1c6ee8363c1e695c71226 |

`speexdsp/include/speex/speexdsp_config_types.h` is written by hand (upstream generates it at configure time).

## qm-dsp (Queen Mary DSP library)
- Source: https://github.com/c4dm/qm-dsp, tag `qm-vamp-plugins-v1.8.0`, commit 4d2a4a4e0c2dd0ddf07bf9d2a224ded912712714
- License: GPLv2 or later (COPYING); bundled kissfft is BSD (ext/kissfft/COPYING)
- Subset vendored: base/{Pitch,Window}, maths/{MathUtilities,KLDivergence}, dsp/{onsets/DetectionFunction, tempotracking/{TempoTrackV2,DownBeat}, phasevocoder, transforms/FFT, keydetection/GetKeyMode, chromagram, rateconversion/Decimator}, ext/kissfft (kiss_fft, tools/kiss_fftr). Built with `kiss_fft_scalar=double`.

## Rubber Band Library
- Source: https://github.com/breakfastquay/rubberband, tag `v4.0.0`, commit 1d95888bec3ae0a17c0c4af791810d5a63f6bc35
- License: GPLv2 or later (COPYING)
- Vendored: single/ (single-file build: built-in FFT + BQ resampler), src/, rubberband/ headers.

## Apple ALAC (Apple Lossless Audio Codec)
- Source: https://github.com/macosforge/alac, commit c38887c5c5e64a4b31108733bd79ca9b2496d987, `codec/` sources and headers
- License: Apache-2.0 (LICENSE; every source file carries the Apache header). The repo's stray `codec/APPLE_LICENSE.txt`
  (APSL) applies to none of the vendored files and is not included.
- The decoder is built into the app (fallback for phones whose MediaCodec has no ALAC decoder); the encoder sources
  (ALACEncoder.cpp, *_enc.c) are compiled into the core tests only, for the round-trip test.
- **Patched** (`ALACDecoder.cpp`, lines marked "Needledrop patch"): the upstream decoder trusts sizes read from the
  bitstream, so a malformed file could write past its buffers. Added checks refuse a packet whose partial-frame
  sample count exceeds the frame length, whose mono elements outnumber the channels, or whose uncompressed samples or
  shift buffer would run past the packet. Tests: `Alac.*Refused` in `core/tests/alac_test.cpp` (run them in the
  sanitizer build).
