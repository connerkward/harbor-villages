// Conner Ward via Opus 5.5 2026
package io.github.connerkward.ports;

import java.util.ArrayList;
import java.util.List;
import java.util.function.IntBinaryOperator;

/**
 * River quay with a lower berth (Conner 2026-12-17: "think about how a riverside dock actually works. also use stairs, not ladders"; replaces the
 * 0.7.7 plank landing stage). Modelled on the Seine's two-level quays (street quay above, "bas-port" berth just over the water, joined by stairs and
 * a cart ramp running along the wall face), Thames watermen's stairs (steps down the wall face into the water) and Rhine/Dutch quays (vertical stone
 * face, timber fender piles, bollards, a crane at the edge with its arm over the berth, a slipway). Town frame: x along the shore, +z toward the
 * water; the upper quay (the town's stone quay, top block y {@code upper}) ends in its wall on row {@code shoreZ - 1}. In front of it:
 * <ul>
 * <li>lower quay, rows {@code shoreZ} and {@code shoreZ + 1}: deck block at the water surface ({@code sea - 1}, so it stands one block above the water
 *     beneath), vertical face to the river on its outer row; stone with a timber deck where the crane works (style STONE), or planks on stone piers
 *     (style TIMBER);</li>
 * <li>row {@code shoreZ + 2}: timber fender piles every {@link #FENDER_EVERY}, the watermen's stairs (down the face into the water, along the wall) and
 *     the slipway at one end; nothing else, so the berth projects 3 rows past the old shoreline;</li>
 * <li>stairs from the lower to the upper quay along the wall face (row {@code shoreZ}), one flight per {@link #FLIGHT_EVERY} blocks and one at each
 *     end, and a 2-wide cart ramp at the other end; bollards on the outer edge every {@link #BOLLARD_EVERY};</li>
 * <li>two berths (MM-D582, Q285 A: "make sure sable ships and vanilla boats / small ships have enough space"), one when the run holds only one:
 *     {@link #BERTH_LEN} along the face, a box {@link #BERTH_W} rows out from it dug to {@link #BERTH_DRAFT} blocks of water (natural water only,
 *     sloping back to the bed); each berth has its crane on the upper quay edge (arm out over the berth), its timber deck section (style STONE) and
 *     its watermen's stairs at its upstream end. Sized for Small Ships' galleon (hull 12.75 x 5, 1.5 below the waterline) and a small Sable / Create
 *     Aeronautics hull (assumed 14 x 5, 2 below).</li>
 * </ul>
 * Pure.
 */
final class RiverQuay {
    private RiverQuay() {}

    enum Style { STONE, TIMBER }

    /** Cell kinds. */
    static final int DECK_STONE = 0, DECK_PLANK = 1, PIER = 2, FENDER = 3, BOLLARD = 4, STAIR = 5, SOLID = 6, SLAB = 7, WATER_STAIR = 8, SLIP = 9,
            CRANE_POST = 10, CRANE_ARM = 11, CRANE_HOOK = 12, DIG = 13;
    /** Stair / slab facing in the town frame: the direction the stair rises toward (along the shore +x or -x). */
    static final int RISE_PLUS_X = 1, RISE_MINUS_X = -1;

    static final int DEPTH = 3, FENDER_EVERY = 4, BOLLARD_EVERY = 5, FLIGHT_EVERY = 16, PIER_EVERY = 4, MIN_RUN = 12;
    /** Berth: length along the face, clear rows out from it, water depth (blocks of water over the floor). */
    static final int BERTH_LEN = 16, BERTH_W = 6, BERTH_DRAFT = 3;
    static final double MAX_SHARE = 0.25;

    /** One cell: town-local x, z, y, kind, and a facing / variant value (stairs: RISE_*; others 0). */
    record Cell(int x, int z, int y, int kind, int dir) {
        Cell(int x, int z, int y, int kind) { this(x, z, y, kind, 0); }
    }

    /** Is a 3-row berth allowed on a channel this wide (water from the old shoreline to the far bank)? */
    static boolean fits(int width) { return DEPTH <= MAX_SHARE * width; }

    /** Water columns (top below sea - 1) from row {@code shoreZ} out at column x, until land or {@code cap}. */
    static int width(IntBinaryOperator top, int sea, int x, int shoreZ, int cap) {
        int w = 0;
        while (w < cap && top.applyAsInt(x, shoreZ + w) < sea - 1) w++;
        return w;
    }

