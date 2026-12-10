#!/usr/bin/env python3
"""Deterministic generator for the sensor-replay regression fixtures in core/src/test/resources/replay/.

The fixtures are synthetic: poses are built from a closed-form (heading, elevation, roll) with no app code involved, so the
`truth=` values in each probe are independent of the code under test. They are committed; this script is only for adding or
reviewing a scenario. Real phone recordings (Test mode -> sensor log) can be dropped in the same folder, see docs/TESTING.md.

Probe event grammar (one `evt` line per probe, no commas):
  probe name=<id> rot=<ROT_0|ROT_90|ROT_180|ROT_270> [truth=<bearing>/<elev>/<roll>] [calib=<h>/<e>/<r>] [decl=<deg>] [camh=<m>] [alt=<mslM>]
  height probes add: hfov=<deg> vfov=<deg> himg=<px> htaps=<ub>/<vb>/<ut>/<vt> and either hcamh=<m> (ground plane) or hdist=<m> hkind=<H|S> [hsig=<m>]; [htruth=<m>]
"""
import math, pathlib

OUT = pathlib.Path(__file__).resolve().parent.parent / "core/src/test/resources/replay"
HEADER = "# FieldSurveyCamera sensor log v1"
S = 1_000_000_000

def cross(a, b): return [a[1]*b[2]-a[2]*b[1], a[2]*b[0]-a[0]*b[2], a[0]*b[1]-a[1]*b[0]]
def dot(a, b): return sum(x*y for x, y in zip(a, b))
def rod(v, k, t):
    c = cross(k, v); d = dot(k, v)
    return [v[i]*math.cos(t) + c[i]*math.sin(t) + k[i]*d*(1-math.cos(t)) for i in range(3)]

def matrix(h, e, roll):
    h, e, rl = map(math.radians, (h, e, roll))
    a = [math.sin(h)*math.cos(e), math.cos(h)*math.cos(e), math.sin(e)]
    up0 = [-math.sin(h)*math.sin(e), -math.cos(h)*math.sin(e), math.cos(e)]
    z = [-x for x in a]
    right0 = cross(up0, z)
    r = rod(right0, a, rl); u = rod(up0, a, rl)
    return [r[0], u[0], z[0], r[1], u[1], z[1], r[2], u[2], z[2]]

def quat(m):
    m00, m01, m02, m10, m11, m12, m20, m21, m22 = m
    t = m00 + m11 + m22
    if t > 0:
        s = math.sqrt(t + 1) * 2; w = s/4; x = (m21-m12)/s; y = (m02-m20)/s; z = (m10-m01)/s
    elif m00 > m11 and m00 > m22:
        s = math.sqrt(1 + m00 - m11 - m22) * 2; w = (m21-m12)/s; x = s/4; y = (m01+m10)/s; z = (m02+m20)/s
    elif m11 > m22:
        s = math.sqrt(1 + m11 - m00 - m22) * 2; w = (m02-m20)/s; x = (m01+m10)/s; y = s/4; z = (m12+m21)/s
    else:
        s = math.sqrt(1 + m22 - m00 - m11) * 2; w = (m10-m01)/s; x = (m02+m20)/s; y = (m12+m21)/s; z = s/4
    if w < 0: w, x, y, z = -w, -x, -y, -z
    return w, x, y, z

def ori(ns, h, e, r, acc=3):
    w, x, y, z = quat(matrix(h, e, r))
    return f"ori,{ns},{w:.9f},{x:.9f},{y:.9f},{z:.9f},{acc}"

def loc(ns, lat, lon, msl, ell, hacc):
    return f"loc,{ns},{lat},{lon},{msl},{ell},{hacc}"

def write(name, lines):
    (OUT / f"{name}.csv").write_text("\n".join([HEADER] + lines) + "\n")

T0 = 10 * S
def sweep(name, desc, poses, step_ms=20, extra=()):
    """poses: list of (h, e, r) held in turn, linearly stepped in time; returns lines + sample times."""
    lines = [f"# {desc}"]
    ns = T0
    for h, e, r, *acc in poses:
        lines.append(ori(ns, h, e, r, *(acc or [3])))
        ns += step_ms * 1_000_000
    return lines, ns

