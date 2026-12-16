# Physical validation checklist — Galaxy S22+ (Android 16)

Nothing below can be verified by the automated tests. Each item says what to do, what "pass" looks like, and what to record.
Record results in `docs/DEVICE_RESULTS.md` (create it) with date, app version, and the Diagnostics "Copy as text" output.

Use *Settings › Diagnostics › Copy as text* at the start and after any failure; attach it to the result.

## A. Install and first run
- [ ] APK installs (sideload). App opens, asks for camera + precise location. Deny location once: camera still works, HUD shows "GPS: no fix", records show `location.status = none`.
- [ ] Diagnostics: shows `TYPE_ROTATION_VECTOR available: true`, observed rate > 20 Hz, accuracy changes as you move the phone.

## B. Heading of the *camera axis* (most important)
Use a sighting you trust: a surveyed target, or a compass/map bearing to a distant landmark, ideally also a second phone running a known-good compass app held flat and pointed the same way.
- [ ] Portrait, camera pointed at a target at known true bearing B. HUD true bearing within a few degrees of B (note actual error).
- [ ] Rotate to landscape-left and landscape-right pointing at the **same** target. Bearing must not change by more than the noise (it must NOT jump by ±90°). Record all three values.
- [ ] Point north through 360°/0° repeatedly: no jumps like 359°→1° displayed as a large change; saved records near north have sensible values.
- [ ] Hold the phone near a magnet/metal desk: compass accuracy drops to Low/Unreliable and the HUD says so (warning colour + "wave in a figure-8").

## C. Elevation and roll
- [ ] Phone upright, camera level (use a spirit level or a true horizon): elevation ≈ 0° in portrait and both landscapes (record error, then use *Zero elevation* if a constant offset is present).
- [ ] Tilt up 30° / down 30° (use a protractor or an inclinometer): elevation ≈ +30° / −30°.
- [ ] Roll: tilt the phone clockwise (as seen from behind): roll becomes positive; the horizon in the photo is tilted accordingly.
- [ ] Point at the sky / ground (near vertical): bearing is flagged *est.* or unavailable and roll is "—"; never a confident wrong number.

## D. Time alignment (hardware-dependent)
- [ ] Diagnostics: camera timestamp source is `REALTIME (1)`. If it is `UNKNOWN`, records must say `PRESS_TIME_FALLBACK` (check a saved record).
- [ ] Sweep the phone steadily (about 30°/s) while pressing the shutter; compare the recorded bearing to a video/second reference at the shutter moment. Record the offset. Repeat 5 times. Expect a few degrees at most; if it is consistently biased in the sweep direction, the timing model needs Opus review.
- [ ] Look at `timing.sync_method`, `nearest_sample_offset_ms`, `timing_uncertainty_ms` in the saved records: plausible (a few ms to ~20 ms).

## E. Image integrity
- [ ] Saved JPEG dimensions match Diagnostics' largest supported JPEG size for the chosen mode (12.5 MP default; test "Maximum resolution" on and off; record what each produces). Compare with the Samsung camera app's photo size for context.
- [ ] Photo appears upright in the app gallery **and** in another viewer (Samsung Gallery, a PC) for portrait, landscape-left, landscape-right, and upside-down. Record any case where they disagree (EXIF orientation question for Opus).
- [ ] Repeat the four orientations with **Auto-rotate OFF** in the quick settings. Landscape photos must still come out landscape (capture rotation follows how the phone is held). Diagnostics shows "Capture rotation".
- [ ] Hold the phone near 45° and take a few photos: orientation must not flicker between shots taken a second apart (hysteresis).
- [ ] Check the Diagnostics log for "EXIF orientation in JPEG (…) differs from ImageInfo rotation" after shooting in each orientation. Report any occurrence.
- [ ] Copy the JPEG to a PC: the EXIF shows GPS, date/time with offset; for a measured bearing, `GPSImgDirection` is present.
- [ ] Original pixel data untouched by overlays: create a HUD copy, compare the original's file size/hash before and after.
- [ ] Open the JPEG in an EXIF-agnostic tool and confirm it is not cropped relative to the on-screen preview's full frame.

