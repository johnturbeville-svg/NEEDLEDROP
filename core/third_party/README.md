# Vendored third-party code

All GPLv3-compatible. Copied unmodified except where noted.

| Library | Files | License | Upstream commit |
|---|---|---|---|
| dr_libs (mackron) | dr_mp3.h, dr_flac.h, dr_wav.h | Public domain / MIT-0 | dfbebc36e7a17a0f9511798c1bd77d96f0e74413 |
| stb_vorbis (nothings/stb) | stb_vorbis.c | Public domain / MIT | 21866938dc8288aec83f31bb02e655a0d3847cd7 |
| libebur128 (jiixyj) | ebur128.c/.h, ebur128/once.*, queue/sys/queue.h | MIT (queue.h: BSD-3) | 1f3fc73c9526c462405613e4fedca5d0f9fad9fc |
| speexdsp (xiph) | resample.c + headers | BSD-3-Clause | 7a158783df74efe7c2d1c6ee8363c1e695c71226 |

`speexdsp/include/speex/speexdsp_config_types.h` is written by hand (upstream generates it at configure time).