# 1. steady_portrait: exact-time and mid-gap probes at four headings, two rotations
lines = ["# steady portrait: poses held exactly; probes land on a sample and mid-gap (slerp)"]
lines.append(loc(T0, 38.9, -120.8, 830.5, 839.5, 6.5))
heads = [10.0, 90.0, 200.0, 359.0]
for i, h in enumerate(heads): lines.append(ori(T0 + i*20_000_000, h, 12.0, 3.0))
for i, h in enumerate(heads):
    lines.append(f"evt,{T0 + i*20_000_000},probe name=exact{i} rot=ROT_0 truth={h}/12.0/3.0")
lines.append(f"evt,{T0 + 10_000_000},probe name=midgap_10_90 rot=ROT_0")
lines.append(f"evt,{T0 + 30_000_000},probe name=midgap_90_200 rot=ROT_0")
lines.append(f"evt,{T0 + 50_000_000},probe name=midgap_200_359_wrap rot=ROT_0")
write("steady_portrait", lines)

# 2. rotations: one fixed attitude probed under all four display rotations
lines = ["# one attitude (heading 135, elevation -8, roll 0) probed in all four display rotations"]
lines.append(ori(T0, 135.0, -8.0, 0.0)); lines.append(ori(T0 + 20_000_000, 135.0, -8.0, 0.0))
for rot in ("ROT_0", "ROT_90", "ROT_180", "ROT_270"):
    lines.append(f"evt,{T0 + 20_000_000},probe name=rot_{rot} rot={rot}" + (" truth=135.0/-8.0/0.0" if rot == "ROT_0" else ""))
write("rotations", lines)

# 3. north_sweep: heading drifts through north; probes between samples must interpolate the short way round
lines = ["# heading 350 -> 10 through north in 5 degree steps; probes between samples"]
hs = [350.0, 355.0, 0.0, 5.0, 10.0]
for i, h in enumerate(hs): lines.append(ori(T0 + i*20_000_000, h, 0.0, 0.0))
for i in range(4):
    lines.append(f"evt,{T0 + i*20_000_000 + 10_000_000},probe name=between{i} rot=ROT_0 truth={(hs[i]+2.5)%360}/0.0/0.0")
write("north_sweep", lines)

# 4. timing_edges: before-oldest, after-newest, a gap over the interpolation limit, duplicate and out-of-order samples
lines = ["# edges and gaps: held (never extrapolated) at the ends; no slerp across a >200 ms gap; duplicates and reversals ignored"]
lines += [ori(T0, 40.0, 5.0, 0.0), ori(T0 + 20_000_000, 42.0, 5.0, 0.0),
          ori(T0 + 20_000_000, 99.0, 5.0, 0.0),            # duplicate timestamp: ignored
          ori(T0 + 10_000_000, 77.0, 5.0, 0.0),            # out of order: ignored
          ori(T0 + 500_000_000, 60.0, 5.0, 2),             # 480 ms gap, low accuracy
          ori(T0 + 520_000_000, 61.0, 5.0, 2)]
for name, off in [("before_oldest", -50_000_000), ("inside_first_pair", 10_000_000), ("inside_big_gap", 100_000_000),
                  ("inside_big_gap_late", 400_000_000), ("last_sample", 520_000_000), ("after_newest", 700_000_000)]:
    lines.append(f"evt,{T0 + off},probe name={name} rot=ROT_0")
write("timing_edges", lines)

# 5. near_vertical: bearing becomes ESTIMATED past 80 degrees elevation; roll undefined
lines = ["# straight up/down: bearing from the top edge (ESTIMATED), roll undefined; 80 degree boundary"]
els = [79.0, 81.0, 85.0, 89.5, -81.0, -85.0]
for i, e in enumerate(els): lines.append(ori(T0 + i*20_000_000, 120.0, e, 0.0))
for i, e in enumerate(els): lines.append(f"evt,{T0 + i*20_000_000},probe name=el{e:+.1f} rot=ROT_0")
write("near_vertical", lines)

# 6. corrections_and_target: user offsets, declination and a ground-plane / known-elevation estimate from the recorded fix
lines = ["# correction chain: raw pose -> user offsets -> declination -> true bearing -> target estimate; also the age of the fix"]
lines.append(loc(T0, 38.9, -120.8, 830.5, 839.5, 6.5))
lines.append(ori(T0, 215.0, -20.0, 1.5)); lines.append(ori(T0 + 20_000_000, 215.0, -20.0, 1.5))
lines.append(ori(T0 + 60 * S, 215.0, -20.0, 1.5))          # one minute later: the fix is 60 s old
lines.append(f"evt,{T0 + 20_000_000},probe name=no_calibration rot=ROT_0 truth=215.0/-20.0/1.5 decl=13.2 camh=1.6")
lines.append(f"evt,{T0 + 20_000_000},probe name=with_calibration rot=ROT_0 calib=5.0/-0.5/0.0 decl=13.2 camh=1.6")
lines.append(f"evt,{T0 + 20_000_000},probe name=wrap_through_north rot=ROT_0 calib=160.0/0.0/0.0 decl=13.2 camh=1.6")
lines.append(f"evt,{T0 + 60 * S},probe name=stale_fix_60s rot=ROT_0 calib=5.0/-0.5/0.0 decl=13.2 camh=1.6")
lines.append(f"evt,{T0 + 20_000_000},probe name=known_elev rot=ROT_0 calib=5.0/-0.5/0.0 decl=13.2 camh=1.6 alt=800.0")
write("corrections_and_target", lines)