    /** Narrowest channel over x0..x1 (every 4 and both ends). */
    static int channel(IntBinaryOperator top, int sea, int x0, int x1, int shoreZ) {
        int min = Integer.MAX_VALUE;
        for (int x = x0; ; x = Math.min(x + 4, x1)) {
            min = Math.min(min, width(top, sea, x, shoreZ, 200));
            if (x >= x1) break;
        }
        return min;
    }

    /**
     * Cells over the straight quay x0..x1. {@code upper} = the upper quay's top block y, {@code sea} = sea level (water surface block sea - 1).
     * {@code berths}: start x of each berth ({@link #berthStarts}). Empty when the run is shorter than {@link #MIN_RUN}.
     */
    static List<Cell> plan(int x0, int x1, int shoreZ, int upper, int sea, List<Integer> berths, Style style) {
        List<Cell> out = new ArrayList<>();
        if (x1 - x0 + 1 < MIN_RUN) return out;
        int deck = sea - 1, r0 = shoreZ, r1 = shoreZ + 1, face = shoreZ + 2;
        // features along the run: cart ramp at the x1 end (4 columns), slipway at the x0 end (row `face`, 4 columns), flights of stairs against the wall
        int rampFrom = x1 - 3;
        List<Integer> flights = new ArrayList<>();
        flights.add(x0 + 1);
        for (int f = x0 + FLIGHT_EVERY; f + 2 < rampFrom - 2; f += FLIGHT_EVERY) flights.add(f);
        List<Integer> cranes = new ArrayList<>(), waterStairs = new ArrayList<>();
        for (int b : berths) { cranes.add(b + BERTH_LEN / 2); waterStairs.add(b); }
        if (berths.isEmpty()) { cranes.add((x0 + x1) / 2); waterStairs.add(Math.max(x0 + 6, Math.min(rampFrom - 5, (x0 + x1) / 2 + 4))); }
        java.util.Set<Integer> flightCols = new java.util.HashSet<>();
        for (int f : flights) { flightCols.add(f); flightCols.add(f + 1); }
        for (int x = x0; x <= x1; x++) {
            int craneX = nearest(cranes, x);
            int waterStair = nearest(waterStairs, x);
            boolean timber = style == Style.TIMBER || Math.abs(x - craneX) <= 4;
            boolean ramp = x >= rampFrom;
            for (int z = r0; z <= r1; z++) {
                if (ramp) {   // cart ramp, 2 wide, rising along +x to the upper quay: slab, block, slab, block
                    int k = x - rampFrom;
                    int y = deck + 1 + k / 2;
                    out.add(new Cell(x, z, y, k % 2 == 0 ? SLAB : SOLID));
                    continue;
                }
                if (z == r0 && flightCols.contains(x)) continue;   // the flight replaces the deck there
                out.add(new Cell(x, z, deck, timber ? DECK_PLANK : DECK_STONE));
                if (timber && (style == Style.TIMBER ? Math.floorMod(x - x0, PIER_EVERY) == 0 || x == x1 : z == r1 && Math.floorMod(x - craneX, PIER_EVERY) == 0))
                    out.add(new Cell(x, z, deck - 1, PIER));
            }
            // flights of stairs against the wall, rising along +x: stair at deck + 1, stair at deck + 2 (= the upper quay's top), solid under it
            for (int f : flights) {
                if (x == f) { out.add(new Cell(x, r0, deck, SOLID)); out.add(new Cell(x, r0, deck + 1, STAIR, RISE_PLUS_X)); }
                if (x == f + 1) { out.add(new Cell(x, r0, deck + 1, SOLID)); out.add(new Cell(x, r0, upper, STAIR, RISE_PLUS_X)); }
            }
            // outer row: fenders, watermen's stairs, slipway
            if (x >= x0 && x < x0 + 4) out.add(new Cell(x, face, deck - (x - x0), SLIP, RISE_MINUS_X));
            else if (x >= waterStair && x < waterStair + 3) out.add(new Cell(x, face, deck - (x - waterStair), WATER_STAIR, RISE_MINUS_X));
            else if (!ramp && Math.floorMod(x - x0, FENDER_EVERY) == 2) out.add(new Cell(x, face, deck, FENDER));
            boolean byWaterStair = x >= waterStair - 1 && x < waterStair + 3;   // the deck beside the watermen's stairs stays open to step onto them
            if (!ramp && Math.floorMod(x - x0, BOLLARD_EVERY) == 3 && !cranes.contains(x) && !byWaterStair) out.add(new Cell(x, r1, deck + 1, BOLLARD));
        }
        // a crane per berth on the upper quay edge (row shoreZ - 2), arm out over the berth water (row face + 1)
        for (int craneX : cranes) {
            out.add(new Cell(craneX, shoreZ - 2, upper + 1, CRANE_POST));
            for (int z = shoreZ - 2; z <= face + 1; z++) out.add(new Cell(craneX, z, upper + 5, CRANE_ARM));
            out.add(new Cell(craneX, face + 1, upper + 3, CRANE_HOOK));   // hook (barrel) 4 clear blocks over the water: a moored hull passes under
        }
        return out;
    }