## F. Location
- [ ] Outdoors with a clear sky: location becomes `current` with accuracy ≲ 10 m, true bearing and declination appear. Compare declination to NOAA's calculator for the same place/date (should be within ~0.5°).
- [ ] Indoors / after losing fix for > 10 s: new photos say `last_known` with an age; the HUD and overlay show "LAST KNOWN (…)".
- [ ] Airplane mode: everything still works (GPS only).
- [ ] Altitude: Diagnostics shows both `ellipsoidAlt` and `mslAlt` (they differ by the geoid height, about −30 m in northern California). The MSL value should roughly match a topo map for your spot; the JPEG's EXIF altitude must equal the MSL value. Note any "MSL altitude:" message.

## G. Persistence and recovery
- [ ] Take 10 photos quickly (back to back). All saved, unique filenames (`_02`, `_03` suffixes within the same second), no crash.
- [ ] Force-stop the app immediately after pressing the shutter; reopen. Diagnostics lists any partial files / images without records; no silent loss.
- [ ] Reinstall the **same-signed** APK over the old one: photos still there. (Uninstalling removes app-private photos! Use the archive folder or export first.)
- [ ] Fill the archive folder option (SAF), take a photo: copy appears there.

## H. Exports
- [ ] ZIP bundle opens on a PC and contains JPEGs, JSONs, `captures.csv/kml/geojson`.
- [ ] KML opens in Google Earth: point with direction line pointing the way the camera faced.
- [ ] CSV opens in a spreadsheet; no shifted columns with commas/newlines in notes.
- [ ] GeoJSON loads in QGIS / geojson.io.
- [ ] Overlay HUD JPEG: text legible, correct values, correct upright orientation in all four device rotations.

## J. Camera controls (new)
- [ ] Diagnostics › Camera: copy the lens list (ids, focal lengths, zoom ranges, "Zoom mode"). Report it.
- [ ] Pinch from the widest to the longest zoom: lens handover is smooth (logical mode) or shows a brief frozen frame (switched mode). Records show the lens label.
- [ ] Lens chips 0.6/1×/3× jump correctly; PRO › Lens locks a lens.
- [ ] PRO: ISO, shutter, focus (∞ button), WB each visibly change the preview; the record lists the manual values.
- [ ] Resolution per lens in Settings: try the native 12 MP and (if offered) 50 MP; check the saved JPEG size and the shutter delay (Diagnostics log line "timing:").
- [ ] Long-press: AE/AF LOCK shown and held. Timer 3/10 s. Volume keys take a photo. Flash auto/on.
- [ ] HUD style Minimal/Survey/Detailed changes the live HUD text and the photo preview. Heading tape and horizon agree with the numbers.

## K. Crosshair coordinates (new, off by default)
- [ ] Settings › Crosshair coordinates: enable. In a photo's detail screen, Ground plane on a close-up of the ground 3–10 m away (camera height measured): compare with a tape measure / map.
- [ ] Known elevation: photograph a summit whose height is on a topo map; compare the estimate with the map position.
- [ ] Import an SRTM tile for your area; Terrain estimate of a ridge; compare with the map. Note the ± value.
- [ ] Triangulate: photograph the same feature from two spots 100 m+ apart.

## L. Updates (after the repo is public and the signing key is set)
- [ ] Settings › Updates › Check for update finds the newest build; Download & install hands over to Android's installer; photos survive the update.

## M. Pass 3 features
- [ ] Tags chip: pick tags, take 2 photos, both carry the tags; gallery search `tag:<name>` finds them.
- [ ] Voice chip after a photo: record 5 s, stop; detail screen plays it; ZIP export contains `_VOICE.m4a`.
- [ ] Detail › view diagram matches the scene (bearing, FOV, elevation). Measure › Point on a known landmark: bearing within the compass error.
- [ ] Measure › Size: tap both ends of an object of known size at a paced distance; compare.
- [ ] Export KMZ, open in Google Earth (desktop): photo appears in 3D at the right place and angle; check whether a rolled photo is rotated the right way.
- [ ] Orbit › 3 angles around a small object: three auto-shots at about −30°, 0, +30°, same group id in the records.
- [ ] Pins: import a Google My Maps KML/KMZ; pins appear in the camera view at the right bearing and on the tape; Guide shows distance/turn.
- [ ] Nav calculator between two markers vs a map measurement.
- [ ] Coordinates setting: DDM, MGRS, Maidenhead show on the HUD.
- [ ] Night chip: preview and HUD turn red and the screen dims.
- [ ] Video chip: record 20 s while panning; video + `_TRACK.csv` in Gallery › Videos; share both.
- [ ] PC: `python tools/analyze_export.py export.zip -o out/` then Gallery › Import AI with `out/ai_results.zip`; detail shows the AI panel; Locate an object.

