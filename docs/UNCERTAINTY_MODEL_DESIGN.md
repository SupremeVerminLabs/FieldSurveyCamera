# Uncertainty model: multi-photo reconciliation and photographic height (design; core implemented)

Status: design for Batch 5. Nothing here is implemented. The structure can be built and tested now. The **numbers** it needs (how big the
compass offset is, how much of it is shared between photos) come from the phone validation in `VALIDATION_PLAN.md`. Until then the app must
say that it is using default assumptions.

Scope:
* **Reconciliation**: combine two or more photos of the same feature, taken from different spots, into one estimated position (and later a
  height above sea level), with an honest uncertainty.
* **Photographic height**: the height of an object (tree, headframe, wall) from a photo. **H1** taps the base and the top in one photo and uses
  a distance from a stated source. **H2** uses the top only, seen from two spots on a line (deferred, see section 5.3).

## 0. Decisions in one page
1. Every error is assigned to a **sharing group**: per sample, per photo, per station, per session, per device, per region. Errors in the same
   group are fully correlated; errors in different groups are independent. This replaces today's "one sigma per photo" model.
2. The compass error is split into a **random part** (differs photo to photo) and a **shared offset** (the same for every photo from one
   phone and calibration). More photos shrink the random part only. The shared offset is carried through to the result explicitly and
   **never averaged away**.
3. Neither "all errors independent" nor "all errors shared" is a safe simplification. Depending on geometry, either one can understate the
   error (section 3.3), so both parts are always computed.
4. Estimation uses weighted least squares on the random part, then pushes the **full** covariance (random plus every shared group) through
   the estimator. Agreement between photos is tested, but a good fit is never presented as evidence that the compass is right.
5. Height from one photo (H1) is mostly **compass-free**: pitch and roll errors largely cancel between base and top in the same photo. Its
   accuracy is set by the distance, and its weak point is the distance source. The ground-plane distance is very sensitive to an elevation
   offset (section 5.2).
6. Results are refused only when no meaningful number exists: the geometry is too weak, the uncertainty cannot be stated, or the inputs are
   invalid. Otherwise the result is shown with its full uncertainty and the reasons.
7. Uncertainty is shown as a **budget** that says which parts more photos can and cannot reduce, plus an ellipse on the map. The confidence
   level is always labelled.
8. A multi-photo result is stored on the **feature** (features.json) with a full snapshot of its inputs and the model parameters. A height
   result is stored in the photo's sidecar. Both are ESTIMATED, never overwrite measurements, and become stale when any input photo is
   recalibrated or edited.
9. **Prerequisite**: each photo must record the phone model and the lens, otherwise shared offsets cannot be grouped (section 9).

## 1. What the code does today (and why it is not enough for multiple photos)
| Place | Current behaviour | Gap for this batch |
|---|---|---|
| `TargetEstimator.observationOf` | Bearing sigma from Android's accuracy label: High 3°, Medium 7°, Low 15°, else 30°. Elevation sigma fixed at 0.5°. | One number per photo. These are unvalidated defaults, and the accuracy label is known not to track magnetic bias, so it can report High while the reading is biased. |
| `combine()` | Range error, cross-range (range × bearing sigma) and position sigma added in quadrature. 10 m is used when the position accuracy is unknown. | A circle hides the shape: along-range and cross-range errors usually differ by an order of magnitude. The 10 m default is not labelled as an assumption. |
| `triangulate()` | Two bearings. Error = rss(range × σ) / sin(angle) + the larger position sigma. | Treats the two compass errors as independent. For two photos from one phone this is the wrong structure, and section 3.3 shows it can be wrong in either direction. With two lines there is no check: they always intersect. |
| `LandmarkCalibration` | The offset's uncertainty comes from position error alone. The spread produces a warning. | One landmark measures the offset at one place and time. That includes any local disturbance at that spot, and it says nothing about how stable the offset is. |
| Recalibration rule | Recalibrating drops the photo's target estimate and tapped points. | Must extend to results that used this photo as one input among several. |

## 2. Error sources
Sizes marked *assumption* are placeholders to be replaced by measured values from validation. They are not facts about this phone.

