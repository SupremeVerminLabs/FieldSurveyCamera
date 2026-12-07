# Repeat Photo — plan after the first PR

The first PR adds **Repeat this photo** (ghost overlay, saved lens + zoom, `repeat_of` link) and the camera settings display.
Everything below is later work, in suggested order. Each step keeps the project's rules: originals untouched, estimates labelled,
nothing fabricated, offline in the field.

## 1. Skyline overlay (separate from the sensor horizon)
The existing artificial horizon is computed from the orientation sensor. A **skyline** is the visible shape of the ridge or canopy
in the image itself. Plan: extract the reference photo's skyline once (on the PC or on the phone), store it next to the photo as a
polyline in image coordinates (an optional sidecar key or a `_SKYLINE.json`), and draw it over the preview through the same placement
as the ghost image (`RepeatPhoto.overlaySize`), so it stays sharp when the ghost is faint.

- **TouqeerAhmad/skyline_detection** (Python/OpenCV inference; a separate MATLAB path-selection step): use as a **desktop benchmark
  only**. Its licence permits redistribution for noncommercial research collaboration and demonstration under stated conditions, so
  its code and model are **not** to be bundled into the APK or this repository without checking that licence against how the app is
  distributed. A plain edge + dynamic-programming skyline (own code) is the in-app candidate; compare it against the benchmark.

## 2. Expected bare-terrain skyline from a DEM
- **HORAYZON** (MIT): `horizon_locations()` computes the terrain horizon for given points from a DEM. Generate profiles on the PC for a
  station, export them as (azimuth, elevation) lists, and draw them through the app's existing projection (`ViewGeometry.project`, the
  same maths as the AR pins). Compare with the detected image skyline where terrain is visible (forest canopy will sit above it).
- The app already reads SRTM `.hgt` tiles for target estimation; an on-phone horizon sweep is possible later, but start with desktop
  profiles.

## 3. Finding the station again
- The existing marker guide already walks back to a point; a "make a marker from this photo's position" shortcut is the cheap step.
- **QField**'s external GNSS and accuracy display is the reference for showing fix quality to someone re-occupying a station.
- An offline map, if needed later: MapLibre Native's Android `OfflineManager` (BSD-2). Not needed for the first PR.

## 4. Survey-station mode (the few-millimetre goal)
GPS gets you to the site; the ghost and the skyline recover framing and orientation. Neither measures lens-centre XYZ and tilt to
millimetres after the forest changes. That needs physical control:

- a repeatable **keyed mount** (the phone or a bracket drops onto a permanent fitting), or several **surveyed, durable control points**
  near the station;
- **AprilTag** (BSD-2) targets on surveyed mounts for detection, and OpenCV's `solvePnPRansac` (Apache-2) to estimate camera pose from
  known 3D points with **calibrated lens intrinsics** (a one-time per-lens calibration stored with the station);
- store the station coordinates, the lens calibration and the reference image together so they are available years later;
- validate by removing and remounting the phone repeatedly and measuring XYZ and angular errors against independent references;
- when there is no stable control in view, record and display **visual alignment only** (as the first PR already does).

## Licences to respect
| Source | Licence | Use here |
|---|---|---|
| Open Camera (`ui/DrawPreview.java`, ghost image) | GPL | Concept studied only; the overlay here is this app's own renderer. No code copied. |
| skyline_detection | Noncommercial research/demonstration terms | Desktop benchmark only; do not bundle without a licence review. |
| HORAYZON | MIT | Desktop profile generation; may be adapted with attribution. |
| MapLibre Native | BSD-2 | Optional later. |
| AprilTag | BSD-2 | Survey-station mode. |
| OpenCV | Apache-2 | Survey-station mode (pose estimation). |
