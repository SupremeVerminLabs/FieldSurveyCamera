# Known limitations

Written from the actual state of the code and evidence, not from intent.

## Never verified on a device
* Nothing has run on a Galaxy S22+ or on Android 16. The only runtime evidence is a generic API 34 emulator (`FEATURE_STATUS.md`).
* Whether bearing, elevation and roll are correct in the real world (sign, zero offset, magnetic interference) is unknown until the
  checklist in `DEVICE_CHECKLIST.md` is done. Use the calibration offsets to correct a constant error, but the raw values are always kept.

## Measurement caveats (by design, but you should know)
* **Heading comes from the magnetometer** (rotation vector). Metal, magnets, vehicles and phone cases with magnets bias it. The record stores
  the sensor's reported accuracy; the app does not "fix" a biased compass.
* **Bearing near vertical is only an estimate**: above 80° elevation the camera axis has no meaningful azimuth. It is flagged ESTIMATED and not
  written to EXIF.
* **Camera/sensor synchronisation is not exact.** The app samples orientation at the camera's sensor timestamp *if* the camera reports a clock
  comparable to the sensor clock (REALTIME); otherwise it falls back to the shutter-press instant and says so in the record. The timing
  uncertainty is stored; no "exact sync" claim is made.
* **Two altitudes are kept.** `altitude_m` is Android's `getAltitude()` (WGS84 ellipsoid). `altitude_msl_m` is mean sea level from Android's
  geoid model (Android 14+, offline); it is null if Android cannot provide it, and is then also absent from EXIF. Neither is the camera elevation angle.
* **A location fix older than 10 s is labelled LAST_KNOWN** with its age and is never presented as current. Indoors the app may only have a
  stale or no fix; the record then says so.
* Orientation older than 1 s relative to the capture instant is flagged STALE. Samples more than 200 ms apart are never interpolated.
* Stills are rotated by how the phone is held. Exactly at ±45° the previous orientation is kept (10° hysteresis); flat on a table the last orientation is kept.
* Rear cameras only. Lens handover is seamless only if the phone exposes a logical multi-camera to apps; otherwise the app switches
  lenses itself, which briefly shows a frozen frame (~0.3–0.8 s). The record stores lens, equivalent focal length and zoom.
* Crosshair target estimates are dominated by compass error (±3° ≈ ±50 m per km of range) and, for ground-plane/known-elevation,
  by the camera-height/altitude inputs. Terrain estimates are only as good as the imported SRTM tiles (~30 m posting, ~5–10 m vertical).
  Geodesy is a local WGS84 approximation (fine to tens of km). Estimates are stored separately and dropped if the photo is recalibrated.
* Manual ISO/shutter need the camera's MANUAL_SENSOR capability; EV compensation is ignored while they are manual.

## Storage and data safety
* Photos live in the app-private folder and are deleted on uninstall. Updating the app requires the **same signing key** as the installed build.
  CI builds restore the release key from the repository secret (the build log says "Release key restored"). Since the apksigner step was fixed
  (2026-12-09), three builds in a row (a PR build, the merge build on main and a later PR build) printed the identical certificate SHA-256
  `ddb80f48...f79389`, so CI is signing consistently. Whether that key matches the build installed on your phone is only known once you
  install a CI build over it (see `VALIDATION_PLAN.md` item 5). The `signing` field in `version.json` reflects whether the secret exists, not what signed the APK.
  Debug-signed builds from other machines will not install over a release-signed one (and vice versa).
* Sidecar JSON files are the source of truth (no database). If a sidecar is damaged the photo stays but is listed as unreadable.
* The optional archive mirror is best effort; failures are shown in diagnostics, not retried indefinitely.

## Resource limits
* The `_HUD.jpg` overlay copy decodes the full image; for very large images a memory guard refuses and reports (the original is never affected).
  `largeHeap` is enabled. 50 MP behaviour is untested.
* High-resolution mode disables zero-shutter-lag and may make capture slower.

## Product gaps
* UI uses text chips and a few hand-drawn icons (no icon library, to keep the APK small); reviewed only via emulator screenshots.
* Instrumented tests run on an API 34 emulator without a real camera, GPS or rotation sensor.
* No Windows tool, no cloud, no map view.
* "Check for update" is the only network use. It needs the repository to be public and every build signed with the same key.
* Compose, lifecycle and activity libraries are pinned to older versions because the newer ones require AGP 9.1+ / compileSdk 37.

## Added in pass 3
* Tapped points, footprints and view cones use a pinhole model from the equivalent focal length; edge accuracy depends on the phone's
  distortion correction and the reported focal length. Photos from builds before this pass have no FOV and cannot be tap-measured.