## N. Fable pass checks
- [ ] With the horizon visible, the drawn horizon line sits on the real horizon across the full width in portrait and landscape (not only at the centre).
- [ ] A marker of known position (e.g. a summit with its height) appears as an AR pin exactly on the feature, at both 1× and 3× zoom.
- [ ] Take a 16:9 photo and a 4:3 photo of the same scene: the recorded horizontal field of view should be equal, vertical smaller for 16:9.
- [ ] Google Earth: a photo taken with the phone deliberately rolled ~15° clockwise shows rolled the same way in the KMZ overlay.

## O. Repeat Photo
- [ ] Gallery › a photo › **Repeat this photo**: camera opens with the photo as a translucent overlay, upright, and the opacity slider changes it.
- [ ] Take the reference at 3× (or with the telephoto). Repeat it: the zoom/lens comes back to the same value (message shows it).
- [ ] Stand where the reference was taken and frame it: distant edges (ridge, roofline) in the overlay sit on the live ones across the **whole** frame, not just the centre.
- [ ] Repeat a 4:3 reference with the camera set to 16:9 (and the reverse): the overlay still lines up (it is placed by angle).
- [ ] Repeat a portrait reference while holding the phone in landscape: overlay still upright and aligned.
- [ ] Turn until the "reference centre" pin sits on the crosshair: Δbearing and Δelevation read about 0 and turn green.
- [ ] Take the repeat: the saved message says "repeat of …"; its detail screen shows "Repeat of …" and the metadata shows the REPEAT block.
- [ ] Exit repeat: overlay and panel disappear; the next photo has no `repeat_of`.
- [ ] Settings › Camera settings display on: the camera line shows lens/zoom, ISO/shutter, focus, WB; unticking an item removes it; while repeating a second "Ref" line shows the reference's values.

## P. Test mode, calibration and pins (new)
Easiest way to run this whole checklist: Settings › Guided hardware test (or camera More › Test). Turn on "Record sensors" first if the developer wants to replay what happened; export the report ZIP at the end.
- [ ] Test mode opens, tapping Pass/Fail/Skip updates the progress line, closing and reopening the app keeps the answers.
- [ ] Report ZIP saves/shares and opens on a PC: test_report.txt/.json, diagnostics.txt, camera_section.txt, timing_lines.txt (+ sensor_log.csv if recording was on).
- [ ] Camera: More shows Orbit, Pins, Night, Flash, Torch, Timer, Grid, Freeze, Note, Test; More lights up when e.g. Grid is on.
- [ ] PRO panel: ✕ Close is the first chip and closes it; tapping the lens label at the top toggles it.
- [ ] Calibrate: import a pin for a landmark ≥ 50 m away, Guide, put the crosshair on the REAL landmark (not its pin), More › Calibrate. The dialog shows compass vs expected bearing and the uncertainty; Apply makes the HUD bearing at that landmark match.
- [ ] Calibrate refuses politely with no GPS fix, a marker closer than 50 m, or the camera pointed near-vertical.
- [ ] Gallery › a photo › Pin this spot creates "Spot: …"; pressing it again says it already exists; the marker guide walks back to it.
- [ ] Repeat Photo › Guide to spot creates/uses that marker and starts guiding.
- [ ] Markers › Share sends a KML that opens in Google Earth.

## I. Stability
- [ ] 15 minutes of continuous camera use with the screen on: no crash, no heating warning, HUD keeps updating.
- [ ] Background/foreground the app several times: camera re-binds, HUD resumes, GPS resumes.

