// Conner Ward via Opus 5.5 2026
package io.github.connerkward.ports;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.IntBinaryOperator;

/**
 * A port town's quay front (river port fix 2026-12-16, Conner: "quay is way too small"). Pure plan, town-local frame of {@link PortTown}
 * (x along the shore, +z toward the water, the dock head's shore row at z = shoreZ).
 * <pre>
 *   z -2..-1   quay lane (street)          ======================
 *   z 0..W-2   stone quay apron (paving)   ######################
 *   z W-1      quay wall face (+ bollards)  #.#.#.#[ dock ]#.#.#.#   W = shoreZ (the dock head's own front)
 *   z W        landing steps, river         ~~~v~~~~[ pier ]~~~~v~~
 * </pre>
 * The apron runs under the whole quay lane (every lane column outside a dock head), so the waterfront is one continuous stone edge in line with
 * the dock head's front. A column whose bed lies more than {@link #MAX_FILL} below the lane is not built (the quay ends there, as the lane does
 * where the ground drops). Steps every {@link #STEP_EVERY} columns, never within 2 of a dock head.
 */
final class QuayFront {
    private QuayFront() {}

    static final int PAVE = 0, WALL = 1, POST = 2, STEP = 3, DREDGE = 4, FILL = 5, DIG = 6,
            /** Weathered paving on the last columns of a taper (stone_aged cap), and loose stones scattered on the bank past it (aged cap, no foundation). */
            AGED = 7, RUBBLE = 8,
            /** A water-exit ladder (MM-488) in the first water row, climbing the quay wall from just under the surface up to the deck block's y. */
            LADDER = 9,
            /** Stone face under the wall down to the dug bed ({@link QuayDredge}): natural ground, air and water from the surface block down to y + 1 become the wall's stone. */
            FACE = 30,
            /** A WALL column that carries a rope connector ({@link RopePoints}), as POST carries a bollard. */
            ROPE = 31,
            /** As FACE, under river steps whose floor lies below the surface: the two blocks from the surface block down stay open water for the steps, the stone starts under them. */
            FACE_LOW = 32,
            /** Shore carried on to a quay end ({@link #seat}): filled like FILL, with the surface of the nearest bank. */
            SHORE = 33;
    /**
     * Quay ends that grow out of the shore (MM-D635, Conner 2026-12-18: "ends of the quay dont blend naturally with landscape. feels artificial";
     * replaces the 2026-12-16 quarter-circle U). Where the town stops (not at a dock head) the quay's water edge runs on along the shore until the
     * bank behind its landing is dry ground (at most {@link #MAX_EXTEND} columns), then {@link #taper} grades it smoothly into the land or
     * waterline for at least {@code wallZ + 1} columns so the quay is never shortened.
     */
    static final int MAX_EXTEND = 12;
    /** Longest taper (columns) from the quay's last column to the land. */
    static final int TAPER_MAX = 12;
    static final int TAPER_LEGACY_MIN = 4, TAPER_LEGACY_MAX = 10;
    /** Columns of weathered paving at the foot of a taper. */
    static final int TAPER_AGED = 2;
    /** Rows in front of the wall cut to water where the bank juts out past the dock heads' line (a quay always fronts water). */
    static final int DREDGE_ROWS = 3;
    /** Town columns within this many blocks of a piece or street are town ground: water there is reclaimed (the carve shield's margin). */
    static final int RECLAIM_MARGIN = 3;
    /** Deepest quay foundation (lane y down to the bed). */
    static final int MAX_FILL = 14;
    static final int POST_EVERY = 5, STEP_EVERY = 12;
    /**
     * Water exits (MM-488, Conner 2026-12-21: villagers fell in the ocean): extra wall ladders on the same grid halved, so no wet wall column is more than
     * {@link #EXIT_REACH} (+1 beside a bollard) columns from a stair (the 0.7.22 stairs at x mod 12 == 6 are kept; the ladders are at x mod 6 == 0). Added cells only.
     */
    static final int EXIT_EVERY = 6, EXIT_REACH = EXIT_EVERY / 2;
    /** Default for {@code waterExits}; the flag-less overloads below keep it on. */
    static final boolean EXITS_DEFAULT = true;
    /** Ladder depth below the water surface (blocks of ladder under sea - 1) so a swimmer can always grab it. */
    static final int LADDER_DEPTH = 2;
    /** Rows in front of the wall looked at for water, how many of every second one must be water, and the widest stretch of shore the quay runs past. */
    static final int FRONT_ROWS = 8, FRONT_WET = 3, FRONT_GAP = 3;

