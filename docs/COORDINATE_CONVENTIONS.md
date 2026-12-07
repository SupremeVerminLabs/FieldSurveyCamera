# Coordinate and sign conventions

* **World frame** (Android rotation vector): X = East, Y = magnetic North, Z = Up.
* **Device frame**: X to the right of the screen, Y toward the top edge, Z out of the screen toward the user.
* **Rotation matrix R** is device→world, row-major (as `SensorManager.getRotationMatrixFromVector`).
* **Camera optical axis** (rear camera) = −Z of the device = `−(third column of R)` in world coordinates.
* **Bearing** = `atan2(East, North)` of that axis's horizontal part, normalised to `[0, 360)`. 0/360 wraparound is handled
  in one place (`Angles`), including when applying offsets and when averaging.
* **Elevation** = `asin(Up component)` of the optical axis.
* **Roll** is measured about the optical axis against gravity ("up" = third row of R), projected on the *displayed image* axes
  for the current screen rotation, so a level phone reads 0° in portrait and in both landscapes. Positive = clockwise as seen by the photographer.
* **True bearing** = magnetic bearing + declination (east-positive), from `GeomagneticField` at the fix. No fix, no true bearing.
* **Near vertical** (|elevation| > 80°): the optical axis has no meaningful horizontal direction. Bearing is then `estimated`
  from the top-edge direction and flagged; roll is unavailable.
* **Calibration offsets** are added to raw values: `corrected = raw + offset` (bearing wraps; elevation is clamped to ±90°; roll wraps to (−180,180]).
* **EXIF orientation 1-8** geometry for mapping stored pixels to the upright image is implemented once (`ExifOrientation`) and used by both
  the overlay layout and the renderer.
* **UTM**: WGS84, Snyder series, standard 6° zones 1-60 and latitude bands C-X (valid −80°…+84°). The Norway/Svalbard zone exceptions are
  intentionally NOT applied. Checked against an independent Krüger/Karney reference implementation at several test points.