## Q. GPS track recording
- [ ] Tracks → Start recording (allow location + notifications). A persistent notification appears; the camera shows "● REC track".
- [ ] Lock the screen and walk ~10 minutes outdoors. Unlock: the point count kept rising; the track shows a continuous line.
- [ ] Take photos while recording; recording is not interrupted and photos still save.
- [ ] Pause 1 minute, resume: the saved track has 2 segments and no straight line across the pause (check GPX/KML in Google Earth).
- [ ] Switch GPS off in quick settings for a minute: the Tracks screen shows the GPS-off warning and the saved track reports a gap.
- [ ] Force-stop the app mid-recording, reopen: the track is listed as "interrupted (recovered)" with data up to the stop.
- [ ] Stand still 5 minutes: distance stays near 0 (raw sum is larger).
- [ ] Compare the real interval shown for High / Standard / Battery saver with the request.
- [ ] Export GPX and open in QGIS / Google Earth; positions and waypoints match.
- [ ] Battery drain over 1 hour on Standard.

## R. Offline map and terrain
- [ ] Camera → More → Map opens; blue dot at your position with accuracy disc and heading wedge.
- [ ] Airplane mode (location on): map, layers and terrain still work.
- [ ] Follow / Heading up / N buttons behave; dragging the map stops following.
- [ ] Offline data → import a USGS 3DEP 1 m GeoTIFF: details (resolution, CRS, heights) look right; hillshade lines up with known features.
- [ ] Import an MBTiles imagery file and a Google Earth KMZ project: positions match Google Earth.
- [ ] Import an unsupported file (e.g. State Plane GeoTIFF): refused with a clear reason, nothing shown.
- [ ] Each terrain style draws; light sliders change hillshade; panning stays usable.
- [ ] Centre elevation names its source; profile between two points looks plausible.
- [ ] Photos show at capture spots with cones in the right direction; tap → Open photo.
- [ ] Measure a known distance.
- [ ] Record a track while on the map; the red line follows you.
- [ ] Crosshair terrain estimate inside LiDAR coverage uses it (Settings → Crosshair coordinates).

## S. Tester notes pass (AR spots, range limit, camera polish)
- [ ] Fresh install and updated install: Settings › HUD › AR spots is OFF; no marker pins or tape marks until it is turned on.
- [ ] Turn AR spots on with a few markers: pins appear. Markers › AR range limits: set a group limit smaller than the distance to a marker; its pin and tape mark disappear, others stay.
- [ ] Per-marker Range → "Always show" inside a limited group: that one stays. Tag a marker, set a tag limit: all markers with that tag follow it.
- [ ] Guide to a marker beyond its limit: its pin still shows. Map and Markers list still show everything.
- [ ] Import a Google My Maps KML with named layers: layers appear under Tags.
- [ ] Long-press and tap in the black bars beside/above the live image: no focus ring, no AE/AF-L chip. Inside the image still works.
- [ ] Point the camera past 80° up and down: the elevation gauge shows with the value and "roll n/a"; the normal ladder returns below 80°.
- [ ] Repeat Photo › Guide to spot, then "Stop guide ✕" (or leave Repeat): the HUD arrow line goes away.
- [ ] Lens chips: 0.6 → wide, 1× → main, 3× (not 2.9×) → telephoto. The small label above the zoom bar names the live lens ("wide 13 mm", "main 23 mm", "tele 69 mm"). Drag the slider slowly from 0.6 to 10 and note the zoom where the label changes. "lens not reported" means the phone hides it: then compare the picture instead (the tele view looks sharper at 3× than main at 2.9×).
- [ ] Night mode on: Settings, Gallery, Markers, Map and dialogs are all dark red, not only the camera; brightness drops and comes back when turned off.
- [ ] Gallery › photo › HUD line order for this photo: move Date to the top on one photo and GPS position to the top on another; each preview and each Save HUD copy follows its own order. "Use the style's order" puts it back.
- [ ] Settings › Custom HUD styles › edit: change the line order; the live camera HUD follows it.
- [ ] Gallery › photo › HUD elements for this photo › Maximum (full AR), with a marker in view and the Sun or Moon in frame: the preview shows compass tape, horizon, ladder, pins and grid; pins sit on the real objects (as well as the compass allowed at capture). Save HUD copy matches the preview.
- [ ] Minimum (none): Save HUD copy says there is nothing to render. "Use the style's elements" goes back.
- [ ] An old photo taken before this build (no field of view saved): Full AR shows the text plus a line "AR overlay unavailable: no field of view…", no wrong graphics.
- [ ] Settings › Custom HUD styles › copy "Full AR" (mine): change elements, save, pick it as HUD style; Save HUD copy after a new shot follows it. Units stay as set in Settings.