    /**
     * The columns {first, last} of the lane that front water (Conner 2026-12-23, 157,42: "River 2 is clearly bugged. Half of the key is blocked by land"): the quay
     * used to follow the lane as far as the ground was dry and gentle, into a bank with a slot of water three rows wide cut in front of it. Walks out both ways from
     * the docks, or from the water nearest the town's middle, and stops at the last wet column before more than {@link #FRONT_GAP} dry ones. Null when no
     * {@code least} columns in a row front water: then the quay stays as long as the lane.
     */
    static int[] fronting(java.util.Set<Integer> lane, int shoreZ, List<int[]> docks, int mid, int least, IntBinaryOperator bed, int sea) {
        java.util.TreeSet<Integer> wet = new java.util.TreeSet<>();
        for (int x : lane) {
            int n = 0;
            for (int k = 0; k < FRONT_ROWS; k += 2) if (bed.applyAsInt(x, shoreZ + k) < sea - 1) n++;
            if (n >= FRONT_WET || inDock(docks, x, 0)) wet.add(x);
        }
        if (wet.isEmpty()) return null;
        int[] best = null;
        int bestAway = Integer.MAX_VALUE, done = Integer.MIN_VALUE;
        for (int x : wet) {
            if (x <= done) continue;
            int e = x;
            for (Integer n = wet.higher(e); n != null && n - e <= FRONT_GAP + 1; n = wet.higher(e)) e = n;
            done = e;
            int away = Math.max(0, Math.max(x - mid, mid - e));
            if (e - x + 1 >= least && away < bestAway) { best = new int[]{x, e}; bestAway = away; }
        }
        if (best == null) return null;
        for (int[] d : docks) { best[0] = Math.min(best[0], d[0]); best[1] = Math.max(best[1], d[1]); }
        return best;
    }

    /** How far a bank may lie from a quay end and still be joined to it, and how far past the end's tip the shore is carried on. */
    static final int SEAT_REACH = 5, SEAT_PAST = 4;

    /**
     * Joins a quay end to the shore behind it (Conner 2026-12-23, -42,-42: "the corner should merge better with land"): the taper ends at the lane's row, and
     * where the bank began a row or more behind it a slit of open water stood between stone and beach. Water between an end's landward side and a bank at most
     * {@link #SEAT_REACH} rows behind is filled with the bank's own surface ({@link #SHORE}), and past the tip one row less per column, so stone and shore run out together.
     * {@code quay}: every cell of the quay, stamps too; {@code bed}: natural ground; {@code taken}: buildings.
     */
    static List<Cell> seat(List<Cell> quay, int wallZ, IntBinaryOperator bed, java.util.function.BiPredicate<Integer, Integer> taken, int sea) {
        java.util.TreeMap<Integer, Integer> back = new java.util.TreeMap<>();   // column -> its most landward row
        java.util.Set<Integer> wall = new java.util.HashSet<>();
        java.util.Set<Long> own = new java.util.HashSet<>();
        for (Cell c : quay) {
            if (c.kind() == DREDGE || c.kind() == DIG || c.kind() == RUBBLE || c.kind() == FACE || c.kind() == FACE_LOW || c.y() < sea - 1 || c.z() > wallZ) continue;
            own.add(((long) c.x() << 32) ^ (c.z() & 0xffffffffL));
            back.merge(c.x(), c.z(), Math::min);
            if (c.z() == wallZ) wall.add(c.x());
        }
        List<Cell> out = new ArrayList<>();
        for (int x0 : wall) for (int s : new int[]{-1, 1}) {
            if (wall.contains(x0 + s)) continue;
            int tip = x0;
            while (back.containsKey(tip + s) && !wall.contains(tip + s)) tip += s;
            if (wall.contains(tip + s)) continue;   // a gap between two quays, not an end
            for (int k = 1; k <= Math.abs(tip - x0) + SEAT_PAST; k++) {
                int x = x0 + s * k, past = Math.max(0, Math.abs(x - tip) * (Math.abs(x - x0) > Math.abs(tip - x0) ? 1 : 0));
                int from = past == 0 ? back.get(x) - 1 : back.get(tip) - past, bank = Integer.MIN_VALUE;
                for (int z = from; z >= from - SEAT_REACH && bank == Integer.MIN_VALUE; z--) if (bed.applyAsInt(x, z) >= sea - 1) bank = z;
                if (bank == Integer.MIN_VALUE) { if (past > 0) break; continue; }
                for (int z = from; z > bank; z--)
                    if (!own.contains(((long) x << 32) ^ (z & 0xffffffffL)) && !taken.test(x, z) && bed.applyAsInt(x, z) >= sea - 1 - MAX_FILL) out.add(new Cell(x, z, sea - 1, SHORE));
            }
        }
        return out;
    }

