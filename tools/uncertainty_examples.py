#!/usr/bin/env python3
"""Reproduces the worked examples in docs/UNCERTAINTY_MODEL_DESIGN.md (sections 3.3 and 5.2). Illustrative values only. Needs numpy."""
import math
import numpy as np
def solve(stations, target, sr_deg, ss_deg):
    T=np.array(target,float); rows=[]
    for (x,y) in stations:
        dx,dy=T[0]-x,T[1]-y; r2=dx*dx+dy*dy
        # bearing = atan2(dx,dy); d/dTx = dy/r2, d/dTy = -dx/r2
        rows.append([dy/r2,-dx/r2])
    J=np.array(rows); sr=np.radians(sr_deg); ss=np.radians(ss_deg)
    W=np.eye(len(stations))/sr**2
    A=np.linalg.inv(J.T@W@J)@J.T@W
    cov_r=A@(np.eye(len(stations))*sr**2)@A.T
    s=A@(np.ones(len(stations))*ss)           # shift from a common bias of +1 sigma
    ev=np.linalg.eigvalsh(cov_r)
    return np.sqrt(ev.max()), np.linalg.norm(s)
T=(0,500)
cases={
 "2 stations 300 m apart":[(-150,0),(150,0)],
 "5 stations over the same 300 m":[(x,0) for x in np.linspace(-150,150,5)],
 "10 stations over the same 300 m":[(x,0) for x in np.linspace(-150,150,10)],
 "2 stations 300 m apart, 90 deg geometry":[(-500,500),(0,0)],
}
for k,v in cases.items():
    a,b=solve(v,T,1.5,3.0)
    print(f"{k:42s} random-part semi-major 1s = {a:6.1f} m   shared-offset shift (3 deg) = {b:6.1f} m")

# ---- section 5.2 ----
t=math.tan; R=math.radians
def H_range(D,et,eb): return D*(t(R(et))-t(R(eb)))
def H_ground(h,et,eb): D=h/t(R(-eb)); return D*(t(R(et))-t(R(eb)))
et,eb,h=20.0,-5.0,1.6
D=h/t(R(5))
print("ground-plane D %.2f m, H %.2f m"%(D,H_ground(h,et,eb)))
for d in (0.5,):
  print("pitch bias +%.1f deg: user-range H %.2f (D fixed), ground-plane H %.2f"%(d,H_range(D,et+d,eb+d),H_ground(h,et+d,eb+d)))
print("camera height +0.1 m: ground-plane H %.2f"%H_ground(h+0.1,et,eb))
print("FOV scale +2%% on the 25 deg span: H %.2f"%H_range(D,eb+25*1.02,eb))
print("top 1 m toward camera (lean): H %.2f"%( (D-1)*t(R(et)) - D*t(R(eb)) ))
