#!/usr/bin/env python3
"""Builds feature/map/src/main/resources/fieldtick/borders.bin, the polygon masks used by
MapProxy to make LiDAR tiles transparent outside their provider's country.

Source: Natural Earth admin-0 countries (public domain), preferably the 1:10m file (~20 m accuracy).
  python3 tools/borders/build_borders.py --input path/to/ne_10m_admin_0_countries.geojson
  python3 tools/borders/build_borders.py --download [--trust-first-use]   # fetches SOURCE.json url once,
                                                                         # verifies its pinned sha256
The 1:50m file also works (coarser, ~0.5 km). Rings are Douglas-Peucker simplified (--tolerance, default
0.0002 deg ~ 20 m) and stored as varint deltas at 1e-6 deg. Binary layout (big endian):
  "FTB1" | u16 regionCount | region*  where region = u8 idLen, id utf8, u16 ringCount, ring*
  ring = u32 pointCount, then per point zigzag-varint (dLon, dLat) in 1e-6 deg from the previous point (first from 0,0).
The generator is deterministic: same input and tolerance give identical bytes.
"""
import argparse, hashlib, json, os, struct, sys, urllib.request

HERE = os.path.dirname(os.path.abspath(__file__))
OUT = os.path.join(HERE, "..", "..", "feature", "map", "src", "main", "resources", "fieldtick", "borders.bin")
SCALE = 1_000_000


def dp(pts, tol):
    n = len(pts)
    if n < 3:
        return pts
    keep = [False] * n
    keep[0] = keep[-1] = True
    stack = [(0, n - 1)]
    while stack:
        a, b = stack.pop()
        if b <= a + 1:
            continue
        ax, ay = pts[a]; bx, by = pts[b]
        dx, dy = bx - ax, by - ay
        L = dx * dx + dy * dy
        best, bi = -1.0, -1
        for i in range(a + 1, b):
            px, py = pts[i]
            if L == 0:
                d = (px - ax) ** 2 + (py - ay) ** 2
            else:
                t = max(0.0, min(1.0, ((px - ax) * dx + (py - ay) * dy) / L))
                d = (px - ax - t * dx) ** 2 + (py - ay - t * dy) ** 2
            if d > best:
                best, bi = d, i
        if best > tol * tol:
            keep[bi] = True
            stack.append((a, bi)); stack.append((bi, b))
    return [p for p, k in zip(pts, keep) if k]


def varint(n):
    z = (n << 1) ^ (n >> 63)
    out = bytearray()
    while True:
        b = z & 0x7F
        z >>= 7
        if z:
            out.append(b | 0x80)
        else:
            out.append(b)
            return bytes(out)


def touches(ring, bbox):
    s, w, n, e = bbox
    xs = [p[0] for p in ring]; ys = [p[1] for p in ring]
    return not (min(xs) > e or max(xs) < w or min(ys) > n or max(ys) < s)


def encode_ring(ring):
    pts = [(round(x * SCALE), round(y * SCALE)) for x, y in ring]
    dedup = [pts[0]]
    for p in pts[1:]:
        if p != dedup[-1]:
            dedup.append(p)
    if dedup[0] != dedup[-1]:
        dedup.append(dedup[0])
    if len(dedup) < 4:
        return None
    out = bytearray(struct.pack(">I", len(dedup)))
    px = py = 0
    for x, y in dedup:
        out += varint(x - px) + varint(y - py)
        px, py = x, y
    return bytes(out)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--input")
    ap.add_argument("--download", action="store_true")
    ap.add_argument("--trust-first-use", action="store_true")
    ap.add_argument("--tolerance", type=float, default=0.0002)
    ap.add_argument("--out", default=OUT)
    a = ap.parse_args()
    regions = {k: v for k, v in json.load(open(os.path.join(HERE, "regions.json"))).items() if not k.startswith("_")}
    if a.download:
        src = json.load(open(os.path.join(HERE, "SOURCE.json")))
        raw = urllib.request.urlopen(src["url"]).read()
        h = hashlib.sha256(raw).hexdigest()
        if src["sha256"] and h != src["sha256"]:
            sys.exit("sha256 mismatch: got %s expected %s" % (h, src["sha256"]))
        if not src["sha256"]:
            if not a.trust_first_use:
                sys.exit("SOURCE.json has no pinned sha256 (got %s); rerun with --trust-first-use after review" % h)
            print("pin this in SOURCE.json:", h)
        data = json.loads(raw)
    elif a.input:
        data = json.load(open(a.input))
    else:
        sys.exit("need --input or --download")
    by_name = {f["properties"].get("NAME") or f["properties"].get("name"): f for f in data["features"]}
    blob = bytearray(b"FTB1" + struct.pack(">H", len(regions)))
    for rid in sorted(regions):
        cfg = regions[rid]
        f = by_name[cfg["name"]]
        g = f["geometry"]
        polys = g["coordinates"] if g["type"] == "MultiPolygon" else [g["coordinates"]]
        rings = []
        for poly in polys:
            for ring in poly:
                if not touches(ring, cfg["bbox"]):
                    continue
                enc = encode_ring(dp([(p[0], p[1]) for p in ring], a.tolerance))
                if enc:
                    rings.append(enc)
        idb = rid.encode()
        blob += struct.pack(">B", len(idb)) + idb + struct.pack(">H", len(rings)) + b"".join(rings)
        print(rid, len(rings), "rings")
    os.makedirs(os.path.dirname(a.out), exist_ok=True)
    open(a.out, "wb").write(blob)
    print("wrote", a.out, len(blob), "bytes")


if __name__ == "__main__":
    main()