    /** Widest pit in the lane that is filled ({@link #fillPits}). */
    static final int PIT = 3;

    /** The lane follows the ground column by column, so one low column of ground made a slot right across lane, deck and wall (87,72 at z 1152). A stretch of up to
     *  {@link #PIT} columns lower than both its sides is raised to the lower side. Only ever raises. */
    static void fillPits(Map<Integer, Integer> laneY) {
        Map<Integer, Integer> was = new java.util.HashMap<>(laneY);
        for (var e : was.entrySet()) {
            int to = e.getValue();
            for (int l = 1; l <= PIT; l++) for (int r = 1; l + r <= PIT + 1; r++) {
                Integer a = was.get(e.getKey() - l), b = was.get(e.getKey() + r);
                if (a != null && b != null) to = Math.max(to, Math.min(a, b));
            }
            laneY.put(e.getKey(), to);
        }
    }

    /** The y values (top first) a LADDER cell is placed at: from the deck block's y down through open cells to sea - 1 - LADDER_DEPTH, stopping at the first closed one. Pure: placement and tests share it. */
    static List<Integer> ladderRun(int deckY, int sea, java.util.function.IntPredicate open) {
        List<Integer> out = new ArrayList<>();
        for (int yy = deckY; yy >= sea - 1 - LADDER_DEPTH; yy--) { if (!open.test(yy)) break; out.add(yy); }
        return out;
    }
    static boolean isStepColumn(int x) { return Math.floorMod(x, STEP_EVERY) == 6; }
    static boolean isExitColumn(int x, boolean exits) { return isStepColumn(x) || exits && (Math.floorMod(x, EXIT_EVERY) == 0 || Math.floorMod(x, EXIT_EVERY) == 1 && Math.floorMod(x, POST_EVERY) == 3); }   // x+1 when x is a bollard column (x mod 5 == 2 cannot carry a step)

    /** One quay column: town-local x, z, the top y, and its kind. */
    record Cell(int x, int z, int y, int kind) {}

    /**
     * @param laneY  quay lane height by local x (the lane's columns)
     * @param shoreZ the dock head's shore row: the wall stands on shoreZ - 1
     * @param docks  local x ranges {x0, x1} of the dock heads (no quay there: the dock head is its own quay)
     * @param bed    town-local top of the natural ground (noise), for the foundation depth
     */
    static List<Cell> plan(Map<Integer, Integer> laneY, int shoreZ, List<int[]> docks, IntBinaryOperator bed) { return plan(laneY, shoreZ, docks, bed, Integer.MIN_VALUE); }

    /** As above; with {@code sea} set, land in the {@link #DREDGE_ROWS} rows in front of the wall (noise top >= sea - 1) is cut to water first. */
    static List<Cell> plan(Map<Integer, Integer> laneY, int shoreZ, List<int[]> docks, IntBinaryOperator bed, int sea) {
        return plan(laneY, shoreZ, docks, bed, bed, sea);
    }

    /** As above, with separate {@code taperBed} (exact predicted ground without shoreline wall margin) for end tapering. */
    static List<Cell> plan(Map<Integer, Integer> laneY, int shoreZ, List<int[]> docks, IntBinaryOperator bed, IntBinaryOperator taperBed, int sea) {
        return plan(laneY, shoreZ, docks, bed, taperBed, sea, EXITS_DEFAULT);
    }

