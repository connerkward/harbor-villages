// Conner Ward via Opus 5.5 2026
package io.github.connerkward.ports;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Conner 2026-12-17: a river quay is two-level (street quay, lower berth just over the water), joined by stairs along the wall, no ladders. */
class RiverQuayTest {
    static final int SEA = 63, SHORE_Z = 7, UPPER = SEA + 1, X0 = -30, X1 = 50;
    static final List<RiverQuay.Berth> BERTHS = RiverQuay.berths(X0, X1, false);

    static List<RiverQuay.Cell> plan(RiverQuay.Style s) { return RiverQuay.plan(X0, X1, SHORE_Z, UPPER, SEA, BERTHS, s); }

    @Test void staysWithinThreeRowsAndAQuarterOfTheChannel() {
        for (var s : RiverQuay.Style.values())
            for (var q : plan(s)) {
                if (q.kind() >= RiverQuay.CRANE_POST) continue;
                if (q.kind() == RiverQuay.STAIR) { assertEquals(SHORE_Z - 1, q.z(), "flights cut into the quay wall, behind the face line: " + q); continue; }
                assertTrue(q.z() >= SHORE_Z && q.z() <= SHORE_Z + 2, "within 3 rows of the old shoreline: " + q);
                assertTrue(q.x() >= X0 && q.x() <= X1, "along the straight quay only: " + q);
            }
        assertTrue(RiverQuay.fits(12));
        assertFalse(RiverQuay.fits(11));
        assertTrue(RiverQuay.plan(0, 8, SHORE_Z, UPPER, SEA, List.of(), RiverQuay.Style.STONE).isEmpty(), "too short a run: no berth");
    }

    @Test void stairsRunAlongTheWallNoLadders() {
        var c = plan(RiverQuay.Style.STONE);
        long stairs = c.stream().filter(q -> q.kind() == RiverQuay.STAIR).count();
        assertTrue(stairs >= 4, "at least two flights of two steps");
        for (var q : c) if (q.kind() == RiverQuay.STAIR || q.kind() == RiverQuay.WATER_STAIR) assertNotEquals(0, q.dir(), "stairs rise along the shore (parallel to the wall)");
        assertTrue(c.stream().anyMatch(q -> q.kind() == RiverQuay.STAIR && q.x() < X0 + 4), "a flight at one end");
        assertTrue(c.stream().filter(q -> q.kind() == RiverQuay.SLAB).count() >= 4, "a 2-wide cart ramp");
        assertEquals(6, c.stream().filter(q -> q.kind() == RiverQuay.WATER_STAIR).count(), "watermen's stairs into the water at each berth");
        for (var b : BERTHS) assertTrue(c.stream().anyMatch(q -> q.kind() == RiverQuay.WATER_STAIR && q.x() >= b.start() && q.x() <= b.end()), "water stairs in berth " + b);
        assertTrue(c.stream().anyMatch(q -> q.kind() == RiverQuay.SLIP), "slipway");
        assertTrue(c.stream().filter(q -> q.kind() == RiverQuay.FENDER).count() >= 10, "fender piles along the face");
        assertTrue(c.stream().filter(q -> q.kind() == RiverQuay.BOLLARD).count() >= 10, "bollards along the edge");
        assertTrue(c.stream().anyMatch(q -> q.kind() == RiverQuay.CRANE_ARM && q.z() > SHORE_Z + 2), "crane arm out over the berth");
        assertEquals(2, c.stream().filter(q -> q.kind() == RiverQuay.CRANE_POST).count(), "a crane per berth");
        for (var q : c) if (q.kind() == RiverQuay.STAIR) assertTrue(c.stream().noneMatch(d -> d.x() == q.x() && d.z() == q.z() && (d.kind() == RiverQuay.DECK_STONE || d.kind() == RiverQuay.DECK_PLANK)), "no stair on the deck " + q);
    }