    private static int nearest(List<Integer> xs, int x) {
        int best = xs.get(0);
        for (int v : xs) if (Math.abs(v - x) < Math.abs(best - x)) best = v;
        return best;
    }

    /** Start x of each berth between the slipway (x0..x0+3) and the cart ramp (x1-3..x1): two spread evenly when the run holds two, else one in the
     *  middle, else none. */
    static List<Integer> berthStarts(int x0, int x1) {
        int a = x0 + 4, b = x1 - 4, n = b - a + 1;
        if (n >= 2 * BERTH_LEN + 2) { int gap = n - 2 * BERTH_LEN; return List.of(a + gap / 3, b - BERTH_LEN + 1 - gap / 3); }
        if (n >= BERTH_LEN) return List.of(a + (n - BERTH_LEN) / 2);
        return List.of();
    }

    /** Is the berth box (BERTH_LEN along the face from {@code start}, rows face + 1 .. face + BERTH_W) open water (natural, at least 1 deep) all over,
     *  and no more than {@link BerthBasin#MAX_DIG} short of {@link #BERTH_DRAFT} anywhere? */
    static boolean berthOk(IntBinaryOperator top, int sea, int start, int shoreZ) {
        int face = shoreZ + DEPTH - 1;
        for (int x = start; x < start + BERTH_LEN; x++)
            for (int z = face + 1; z <= face + BERTH_W; z++) {
                int depth = sea - 1 - top.applyAsInt(x, z);
                if (depth < 1 || BERTH_DRAFT - depth > BerthBasin.MAX_DIG) return false;
            }
        return true;
    }

    /** The berth box dug to {@link #BERTH_DRAFT} of water, sloping back to the natural bed over {@link BerthBasin#SLOPE} (along the face and out
     *  into the river; never under the quay, never in land). DIG cells, y = the new floor block. */
    static List<Cell> dig(IntBinaryOperator top, int sea, int start, int shoreZ) {
        int face = shoreZ + DEPTH - 1, floor = sea - 1 - BERTH_DRAFT;
        List<Cell> out = new ArrayList<>();
        for (int x = start - BerthBasin.SLOPE; x < start + BERTH_LEN + BerthBasin.SLOPE; x++)
            for (int z = face + 1; z <= face + BERTH_W + BerthBasin.SLOPE; z++) {
                int nat = top.applyAsInt(x, z);
                if (nat >= sea - 1) continue;
                int ring = Math.max(Math.max(start - x, x - (start + BERTH_LEN - 1)), z - (face + BERTH_W));
                int f = BerthBasin.floorY(nat, floor, Math.max(0, ring));
                if (f < nat) out.add(new Cell(x, z, f, DIG));
            }
        return out;
    }

    /** Berth points (local x, z) for ships: the middle of each usable berth, hull centre 3 rows off the face; the run's middle when none is usable. */
    static int[][] berths(int x0, int x1, int shoreZ, List<Integer> usable) {
        int z = shoreZ + DEPTH + 2;
        if (usable.isEmpty()) return new int[][]{{(x0 + x1) / 2, shoreZ + DEPTH}};
        int[][] out = new int[usable.size()][];
        for (int i = 0; i < usable.size(); i++) out[i] = new int[]{usable.get(i) + BERTH_LEN / 2, z};
        return out;
    }
}
