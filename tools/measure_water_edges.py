"""Re-measure every WATER edge of a caravan-roads graph.json on the generated world (offline, from region files).

Usage: python3 measure_water_edges.py <world dir> <graph.json | ports_graph.dat> [out.json]
  (a .dat argument measures every ports route, published or not, with its verified/REJECTED status)

Walks each edge polyline block by block (integer steps, the same walk as RouteVerifier and the 2026-12-04 traversal
sampler) and, per block, reads from the .mca files:
  depth  = wet blocks from y62 (sea - 1) down; wet = water, kelp, seagrass, bubble column, or waterlogged
  wD     = contiguous columns >= D deep through the block, perpendicular to the segment (D = class depth bar), reach 64
  class  = highest c with depth >= D_c and wD_c >= W_c   (1: 4w x 2d, 2: 12w x 3d, 3: 24w x 5d)
This is independent of the mod's own check (different reader, wet-walk depth instead of the OCEAN_FLOOR heightmap,
perpendicular reach 64 instead of 24). Reports land points, min width/depth, measured class vs claimed class.
"""
import io, json, math, os, sys, zlib
import nbtlib

SURF = 62
WET = ('water', 'kelp', 'seagrass', 'bubble_column')
CLASS = {1: (4, 2), 2: (12, 3), 3: (24, 5)}


