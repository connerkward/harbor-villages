// Conner Ward via Opus 5.6 2026
package io.github.connerkward.ports;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiPredicate;
import java.util.function.IntBinaryOperator;

/**
 * Full depth right up to the quay (Conner 2026-12-22, MM-556: "right underneath the quay ... needs to be completely the maximum depth of the river it's next to. The
 * bunch of dirt and sand that's right underneath there is a liability for ships running aground"). Pure: town frame, x along the shore, +z toward the water, wall row
 * {@code shoreZ - 1}. In front of every wall or pier column that meets water the bed is dug to one flat depth, the deepest the water beside it is, from the wall face out
 * until the natural bed is that deep; past the ends it slopes back over {@link BerthBasin#SLOPE}. The ground under the wall itself becomes a stone face down to that bed.
 * Placed before everything else, so walls, steps and piles built afterwards stand on the new bed. Never raises a bed, never digs land outside the wall's own cut rows.
 */
final class QuayDredge {
    private QuayDredge() {}

    /** Rows out from the wall that are looked at and dug at most; rows always dug (a wide hull and room to come alongside). */
    static final int REACH = 24, ALWAYS = 14;
    /** Water depth: at least this (a brig draws 4.8), at most this on a river / at sea (a deep sea floor needs no trench to the bottom). */
    static final int MIN_DEPTH = 6, MAX_RIVER = 12, MAX_SEA = 10;
    /** Round a pier: this many blocks beside it and beyond its head, room for a ship on every side. */
    static final int PIER_ROOM = 12;

    record Plan(int depth, List<QuayFront.Cell> cells) {}

    /**
     * @param edge    wall and dock columns along the shore -> the first row in front of the wall (the wall stands in the row before it)
     * @param shoreZ  nothing is dug landward of this row past the wall's own columns
     * @param least   the depth dug to even where the water is shallower everywhere ({@link #MIN_DEPTH} where Sable ships berth)
     * @param piers   {x0, x1, end row} per pier
     * @param top     natural top solid block
     * @param cut     land cells the quay front already cuts to water (they are dug on down); all other land stays
     * @param blocked cells never touched (kept chunks, his sand and soil in front of the wall)
     */
    static Plan plan(Map<Integer, Integer> edge, List<int[]> piers, int shoreZ, int least, IntBinaryOperator top, int sea, boolean river, BiPredicate<Integer, Integer> cut, BiPredicate<Integer, Integer> blocked) {
        Map<Integer, Integer> width = new HashMap<>();   // the wet columns: rows of water in front
        int deepest = 0;
        for (Map.Entry<Integer, Integer> en : edge.entrySet()) {
            int x = en.getKey(), z0 = en.getValue(), first = -1, w = 0;
            for (int k = 0; k < (river ? 64 : REACH); k++) {
                int d = sea - 1 - top.applyAsInt(x, z0 + k);
                if (d > 0) { if (first < 0) first = k; w = k + 1; }
                else if (k >= QuayFront.POCKET_ROWS) break;   // the far bank, an island
            }
            if (first < 0 || first >= QuayFront.POCKET_ROWS) continue;   // a dry end: no ship lies here
            width.put(x, w);
            for (int k = 0; k < w; k++) deepest = Math.max(deepest, sea - 1 - top.applyAsInt(x, z0 + k));
        }
        if (width.isEmpty()) return new Plan(0, List.of());
        int depth = Math.max(least, Math.min(deepest, river ? MAX_RIVER : MAX_SEA)), floor = sea - 1 - depth;
        Map<Long, Integer> ring = new HashMap<>();   // 0 = dug to the full depth, 1.. = the slope round it
        for (Map.Entry<Integer, Integer> e : width.entrySet()) {
            int x = e.getKey(), z0 = edge.get(x), last = Math.min(REACH, Math.max(QuayFront.POCKET_ROWS, e.getValue() - (river ? BerthBasin.SLOPE : 0)));   // the far bank keeps its foot
            for (int k = 0; k < last; k++) {
                if (k >= ALWAYS && top.applyAsInt(x, z0 + k) <= floor) break;   // the natural bed is as deep from here on
                ring.put(key(x, z0 + k), 0);
            }
        }
        for (int[] p : piers) for (int x = p[0] - PIER_ROOM; x <= p[1] + PIER_ROOM; x++) for (int z = shoreZ + 1; z <= p[2] + PIER_ROOM; z++) ring.put(key(x, z), 0);
        ArrayDeque<Long> queue = new ArrayDeque<>(ring.keySet());
        while (!queue.isEmpty()) {
            long c = queue.poll();
            int r = ring.get(c), cx = (int) (c >> 32), cz = (int) c;
            if (r == BerthBasin.SLOPE) continue;
            for (int dx = -1; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++)
                if (cz + dz >= shoreZ && ring.putIfAbsent(key(cx + dx, cz + dz), r + 1) == null) queue.add(key(cx + dx, cz + dz));
        }
        List<QuayFront.Cell> out = new ArrayList<>();
        for (Map.Entry<Long, Integer> e : ring.entrySet()) {
            int x = (int) (e.getKey() >> 32), z = (int) (long) e.getKey(), nat = top.applyAsInt(x, z), r = e.getValue();
            if (edge.containsKey(x) && z < edge.get(x)) continue;   // behind the wall
            if (blocked.test(x, z) || nat >= sea - 1 && !(r == 0 && cut.test(x, z))) continue;
            int f = r == 0 ? floor : BerthBasin.floorY(nat, floor, r);   // at the quay always: Streams and WWOO can leave a bed the noise does not show
            if (r == 0 || f < nat) out.add(new QuayFront.Cell(x, z, f, QuayFront.DIG));
        }
        for (int x : width.keySet()) if (!blocked.test(x, edge.get(x) - 1)) out.add(new QuayFront.Cell(x, edge.get(x) - 1, floor, QuayFront.FACE));
        out.sort(Comparator.comparingInt((QuayFront.Cell c) -> c.x()).thenComparingInt(QuayFront.Cell::z));
        return new Plan(depth, out);
    }

