# Handover: offline map branch (feature/offline-map)

Base: PR #5 (tracks) + PR #4 (demo layers) merged in. Design: docs/OFFLINE_MAP_DESIGN.md.

## Done and CI-verified (commit "Core: UTM/Web Mercator...")
core: MapGeo.kt (Web Mercator, Krüger TM, Crs), GeoTiff.kt (reader + LZW), Terrain.kt (CompositeTerrain, 6 renderers, profiles) with tests and real-encoder fixtures in test/resources/geotiff. Core tests passed.

## Written but NOT yet compiled (needs CI; fix compile errors first)
- core: VectorImport.kt + VectorImportTest, MapFeatures.kt (MapHeading, GeoJSON builders) + MapFeaturesTest
- app/map: DatasetStore, LocalTileServer (OkHttp interceptor, https://fsc.local), MapLayers (MapLayerStore), MapStyle (style JSON)
- app/ui: MapScreen (MapLibre 13.8.0), OfflineDataScreen
- wiring: libs.versions.toml (maplibre, okhttp), app/build.gradle.kts deps, AppContainer (datasets, tileServer, mapLayers, openPhotoRequest, `val app`), MainActivity (MAP, OFFLINE_DATA), camera "Map" chip, gallery opens openPhotoRequest
- Phase E: TargetService.highResTerrain + srtm(); TERRAIN method uses imported DEMs first

## To do (in order)
1. Dispatch CI on this branch; fix compile errors (MapLibre API names are the main risk: OnCameraMoveStartedListener.REASON_API_GESTURE, queryRenderedFeatures(RectF, ...), getSourceAs, uiSettings.setCompassMargins).
2. Consider `ndk { abiFilters += listOf("arm64-v8a", "x86_64") }` in defaultConfig to limit APK growth from MapLibre native libs (keep x86_64 for the emulator).
3. Emulator smoke test: launch screen "OFFLINE_DATA" and assert "Import files…" exists. Opening MAP in the emulator may fail on GL; if so, skip that test, don't block.
4. Update FEATURE_STATUS (map/terrain rows: implemented, U for core, not device-verified) and DEVICE_CHECKLIST (airplane mode, real 3DEP tile, MBTiles, KMZ project import, profile, heading-up).
5. Open PR to main; note it depends on PRs #4 and #5 being merged first.

Not done (follow-ups): "export whole survey" combined KMZ; contour labels; NAD83->WGS84 grid shift; more CRSs.