* Google Earth PhotoOverlay: heading/tilt follow KML conventions; the roll sign has not been confirmed in Google Earth.
* AR pins without a stored height are drawn on the horizon line ("no height"); position accuracy is limited by GPS and compass.
* Orbit capture follows the bearing to the target, not your position; keep the target centred. Auto-shots need the phone steady (<0.6°).
* Video: FHD only, no overlay burned in; the track CSV is sampled at 10 Hz from the same sensors as photos.
* Night mode tint needs the TextureView preview (now always used); if the preview is not tinted on a device, the HUD is still red.
* AI analysis is an annotation. The model's object positions are approximate; coordinates come only from the app's geometry and are estimates.

## Repeat Photo (first version)

- **Visual alignment only.** The overlay is matched by eye; the angle deltas are the phone's orientation sensor (a few degrees of
  compass error, ~0.1–0.5° tilt) and the position offset is consumer GPS (metres). Good enough to recover framing and direction; not a
  survey of where the lens was. Records say `alignment_method: "visual"`.
- The overlay's scale comes from the recorded field of view of the reference and the camera's reported focal data now; if a lens
  reports its focal length or sensor size inaccurately, distant edges can drift apart towards the frame edges (checklist O).
- Lens restore: with automatic lens handover the saved zoom alone picks the lens; with a lens locked, the reference's camera is locked
  instead. A reference zoom outside the current camera's range is clamped and the message says so.
- Not yet: the image **skyline** overlay, a DEM-predicted skyline, an offline map, and the millimetre-level **survey-station mode**
  (keyed mount or surveyed control points, AprilTag + PnP pose, lens calibration). Plan and licensing notes: `docs/REPEAT_PHOTO_PLAN.md`.

## Test mode, sensor log and landmark calibration
- Pass/fail is what a person judged; the app measures nothing in a test step. Numbers in the report are typed by the tester.
- The sensor log is thinned to ~25 Hz and capped at 20 MB; it replays what the app saw, not what the sensors would have done at full rate.
- Landmark calibration corrects the heading only, from one landmark. It uses the marker's coordinates as truth (a hand-placed My Maps pin can be tens of metres off, which at 200 m is several degrees); the proposal shows the angle that GPS error alone could explain. It is not a substitute for checking against a surveyed bearing.
- "Pin this spot" uses the camera position saved with the photo (GPS accuracy as recorded). It does not know where the subject was.

## Photographic height and the uncertainty model
- A height is an ESTIMATE from two taps, one distance and the photo's recorded elevation, roll and field of view. Its ± uses default assumptions (0.5° elevation and roll offsets, 2% field-of-view scale, 2 pixels of tap placement, 0.1 m camera height); none has been measured on any phone yet, and the screen says so.
- With a distance you type, the height barely depends on pitch error. With a camera-height (ground-plane) distance it depends strongly on it and on a level ground assumption; the app refuses when the distance would be uncertain by more than 25%.
- A leaning object, a base hidden behind ground, or a top that is not above the base breaks the assumptions; the result lists them but cannot detect them. Earth curvature and refraction are not applied (flagged beyond 1 km). Lens distortion is only what the phone already corrects (flagged near the image edge).
- The compass plays no part in a height. Multi-photo reconciliation of positions is built (photo details > Feature > "Estimate position from photos…") but not yet checked on a phone; the compass sigma is split into a random and a shared part, and both are still defaults, so every result carries the defaults banner. A saved estimate is never recomputed by itself: when an input photo changes it is marked STALE (grey on the map) and you run a new one. The saved result lives in features.json (`estimates[]`); photos added to a feature later are only counted, not included. Estimates are not in the CSV/KMZ/ZIP exports yet.
- A photo records which phone made it from now on; earlier photos do not, and the app does not guess.
- Landmark checks are kept per phone with their position and magnetic environment. With fewer than three separate places the compass sigmas stay defaults.

## Map heading wedge
- The wedge width is a default uncertainty for the compass accuracy level the phone reports (±3° High, ±7° Medium, ±15° Low), not a measured error. It does not include local magnetic disturbance, and a quiet magnetic reading would not change that. The heading it shows is the direction the top of the screen points (or the camera, when the phone is upright), with your calibration offset and the declination applied.
- Photo view cones show the recorded field of view along the recorded true bearing; their length is a display setting, not a range. Cones are not drawn for photos without a true bearing and field of view.

## Fixed: map said "layers could not be built" (S20 FE report)
Cause: a restart of the map style build (layers or data changed while it ran, or the screen closed) cancelled it, and the cancellation was caught and shown as an error. Cancellation is now passed on, a later successful build clears the message, and real failures still show. Not yet confirmed on the S20 FE.

- **Online basemap (USGS, US only):** uses the network only while an "Online" map layer is on. It reveals the viewed area and the phone's IP address to USGS. It is blank outside the US and when there is no signal (the offline map shows instead). Only recently viewed tiles are cached (100 MB); it is not an offline map. Not device-verified.

