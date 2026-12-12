# Capture record schema (v1)

Every photo `YYYYMMDD_HHMMSS[_NN].jpg` has a sidecar `YYYYMMDD_HHMMSS[_NN].json` in the same folder. The sidecar is the
source of truth: it can be read with any JSON tool, without the app or a database. An optional rendered copy
`..._HUD.jpg` may exist; it is derived and never carries information that is not in the sidecar.

Rules that apply to every field:

* **`null` means "not available".** Nothing is ever guessed or back-filled. Missing keys must be treated as `null`.
* **Raw and corrected values are separate.** `*_raw_*` is what the sensors produced. `*_corrected_*` is raw plus the
  calibration offsets in `calibration.offsets_deg`. Recalibrating later rewrites only the corrected values, `offsets_deg`
  and `modified_after_capture`; the raw values and `offsets_at_capture_deg` never change.
* **Readers must tolerate unknown keys and must refuse a `schema_version` newer than they know.**
* Angles are degrees. Bearings are `[0, 360)` clockwise from north. Times are ISO-8601 with milliseconds and a UTC offset.

## Top level

| key | type | meaning |
|---|---|---|
| `schema_version` | int | `1` |
| `capture_id` | string (UUID) | identity of the capture; filenames are only a convenience |
| `app` | `{name, version, build}` | app that wrote the record |
| `original_filename` | string | the `.jpg` this record describes |
| `time` | object | `local_iso`, `utc_iso`, `timezone_id`, `utc_offset`, `epoch_ms`. Instant = shutter press (wall clock) |
| `location` | object | see below |
| `orientation` | object | see below |
| `calibration` | object | `offsets_deg`, `offsets_at_capture_deg` (each `{heading, elevation, roll}`), `modified_after_capture` |
| `timing` | object | how the orientation sample was chosen; see below |
| `camera` | object | `camera_id`, `lens_facing`, `physical_camera_id`, `focal_length_mm`, `zoom_ratio`, `sensor_orientation_deg`, `exposure_time_s`, `iso`, `f_number` |
| `image` | object | `width_px`, `height_px` (stored pixels), `exif_orientation` (1-8), `upright_width_px`, `upright_height_px`, `size_bytes`, `requested_resolution` (`max`/`default`), `mime` |
| `validity` | object | per-measurement status, see below |
| `user` | object | `title`, `notes`, `project`; optional `photo_number` (int, shown as P-001, unique within a project, given at capture and never reused for another photo), `surveyor`, `organization`, `job_number` (from Settings > Survey info at capture; editable per photo). The optional keys are written only when set. |

## `location`

`status`: `current` (fix no older than 10 s at the shutter press), `last_known` (older: still reported, labelled, with its age), `none`.
`latitude`, `longitude` (WGS84 degrees), `altitude_m` (GPS altitude exactly as Android's `getAltitude()` reports it: height above the **WGS84 ellipsoid**; **not** the camera
elevation angle), `horizontal_accuracy_m`, `vertical_accuracy_m`, `provider`, `fix_utc_iso`, `fix_age_ms`, `is_last_known`,
`altitude_msl_m` / `altitude_msl_accuracy_m` (height above **mean sea level**, from Android's own MSL value or its offline
`AltitudeConverter` geoid model on Android 14+; `null` when unavailable, never copied from `altitude_m`). Added after the first
pass as optional keys; sidecars without them read as `null`.
`is_mock` (Android `Location.isMock`: another app supplied the position; recorded, never used to filter), `satellites_used` / `satellites_in_view`
(GNSS status callback at the moment the fix arrived: an approximate pairing, `null` when unknown). Optional; older sidecars read them as `null`.

## `orientation`

All values describe the **camera's optical axis** (the direction the lens points), correct in portrait and both landscapes.

* `magnetic_bearing_*`: bearing of the optical axis relative to magnetic north. `true_bearing_*` = magnetic + `declination_deg` (east positive);
  `null` when there is no position to compute declination from. `declination_source` names the model.
