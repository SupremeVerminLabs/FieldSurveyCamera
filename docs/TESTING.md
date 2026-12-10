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

## Reconciliation storage and map drawing
`ReconcileStoreTest` covers the save round trip (exact), features.json without estimates being unchanged, damaged estimate entries being skipped,
the stale rules (bearing, position, calibration epoch, a missing photo, a photo that becomes usable) and the map GeoJSON (ellipse, fix, lines,
wedges, grey excluded lines, stale flag). The app screens are checked by CI compile and the device checklist (section AC) only.

## Uncertainty coverage (reconciliation)
`ReconcileTest` simulates photo sets from the stated error model (shared offsets included, fixed seeds) and checks that about 39% / 95% of
fixes fall inside the stated 1σ / 95% ellipses. A failing coverage test means the stated uncertainty is not honest: fix the model, never
the tolerance.

## Sensor-replay regression (protects validated measurement behaviour)
`core/src/test/resources/replay/*.csv` are sensor logs in the same format the app records. Each carries `probe` events
(see the header of `tools/make_replay_fixtures.py` for the grammar). `ReplayRegressionTest` runs every probe through the shipped
code - sample selection and interpolation, pose for each display rotation, user offsets, declination, and the ground-plane and
known-elevation target estimates from the recorded fix - and compares the text with the committed `<name>.golden.txt`.

* A change that alters any validated number fails the test and shows the first differing line.
* A deliberate change regenerates the goldens in the same commit so the diff is reviewed:
  `REPLAY_UPDATE=1 REPLAY_GOLDEN_DIR=core/src/test/resources/replay tools/core-test.sh com.fieldsurvey.core.ReplayRegressionTest`
* Probes with `truth=` are checked against values built independently by the generator, so a golden file cannot just enshrine a wrong answer.
* `height_from_photo` carries height probes (`htaps=`, `hcamh=` or `hdist=`; grammar in the generator's header): the same raw pose, offsets and refusal rules the app uses give a photographic height, checked against `htruth=` values built with plain trigonometry in the generator, and the rendered ± budget is compared with the golden.
* The checked-in fixtures are synthetic. Real phone recordings (Test mode, sensor log) can be added as a new `.csv` with probe events,
  its name added to `replay/index.txt`, and goldens regenerated. A real recording is evidence about the phone's sensors; a synthetic one is not.
* Known gap the goldens make visible: the target estimate does not change with the age of the location fix (`stale_fix_60s`
  equals the fresh-fix result); staleness is labelled elsewhere in the record, not in the estimator.
* Mutation checks done: widening the interpolation gap limit, and flipping the sign of the elevation offset, each fail the test.

`tools/core-test.sh` now compiles tests with friend access to `internal` members and puts `src/test/resources` on the classpath, so it
runs the whole suite (449 tests), including `CelestialTest` and the GeoTIFF resource tests.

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
