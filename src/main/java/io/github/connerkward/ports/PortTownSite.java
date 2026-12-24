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
    record Cand(int x, int z, int dir, int shore, int range, double score, boolean river, boolean shelf) {
        Cand(int x, int z, int dir, int shore, int range, double score) { this(x, z, dir, shore, range, score, false, false); }
        Cand(int x, int z, int dir, int shore, int range, double score, boolean river) { this(x, z, dir, shore, range, score, river, false); }
        /** A shelving bank (a river, or the sea with portTownSeaShelf, MM-D556 Q272 A): water in front probed from {@link #RIVER_NEAR_FROM} past the
         *  shoreline and the berth's first {@link #RIVER_SHALLOW_ROWS} rows only {@link #RIVER_SHALLOW_DEPTH} deep. */
        boolean shelving() { return river || shelf; }
    }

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

    static List<Cand> scan(IntBinaryOperator top, int sea, int cx, int cz, int radius, int maxRange) { return scan(top, sea, cx, cz, radius, maxRange, false); }

    static List<Cand> scan(IntBinaryOperator top, int sea, int cx, int cz, int radius, int maxRange, boolean shelf) {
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
                    if (!deepAhead(top, sea, x, z, d, shore, shelf)) continue;
                    if (bestD < 0 || shore < bestShore) { bestD = d; bestShore = shore; }
                }
                if (bestD < 0) continue;
                int range = padRange(top, x, z);
                if (range > maxRange) continue;
                out.add(new Cand(x, z, bestD, bestShore, range, bestShore + range * 3.0 + Math.hypot(dx, dz) * 0.1, false, shelf));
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

    /** The sea only (see {@link #coarse(Water, Water, int, int, int)}). */
    static Cand coarse(Water water, int cx, int cz, int radius) { return coarse(water, null, cx, cz, radius); }

    /** A river site is ranked behind any sea site of the same cell (MM-D547: rivers are allowed, the sea is preferred). */
    static final double RIVER_PENALTY = 1000;

    /**
     * Biome-only site of a cell: land points on a 32-block grid within radius of (cx, cz) with water (ocean biome, or river biome when
     * {@code river} is given; beach and shore biomes do not count) 16..64 blocks out
     * along one of four directions and again 32 blocks beyond it (a large body). Best = nearest water, then nearest the centre; a river site only
     * wins when the cell has no sea site. At most 2 x 25 x 21 biome lookups, no height samples. The returned shore is the coarse (16-block) estimate.
     */
    static Cand coarse(Water ocean, Water river, int cx, int cz, int radius) {
        Cand best = null;
        for (int kind = 0; kind < (river == null ? 1 : 2); kind++) {
            Water water = kind == 0 ? ocean : river;
            for (int dx = -radius; dx <= radius; dx += COARSE_GRID)
                for (int dz = -radius; dz <= radius; dz += COARSE_GRID) {
                    int x = cx + dx, z = cz + dz;
                    if (water.at(x, z)) continue;
                    for (int d = 0; d < 4; d++) {
                        for (int t = 16; t <= 64; t += 16) {
                            if (!water.at(x + DIR[d][0] * t, z + DIR[d][1] * t)) continue;
                            if (water.at(x + DIR[d][0] * (t + 32), z + DIR[d][1] * (t + 32))) {
                                double score = t + Math.hypot(dx, dz) * 0.1 + (kind == 1 ? RIVER_PENALTY : 0);
                                if (best == null || score < best.score()) best = new Cand(x, z, d, t, 0, score, kind == 1);
                            }
                            break;
                        }
                    }
                }
        }
        return best;
    }

    /** Pad offsets (blocks, along the shore axis) tried for a river site: the bank is only steep enough for a berth in places, so the search slides along it. */
    static final int RIVER_SLIDE = 8, RIVER_SLIDES = 4;

    static Cand fine(IntBinaryOperator top, int sea, Cand c, int maxRange) { return fine(top, sea, c, maxRange, p -> true); }

    /**
     * Fine siting around a coarse site along its own direction only: the site itself and 4 points 12 blocks around it (a river site: the site and
     * {@link #RIVER_SLIDES} points {@link #RIVER_SLIDE} blocks apart each way along the bank), first that passes the cheap tests and {@code accept}
     * (the caller's exact shore / berth / body test). Null if none.
     */
    static Cand fine(IntBinaryOperator top, int sea, Cand c, int maxRange, java.util.function.Predicate<Cand> accept) {
        int[][] off;
        if (c.river()) {
            off = new int[1 + 2 * RIVER_SLIDES][];
            off[0] = new int[]{0, 0};
            int sx = -DIR[c.dir()][1], sz = DIR[c.dir()][0];
            for (int k = 1; k <= RIVER_SLIDES; k++) {
                off[2 * k - 1] = new int[]{sx * RIVER_SLIDE * k, sz * RIVER_SLIDE * k};
                off[2 * k] = new int[]{-sx * RIVER_SLIDE * k, -sz * RIVER_SLIDE * k};
            }
        } else off = new int[][]{{0, 0}, {12, 0}, {-12, 0}, {0, 12}, {0, -12}};
        for (int[] o : off) {
            int x = c.x() + o[0], z = c.z() + o[1];
            int h = top.applyAsInt(x, z);
            if (h < sea || h > sea + 10) continue;
            int shore = shoreDistance(top, sea, x, z, c.dir());
            if (shore < MIN_SHORE) continue;
            // a river site's body (width and length) is judged by the caller's accept (riverBody); here only the water in front
            if (c.river() ? !waterNear(top, sea, x, z, c.dir(), shore, true) : !deepAhead(top, sea, x, z, c.dir(), shore, c.shelf())) continue;
            int range = padRange(top, x, z);
            if (range > maxRange) continue;
            Cand f = new Cand(x, z, c.dir(), shore, range, shore + range * 3.0, c.river(), c.shelf());
            if (accept.test(f)) return f;
        }
        return null;
    }

    /** Water in front: 3 columns across, 3..18 out past the shore, at least 4 deep; and a large body: 2 of 3 columns 30..60 out below sea - 3. */
    static boolean deepAhead(IntBinaryOperator top, int sea, int x, int z, int dir, int shore) { return deepAhead(top, sea, x, z, dir, shore, false); }

    /** As above; {@code shelf}: the water in front is probed from {@link #RIVER_NEAR_FROM} past the shoreline (a beach shelves; MM-D556 Q272 A). */
    static boolean deepAhead(IntBinaryOperator top, int sea, int x, int z, int dir, int shore, boolean shelf) {
        if (!waterNear(top, sea, x, z, dir, shore, shelf)) return false;
        int deep = 0;
        for (int t = shore + 30; t <= shore + 60; t += 15)
            if (top.applyAsInt(x + DIR[dir][0] * t, z + DIR[dir][1] * t) < sea - 3) deep++;
        return deep >= 2;
    }

    /**
     * MM-D556 Q272 A wide fine search of a sea cell (portTownSeaShelf), and (porttown-river-wide 2026-12-18) of a river cell: the coarse site is biome-only,
     * so on a river wider than its biome strip, or beside a lake the biome map calls land, it is itself water by heights and its one direction may run
     * parallel to the channel (gen11 1557,194: both cells' coarse sites were wet and every pad slid along the water). Every point of the cell's {@link #GRID}-block grid within {@code radius} of
     * (cx, cz), nearest the coarse site first (ties: grid order), the coarse site's direction first, then the others; shelving water rules. First
     * point that passes the cheap tests and {@code accept}, or null.
     */
    static Cand wide(IntBinaryOperator top, int sea, Cand coarse, int cx, int cz, int radius, int maxRange, java.util.function.Predicate<Cand> accept) {
        List<int[]> pts = new ArrayList<>();
        for (int dx = -radius; dx <= radius; dx += GRID)
            for (int dz = -radius; dz <= radius; dz += GRID) pts.add(new int[]{cx + dx, cz + dz});
        pts.sort(Comparator.comparingLong(p -> (long) (p[0] - coarse.x()) * (p[0] - coarse.x()) + (long) (p[1] - coarse.z()) * (p[1] - coarse.z())));
        for (int[] p : pts) {
            int x = p[0], z = p[1];
            int h = top.applyAsInt(x, z);
            if (h < sea || h > sea + 10) continue;
            int range = -1;
            for (int k = 0; k < 4; k++) {
                int d = (coarse.dir() + k) & 3;
                int shore = shoreDistance(top, sea, x, z, d);
                if (shore < MIN_SHORE) continue;
                // a river cell: water in front only (its width and length are riverBody's, via accept); a sea cell: the large body too
                if (coarse.river() ? !waterNear(top, sea, x, z, d, shore, true) : !deepAhead(top, sea, x, z, d, shore, true)) continue;
                if (range < 0) range = padRange(top, x, z);
                if (range > maxRange) break;
                Cand f = new Cand(x, z, d, shore, range, shore + range * 3.0, coarse.river(), !coarse.river());
                if (accept.test(f)) return f;
            }
        }
        return null;
    }

    /** Water in front: 3 columns across, 3..18 out past the shore, at least 4 deep. */
    static boolean waterNear(IntBinaryOperator top, int sea, int x, int z, int dir, int shore) { return waterNear(top, sea, x, z, dir, shore, false); }

    /** A river bank (or, with portTownSeaShelf, a beach) shelves, so the water in front is probed from {@link #RIVER_NEAR_FROM} past the shoreline instead of 3. */
    static final int RIVER_NEAR_FROM = 8;

    static boolean waterNear(IntBinaryOperator top, int sea, int x, int z, int dir, int shore, boolean river) {
        int sx = -DIR[dir][1], sz = DIR[dir][0];
        for (int t = shore + (river ? RIVER_NEAR_FROM : 3); t <= shore + 18; t += 5)
            for (int s = -10; s <= 10; s += 10)
                if (top.applyAsInt(x + DIR[dir][0] * t + sx * s, z + DIR[dir][1] * t + sz * s) > sea - 4) return false;
        return true;
    }

    /** River sites (MM-D547): the channel is at least this wide (perpendicular to the flow) at the berth and keeps that width for at least this many blocks along the river. */
    static final int RIVER_MIN_WIDTH = 30, RIVER_MIN_LENGTH = 96;
    /** Stations along the river, every RIVER_STEP blocks either side of the berth line, and the sample step / reach of one cross-channel scan. */
    static final int RIVER_STEP = 16, RIVER_SCAN_STEP = 4, RIVER_SCAN_REACH = 40;

    /**
     * Replaces {@link #deepAhead} for a river site (a big river instead of open sea). The dock at (x, z) faces {@code dir} with the shore
     * {@code shore} out; the river flows across that line. At stations every {@link #RIVER_STEP} blocks, {@link #RIVER_MIN_LENGTH}/2 either side of the
     * berth line, the cross-channel water span (columns below sea - 1) is measured and the channel centre followed (so a meander is tracked); the
     * span, corrected for a diagonal flow (divided by sqrt(1 + slope^2), slope from the centre line), must be at least {@link #RIVER_MIN_WIDTH} at every
     * station, and the centre column at least 4 deep. A pond, an oxbow, a creek or a shallow flat fails; so does a river that narrows or ends.
     */
    static boolean riverBody(IntBinaryOperator top, int sea, int x, int z, int dir, int shore) {
        int dx = DIR[dir][0], dz = DIR[dir][1], fx = -dz, fz = dx;   // d = across the channel, f = along the flow axis
        int n = RIVER_MIN_LENGTH / 2 / RIVER_STEP;                    // stations per side
        double[] centre = new double[2 * n + 1];
        double[] span = new double[2 * n + 1];
        for (int side = 0; side < 2; side++) {
            double pivot = shore + 15;                                // inside the water ahead of the dock (waterNear)
            for (int k = 0; k <= n; k++) {
                if (k == 0 && side == 1) continue;
                int o = (side == 0 ? 1 : -1) * k * RIVER_STEP;
                int bx = x + fx * o, bz = z + fz * o;
                int p = (int) Math.round(pivot);
                if (top.applyAsInt(bx + dx * p, bz + dz * p) > sea - 4) return false;
                int near = 0, far = 0;
                while (near < RIVER_SCAN_REACH && top.applyAsInt(bx + dx * (p - near - RIVER_SCAN_STEP), bz + dz * (p - near - RIVER_SCAN_STEP)) < sea - 1) near += RIVER_SCAN_STEP;
                while (far < RIVER_SCAN_REACH && top.applyAsInt(bx + dx * (p + far + RIVER_SCAN_STEP), bz + dz * (p + far + RIVER_SCAN_STEP)) < sea - 1) far += RIVER_SCAN_STEP;
                int idx = n + (side == 0 ? k : -k);
                span[idx] = near + far + RIVER_SCAN_STEP;
                pivot = p + (far - near) / 2.0;
                centre[idx] = pivot;
            }
        }
        for (int i = 0; i < span.length; i++) {
            int a = Math.max(0, i - 1), b = Math.min(span.length - 1, i + 1);
            double slope = (centre[b] - centre[a]) / ((b - a) * (double) RIVER_STEP);
            if (span[i] / Math.sqrt(1 + slope * slope) < RIVER_MIN_WIDTH) return false;
        }
        return true;
    }

    /** The berth must have water at least this deep and this wide (porttown-fix 2026-12-16). */
    static final int MIN_BERTH_DEPTH = 4, MIN_BERTH_WIDTH = 6;

    /**
     * Water in the dock berth box (dock-local x0..x0+w-1, z0..z0+d-1): the box is at least {@link #MIN_BERTH_WIDTH} wide and every sampled
     * column (every 2nd, plus both far edges) has its floor at most {@code sea - MIN_BERTH_DEPTH}, i.e. water at least 4 deep.
     */
    static boolean berthDeep(IntBinaryOperator topLocal, int sea, int x0, int z0, int w, int d) { return berthDeep(topLocal, sea, x0, z0, w, d, 0); }

    /** A river bank shelves: the first rows of the berth box (next to the quay) need only be water at least this deep (2), the rest the full {@link #MIN_BERTH_DEPTH}. */
    static final int RIVER_SHALLOW_ROWS = 4, RIVER_SHALLOW_DEPTH = 2;

    /** As above; the first {@code shallowRows} rows (z0 .. z0 + shallowRows - 1, the ones nearest the shore) only need water {@link #RIVER_SHALLOW_DEPTH} deep. */
    static boolean berthDeep(IntBinaryOperator topLocal, int sea, int x0, int z0, int w, int d, int shallowRows) {
        if (w < MIN_BERTH_WIDTH || d < 1) return false;
        for (int i = 0; ; i += 2) {
            int x = Math.min(x0 + i, x0 + w - 1);
            for (int j = 0; ; j += 2) {
                int z = Math.min(z0 + j, z0 + d - 1);
                int need = z - z0 < shallowRows ? RIVER_SHALLOW_DEPTH : MIN_BERTH_DEPTH;
                if (topLocal.applyAsInt(x, z) > sea - need) return false;
                if (z == z0 + d - 1) break;
            }
            if (x == x0 + w - 1) break;
        }
        return true;
    }

    /**
     * The dock berth box of a pad, sampled the way {@code PortTown.berthOk} does through the town frame (dock origin = the shoreline point minus the
     * rotated (sx / 2, shoreZ)), for the pad search before any layout exists.
     */
    static boolean berthOnPad(IntBinaryOperator top, int sea, Cand pad, int shore, int sx, int shoreZ, int bx, int bz, int bw, int bd) {
        int shallow = pad.shelving() ? RIVER_SHALLOW_ROWS : 0;
        net.minecraft.world.level.block.Rotation rot = PortTown.TURNS[pad.dir()];
        net.minecraft.core.BlockPos mid = net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate.transform(new net.minecraft.core.BlockPos(sx / 2, 0, shoreZ), net.minecraft.world.level.block.Mirror.NONE, rot, net.minecraft.core.BlockPos.ZERO);
        int ox = pad.x() + DIR[pad.dir()][0] * shore - mid.getX(), oz = pad.z() + DIR[pad.dir()][1] * shore - mid.getZ();
        return berthDeep((lx, lz) -> {
            net.minecraft.core.BlockPos w = net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate.transform(new net.minecraft.core.BlockPos(lx, 0, lz), net.minecraft.world.level.block.Mirror.NONE, rot, net.minecraft.core.BlockPos.ZERO);
            return top.applyAsInt(ox + w.getX(), oz + w.getZ());
        }, sea, bx, bz, bw, bd, shallow);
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