## T. Lens buttons, lens metadata and field of view (details: docs/LENS_AND_FOV.md)
- [ ] Settings › Diagnostics › Camera capabilities report › Share; send it back.
- [ ] Lens row shows Multi-Lens plus one button per real rear lens, widest first (S22+: 0.6x, 1.0x, 3.0x). No depth/macro buttons.
- [ ] Tap 3.0x: preview switches, "Switching lens…" shows briefly and the shutter waits; the readout says confirmed or not confirmed. The slider is hidden. Tap 3.0x again: nothing changes.
- [ ] Tap Multi-Lens: the slider and automatic hand-over return.
- [ ] A lens the phone refuses disappears with a message; Diagnostics › Show hidden lenses brings it back.
- [ ] Each photo: gallery › Camera and lens shows lens, selection, digital and effective zoom, FOV and accuracy; the details list requested / reported / sensor / calculated.
- [ ] Wall test per lens: measured FOV vs shown within about 1°.
- [ ] Portrait vs landscape and 16:9 vs 4:3 give the expected FOV swap and crop.
- [ ] CSV export has the new lens columns; an old photo shows FOV "Estimated (older record)".
- [ ] Night mode: camera buttons red, video button black with red ▶ / ■.


## U. HUD tracking, extra HUD items, map detail, user guide
- [ ] Fresh install: a "Welcome" reminder appears once over the camera. "Open the user guide" opens the guide; "Got it" dismisses it and it never returns. Settings › User guide opens the same guide.
- [ ] Settings › HUD tracking and extra items shows "Estimated HUD coverage" at about 18% with the default style; every extra item is unchecked.
- [ ] Camera screen on defaults looks no busier than before (no new lines).
- [ ] Swing the phone left and right about 10° quickly in each mode: Fast and Smooth keep the horizon, tape and pins on the real scene; Smooth is steadier when held still. Note which you prefer.
- [ ] Turn on "HUD rate (debug)": HUD fps matches the screen refresh (60 or 120) and sensor Hz is near 100 on the S22+, OnePlus and S20 FE. Send the numbers.
- [ ] Precise: bearing readout shows "○ moving" while you pan and "● steady" a moment after you hold still; the number stops flickering. Photos taken in any mode carry the same bearing as before (compare with a Fast photo of the same scene).
- [ ] Magnetic interference: normal outdoors reads 25 to 65 µT without a warning; hold the phone against a laptop, speaker or car body: the line turns into a warning.
- [ ] GPS status: accuracy, fix age and "used/in view" satellites look plausible next to a GPS status app; indoors it warns.
- [ ] Travel: walk steadily; speed and compass direction match; standing still says stationary.
- [ ] Return: after taking a photo and walking away, "To last photo" distance, bearing and turn point back correctly; with a guided marker it points to the marker instead.
- [ ] Clock, Sight slope (aim 10° up: +17.6%), Grid reference (compare with another app), Sun and Moon bearing (compare with a sky app; "below horizon" at night).
- [ ] Big level readout on a tripod or a flat surface: turns green and says LEVEL within half a degree.
- [ ] Turn everything on: the HUD gets crowded (Settings warns about 48%); turn it off again and it returns to normal.
- [ ] Map: zoom into a region with a highway; interstate numbers (I-80) appear around zoom 8, US and state numbers a little later, famous peaks (for example Mount Whitney, Mount Shasta) show a triangle with name and elevation. Layers › "Major roads and mountain peaks" turns them off and on. Labels do not overprint each other.