- **In-app updater "hanging":** the cause on the reporting phone is not confirmed. The updater now shows each stage (download MB, file check, installer), drops stale install sessions, checks the download size, and says so if Android shows no install prompt within 20 s (or reports that it blocked the prompt). Not device-verified; report the on-screen message if it still stalls.
- **Imported imagery order:** before this fix new MBTiles layers were added underneath the built-in USA map and stayed hidden until moved up; they are now added above the built-in and online maps. Layers imported earlier keep their saved position (move them up in the layer list).
- **Import progress crash (fixed):** the Offline data progress bar read the progress value again after the import had finished and cleared it, crashing the app (NullPointerException) right as a file finished importing. The import itself had completed; the file may already be in the list.
- **Datasets switched off in Offline data:** they are hidden from the map and their entry is removed from the map's layer list; switching them back on restores the layer at its earlier position and opacity.
- **Repeat Photo panel:** compact by default (title, Options, Exit, and the alignment hints). Opacity, Hide reference, Restore lens + zoom and Guide to spot are behind Options. The live target line is hidden while repeating. Not device-verified.
- **Updater needed two downloads before Android's install prompt showed:** the prompt used to be opened from a background part of the app, which Android can quietly refuse with no error. The visible Settings screen now opens it itself (the screen stays on while it waits), an **Open install prompt** button brings it back if it was dismissed, pressing Download & install again reuses the file already downloaded, and after switching on "Install unknown apps" the update carries on by itself. The first update after this change still runs through the old updater. Not device-verified.
- **Updater "session was abandoned":** clearing leftover install sessions made Android report 'aborted' for the OLD session, which the app took for the new install's result. Statuses from other sessions are now ignored.
- **Repeat Photo panel:** while repeating, the HUD text is replaced by alignment directions and the controls sit behind one small "Repeat options" pill (opacity, Hide reference, Restore lens + zoom, Guide to spot, Exit). The live target line is hidden. Not device-verified.
- **Lens row:** the zoom readout now shares the lens-button pill; the live lens name (e.g. main 26 mm) is off by default and switched on in Settings > HUD. Repeat options pill is yellow and centred. Not device-verified.

- **Imports of KML/KMZ pins and SRTM zips are size-capped** (32 MB per KML, 500 zip entries, one SRTM tile each) so a corrupt or hostile file is reported instead of exhausting memory or storage.
- Feet are shown for height and size measurements (units follow Settings > Units, the metric value is always shown next to the feet). Other text in the photo detail tools that was already metric-only (for example the estimated-point description) still says metres.
- While a measure mode is on, dragging on the photo places a pin instead of scrolling the page. The magnifier is 4x of the displayed photo and shows no saved pins; the arrows move a pin by whole image pixels.
- HUD colours (Settings > HUD colours) change the live camera graphics. The AR graphics burned into saved _HUD.jpg copies (tape, horizon, pins) keep their built-in colours; only the text and crosshair colour of a custom overlay can be chosen. The eight colours are a fixed set, not a colour wheel, and a colour that is hard to see on a given background is the user's choice (night mode always overrides).
- **CSV text that looks like a formula gets a leading `'`** (a title or note starting with `=`, `+`, `-` or `@`). The apostrophe is visible in plain-text viewers; Excel and Sheets hide it. Numbers are never changed.
- **Ground-overlay images over 4096 pixels on a side are reduced at import** (the map has to hold the whole picture in memory). The original KMZ is kept unchanged. Overlays imported before this change are not reduced; remove and import them again if the map struggles with them.
- A damaged number list inside a photo sidecar (for example a broken quaternion) is now dropped on reading instead of making the whole photo unreadable; the photo then has no recorded quaternion.
- **Feature height above sea level** (with Position from several photos) rests on the phone's GPS altitude, usually less certain than its horizontal position, and on every photo's centre being on the same point. The ± is a first-order figure; when a shared compass offset would move it unevenly the result says so.
- **Height, top only (2 photos)** needs the distance between the two spots typed in (GPS is shown only as a rough check) and both spots on one line toward the object. It is refused when the two angles are too alike. The other photo's own image is loaded at preview size for tapping.

## Survey PDF
- Text uses the PDF's built-in Helvetica, which covers Western European letters only. Other scripts (Greek, Cyrillic, Chinese and so on) in titles or notes print as "?". A few symbols are replaced by look-alikes (≈ as ~, − as -).
- Photos are shrunk to keep the file small (1600 px on the long side for one per page). The PDF is for reading and printing; the originals stay the record.
- The HUD copy is not used; sheets show the original photo with the data printed beside it.
- The cover's site plan is a sketch of relative positions (no basemap), drawn from each photo's recorded GPS position with the scale bar it implies. GPS error is not drawn.
- Not checked on a phone or printed yet.

- **Survey displays (Camping, Engineering) are a first pass.** What exists: colours, corners, icon buttons, the display picker, a compact compass (Camping) and an azimuth/tilt/roll block (Engineering) under the heading tape. Not built yet (design pictures only): the paper-coloured elevation and position strip, the distinct title blocks, calibrated reticles, a themed photo card, survey log, report preview and landscape corner readout. The instruments show the same live readings as Classic and do not change sensor accuracy. Nothing here has been tried on a phone.
