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
 * <li>stairs from the lower to the upper quay cut into the quay wall (row {@code shoreZ - 1}, behind the face line: Conner 2026-12-17 "the stone
 *     should be inside the quay line"), rising along it, one flight per {@link #FLIGHT_EVERY} blocks and one at the start, and a 2-wide cart ramp
 *     at the other end; bollards on the outer edge every {@link #BOLLARD_EVERY}, stone on stone deck, a log on timber deck ("why are you having
 *     stone fences on a wooden dock?");</li>
 * <li>two berths (MM-D582, Q285 A: "make sure sable ships and vanilla boats / small ships have enough space"), one when the run holds only one:
 *     up to {@link #BERTH_LEN} along the face (MM-D771), a box {@link #BERTH_W} rows out from it dug to {@link #BERTH_DEEP} blocks of water where the
 *     bed allows (natural water only, sloping back to the bed); each berth has its crane on the upper quay edge (arm out over the berth), its timber deck section (style STONE) and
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
            CRANE_POST = 10, CRANE_ARM = 11, CRANE_HOOK = 12, DIG = 13, CUT = 14;
    /** BOLLARD variant (dir): stone post, or a timber one on a plank deck. */
    static final int BOLLARD_STONE = 0, BOLLARD_TIMBER = 1;
    /** Stair / slab facing in the town frame: the direction the stair rises toward (along the shore +x or -x). */
    static final int RISE_PLUS_X = 1, RISE_MINUS_X = -1;

    static final int DEPTH = 3, FENDER_EVERY = 4, BOLLARD_EVERY = 5, FLIGHT_EVERY = 16, PIER_EVERY = 4, MIN_RUN = 12, RAMP_COLS = 4,
            /** Shortest landing with the design: the cart ramp and as much deck again (without it the flights and the slipway need {@link #MIN_RUN}). */
            MIN_LANDING = 8;
    /** The river landing's top block against sea level: its top face is at sea level, where vanilla boats ride at 62.3 to 62.9 in all weather (MM-572). The pier's boat ledge at sea: {@link StraightPier#LEDGE}. */
    static final int LANDING = -1;
    /** Berth: length along the face, clear rows out from it, water depth (blocks of water over the floor). */
    static final int BERTH_LEN = 40, BERTH_MIN = 16, BERTH_W = 6, BERTH_DRAFT = 3,
            /** Water a berth is dug to where the bed allows (MM-D771): the brig draws 4.9 and the merchant cog 4.8, and a hull dips up to 1 in waves. */
            BERTH_DEEP = 6;

    /** A berth along the face: first column, length, and the water it is dug to. */
    record Berth(int start, int len, int draft) {
        int end() { return start + len - 1; }
        int mid() { return start + len / 2; }
        /** As stored in the piece's id; a plain number is a berth from before 0.7.49, 16 long. */
        String save() { return start + "x" + len; }
        static Berth load(String s) { int i = s.indexOf('x'); return i < 0 ? new Berth(Integer.parseInt(s), 16, BERTH_DRAFT) : new Berth(Integer.parseInt(s.substring(0, i)), Integer.parseInt(s.substring(i + 1)), BERTH_DRAFT); }
    }
    static final double MAX_SHARE = 0.25;

    /** One cell: town-local x, z, y, kind, and a facing / variant value (stairs: RISE_*; others 0). */
    record Cell(int x, int z, int y, int kind, int dir) {
        Cell(int x, int z, int y, int kind) { this(x, z, y, kind, 0); }
    }

    /** Is a 3-row berth allowed on a channel this wide (water from the old shoreline to the far bank)? */
    static boolean fits(int width) { return DEPTH <= MAX_SHARE * width; }

    /** Water columns (top below sea - 1) from row {@code shoreZ} out at column x, until land or {@code cap}. Up to {@link QuayFront#DREDGE_ROWS}
     *  rows of bank right at the shore row count as channel (the quay front cuts them to water; a town at -152,-5392 read 0 on a 90+ wide river
     *  because its shore row was a strip of sand). */
    static int width(IntBinaryOperator top, int sea, int x, int shoreZ, int cap) {
        int w = 0;
        while (w < QuayFront.DREDGE_ROWS && top.applyAsInt(x, shoreZ + w) >= sea - 1) w++;
        if (w > 0 && top.applyAsInt(x, shoreZ + w) >= sea - 1) return 0;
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
    * {@code berths}: {@link #berths(int, int, boolean, java.util.function.IntUnaryOperator)}. Empty when the run is too short for a whole landing.
     */
    static List<Cell> plan(int x0, int x1, int shoreZ, int upper, int sea, List<Berth> berths, Style style) { return plan(x0, x1, shoreZ, upper, sea, berths, style, false); }

    /**
     * {@code design} (quay design v1, his stop 3, MM-497): the lower berth keeps its deck, piers, fenders, cranes and cart ramp, but the flights cut along the
     * wall, the lower deck's bollards, the watermen's stairs and the slipway are not built (he took them all out: the upper quay's edge flights are the way
     * down, the water face stays open); the mooring bollards stand on the upper quay's wall instead, opposite each fender pile (his bollards at the fenders).
     */
    static List<Cell> plan(int x0, int x1, int shoreZ, int upper, int sea, List<Berth> berths, Style style, boolean design) {
        List<Cell> out = new ArrayList<>();
        if (x1 - x0 + 1 < (design ? MIN_LANDING : MIN_RUN)) return out;
        int deck = sea + LANDING, r0 = shoreZ, r1 = shoreZ + 1, face = shoreZ + 2;
        // features along the run: cart ramp at the x1 end (4 columns), slipway at the x0 end (row `face`, 4 columns), flights of stairs against the wall
        int rampFrom = x1 - RAMP_COLS + 1;
        List<Integer> flights = new ArrayList<>();
        flights.add(x0 + 1);
        for (int f = x0 + FLIGHT_EVERY; f + 2 < rampFrom - 2; f += FLIGHT_EVERY) flights.add(f);
        List<Integer> cranes = new ArrayList<>(), waterStairs = new ArrayList<>();
        for (Berth b : berths) { cranes.add(b.mid()); waterStairs.add(b.start()); }
        if (berths.isEmpty()) { cranes.add((x0 + x1) / 2); waterStairs.add(Math.max(x0 + 6, Math.min(rampFrom - 5, (x0 + x1) / 2 + 4))); }
        for (int x = x0; x <= x1; x++) {
            int craneX = nearest(cranes, x);
            int waterStair = nearest(waterStairs, x);
            boolean timber = style == Style.TIMBER || Math.abs(x - craneX) <= 4;
            boolean ramp = x >= rampFrom;
            for (int z = r0; z <= r1; z++) {
                if (ramp) {   // cart ramp, 2 wide, rising along +x to the upper quay: slab, block, slab, block
                    int half = 2 * (upper - deck) - (x1 - x);   // half blocks over the deck
                    if (half > 0) { out.add(new Cell(x, z, deck + (half + 1) / 2, half % 2 == 1 ? SLAB : SOLID)); continue; }
                }
                out.add(new Cell(x, z, deck, timber ? DECK_PLANK : DECK_STONE));
                if (timber && (style == Style.TIMBER ? Math.floorMod(x - x0, PIER_EVERY) == 0 || x == x1 : z == r1 && Math.floorMod(x - craneX, PIER_EVERY) == 0))
                    out.add(new Cell(x, z, deck - 1, PIER));
            }
            // flights of stairs cut into the quay wall (row shoreZ - 1), rising along +x from the deck: stair at deck + 1 (stepped onto from the deck
            // beside it), stair at deck + 2 (= the upper quay's top); the wall above each step is cut away
            int wallZ = shoreZ - 1;
            for (int f : design ? List.<Integer>of() : flights) {
                if (x == f) { out.add(new Cell(x, wallZ, deck + 1, STAIR, RISE_PLUS_X)); for (int y = deck + 2; y <= upper + 2; y++) out.add(new Cell(x, wallZ, y, CUT)); }
                if (x == f + 1) { out.add(new Cell(x, wallZ, upper, STAIR, RISE_PLUS_X)); for (int y = upper + 1; y <= upper + 2; y++) out.add(new Cell(x, wallZ, y, CUT)); }
            }
            // outer row: fenders, watermen's stairs, slipway
            if (x >= x0 && x < x0 + 4) { if (!design) out.add(new Cell(x, face, deck - (x - x0), SLIP, RISE_MINUS_X)); }
            else if (x >= waterStair && x < waterStair + 3) { if (!design) out.add(new Cell(x, face, deck - (x - waterStair), WATER_STAIR, RISE_MINUS_X)); }
            else if (!ramp && Math.floorMod(x - x0, FENDER_EVERY) == 2) { out.add(new Cell(x, face, deck, FENDER)); if (design) out.add(new Cell(x, wallZ, upper + 1, BOLLARD, BOLLARD_STONE)); }
            boolean byWaterStair = x >= waterStair - 1 && x < waterStair + 3;   // the deck beside the watermen's stairs stays open to step onto them
            if (!design && !ramp && Math.floorMod(x - x0, BOLLARD_EVERY) == 3 && !cranes.contains(x) && !byWaterStair) out.add(new Cell(x, r1, deck + 1, BOLLARD, timber ? BOLLARD_TIMBER : BOLLARD_STONE));
        }
        // a crane per berth on the upper quay edge (row shoreZ - 2), arm out over the berth water (row face + 1)
        for (int craneX : cranes) {
            out.add(new Cell(craneX, shoreZ - 2, upper + 1, CRANE_POST));
            for (int z = shoreZ - 2; z <= face + 1; z++) out.add(new Cell(craneX, z, upper + 5, CRANE_ARM));
            out.add(new Cell(craneX, face + 1, upper + 3, CRANE_HOOK));   // hook (barrel) 4 clear blocks over the water: a moored hull passes under
        }
        return out;
    }

    /** Takes out the mooring bollards on columns ({@link QuayDesign#key}) where something else stands or the wall is cut away. */
    static void dropBollards(List<Cell> cells, java.util.Set<Long> taken) { cells.removeIf(q -> q.kind() == BOLLARD && taken.contains(QuayDesign.key(q.x(), q.z()))); }

    /** A crane goes where its mast would stand on a stair or post (seen at 87,72: the mast on the ghat's steps). */
    static void dropCranes(List<Cell> cells, java.util.Set<Long> taken, int shoreZ) {
        java.util.Set<Integer> no = new java.util.HashSet<>();
        for (Cell q : cells) if (q.kind() == CRANE_POST && (taken.contains(QuayDesign.key(q.x(), q.z())) || taken.contains(QuayDesign.key(q.x(), shoreZ - 1)))) no.add(q.x());
        cells.removeIf(q -> q.kind() >= CRANE_POST && q.kind() <= CRANE_HOOK && no.contains(q.x()));
    }

    private static int nearest(List<Integer> xs, int x) {
        int best = xs.get(0);
        for (int v : xs) if (Math.abs(v - x) < Math.abs(best - x)) best = v;
        return best;
    }

    /** Rows the landing takes and the bank rows in front of it that are cut away fit this column's water. */
    static boolean columnFits(IntBinaryOperator top, int sea, int x, int shoreZ) { return fits(width(top, sea, x, shoreZ, 4 * DEPTH)); }

    /**
     * The columns {first, last} of the landing on the wall columns {@code wall}: the longest stretch of at least {@code least} columns that each have the water for it
     * ({@code ok}), a column off each end of the wall, on the run in front of the town ({@code mid}) if it holds one, else on any. Null when none does. MM-572: the
     * narrowest column of the whole run used to decide, so four rows of bank at one end of 198,-66 left a quay on a 48 to 68 wide river without a landing.
     */
    static int[] stretch(java.util.Collection<Integer> wall, int mid, int least, java.util.function.IntPredicate ok) {
        java.util.TreeSet<Integer> xs = new java.util.TreeSet<>(wall);
        int[] best = null;
        boolean front = false;
        for (int x : xs) {
            if (xs.contains(x - 1)) continue;
            int e = x;
            while (xs.contains(e + 1)) e++;
            boolean here = x <= mid && mid <= e;
            for (int i = x + 1; i < e; i++) {
                if (!ok.test(i)) continue;
                int j = i;
                while (j + 1 < e && ok.test(j + 1)) j++;
                if (j - i + 1 >= least && (best == null || here && !front || here == front && j - i > best[1] - best[0])) { best = new int[]{i, j}; front = here; }
                i = j;
            }
        }
        return best;
    }

    /** As above on a river's bed; {@code kept}: nothing may be built at that column. A run whose narrowest sampled column ({@link #channel}) is wide enough is taken whole, as before 0.7.49. */
    static int[] stretch(IntBinaryOperator top, int sea, java.util.Collection<Integer> wall, int mid, int least, int shoreZ, java.util.function.IntPredicate kept) {
        java.util.Set<Integer> at = new java.util.HashSet<>(wall);
        int a = mid, b = mid;
        while (at.contains(a - 1)) a--;
        while (at.contains(b + 1)) b++;
        int from = a + 1, to = at.contains(mid) && b - a >= 2 && fits(channel(top, sea, a + 1, b - 1, shoreZ)) ? b - 1 : a;
        return stretch(wall, mid, least, x -> !kept.test(x) && (x >= from && x <= to || columnFits(top, sea, x, shoreZ)));
    }

    /**
     * The berths of the landing x0..x1 (MM-D771): between the slipway (not with the design) and the cart ramp, on columns with water for one ({@code depth}: how deep the
     * box in front of the column can be dug, under {@link #BERTH_DRAFT} = not at all). {@link #BERTH_LEN} long where the stretch is, else as long as it is, never under
     * {@link #BERTH_MIN}; a second one where there is room for it beside a full one. At most two.
     */
    static List<Berth> berths(int x0, int x1, boolean design, java.util.function.IntUnaryOperator depth) {
        int a = x0 + (design ? 1 : 4), b = x1 - RAMP_COLS;
        List<int[]> free = new ArrayList<>();
        for (int x = a; x <= b; x++) {
            if (depth.applyAsInt(x) < BERTH_DRAFT) continue;
            if (!free.isEmpty() && free.get(free.size() - 1)[1] == x - 1) free.get(free.size() - 1)[1] = x; else free.add(new int[]{x, x});
        }
        List<int[]> got = new ArrayList<>();
        for (int[] f : free) {
            int n = f[1] - f[0] + 1;
            if (n < BERTH_MIN) continue;
            int second = Math.min(BERTH_LEN, n - BERTH_LEN - 2);
            if (second < BERTH_MIN) { int len = Math.min(BERTH_LEN, n); got.add(new int[]{f[0] + (n - len) / 2, len}); continue; }
            int gap = n - BERTH_LEN - second;
            got.add(new int[]{f[0] + gap / 3, BERTH_LEN});
            got.add(new int[]{f[1] - second + 1 - gap / 3, second});
        }
        got.sort(java.util.Comparator.<int[]>comparingInt(g -> -g[1]).thenComparingInt(g -> g[0]));
        List<Berth> out = new ArrayList<>();
        for (int[] g : got.subList(0, Math.min(2, got.size()))) {
            int d = BERTH_DEEP;
            for (int x = g[0]; x < g[0] + g[1]; x++) d = Math.min(d, depth.applyAsInt(x));
            out.add(new Berth(g[0], g[1], d));
        }
        out.sort(java.util.Comparator.comparingInt(Berth::start));
        return out;
    }

    /** As above on water that is deep everywhere. */
    static List<Berth> berths(int x0, int x1, boolean design) { return berths(x0, x1, design, x -> BERTH_DEEP); }

    /** The water the berth box in front of column x (rows face + 1 .. face + BERTH_W) can be dug to: {@link BerthBasin#MAX_DIG} under its shallowest row, 0 where a row is land. */
    static int digDepth(IntBinaryOperator top, int sea, int x, int shoreZ) {
        int face = shoreZ + DEPTH - 1, least = Integer.MAX_VALUE;
        for (int z = face + 1; z <= face + BERTH_W; z++) least = Math.min(least, sea - 1 - top.applyAsInt(x, z));
        return least < 1 ? 0 : least + BerthBasin.MAX_DIG;
    }

    /** The berth box dug to its depth of water, sloping back to the natural bed over {@link BerthBasin#SLOPE} (along the face and out
     *  into the river; never under the quay, never in land). DIG cells, y = the new floor block. */
    static List<Cell> dig(IntBinaryOperator top, int sea, Berth b, int shoreZ) {
        int face = shoreZ + DEPTH - 1, floor = sea - 1 - b.draft(), start = b.start();
        List<Cell> out = new ArrayList<>();
        for (int x = start - BerthBasin.SLOPE; x <= b.end() + BerthBasin.SLOPE; x++)
            for (int z = face + 1; z <= face + BERTH_W + BerthBasin.SLOPE; z++) {
                int nat = top.applyAsInt(x, z);
                if (nat >= sea - 1) continue;
                int ring = Math.max(Math.max(start - x, x - b.end()), z - (face + BERTH_W));
                int f = BerthBasin.floorY(nat, floor, Math.max(0, ring));
                if (f < nat) out.add(new Cell(x, z, f, DIG));
            }
        return out;
    }

    /** Berth points (local x, z) for ships: the middle of each usable berth, hull centre 3 rows off the face; the run's middle when none is usable. */
    static int[][] shipPoints(int x0, int x1, int shoreZ, List<Berth> usable) {
        int z = shoreZ + DEPTH + 2;
        if (usable.isEmpty()) return new int[][]{{(x0 + x1) / 2, shoreZ + DEPTH}};
        int[][] out = new int[usable.size()][];
        for (int i = 0; i < usable.size(); i++) out[i] = new int[]{usable.get(i).mid(), z};
        return out;
    }
}