    /** As above; {@code exits} adds the {@link #EXIT_EVERY} water-exit stairs (config {@code waterExits}). */
    static List<Cell> plan(Map<Integer, Integer> laneY, int shoreZ, List<int[]> docks, IntBinaryOperator bed, IntBinaryOperator taperBed, int sea, boolean exits) {
        List<Cell> out = new ArrayList<>();
        int wallZ = shoreZ - 1;
        for (var e : new java.util.TreeMap<>(laneY).entrySet()) {
            int x = e.getKey(), y = e.getValue();
            if (inDock(docks, x, 0)) continue;
            int lowest = Integer.MAX_VALUE;
            for (int z = 0; z <= wallZ; z++) lowest = Math.min(lowest, bed.applyAsInt(x, z));
            if (y - lowest > MAX_FILL) continue;
            for (int z = 0; z < wallZ; z++) out.add(new Cell(x, z, y, PAVE));
            out.add(new Cell(x, wallZ, y, Math.floorMod(x, POST_EVERY) == 2 ? POST : WALL));
            if (sea != Integer.MIN_VALUE && !inDock(docks, x, 1)) out.addAll(dredge(x, shoreZ, bed, sea));
            if (isExitColumn(x, exits) && !inDock(docks, x, 2) && Math.floorMod(x, POST_EVERY) != 2)
                out.add(isStepColumn(x) ? new Cell(x, shoreZ, y - 1, STEP) : new Cell(x, shoreZ, y, LADDER));   // MM-488: the added exits are ladders (the only shape goal-driven villagers climbed)
        }
        out.addAll(ends(out, laneY, wallZ, docks, bed, taperBed, sea));
        return out;
    }

    /** The tapered ends of the planned quay cells {@code q} (see {@link #MAX_EXTEND}); {@code sea} MIN_VALUE = no dry-ground search. */
    static List<Cell> ends(List<Cell> q, Map<Integer, Integer> laneY, int wallZ, List<int[]> docks, IntBinaryOperator bed, int sea) {
        return ends(q, laneY, wallZ, docks, bed, bed, sea);
    }

    static List<Cell> ends(List<Cell> q, Map<Integer, Integer> laneY, int wallZ, List<int[]> docks, IntBinaryOperator bed, IntBinaryOperator taperBed, int sea) {
        java.util.Map<Integer, Integer> walled = new java.util.TreeMap<>();
        for (Cell c : q) if (c.kind() == WALL || c.kind() == POST) walled.put(c.x(), c.y());
        int r = wallZ + 1, zc = -1;
        List<Cell> floor = new ArrayList<>(), smooth = new ArrayList<>();   // floor = what 0.7.22 placed (in its order), smooth = the new taper cells
        for (var e : walled.entrySet()) {
            for (int s : new int[]{-1, 1}) {
                int x0 = e.getKey(), y = e.getValue();
                if (walled.containsKey(x0 + s) || inDock(docks, x0 + s, 0)) continue;   // not an end, or the quay meets a dock head
                // run on along the shore until the bank behind the next column is dry (top >= sea - 1 on the lane row), where the taper starts
                int ext = 0;
                if (sea != Integer.MIN_VALUE)
                    for (int k = 0; k <= MAX_EXTEND; k++) { if (bed.applyAsInt(x0 + s * (k + 1), zc) >= sea - 1) { ext = k; break; } }
                boolean ok = true;
                for (int k = 1; k <= ext && ok; k++) {   // the run-on stays flat at the quay's own top, exactly as before
                    int x = x0 + s * k;
                    if (inDock(docks, x, 1) || walled.containsKey(x) || y - lowest(bed, x, zc, wallZ) > MAX_FILL) { ok = false; break; }
                    for (int z = zc; z < wallZ; z++) floor.add(new Cell(x, z, y, PAVE));
                    floor.add(new Cell(x, wallZ, y, WALL));
                    if (sea != Integer.MIN_VALUE) floor.addAll(dredge(x, wallZ + 1, bed, sea));
                }
                if (!ok) continue;
                floor.addAll(taperLegacy(x0 + s * ext, s, y, wallZ, zc, docks, walled.keySet(), bed, sea));
                smooth.addAll(taper(x0 + s * ext, s, y, wallZ, zc, docks, walled.keySet(), bed, taperBed, sea));
            }
        }
        return floorMerge(smooth, floor);   // one merge over every end: two ends meeting in a gap never overwrite each other lower
    }

