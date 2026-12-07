# Opus review brief

Written by Sonnet at the end of the first development pass. **Treat every claim here as unverified until you have read the code, the tests and
the CI logs yourself.** Evidence at commit `a516933`: `:core:test` 153 passed; release APK built; 15 emulator tests passed (API 34). Nothing has been run on the S22+.
(The Opus pass below updates these numbers.)

Severity classes: **Blocking** (cannot be used) / **Measurement integrity** / **Reliability** / **Device compatibility** / **Usability** / **Optional enhancement**.

## Blocking
No known blocking defect, but the app has **never been launched on the target phone**. The first on-device launch is itself the biggest unknown.
If it crashes on start, get the stack trace (`adb logcat` or the Diagnostics screen) before changing code.

## Measurement integrity
| # | Issue | Where | Tried / assumed | Needs |
|---|---|---|---|---|
| M1 | **EXIF orientation of in-memory CameraX JPEGs.** The app keeps the JPEG's own orientation tag, and uses `ImageInfo.rotationDegrees` only if the tag is absent; a disagreement is logged ("EXIF orientation in JPEG (x) differs ...") and the JPEG's tag wins. Unknown which is right on S22+ in all four device rotations. A wrong value makes the HUD copy and gallery upside down/sideways and the recorded `image.exifOrientation` wrong. | `CapturePipeline.kt` ~L112-147, `ExifWriter.kt` | Assumed CameraX writes a correct tag for `OnImageCapturedCallback`. | Device: shoot in 4 rotations, compare saved EXIF, gallery, `_HUD.jpg` and another viewer. Check Diagnostics log for the conflict line. |
| M2 | **Camera timestamp vs sensor clock.** Mid-exposure sampling only if `SENSOR_INFO_TIMESTAMP_SOURCE == REALTIME`. S22+ value unknown; fallback is press-time with the reason recorded. Also `ImageInfo.timestamp` is used as the sensor timestamp and matched to Camera2 results. | `CameraEngine.kt` ~L137, `CaptureTiming.kt` | Unit tests cover policy only. | Device: Diagnostics shows source; inspect `timing` block of several records; compare nearest-sample offsets. |
| M3 | **Does the Camera2 session callback see still-capture results?** It is attached via `Camera2Interop.Extender(captureBuilder).setSessionCaptureCallback` on the ImageCapture builder, and results are polled up to 400 ms by `awaitResult`. If it never fires, exposure/ISO/f-number are null (recorded as unavailable) and timing falls back to exposure-start/press-time. | `CameraEngine.kt` L101, L247 | Not testable on emulator. | Device: look for non-null exposureTimeS/iso in records. |
| M4 | **Sign/zero of elevation and roll on the real sensor**, and heading in all four rotations. Maths is unit tested with synthetic matrices from the documented convention. The convention itself (R is device-to-world, camera axis = -Z) has not been checked against a real phone. | `core/CameraPose.kt` | Documented in `COORDINATE_CONVENTIONS.md`. | Device checklist sections on heading/elevation/roll against a known bearing and a level surface. |
| M5 | **GPS altitude datum.** Stored value is Android `getAltitude()` (ellipsoid height). Written to EXIF altitude as-is. No MSL value. | `LocationSource.kt` L55, `ExifWriter.kt` | Documented in SCHEMA/limitations. | Decision: add `altitudeMslM` (API 34+ `getMslAltitudeMeters`) and label datums? (Optional enhancement, but it is a measurement-labelling question.) |
| M6 | **Declination** from `GeomagneticField` at the fix position/time; not compared with NOAA/WMM. Without a fix, true bearing is null. | `LocationSource.declinationDeg` | | Compare against NOAA for the test location. |
| M7 | **Which orientation sensor.** `TYPE_ROTATION_VECTOR` (uses magnetometer) is used; its reported accuracy is stored. No handling of strong interference beyond the flag. | `OrientationSensor.kt` | | Consider recording sensor accuracy changes during the preview; decide if a calibration-needed warning belongs in the HUD. |