    /** MM-D771: berths of 40 where the run is long enough, else whole shorter ones, never under 16; clear of slipway and ramp, never overlapping. */
    @Test void berthsAsLongAsTheRunAllows() {
        for (boolean design : new boolean[]{false, true}) for (int last = 5; last <= 130; last++) {
            var l = RiverQuay.berths(0, last, design);
            int room = last - RiverQuay.RAMP_COLS - (design ? 1 : 4) + 1;
            assertEquals(room < 16 ? 0 : room < 58 ? 1 : 2, l.size(), "run of " + (last + 1));
            if (l.isEmpty()) continue;
            assertEquals(Math.min(40, room), l.stream().mapToInt(RiverQuay.Berth::len).max().getAsInt());
            for (var b : l) assertTrue(b.len() >= 16 && b.len() <= 40 && b.start() >= (design ? 1 : 4) && b.end() <= last - RiverQuay.RAMP_COLS, b + " in " + last);
            if (l.size() == 2) assertTrue(l.get(0).end() + 2 < l.get(1).start() + 1, "two apart: " + l);
        }
        assertEquals(List.of(40, 38), RiverQuay.berths(0, 84, true).stream().map(RiverQuay.Berth::len).toList(), "87,72");
    }

    @Test void berthsStandOnlyWhereTheWaterTakesThem() {
        int face = SHORE_Z + RiverQuay.DEPTH - 1;
        java.util.function.IntBinaryOperator river = (x, z) -> z <= face ? SEA : x == 30 && z == face + 4 ? SEA : x > 60 ? SEA - 2 : SEA - 5;   // a rock in front of column 30, shoals past 60
        java.util.function.IntUnaryOperator depth = x -> RiverQuay.digDepth(river, SEA, x, SHORE_Z);
        assertEquals(0, depth.applyAsInt(30));
        assertEquals(4, depth.applyAsInt(61), "one deep, three may be dug");
        var l = RiverQuay.berths(0, 90, true, depth);
        assertEquals(2, l.size());
        for (var b : l) assertTrue(b.end() < 30 || b.start() > 30, "on the rock: " + b);
        assertEquals(29, l.get(0).len(), "whole and shorter beside it"); assertEquals(6, l.get(0).draft(), "the brig's 4.9 and a dip of 1");
        assertEquals(4, l.get(1).draft(), "as deep as its shallowest column allows");
        for (var b : l) {
            var dig = RiverQuay.dig(river, SEA, b, SHORE_Z);
            for (int x = b.start(); x <= b.end(); x++) for (int z = face + 1; z <= face + RiverQuay.BERTH_W; z++) {
                int fx = x, fz = z, floor = Math.min(river.applyAsInt(x, z), dig.stream().filter(d -> d.x() == fx && d.z() == fz).mapToInt(RiverQuay.Cell::y).min().orElse(99));
                assertTrue(SEA - 1 - floor >= b.draft(), "too shallow at " + x + "," + z + " in " + b);
            }
            assertTrue(dig.stream().allMatch(d -> d.z() > face && river.applyAsInt(d.x(), d.z()) < SEA - 1), "never under the quay, never land");
        }
        assertTrue(RiverQuay.berths(0, 90, true, x -> x % 12 == 0 ? 0 : 6).isEmpty(), "no whole one of 16");
    }

    @Test void shipsLieInTheMiddleOfTheirBerthAndOldSavesLoad() {
        var b = new RiverQuay.Berth(12, 40, 6);
        assertEquals("12x40", b.save());
        assertEquals(12, RiverQuay.Berth.load("12x40").start()); assertEquals(40, RiverQuay.Berth.load("12x40").len());
        assertEquals(-3, RiverQuay.Berth.load("-3").start()); assertEquals(16, RiverQuay.Berth.load("-3").len(), "before 0.7.49");
        assertArrayEquals(new int[]{32, SHORE_Z + RiverQuay.DEPTH + 2}, RiverQuay.shipPoints(0, 60, SHORE_Z, List.of(b))[0]);
        assertEquals(1, RiverQuay.shipPoints(0, 12, SHORE_Z, List.of()).length, "a landing too short for a berth still takes a boat");
    }

