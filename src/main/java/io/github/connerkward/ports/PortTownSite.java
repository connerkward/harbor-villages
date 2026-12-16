package io.github.connerkward.ports;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.IntBinaryOperator;

/**
 * Coast detection for the port town structure (MM-D507 Q201 B). A structure start fires once per random-spread cell, and a chunk picked
 * blindly is good coast only 1-3% of the time, so the start looks around itself: a coarse grid of ground heights (the column's
 * ocean floor, sea level and below = water) is scanned for flat-enough dry pads near deep water, and the best few are handed to the exact
 * probe in {@link PortTown}. Thinning to {@link #MIN_APART} blocks between towns is a deterministic local-maximum rule on a hash priority
 * over the raw sites of nearby cells, so no town ever has another within that distance and the answer does not depend on generation order.
 * Pure (heights come in as a function), so it is unit-testable.
 */
final class PortTownSite {
    private PortTownSite() {}

    /** Matches data/tradewind_harbor_villages/worldgen/structure_set/port_towns.json. */
    static final int SPACING = 14, SEPARATION = 9;
    static final int SALT = 1347263081;
    /** Towns are at least this far apart (blocks). */
    static final int MIN_APART = 350;
    /** Coarse scan: radius around the start chunk centre (a structure's pieces must lie within 8 chunks of its start, the town reaches ~60 out) and step. */
    static final int DEFAULT_RADIUS = 64, STEP = 8;
    static final int MAX_CANDIDATES = 6;

    /** A site: the land point, the quarter turn (0 +z, 1 -x, 2 -z, 3 +x = Rotation.NONE, CLOCKWISE_90, CLOCKWISE_180, COUNTERCLOCKWISE_90) toward the water, and its score (lower is better). */
    record Cand(int x, int z, int dir, int shore, int range, double score) {}

    static final int[][] DIR = {{0, 1}, {-1, 0}, {0, -1}, {1, 0}};

    /**
     * Candidate coast sites around (cx, cz). {@code top} = ocean-floor top of a column (y of the topmost solid block). A candidate stands on
     * ground sea..sea+10 high, sits on a pad whose 24x24 height range is at most {@code maxRange} (the town grades the rest), has the shore
     * {@link #MIN_SHORE}..{@link #MAX_SHORE} blocks away along {@code dir}, and has water at least 4 deep (T2: 3) in front and a large body beyond it.
     */
    static final int MIN_SHORE = 6, MAX_SHORE = 40;

    /** Coarse grid step for pad candidates (was 8: 289 points at radius 64; 16 gives 81 and a 24x24 pad is still hit). */
    static final int GRID = 16;
    /** Shore probe step. APPROXIMATION: was 2 blocks from 8 (17 samples/dir); now 4 (9/dir). PortTown.exactShore re-probes the winner at 1 block. */
    static final int SHORE_STEP = 4;

    static List<Cand> scan(IntBinaryOperator top, int sea, int cx, int cz, int radius, int maxRange) {
        List<Cand> out = new ArrayList<>();
        // Cheapest tests first, each failing the point as early as possible: ground height (1 sample), shore per direction
        // (<= 9), deep water ahead (<= 12, early exit), and only then the pad range (9 samples).
        for (int dx = -radius; dx <= radius; dx += GRID) {
            for (int dz = -radius; dz <= radius; dz += GRID) {
                int x = cx + dx, z = cz + dz;
                int h = top.applyAsInt(x, z);
                if (h < sea || h > sea + 10) continue;
                int bestD = -1, bestShore = 0;
                for (int d = 0; d < 4; d++) {
                    int shore = shoreDistance(top, sea, x, z, d);
                    if (shore < MIN_SHORE) continue;
                    if (!deepAhead(top, sea, x, z, d, shore)) continue;
                    if (bestD < 0 || shore < bestShore) { bestD = d; bestShore = shore; }
                }
                if (bestD < 0) continue;
                int range = padRange(top, x, z);
                if (range > maxRange) continue;
                out.add(new Cand(x, z, bestD, bestShore, range, bestShore + range * 3.0 + Math.hypot(dx, dz) * 0.1));
            }
        }
        out.sort(Comparator.comparingDouble(Cand::score));
        return out.size() > MAX_CANDIDATES ? new ArrayList<>(out.subList(0, MAX_CANDIDATES)) : out;
    }