class World:
    def __init__(self, region_dir):
        self.dir, self.chunks = region_dir, {}

    def _load(self, cx, cz):
        p = os.path.join(self.dir, f'r.{cx >> 5}.{cz >> 5}.mca')
        if not os.path.exists(p):
            return None
        with open(p, 'rb') as f:
            f.seek(4 * ((cx & 31) + (cz & 31) * 32))
            loc = int.from_bytes(f.read(4), 'big')
            if loc >> 8 == 0:
                return None
            f.seek((loc >> 8) * 4096)
            ln = int.from_bytes(f.read(4), 'big')
            comp = f.read(1)[0]
            data = f.read(ln - 1)
        nbt = nbtlib.File.parse(io.BytesIO(zlib.decompress(data) if comp == 2 else data))
        secs = {}
        for s in nbt.get('sections', []):
            bs = s.get('block_states')
            if bs is None:
                continue
            pal = [str(e['Name']) + ('[' + ','.join(f'{k}={v}' for k, v in e['Properties'].items()) + ']' if 'Properties' in e else '')
                   for e in bs['palette']]
            d = bs.get('data')
            secs[int(s['Y'])] = (pal, [int(x) & 0xFFFFFFFFFFFFFFFF for x in d] if d is not None else None)
        return dict(status=str(nbt.get('Status', '')), secs=secs)

    def chunk(self, cx, cz):
        if (cx, cz) not in self.chunks:
            self.chunks[(cx, cz)] = self._load(cx, cz)
        return self.chunks[(cx, cz)]

    def full(self, x, z):
        c = self.chunk(x >> 4, z >> 4)
        return c is not None and c['status'] == 'minecraft:full'

    def block(self, x, y, z):
        c = self.chunk(x >> 4, z >> 4)
        if c is None:
            return None
        s = c['secs'].get(y >> 4)
        if s is None:
            return 'minecraft:air'
        pal, d = s
        if d is None:
            return pal[0]
        bits = max(4, math.ceil(math.log2(len(pal))))
        per = 64 // bits
        i = ((y & 15) * 16 + (z & 15)) * 16 + (x & 15)
        return pal[(d[i // per] >> ((i % per) * bits)) & ((1 << bits) - 1)]


def wet(b):
    return b is not None and (any(w in b for w in WET) or 'waterlogged=true' in b)


def unpack(v):
    """BlockPos.asLong -> (x, y, z)."""
    v = int(v) & ((1 << 64) - 1)
    s = lambda x, bits: x - (1 << bits) if x >= (1 << (bits - 1)) else x
    return [s(v >> 38, 26), s(v & 0xFFF, 12), s((v >> 12) & 0x3FFFFFF, 26)]


def routes_as_graph(dat):
    """ports_graph.dat routes (incl. unpublished/rejected ones) in graph.json edge shape."""
    st = {0: 'unverified', 1: 'verified', -1: 'REJECTED'}
    edges = []
    for r in nbtlib.load(dat)['data']['routes']:
        edges.append(dict(id=f"route {int(r['fromKey'])} -> {int(r['toKey'])} [{st.get(int(r.get('verified', 0)), '?')}]",
                          a=str(int(r['fromKey'])), b=str(int(r['toKey'])), kind='WATER', maxVesselClass=int(r['class']),
                          bottleneckWidth=int(r['width']), bottleneckDepth=int(r['depth']), polyline=[unpack(p) for p in r['line']]))
    return dict(edges=edges)


def main():
    W = World(os.path.join(sys.argv[1], 'region'))
    g = routes_as_graph(sys.argv[2]) if sys.argv[2].endswith('.dat') else json.load(open(sys.argv[2]))
    cache = {}

    def depth(x, z):
        k = (x, z)
        if k not in cache:
            if not W.full(x, z):
                cache[k] = None
            else:
                d, y = 0, SURF
                while y > -64 and wet(W.block(x, y, z)):
                    d += 1
                    y -= 1
                cache[k] = d
        return cache[k]

    def width(x, z, ux, uz, need, lim=64):
        if (depth(x, z) or 0) < need:
            return 0
        w = 1
        for s in (1, -1):
            for k in range(1, lim + 1):
                dd = depth(round(x + s * ux * k), round(z + s * uz * k))
                if dd is None or dd < need:
                    break
                w += 1
        return w

    out = []
    for e in g['edges']:
        if e.get('kind') != 'WATER':
            continue
        L = [(p[0], p[2]) for p in e['polyline']]
        dense = []
        for i, (a, b) in enumerate(zip(L, L[1:])):
            n = max(abs(b[0] - a[0]), abs(b[1] - a[1]))
            for k in range(n):
                dense.append((a[0] + (b[0] - a[0]) * k // n, a[1] + (b[1] - a[1]) * k // n, i))
        dense.append((L[-1][0], L[-1][1], max(0, len(L) - 2)))
        rows = []
        for x, z, seg in dense:
            a, b = L[seg], L[min(seg + 1, len(L) - 1)]
            dx, dz = b[0] - a[0], b[1] - a[1]
            n = math.hypot(dx, dz) or 1
            ux, uz = -dz / n, dx / n
            d = depth(x, z)
            r = dict(x=x, z=z, depth=d, surf=W.block(x, SURF, z))
            c = 0
            for t, (cw, cd) in CLASS.items():
                r[f'w{cd}'] = width(x, z, ux, uz, cd)
                if d is not None and d >= cd and r[f'w{cd}'] >= cw:
                    c = t
            r['cls'] = c
            rows.append(r)
        known = [r for r in rows if r['depth'] is not None]
        claimed = e.get('maxVesselClass', 0)
        cw, cd = CLASS.get(claimed, (0, 0))
        dry = [r for r in known if r['depth'] == 0]
        vert_dry = [p for p in L if depth(p[0], p[1]) == 0]
        below = [r for r in known if r['cls'] < claimed]
        meas_cls = min((r['cls'] for r in known), default=None)
        rec = dict(id=e['id'], a=e['a'], b=e['b'], claimed=claimed, claimedW=e.get('bottleneckWidth'), claimedD=e.get('bottleneckDepth'),
                   points=len(L), samples=len(rows), ungenerated=len(rows) - len(known), dry=len(dry), dry_vertices=len(vert_dry),
                   min_depth=min((r['depth'] for r in known), default=None),
                   min_w_at_claimed_depth=min((r[f'w{cd}'] for r in known), default=None) if claimed else None,
                   measured_class=meas_cls, below_claimed=len(below), overclaim=meas_cls is not None and claimed > meas_cls,
                   first_dry=[(r['x'], r['z'], r['surf']) for r in dry[:5]], first_below=[(r['x'], r['z'], r['depth'], r.get(f'w{cd}')) for r in below[:5]],
                   start=L[0], end=L[-1])
        out.append(rec)
        print(f"{rec['id']}: claimed class {claimed} ({rec['claimedW']}w x {rec['claimedD']}d), {rec['points']} pts, {rec['samples']} blocks, "
              f"ungenerated {rec['ungenerated']} | dry blocks {rec['dry']} (vertices {rec['dry_vertices']}) | min depth {rec['min_depth']} | "
              f"min w@{cd} {rec['min_w_at_claimed_depth']} | measured class {meas_cls} | blocks below claimed {len(below)} | "
              f"OVERCLAIM {rec['overclaim']} | first dry {rec['first_dry'][:3]} | first below {rec['first_below'][:3]}")
    if len(sys.argv) > 3:
        json.dump(out, open(sys.argv[3], 'w'), indent=1)


if __name__ == '__main__':
    main()