| # | Source | Affects | Typical size | Shared across | Averages with more photos? | Where the number comes from |
|---|---|---|---|---|---|---|
| E1 | Sensor jitter during the hold | bearing, elevation, roll | ~0.1–0.5° | sample | yes, already averaged within a photo | measured: spread over the hold |
| E2 | Hand motion at the shutter × timing uncertainty | bearing, elevation | angular rate × `timing_uncertainty_ms` | photo | yes | measured per photo (timing is recorded) |
| E3 | Compass random part (fusion noise, small field changes) | bearing | *assumption* 1–2° | photo | yes | repeated landmark checks (section 9) |
| E4 | Compass **device offset** (hard-iron in phone or case, sensor mounting) | bearing | *assumption* 0–10°+ uncalibrated; after calibration, the calibration's own uncertainty | device + calibration epoch | **no** | landmark calibration; its residual uncertainty becomes this term |
| E5 | **Local magnetic disturbance** (vehicle, fence, rebar, **mineralised ground and mine workings**) | bearing | 0 to tens of degrees, unknown | station (a spot, within minutes) | only across well-separated stations, never within one station | magnetic environment record (band = flag only); repeated checks at several sites |
| E6 | Declination model error, including regional crustal anomalies | true bearing | a fraction of a degree in most places, more over magnetic ground | region | **no** | model source is recorded; size is an assumption |
| E7 | Elevation zero offset (accelerometer bias, mounting) | elevation | *assumption* 0.1–0.5° | device + calibration epoch | **no** | level test (validation item 2) |
| E8 | Roll offset | tapped-point directions away from the image centre | *assumption* 0.1–0.5° | device + calibration epoch | no | level test |
| E9 | Field-of-view scale error (focal-length model) | angular size between taps; off-centre tap directions | *assumption* 1–3% | device + lens + zoom | no | FOV wall test (outstanding) |
| E10 | Lens distortion left after the phone's correction | taps near the image edges | small at the centre, grows outward | device + lens | no | unknown; warn at edges |
| E11 | Tap placement | tapped-point direction | ~1–3 pixels → angle via FOV | tap | yes | computed from image size and FOV |
| E12 | GPS horizontal position | station position | the receiver's own estimate (`horizontal_accuracy_m`), often optimistic under trees and in canyons | station + session; correlated over minutes, roughly independent between visits | between visits only | recorded per photo, labelled as the receiver's estimate |
| E13 | GPS / MSL altitude | station height | ~1.5–2× horizontal | station + session | between visits only | recorded |
| E14 | **Aiming at a different part of the feature** from each station (corner vs. face, trunk vs. crown) | effective bearing | half the feature's visible width at that range | station | yes, but it often dominates | user-entered feature size (default: point-like, stated) |
| E15 | Refraction coefficient (k = 0.13 assumed) | long-range elevation and height | matters beyond ~1 km | region and time of day | no | assumption, shown for long ranges |
| E16 | Camera height above ground | ground-plane distance, terrain method | user-entered; ±0.1 m *assumption* | session | no | user |
| E17 | Model assumptions (flat ground, top vertically above base, terrain model accuracy) | distance and height | can exceed every sensor error | per measurement | no | stated as assumptions, never quantified silently |

## 3. Correlation structure
### 3.1 The model
Each observation's error is written as a random part plus a sum of shared offsets:

    error_i = random_i + Σ_g  (sensitivity of observation i to group g) × offset_g

`random_i` is independent between observations. Each group g (one phone's compass offset, one station's local disturbance, one region's
declination error, ...) has one unknown offset with a stated sigma, which all of its members feel. The covariance of the observations is
therefore a diagonal matrix plus one rank-one term per group:

    Σ = D_random + Σ_g  σ_g² · s_g s_gᵀ

This is cheap to compute, easy to test, and makes every correlation an explicit, named decision rather than a hidden one.

### 3.2 What follows from it
* **More photos reduce only the random part.** In the worked example below, going from 2 to 10 stations over the same 300 m shrinks the
  random part from 34 m to 23 m. The shift caused by a 3° shared offset stays at about 27 m.
