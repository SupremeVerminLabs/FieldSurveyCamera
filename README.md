# Field Survey Camera (Android)

A personal, fully offline Android camera for field survey work. Every photo is saved at full resolution as an untouched JPEG
together with a measurement record (position, **camera-axis** bearing, elevation angle, roll, timing and data-quality flags).
Inspired by the measurement functions of iOS Theodolite; built for a Galaxy S22+ on Android 16 (minSdk 31).

This project is independent: it is not affiliated with or endorsed by the developer of Theodolite, and uses none of its code, assets, name or branding. "Theodolite" appears only to describe what kind of tool this is.

> **Status honesty:** see `docs/FEATURE_STATUS.md` for exactly what has been verified and how. In short: the measurement logic
> (`:core`) is unit tested; the Android layer (`:app`) is built and smoke/instrumentation-tested on an emulator by CI, and the first build was run
> on the S22+ by the user. Most camera/sensor behaviour still needs the device checklist.

## Modules
* `core/` — pure Kotlin: pose maths, calibration, sensor history/timing, location policy, EXIF string/geometry helpers,
  record + JSON schema, exports (CSV/KML/GeoJSON), overlay layout, search/sort. Unit tested.
* `app/` — Android: CameraX capture, sensors, GPS, EXIF writing, storage, overlay renderer, Compose UI (camera, gallery, settings, diagnostics).

## Documentation
| file | contents |
|---|---|
| `docs/BUILDING.md` | build, signing, CI |
| `docs/SCHEMA.md` | the JSON sidecar and CSV columns |
| `docs/COORDINATE_CONVENTIONS.md` | axes, signs, bearing/elevation/roll definitions |
| `docs/FEATURE_STATUS.md` | feature matrix with verification level |
| `docs/KNOWN_LIMITATIONS.md` | what it does not do / cannot guarantee |
| `docs/TESTING.md` | automated tests and what they do not cover |
| `docs/DEVICE_CHECKLIST.md` | physical S22+ validation procedure |
| `docs/DEVELOPMENT_CHECKPOINT.md` | where development stands and how to resume |
| `OPUS_REVIEW.md` | open issues and questions for the review pass |
| `docs/OPUS_HANDOVER_PROMPT.md` | prompt for the next (Opus) session |

## Data safety in one paragraph
Photos and records are stored in the app's private folder (`files/captures`). They are removed if the app is uninstalled, and
updates only work if every build is signed with the same key. Use *Settings › Archive copy* (a folder you choose) and/or
export regularly. Exported photos carry their survey record inside the JPEG, and *Gallery › ⋮ › Import photos* brings them back. Nothing is ever uploaded anywhere.
