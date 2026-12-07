# Testing

## What is automated and how to run it

`:core` is pure Kotlin (no Android). All measurement-critical logic lives there and is covered by JUnit 4 tests built from
synthetic vectors: rotation matrices for known headings/elevations/rolls in all four screen rotations, wraparound at 0/360,
sensor-history interpolation and staleness, capture-timing decisions, location staleness, EXIF string/orientation geometry,
UTM against an independent reference, JSON round-trip and tolerant reading, recalibration invariants, export formats, overlay layout.

```
./gradlew :core:test                 # normal build
tools/core-test.sh                   # offline: uses the Kotlin compiler + JUnit jars bundled in a Gradle distribution
tools/core-test.sh com.fieldsurvey.core.AnglesTest   # one class
```

The test discipline was test-first (red, then green), and mutation checks were done by hand: deliberately breaking an
implementation (sign flips, off-by-one in wraparound, dropped staleness check, etc.) and confirming a test fails.
Every mutant tried is caught; sources were restored afterwards.

## Instrumented tests (emulator, in CI)
`app/src/androidTest` holds 16 tests that run in the `emulator-tests` CI job on an API 34 x86_64 Google APIs emulator
(`./gradlew :app:connectedDebugAndroidTest`; needs a device or emulator, so they are not run in the offline sandbox):

* `ExifWriterTest` (7) - write/re-read orientation, GPS, MSL-only altitude (ellipsoid-only fix writes no altitude), GPSImgDirection (T/M), date/offset tags; pixels unchanged; ESTIMATED bearing never
  written; no fix -> no GPS tags; LAST_KNOWN fix keeps its own GPS time stamp.
* `OrientationOracleTest` (1) - for EXIF orientations 1-8 the gallery loader must match Android's own `ImageDecoder`, using a four-colour-quadrant JPEG.
* `OverlayRendererTest` (3) - upright full-size output for orientation 6, text region darkened, original bytes untouched; Original preset is a plain copy; text wrap never drops characters.
* `CaptureStorageTest` (4) - `_02`/`_03` names in one second, finalize leaves no `.part`, a `.part`-only capture is never "complete", repository read-back and recalibration persistence.
* `MainActivitySmokeTest` (1) - starts with permissions granted and is still RESUMED after 5 s.

Last CI result recorded here: commit `42f31cc`, 16 run, 0 failed, 0 skipped (CI run 47752335511). `:core` now has 164 tests.

## What is NOT automated
Real camera behaviour (timestamps, resolutions, ZSL, Camera2 callbacks), the rotation-vector sensor, GPS, SAF/share/ZIP wiring, and the
Compose screens' behaviour are exercised only by building them and by the physical checklist in `DEVICE_CHECKLIST.md`.
The emulator's virtual camera and sensors are not evidence for the S22+.
