"""Small CPU reference for testing reflection reuse before touching shader history.

Each pixel represents a ray from a virtual camera through a rectangular aperture.
Opaque unit voxels, fixed focal length, no lighting model. The oracle deliberately
checks every ray. Counts describe reuse opportunities, never gameplay FPS.
"""
from __future__ import annotations

from collections import Counter
from dataclasses import dataclass
import json
import math

W, H, F = 80, 48, 54


@dataclass(frozen=True)
class Hit:
    point: tuple[float, float, float]
    cell: tuple[int, int, int]
    axis: int
    material: str


def scene(step):
    # Same spatial index for independent views. The foreground column and
    # one changed block expose different background regions after translation.
    voxels = {(x, y, 19): ("pale" if (x//3 + y//3) % 2 else "dark")
              for x in range(-20, 21) for y in range(-13, 14)}
    voxels.update({(x, y, 8): "stone" for x in range(-4, -2) for y in range(-4, 4)})
    voxels.update({(step, y, 5): "actor" for y in range(-1, 2)})
    voxels[(3, 0, 10)] = "glass"
    if step:
        voxels[(4, 0, 9)] = "new"
    return voxels


def hierarchy(voxels):
    # Coarse occupied cells. Only skip empty space, never substitute a
    # coarse material for an actual surface.
    return {tuple(i//4 for i in cell) for cell in voxels}


def trace(origin, u, v, voxels, coarse=None):
    direction = ((u+.5-W/2)/F, (v+.5-H/2)/F, 1.)
    t, axis, visits = 0., 2, 0
    while t < 32:
        p = tuple(x + d*(t+1e-7) for x, d in zip(origin, direction))
        cell = tuple(math.floor(x) for x in p)
        visits += 1
        if cell in voxels:
            hit = tuple(x + d*t for x, d in zip(origin, direction))
            # A ray crossing a macrocell corner may also enter a unit
            # face on another axis. Resolve exact ties at unit precision.
            axis = next((i for i,(v,d) in enumerate(zip(hit,direction))
                         if d and abs(v-round(v)) < 1e-9), axis)
            return Hit(hit, cell, axis, voxels[cell]), visits
        size = 1
        if coarse is not None and t >= 4 and tuple(i//4 for i in cell) not in coarse:
            size = 4
        # DDA to the next voxel or empty macrocell boundary.
        t, axis = min((((math.floor(x/size)+(d>0))*size-o)/d, a)
                      for a, (x,d,o) in enumerate(zip(p,direction,origin)) if d)
    return None, visits


def render(origin, voxels, coarse=None, stride=1):
    samples, work = {}, 0
    for y in range(0,H,stride):
        for x in range(0,W,stride):
            samples[x,y], visits = trace(origin,x,y,voxels,coarse)
            work += visits
    return samples, work


def project(samples, origin):
    # Forward splat with nearest-depth arbitration. Off-screen, behind-eye,
    # animated and transparent candidates cannot supply stable color.
    projected = {}
    for hit in samples.values():
        if not hit or hit.material in {"actor","glass"}:
            continue
        x,y,z = (p-o for p,o in zip(hit.point, origin))
        if z <= 0:
            continue
        pixel = math.floor(W/2 + F*x/z), math.floor(H/2 + F*y/z)
        if not (0 <= pixel[0] < W and 0 <= pixel[1] < H):
            continue
        old = projected.get(pixel)
        if old is None or hit.point[2] < old.point[2]:
            projected[pixel] = hit
    return projected


def compatible(old, current):
    return bool(old and current and old.cell == current.cell and old.axis == current.axis
                and old.material == current.material and old.material not in {"actor","glass"})


def compare(reference, sources):
    counts = Counter()
    repaired = {}
    for pixel, actual in reference.items():
        for name, projected in sources:
            proposal = projected.get(pixel)
            if compatible(proposal, actual):
                counts[name] += 1
                repaired[pixel] = proposal.material
                break
            if proposal:
                counts["rejected"] += 1
        else:
            counts["repair"] += 1
            repaired[pixel] = actual.material if actual else None
    assert repaired == {p: h.material if h else None for p,h in reference.items()}
    return dict(counts)


def experiment():
    old, new = scene(0), scene(1)
    previous = render((0.,0.,0.),old)[0]
    # A nearby independent view is a deliberately optimistic screen-space
    # surrogate. It is not an Iris G-buffer or a real mirrored material.
    screen = render((1.25,.3,1.),new)[0]
    shared = hierarchy(new)
    results = {}
    for name, camera in (("translated",(.75,0.,0.)),("offset",(-1.25,.5,.75))):
        exact, dense_steps = render(camera,new)
        fast, sparse_steps = render(camera,new,shared)
        assert exact == fast
        half = render(camera,new,shared,2)[0]
        candidates = {"history":project(previous,camera), "screen":project(screen,camera),
                      "half":project(half,camera)}
        modes = {}
        for keys in (("history",),("screen",),("half",),("half","history"),("half","screen"),("history","screen"),
                     ("half","history","screen")):
            modes["+".join(keys)] = compare(exact,[(k,candidates[k]) for k in keys])
        # Charge all half-grid samples even when rejected. History and screen
        # are assumed available. Excludes the oracle, validation, projection,
        # bandwidth, lighting and any cost of producing the second camera.
        fresh = {mode: counts.get("repair",0) + (len(half) if "half" in mode else 0)
                 for mode,counts in modes.items()}
        results[name] = dict(pixels=len(exact),freshSamples=fresh,denseVisits=dense_steps,
                             hierarchyVisits=sparse_steps,modes=modes)
    return results


if __name__ == "__main__":
    print(json.dumps(experiment(),indent=2))
