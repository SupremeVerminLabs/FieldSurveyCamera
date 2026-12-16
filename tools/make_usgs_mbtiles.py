#!/usr/bin/env python3
"""Download USGS National Map tiles (public domain, US only) for a bounding box into an MBTiles file the app can import.

Example (Georgetown, CA area, topo, zoom 10-16):
  python make_usgs_mbtiles.py --west -120.95 --south 38.82 --east -120.73 --north 38.98 --layer topo --out georgetown_topo.mbtiles
Aerial photos: --layer imagery.   Uses only the Python standard library.
It prints the tile count and an estimated size and stops if that is above --max-tiles unless you add --yes.
Re-running the same command resumes: tiles already in the file are skipped.
"""
import argparse, math, os, sqlite3, sys, time, urllib.request, urllib.error
from concurrent.futures import ThreadPoolExecutor

BASE = "https://basemap.nationalmap.gov/arcgis/rest/services"
SERVICES = {"topo": "USGSTopo", "imagery": "USGSImageryOnly"}  # USGSImageryTopo was retired by USGS on 2026-11-16
MAX_ZOOM = 16  # the service has no real data beyond this

def tile_x(lon, z): return int((lon + 180.0) / 360.0 * (1 << z))
def tile_y(lat, z):
    lat = max(min(lat, 85.0511), -85.0511); r = math.radians(lat)
    return int((1.0 - math.asinh(math.tan(r)) / math.pi) / 2.0 * (1 << z))

def tiles_for(west, south, east, north, z):
    x0, x1 = tile_x(west, z), tile_x(east, z)
    y0, y1 = tile_y(north, z), tile_y(south, z)      # north has the smaller y
    return [(z, x, y) for x in range(x0, x1 + 1) for y in range(y0, y1 + 1)]

def fetch(url, tries=4):
    for i in range(tries):
        try:
            req = urllib.request.Request(url, headers={"User-Agent": "FieldSurveyCamera-tile-tool/1.0"})
            with urllib.request.urlopen(req, timeout=20) as r: return r.read()
        except urllib.error.HTTPError as e:
            if e.code in (400, 404): return None            # no tile there
            time.sleep(1 + i)
        except Exception: time.sleep(1 + i)
    raise RuntimeError("giving up on " + url)

def fmt_of(b): return "jpg" if b[:2] == b"\xff\xd8" else "png"

def main(a):
    if not (-180 <= a.west < a.east <= 180 and -85 < a.south < a.north < 85): sys.exit("Bounding box is not valid (west<east, south<north).")
    if a.maxzoom > MAX_ZOOM: sys.exit("The USGS maps have no detail beyond zoom %d." % MAX_ZOOM)
    if a.minzoom > a.maxzoom: sys.exit("minzoom is larger than maxzoom.")
    todo = [t for z in range(a.minzoom, a.maxzoom + 1) for t in tiles_for(a.west, a.south, a.east, a.north, z)]
    kb = 25 if a.layer == "topo" else 35
    print("%d tiles, roughly %d MB" % (len(todo), len(todo) * kb // 1024))
    if len(todo) > a.max_tiles and not a.yes: sys.exit("That is more than --max-tiles (%d). Shrink the area or maxzoom, or add --yes." % a.max_tiles)
    db = sqlite3.connect(a.out)
    db.execute("CREATE TABLE IF NOT EXISTS metadata (name TEXT, value TEXT)")
    db.execute("CREATE TABLE IF NOT EXISTS tiles (zoom_level INTEGER, tile_column INTEGER, tile_row INTEGER, tile_data BLOB)")
    db.execute("CREATE UNIQUE INDEX IF NOT EXISTS tile_index ON tiles (zoom_level, tile_column, tile_row)")
    have = {(z, x, (1 << z) - 1 - r) for z, x, r in db.execute("SELECT zoom_level, tile_column, tile_row FROM tiles")}
    todo = [t for t in todo if t not in have]
    print("%d still to download" % len(todo))
    svc = SERVICES[a.layer]; fmt = [None]; done = 0; t0 = time.time()
    def get(t):
        z, x, y = t
        return t, fetch("%s/%s/MapServer/tile/%d/%d/%d" % (a.base, svc, z, y, x))
    with ThreadPoolExecutor(max_workers=a.threads) as ex:
        for t, data in ex.map(get, todo):
            done += 1
            if data:
                fmt[0] = fmt[0] or fmt_of(data)
                z, x, y = t
                db.execute("INSERT OR REPLACE INTO tiles VALUES (?,?,?,?)", (z, x, (1 << z) - 1 - y, data))   # MBTiles rows count from the south
            if done % 200 == 0: db.commit(); print("  %d / %d (%.0f s)" % (done, len(todo), time.time() - t0)); sys.stdout.flush()
    db.commit()
    count = db.execute("SELECT COUNT(*) FROM tiles").fetchone()[0]
    if count == 0: sys.exit("No tiles were downloaded: check the internet connection and that the area is in the US.")
    if fmt[0] is None:
        row = db.execute("SELECT tile_data FROM tiles LIMIT 1").fetchone(); fmt[0] = fmt_of(row[0])
    meta = {"name": a.name or ("USGS %s" % a.layer), "type": "baselayer", "version": "1", "format": fmt[0],
            "bounds": "%s,%s,%s,%s" % (a.west, a.south, a.east, a.north), "minzoom": str(a.minzoom), "maxzoom": str(a.maxzoom),
            "attribution": "USGS The National Map (public domain)", "description": "USGS %s tiles downloaded %s" % (a.layer, time.strftime("%Y-%m-%d"))}
    db.execute("DELETE FROM metadata")
    db.executemany("INSERT INTO metadata VALUES (?,?)", meta.items()); db.commit(); db.close()
    print("Done: %s (%d tiles, %.0f MB)" % (a.out, count, os.path.getsize(a.out) / 1e6))

if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--west", type=float, required=True); p.add_argument("--south", type=float, required=True)
    p.add_argument("--east", type=float, required=True); p.add_argument("--north", type=float, required=True)
    p.add_argument("--layer", choices=list(SERVICES), default="topo")
    p.add_argument("--minzoom", type=int, default=10); p.add_argument("--maxzoom", type=int, default=16)
    p.add_argument("--out", required=True); p.add_argument("--name")
    p.add_argument("--threads", type=int, default=4); p.add_argument("--max-tiles", type=int, default=20000)
    p.add_argument("--yes", action="store_true"); p.add_argument("--base", default=BASE, help=argparse.SUPPRESS)
    main(p.parse_args())
