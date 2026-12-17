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

    static final int PAVE = 0, WALL = 1, POST = 2, STEP = 3, DREDGE = 4, FILL = 5, DIG = 6;
    /**
     * Rounded quay ends (Conner 2026-12-16: "round them off at the end ... like a really wide U"). Where the town stops (not at a dock head) the
     * quay's water edge runs on along the shore until the bank behind it is dry ground (at most {@link #MAX_EXTEND} columns), then turns back to
     * land on a quarter circle of radius {@code wallZ + 1} centred on the lane's front row, so the wall leaves the straight quay tangentially and
     * meets the bank at right angles: from above the whole quay is a long, shallow U. Cells inside the arc are paved; the quay over the lane is
     * unchanged.
     */
    static final int MAX_EXTEND = 12;
    /** Half-width of the wall's band round the arc: a cell is wall when its centre is within this of the radius (an 8-connected digital circle). */
    static final double ARC_BAND = 0.7;
    /** Rows in front of the wall cut to water where the bank juts out past the dock heads' line (a quay always fronts water). */
    static final int DREDGE_ROWS = 3;
    /** Town columns within this many blocks of a piece or street are town ground: water there is reclaimed (the carve shield's margin). */
    static final int RECLAIM_MARGIN = 3;
    /** Deepest quay foundation (lane y down to the bed). */
    static final int MAX_FILL = 14;
    static final int POST_EVERY = 5, STEP_EVERY = 12;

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
            if (Math.floorMod(x, STEP_EVERY) == 6 && !inDock(docks, x, 2) && Math.floorMod(x, POST_EVERY) != 2) out.add(new Cell(x, shoreZ, y - 1, STEP));
        }
        out.addAll(ends(out, laneY, wallZ, docks, bed, sea));
        return out;
    }

    /** The rounded ends of the planned quay cells {@code q} (see {@link #MAX_EXTEND}); {@code sea} MIN_VALUE = no dry-ground search. */
    static List<Cell> ends(List<Cell> q, Map<Integer, Integer> laneY, int wallZ, List<int[]> docks, IntBinaryOperator bed, int sea) {
        java.util.Map<Integer, Integer> walled = new java.util.TreeMap<>();
        for (Cell c : q) if (c.kind() == WALL || c.kind() == POST) walled.put(c.x(), c.y());
        int r = wallZ + 1, zc = -1;
        List<Cell> out = new ArrayList<>();
        for (var e : walled.entrySet()) {
            for (int s : new int[]{-1, 1}) {
                int x0 = e.getKey(), y = e.getValue();
                if (walled.containsKey(x0 + s) || inDock(docks, x0 + s, 0)) continue;   // not an end, or the quay meets a dock head
                // run on along the shore until the bank behind the arc's landing is dry (top >= sea - 1 two rows inland)
                int ext = 0;
                if (sea != Integer.MIN_VALUE)
                    for (int k = 0; k <= MAX_EXTEND; k++) { if (bed.applyAsInt(x0 + s * (k + r), zc - 1) >= sea - 1) { ext = k; break; } }
                List<Cell> end = new ArrayList<>();
                boolean ok = true;
                for (int k = 1; k <= ext && ok; k++) {
                    int x = x0 + s * k;
                    if (inDock(docks, x, 1) || walled.containsKey(x) || y - lowest(bed, x, zc, wallZ) > MAX_FILL) { ok = false; break; }
                    for (int z = zc; z < wallZ; z++) end.add(new Cell(x, z, y, PAVE));
                    end.add(new Cell(x, wallZ, y, WALL));
                    if (sea != Integer.MIN_VALUE) end.addAll(dredge(x, wallZ + 1, bed, sea));
                }
                if (!ok) { out.addAll(end); continue; }
                int xc = x0 + s * ext;
                for (int dx = 1; dx <= r; dx++) {
                    int x = xc + s * dx;
                    if (inDock(docks, x, 1) || walled.containsKey(x) || y - lowest(bed, x, zc, wallZ) > MAX_FILL) break;
                    for (int dz = 0; dz <= r; dz++) {
                        double d = Math.hypot(dx, dz);
                        if (Math.abs(d - r) <= ARC_BAND) end.add(new Cell(x, zc + dz, y, WALL));
                        else if (d < r) end.add(new Cell(x, zc + dz, y, PAVE));
                    }
                }
                out.addAll(end);
            }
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
