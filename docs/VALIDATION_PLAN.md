# Physical validation plan (short list for the phone)

Nothing here is marked validated until the person with the phone has done it and reported the result.
The full item list is `DEVICE_CHECKLIST.md` (section letters below). The in-app **Test mode** walks through the steps named in
brackets and produces a report you can share, so you do not have to write notes by hand.

## Do these first (about 45 minutes outdoors, in this order)
Each one gates later work, which is why they are first.

| # | Test | Where | What it unlocks |
|---|------|-------|-----------------|
| 1 | Compass bearing on a known landmark, portrait and both landscapes (`bearing_portrait`, `bearing_landscape`), then **Calibrate on a landmark** (`calibrate`) | Checklist B | Every claim about heading. The Sun heading check, the live orientation wedge and any multi-photo result depend on knowing the real offset and spread. |
| 2 | Level elevation and roll, horizon line across the full width (`level`, `horizon`) | C | Elevation and roll are used by every distance and height estimate. |
| 3 | Photo orientation and altitude (`orientation`, `altitude`) | E, F | Confirms saved photos and MSL altitude are right on your phone. |
| 4 | Offline map: airplane mode, import a known GeoTIFF/MBTiles/KMZ, check that positions match Google Earth, measure a known distance | R | The mapping and historical-georeferencing batches build on the existing map, so it has to be trusted first. |
| 5 | Update path: install a new CI build over the current one (Settings > Updates) | A, L | Confirms the release signing key is the same between builds. Photos survive only if this works. Export or archive photos first. |

## Height checks (new, about 15 minutes, checklist X)
Measure one object of known height with a typed distance and again with the camera-height method, and write down the true height. This is the first real evidence for the default uncertainty numbers. It does not depend on the compass.

## Can wait (does not block anything planned next)
Camera controls and lens items (J, S, T), Repeat Photo (O), HUD tracking and guide (U), tracks (Q), exports (H) and the rest of the guided test.

## What does NOT need your phone
Everything in Batch 0 apart from items 1 to 5 above, the Batch 1 items for magnetic-environment recording, location-source labelling and manual distance entry (they only record or label what the sensors already report; they make no accuracy claim), and design work for the Sun check. Anything that depends on the compass being right (Sun check shipping, orientation wedge accuracy, reconciliation) waits for item 1.

## How to report
Run Test mode, tap share on the report, and send it back with anything odd in your own words. A failed step is useful: it becomes a replay fixture.
For a real recording, Test mode's sensor log can be dropped into `core/src/test/resources/replay/` (see `TESTING.md`).