    /** MM-572 (198,-66): a river 48 wide with a bank of four rows at one end of the quay has a landing on the rest; a river under 12 wide has none. */
    @Test void aBankAtOneEndDoesNotRefuseTheLanding() {
        List<Integer> wall = java.util.stream.IntStream.rangeClosed(0, 26).boxed().toList();
        java.util.function.IntBinaryOperator bank = (x, z) -> z >= SHORE_Z + 48 || x >= 24 && z < SHORE_Z + 4 ? SEA : SEA - 5, narrow = (x, z) -> z >= SHORE_Z + 11 ? SEA : SEA - 5;
        assertEquals(0, RiverQuay.channel(bank, SEA, 1, 25, SHORE_Z), "the case: the narrowest column says no river");
        assertArrayEquals(new int[]{1, 23}, RiverQuay.stretch(wall, 10, RiverQuay.MIN_LANDING, x -> RiverQuay.columnFits(bank, SEA, x, SHORE_Z)));
        assertEquals(1, RiverQuay.berths(1, 23, true).size(), "with a berth on it");
        assertNull(RiverQuay.stretch(wall, 10, RiverQuay.MIN_LANDING, x -> RiverQuay.columnFits(narrow, SEA, x, SHORE_Z)));
        assertArrayEquals(new int[]{1, 25}, RiverQuay.stretch(wall, 10, RiverQuay.MIN_LANDING, x -> RiverQuay.columnFits((a, z) -> z >= SHORE_Z + 12 ? SEA : SEA - 5, SEA, x, SHORE_Z)), "12 wide is enough");
        assertNull(RiverQuay.stretch(wall, 10, RiverQuay.MIN_LANDING, x -> x % 8 != 0), "seven in a row: no whole landing");
        assertArrayEquals(new int[]{1, 8}, RiverQuay.stretch(List.of(0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 40, 41, 42, 43, 44, 45, 46, 47, 48, 49, 50, 51, 52), 5, RiverQuay.MIN_LANDING, x -> true), "the run in front of the town before a longer one");
        assertEquals(40, PortTown.pierChannel((x, z) -> x < 6 && z < SHORE_Z + 5 || z >= SHORE_Z + 40 ? SEA : SEA - 5, SEA, 0, 21, SHORE_Z), "a pier is judged on its own water, not the far end of its dock head");
    }