## Reliability
| # | Issue | Where | Needs |
|---|---|---|---|
| R1 | Overlay for very large images: memory guard (`2*w*h*4 > 90% maxMemory` => Failed) and `largeHeap`. 50 MP never tried. | `OverlayRenderer.renderFull` | Device with high-res mode. |
| R2 | ZIP export, SAF save and share intent have only been compiled. Large ZIPs and cancelled pickers untested. | `export/Exporter.kt`, `ui/ExportActions.kt` | Device. |
| R3 | Process death / app killed mid-capture: only simulated by a `.part`-only file in a test. Startup `SidecarScan` reports orphans; check the user-facing recovery path is understandable. | `CaptureRepository`, `SidecarScan` | Kill the app while saving (force-stop). |
| R4 | Low storage: `freeBytes()` exists; verify the capture path refuses or warns before filling the disk. | `CapturePipeline` | Code read. |
| R5 | `MainActivity` handles rotation via `configChanges`; camera rebind on display rotation relies on a display listener. Races with camera binding are possible. | `MainActivity.kt`, `CameraEngine.bind` | Device: rotate repeatedly, background/foreground. |
| R6 | Threading: `OrientationSensor` uses a HandlerThread with a synchronized history; `LocationSource` callbacks on main. Review for lock ordering. | `sensors/` | Code read. |

## Device compatibility
| # | Issue | Needs |
|---|---|---|
| D1 | Delivered resolution: `RATIO_4_3` + `HIGHEST_AVAILABLE` (+ optional `PREFER_HIGHER_RESOLUTION_OVER_CAPTURE_RATE`). Whether the S22+ gives 12.5 MP or 50 MP in each mode, and whether JPEG quality 100 is honoured, is unknown. The record stores actual width/height and the requested mode. | Device. |
| D2 | Android 16 behaviour (forced edge-to-edge, predictive back, location permission prompts) with the Compose UI. | Device. |
| D3 | Permission flow: CAMERA + FINE_LOCATION requested up front; behaviour with "approximate only" location or one-time grants. | Device. |
| D4 | Emulator evidence is API 34 only. | Optionally add an API 36 emulator leg. |

## Usability
Plain text buttons and no icon set; layout never reviewed by a human on a real screen. Gallery thumbnails use an in-memory LRU (24 MB). No user testing.

## Optional enhancements
MSL altitude; GAME_ROTATION_VECTOR comparison for interference diagnostics; level/horizon indicator; map view; import; Windows companion tool
(deliberately deferred); remove the two no-op `@OptIn(ExperimentalCamera2Interop)` annotations (CameraEngine L77, L132); add an API 36 emulator job.

## Signing / delivery issue (not a code bug)
The sandbox policy denied `gh secret set` for the signing secrets, so CI builds are debug-signed. The user must either set
`FSC_KEYSTORE_B64`, `FSC_KEYSTORE_PASSWORD`, `FSC_KEY_ALIAS`, `FSC_KEY_PASSWORD` themselves, or build locally with `keystore.properties`.
Do not try to work around the denial.

## Tests done (for calibration of your trust)
* `:core`: 153 JUnit tests (164 after the Opus pass), written test-first, hand-run mutation checks (sign flips, wraparound, staleness) all caught.
* Emulator (API 34): EXIF round trip, orientation oracle vs `ImageDecoder`, overlay dimensions/darkening/original untouched, storage naming/atomicity/repository, smoke launch.
* **Not tested:** anything needing the real camera, sensor, GPS, SAF/share, or a human looking at the UI.