    /** Height range over a 24x24 pad centred on (x, z). APPROXIMATION: sampled every 12 blocks (3x3 = 9 samples; was every 6, 5x5 = 25). */
    static int padRange(IntBinaryOperator top, int x, int z) {
        int lo = Integer.MAX_VALUE, hi = Integer.MIN_VALUE;
        for (int a = -12; a <= 12; a += 12)
            for (int b = -12; b <= 12; b += 12) {
                int h = top.applyAsInt(x + a, z + b);
                lo = Math.min(lo, h);
                hi = Math.max(hi, h);
            }
        return hi - lo;
    }

    /** First t (0..MAX_SHORE) along dir whose column is below sea - 1 (water), or -1 if none. */
    static int shoreDistance(IntBinaryOperator top, int sea, int x, int z, int dir) {
        for (int t = STEP; t <= MAX_SHORE; t += SHORE_STEP) {
            int h = top.applyAsInt(x + DIR[dir][0] * t, z + DIR[dir][1] * t);
            if (h < sea - 1) return t;
            if (h > sea + 12) return -1;   // a hill in the way: not a beach
        }
        return -1;
    }

    /** Water test for the coarse (biome-only) site. */
    interface Water { boolean at(int x, int z); }

    static final int COARSE_GRID = 32;

    /**
     * Biome-only site of a cell: land points on a 32-block grid within radius of (cx, cz) with water (ocean/river/beach biome) 16..64 blocks out
     * along one of four directions and again 32 blocks beyond it (a large body). Best = nearest water, then nearest the centre. At most 25 x 21
     * biome lookups, no height samples. The returned shore is the coarse (16-block) estimate.
     */
    static Cand coarse(Water water, int cx, int cz, int radius) {
        Cand best = null;
        for (int dx = -radius; dx <= radius; dx += COARSE_GRID)
            for (int dz = -radius; dz <= radius; dz += COARSE_GRID) {
                int x = cx + dx, z = cz + dz;
                if (water.at(x, z)) continue;
                for (int d = 0; d < 4; d++) {
                    for (int t = 16; t <= 64; t += 16) {
                        if (!water.at(x + DIR[d][0] * t, z + DIR[d][1] * t)) continue;
                        if (water.at(x + DIR[d][0] * (t + 32), z + DIR[d][1] * (t + 32))) {
                            double score = t + Math.hypot(dx, dz) * 0.1;
                            if (best == null || score < best.score()) best = new Cand(x, z, d, t, 0, score);
                        }
                        break;
                    }
                }
            }
        return best;
    }

    /** Fine siting around a coarse site along its own direction only: the site itself and 4 points 12 blocks around it, first that passes. At most 5 x 31 height lookups. Null if none. */
    static Cand fine(IntBinaryOperator top, int sea, Cand c, int maxRange) {
        int[][] off = {{0, 0}, {12, 0}, {-12, 0}, {0, 12}, {0, -12}};
        for (int[] o : off) {
            int x = c.x() + o[0], z = c.z() + o[1];
            int h = top.applyAsInt(x, z);
            if (h < sea || h > sea + 10) continue;
            int shore = shoreDistance(top, sea, x, z, c.dir());
            if (shore < MIN_SHORE || !deepAhead(top, sea, x, z, c.dir(), shore)) continue;
            int range = padRange(top, x, z);
            if (range > maxRange) continue;
            return new Cand(x, z, c.dir(), shore, range, shore + range * 3.0);
        }
        return null;
    }

