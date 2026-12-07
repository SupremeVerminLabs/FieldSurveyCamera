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

## What is NOT automated
Everything in `:app` (CameraX, sensors, location, EXIF read/write, storage, SAF, Compose UI, overlay bitmap drawing) is
exercised only by building it and by the physical checklist in `DEVICE_CHECKLIST.md`. There are no instrumented tests yet.
Candidate androidTests (see OPUS_REVIEW.md): EXIF write/read round trip, `.part` recovery, overlay renderer pixel checks
for each EXIF orientation, storage atomicity.
