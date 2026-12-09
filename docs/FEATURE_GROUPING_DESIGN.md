# Many photos of one feature: design (not implemented)

Status: approved (one feature per photo; a visit is the calendar day). Implemented so far: core model and tests, features store, assign/edit from photo details, gallery multi-select "Feature…". Not yet: map display and long-press create, ZIP inclusion of features.json, KMZ/CSV changes (export compatibility needs your say-so).

## The need
Sites, mines and structures photographed many times over years: dozens of photos per feature, across visits, with notes, coordinates,
measurements, links to historical records, and repeat observations over time. Not a GIS and not a form builder.

## What the app already has (reused, not replaced)
| Existing | Used for |
|---|---|
| `user.project` (one text per photo, from Settings) | A whole site or study. Stays the top level. |
| `user.tags`, `user.group` (guided orbit id) | Quick labels and one orbit set. `group` is for a single guided set, so it is **not** reused for features. |
| `repeat_of` link (Repeat Photo) | Pairs a repeat with its reference photo; kept, and used to order repeat observations. |
| Markers (`markers.json`: id, name, position, note, source, tag) and map long-press / marker sheet | A feature already looks like a marker with a name, a position and a note. |
| Photo timestamps, position, bearing, measurements, target estimates in each sidecar | The per-photo facts. A feature never copies them; it points to the photos. |
| Gallery multi-select, photo detail tools, map contextual menus | Where the actions live. No new top-level screen. |

## Recommended lightweight design
**A feature is a small record plus a reference stored on each photo.** No database.

1. `features.json` in app storage, same pattern and safety as `markers.json` (atomic write, tolerant read, diagnostics on failure). Each feature:
   `id` (persistent, never reused), `name`, `description`, `project` (optional), `latitude/longitude/altitude` (optional, user-placed or taken from a photo), `created`, `notes`,
   and a short list of **historical references** (free text and optional link, for example "Sheet 3, 1898 plat").
2. One optional key in each photo sidecar: `user.feature_id`, plus `user.feature_name` as a snapshot of the name when assigned. If `features.json` is ever lost, every photo still says which feature it belonged to and what it was called, so the grouping can be rebuilt. (The sidecar stays the source of truth, as for everything else.)
3. Everything else is **derived at read time** and never stored twice: the photo list (all sidecars with that id), observation dates and visit grouping (photos on the same local day), measurements (read from each photo), and repeat-over-time order (by date, with `repeat_of` pairs shown side by side).
4. A feature can optionally be shown as a marker on the map, reusing the marker drawing. A marker is not required to exist.

## Where the actions would live (no new top-level destination)
* Photo detail: "Assign to feature" (pick one or create one).
* Gallery multi-select: "Group into feature".
* Map: long-press > "New feature here"; tap a feature marker > its sheet (photos by date, notes, references, "Open before/after" later).
* Feature detail is a sheet reached from those three places, not a new screen in the main navigation.

## Compatibility and risk
* Additive: two optional sidecar keys and one new file. Older app versions ignore the keys; older photos have no feature. Nothing existing changes.
* ZIP/KMZ/CSV exports: unchanged in the first version. A follow-up can add a feature folder in KMZ and a feature column in the CSV once you confirm how you want it (that is an export-compatibility decision, so it needs your say-so).
* Deleting a feature never deletes photos; it clears the reference. Renaming updates `features.json` only; photo snapshots keep the name used at assignment (shown as history), so old exports stay truthful.
* Backup: `features.json` should be added to the existing ZIP bundle so it travels with the photos.

## Alternatives considered
* **Reuse the marker store directly** (a feature is a marker with a `feature` source). Smallest change, but markers have no description or reference list, and their id is regenerated on import, which breaks persistence. Not recommended unless you want zero new files.
* **Reuse `user.group`**. Would collide with orbit sets and is a single string with no metadata. Rejected.
* **A real database (SQLite/Room)**. Powerful, but a new storage architecture and not authorised; the sidecar-plus-small-file design covers the stated need.

## Questions for you
1. Is the recommended design (small `features.json` plus `feature_id` in each photo) acceptable as the first step?
2. Should one photo be allowed in more than one feature (for example a wide shot showing two structures)? My suggestion: one feature per photo to start; a photo can carry tags for the rest.
3. Is "visit" just the calendar day of the photos, or do you want to name visits ("2026 spring survey") yourself?

## Suggested build order after your answers (each its own PR)
1. Core: feature model, JSON, sidecar key, derivation functions, tests (Sonnet, medium).
2. App: store, assign from photo detail and gallery, feature sheet (Sonnet, medium).
3. Map: show features, long-press create (Sonnet, medium).
4. Exports and ZIP inclusion (after your export decision).