    /** Water in front: 3 columns across, 3..18 out past the shore, at least 4 deep; and a large body: 2 of 3 columns 30..60 out below sea - 3. */
    static boolean deepAhead(IntBinaryOperator top, int sea, int x, int z, int dir, int shore) {
        int sx = -DIR[dir][1], sz = DIR[dir][0];
        for (int t = shore + 3; t <= shore + 18; t += 5)
            for (int s = -10; s <= 10; s += 10)
                if (top.applyAsInt(x + DIR[dir][0] * t + sx * s, z + DIR[dir][1] * t + sz * s) > sea - 4) return false;
        int deep = 0;
        for (int t = shore + 30; t <= shore + 60; t += 15)
            if (top.applyAsInt(x + DIR[dir][0] * t, z + DIR[dir][1] * t) < sea - 3) deep++;
        return deep >= 2;
    }

    // ---- placement grid and thinning ----

    /** Vanilla random_spread (linear) start chunk of cell (i, j): same maths as RandomSpreadStructurePlacement.getPotentialStructureChunk. */
    static int[] startChunk(long seed, int i, int j) {
        net.minecraft.world.level.levelgen.WorldgenRandom r = new net.minecraft.world.level.levelgen.WorldgenRandom(new net.minecraft.world.level.levelgen.LegacyRandomSource(0L));
        r.setLargeFeatureWithSalt(seed, i, j, SALT);
        int k = SPACING - SEPARATION;
        return new int[]{i * SPACING + r.nextInt(k), j * SPACING + r.nextInt(k)};
    }

    /** Deterministic priority of a cell's site (higher wins). */
    static long priority(long seed, int i, int j) {
        long h = seed * 0x9E3779B97F4A7C15L + i * 0xC2B2AE3D27D4EB4FL + j * 0x165667B19E3779F9L;
        h ^= h >>> 33; h *= 0xFF51AFD7ED558CCDL; h ^= h >>> 33;
        return h;
    }

    /** Lower bound on the distance from (x, z) to any site cell (i, j) can have: its start chunk plus the scan radius (64) around the chunk centre. Conservative. */
    static double cellDistance(int x, int z, int i, int j) {
        int pad = 64 + 8;
        int lo = SPACING * 16, span = (SPACING - SEPARATION) * 16;
        int x0 = i * lo - pad, x1 = i * lo + span + pad, z0 = j * lo - pad, z1 = j * lo + span + pad;
        int ddx = x < x0 ? x0 - x : Math.max(0, x - x1), ddz = z < z0 ? z0 - z : Math.max(0, z - z1);
        return Math.hypot(ddx, ddz);
    }

    /**
     * Is the site at (x, z) of cell (i, j) kept? It is dropped when any other cell within reach has a raw site closer than {@link #MIN_APART}
     * with a higher priority (ties broken by cell order). Local-maximum rule: no two kept sites are closer than MIN_APART.
     * @param raw raw site (x, z) of a neighbouring cell, or null if that cell has none
     */
    static boolean kept(long seed, int i, int j, int x, int z, java.util.function.BiFunction<Integer, Integer, int[]> raw) {
        int reach = (MIN_APART + 2 * (SPACING - SEPARATION) * 16) / (SPACING * 16) + 1;
        long mine = priority(seed, i, j);
        for (int a = -reach; a <= reach; a++)
            for (int b = -reach; b <= reach; b++) {
                if (a == 0 && b == 0) continue;
                long theirs = priority(seed, i + a, j + b);
                if (!(theirs > mine || (theirs == mine && (a < 0 || (a == 0 && b < 0))))) continue;   // cannot dominate us: never needs its site
                if (cellDistance(x, z, i + a, j + b) >= MIN_APART) continue;                          // its site cannot be within reach
                int[] o = raw.apply(i + a, j + b);
                if (o == null) continue;
                if (Math.hypot(o[0] - x, o[1] - z) >= MIN_APART) continue;
                return false;
            }
        return true;
    }
}