* `bearing_status`: `measured` (axis within 80° of the horizon), `estimated` (camera nearly vertical: bearing derived from the direction
  of the phone's top edge, with the sign adjusted for tilt direction), `unavailable`.
* `elevation_*_deg`: angle of the optical axis above (+) or below (−) the horizon, −90…+90.
* `roll_*_deg`: rotation of the image about the optical axis relative to a level horizon, (−180, 180]; positive = camera rotated
  clockwise as seen by the photographer. `null` when the camera is nearly vertical (undefined).
* `display_rotation_deg`: screen rotation at capture (0/90/180/270).
* `quaternion_wxyz` and `rotation_matrix_row_major` (9 values): device→world rotation at the sampled instant. World axes are
  East, North (magnetic), Up. Device axes: x right, y toward the top edge, z out of the screen; the rear camera looks along −z.
* `sensor_type`, `sensor_accuracy` (Android 0-3), `sensor_accuracy_label`.
* `timing_uncertainty_ms`: conservative bound from the sensor sample spacing; **not** a claim of exact camera/sensor synchronisation.
* `magnetic_environment` (optional object, `null` or absent on older photos; readers must tolerate its absence and unknown keys inside it):
  `field_ut` MEASURED total field magnitude in microtesla from the magnetometer (null if not measured or the reading was more than 2 s from the capture),
  `reading_age_ms`, `expected_ut` CALCULATED expected total field from the device geomagnetic model at the fix position (null without a fix),
  `expected_source`, `deviation_ut` and `deviation_pct` CALCULATED measured minus expected (no threshold is applied), and `band`
  (`NOT_MEASURED` | `WITHIN_EARTH_RANGE` 25-65 uT | `CHECK_NEARBY` 20-75 uT | `ABNORMAL`). The band describes the field strength only. It is **not** a
  statement that the compass is accurate, and recalibration never changes this block. Added without a schema_version bump (additive).

## `timing`

`sync_method`: `SENSOR_TIMESTAMP_MID_EXPOSURE` (camera frame timestamp + half the exposure), `SENSOR_TIMESTAMP_EXPOSURE_START`,
or `PRESS_TIME_FALLBACK` (camera timestamp unusable; orientation sampled at the shutter press). `sync_note` explains why.
`press_elapsed_ns`, `camera_timestamp_ns`, `exposure_time_ns`, `target_ns` are in the `SystemClock.elapsedRealtimeNanos` timebase.
`camera_timestamp_source` is the camera's declared timestamp source; `timestamp_compatible` says whether it was usable.
`selection_edge` (`WITHIN` / `BEFORE_OLDEST` / `AFTER_NEWEST`), `interpolated`, `nearest_sample_offset_ms` describe the orientation sample lookup.

## `validity`

Strings per measurement: `MEASURED`, `ESTIMATED`, `STALE` (orientation sample further than 1 s from the capture instant, or a
last-known location), `UNAVAILABLE`. `CORRECTED` is reserved for derived values.

## CSV columns (`captures.csv`)

Text cells that start with `=`, `+`, `-` or `@` (and are not numbers) are written with a leading `'`, so Excel and Google Sheets show them as text instead of running them as formulas. Numbers, including negative coordinates, are unchanged.

`capture_id, photo_filename, time_local_iso, time_utc_iso, timezone, location_status, location_fix_age_ms, latitude, longitude,
gps_altitude_m, gps_altitude_msl_m, gps_horizontal_accuracy_m, gps_vertical_accuracy_m, magnetic_bearing_raw_deg, true_bearing_raw_deg,
magnetic_bearing_corrected_deg, true_bearing_corrected_deg, bearing_status, declination_deg, elevation_raw_deg,
elevation_corrected_deg, roll_raw_deg, roll_corrected_deg, compass_accuracy, sync_method, timing_uncertainty_ms, camera_id,
width_px, height_px, project, title, notes, target_method, target_latitude, target_longitude, target_altitude_msl_m, target_range_m, target_uncertainty_m`. CRLF line endings; fields quoted per RFC 4180; empty cell = not available.

## EXIF written into the JPEG (convenience only)

`Orientation`, `DateTimeOriginal`/`Digitized` + offsets, `Software`, `ImageDescription` (title), GPS latitude/longitude, GPS altitude
(**only** the mean-sea-level value, because EXIF defines GPSAltitude relative to sea level; omitted when only the ellipsoid height exists), and
`GPSImgDirection` (+ref `T` or `M`) **only when the bearing was `measured` and not stale**. For a last-known fix the GPS
date/time stamps are the **fix** time, so its age is visible from EXIF alone. Recalibration does not rewrite EXIF.

## The record inside the JPEG

Exported and archived originals carry the sidecar text, byte for byte, in APP9 segments placed after the leading APP0/APP1
segments. Each segment is `"FieldSurveyRecord\0"`, version (1 byte, `1`), part index (2), part count (2), CRC32 of the whole
record (4), then the part's bytes; numbers are big-endian. Removing these segments gives back the original file exactly.
The app's private originals do not carry them, so the embedded copy is always the record as it was when the file left the app.
Voice notes and AI results stay separate files, and `_HUD.jpg` copies carry no record.

## Additions after the first pass (all optional; older readers ignore them, older sidecars read as null)

`camera`: `lens_label`, `equivalent_focal_mm`, `exposure_mode` (auto/manual), `focus_mode` (auto/locked/manual),
`focus_distance_diopters` (manual focus; 0 = infinity), `white_balance`, `flash_mode`, `capture_mode` (minimize_latency/maximize_quality).

`target_estimate` (or `null`): an **estimate** of where the crosshair pointed, computed after capture, never a measurement:
`method` (ground_plane / known_elevation / terrain / triangulation / manual_range: the distance was typed in by the user and the note says so; readers that do not know a method value must ignore the estimate, as older app versions do), `latitude`, `longitude`, `altitude_msl_m`, `slant_range_m`,
`horizontal_range_m`, `uncertainty_m` (rough 1-sigma horizontal radius), `note` (inputs used), `computed_utc_iso`, `status` = "estimated".
It is removed automatically when the photo's calibration offsets change, because it was derived from the old corrected angles.

`repeat_of` (or `null`): set on photos taken with **Repeat Photo** (Gallery detail › Repeat this photo). Links to the photo that was
repeated and records how closely the phone's own sensors say it matched at the moment of capture. **Visual alignment only**: the
overlay is matched by eye, the angle deltas come from the orientation sensor and the offset from two consumer GPS fixes; it is not a
surveyed station check. Keys: `reference_capture_id`, `reference_filename`, `reference_utc_iso`, `alignment_method` (`visual`),
`bearing_delta_deg` (this photo minus the reference, −180…180, clockwise positive), `bearing_reference` (`true` when both photos had
a true bearing, else `magnetic`), `elevation_delta_deg`, `roll_delta_deg`, `horizontal_offset_m` and `offset_bearing_deg` (GPS, from
the reference position to this one), `offset_uncertainty_m` (√(a²+b²) of the two fixes' accuracies), `equivalent_focal_delta_mm`.
Any value that was unavailable is `null`; the three GPS offset values are also `null` when either photo's fix was last-known (stale). When this photo's calibration offsets change, the link stays but the three angle deltas
are set to `null` (they were computed from the old corrected angles).

## Feature grouping (optional, additive)
`user.feature_id` and `user.feature_name` (written only when a photo is assigned to a feature; the name is a snapshot taken at assignment so the photo stays
self-describing if `features.json` is lost). The feature itself (id, name, description, notes, optional position, historical references) lives in `features.json`
in app storage, a JSON array read tolerantly (unknown keys ignored, entries without id or name skipped). Photos, visit days and measurements are derived from the
sidecars, never copied into the feature. One feature per photo. Older readers ignore the keys.

## Batch 5 prerequisites and photographic height (optional, additive; no `schema_version` change)
* `device` (written only when known): `manufacturer`, `model`, `android_sdk`. Which phone made the photo, so compass, level and field-of-view errors can be grouped per phone. Photos from older builds have none and are read as "phone unknown", never guessed.
* `calibration.epoch_id_at_capture` (written only when known): the id of the calibration epoch in force at capture. The id changes whenever the calibration offsets change, so photos with the same phone and epoch share the same offsets. After a per-photo recalibration the offsets no longer match the capture epoch, and readers treat the epoch as unknown.
* `height_estimates` (array, written only when non-empty): ESTIMATES of an object's height from this photo, never measurements. Each has `model_version` (`hmodel-1`), `computed_utc_iso`, `label`, `confidence_level` ("1 sigma, about 68%"), `height_m`, `sigma_m`, the distance source (`distance_source` USER_ENTERED or GROUND_PLANE; `entered_kind` and `entered_distance_m` for a typed distance; `horizontal_distance_m`, `distance_sigma_m`, `camera_height_m`), the tapped points (`base_u`, `base_v`, `top_u`, `top_v`, upright image, u right, v up, -1..1) and the angles derived from them (`base_elevation_deg`, `top_elevation_deg`), the camera values used (`camera_elevation_deg`, `camera_roll_deg`, `horizontal_fov_deg`, `vertical_fov_deg`), `rough`, `defaults_used`, the `budget` (each term: `name`, `sigma_m`, `shared_with`, `note`), `assumptions`, `flags`, and `parameters` (every threshold and default sigma used, all defaults). Dropped when the photo is recalibrated, like `point_estimates`. Readers ignore unknown keys and skip entries missing the height, sigma, distance or taps.
* `two_spot_height_estimates` (array, written only when non-empty): ESTIMATES of a top's height from this photo and one other photo taken further along the same line (`h2model-1`). Each has `above_eye_m` / `above_eye_sigma_m` (above the nearer camera), `above_ground_m` / `above_ground_sigma_m` and `camera_height_m` (only when a camera height was given), `distance_m` / `distance_sigma_m` (from the nearer spot), the typed `baseline_m` / `baseline_sigma_m` and `rise_m` / `rise_sigma_m` (nearer camera higher by), `near` and `far` (each: `capture_id`, `filename`, `top_u`, `top_v`, `top_elevation_deg`, `camera_elevation_deg`, `camera_roll_deg`, `horizontal_fov_deg`, `vertical_fov_deg`), `rough`, `defaults_used`, `budget`, `assumptions`, `flags`, `parameters`. Dropped when this photo is recalibrated; shown as stale when the other photo changes.
* `landmark_checks.json` (app storage, not in the sidecar): a JSON array, one entry per landmark compass check (id, time, position, marker name, the offset exactly as proposed, its position-error angle, the spread while holding, distance, warnings, magnetic environment, phone, whether it was applied and the epoch that application started). Read tolerantly like `features.json`.
Exports (CSV, KML, KMZ, GeoJSON, ZIP contents) are unchanged by these additions; the sidecar text (inside each JPEG, and as .json files if switched on) includes the new optional keys.

### Height in a saved position estimate (features.json `estimates[]`)
An estimate may carry `height` (`height_msl_m`, `sigma_m`, `confidence_level`, `budget` with `name`/`sigma_m`/`shared_with`/`note`, per-photo `inputs` with `height_msl_m`, `range_m`, `elevation_deg`, `station_msl_m`, `residual_m`, `expected_sigma_m`, plus `flags` and `assumptions`) or `height_note` (why there is no height). Each input snapshot may carry `elevation_deg`, `station_msl_m` and `altitude_sigma_m`. All optional; older files have none of them.
