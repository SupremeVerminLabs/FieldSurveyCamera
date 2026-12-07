# Copy-paste prompt for the Opus session

```
You are taking over review and hardening of "Field Survey Camera", a personal, offline Android camera app (Kotlin, CameraX + Camera2 interop,
Jetpack Compose) that replicates the photographic and geographic measurement functions of iOS Theodolite. Target device: Galaxy S22+, Android 16.
Repo: https://github.com/SupremeVerminLabs/FieldSurveyCamera (private). Priorities: measurement integrity, original-image preservation,
offline reliability, a few exceptionally reliable features over many flaky ones.

A previous Sonnet pass wrote the code. DO NOT trust its claims. Start by inspecting evidence yourself:
1. Read OPUS_REVIEW.md, docs/FEATURE_STATUS.md, docs/KNOWN_LIMITATIONS.md, docs/DEVELOPMENT_CHECKPOINT.md, docs/COORDINATE_CONVENTIONS.md, docs/SCHEMA.md.
2. Read the actual code: core/ (pure Kotlin, owns all measurement decisions) and app/ (CapturePipeline, CameraEngine, ExifWriter, CaptureStorage,
   CaptureRepository, OverlayRenderer, Exporter, sensors/). Look for bugs, not style.
3. Read the real tests: core/src/test (153) and app/src/androidTest (15). Judge whether they test behaviour or just mirror the implementation.
4. Check the real CI: `gh run list -R SupremeVerminLabs/FieldSurveyCamera`, then read the newest run's logs for both jobs (build, emulator-tests).
   Do not accept "it built" or "tests passed" without seeing it. Note: nothing has ever run on a physical S22+.

Then work through OPUS_REVIEW.md in severity order (Measurement integrity first). For each issue: confirm or refute it from the code, fix it with a test
where a test is possible, and record what remains unverifiable without hardware. Rules that must hold: never fabricate data (stale/estimated/unavailable
are labelled); raw and corrected values stay separate; GPSImgDirection only when MEASURED; original JPEG pixels never modified; no secrets in git.
Never claim a compile, test or APK success without evidence from CI or a command you ran. Do not build the Windows tool. Signing secrets could not be
set by the previous session; do not work around permission denials, ask the user.

Finish with an updated OPUS_REVIEW.md and FEATURE_STATUS.md that reflect real evidence, and tell the user which DEVICE_CHECKLIST items they must run.
```
