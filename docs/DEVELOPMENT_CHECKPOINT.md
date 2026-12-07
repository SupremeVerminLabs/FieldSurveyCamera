# Development checkpoint

Last updated at the end of the Opus review pass. Read this first when resuming.

## State
* Repo: `github.com/SupremeVerminLabs/FieldSurveyCamera` (private), branch `main`. Working copy used by Sonnet: `/home/claude/FieldSurveyCamera` (sandbox; may be gone).
* App version `0.1.0` (code 1). APK name: `FieldSurveyCamera-v0.1.0-1-release.apk`. It is **debug-signed** (signing secrets not set).
* Evidence (commit `42f31cc`, Actions run 47752335511): `:core:test` passed; `:app:assembleRelease` succeeded with no Kotlin warnings; 16 emulator
  instrumented tests passed on API 34 (0 failed, 0 skipped). Local `tools/core-test.sh`: 164 tests OK after the sensor-gap fix. Check the newest run.
* No physical-device testing has happened. Everything in `FEATURE_STATUS.md` marked C or E is unproven on the S22+.

## Toolchain pins (and why)
AGP 8.13.2, Kotlin 2.2.21, Gradle 8.14.3 wrapper, JDK 17, compileSdk/targetSdk 36, minSdk 31, CameraX 1.6.1, Compose 1.9.0,
lifecycle 2.9.1, activity-compose 1.10.1. Compose 1.12 / lifecycle 2.11 fail the AAR metadata check (need AGP 9.1+, compileSdk 37).

## How to verify from scratch
1. `gh run list -R SupremeVerminLabs/FieldSurveyCamera` and open the newest run; check both jobs and read the logs, do not rely on this file.
2. Offline core tests: `tools/core-test.sh` (or `./gradlew :core:test`).
3. The sandbox used so far had no Android SDK and could not download CI artifacts (blob host blocked); the APK must be downloaded from the GitHub run page by the user.

## Architecture in one paragraph
`:core` (pure Kotlin) owns every measurement decision: pose maths, calibration, history/slerp selection, timing policy, location policy, record assembly,
JSON, exports, overlay layout, EXIF string formats. `:app` is a thin Android shell: `CameraEngine` (CameraX + Camera2 interop), `OrientationSensor`,
`LocationSource`, `CapturePipeline` (press -> record), `CaptureStorage`/`CaptureRepository` (atomic files, sidecar is source of truth),
`ExifWriter`, `OverlayRenderer/Service`, `Exporter`, Compose screens. Records are built by `CaptureRecordFactory.assemble`, and the live HUD uses the same functions.

## Capture order (do not reorder without reading OPUS_REVIEW)
camera frame bytes copied -> ImageProxy closed -> match Camera2 result by SENSOR_TIMESTAMP -> timing decision -> orientation select -> location assess ->
reserve base name -> write `.jpg.part` (fsync) -> decide EXIF orientation -> assemble record -> write EXIF (best effort) -> write `.json.part` -> atomic renames.
A failure after the JPEG part exists keeps the JPEG alone and reports a warning; it never drops a photo silently.

## Rules that must survive any refactor
* Never fabricate: absent data is null/UNAVAILABLE, stale data is labelled with its age.
* Raw and corrected values stay separate; recalibration only touches corrected values + offsets.
* GPSImgDirection is written to EXIF only when the bearing is MEASURED.
* The original JPEG's pixels are never modified; overlays are separate `_HUD.jpg` files.
* No secrets in git (`*.jks`, `*.keystore`, `keystore.properties` are ignored).

## Next steps (ordered)
1. User installs the APK and runs `DEVICE_CHECKLIST.md`; report results.
2. Fix what the device run shows; the Opus pass results and remaining items are at the end of `OPUS_REVIEW.md`.
3. Decide on stable signing (set the four GitHub secrets, or build locally with `keystore.properties`).
