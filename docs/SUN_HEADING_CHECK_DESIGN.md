# Sun-based heading check: design (not implemented)

Status: design only. It needs a decision from the person with the phone (see "Questions") and on-device trials before anything ships.

## Purpose
Give the person an independent, offline check of the compass: compare the heading the phone measures with the direction the Sun's shadow
must point, computed from GPS position and time. The Sun's position is calculated (`Celestial`, Meeus, errors far below a tenth of a degree),
so the check is limited by how well the person can aim, not by the reference.

## Safety rule (the reason for the indirect method)
The camera is **never** pointed at the Sun and the app never shows a "Sun aiming" mode. Looking at the Sun through a viewfinder can hurt eyes
and sensors. The reference is the **shadow of a vertical object on the ground**, which points directly away from the Sun.

## Method
1. Stand a straight object upright on level ground in direct sun (a hiking pole, a stick, a tent pole). A plumb line (string and a weight) held at arm's length also works.
2. In the existing calibrate flow (More > Calibrate), choose "Sun shadow". The app shows the Sun's calculated azimuth and elevation, the expected shadow direction (Sun azimuth + 180), and checks the conditions below.
3. Stand behind the object's base and aim the crosshair along the shadow, base to tip, holding steady for a few seconds. The camera will be looking down, so the elevation is negative; that is normal.
4. The app samples the raw true bearing exactly as the landmark calibration does, compares it with the expected shadow direction, and proposes a heading offset with a stated uncertainty. It is **never applied automatically**, same as the landmark proposal.

## What it reuses
* `Celestial.positions` for the Sun's azimuth and elevation (CALCULATED).
* `LandmarkCalibration` machinery for steadiness (sample count, spread), low-accuracy warning, and the "proposal, never auto-applied" contract. The expected bearing is the shadow direction; the uncertainty model is different (below).
* Time: GPS fix time when a fresh fix exists, otherwise the phone clock, and the source is shown. Position: the last fix, with its age shown.
* The magnetic-environment record (Batch 1) is stored with the result, so a strange offset can be tied to a disturbed field.

## Uncertainty (stated, not hidden)
The reference direction is essentially exact. The uncertainty of the proposed offset is dominated by:
| Source | Typical size | How handled |
|---|---|---|
| Aiming along a blurred shadow edge | 1 to 3 degrees | Fixed floor on the stated uncertainty; shorter shadows are worse |
| Ground not level | can exceed 10 degrees | Person confirms "ground is level"; refused at high Sun elevation where a slope matters least is not the same as safe, so the warning stays |
| Object not vertical | 1 to 5 degrees | Plumb line option; stated in the notes |
| Phone steadiness | measured spread | Reported, same limit as landmark calibration |
| Sun elevation | refused below 10 degrees (long, blurred shadows, refraction) and above 70 degrees (very short shadows) | Hard refusal with the reason |
| Clock / position error | negligible (a 1 km error is about 0.01 degrees) | Shown, not added |

A single check cannot tell a steady compass offset from local magnetic disturbance at that spot. The result says so. Repeating the check at two or
three places is the honest way to separate them, and the proposal screen offers to compare with earlier checks rather than averaging them silently.

## Refusal conditions
No fix or a fix older than a few minutes; no usable time source; Sun below 10 degrees or above 70 degrees; the camera aimed within about 10 degrees of the horizon (not looking along a ground shadow); bearing marked ESTIMATED (near vertical); spread above the steadiness limit.

## Wording rules
Results are labelled "proposed offset (calculated from the Sun)". A small offset is not described as proof of a good compass. The magnetic-field line is shown beside it with the standing caveat that a normal field strength does not prove the compass is accurate.

## Tests that can be written before the phone
Synthetic Sun positions for known place and time; shadow-direction arithmetic across the 0/360 wrap; each refusal; uncertainty floors; steady versus unsteady samples; JSON of the saved result. These can use the replay harness fixtures.

## Needs the phone (cannot be settled by tests)
Whether a person can hold the aim steadier than the stated floor; whether the camera-looking-down geometry changes the heading noise; whether results agree between two phones; whether the plumb-line method is practical. Plan: validation checklist item 1 first (landmark calibration), then 3 to 5 shadow checks at known-good sites, compared with the landmark result.

## Questions for you
1. Is a hiking pole or plumb line something you will really carry? If you would rather use a fixed object (a flagpole, a building edge), I can add "known vertical edge" as the alternative.
2. Should a saved check be stored in the project/photo record (provenance) or only shown on screen? My suggestion: stored in the app's settings log, not in photo sidecars, because it is a property of the phone, not of a photo.