## V. Batch 1: measurement integrity (checks added as features land)
- [ ] Magnetic environment per photo: take a photo outdoors away from metal, open its details: "MAGNETIC" shows a field near 25 to 65 µT, the model's expected value and a small percentage difference, plus the line saying this does not show the compass is accurate.
- [ ] Take a photo with the phone held against a laptop, speaker or car body: the details line warns that the bearing may be wrong. Compare the reading with the live HUD line.
- [ ] A photo taken with location off shows the measured field but no expected value.
- [ ] Photos taken before this version show "not recorded" and still open normally.
- [ ] Location source per photo: details show "source" with GPS, a satellites-used-of-in-view count that looks plausible next to a GPS status app, the accuracy labelled as the receiver's estimate, and "not a mock location". Indoors with no fix it says no location was available.
- [ ] Known distance: Settings > Crosshair coordinates on, open a photo of a landmark whose distance you know (map or rangefinder), Estimate > Known distance, enter it. The placed point lands near the landmark if the compass was good; the saved note says "user-entered". Compare horizontal vs slant for an uphill aim.

## W. Features (many photos of one site)
- [ ] Open a photo, "Assign to feature…", create "Test adit". The section shows "1 photo(s) over 1 visit day(s)".
- [ ] In the gallery, long-press to select three photos, "Feature…", pick "Test adit": each photo's detail now shows it, with the right count.
- [ ] Edit feature: add a description and a reference line ("Sheet 3 | https://example.org"); both show in every assigned photo's detail. Rename it: the photos still show the new name in the feature section.
- [ ] Remove one photo from the feature: the count drops. Nothing else about the photo changes (bearing, elevation and position the same as before).
- [ ] Close and reopen the app: assignments and the feature are still there.

## X. Batch 5 prerequisites and photographic height
- [ ] Take a photo, open its details: "PHONE" shows your phone's make and model, and the calibration line shows an epoch id (or "not recorded" if you have never changed the offsets). Older photos say "not recorded".
- [ ] Change the heading offset in Settings, take another photo: its epoch id differs from the first photo's. Take a second photo without changing anything: the epoch id is the same as the previous one.
- [ ] Calibrate on a landmark twice (different places if you can), cancel one and apply the other. The calibrate window shows how many checks this phone has and says whether that is enough separate places (it needs three). Nothing is applied by cancelling.
- [ ] Height with a typed distance: pick a tall object whose height you can measure (a flagpole, a building storey count, a door frame). Stand level with its base, measure the distance to its base with a tape or rangefinder, open the photo, Measure on photo > Height, tap the base then the top, enter the distance. Compare with the real height: write down both. The result should show the ± and the list of what contributes; the distance should dominate.
- [ ] The same photo with "From camera height": enter your lens height. Compare with the typed-distance result: they should agree within the stated ±. Note which is closer.
- [ ] Refusals: tap the base too close to the horizon with "From camera height": the app should refuse and suggest a typed distance. Tap two points almost on top of each other: it should say the angle is too small.
- [ ] Open the saved height after closing the app: it is still listed as ESTIMATED. Recalibrate the photo (Settings offsets in its details): the saved height disappears, as saved points do.

## Y. Batch 2: live orientation wedge
- [ ] Open the map outdoors with a GPS fix. The blue wedge in front of your position is narrow (about 6° wide on a High compass accuracy) with a thin white line down its middle; the info panel shows "heading NNN°T ±N° (est.)" and the caveat line.
- [ ] Turn slowly in place: the wedge follows within a moment. Hold the phone upright (camera aimed ahead): the heading still follows the camera direction rather than jumping.
- [ ] Compare the wedge direction with a landmark you know (a road, a building). If it is off by more than the wedge's half-width, write down by how much; that is evidence about the compass, not about the map.
- [ ] Wave the phone in a figure-8 until the compass accuracy drops, then back: the wedge widens at low accuracy and narrows again.
- [ ] Layers: "Photo view cones (estimated viewing geometry)" still turns on and off; the cone length slider says it is display only.

## Z. Online basemap
- [ ] Map shows USGS topo with street and trail detail near Georgetown while connected.
- [ ] "Online aerial imagery" layer switches on and shows aerial photos.
- [ ] Airplane mode: map still opens, the online layer goes blank or shows recently viewed tiles, and the built-in map shows through. No error dialog.
- [ ] Both online layers off: no network traffic from the map.

