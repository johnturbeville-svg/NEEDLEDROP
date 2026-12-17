# Needledrop

A free, open-source party DJ app for Android (web version later). Plays your local
music (MP3, FLAC, OGG, WAV) hands-free with matched loudness and DJ-style transitions,
plus a manual two-deck DJ mode.

- Design: `docs/superpowers/specs/2026-12-17-needledrop-design.md`
- Current plan: `docs/superpowers/plans/2026-12-17-plan1-party-mode.md`

## Build

- C++ audio core tests: `cmake -S core -B build/core && cmake --build build/core -j && ctest --test-dir build/core`
- Domain (pure Kotlin) tests: `./gradlew -Pnd.android=false :domain:test`
- Android APK: built by GitHub Actions (see the `ci` workflow artifacts), or `./gradlew :app:assembleDebug` with an Android SDK.

License: GPLv3.
