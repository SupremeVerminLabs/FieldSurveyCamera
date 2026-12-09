# Lens selection, lens metadata and field of view

## What was already there (extended, not replaced)
- Lens discovery through CameraX, labels, logical multi-camera detection and its physical ids (`CameraEngine.discover/describe`).
- Multi-lens zoom: LOGICAL (the phone's own lens switching through `setZoomRatio`) or SWITCHED (the app swaps separately openable cameras by zoom, `ZoomPlanner`).
- Locking a separately openable camera (MANUAL_LENS), per-shot Camera2 results matched to the still by SENSOR_TIMESTAMP, and an approximate FOV in each record.

## Added
1. **Dynamic lens catalog** (`core/LensCatalog`). Built from `CameraManager.cameraIdList` plus every logical camera's `physicalCameraIds`.
   - Excludes cameras that are not BACKWARD_COMPATIBLE, depth-only ones, and anything below 5 MP (aux, mono and macro modules).
   - The primary lens (1.0x) is the physical lens behind CameraX's default back camera.
   - Magnification is the ratio of fields of view across the long sensor side, so sensor size counts. Full precision is kept; the label rounds to 0.1x.
   - Deviation from the spec: from 2x up, a value within 0.1 of a half step snaps to it (2.93 reads "3.0x"), because the tester asked for this earlier.
   - Buttons go widest first. A lens reachable both directly and as a physical stream is listed once, as the direct route.
2. **Physical lens lock** (ZoomMode.PHYSICAL_LOCK). Uses CameraX 1.6 `Camera2Interop.Extender.setPhysicalCameraId` on preview, still and video.
   - CameraX requires every bound use case to use the same id, and this app does that.
   - No logical zoom ratio is sent, so the lens stays at its native field of view. The slider is off in this mode (the spec's allowed fallback): digital zoom on physical streams is not consistent across phones.
   - A separately openable camera that is locked keeps its own digital zoom within its range, with no hand-over to another lens.
   - Pressing the selected button again resets the zoom.
3. **Unsupported lenses fall back.** If binding a physical stream fails, or the lens produces no frames within 2.5 s, it is hidden for that phone model, persisted, and the camera returns to Multi-Lens with a message. Settings › Diagnostics can show hidden lenses again.
   - If frames arrive but the phone reports a different active lens, the lens is **not** hidden. The logical result's active-physical-id may describe the logical stream's own choice, so this is shown as "not confirmed", and recorded per photo as `physical_lens_confirmed=false`.
4. **Capture blocked during transitions.** After any rebind the shutter is held until the new session delivers results: 3 results, or for a physical lock, a result confirming the lens or 10 results. Hard limit 2.5 s.
5. **Per-photo optics** (`camera.optics` in the JSON sidecar, written only when known). Values are grouped by kind:
   - `requested`: selection mode, physical id, zoom.
   - `reported`, from the still's own CaptureResult: logical id, active physical id, focal length, CONTROL_ZOOM_RATIO, SCALER_CROP_REGION and whether that came from the physical result, LENS_INTRINSIC_CALIBRATION, LENS_DISTORTION, OIS, video stabilization, distortion correction.
   - `sensor`, from the CameraCharacteristics of the lens whose geometry is used: physical size, pixel, active and pre-correction arrays, intrinsics, distortion, LENS_POSE_*, focal lengths.
   - `calculated`: lens type, native magnification, digital zoom, effective magnification, equivalent focal length, native-FOV flag, physical-lens confirmation, and FOV.
   - Unknown values stay null. Device manufacturer and model are included.
   - Image width, height, orientation and timestamp are already in `image` and `time`, so they are not repeated.
6. **Field of view** (`core/FovCalc`).
   - Rectilinear model: FOV = 2·atan(effective extent / 2f), or with intrinsics, 2·atan(extent px / 2fx).
   - Effective extent = crop region ÷ CONTROL_ZOOM_RATIO. With the zoom-ratio API the crop region is in post-zoom coordinates; a phone using legacy crop-only zoom reports ratio 1. So zoom is never counted twice, and degrees are never divided by zoom.
   - The extent is then cropped to the output aspect (the largest centred region), converted to mm by pixel pitch, and rotated to upright.
   - Diagonal and native (no digital zoom) angles are stored too.
   - Method:
     - CALIBRATED: intrinsics plus a crop region.
     - CALCULATED: focal length and sensor of the lens that took the frame, plus a crop region.
     - ESTIMATED: no crop region, or the geometry of a different (logical) camera.
     - UNKNOWN: nothing usable.
   - The legacy `horizontal_fov_deg` / `vertical_fov_deg` fields now take this value when it is known, so measuring and AR overlays improve automatically.
   - Not survey-grade without independent calibration, and the review screen says so.
7. **Exports.**
   - CSV gains columns at the end: lens_type, lens_selection, physical_camera_id, native_magnification, digital_zoom, effective_zoom, equivalent_focal_mm, hfov_deg, vfov_deg, fov_method.
   - EXIF gets FocalLength, FocalLengthIn35mmFilm and DigitalZoomRatio only where the camera did not write them. ExifInterface rewrites the metadata segments without re-encoding the image data.
   - No custom XMP: the JSON sidecar is the complete machine-readable record, and every existing export (with or without overlay) carries it.
8. **Review screen.** A compact "Camera and lens" block, with expandable details labelled requested, reported, sensor and calculated.
9. **Overlay.** An optional "Lens, zoom, FOV" line, off in every built-in style except Full AR. Estimated FOVs are marked "(est.)".
10. **Camera capabilities report.** Settings › Diagnostics. It covers every camera id, including hidden physical lenses, their characteristics, the lens buttons offered and the reasons. Run it on the S22+ and share it.
11. **Night mode.** The camera control area follows the red palette. The video button is black with a red ▶ (■ while recording) instead of a red disc.

## Manufacturer limits (need real-device validation)
- **Samsung** usually exposes one logical rear camera. Whether third-party apps may stream from its physical lenses varies by model and firmware. The capabilities report and the lens buttons will show what works on the S22+.
- Some phones never send per-physical results, or an active-physical-id, to apps. The lock then shows "not confirmed by phone" and the FOV falls back to ESTIMATED.
- Distortion correction and manufacturer processing can make the real field of view differ slightly from the rectilinear calculation.
- `LENS_POSE_*` (camera axis vs device) is recorded but not applied to bearing or elevation; doing so needs calibration evidence.
- Preview vs still: both come from the same lens, but the preview stream may be cropped differently by the HAL. The FOV is computed from the still's own result.

## Validation procedure (S22+ and the tester's CPH2513)
1. Settings › Diagnostics › Camera capabilities report → Share. Send the text back for review.
2. For each lens button: take a photo of a wall with two marks a known distance apart, from a measured distance. Check that the horizontal FOV in Camera and lens matches 2·atan(span / 2·distance) to within about 1°. Note the method shown.
3. Multi-Lens: zoom slowly from the minimum to 10x. Photograph at 0.6, 1, 2, 3 and 5x. Check each photo's reported active lens and effective zoom.
4. Locked tele: press 3.0x and check the readout says it is confirmed. Press 3.0x again and nothing should change.
5. Portrait and landscape, and 4:3 and 16:9: check that horizontal and vertical swap and the 16:9 vertical FOV is smaller.
6. Export CSV: check that the lens columns are filled. Open an old photo: the FOV is shown as Estimated (older record).