    /**
     * {@code smooth} (the new tapers of every end) merged over {@code floor} (what 0.7.22 placed, in its order), one cell per (x, z), order independent:
     * a floor cell keeps its own kind (the last floor cell's kind at a repeated x,z, as the old placement order made it) and its top is
     * max(floor, smooth); only where the floor cell is RUBBLE (no foundation) may a founded smooth kind replace it, and a smooth RUBBLE never displaces
     * a founded floor cell. Floor tops are never lowered, so no cell the old code placed is lower, missing or changes kind (the one exception: kind of
     * a floor RUBBLE cell: it may take a founded smooth kind, which only adds a foundation under a loose cap, y never lower). A floor DREDGE cell (its y is the
     * sea - 1 cut level) and any cell under a smooth RUBBLE are kept exactly; a smooth cell of any kind at a floor DREDGE is discarded. Smoothing only ever adds blocks: floor cells are raised to at most (neighbour - 1) against each other, and a smooth-only
     * cell is y = max(its own grade, max over floor cells (their top - Chebyshev distance)), a ramp that falls at most 1 per column away from the old footprint.
     */
    static List<Cell> floorMerge(List<Cell> smooth, List<Cell> floor) {
        java.util.Map<Long, Cell> sm = new java.util.LinkedHashMap<>(), fl = new java.util.LinkedHashMap<>();
        for (Cell c : smooth) sm.put(((long) c.x() << 32) ^ (c.z() & 0xffffffffL), c);
        for (Cell c : floor) {
            long key = ((long) c.x() << 32) ^ (c.z() & 0xffffffffL);
            Cell o = fl.get(key);
            fl.put(key, o == null || c.kind() == DREDGE ? c : new Cell(c.x(), c.z(), Math.max(o.y(), c.y()), c.kind()));   // a last DREDGE wins outright: its y is the cut level
        }
        java.util.Map<Long, Cell> m = new java.util.LinkedHashMap<>();
        for (var en : fl.entrySet()) {
            Cell f = en.getValue(), n = sm.get(en.getKey());
            if (n == null || f.kind() == DREDGE || n.kind() == RUBBLE) { m.put(en.getKey(), f); continue; }   // a DREDGE cut level never moves; a smooth RUBBLE never touches a HEAD cell
            int kind = f.kind() != RUBBLE ? f.kind() : n.kind();
            m.put(en.getKey(), new Cell(f.x(), f.z(), Math.max(f.y(), n.y()), kind));
        }
        boolean moved = true;
        for (int pass = 0; moved && pass < 64; pass++) {   // footprint cells against each other
            moved = false;
            for (var en : m.entrySet()) {
                Cell c = en.getValue();
                if (c.kind() == DREDGE || c.kind() == RUBBLE) continue;
                int best = c.y();
                for (long[] d : new long[][]{{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) {
                    Cell n = m.get(((long) (c.x() + d[0]) << 32) ^ ((c.z() + d[1]) & 0xffffffffL));
                    if (n != null && n.kind() != DREDGE && n.kind() != RUBBLE) best = Math.max(best, n.y() - 1);
                }
                if (best > c.y()) { en.setValue(new Cell(c.x(), c.z(), best, c.kind())); moved = true; }
            }
        }
        List<Cell> foot = new ArrayList<>();
        for (Cell c : m.values()) if (c.kind() != DREDGE && c.kind() != RUBBLE) foot.add(c);
        List<Cell> out = new ArrayList<>(m.values());
        for (var en : sm.entrySet()) {
            if (fl.containsKey(en.getKey())) continue;
            Cell c = en.getValue();
            int y = c.y();
            if (c.kind() != DREDGE && c.kind() != RUBBLE)
                for (Cell n : foot) y = Math.max(y, n.y() - Math.max(Math.abs(n.x() - c.x()), Math.abs(n.z() - c.z())));
            out.add(y == c.y() ? c : new Cell(c.x(), c.z(), y, c.kind()));
        }
        return out;
    }

    /**
     * The 0.7.18-0.7.22 taper, kept as the floor of every end (Conner's rule: a quay is never shortened or lowered, only added to and smoothed):
     * {@link #ends} merges it under the smoother {@link #taper} cell by cell (higher top wins, cells only it placed stay).
     */
    static List<Cell> taperLegacy(int xc, int s, int y, int wallZ, int zc, List<int[]> docks, java.util.Set<Integer> walled, IntBinaryOperator bed, int sea) {
        List<Cell> out = new ArrayList<>();
        int h = y, wr = wallZ, last = 0, lastWr = wallZ;
        List<Cell> col = new ArrayList<>();
        for (int k = 1; k <= TAPER_LEGACY_MAX; k++) {
            int x = xc + s * k;
            if (inDock(docks, x, 1) || walled.contains(x)) break;
            int shore = wallZ;   // last dry row before the first water row
            for (int z = zc; z <= wallZ; z++) if (bed.applyAsInt(x, z) < sea - 1) { shore = z - 1; break; }
            if (shore < zc) break;   // water right up to the lane row: the quay stops short of it
            wr = Math.max(zc, Math.min(wr, Math.min(shore, wallZ - k / 2)));
            if (y - lowest(bed, x, zc, wr) > MAX_FILL) break;   // foundation only down to the face row: a deep channel beyond it does not stop the taper
            int nat = Math.max(sea - 1, bed.applyAsInt(x, wr));
            if (nat > h) h++; else if (nat < h && k % 2 == 0) h--;   // down every second column
            boolean met = h == nat && k >= TAPER_LEGACY_MIN || k == TAPER_LEGACY_MAX;
            col.clear();
            for (int z = zc; z <= wr; z++) col.add(new Cell(x, z, h, met ? AGED : PAVE));
            if (bed.applyAsInt(x, wr + 1) < sea - 1) col.set(col.size() - 1, new Cell(x, wr, h, WALL));
            out.addAll(col);
            last = k; lastWr = wr;
            if (met) break;
        }
        if (last == 0) return out;
        // the last TAPER_AGED columns weather
        for (int i = 0; i < out.size(); i++) {
            Cell c = out.get(i);
            if (Math.abs(c.x() - xc) > last - TAPER_AGED && c.kind() == PAVE) out.set(i, new Cell(c.x(), c.z(), c.y(), AGED));
        }
        // loose stones on the dry bank past the end
        for (int j = 1; j <= 2; j++) for (int dz = 0; dz <= 1; dz++) {
            int x = xc + s * (last + j), z = lastWr + dz;
            if (z < zc || inDock(docks, x, 1) || walled.contains(x) || Math.floorMod(x * 31 + z * 17, 3) != 0) continue;
            int b = bed.applyAsInt(x, z);
            if (b >= sea - 1) out.add(new Cell(x, z, b, RUBBLE));
        }
        return out;
    }

    /**
     * The end of a quay, graded in 2D into the shore or waterline (pure; town frame, {@code s} = +1 / -1 the direction the quay ends in,
     * {@code xc} its last column, {@code y} its top, {@code zc} the landward lane row (-1), {@code wallZ} its wall row; {@code bed} = foundation bed,
     * {@code taperBed} = ground height target, {@code sea} = sea level).
     * <ul>
     * <li>the face steps smoothly inward by 1 row per column from {@code wallZ} down to {@code zc} over {@code r = wallZ + 1} columns (pulling
     *     further inward only if foundation exceeds {@link #MAX_FILL}), never jumping across rows or ending shorter than the 0.7.18 arc;</li>
     * <li>each cell {@code (x, z)} grades by at most 1 block per step in both {@code x} and {@code z} toward {@code max(sea - 1, taperBed(x, z))},
     *     so sloped riverbanks and flat beaches are matched cell-by-cell and water-ending quays grade smoothly down to the waterline {@code sea - 1};</li>
     * <li>it continues at least {@code wallZ + 1} columns until {@code wr == zc} and all cells meet their target (capped at {@link #TAPER_MAX});
     *     the last {@link #TAPER_AGED} columns weather and loose stones scatter on the dry bank past the end.</li>
     * </ul>
     */
    static List<Cell> taper(int xc, int s, int y, int wallZ, int zc, List<int[]> docks, java.util.Set<Integer> walled, IntBinaryOperator bed, IntBinaryOperator taperBed, int sea) {
        List<Cell> out = new ArrayList<>();
        boolean hasSea = sea != Integer.MIN_VALUE;
        int r = wallZ + 1, prevWr = wallZ, prevMax = y, last = 0, lastWr = wallZ;
        int[] prevH = new int[wallZ - zc + 1];
        java.util.Arrays.fill(prevH, y);
        for (int k = 1; k <= TAPER_MAX; k++) {
            int x = xc + s * k;
            if (inDock(docks, x, 1) || walled.contains(x)) break;
            int wr = Math.min(prevWr, Math.max(zc, wallZ - k));
            while (wr >= zc && y - lowest(bed, x, zc, wr) > MAX_FILL) wr--;
            if (wr < zc) break;   // foundation too deep even at the lane row
            int len = wr - zc + 1;
            int[] colH = new int[len];
            for (int i = 0; i < len; i++) {
                int z = zc + i;
                int nat = hasSea ? Math.max(sea - 1, taperBed.applyAsInt(x, z)) : prevH[i];
                int prev = prevH[i];
                colH[i] = nat > prev ? prev + 1 : nat < prev ? prev - 1 : prev;
            }
            for (int i = 1; i < len; i++) colH[i] = Math.max(colH[i - 1] - 1, Math.min(colH[i - 1] + 1, colH[i]));
            for (int i = len - 2; i >= 0; i--) colH[i] = Math.max(colH[i + 1] - 1, Math.min(colH[i + 1] + 1, colH[i]));
            int topMax = Integer.MIN_VALUE;
            for (int v : colH) topMax = Math.max(topMax, v);
            if (topMax < prevMax - 1) {
                int best = 0;
                for (int i = 1; i < len; i++) if (colH[i] >= colH[best]) best = i;
                colH[best] = prevMax - 1;
                for (int i = best + 1; i < len; i++) colH[i] = Math.max(colH[i - 1] - 1, colH[i]);
                for (int i = best - 1; i >= 0; i--) colH[i] = Math.max(colH[i + 1] - 1, colH[i]);
                topMax = prevMax - 1;
            }
            boolean allMet = true;
            if (hasSea) for (int i = 0; i < len; i++) if (colH[i] != Math.max(sea - 1, taperBed.applyAsInt(x, zc + i))) { allMet = false; break; }
            boolean met = (k >= r && wr == zc && allMet) || k == TAPER_MAX;
            boolean waterFront = hasSea && taperBed.applyAsInt(x, wr + 1) < sea - 1;
            for (int i = 0; i < len; i++) {
                int kind = (i == len - 1 && waterFront && (!hasSea || colH[i] > sea - 1)) ? WALL : (met ? AGED : PAVE);
                out.add(new Cell(x, zc + i, colH[i], kind));
            }
            prevH = colH; prevWr = wr; prevMax = topMax; last = k; lastWr = wr;
            if (met) break;
        }
        if (last == 0) return out;
        // the last TAPER_AGED columns weather
        for (int i = 0; i < out.size(); i++) {
            Cell c = out.get(i);
            if (Math.abs(c.x() - xc) > last - TAPER_AGED && (c.kind() == PAVE || (c.kind() == WALL && hasSea && c.y() <= sea - 1)))
                out.set(i, new Cell(c.x(), c.z(), c.y(), AGED));
        }
        // loose stones on the dry bank past the end
        if (hasSea) for (int j = 1; j <= 2; j++) for (int dz = 0; dz <= 1; dz++) {
            int x = xc + s * (last + j), z = lastWr + dz;
            if (z < zc || inDock(docks, x, 1) || walled.contains(x) || Math.floorMod(x * 31 + z * 17, 3) != 0) continue;
            int b = taperBed.applyAsInt(x, z);
            if (b >= sea - 1) out.add(new Cell(x, z, b, RUBBLE));
        }
        return out;
    }

    /**
     * Land in front of the wall cut to water: the first {@link #DREDGE_ROWS} rows always, and out to {@link #POCKET_ROWS} where water lies between
     * the wall and the land (a spit that would shut a moat of still water against the quay).
     */
    static List<Cell> dredge(int x, int shoreZ, IntBinaryOperator bed, int sea) {
        List<Cell> out = new ArrayList<>();
        boolean water = false;
        for (int k = 0; k < POCKET_ROWS; k++) {
            boolean land = bed.applyAsInt(x, shoreZ + k) >= sea - 1;
            if (land && (k < DREDGE_ROWS || water)) out.add(new Cell(x, shoreZ + k, sea - 1, DREDGE));
            if (!land) water = true;
        }
        return out;
    }

    static final int POCKET_ROWS = 7;

    /**
     * Pure moat test on the real blocks in front of a wall column, rows 1..POCKET_ROWS ({@code col[k]}: 0 water, 1 natural land, 2 anything else):
     * water, then a land spit, then open water again: the spit's rows {from, to) are cut. Null when there is no such spit (or something built).
     */
    /** Widest strip of still water between the wall and the real shore that is filled as quay instead (the quay runs on into the bank). */
    static final int MOAT_FILL = 3;

    /** Rows 1..g of water right against the wall with natural land at g + 1 (g <= MOAT_FILL): the quay is paved out to the land. 0 = none. */
    static int moatFill(int[] col) {
        int g = 0;
        while (g + 1 < col.length && col[g + 1] == 0) g++;
        return g >= 1 && g <= MOAT_FILL && g + 1 < col.length && col[g + 1] == 1 ? g : 0;
    }

    static int[] moatCut(int[] col) {
        int k = 1, n = col.length - 1;
        while (k <= n && col[k] == 0) k++;
        if (k == 1 || k > n || col[k] != 1) return null;   // no water against the wall, or no land after it
        int from = k;
        while (k <= n && col[k] == 1) k++;
        if (k > n || col[k] != 0) return null;              // the land runs on (a bank, not a spit) or something built
        return new int[]{from, k};
    }

    private static int lowest(IntBinaryOperator bed, int x, int z0, int z1) {
        int lo = Integer.MAX_VALUE;
        for (int z = z0; z <= z1; z++) lo = Math.min(lo, bed.applyAsInt(x, z));
        return lo;
    }

    /**
     * Reclaimed town ground: every town column (z < 0, landward of the quay) within {@link #RECLAIM_MARGIN} of an occupied cell (piece body or
     * street, town-local keys {@code (x << 32) ^ (z & 0xffffffffL)}) whose natural top is under water (< sea - 1) and not deeper than {@link #MAX_FILL},
     * as a FILL cell with its top at sea - 1. A building gap or a backwater inside the town is then bank, not river.
     */
    static List<Cell> reclaim(java.util.Set<Long> occupied, IntBinaryOperator top, int sea) {
        java.util.Set<Long> seen = new java.util.HashSet<>();
        List<Cell> out = new ArrayList<>();
        for (long k : occupied) {
            int ox = (int) (k >> 32), oz = (int) k;
            for (int dx = -RECLAIM_MARGIN; dx <= RECLAIM_MARGIN; dx++) for (int dz = -RECLAIM_MARGIN; dz <= RECLAIM_MARGIN; dz++) {
                int x = ox + dx, z = oz + dz;
                if (z >= 0 || !seen.add(((long) x << 32) ^ (z & 0xffffffffL))) continue;
                int t = top.applyAsInt(x, z);
                if (t < sea - 1 && t >= sea - 1 - MAX_FILL) out.add(new Cell(x, z, sea - 1, FILL));
            }
        }
        out.sort(java.util.Comparator.comparingInt(Cell::x).thenComparingInt(Cell::z));
        return out;
    }

    static boolean inDock(List<int[]> docks, int x, int margin) {
        for (int[] d : docks) if (x >= d[0] - margin && x <= d[1] + margin) return true;
        return false;
    }

    /** Columns of the lane outside the dock heads that got no wall (bed too deep): 0 on a complete quay front. */
    static int gaps(Map<Integer, Integer> laneY, List<int[]> docks, List<Cell> cells) {
        java.util.Set<Integer> walled = new java.util.HashSet<>();
        for (Cell c : cells) if (c.kind() == WALL || c.kind() == POST) walled.add(c.x());
        int n = 0;
        for (int x : laneY.keySet()) if (!inDock(docks, x, 0) && !walled.contains(x)) n++;
        return n;
    }
}