# 7. height_from_photo: base and top of an object tapped in one photo (camera 1.6 m above level ground, base 5 deg below the horizon, top 20 deg above,
#    camera aimed 7.5 deg up, 60 deg vertical field of view). Tap positions and the expected heights are built here with plain trigonometry,
#    independently of the app code, so the golden file cannot simply enshrine a wrong answer (probe htruth=).
import math
VF = 60.0
def tap_v(delta_deg): return math.tan(math.radians(delta_deg)) / math.tan(math.radians(VF / 2))
def truth_height(cam_elev_deg, base_deg, top_deg, d): return d * (math.tan(math.radians(top_deg)) - math.tan(math.radians(base_deg)))
CAMH = 1.6
D_GP = CAMH / math.tan(math.radians(5.0))                      # ground-plane distance for a base 5 deg below the horizon
VB = tap_v(-5.0 - 7.5); VT = tap_v(20.0 - 7.5)                  # pixel v of base and top for the camera elevation of 7.5 deg
taps = f"0/{VB:.6f}/0/{VT:.6f}"
cam = "hfov=40.0 vfov=60.0 himg=4000"
lines = ["# photographic height: tapped base and top in one photo, with a user-entered or ground-plane distance; htruth is independent trigonometry"]
lines.append(ori(T0, 40.0, 7.5, 0.0)); lines.append(ori(T0 + 20_000_000, 40.0, 7.5, 0.0))
def hprobe(name, extra, truth=None):
    t = f" htruth={truth:.4f}" if truth is not None else ""
    lines.append(f"evt,{T0 + 20_000_000},probe name={name} rot=ROT_0 {cam} htaps={taps}{extra}{t}")
hprobe("ground_plane", f" hcamh={CAMH}", truth_height(7.5, -5.0, 20.0, D_GP))
hprobe("user_horizontal", f" hdist={D_GP:.3f} hkind=H hsig=0.5", truth_height(7.5, -5.0, 20.0, D_GP))
hprobe("user_slant", f" hdist={D_GP / math.cos(math.radians(5.0)):.3f} hkind=S hsig=0.5", truth_height(7.5, -5.0, 20.0, D_GP))
hprobe("user_sigma_not_given", f" hdist={D_GP:.3f} hkind=H")
# +0.5 deg elevation offset (calibration), distance from the ground plane: the camera elevation is 8.0 deg, taps unchanged
hprobe("ground_plane_elev_offset", f" hcamh={CAMH} calib=0.0/0.5/0.0", truth_height(8.0, -4.5, 20.5, CAMH / math.tan(math.radians(4.5))))
# the same offset with a user-entered distance: the height barely moves
hprobe("user_distance_elev_offset", f" hdist={D_GP:.3f} hkind=H hsig=0.5 calib=0.0/0.5/0.0", truth_height(8.0, -4.5, 20.5, D_GP))
# a base only 0.5 deg below the horizon cannot give a ground-plane distance: refused
lines.append(f"evt,{T0 + 20_000_000},probe name=refused_shallow_base rot=ROT_0 {cam} htaps=0/{tap_v(-0.5 - 7.5):.6f}/0/{VT:.6f} hcamh={CAMH}")
# tap points a fraction of a degree apart: too small to measure
lines.append(f"evt,{T0 + 20_000_000},probe name=refused_span_too_small rot=ROT_0 {cam} htaps=0/0.0/0/0.0005 hdist=20.0 hkind=H hsig=0.5")
write("height_from_photo", lines)
(OUT / "index.txt").write_text("\n".join(["steady_portrait","rotations","north_sweep","timing_edges","near_vertical","corrections_and_target","height_from_photo"]) + "\n")
print("wrote", sorted(p.name for p in OUT.glob("*.csv")))
