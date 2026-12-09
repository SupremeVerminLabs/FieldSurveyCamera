#!/usr/bin/env python3
"""Builds app/src/main/assets/basemap/roads.geojson and peaks.geojson from Natural Earth (public domain).

Usage: build_basemap_extras.py <natural-earth-vector/geojson dir> <output dir>
Needs ne_10m_roads.geojson and ne_10m_geography_regions_elevation_points.geojson.
Roads: USA only, no ferries, simplified to ~150 m, coordinates rounded to 3 decimals (~100 m).
Peaks: named summits inside the USA (50 states).
"""
import json, sys, os, math

src, out = sys.argv[1], sys.argv[2]

def dp(pts, eps):
    """Douglas-Peucker on a list of [lon, lat]."""
    if len(pts) < 3: return pts
    keep = [False] * len(pts); keep[0] = keep[-1] = True
    stack = [(0, len(pts) - 1)]
    while stack:
        a, b = stack.pop()
        ax, ay = pts[a]; bx, by = pts[b]
        dx, dy = bx - ax, by - ay; d2 = dx * dx + dy * dy
        best, bi = -1.0, -1
        for i in range(a + 1, b):
            px, py = pts[i]
            if d2 == 0: dist = math.hypot(px - ax, py - ay)
            else:
                t = max(0, min(1, ((px - ax) * dx + (py - ay) * dy) / d2))
                dist = math.hypot(px - (ax + t * dx), py - (ay + t * dy))
            if dist > best: best, bi = dist, i
        if best > eps:
            keep[bi] = True; stack += [(a, bi), (bi, b)]
    return [p for p, k in zip(pts, keep) if k]

def rnd(pts):
    out = []
    for x, y in pts:
        q = [round(x, 3), round(y, 3)]
        if not out or out[-1] != q: out.append(q)
    return out

def label(p):
    name = (p.get("name") or "").strip(); pre = (p.get("prefix") or "").strip(); typ = p.get("level") or ""
    if not name: return ""
    if name.isdigit() or (name[:-1].isdigit() and name[-1:].isalpha()):
        if pre == "I" or typ == "Interstate": return "I-" + name
        if pre == "US" or typ == "Federal": return "US " + name
        return "SR " + name
    return name

def cls(p):
    pre = p.get("prefix") or ""; typ = p.get("level") or ""
    if pre == "I" or typ == "Interstate": return "interstate"
    if pre == "US" or typ == "Federal": return "us"
    if typ == "State": return "state"
    return "other"

roads = []
for f in json.load(open(os.path.join(src, "ne_10m_roads.geojson")))["features"]:
    p = f["properties"]
    if p.get("sov_a3") != "USA" or p.get("type") in ("Ferry Route", "Unknown"): continue
    g = f["geometry"]
    lines = [g["coordinates"]] if g["type"] == "LineString" else g["coordinates"]
    kept = []
    for l in lines:
        s = rnd(dp(l, 0.0015))
        if len(s) >= 2: kept.append(s)
    if not kept: continue
    c = cls(p)
    # zoom at which the line first shows: interstates and big highways early, minor state/US routes later
    major = p.get("scalerank", 8) <= 5
    minz = 4.0 if (c == "interstate" and major) else 5.0 if c == "interstate" else 6.0 if major else 7.0
    props = {"kind": "road", "cls": c, "z": minz}
    lab = label(p)
    if lab: props["name"] = lab; props["lz"] = round(max(p.get("min_label") or 9.0, 8.0), 1)
    geom = {"type": "LineString", "coordinates": kept[0]} if len(kept) == 1 else {"type": "MultiLineString", "coordinates": kept}
    roads.append({"type": "Feature", "properties": props, "geometry": geom})

def inside(x, y, polys):
    """Even-odd point-in-polygon over a list of rings."""
    hit = False
    for ring in polys:
        j = len(ring) - 1
        for i in range(len(ring)):
            xi, yi = ring[i]; xj, yj = ring[j]
            if (yi > y) != (yj > y) and x < (xj - xi) * (y - yi) / (yj - yi) + xi: hit = not hit
            j = i
    return hit

# USA outline = the built-in basemap's own state polygons, so a peak counts only if it is inside the 50 states
rings = []
for f in json.load(open(os.path.join(out, "usa.geojson")))["features"]:
    if f["properties"].get("kind") != "state": continue
    g = f["geometry"]
    for poly in ([g["coordinates"]] if g["type"] == "Polygon" else g["coordinates"]):
        rings += poly

peaks = []
for f in json.load(open(os.path.join(src, "ne_10m_geography_regions_elevation_points.geojson")))["features"]:
    p = f["properties"]; x, y = f["geometry"]["coordinates"]
    if p.get("featurecla") != "mountain" or not p.get("name") or p.get("elevation") is None: continue
    if not (-171 < x < -66 and 17 < y < 72) or not inside(x, y, rings): continue
    peaks.append({"type": "Feature", "properties": {"kind": "peak", "name": p["name"], "elev": round(float(p["elevation"])), "z": 5.0 if (p.get("scalerank") or 9) <= 3 else 6.5},
                  "geometry": {"type": "Point", "coordinates": [round(x, 4), round(y, 4)]}})

def dump(name, feats):
    path = os.path.join(out, name)
    with open(path, "w") as fh: json.dump({"type": "FeatureCollection", "features": feats}, fh, separators=(",", ":"))
    print(name, len(feats), "features", os.path.getsize(path) // 1024, "KB")

dump("roads.geojson", roads); dump("peaks.geojson", peaks)