* **Agreement proves nothing about the shared offset.** A common rotation of every bearing leaves the residuals unchanged, so a perfectly
  consistent set of bearings can still be off by the full shared offset. The result must say so, in the same spirit as the magnetic caveat.
* **Two photos give no check at all.** Two lines always intersect. With N = 2 bearings there are zero spare observations, so nothing in the
  result can show that either photo was wrong.
* **Several photos from one spot are not several stations.** They share the station position (E12), any local disturbance (E5) and the aiming
  offset (E14). They improve only E1 to E3.
* **Differences inside one photo cancel shared angle offsets.** Base and top tapped in the same photo feel the same pitch offset, and to first
  order the same roll offset when they are vertically aligned. This makes photographic height largely compass-free and pitch-insensitive
  (section 5).

### 3.3 Why neither simplification is safe
Worked example (computed by `tools/uncertainty_examples.py`): target 500 m away, compass random part 1.5°, shared offset 3° (illustrative values only).

| Geometry | Random part, 1σ semi-major | Shift from a 3° shared offset |
|---|---|---|
| 2 stations 300 m apart, side by side | 33.6 m | 28.5 m |
| 5 stations over the same 300 m | 29.7 m | 27.3 m |
| 10 stations over the same 300 m | 23.0 m | 27.1 m |
| 2 stations at a 90° crossing angle | 13.1 m | 37.0 m |

At a good crossing angle the random part is small, but the shared offset moves the answer almost three times as far. Treating everything as
independent understates the error badly there. In other geometries, treating everything as shared overstates it. When every bearing rotates by
the same angle, the angle between the lines at the target is unchanged, so the intersection slides along the circle through the stations and
the true target. How far it slides depends on the geometry, which is why the model computes it instead of assuming it.

## 4. Reconciliation method
### 4.1 Inputs
Each observation needs: station position with its accuracy and status, the corrected **true** bearing (status MEASURED, not stale), elevation,
compass accuracy label, magnetic environment, timing uncertainty, phone and lens identity, calibration epoch, and the feature size the user
chose (E14).

### 4.2 Horizontal position
* Work in a local east/north plane centred on the stations' mean position. The existing local WGS84 approximation is fine to tens of km.
* Model: bearing_i = atan2(xE − xi, yN − yi). Unknowns: the target (xE, yN).
* Per-observation random variance: E1 + E2 + E3 + (station position perpendicular to the line of sight ÷ range)² + (feature half-width ÷ range)².
  Position and aiming are mapped to angles at the current range estimate and iterated.
* Solve by Gauss-Newton weighted least squares, starting from the best-conditioned pair's intersection. Stop after a fixed number of
  iterations; failing to converge is a refusal, not a guess.
