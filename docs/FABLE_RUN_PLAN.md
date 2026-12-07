# Fable (medium) run plan: measurement-geometry verification

Prepared by Opus at commit `bebde0c` (CI green: 235 core tests, 7 script tests, 19 emulator tests). Not started: wait for the owner's "go".

Purpose: a short, deep run on the parts where a wrong sign or axis would silently produce wrong coordinates. These were written and
unit-tested by the same model that wrote them, mostly with self-consistent tests, so they need an INDEPENDENT check. No device
results are available yet, so the work is derivation + independent test oracles, not field tuning.

## Rules for the run
- Test-first. Each fix needs a test that failed before it. Never weaken an existing test to get green; if a test encoded a wrong
  convention, say so explicitly in the commit message.
- 3-strike rule: if something fails three times, tag it FAILED in this file and move to the next task. Report the failures at the end.
- Evidence only: claims of passing must come from `tools/core-test.sh` and the newest CI run (`gh api repos/SupremeVerminLabs/FieldSurveyCamera/actions/runs`).
- The phone stays offline. Do not call the Claude API. Do not change the record schema without updating SCHEMA.md and the JSON tests.
- Commit trailers as in earlier commits. Small commits, one task each.

## Tasks (in priority order)

F1. **Independent pixel-ray oracle.** Build a test-only oracle: from the RAW device->world quaternion, the display/capture rotation and
    pinhole intrinsics, compute the world direction of an upright-image pixel directly (rotate the device-frame ray). Compare with
    `ViewGeometry.direction(bearing, elevation, roll, ...)` fed from `CameraPose`'s angles, for all four rotations, roll ±, pitched
    camera, near-vertical cases. Any disagreement is a real bug in the angle decomposition or the roll convention.
    Files: core/CameraPose.kt, core/ViewGeometry.kt, test/TestPoses.kt.

F2. **Field of view for crops and zoom.** `ViewGeometry.fovForImage` converts the 35 mm-equivalent focal length using the IMAGE
    diagonal. The equivalent focal length is defined on the SENSOR diagonal, so 16:9 (cropped) sizes probably get the wrong FOV. Derive
    it properly: FOV of the sensor's long side, then crop. Also check `CameraEngine.fieldOfView()` (HUD graphics) and
    `frameSettings().equivalentFocalMm` in LOGICAL zoom mode, where the phone may switch the physical lens underneath (consider
    CaptureResult LENS_FOCAL_LENGTH + the physical camera id).
    Files: core/ViewGeometry.kt, core/Lens.kt, app/camera/CameraEngine.kt, capture/CapturePipeline.kt.

F3. **On-screen geometry.** AR pins, horizon, pitch ladder and degree rings: check the display-pose vs capture-pose choice, the
    horizontal/vertical FOV assignment in portrait and landscape, `contentRect` aspect, and the sign of the horizon rotation against
    `ViewGeometry.project`. Extract the mapping into core so it can be unit tested.
    Files: app/ui/CameraGraphics.kt, app/ui/CameraScreen.kt (100 ms loop), core/ViewGeometry.kt.

F4. **Google Earth PhotoOverlay.** Verify the KML `<Camera>` conventions for heading/tilt/roll (sign of roll especially) and the
    ViewVolume for portrait vs landscape photos against the KML 2.2 reference; fix `KmlExport` and its test.
    Files: core/Exports.kt (KmlExport), test/ViewGeometryTest.kt.

F5. **Target estimation review.** Terrain ray-march (step growth, bisection on discontinuities, tile edges, voids), the known-elevation
    root choice, uncertainty propagation sanity, `MarkerMath.lookAngle` curvature/refraction sign. Add adversarial tests (ridge behind
    ridge, ray grazing a summit, camera below a void).
    Files: core/Target.kt, core/Nav.kt.

F6. **Motion semantics.** Orbit guide: does "walk LEFT" really correspond to an increasing bearing-to-target (check from geometry, add a
    test)? Video track: `video_time_s` from recorder events — check the event timing assumptions and document the expected error.
    Files: core/Nav.kt (OrbitTracker), app/ui/CameraScreen.kt, app/capture/VideoSession.kt.

F7. **Report.** Add a "Fable pass" section to OPUS_REVIEW.md (fixed / confirmed correct / FAILED with reasons), update FEATURE_STATUS
    and DEVICE_CHECKLIST with the field checks that would confirm each conclusion.

## Out of scope for this run
UI polish, new features, the PC script, signing/updater, anything needing the physical phone.
