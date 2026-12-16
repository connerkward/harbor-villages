package io.github.connerkward.ports;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Dock-first port town plan (pure: no Minecraft types, unit-tested). One large dock, one wide spine road running straight inland from the dock
 * plaza, side streets branching off it, buildings slotted flush on the street line.
 *
 * <p>Frame: {@code u} runs along the shore (side vector S), {@code v} toward the water (water vector W). The plaza is
 * {@link #PW} wide centred on u=0 and ends at row {@code vF} (its last dry row); the pier leaves at {@code vF+1}; the spine starts at
 * {@code vF-PD} and runs inland (decreasing v), row i at {@code v = vF - PD - i}.
 */
final class DockTownPlan {
    private DockTownPlan() {}

    static final int PW = 15, PD = 9, PL_MAX = 40, PL_MIN = 12, PL_LONG = 22, BERTH_ROWS = 10;
    static final int SPINE_W = 7, SIDE_W = 5, SPINE_MAX = 64, SPINE_MIN = 28, SIDE_MAX = 30, SIDE_MIN = 10;
    /** Spine rows kept flat at the dock end, around the market square and at each junction. */
    static final int MARKET_FROM = 12, MARKET_TO = 22;
    static final int[] JUNCTIONS = {26, 46};
    static final int NONE = Integer.MIN_VALUE;
    /** First few failing probes with the depth sequence along v (debug, logged by the command). */
    static final java.util.List<String> DEBUG = new java.util.ArrayList<>();
    /** Largest gap between the road surface and the natural ground at a row; beyond it the street ends. */
    static final int MAX_GAP = 3;

    /** The terrain the plan reads. All coordinates are world x/z. */
    interface Land {
        int sea();
        /** Reads must stay inside loaded chunks. */
        boolean loaded(int x, int z);
        /** Top y of the real ground; NONE if none. For water columns this is the seabed. */
        int ground(int x, int z);
        /** Depth of sea-level water over the column (0 = not water). */
        int depth(int x, int z);
        /** Inside another structure's box (village piece, wall, bridge...). */
        boolean blocked(int x, int z);
    }

    /** Frame: world(u, v) = o + u*S + v*W. S and W are unit axis vectors. */
    record Frame(int ox, int oz, int wx, int wz, int sx, int sz) {
        int x(int u, int v) { return ox + u * sx + v * wx; }
        int z(int u, int v) { return oz + u * sz + v * wz; }
    }

    /** Surface heights of a street, one per row, stopping where the ground stops following. Rows in {@code lock} never change level. */
    static int[] profile(int[] ground, int h0, boolean[] lock, int maxGap) {
        int h = h0, run = 2;
        int[] out = new int[ground.length];
        int n = 0;
        for (int i = 0; i < ground.length; i++) {
            if (ground[i] == NONE) break;
            int d = ground[i] - h;
            if (Math.abs(d) > maxGap) break;
            if (d != 0 && run >= 1 && !(lock != null && i < lock.length && lock[i])) { h += Integer.signum(d); run = 0; }
            else run++;
            out[n++] = h;
        }
        return Arrays.copyOf(out, n);
    }

    /** True where row i is the higher side of a one-block step (it becomes a stair block). */
    static boolean[] stairRows(int[] h) {
        boolean[] s = new boolean[h.length];
        for (int i = 0; i + 1 < h.length; i++) {
            if (h[i + 1] > h[i]) s[i + 1] = true;
            else if (h[i + 1] < h[i]) s[i] = true;
        }
        return s;
    }

    /** +1: the stair's high side is toward larger row index; -1: toward smaller. */
    static int stairFacing(int[] h, int i) {
        return i + 1 < h.length && h[i + 1] < h[i] ? -1 : 1;
    }

    /** A street: rows k = 0..n-1 along direction (tx, tz) from the world cell (x0, z0), half-width hw, surface heights h. */
    record Street(int x0, int z0, int tx, int tz, int hw, int[] h, String name) {
        int n() { return h.length; }
        /** Right-hand normal. */
        int nx() { return -tz; }
        int nz() { return tx; }
        int cx(int k, int m) { return x0 + k * tx + m * nx(); }
        int cz(int k, int m) { return z0 + k * tz + m * nz(); }
    }

    /** Result of a site evaluation. */
    record Site(Frame f, int vF, int h0, int pl, int width, String kind, double score, Street spine, List<Street> sides, String why) {}

    private static int median(int[] a, int n) {
        int[] c = Arrays.copyOf(a, n);
        Arrays.sort(c);
        return c[n / 2];
    }

    /** Median ground over the street's cross-section at row k; NONE if any column is water, blocked or unloaded. */
    static int rowGround(Land l, int x0, int z0, int tx, int tz, int hw, int k) {
        int[] g = new int[2 * hw + 1];
        for (int m = -hw; m <= hw; m++) {
            int x = x0 + k * tx + m * (-tz), z = z0 + k * tz + m * tx;
            if (!l.loaded(x, z) || l.blocked(x, z) || l.depth(x, z) > 0) return NONE;
            int y = l.ground(x, z);
            if (y == NONE || y < l.sea()) return NONE;
            g[m + hw] = y;
        }
        return median(g, g.length);
    }

    /** The side streets at the spine's junction rows. */
    private static List<Street> sides(Land l, Frame f, Street spine, int vF) {
        List<Street> out = new ArrayList<>();
        for (int j : JUNCTIONS) {
            if (j + 6 >= spine.n()) continue;
            for (int dir : new int[]{-1, 1}) {
                // row 0 of a side street is the cell just outside the spine's edge, on the junction row's centre line
                int u0 = dir * (SPINE_W / 2 + 1);
                int v0 = vF - PD - j;
                int x0 = f.x(u0, v0), z0 = f.z(u0, v0);
                int tx = dir * f.sx, tz = dir * f.sz;
                int[] g = new int[SIDE_MAX];
                for (int k = 0; k < SIDE_MAX; k++) g[k] = rowGround(l, x0, z0, tx, tz, SIDE_W / 2, k);
                int[] h = profile(g, spine.h()[j], null, MAX_GAP);
                if (h.length >= SIDE_MIN) out.add(new Street(x0, z0, tx, tz, SIDE_W / 2, h, "side" + j + (dir > 0 ? "R" : "L")));
            }
        }
        return out;
    }

    /**
     * Evaluates one site: the shore point {@code (sx, sz)} faced by water vector (wx, wz). Returns null with the reason in {@code why[0]}.
     */
    static Site evaluate(Land l, int shx, int shz, int wx, int wz, String[] why) {
        int sea = l.sea();
        int sxv = wz, szv = -wx;   // side = what Rotation maps local +x to when it maps local +z to W (kit templates share this frame)
        Frame f = new Frame(shx, shz, wx, wz, sxv, szv);
        // plaza front row: the furthest dry row across the pier columns (the rest of the plaza width is graded or reclaimed to it)
        int vF = Integer.MIN_VALUE;
        for (int u = -3; u <= 3; u++) {
            int last = Integer.MIN_VALUE;
            for (int v = 8; v >= -8; v--) {
                int x = f.x(u, v), z = f.z(u, v);
                if (!l.loaded(x, z) || !l.loaded(f.x(u, v + 1), f.z(u, v + 1))) { why[0] = "unloaded"; return null; }
                if (l.depth(x, z) == 0 && l.depth(f.x(u, v + 1), f.z(u, v + 1)) > 0) { last = v; break; }
            }
            if (last == Integer.MIN_VALUE) {
                if (DEBUG.size() < 6) {
                    StringBuilder q = new StringBuilder("shore " + shx + "," + shz + " w " + wx + "," + wz + " u" + u + " v8..-8: ");
                    for (int v = 8; v >= -8; v--) q.append(l.depth(f.x(u, v), f.z(u, v)) > 0 ? 'W' : l.ground(f.x(u, v), f.z(u, v)) == NONE ? '?' : (char) ('0' + Math.max(0, Math.min(9, l.ground(f.x(u, v), f.z(u, v)) - l.sea() + 2))));
                    DEBUG.add(q.toString());
                }
                why[0] = "no shoreline across the pier columns"; return null;
            }
            vF = Math.max(vF, last);
        }
        // plaza ground: dry or shallow (reclaimed); not a cliff
        int wet = 0;
        int[] pg = new int[PW * PD];
        int np = 0;
        for (int u = -PW / 2; u <= PW / 2; u++) for (int v = vF - PD + 1; v <= vF; v++) {
            int x = f.x(u, v), z = f.z(u, v);
            if (!l.loaded(x, z) || l.blocked(x, z)) { why[0] = "plaza blocked"; return null; }
            if (l.depth(x, z) > 0) { if (l.depth(x, z) > 5) { why[0] = "plaza too deep"; return null; } wet++; continue; }
            int y = l.ground(x, z);
            if (y == NONE || y > sea + 6) { why[0] = "plaza ground"; return null; }
            if (np < pg.length) pg[np++] = y;
        }
        if (np < 40 || wet > 30) { why[0] = "plaza wet/empty"; return null; }
        int h0 = Math.max(sea, Math.min(sea + 2, median(pg, np)));
        // water in front. A shallow flat is bridged by a longer pier: the pier ends BERTH_ROWS past the
        // first row from which the 7-wide corridor stays at least 3 deep; at most PL_MAX long.
        int pl = -1, deepFrom = -1, runDeep = 0;
        for (int v = vF + 1; v <= vF + PL_MAX && pl < 0; v++) {
            boolean deep = true;
            for (int u = -3; u <= 3 && deep; u++) {
                int x = f.x(u, v), z = f.z(u, v);
                if (!l.loaded(x, z) || l.blocked(x, z) || l.depth(x, z) < 3) deep = false;
            }
            if (deep) { if (runDeep++ == 0) deepFrom = v; if (runDeep >= BERTH_ROWS) pl = v - vF; }
            else { runDeep = 0; deepFrom = -1; int x = f.x(0, v), z = f.z(0, v); if (!l.loaded(x, z) || l.depth(x, z) < 1) { why[0] = "pier corridor ends in shallows/land"; return null; } }
        }
        if (pl < PL_MIN) pl = PL_MIN;
        if (pl < 0 || deepFrom < 0) { why[0] = "no deep berth within " + PL_MAX; return null; }
        int run = 0;
        for (int v = vF + 1; v <= vF + PortManager.RUN_CAP; v++) {
            int x = f.x(0, v), z = f.z(0, v);
            if (!l.loaded(x, z)) { run = PortManager.RUN_CAP; break; }
            if (l.depth(x, z) < 1) break;
            run++;
        }
        int width = run;
        pl = Math.max(pl, Math.min(PL_LONG, width - 12));   // a large dock: 22 long where the water allows
        if (width < pl + 8) { why[0] = "water across only " + width; return null; }
        int ok = 0, tot = 0;
        for (int v = vF + 1; v <= vF + pl; v++) for (int u = -4; u <= 4; u++) {
            int x = f.x(u, v), z = f.z(u, v);
            tot++;
            if (l.loaded(x, z) && l.depth(x, z) >= 2) ok++;
        }
        double seaShare = ok / (double) tot;
        // spine: straight inland from the plaza centre
        int x0 = f.x(0, vF - PD), z0 = f.z(0, vF - PD), tx = -wx, tz = -wz;
        int[] g = new int[SPINE_MAX];
        for (int k = 0; k < SPINE_MAX; k++) g[k] = rowGround(l, x0, z0, tx, tz, SPINE_W / 2, k);
        boolean[] lock = new boolean[SPINE_MAX];
        for (int k = 0; k < SPINE_MAX; k++) {
            lock[k] = k < 2 || k >= MARKET_FROM - 1 && k <= MARKET_TO + 1;
            for (int j : JUNCTIONS) if (Math.abs(k - j) <= 3) lock[k] = true;
        }
        int[] h = profile(g, h0, lock, MAX_GAP);
        if (h.length < SPINE_MIN) { why[0] = "spine only " + h.length + " rows"; return null; }
        Street spine = new Street(x0, z0, tx, tz, SPINE_W / 2, h, "spine");
        List<Street> sd = sides(l, f, spine, vF);
        double flat = 0;
        for (int i = 1; i < h.length; i++) flat += Math.abs(g[i] - g[i - 1]);
        flat = 1 - Math.min(1, flat / h.length / 1.2);
        double score = 0.45 * Math.min(1, h.length / 60.0) + 0.25 * seaShare + 0.15 * flat + 0.15 * Math.min(1, sd.size() / 3.0);
        String kind = width < PortManager.RIVER_MAX ? "river" : width < PortManager.LAKE_MAX ? "lake/bay" : "sea";
        return new Site(f, vF, h0, pl, width, kind, score, spine, sd, "spine " + h.length + ", sides " + sd.size() + ", water across " + width + ", wet plaza " + wet);
    }

    /** Best site near (cx, cz) within {@code radius}: lattice of shore probes in four directions. */
    static Site search(Land l, int cx, int cz, int radius, java.util.Map<String, Integer> tally) {
        Site best = null;
        java.util.HashSet<Long> seen = new java.util.HashSet<>();
        int[][] ws = {{0, 1}, {0, -1}, {1, 0}, {-1, 0}};
        String[] why = new String[1];
        for (int dx = -radius; dx <= radius; dx += 4) for (int dz = -radius; dz <= radius; dz += 4) {
            int x = cx + dx, z = cz + dz;
            if (!l.loaded(x, z) || l.depth(x, z) > 0) continue;
            int y = l.ground(x, z);
            if (y == NONE || y < l.sea() - 1 || y > l.sea() + 6) continue;
            for (int[] w : ws) {
                // walk toward the water to the shore
                int sx = x, sz = z;
                boolean found = false;
                for (int t = 0; t < 24; t++) {
                    int nx = x + w[0] * (t + 1), nz = z + w[1] * (t + 1);
                    if (!l.loaded(nx, nz)) break;
                    if (l.depth(nx, nz) > 0) { sx = x + w[0] * t; sz = z + w[1] * t; found = true; break; }
                }
                if (!found) continue;
                // snap the shore point so neighbouring probes do not re-evaluate the same site
                long key = (((long) (Math.floorDiv(sx, 6)) & 0xFFFFFFL) << 28) ^ ((long) (Math.floorDiv(sz, 6)) & 0xFFFFFFFL) ^ ((long) (w[0] * 2 + w[1] + 3) << 56);
                if (!seen.add(key)) continue;
                why[0] = null;
                Site s = evaluate(l, sx, sz, w[0], w[1], why);
                if (s == null) { if (tally != null) tally.merge(String.valueOf(why[0]).replaceAll("[0-9]+", "N"), 1, Integer::sum); continue; }
                if (best == null || s.score() > best.score()) best = s;
            }
        }
        return best;
    }
}