## Questions for Opus
1. Is keeping the JPEG's own EXIF orientation tag (M1) the right policy, or should `rotationDegrees` win? What would CameraX actually do on this device?
2. Is the Camera2 session-callback matching (M3) sound, or should still-capture metadata come from `ImageCapture`'s own capture-result path?
3. Is slerp between rotation-vector samples at the chosen instant adequate, or is a nearest-sample policy safer for the "never claim exact sync" rule?
4. Should the schema gain MSL altitude and per-field datum labels before any data is collected (schema v1 is cheap to change now, costly later)?
5. Any place where a failure could still lose or corrupt an original photo? (Read `CaptureStorage` and the pipeline's failure branches critically.)

## Hardware tests needed (summary; full list in `docs/DEVICE_CHECKLIST.md`)
First launch; permissions; preview uncropped; shoot in 4 rotations (EXIF + gallery + HUD copy); bearing vs a known landmark/compass; level elevation;
roll; recorded resolution; timing source and offsets; last-known GPS labelling indoors; recalibration then re-export; ZIP/KML/GeoJSON in another tool; force-stop recovery.


---

# Opus review pass (results)

Method: re-checked CI myself (runs 47748435915, 47749371683, 47750829116 all green; logs read, test counts confirmed, not inferred),
then read `CapturePipeline`, `CameraEngine`, `CameraPose`, `CaptureTiming`, `SensorHistory`, `OrientationSensor`, `LocationSource`,
`ExifWriter`, `CaptureStorage`, `MainActivity` and the exporter's threading. The Sonnet description of the code was accurate; the issues
below are ones I found or confirmed by reading the code, not from the brief.

## Fixed (with tests)
| Ref | What was wrong | Fix | Evidence |
|---|---|---|---|
| M5 | EXIF `GPSAltitude` (defined relative to **sea level**) was filled with Android's **ellipsoid** height, which is tens of metres off (~30 m in N. California). Any EXIF consumer would show a wrong altitude. | New `altitude_msl_m` (+accuracy) from Android's own MSL value or the offline `AltitudeConverter` (API 34+, run off the main thread). EXIF altitude is written **only** from MSL; ellipsoid stays in JSON. Overlay names the datum. CSV gains `gps_altitude_msl_m`. Old sidecars read fine. | core tests `AltitudeAndRotationTest`; emulator `ExifWriterTest.ellipsoidOnlyAltitudeIsNotWrittenToExif` + MSL assertion. Conversion itself: compile only. |
| new | Still rotation followed the **display** rotation. With auto-rotate off (common in the field) every landscape photo was saved portrait-sideways, and the roll reference with it. Display and capture rotation could also briefly disagree. | `CaptureRotation` (OrientationEventListener angle, 10° hysteresis, flat keeps last). Read **once at shutter press** and applied to both `ImageCapture.targetRotation` and the record's roll reference. Preview still follows the display. HUD uses the same capture rotation. | core tests for mapping/hysteresis; device check added to checklist E. |
| Q3 | `SensorHistory.select` slerped between any two neighbours, even samples seconds apart (sensor paused/backgrounded), producing an orientation nobody measured. | No interpolation across gaps > 200 ms; the nearest real sample is held and its offset reported. | `SensorTimingTest.doesNotInterpolateAcrossASensorGap...` (watched it fail first). |
| warn | `@OptIn(ExperimentalCamera2Interop)` was Kotlin's `OptIn`, which does nothing for an androidx marker (hence the compiler warnings). | Switched to `androidx.annotation.OptIn`. | CI build log: no Kotlin warnings. |

## Confirmed sound by reading (still needs the device for runtime truth)
* Pose maths (`CameraPose`): axes, view vector = -col3, gravity-up = row3, image axes for ROT_90/270 and the roll sign are consistent with
  Android's conventions. Near-vertical estimate is flagged and kept out of EXIF.
* Timing policy refuses non-REALTIME camera timestamps and implausible ones; the reason is always recorded.
* No code path deletes or rewrites the original JPEG after its bytes reach disk; failures after that point leave a `.part`
  or a sidecar-less JPEG and a visible warning.
* Exports run on `Dispatchers.IO`; the ZIP is streamed.

## Answers to the open questions
1. **EXIF orientation (M1):** keep the current policy (the tag already in the JPEG wins; `rotationDegrees` only fills a missing tag). The embedded
   tag describes *those pixel bytes*; preferring `rotationDegrees` risks double rotation on a HAL that rotates pixels itself. The emulator oracle
   test proves our own viewer/overlay honour tags exactly like Android does, so the remaining risk is only what the S22+ HAL writes. Checklist E decides.
2. **Camera2 session callback (M3):** fail-safe as written: if still-capture results never reach the session callback, exposure/ISO are recorded as
   unavailable and timing falls back to exposure-start/press-time, labelled. Do not redesign before the device shows whether records get exposure values.
3. **Slerp:** fine for normal 10-20 ms spacing; now bounded (above).
4. **MSL before data collection:** done, as additive optional keys (schema_version stays 1 because readers tolerate missing keys).
5. **Photo loss:** none found. Two minor reliability points remain open: (a) storage refusal happens when free space < 3x the JPEG size, before
   anything is written (reported, not silent); (b) a leftover `.part` from a crash is listed in Diagnostics but there is no "recover" button.

## Still open (priority order; most need the S22+)
1. First launch on the S22+ and checklist A-E (EXIF orientation in 4 rotations, auto-rotate off, resolution delivered, timestamp source).
2. M3/M2: whether records carry exposure/ISO and `sensor_timestamp_mid_exposure` timing.
3. M4: real-world bearing/elevation/roll sign and zero.
4. R2: ZIP/SAF/share on device, large selections.
5. Signing: set the four GitHub secrets or build locally (user decision).
6. Optional: "recover .part" action; API 36 emulator leg; UNKNOWN-timestamp-source conversion via the MONOTONIC offset if the S22+ turns out not to report REALTIME.


---

# Opus pass 2 (after first device test)

User feedback from the S22+ (build 1): app works; "Minimal setting didn't change anything"; capture feels slow; wants polished GUI, wider
camera control (lens handover + manual), crosshair coordinates (low priority, off by default, post-processed unless live is enabled),
and an in-app update button.

Root causes found: "Minimal" only selected the auto-rendered `_HUD.jpg` (nothing visible changed); that render, plus high-res mode, MAXIMIZE_QUALITY
and a fixed 400 ms metadata wait, all ran before the shutter was released.

Done (evidence: CI run 47768656491, 196 core tests, 19 emulator tests, screenshots reviewed): see FEATURE_STATUS rows added in this pass.

Open (device needed): which zoom mode the S22+ exposes; manual-control behaviour; 50 MP availability; real shutter timings (Diagnostics log
"timing:" lines); target estimate accuracy in the field; updater end-to-end (needs public repo + signing secrets).

---

# Fable pass (measurement-geometry verification), commits 5fc797a..0bcb75a

| Task | Result |
|---|---|
| F1 pixel-ray oracle | **Confirmed correct.** An independent oracle (device-frame ray rotated by the raw matrix, no angle decomposition) matches `CameraPose` + `ViewGeometry.direction` to 1e-6° for arbitrary yaw/pitch/spin, all four capture rotations, rolled and pitched. Roll sign matches its documented meaning. `PixelRayOracleTest` (6 tests). |
| F2 field of view | **Bug fixed.** `fovForImage` spread the sensor-diagonal equivalent focal length over the image diagonal, giving 16:9 crops a wider horizontal field than the full frame. Now crop-aware (sensor aspect passed from the engine); HUD FOV uses the chosen size's crop. Photos taken before this fix at 16:9 have slightly wrong FOV in their records (4:3 photos were right). |
| F3 on-screen geometry | **Bug fixed.** Horizon/ladder/rings used a linear pixels-per-degree approximation while AR pins used the exact projection, so they disagreed by several degrees at the edges of a wide view. All preview graphics now share `ScreenMapping`/`ViewGeometry.project` with the displayed frame's FOV (portrait swaps axes). Device check: horizon line should sit on the real horizon across the whole width. |
| F4 KML PhotoOverlay | **Confirmed correct.** KML's positive roll rolls the camera to the left (Google's camera guide); ours is positive clockwise, so the exported `-roll` is right. Tilt = 90 + elevation and signed half-angle ViewVolume match the KML reference. Test added. |
| F5 target estimation | **Confirmed correct**, with documented limit: a near ridge is hit before a taller one behind, voids give NotApplicable rather than a guess, curvature sign in look angles verified. The ray march's 1 % step can miss a feature narrower than the step at long range (e.g. 15 m spike at 30 km); acceptable for SRTM (30 m posting) but noted. |
| F6 orbit / video timing | **Confirmed correct.** Walking LEFT around a centred target increases the bearing to it, so the guide's instruction is right (test added). Video `video_time_s` uses the recorder's recorded-duration events extrapolated by wall-clock; error is bounded by the event interval (CameraX Status events are ~1 s) plus clock drift, so expect ≤ ~0.1 s typical, worse if events stall. Not device-verified. |

No 3-strike failures. Evidence: `tools/core-test.sh` 245 tests OK; CI run for 0bcb75a (see newest run).