    /** A column of ground at or one block over the water, within {@link QuayFront#POCKET_ROWS} rows in front of a wall or dock face ({@code edge0} = the first row before it, null = no face here). */
    static boolean strip(Integer edge0, int z, int top, int sea) { return edge0 != null && z >= edge0 && z < edge0 + QuayFront.POCKET_ROWS && top >= sea - 1 && top <= sea; }

    /** One edge row for a straight wall. */
    static Map<Integer, Integer> straight(Iterable<Integer> columns, int shoreZ) { Map<Integer, Integer> m = new HashMap<>(); for (int x : columns) m.put(x, shoreZ); return m; }

    /** Rows and columns between two real samples in open water. */
    static final int STRIDE = 4;

    /**
     * Terrain noise costs 1 to 10 ms a column and a town's bed is thousands of columns (measured 4 to 31 s a port, 2026-12-22): open water is read every
     * {@link #STRIDE} blocks and blended between; every column of a cell with a corner within 4 blocks of the surface is read exactly, so banks and dry land stay exact.
     */
    static IntBinaryOperator coarse(IntBinaryOperator exact, int sea) {
        return (x, z) -> {
            int x0 = Math.floorDiv(x, STRIDE) * STRIDE, z0 = Math.floorDiv(z, STRIDE) * STRIDE, fx = x - x0, fz = z - z0;
            if (fx == 0 && fz == 0) return exact.applyAsInt(x, z);
            int a = exact.applyAsInt(x0, z0), b = exact.applyAsInt(x0 + STRIDE, z0), c = exact.applyAsInt(x0, z0 + STRIDE), d = exact.applyAsInt(x0 + STRIDE, z0 + STRIDE);
            if (Math.max(Math.max(a, b), Math.max(c, d)) >= sea - 5) return exact.applyAsInt(x, z);
            return Math.floorDiv((a * (STRIDE - fx) + b * fx) * (STRIDE - fz) + (c * (STRIDE - fx) + d * fx) * fz + STRIDE * STRIDE / 2, STRIDE * STRIDE);   // nearest block
        };
    }

    private static long key(int x, int z) { return ((long) x << 32) | (z & 0xffffffffL); }

    /** Blocks from the surface block down that river steps on a sea-level quay use (their floor is at sea - 2). */
    static final int STEP_DEPTH = 2;

    /** The bed's cells with the stone face lowered under every river step that goes below the surface: it is placed first, and filled the lower half of the steps in (0.7.39 to 0.7.44, seen at 99,4). */
    static List<QuayFront.Cell> underSteps(List<QuayFront.Cell> bed, List<QuayFront.Cell> quay, int sea) {
        java.util.Set<Long> low = new java.util.HashSet<>();
        for (QuayFront.Cell q : quay) if (QuayDesign.isGhat(q.kind()) && q.y() < sea) low.add(QuayDesign.key(q.x(), q.z()));
        return bed.stream().map(q -> q.kind() == QuayFront.FACE && low.contains(QuayDesign.key(q.x(), q.z())) ? new QuayFront.Cell(q.x(), q.z(), q.y(), QuayFront.FACE_LOW) : q).toList();
    }
}