## AA. Repeat Photo panel
- [ ] Start Repeat Photo: the HUD text block is replaced by plain directions (Turn left/right, Tilt up/down, Rotate, GPS distance and walking direction); numbers that are within 0.5 deg turn green and say "ok". The heading tape stays. The orange "Target: ..." line is not shown.
- [ ] A small "Repeat options" pill (about the size of the lens buttons) is the only other thing on the preview. Tapping it opens opacity, Hide/Show reference, Restore lens + zoom, Guide to spot and Exit repeat; tapping again closes them. Rotating the phone keeps the open or closed state.
- [ ] Exit repeat restores the normal HUD.

## AB. Lens row and Repeat options layout
- [ ] On a phone with two or more lenses the zoom readout (for example "1×") sits inside the same pill as Multi-Lens / 0.5x / 1.0x, and the whole group is centred.
- [ ] The "main 26 mm" label is no longer above the buttons. Settings > HUD > "Active lens name above the zoom buttons" brings it back.
- [ ] During Repeat Photo, "Repeat options" is a yellow, centred pill like the active lens button; it still opens and closes the options.

## AC. Position from several photos (NOT yet verified on a phone)
- [ ] Photo details > Feature: a feature with at least 2 photos taken from different spots shows "Estimate position from photos…". With fewer it says it needs 2 photos.
- [ ] The dialog shows the feature-size choice, a tick box per photo, an orange "default sensor assumptions" line, the position with ±, the 95% ellipse size, the budget (shared compass offset says more photos will not reduce it) and each photo's miss in degrees. It never says accurate, confirmed or verified.
- [ ] Un-ticking a photo recomputes at once. Two photos from one spot say they are one spot. Aiming photos that do not cross says why there is no estimate.
- [ ] Save, close and reopen the app: the estimate is still listed under the feature (Details shows the numbers).
- [ ] Map > Layers > "Reconciled positions (estimated from several photos)": magenta ellipse, lines from each photo spot to the fix, narrow wedges; turning the layer off hides all of it.
- [ ] Change one input photo (for example change its calibration offsets in photo details): the saved estimate says STALE and turns grey on the map; nothing is recomputed on its own.
- [ ] Take a new photo of the same feature: the estimate is not stale, it says "1 newer photo(s) are not part of it".
- [ ] Write down: how far the ellipse is from where the thing really is (a landmark you can stand at). That is evidence for the defaults, not for the map.

## AD. Feet and the pin magnifier (NOT yet verified on a phone)
- [ ] Settings > Units = Imperial: Photo details > Measure > Height shows the distance and camera height boxes in ft, and the result reads "Height ≈ N ft ±N ft (1σ, about 68%); metric N m ±N m". With Units = Metric it reads as before. Type 8.7 ft as the distance and compare with 2.65 m typed in metric: the heights agree.
- [ ] Size mode: the known size / distance boxes and the answers use the chosen unit and show the other one in brackets.
- [ ] Press and hold on the photo in Point / Size / Height mode: a round 4x magnifier appears above your finger with a cross in the middle; sliding moves it; lifting places the pin exactly under the cross. A quick tap still places a pin. Near the top edge the magnifier moves below your finger.
- [ ] The arrows under the photo move the highlighted pin by the step shown (1, 4 or 16 image pixels; the "step" button cycles). With two pins, "Pin 1 / Pin 2" picks which one moves. The measurement updates as the pin moves.
- [ ] Dragging on the photo no longer scrolls the page while a measure mode is on; scrolling from the area beside or below the photo still works. Turning the mode to Off gives normal scrolling again.

