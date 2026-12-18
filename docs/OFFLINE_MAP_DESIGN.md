# Offline map, terrain and LiDAR: design (Phase 0)

Status legend used in FEATURE_STATUS: **U** unit-tested, **E** emulator-tested, **D** verified on the S22+, **X** experimental.

## 1. Decisions

| Question | Decision | Why |
|---|---|---|
| Map engine | **MapLibre Native Android 13.8.0** (`org.maplibre.gl:android-sdk`, BSD-2) | Maintained, GPU-rendered, rotation/tilt/zoom gestures, raster + GeoJSON + image sources, no account or key. Google Maps SDK needs Play services and network; osmdroid is unmaintained-ish and has no tilt. |
| How offline tiles reach MapLibre | Every local tile is requested as `https://fsc.local/...` and answered by an **OkHttp application interceptor** (`HttpRequestUtil.setOkHttpClient`). The interceptor reads MBTiles, renders terrain or returns overlay images; anything else returns 404. `MapLibre.setConnected(true)` stops MapLibre pausing requests in airplane mode. | One mechanism for MBTiles, generated terrain and KMZ images; nothing ever touches the network; does not depend on MapLibre's own `mbtiles://` support. |
| Base map | **Street map** (default): OpenStreetMap vector tiles from OpenFreeMap (free, no key, worldwide), drawn with the app's own day and night styles, with names, dirt tracks, trails, water, woods, buildings and peaks. Areas the user saves (Layers → Street map offline: the area that was on screen, zoom 0 to 14, closer zooms reuse zoom 14) are stored under filesDir/osm and work with no signal; elsewhere it needs signal, and recently viewed tiles stay in a 100 MB HTTP cache. Each save is held to OpenFreeMap's terms for in-app offline downloads: at most 3,000 tiles and 50 MB, at most 4 requests at a time, and a User-Agent naming the app. Label fonts (Noto Sans) are kept on the phone once fetched. Under it, the built-in Natural Earth map shows where there are no street tiles. Optional live **USGS National Map** layers (topo, aerial; public domain, US only) can be switched on above it; USGS retired its imagery-with-labels service on 16 Nov 2026, so satellite now uses USGSImageryOnly with OpenStreetMap roads and names drawn on top. Optional **Lidar hillshade** layer (off by default, Layers → Lidar (online)): the USGS 3DEP dynamic elevation service (public domain, US only) draws a multidirectional hillshade for each map tile from the best elevation it has: 1 m bare-earth lidar where flown (used once a pixel is 10 m or finer, about zoom 14), else about 10 m. The phone's tile server fetches it (exportImage with the tile's EPSG:3857 box) and keeps every tile it fetched under cacheDir/lidar (oldest dropped past 200 MB), so areas already looked at work with no signal. Tiles are fetched at 512 px (png32) so they stay sharp on high-density screens. The lidar can be drawn five ways (Layers → Lidar → How it's drawn: multidirectional hillshade, north-west hillshade, hillshade coloured by height, slope, aspect), and a separate **Lidar contour lines** layer draws 2, 5 or 10 ft contours from the same service from zoom 15. Each drawing has its own address and cache folder (cacheDir/lidar/<key>). **Saved lidar areas** (Layers → Lidar → Save this lidar for no signal): the area that was on screen, zoom 5 to 17, in the drawing picked plus contours if on, at most 2,000 pictures and 400 MB per save, 3 requests at a time, stored under filesDir/lidar/<key> and never pruned until the area is deleted (tiles shared by two areas stay until both are gone). Optional live **OpenTopoMap** layer (worldwide topo with contours and trails, CC-BY-SA, max zoom 17; light use by one app user fits its tile policy, bulk download is not offered) and **USGS streams and lakes** overlay (USGSHydroCached, public domain). Hosts contacted: tiles.openfreemap.org, basemap.nationalmap.gov and, with those layers on, elevation.nationalmap.gov and tile.opentopomap.org (tile coordinates and IP are visible to them). The map's search box sends typed words (3 letters or more, after a pause) and the map's centre, rounded to about 10 m, to photon.komoot.io to find cities and places; typed coordinates and recent places need no signal. | OpenStreetMap's own tile servers forbid bulk downloads, so the app uses OpenFreeMap, which allows in-app offline downloads within the limits above. Users can still import their own MBTiles (QGIS, `gdal_translate -of MBTILES`). |
| Elevation rasters | **Own pure-Kotlin GeoTIFF reader** in `:core` | No GDAL on Android. Reader supports what USGS 3DEP and GDAL produce: classic/BigTIFF, tiles/strips, none/LZW/Deflate/PackBits, predictors 1/2/3, int/float samples, overviews, GDAL_NODATA, PixelIsArea/Point, vertical units m/ft. Tested against files written by real libtiff (Pillow) and tifffile. |
| Coordinate systems | WGS84/NAD83/NAD83(2011) geographic and UTM (EPSG 4326, 4269, 6318, 4759, 326xx, 327xx, 269xx, 6328-6348). Anything else is **rejected with the gdalwarp command to fix it**. | Covers 3DEP 1 m (NAD83(2011) UTM), 3DEP 1/3" (NAD83 geographic) and typical GDAL output. A raster is never shown in a guessed place. |
| Datum shift NAD83 vs WGS84 | Treated as identical; the dataset info says so. | They differ by roughly 1-2 m in the contiguous US today, below phone GPS accuracy. A proper transformation (NADCON/HTDP grids) is an Opus follow-up if sub-metre registration is ever needed. |
| Vertical datum | Read from GeoKey 4096 and shown with every elevation ("NAVD88, metres", or "not stated (assumed metres)"). | SRTM is EGM96, 3DEP is NAVD88: they differ by up to a few metres; the user must see which one a number came from. |
| Reprojection | Per output pixel: Web Mercator pixel centre -> lat/lon -> DEM CRS (Krüger series, sub-mm) -> bilinear sample. | Exact, no intermediate resampled raster, works for any supported CRS. |
| Terrain rendering | Tiles rendered on demand (thread pool, off the UI thread) by `TerrainRender`, PNG-cached under `cache/tiles/<datasets>/<style>/z/x/y.png` (evictable). | Lets hillshade azimuth/altitude and styles change instantly without reprocessing whole datasets. |
| Resolution honesty | The terrain source's `maxzoom` is the DEM's **native zoom** (first zoom whose pixel is no larger than a DEM cell). Beyond it MapLibre magnifies the last tile (visibly blocky), so the display never invents detail. Elevation readouts and profiles always name the source and its resolution. | Requirement: never present upsampled terrain as LiDAR. |
| Zoomed-out performance | DEM overviews (COG / `gdaladdo`) are read when a map pixel covers several DEM cells. | A z12 tile over a 1 m DEM would otherwise read millions of cells. Without overviews it still works, just slower and noisier zoomed out. |
| Overlapping terrain | `CompositeTerrain`: finest-resolution enabled DEM that has data at the point wins; the user may pin one dataset; SRTM `.hgt` tiles are the last fallback. Holes (nodata) fall through to the next source. | As specified. |
| Measurement integration (Phase E) | `CompositeTerrain` implements the existing `ElevationModel`, so the crosshair terrain-intersection estimate uses imported LiDAR where it covers and SRTM elsewhere. | No change to the estimator maths. |
| Vector import | KML/KMZ (folders, styles incl. StyleMap, points/lines/polygons/MultiGeometry/gx:Track, GroundOverlay images with LatLonBox rotation or LatLonQuad), GPX, GeoJSON (WGS84 only; projected coordinates rejected). NetworkLinks, models, screen overlays: skipped **with a visible warning**. | Loads complete Google Earth survey projects. |
| Raster imagery | MBTiles (PNG/JPEG/WebP, XYZ or TMS rows per the spec). GeoTIFF imagery and historical maps: convert to MBTiles, or use a KMZ GroundOverlay. | Avoids a second raster pipeline for RGB; GDAL/QGIS do this well on a desktop. |
| Raw point clouds (LAS/LAZ/COPC) | **Not processed on the phone.** Desktop workflow below. | Billions of points; LAZ decoding and ground classification are desktop jobs. Reliable visualisation of the resulting DTM is the goal. |
| Storage | `files/datasets/<id>/original.<ext>` (byte-for-byte copy, never modified) + `manifest.json` (written last, atomically) + derived files (`features.geojson`, overlay images). Tracks stay in `files/tracks`, photos where they were. | Separation, and an interrupted import leaves no manifest, so it is cleaned up on next start. |
| Imports | Copy with progress and cancel to `*.part`, validate (header parse, CRS, bounds) before the manifest is written; failure deletes the folder. | Recoverable and never half-registered. |

## 2. Map screen (wireframe)

```
+------------------------------------------------+
| ‹  [Project: all ▾]          [search]  [layers]|   top bar (compact)
|                                                |
|            full-screen MapLibre map            |
|   photo dots + FOV cones, target ×, markers,   |
|   tracks, imported KML, terrain/imagery        |
|                                       (N)      |   compass (tap = north up)
|  ┼  centre cross                               |
|                                     [◎ follow] |   follow / heading-up cycle
|  [0—100 m]                          [⊕ marker] |   scale bar, add marker at centre
|                                     [📏 measure]|
|  [● REC] [📷]                                   |   track record + camera
+------------------------------------------------+
| ▲ 38.71234, -120.81234  ±4 m  · 612 m NAVD88   |   collapsible info panel: centre coord,
|   (1 m LiDAR, bare earth)                      |   elevation + source, selection details,
|   [Profile A→B] [Zoom to project]              |   measure result, profile chart
+------------------------------------------------+
```

The layer sheet lists every layer with visibility, opacity and up/down ordering: imagery packages, terrain styles (hillshade, multidirectional, elevation colours, slope, contours, local relief), imported vector files, survey data (photos, FOV cones, targets, markers, tracks, position). Quick-toggle chips switch between Imagery / Terrain / Hillshade / Combined.

## 3. Phases and status

- **Phase A** map + survey data: MapLibre screen, position + accuracy, heading, north-up / heading-up / follow, scale bar, centre coordinate, distance measure, quick marker, search, zoom to project, photo / cone / target / triangulated / marker / track layers, tap photo to open it.
- **Phase B** GPS tracks: done (PR #5).
- **Phase C** offline packages: Offline data screen, import/validate/enable/delete/pin, MBTiles imagery, GeoTIFF DEMs, vector files.
- **Phase D** terrain visualisation and analysis: six styles, adjustable light, elevation at the centre with source, profiles with slope and climb.
- **Phase E** LiDAR-backed target estimation through `ElevationModel`.

Things that **need the phone** (cannot be checked in CI): GPU rendering speed with large DEMs, real 3DEP files (only fixtures tested), memory under big imports, gestures, sunlight readability, airplane-mode operation, compass/heading-up behaviour.

Follow-ups worth an Opus review later: NAD83->WGS84 grid shift, more projected CRSs (State Plane, generic TM from GeoKeys), contour labelling, MBTiles creation on the phone from GeoTIFF imagery, combined "export whole survey" KMZ.

## 4. Desktop preprocessing (free tools)

Bare-earth DTM from raw LiDAR (PDAL + GDAL, both open source):

```
# 1. classify ground if the LAZ has no ground class, then grid ground returns at 1 m
pdal pipeline dtm.json        # readers.las -> filters.smrf -> filters.range(Classification[2:2]) -> writers.gdal(resolution=1, output_type=idw)
# 2. tile, compress and add overviews so the phone reads it quickly
gdal_translate -co TILED=YES -co COMPRESS=DEFLATE -co PREDICTOR=3 dtm.tif dtm_tiled.tif
gdaladdo -r average dtm_tiled.tif 2 4 8 16 32
```

USGS 3DEP 1 m DEM tiles (The National Map downloader) already import as-is; they are cloud-optimised GeoTIFFs in NAD83(2011) UTM with overviews.

Imagery or a scanned historical map to MBTiles:

```
gdalwarp -t_srs EPSG:3857 -r bilinear scan_georef.tif scan_3857.tif
gdal_translate -of MBTILES scan_3857.tif scan.mbtiles
gdaladdo -r average scan.mbtiles 2 4 8 16
```

(QGIS: Georeferencer for old maps, then Processing → "Generate XYZ tiles (MBTiles)".)

A projected raster in another system: `gdalwarp -t_srs EPSG:32610 in.tif out.tif` (use your UTM zone).


USGS tiles for an area as MBTiles (no QGIS needed): `python tools/make_usgs_mbtiles.py --west W --south S --east E --north N --layer topo|imagery --out file.mbtiles` (standard library only; prints a size estimate first; resumable). USGS data is public domain.
