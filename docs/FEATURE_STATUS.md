# Feature status matrix

Verification levels (strongest evidence listed last in each row; nothing is claimed beyond what is shown):

| Code | Meaning |
|---|---|
| **U** | Covered by `:core` JUnit tests (core suite, synthetic vectors). Run by CI on every push. |
| **C** | Compiled and packaged by CI (`:app:assembleRelease`). Says nothing about runtime behaviour. |
| **E** | Covered by an instrumented test on a **generic API 34 x86_64 emulator** in CI (19 tests, incl. 3 screenshot runs). Real Android framework code, but not the S22+, not Android 16, no real camera/GPS/sensors. |
| **D** | Verified on the physical S22+ (see `DEVICE_CHECKLIST.md`). **Nothing is at this level yet.** |

Evidence as of merge `5d8c351` (PR #13): GitHub Actions on `main` passed (build and emulator-tests jobs); the offline script `tools/core-test.sh`
ran 449 `:core` tests green on the replay-harness branch. The release key is restored from the repository secret in CI builds, but certificate
fingerprint equality between builds is not yet confirmed (see `KNOWN_LIMITATIONS.md`). Emulator tests cover storage, EXIF and start-up only.
Device evidence: the user ran an early build (build 1) on their phone: app works, capture works, MSL altitude correct. No checklist item is
marked validated beyond that. Later commits: check the newest run, not this line.

| Feature | Status | Level | Notes |
|---|---|---|---|
| Camera-axis bearing (magnetic/true) from rotation vector, 0/360 wraparound | implemented | U | Portrait + both landscapes + reverse portrait covered with synthetic matrices. Real-sensor agreement not checked. |
| Elevation angle (distinct from GPS altitude) | implemented | U | Sign convention in `COORDINATE_CONVENTIONS.md`. Device sign/zero not checked. |
| Roll about the optical axis | implemented | U | Upright-image convention. Not device-checked. |
| Bearing ESTIMATED near vertical (>80°) | implemented | U | Flagged, never written to EXIF GPSImgDirection. |
| Raw vs corrected values, non-destructive recalibration | implemented | U, E | Core invariants unit tested; repository round trip of an edit tested on emulator. |
| Sensor history, slerp selection, staleness (>1000 ms) | implemented | U | Never slerps across a gap > 200 ms (holds the nearest real sample instead). Rate/gaps on the real sensor unknown. |
| Capture rotation from physical orientation (works with auto-rotate off), hysteresis 10° | implemented | U, C | Mapping/hysteresis unit tested; one value drives both ImageCapture and the record's roll reference. Not device-checked. |
| Capture timing policy (mid-exposure / exposure-start / press-time fallback) | implemented | U | Decision logic only. Whether the S22+ reports REALTIME camera timestamps is **unverified**; the fallback is recorded in every record. |
| Per-capture exposure/ISO via Camera2 session callback | implemented | C | Matching by SENSOR_TIMESTAMP never exercised against a real camera. |
| Location: fresh vs LAST_KNOWN with age | implemented | U | Policy unit tested. GPS acquisition itself is C only. |
| Magnetic declination | implemented | C | Uses `GeomagneticField`; value not compared with an independent source. |
| Magnetic field strength recorded with each photo (measured µT, the model's expected µT, calculated deviation, coarse band; plain-language line in photo details; HUD wording no longer says "normal") | implemented (NOT device-verified) | `MagneticEnvironmentTest` (bands, deviation, missing data, 2 s age limit, JSON round trip, old records, unknown keys, recalibration keeps it, wording never calls the compass good), `LiveHudTest` | Describes the field only; a normal reading does not show the compass is accurate. Not shown on saved HUD copies or in the CSV (CSV unchanged to keep export compatibility). Expected value is the device model at the fix position, not a survey of the site. |
| Location source recorded with each photo: provider, mock flag, satellites used and in view, plain-language "source" line in photo details | implemented (NOT device-verified) | `LocationSourceInfoTest` (JSON round trip, old sidecars read as unknown, mock called out, missing facts not invented, last-known and no-fix wording) | The accuracy figure is the receiver's own estimate and is labelled so. The satellite pairing is approximate (callback timing). Not in CSV or HUD copies. |
| Crosshair coordinates from a USER-ENTERED distance (horizontal or slant, optional ± uncertainty) along the photo's measured direction, in the existing crosshair panel ("Known distance") | implemented (NOT device-verified) | `ManualRangeTest` (placement along true bearing, slant to horizontal, altitude with curvature, uncertainty only from what was given, refusals, JSON round trip, recalibration drops it) | Saved as ESTIMATED with a note that the distance is user-entered. Accuracy is dominated by compass error, not the distance. Older app versions skip an estimate whose method they do not know. |
| Full-resolution JPEG capture, never cropped | implemented | C | Bytes are copied without re-encoding; PreviewView uses FIT_CENTER. What resolution CameraX actually delivers on the S22+ (12.5 vs 50 MP) is **unverified**. |
| High-resolution mode (PREFER_HIGHER_RESOLUTION) | implemented | C | Disables ZSL. Untested on device. |
| EXIF writing (GPS, MSL-only altitude, GPSImgDirection only when MEASURED, times, orientation) | implemented | U, E | Round trip with Android `ExifInterface`; pixels unchanged after write. |
| EXIF orientation policy (keep tag in JPEG, else use rotationDegrees; conflicts logged) | implemented | C | **Open question**: real CameraX JPEG behaviour. See OPUS_REVIEW. |
| Upright geometry for gallery/overlay (all 8 EXIF orientations) | implemented | U, E | Gallery loader agrees with Android `ImageDecoder` for orientations 1–8. |
| Atomic storage, `.part` recovery, unique `YYYYMMDD_HHMMSS[_NN]` names | implemented | U, E | Crash is simulated by leaving a `.part`; real process kill not tested. |
| JSON sidecar (schema v1) | implemented | U, E | Round trip exact on emulator. |
| Overlay copy `_HUD.jpg` (separate file, original untouched) | implemented | E | Dimensions, darkened text region, original bytes unchanged checked. Visual quality has not been looked at by a human. |
| Overlay presets Original/Minimal/Survey/Detailed + custom editor | implemented | U, C | Layout logic U; editor UI C. |
| Live HUD text in the chosen HUD style (same OverlayLayout as saved copies) | implemented | U, E | Seen in emulator screenshots; HUD style now changes the live text (the 0.1.0 'Minimal did nothing' report). |
| Gallery (search, sort, project filter, multi-select, batch export, delete) | implemented | C | Not seen running. |
| Detail screen (edit title/notes/project, recalibrate one photo) | implemented | C | |
| Settings + calibration (quick heading offset, zero elevation) | implemented | C | |
| Diagnostics screen | implemented | C | |
| Exports: CSV, KML, GeoJSON text formats | implemented | U | Formats unit tested. |
| Exports: ZIP (streamed), share sheet, SAF save | implemented | C | **Android wiring never run**, including large ZIPs. |
| Archive mirror to a chosen SAF folder | implemented | C | Best effort; never run. |
| Zoom, torch, exposure compensation, tap-to-focus | implemented | C | |
| App starts and stays up with permissions granted | tested | E | Emulator smoke test (5 s, RESUMED). Says nothing about the preview showing. |
| Stable release signing | **not done** | — | Signing secrets were not set in GitHub (command denied by the sandbox policy). APK is debug-signed. See `BUILDING.md`. |
| Windows companion tool | deferred | — | Out of scope for this pass; data is portable (JSON/CSV/KML/GeoJSON/EXIF). |
| MSL (geoid) altitude | implemented | U, E, C | Stored separately from ellipsoid height; EXIF altitude written only from MSL (E). Platform conversion (`AltitudeConverter`, API 34+) is C only. |
| GPS track recording (Tracks screen): foreground location service, pause/resume/stop, waypoints, sampling presets, crash-safe incremental storage, drift-filtered distance/elevation stats, GPX/KML/KMZ/GeoJSON/CSV export | implemented (not device-verified) | U, C | Core stats/export/log parsing unit-tested; emulator test covers persistence + interrupted-track recovery + screen. NOT yet verified on the S22+: screen-off recording, battery use, real sampling intervals, Android 16 foreground-service behaviour, notification actions. Sampling is requested, never promised; achieved interval is measured and shown. |
| Demo layers: Sun, Moon, planets as calculated AR pins + tape marks (Settings → Demo layers) | implemented (unverified on device) | C | Offline ephemeris in core `Celestial`; unit-tested against Meeus' worked example and the 2024-04-08 eclipse. Needs GPS fix + true-north heading. Verify on hardware: pin should sit on the real Moon/Sun. No refraction. |
| Offline map (MapLibre, all tiles served on-device): position/heading, follow and heading-up, scale bar, measure, quick marker, search, zoom to project, photos + view cones + estimated targets + markers + tracks, layer manager (visibility/opacity/order) | implemented (compiles; NOT device-verified) | U (GeoJSON builders, heading), C | Map rendering itself is untested: no GL in CI. See docs/OFFLINE_MAP_DESIGN.md. |
| Offline data: import GeoTIFF DEMs (LiDAR/3DEP), raster MBTiles, KML/KMZ/GPX/GeoJSON; validation, unsupported CRS refused with a reason | implemented (NOT device-verified) | U (reader vs real-encoder fixtures, projections, vector import), E (screen opens) | No real 3DEP file tried yet. No bundled imagery. |
| Terrain styles (hillshade, multidirectional, elevation colours, slope, contours, local relief), elevation at centre with source, profiles; LiDAR-first crosshair terrain estimate | implemented (NOT device-verified) | U | Performance with large DEMs unknown. |
| Heading tape, artificial horizon/pitch ladder, reticles (simple/wire/degree rings), grid | implemented | E | Rendered in emulator screenshots; angular scale depends on the lens FOV reported by Camera2 (unverified on S22+). Pitch ladder spans ±90° by default (Settings → HUD toggle for ±20°). |
| Lens handover while zooming (logical multi-camera zoom, or app-side lens switching with frozen frame) | implemented | U, C | Zoom planning/hysteresis unit tested. Which mode the S22+ uses, and smoothness, need the device (Diagnostics lists every lens). |
| Lens chips / manual lens lock | implemented | C | |
| Pro controls: ISO, shutter, manual focus (∞ lock), white balance, EV | implemented | C | Via Camera2 request options; needs MANUAL_SENSOR. Device behaviour untested. |
| Tap focus, long-press AE/AF lock, timer 3/10 s, flash off/auto/on, torch, volume-key shutter | implemented | C | |
| Per-lens resolution list (native modes first, scaled, crops labelled) | implemented | U, C | Classification unit tested; whether the S22+ offers 50 MP to CameraX is unknown. |
| Faster shutter: minimize-latency mode, early release, background HUD copy/archive, adaptive metadata wait, timing log | implemented | C | Diagnostics log shows press→frame / metadata / save times per photo. |
| Camera settings in the record (lens, equiv. focal, exposure/focus mode, WB, flash, capture mode) | implemented | U | Additive JSON keys. |
| Crosshair target estimate: ground plane, known elevation, SRTM terrain, triangulation (+ uncertainty) | implemented, off by default | U, C | Maths unit tested with synthetic terrain; post-processing in the photo detail screen; optional live HUD line. |
| Terrain tile import (.hgt or .zip) | implemented | U (reader), C (import) | |
| Target estimate in CSV / KML / GeoJSON (labelled ESTIMATED) | implemented | U | |
| In-app "Check for update" (rolling GitHub release) | implemented | C | Release publishing verified in CI. Needs a public repo and a stable signing key to actually update (see BUILDING). |
| Quick field tags (sticky chips) + tag search (`tag:`) | implemented | U, C | |
| Voice notes (`<base>_VOICE.m4a`, attached to last photo or from the detail screen) | implemented | C | Transcription only in the PC script (optional Whisper). |
| Field of view stored per photo; 2D view diagram (top + side) | implemented | U, C | FOV from equivalent focal length (pinhole model). |
| View cone + estimated-point placemarks in KML; KMZ with Google Earth PhotoOverlays | implemented | U, C | PhotoOverlay roll sign unverified in Google Earth (checklist M). |
| Tap-to-measure (point → bearing/elevation → estimate → saved labelled point) | implemented | U, C | |
| Stadiametric size ↔ distance (two taps) | implemented | U, C | Assumes the object faces the camera. |
| Guided orbit / 3-angle capture with auto-shoot when steady; group id + angle in records | implemented | U, C | Bearing-to-target tracking; device behaviour untested. |
| Markers: add here, import KML/KMZ (Google My Maps), export, list with distance/bearing/elevation | implemented | U, C | |
| AR pins in the preview + marker ticks on the compass tape; guide-to-marker HUD line | implemented | U, C | Projection unit tested (inverse of pixel direction). |
| Nav calculator (Vincenty distance/bearing, back bearing, height/slope, projected point) | implemented | U, C | |
| Coordinate formats: DDM, MGRS/USNG, Maidenhead (plus decimal, DMS, UTM) | implemented | U | No State Plane / datum pack. |
| Night mode (red HUD, red-tinted preview, dim screen) | implemented | C | Tint relies on TextureView preview blending (checklist M). |
| Video mode (FHD) + 10 Hz measurement track CSV | implemented | C | No overlay burned into video. |
| Repeat Photo: ghost reference over the live preview (angle-matched to the preview crop, upright, one opacity control), saved lens + zoom restored, reference-centre pin, live Δbearing/Δelevation/Δroll/GPS offset, `repeat_of` link in the sidecar | implemented | U, C | Overlay scale, delta maths, link round-trip unit tested. Device alignment untested (checklist O). Visual alignment only. |
| Camera settings display (Settings › HUD): one line of lens/zoom, exposure, focus, WB; the reference's values too while repeating | implemented | U, C | |
| Guided hardware test mode (Settings or camera More › Test): steps through the checklist, pass/fail/skip + note + typed number, progress kept across restarts; exports one ZIP (answers, Diagnostics camera section, capture timing lines, optional sensor log) | implemented | U, C | Plan/report/JSON round-trip unit tested; screen emulator-tested. Photos are not in the report. |
| Sensor recording (off by default, test-mode switch): raw orientation (~25 Hz) + GPS fixes + step events to a CSV; core parser + replay through the live pose code | implemented | U, C | Format, tolerant parsing and exact-time replay unit tested. The log contains a GPS track; only sent when you export a report with it ticked. 20 MB cap. |
| Calibrate on a landmark (camera More › Calibrate, needs an active marker): ~1.5 s of raw true bearings vs the marker's bearing → proposed heading offset with uncertainty and warnings, applied only if you accept | implemented | U, C | Heading only (elevation deliberately not proposed). Refuses a stale GPS fix, < 50 m distance, too few samples. Device accuracy untested (checklist section P). |
| Camera screen: secondary chips under "More" (lights up when a hidden one is on); Settings in collapsible sections | implemented | C | |
| Share markers as KML (share sheet) next to the existing Save; "Pin this spot" on a photo and "Guide to spot" in the Repeat panel (one marker per photo) | implemented | U, C | Marker built from the photo's saved camera position; last-known positions are labelled. |
| PC analysis script (Claude API) + AI result import/annotation panel | implemented | script dry-run tested; app C | API call not exercised here (no key); API usage not checked against live docs this session. |
| AR spots (markers in the camera view and on the tape) off by default; optional range limit per marker, per group (import file / how made) or per tag, most specific wins, the guided-to marker is never hidden; markers carry an optional tag (KML folder names import as tags) | implemented | U, C | Rule precedence, tag/group matching, JSON round-trip, KML folder tags unit tested. Camera view and tape only; the map and list always show everything. Device feel untested (checklist S). |
| Camera polish from tester notes: taps in the black bars no longer set focus/AE-AF lock; elevation gauge when near vertical (beyond ±80° the horizon has no direction); "Stop guide" chip, and leaving Repeat Photo ends its guide; lens chips snap to nominal labels (2.93× reads 3×); night mode now themes every screen and dims the whole window | implemented | C | Untested on device (checklist S). Not done yet: camera button spacing, lens/zoom hand-off verification. |
| HUD line order: each HUD style has a line order (custom styles editable in Settings › Custom HUD styles), and any photo can have its own order (gallery › photo › HUD line order for this photo), used by the preview and the saved _HUD.jpg. Order only, never which lines show; stored in the sidecar as `user.hud_order`, only when set | implemented | U, C | Ordering, partial orders, hidden-field skipping and JSON round-trips unit tested; editor emulator-tested. Old records and styles keep the original order. |
| Live lens readout above the zoom bar (wide / main / tele with 35 mm-equivalent focal length), from the bound camera or the active physical id the camera reports; "lens not reported" when the phone does not say | implemented | U, C | Classification unit tested. Device behaviour untested (checklist S). |
| Full HUD customization: every element (13 text items + crosshair, compass tape, horizon, pitch ladder, marker pins, Sun/Moon/planet pins, grid) switchable per style and per photo, with Minimum (none) and Maximum (full AR) buttons; built-in styles can be copied and changed; new built-in "Full AR" style | implemented | U, C | Saved-photo AR is calculated from the record (bearing, elevation, roll, FOV, position, time) plus current markers and range limits; parts that cannot be calculated are left out and named in a text line. Projection, element sets and JSON unit tested; editors emulator-tested. Drawing on real photos untested (checklist S). |
| Lens buttons [Multi-Lens][0.6x][1.0x][3.0x], generated from this phone's cameras; physical lens lock inside a logical camera (setPhysicalCameraId) at native FOV; unsupported lenses hidden automatically; shutter held during lens changes | implemented | U, C | Catalog unit tested for 1-4 lens phones; physical lock only verifiable on device (docs/LENS_AND_FOV.md, checklist T). |
| Per-photo lens/zoom/FOV metadata (requested / reported / sensor / calculated), FOV calculated from the still's crop region, zoom ratio and sensor or intrinsics, classified calibrated/calculated/estimated/unknown; review panel, CSV columns, EXIF focal tags, optional overlay line, camera capabilities report | implemented | U, C | FOV maths, JSON, CSV and text unit tested. Accuracy unverified on device. |
| Night mode camera controls: red palette, black video button with red play/stop glyph | implemented | C | |

| HUD tracking: pose loop at display frame rate (60-120 Hz) separate from a 10 Hz loop for text, Sun/Moon, guidance and extras; AR pins stored as world directions and re-projected every frame; modes Fast (raw), Smooth (default, adaptive "1 Euro" filter) and Precise (smooth graphics + half-second mean readout with steady marker). Saved photos never use it | implemented (NOT device-verified) | U (PoseFilter: jitter, swing lag, north wrap, gaps; window mean and spread), C | The 10 Hz limit was the lag cause; sensor is ~100 Hz. Settings › HUD tracking and extra items. Check the HUD rate line on each phone. |
| Ten optional live HUD lines, all OFF by default: magnetic interference (µT band), GPS status (accuracy, fix age, satellites), speed and heading of travel, return to last photo / guided marker, clock (local + UTC), sight slope (calculated), big level readout, MGRS/UTM grid, Sun and Moon bearing text (calculated), HUD rate debug | implemented (NOT device-verified) | U (every line, warning bands, missing-data wording), C | Live camera screen only; not in saved photos or HUD copies. The magnetometer now runs whenever the camera screen is open (it records the field with each photo). Satellite counts come from the GNSS status callback. |
| HUD coverage estimate (Settings shows the share of a portrait screen the HUD covers; default 18%, target 25% or less) | implemented | U | An estimate from typical line lengths, not a measurement. Ignores title/notes and thin graphics. |
| Built-in map: major roads (interstates, US and state highways, 7,368 segments) and 56 named US peaks from Natural Earth, own layer toggle, route numbers and peak names with elevation drawn by the app without overprinting | implemented (NOT device-verified) | C | Peaks are a short famous-peaks list, not a gazetteer. Rebuild with tools/build_basemap_extras.py. Detailed local data: import MBTiles / KML. |
| User guide (Settings › User guide) and one-time first-run reminder pointing to Settings | implemented | U (content), E (first run, Got it persists, guide opens) | Text lives in core UserGuide. |
