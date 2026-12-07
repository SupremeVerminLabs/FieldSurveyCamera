# Opus review brief

Written by Sonnet at the end of the first development pass. **Treat every claim here as unverified until you have read the code, the tests and
the CI logs yourself.** Evidence at commit `a516933`: `:core:test` 153 passed; release APK built; 15 emulator tests passed (API 34). Nothing has been run on the S22+.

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
* `:core`: 153 JUnit tests, written test-first, hand-run mutation checks (sign flips, wraparound, staleness) all caught.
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