    /** MM-572: from the deck above, over the ramp, onto every block of the landing, at every length it is built. */
    @Test void everyLandingHasAWayUp() {
        for (int len = 1; len <= 90; len++) {
            var c = RiverQuay.plan(0, len - 1, SHORE_Z, UPPER, SEA, RiverQuay.berths(0, len - 1, true), RiverQuay.Style.STONE, true);
            assertEquals(len < RiverQuay.MIN_LANDING, c.isEmpty(), "whole or not at all, " + len);
            Map<Long, Double> stand = new HashMap<>();
            for (int x = -1; x <= len; x++) stand.put(k(x, SHORE_Z - 1), UPPER + 1.0);
            for (var q : c) if (q.kind() == RiverQuay.BOLLARD) stand.remove(k(q.x(), q.z()));
            for (var q : c) if (q.kind() <= RiverQuay.DECK_PLANK || q.kind() == RiverQuay.SOLID) stand.put(k(q.x(), q.z()), q.y() + 1.0); else if (q.kind() == RiverQuay.SLAB) stand.put(k(q.x(), q.z()), q.y() + 0.5);
            Set<Long> seen = new HashSet<>(Set.of(k(len, SHORE_Z - 1)));
            ArrayDeque<Long> todo = new ArrayDeque<>(seen);
            while (!todo.isEmpty()) {
                long p = todo.poll();
                for (int[] d : new int[][]{{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) {
                    long n = k((int) (p >> 32) + d[0], (int) p + d[1]);
                    if (stand.containsKey(n) && Math.abs(stand.get(n) - stand.get(p)) <= 0.5 && seen.add(n)) todo.add(n);   // half blocks: no jump
                }
            }
            for (var q : c) if (q.kind() <= RiverQuay.DECK_PLANK) { assertTrue(seen.contains(k(q.x(), q.z())), len + ": cut off " + q); assertEquals(SEA + RiverQuay.LANDING, q.y()); }
            if (!c.isEmpty()) assertTrue(c.stream().filter(q -> q.kind() <= RiverQuay.DECK_PLANK && q.z() == SHORE_Z + 1).count() >= 4, "deck to step onto, " + len);
        }
    }

    @Test void styles() {
        var stone = plan(RiverQuay.Style.STONE);
        assertTrue(stone.stream().anyMatch(q -> q.kind() == RiverQuay.DECK_STONE));
        assertTrue(stone.stream().anyMatch(q -> q.kind() == RiverQuay.DECK_PLANK && Math.abs(q.x() - BERTHS.get(0).mid()) <= 4), "timber where the crane works");
        var timber = plan(RiverQuay.Style.TIMBER);
        assertTrue(timber.stream().noneMatch(q -> q.kind() == RiverQuay.DECK_STONE));
        assertTrue(timber.stream().filter(q -> q.kind() == RiverQuay.PIER).count() >= 20, "stone piers under the planks");
        // "why are you having stone fences on a wooden dock?": bollards match the deck under them
        for (var plan : List.of(stone, timber))
            for (var b : plan) if (b.kind() == RiverQuay.BOLLARD) {
                boolean wood = plan.stream().anyMatch(d -> d.x() == b.x() && d.z() == b.z() && d.kind() == RiverQuay.DECK_PLANK);
                assertEquals(wood ? RiverQuay.BOLLARD_TIMBER : RiverQuay.BOLLARD_STONE, b.dir(), "bollard on " + (wood ? "planks" : "stone") + " " + b);
            }
    }

    /** Walk on the planned surfaces (feet height; stairs and slabs half a block): upper quay row SHORE_Z - 1 -> every lower-quay cell and the top water stair. */
    @Test void walkableFromTheUpperQuayToTheBerthAndTheWaterStairs() {
        for (var s : RiverQuay.Style.values()) {
            var c = plan(s);
            Map<Long, double[]> stand = new HashMap<>();   // (x, z) -> feet lo, hi
            Set<Long> blocked = new HashSet<>();
            for (int x = X0 - 2; x <= X1 + 2; x++) { stand.put(k(x, SHORE_Z - 2), new double[]{UPPER + 1, UPPER + 1}); stand.put(k(x, SHORE_Z - 1), new double[]{UPPER + 1, UPPER + 1}); }
            for (var q : c) if (q.kind() == RiverQuay.STAIR) stand.remove(k(q.x(), q.z()));   // the wall is cut there
            for (var q : c) {
                long key = k(q.x(), q.z());
                switch (q.kind()) {
                    case RiverQuay.DECK_STONE, RiverQuay.DECK_PLANK -> stand.merge(key, new double[]{q.y() + 1, q.y() + 1}, (a, b) -> a);
                    case RiverQuay.SOLID -> stand.merge(key, new double[]{q.y() + 1, q.y() + 1}, (a, b) -> b[0] > a[0] ? b : a);
                    case RiverQuay.STAIR, RiverQuay.WATER_STAIR -> stand.merge(key, new double[]{q.y() + 0.5, q.y() + 1}, (a, b) -> b[0] > a[0] ? b : a);
                    case RiverQuay.SLAB, RiverQuay.SLIP -> stand.merge(key, new double[]{q.y() + 0.5, q.y() + 0.5}, (a, b) -> b[0] > a[0] ? b : a);
                    case RiverQuay.BOLLARD -> blocked.add(key);
                    default -> { }
                }
            }
            blocked.forEach(stand::remove);
            Set<Long> seen = new HashSet<>(); ArrayDeque<Long> q = new ArrayDeque<>();
            long start = k(X0 + 5, SHORE_Z - 2); seen.add(start); q.add(start);
            while (!q.isEmpty()) {
                long p = q.poll(); double[] a = stand.get(p); int x = (int) (p >> 32), z = (int) p;
                for (int[] d : new int[][]{{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) {
                    long n = k(x + d[0], z + d[1]); double[] b = stand.get(n);
                    if (b == null || b[0] - a[1] > 1 || a[0] - b[1] > 1 || !seen.add(n)) continue;
                    q.add(n);
                }
            }
            for (var cell : c)
                if ((cell.kind() == RiverQuay.DECK_STONE || cell.kind() == RiverQuay.DECK_PLANK) && !blocked.contains(k(cell.x(), cell.z())))
                    assertTrue(seen.contains(k(cell.x(), cell.z())), s + ": lower quay cell unreached " + cell);
            assertTrue(c.stream().filter(x -> x.kind() == RiverQuay.WATER_STAIR && x.y() == SEA - 1).allMatch(x -> seen.contains(k(x.x(), x.z()))), s + ": a top water stair unreached");
        }
    }

    /** MM-572 (port 198,-66): a river 48 wide, a few columns of it behind five rows of bank. The landing takes the longest clear stretch, not none. */
    @Test void aDeepBankInOnePlaceDoesNotTakeTheLanding() {
        java.util.function.IntFunction<java.util.function.IntBinaryOperator> river = bankFrom -> (x, z) -> z >= SHORE_Z + 48 || x >= bankFrom && x < bankFrom + 6 && z < SHORE_Z + 5 ? SEA + 1 : SEA - 5;
        assertArrayEquals(new int[]{0, 50}, landing(river.apply(100), 50), "wide all along: the whole run");
        assertEquals(0, RiverQuay.channel(river.apply(12), SEA, 0, 50, SHORE_Z));
        assertArrayEquals(new int[]{18, 50}, landing(river.apply(12), 50));
        assertArrayEquals(new int[]{0, 29}, landing(river.apply(30), 50));
        assertNull(landing(river.apply(6), 13), "no part long enough");
        assertNull(landing((x, z) -> z >= SHORE_Z + 11 ? SEA + 1 : SEA - 5, 50), "a stream stays without");
        assertNull(landing(river.apply(100), 6), "too short a run");
    }

    /** The landing on a quay whose straight run, a column off each end, is 0..last. */
    static int[] landing(java.util.function.IntBinaryOperator river, int last) {
        return RiverQuay.stretch(river, SEA, java.util.stream.IntStream.rangeClosed(-1, last + 1).boxed().toList(), last / 2, RiverQuay.MIN_LANDING, SHORE_Z, x -> false);
    }

    /** One narrow column between two sampled ones never split a landing that was built before. */
    @Test void aLandingThatPassedBeforeStaysWhole() {
        java.util.function.IntBinaryOperator river = (x, z) -> z >= SHORE_Z + 48 || x == 22 && z < SHORE_Z + 5 ? SEA + 1 : SEA - 5;
        assertArrayEquals(new int[]{0, 50}, landing(river, 50));
        assertArrayEquals(new int[]{21, 50}, RiverQuay.stretch(river, SEA, java.util.stream.IntStream.rangeClosed(-1, 51).boxed().toList(), 25, RiverQuay.MIN_LANDING, SHORE_Z, x -> x == 20), "a kept chunk does");
    }

    static long k(int x, int z) { return ((long) x << 32) ^ (z & 0xFFFFFFFFL); }

    /** MM-497 (his stop 3): with the design the lower berth has no along-wall flights, deck bollards, watermen's stairs or slipway; wall bollards stand opposite the fenders. */
    @Test void designLeavesTheBerthFaceOpen() {
        int x0 = 0, x1 = 40, shoreZ = 7, upper = 64, sea = 63;
        var cells = RiverQuay.plan(x0, x1, shoreZ, upper, sea, RiverQuay.berths(x0, x1, true), RiverQuay.Style.STONE, true);
        for (var c : cells) {
            assertFalse(c.kind() == RiverQuay.STAIR || c.kind() == RiverQuay.CUT || c.kind() == RiverQuay.WATER_STAIR || c.kind() == RiverQuay.SLIP, "not built with the design: " + c);
            if (c.kind() == RiverQuay.BOLLARD) { assertEquals(shoreZ - 1, c.z(), "on the upper wall"); assertEquals(upper + 1, c.y()); assertTrue(cells.stream().anyMatch(f -> f.kind() == RiverQuay.FENDER && f.x() == c.x()), "opposite a fender"); }
        }
        assertTrue(cells.stream().anyMatch(c -> c.kind() == RiverQuay.BOLLARD));
        assertTrue(cells.stream().anyMatch(c -> c.kind() == RiverQuay.DECK_STONE || c.kind() == RiverQuay.DECK_PLANK), "the lower deck stays");
        var off = RiverQuay.plan(x0, x1, shoreZ, upper, sea, RiverQuay.berths(x0, x1, false), RiverQuay.Style.STONE);
        assertTrue(off.stream().anyMatch(c -> c.kind() == RiverQuay.STAIR) && off.stream().anyMatch(c -> c.kind() == RiverQuay.WATER_STAIR), "flag off: unchanged");
    }
}