## AE. HUD colours (NOT yet verified on a phone)
- [ ] Settings > HUD colours lists six graphics (HUD text, Reticle and markers, Warnings, Level / on target, Horizon line, Marker pins). Each has a Default button and eight colour circles; the label shows the chosen colour. With nothing chosen the camera looks exactly as before.
- [ ] Pick yellow for HUD text: the text lines on the camera screen turn yellow at once. Pick cyan for Horizon line: the horizon and pitch ladder turn cyan (they still turn the Level colour when the phone is level).
- [ ] Reticle and markers also changes the heading-tape centre marker, the guide lines and the pins you place on a photo in the measure tools. Marker pins changes the diamonds on the tape for saved markers.
- [ ] Reset all to default puts every colour back. Restart the app: the choices are still there.
- [ ] Night mode on: everything stays red whatever was chosen; off again brings the choices back.
- [ ] Settings > Custom HUD styles > Edit (or copy a built-in): Text colour and Crosshair colour circles. Take a photo with that style: the _HUD.jpg copy uses them. Built-in styles keep white text and a yellow crosshair.

## AF. Audit repairs (NOT yet verified on a phone)
- [ ] Give a photo the title `=1+1`, export CSV and open it in Sheets or Excel: the cell shows `=1+1` as text, not `2`. Longitude (negative) is still a plain number.
- [ ] Import a KMZ whose ground-overlay image is larger than 4096 pixels on a side: the import message says it was reduced, and the overlay shows in the right place.
- [ ] Settings > Updates: check, then Install as before; switching channel after checking hides the Install button.

## AG. Heights from several photos (NOT yet verified on a phone)
- [ ] Position from several photos, with 3 photos of a feature whose height you know (a survey benchmark, a building with known elevation, a summit on the map): the dialog shows "Height above sea level ≈ … ±…" with a budget. Write down the shown value and the known value.
- [ ] Settings › Units imperial: the height leads with feet and keeps metres.
- [ ] Measure on photo › Height, top only (2 photos): take a photo of a tall top, walk 20 to 30 m straight toward it, take another. Tape or pace the distance. Tap the top in one photo, pick the other, tap the top there, type the distance. Compare with a known height (or the one-photo Height tool with a taped distance).
- [ ] Spots too close (2 m apart, far from the object): the tool refuses and says to walk further.
- [ ] Recalibrate the other photo: the saved top height on this photo shows STALE.

## AH. Survey PDF, photo screen and export menus (NOT yet verified on a phone)
- [ ] Gallery: long-press 3 photos, Export: the menu shows groups (Report, Photos, Map and GIS data, Backup) with Survey PDF first.
- [ ] Survey PDF of those 3 with a cover: Share to a PDF viewer. Cover, site plan, index and one sheet per photo; photos upright; numbers match each photo's detail screen. Print one sheet on Letter: nothing cut off.
- [ ] Photo screen: the top row is Back, Repeat photo, Export…, ⋮. Delete is only in ⋮ and still asks before deleting.
- [ ] Type a title, wait a second, press Back (both the on-screen Back and the phone's back gesture): reopen the photo and the title is there. The phone's back gesture returns to the gallery, not the camera.
- [ ] Type in Notes and leave straight away (within half a second): the note is still saved.
- [ ] Export… > More formats scrolls to the full export list at the bottom. Calibration offsets are folded away until tapped.

## AI. Survey displays (Classic / Camping / Engineering)
- [ ] Camera › More: the grid of tools (Tracks, Pins, Orbit, Night, Grid, Freeze, Timer, Flash, Torch, Note, Test) and a "Survey display" picker appear above the bottom row. Every tool still does what it did. Test opens as before. Does the grid cover too much of the picture?
- [ ] Pick Camping, then Engineering: panels, buttons, the shutter ring and the map controls change colour. Switch back to Classic: it looks the way it did before this change. Close and reopen the app: the choice is kept.
- [ ] Camping: a small compass with one arrow and the bearing sits under the heading tape on a tall phone. Hold the phone near metal or let the compass go stale: the arrow disappears and it says "Check bearing".
- [ ] Engineering: Azimuth, Tilt and Roll appear under the tape. Tilt and Roll show "—" when the sensor reading is stale, never 0.
- [ ] Night mode: panels turn dark red in all three displays. The shutter stays dim.
- [ ] 360 dp wide phone, large text (1.5x), landscape: every button reachable, shutter reachable, the picture centre clear.
- [ ] Map: back, search, layers, follow, north, marker, measure, profile and fit buttons show icons. A screen reader announces each by name. A long project name is cut with "…" and does not push Search or Layers off screen.
- [ ] Changing the display does not restart the camera or reset the map position.
