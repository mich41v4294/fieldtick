#!/usr/bin/env python3
"""Builds feature/map/src/main/resources/fieldtick/borders.bin, the polygon masks used by
MapProxy to make LiDAR tiles transparent outside their provider's country.

Source: OpenStreetMap admin_level=2 boundary relations, an Overpass `out geom` snapshot described in
SOURCE.json (query, base timestamp, sha256). (c) OpenStreetMap contributors, ODbL 1.0: borders.bin is a
derivative database and is therefore also offered under the ODbL (see tools/borders/DATA_LICENCE.md).

  python3 -I tools/borders/build_borders.py --input path/to/osm-admin2.json

The input must match the sha256 pinned in SOURCE.json (a different file is refused). The 54 MB snapshot
is not committed; SOURCE.json says how to fetch it again.

How it works
  * Neighbouring countries share the same OSM border ways. Every way is simplified ONCE (Douglas-Peucker,
    metric tolerance, endpoints kept), so a border shared by two countries gets identical vertices on both
    sides: the two masks meet exactly (no gap, no overlap).
  * Rings are assembled from the simplified ways, rings that do not touch the provider box are dropped
    (overseas pieces), the rest is clipped to the box padded by --pad degrees.
  * The Overpass file carries no way tags, so coasts/maritime limits cannot be told apart; by default every
    way uses --tolerance (10 m, about one z14 pixel); --tolerance-solo can coarsen ways used by only one
    relation (saves little: tried 40 m, -10 percent).
Binary layout (big endian), unchanged FTB1:
  "FTB1" | u16 regionCount | region*  where region = u8 idLen, id utf8, u16 ringCount, ring*
  ring = u32 pointCount, then per point zigzag-varint (dLon, dLat) in 1e-6 deg from the previous point (first from 0,0).
Deterministic: same input and options give identical bytes.
"""
import argparse, hashlib, json, math, os, struct, sys

HERE = os.path.dirname(os.path.abspath(__file__))
OUT = os.path.join(HERE, "..", "..", "feature", "map", "src", "main", "resources", "fieldtick", "borders.bin")
SCALE = 1_000_000
M_PER_DEG = 111_320.0


def dp(pts, tol_deg):
    """Douglas-Peucker on [(lon, lat)] with x scaled by cos(mean lat), tolerance in degrees of latitude."""
    n = len(pts)
    if n < 3:
        return pts
    k = math.cos(math.radians(sum(p[1] for p in pts) / n))
    xy = [(p[0] * k, p[1]) for p in pts]
    keep = [False] * n
    keep[0] = keep[-1] = True
    stack = [(0, n - 1)]
    t2 = tol_deg * tol_deg
    while stack:
        a, b = stack.pop()
        if b <= a + 1:
            continue
        ax, ay = xy[a]; bx, by = xy[b]
        dx, dy = bx - ax, by - ay
        L = dx * dx + dy * dy
        best, bi = -1.0, -1
        for i in range(a + 1, b):
            px, py = xy[i]
            if L == 0:
                d = (px - ax) ** 2 + (py - ay) ** 2
            else:
                t = max(0.0, min(1.0, ((px - ax) * dx + (py - ay) * dy) / L))
                d = (px - ax - t * dx) ** 2 + (py - ay - t * dy) ** 2
            if d > best:
                best, bi = d, i
        if best > t2:
            keep[bi] = True
            stack.append((a, bi)); stack.append((bi, b))
    return [p for p, kp in zip(pts, keep) if kp]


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


def assemble(ways):
    """Joins way polylines [(lon, lat)] end to end into closed rings. Returns (rings, unclosed_count)."""
    by_end = {}
    for i, w in enumerate(ways):
        by_end.setdefault(w[0], []).append(i)
        by_end.setdefault(w[-1], []).append(i)
    used = [False] * len(ways)
    rings, bad = [], 0
    for s in range(len(ways)):
        if used[s]:
            continue
        used[s] = True
        ring = list(ways[s])
        while ring[0] != ring[-1]:
            nxt = None
            for j in by_end.get(ring[-1], []):
                if not used[j]:
                    nxt = j
                    break
            if nxt is None:
                break
            used[nxt] = True
            w = ways[nxt]
            ring += (w[1:] if w[0] == ring[-1] else w[::-1][1:])
        if ring[0] == ring[-1]:
            rings.append(ring)
        else:
            bad += 1
    return rings, bad