* Covariance of the result: with A = (JᵀWJ)⁻¹JᵀW (the estimator's linear map) and Σ the full covariance from 3.1,

      Cov(target) = A Σ Aᵀ  =  A D_random Aᵀ  +  Σ_g σ_g² (A s_g)(A s_g)ᵀ

  Each term is kept separately, which gives the budget in section 7 directly. `A s_g` is also the deterministic shift caused by a +1σ offset
  of group g, so it can be drawn as an arrow.
* Weights use the random part only. The shared groups still enter the covariance through A Σ Aᵀ, so the stated uncertainty is valid for this
  estimator. Full generalised least squares is a possible later refinement, not a requirement.

### 4.3 Consistency check (N ≥ 3)
* Normalised residual per photo: (measured − fitted bearing) ÷ its random sigma. Overall statistic: χ² with N − 2 degrees of freedom.
* If χ² exceeds the 99% point, the photos disagree more than the model allows. The result is still shown, but labelled "photos disagree", the
  random part is inflated by √(χ²/dof), and the photos with the largest residuals are named. Nothing is dropped automatically.
* The user can exclude a photo. The exclusion and its reason are stored with the result.
* With N = 2 the check is impossible and the result says so.

### 4.4 Height of the reconciled target (optional second stage)
Once the horizontal position is fixed, each photo gives a height: station MSL + range × tan(elevation) + curvature − refraction. The
elevation zero offset (E7) is shared across one phone, and the range error comes from 4.2 (correlated with the compass terms). Combine with
the same A Σ Aᵀ machinery, treating range as derived. Defer until 4.2 has been validated.

## 5. Photographic height
### 5.1 H1: base and top in one photo
H = D × (tan e_top − tan e_base), where e is the elevation of each tapped point (through `ViewGeometry.forRecord`), and D is the horizontal
distance to the object from one of these sources, which must be shown:

| Distance source | Compass involved? | Main error |
|---|---|---|
| User-entered (rangefinder, tape, map) | no | the user's stated ± (not given = stated as such) |
| Ground plane (camera height ÷ tan(depression to the base)) | no | elevation offset and slope of the ground (section 5.2) |
| Reconciled or triangulated position of the feature | **yes** | carries the shared compass offset |
| Terrain ray to the base | yes (bearing selects the terrain) | terrain model plus compass |

Height error terms, all carried separately in the budget: distance (σH/H ≈ σD/D), tap placement (E11), FOV scale (E9: the angular span
scales directly), pitch and roll offsets (cancel to first order in the same photo, but not their second-order tan terms), and lean (E17).

### 5.2 Worked example (computed by `tools/uncertainty_examples.py`): camera 1.6 m above level ground, base 5° below the horizon, top 20° above
| Change | Height |
|---|---|
| Nominal (ground-plane distance 18.3 m) | 8.26 m |
| Elevation offset +0.5°, distance user-entered (fixed) | 8.28 m (+0.2%) |
| Elevation offset +0.5°, distance from ground plane | 9.20 m (**+11%**) |
| Camera height entered 0.1 m too high | 8.77 m (+6%) |
| FOV 2% too wide | 8.44 m (+2%) |
| Top actually 1 m closer to you than the base | measured value is 0.36 m (4%) too tall |

Consequence: with a user-entered distance the height is nearly insensitive to pitch offset. With the ground-plane distance, a shallow
depression to the base makes the result very sensitive to elevation offset and camera height. That sensitivity has to show up in the budget
and in the refusal rules (relative distance error, not a fixed angle).

### 5.3 H2: top only, from two spots on a line (deferred)
H_above_eye = b ÷ (cot e1 − cot e2), with stations b apart on a line toward the object. It is useful when the base is hidden. It is poorly
conditioned when e1 ≈ e2. The baseline must be user-entered, because a GPS baseline of a few tens of metres has an error comparable to its
length. It also needs the two stations at the same height or a stated height difference. The compass is used only to check that both
bearings lie on one line. Build only after H1 has been validated.

## 6. When to refuse
Principle: **refuse only when no meaningful number exists.** A large but well-defined uncertainty is shown, not hidden. Thresholds are named
parameters with initial values, recorded with each result so later changes are visible.

### 6.1 Reconciliation
| Condition | Response |
|---|---|
| Fewer than 2 usable photos after exclusions | refuse, listing why each photo was unusable |
| Bearing not MEASURED (near vertical), orientation STALE, no true bearing (no declination), or no position | photo unusable (reason shown) |
| Location LAST_KNOWN | unusable by default; the user can include it, flagged |
| Magnetic band ABNORMAL | unusable by default; the user can include it, flagged. CHECK_NEARBY: included and flagged. The band never adds a numeric inflation, because it does not measure the offset |
| All photos from one station (stations within max(10 m, 2 × the larger position sigma)) | refuse: "one spot gives a direction, not a position" |
| Largest crossing angle between any two lines < 10° | refuse: geometry too weak |
| Solution behind any included station | refuse for that set; name the photo |
| Gauss-Newton does not converge, or a ±1σ change of any single input moves the solution by more than half the median range | refuse: uncertainty cannot be stated reliably (the linear model does not hold) |
| Solution further than 50 km (existing MAX_RANGE_M) | refuse |
| Photos from different phones whose identity is unknown | allowed only after the device prerequisite (section 9); until then, assume one shared device group and say so |

### 6.2 Height (H1)
| Condition | Response |
|---|---|
| No recorded FOV, no measured elevation, orientation STALE | refuse |
| A tap within 10° of straight up or down (roll undefined) | refuse |
| Angular span between taps below 5× the tap uncertainty | refuse: too small to measure |
| No distance source | refuse, offering the sources |
| Ground-plane source and σD/D > 25% (shallow depression to the base) | refuse, suggesting a user-entered distance |
| Distance from reconciliation that is itself flagged "photos disagree" | allowed, flagged on the height |
| Taps in the outer 15% of the image | allowed, with a distortion warning |
| Relative 1σ height error > 50% | show, labelled "rough" |

## 7. How uncertainty is shown
* **Confidence level is always labelled.** Text uses 1σ, written as "±9 m (1σ, about 68%)", matching existing estimates. The map ellipse is
  drawn at 95% and labelled "95%". Only the level that was used is ever written.
* **Budget, not just a total.** Example: "Position ±38 m (1σ). Shared compass offset 31 m (more photos will not reduce this). Random
  compass and aiming 18 m. GPS 9 m." The budget is the main tool for telling the user what would help: another station, a calibration, or
  a measured distance.
* **Map**: one ellipse for the total, plus each station's line with its ±σ wedge (existing `MapFeatures` wedges). Optionally, an arrow for
  the shift a +1σ shared offset would cause. No second, smaller "random-only" ellipse, because it would be read as the answer.
* **Per photo**: its residual in plain words ("misses the combined fix by 4.2°, expected ±1.5°") and whether it was excluded, and by whom.
* **Assumptions banner**: while any sigma is a default rather than a measured value, the result shows "uncertainty uses default sensor
  assumptions, not validated on this phone".
* **Rounding**: show the value with about two significant figures of its uncertainty, never more digits than the uncertainty supports.
* **Labels**: results are ESTIMATED. Inputs keep their own labels (MEASURED angle, USER-ENTERED distance, CALCULATED declination).
* **Wording rules**: never "accurate", "confirmed" or "verified" for a reconciled position. Never imply that consistent photos mean a good
  compass. A height lists its assumptions ("ground level between you and the base", "top above the base").

## 8. What must be preserved
Results never overwrite measurements. Inputs are snapshotted, so a result can be checked or recomputed years later even if the photos are
edited.

### 8.1 Reconciliation result (stored in features.json under the feature, `estimates[]`)
* `kind`, `model_version` (e.g. `umodel-1`), `computed_utc_iso`, `app_version`.
* Result: lat/lon (and later MSL), full 2×2 covariance in metres (east/north), the budget by group, the confidence-level convention,
  χ² and degrees of freedom, inflation factor, and flags (disagree, defaults used, last-known included, abnormal field included).
* `inputs[]`, one per photo: `capture_id`, filename, station lat/lon/MSL with accuracy and status, raw and corrected bearing / elevation / roll,
  the calibration offsets used and the calibration epoch, declination and its source, accuracy label, magnetic environment, timing
  uncertainty, phone model and lens identity, the sigmas assigned to it by group, its residual, and `included` with any exclusion reason
  and who excluded it (user or rule).
* `parameters`: every sigma and threshold used, each marked `default` or `measured` with its source (for example a landmark-check id and date),
  the grouping rules applied, and the feature size chosen.
* **Staleness**: when any input photo's corrected values, position or calibration differ from its snapshot, the result is marked stale and
  shown as such. It is never silently recomputed. This extends the recalibration rule to multi-photo results.

### 8.2 Height result (stored in the photo sidecar, a new optional `height_estimates[]`)
* Tap positions (u, v) for base and top, the elevations derived from them, FOV and focal length used, the distance source with its value
  and ±, the camera height (ground-plane), the result with its budget, assumptions, flags, model version and parameters.
* Dropped on recalibration, as tapped points are today.

### 8.3 Compatibility
Additive and optional. No `schema_version` bump. Older readers ignore the new keys. Exports are unchanged until a separate decision.

## 9. Prerequisites (small, Sonnet-level, before any Batch 5 code)
**Status: implemented** in `Provenance.kt` (`DeviceInfo`, `CalibrationEpoch`, `BearingSigma`), `LandmarkCheckLog.kt` and the capture pipeline. H1 height (section 5.1) is implemented in `PhotoHeight.kt`; its parameters are the section 6.2 thresholds plus the default sigmas listed in `HeightParameters`, recorded with every result.

1. **Phone and lens identity in each sidecar**: manufacturer, model, camera id and lens label at capture. Without it, photos from the S22+,
   the S20 FE and a cousin's phone cannot be put into separate offset groups.
2. **Calibration epoch**: an id that changes whenever the heading offset changes. It defines the E4/E7/E8 groups. Today only the offsets
   are stored.
3. **Landmark check log**: keep every landmark calibration result (time, place, offset, uncertainty, magnetic environment), not only the
   applied offset. Several checks at different places estimate the shared offset (their mean) and its stability, and their scatter
   estimates the local-disturbance term E5. This is how the defaults become measured values.
4. **Split the bearing sigma** in code into random and shared parts, keeping the current single-photo behaviour numerically unchanged until
   measured values exist. The replay goldens enforce this.

## 10. Testing the model itself
* Unit tests for each formula, each refusal and each budget term, built from synthetic geometry with known truth (same style as `TargetTest`).
* **Coverage test (the important one)**: simulate thousands of photo sets from the stated error model, including shared offsets, with a fixed
  seed. Check that about 68% / 95% of the simulated solutions fall inside the stated 1σ / 95% regions. This tests that the uncertainty is
  honest, not only that the code runs. It is repeated for the side-by-side, crossing and same-station geometries.
* **Non-shrinking test**: adding photos that share one offset must not reduce the shared-offset term.
* **No-check test**: N = 2 must always report "no consistency check possible".
* **Replay goldens**: add reconciliation and height fixtures to `core/src/test/resources/replay/` so later changes cannot silently change
  validated results.
* Mutation checks: drop a shared term, treat a station duplicate as a new station, use the wrong confidence multiplier. Each must fail a test.

## 11. Build order and model
1. Prerequisites in section 9 (Sonnet, medium).
2. H1 height with user-entered and ground-plane distances. This is the most useful and least compass-dependent piece (Sonnet, medium).
3. Reconciliation core with covariance, budget, refusal and coverage tests (Sonnet, medium, working from this document). Switch to Opus only
   if the coverage test fails in a way that needs the model redesigned.
4. Map display of ellipse, wedges and residuals.
5. Feature-level storage and staleness.
6. Height of the reconciled target (4.4), then H2 (5.3).

After phone validation item 1 (landmark bearings, ideally at 3 or more sites), replace the default sigmas with measured ones. Until then
every result carries the defaults banner.

### 11.1 Status of step 3 (reconciliation core)
Implemented in `core/.../Reconcile.kt` with `ReconcileTest`. Wired into the app in steps 4 and 5 (see 11.2). What was built, and where it differs from the text above:
* Groups: per photo (compass random), per station (GPS east, GPS north, aiming, local disturbance), per phone + calibration epoch (compass
  offset; the group's sigma is the largest of its members'), one region group (declination). Defaults: local disturbance 1.0°, declination
  0.3°, GPS 10 m when unknown (flagged). All are recorded with the result.
* Weights use everything that differs between stations (random, GPS, aiming, local); shared rotations are left out of the weights and carried
  through A Σ Aᵀ only, as in 4.2.
* **Change from 4.3:** the consistency check tests the residuals against their full covariance (I − JA) Σ (I − JA)ᵀ, using a pseudo-inverse,
  with the degrees of freedom set by its rank. Normalising by the random sigma alone flagged "photos disagree" whenever two phones with
  different compass offsets were combined, which then inflated the uncertainty: the coverage test showed 56% of fixes inside the stated
  1σ region where 39% belong. With the full covariance it matches. Per-photo "expected ±" uses the residual's own sigma.
* The "behind the camera" check is done on the best-crossing pair before solving, and on every photo after.
* Coverage tests (1500 simulated sets each, fixed seeds, also re-run on two other seeds): 90° crossing with one phone, and four stations with
  two phones, a duplicate spot and a small-structure feature. Mutation checks (drop the shared term, count a duplicate spot as a new station,
  wrong 95% multiplier) each fail a test.
* Not done yet: replay goldens for reconciliation (add when the app path exists), timing-based hand-motion term (E2; covered by the default
  random part), height of the reconciled target (4.4).

### 11.2 Status of steps 4 and 5 (map display, feature storage)
Implemented, not device-verified. `StoredReconcile` / `ReconcileJson` (core/.../ReconcileStore.kt) save the result with a full snapshot of every input
(position, accuracy, corrected true bearing, sigmas, phone and calibration epoch, residual, exclusion and who made it) and the user's overrides,
under the feature as `estimates[]` in features.json (key written only when present, so older files are unchanged; unreadable entries are skipped).
`ReconcileStale.check` rebuilds each input from today's record and compares it with the snapshot: a photo that is gone, moved, re-calibrated,
changed in accuracy or bearing, or that became usable or unusable makes the result STALE; photos added later are counted only. The map layer
"Reconciled positions" draws the 95% ellipse, a line and ±1σ wedge per photo used (amber dashed line when a photo misses by more than twice
its expected amount), grey dashed lines for photos left out, and the fix as a hollow ring; stale results are grey. Exports are unchanged.
Not done: replay goldens (need real captures).

### 11.3 Status of step 6 (height of the reconciled target, H2)
Implemented, not device-verified.
* **4.4** (`Reconcile.heightStage`): each usable photo with a MEASURED elevation and a GPS sea-level altitude gives station MSL + range ×
  tan(elevation) + range² × (1 − k)/2R (k = 0.13). The photos are combined by a weighted mean. Every term is kept: random elevation per photo
  (default 0.2°), elevation zero offset per phone and calibration (default 0.5°, not reduced by more photos), GPS altitude per spot (the
  receiver's vertical accuracy, or 2 × its horizontal accuracy, flagged), and every term of the horizontal fix pushed through the fix's
  linear map A. A GPS error also moves its own station, so it changes the range directly too. A test checks the linear compass term against
  a central difference of re-solved fixes (within 5%). Because the fix moves on a curve when every bearing rotates, ±1σ of a shared compass
  offset can move the height unevenly; the fix is re-solved at both sides and the result says so when the two sides differ by more than a
  quarter. Photos aimed within 10° of vertical are left out. A photo whose height misses by more than 3 expected sigmas is named. Stored
  with the saved estimate (`height`, or `height_note` saying why there is none); the elevation and altitude of each input are snapshotted
  and change the stale check only for estimates that have a height, so estimates saved before this change do not turn stale.
* **5.3** (`TwoSpotHeight.kt`): H2 as designed, plus a stated height difference Δ between the spots (nearer camera higher by Δ):
  D = (b·tan e_far − Δ)/(tan e_near − tan e_far), height above the nearer lens = D·tan e_near, plus an optional camera height for a height
  above the ground at the nearer spot. Which photo is nearer is taken from the steeper angle. Refused when the two angles differ by less than
  3 × the uncertainty of their difference (taps and random elevation), or when a one-sigma change of any input makes the lines stop meeting.
  Elevation, roll and field-of-view offsets are one shared term when both photos are from the same phone and calibration (or lens), and two
  separate terms otherwise (flagged). The compass is used only to warn when the photos point more than 10° apart. Stored on the photo where
  it was made (`two_spot_height_estimates`), dropped when that photo is recalibrated, and shown STALE when the other photo changes.

Defaults taken for section 12 while the questions are open: (1) photos from different phones are allowed and get separate compass-offset
groups; photos with no recorded phone share one group and are flagged. (2) Feature size is a three-way choice (point 0.5 m, small structure
5 m, large area 25 m wide); a typed width can be added later without changing the model. (3) Does not affect reconciliation.

## 12. Questions for you
1. Shall photos from different phones be allowed in one reconciliation? The model handles it once phone identity is recorded. Before that,
   the safe rule is one phone per reconciliation.
2. Feature size for aiming error: is a three-way choice (point-like / small structure / large area) enough, or do you want to type a width?
3. For heights, which distance source will you use most: a laser rangefinder, a tape, or the map? That decides whether H1 needs the
   ground-plane path at all in the first version.