def clip_ring(ring, s, w, n, e):
    """Sutherland-Hodgman clip of a closed ring to the box; returns None when nothing is left."""
    pts = ring[:-1] if ring[0] == ring[-1] else ring
    def clip(pts, inside, inter):
        out = []
        for i, cur in enumerate(pts):
            prev = pts[i - 1]
            ci, pi = inside(cur), inside(prev)
            if ci:
                if not pi:
                    out.append(inter(prev, cur))
                out.append(cur)
            elif pi:
                out.append(inter(prev, cur))
        return out
    def ix(x):
        return lambda a, b: (x, a[1] + (b[1] - a[1]) * (x - a[0]) / (b[0] - a[0]))
    def iy(y):
        return lambda a, b: (a[0] + (b[0] - a[0]) * (y - a[1]) / (b[1] - a[1]), y)
    for inside, inter in ((lambda p: p[0] >= w, ix(w)), (lambda p: p[0] <= e, ix(e)),
                          (lambda p: p[1] >= s, iy(s)), (lambda p: p[1] <= n, iy(n))):
        pts = clip(pts, inside, inter)
        if not pts:
            return None
    pts.append(pts[0])
    return pts


def touches(ring, bbox):
    s, w, n, e = bbox
    xs = [p[0] for p in ring]; ys = [p[1] for p in ring]
    return not (min(xs) > e or max(xs) < w or min(ys) > n or max(ys) < s)


def inside_box(ring, bbox):
    s, w, n, e = bbox
    return all(w <= p[0] <= e and s <= p[1] <= n for p in ring)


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
    ap.add_argument("--input", required=True, help="Overpass JSON snapshot (see SOURCE.json)")
    ap.add_argument("--tolerance", type=float, default=10.0, help="metres, ways shared by two countries")
    ap.add_argument("--tolerance-solo", type=float, default=10.0, help="metres, ways used by one relation only")
    ap.add_argument("--pad", type=float, default=0.1, help="degrees added to the provider box before clipping")
    ap.add_argument("--max-bytes", type=int, default=800_000, help="size guard")
    ap.add_argument("--out", default=OUT)
    a = ap.parse_args()
    src = json.load(open(os.path.join(HERE, "SOURCE.json")))
    raw = open(a.input, "rb").read()
    h = hashlib.sha256(raw).hexdigest()
    if h != src["sha256"]:
        sys.exit("sha256 mismatch: got %s expected %s (SOURCE.json)" % (h, src["sha256"]))
    data = json.loads(raw)
    rels = {e["id"]: e for e in data["elements"] if e["type"] == "relation"}
    regions = {k: v for k, v in json.load(open(os.path.join(HERE, "regions.json"))).items() if not k.startswith("_")}

    # Way usage across relations, original geometry per way.
    geom, users = {}, {}
    for rid, rel in rels.items():
        for m in rel["members"]:
            if m["type"] == "way" and m["role"] in ("outer", "inner", ""):
                geom.setdefault(m["ref"], [(g["lon"], g["lat"]) for g in m["geometry"]])
                users.setdefault(m["ref"], set()).add(rid)
    simp = {}
    for ref in sorted(geom):
        tol = a.tolerance if len(users[ref]) > 1 else a.tolerance_solo
        simp[ref] = dp(geom[ref], tol / M_PER_DEG)

    blob = bytearray(b"FTB1" + struct.pack(">H", len(regions)))
    cache = {}
    for rid_key in sorted(regions):
        cfg = regions[rid_key]
        rel = rels[cfg["osm_relation"]]
        if cfg["osm_relation"] not in cache:
            ways = [simp[m["ref"]] for m in rel["members"] if m["type"] == "way" and m["role"] in ("outer", "inner", "")]
            rings, bad = assemble(ways)
            cache[cfg["osm_relation"]] = (rings, bad)
        rings, bad = cache[cfg["osm_relation"]]
        s, w, n, e = cfg["bbox"]
        pad = (s - a.pad, w - a.pad, n + a.pad, e + a.pad)
        enc, pts_total, unclosed_in_box = [], 0, 0
        for ring in rings:
            if not touches(ring, cfg["bbox"]):
                continue
            r = ring if inside_box(ring, pad) else clip_ring(ring, *pad)
            if r is None:
                continue
            b = encode_ring(r)
            if b:
                enc.append(b)
                pts_total += struct.unpack(">I", b[:4])[0]
        if bad:
            print("warning: %s: %d unclosed way chains (ignored)" % (rid_key, bad))
        idb = rid_key.encode()
        blob += struct.pack(">B", len(idb)) + idb + struct.pack(">H", len(enc)) + b"".join(enc)
        print("%-6s rings=%d points=%d bytes=%d" % (rid_key, len(enc), pts_total, sum(map(len, enc))))
    if len(blob) > a.max_bytes:
        sys.exit("borders.bin would be %d bytes, over the %d guard" % (len(blob), a.max_bytes))
    os.makedirs(os.path.dirname(a.out), exist_ok=True)
    open(a.out, "wb").write(blob)
    print("wrote", os.path.relpath(a.out), len(blob), "bytes")


if __name__ == "__main__":
    main()
