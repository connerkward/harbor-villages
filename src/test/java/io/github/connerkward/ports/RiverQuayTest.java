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
    static final List<Integer> BERTHS = RiverQuay.berthStarts(X0, X1);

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
        for (int b : BERTHS) assertTrue(c.stream().anyMatch(q -> q.kind() == RiverQuay.WATER_STAIR && q.x() >= b && q.x() < b + RiverQuay.BERTH_LEN), "water stairs in berth " + b);
        assertTrue(c.stream().anyMatch(q -> q.kind() == RiverQuay.SLIP), "slipway");
        assertTrue(c.stream().filter(q -> q.kind() == RiverQuay.FENDER).count() >= 10, "fender piles along the face");
        assertTrue(c.stream().filter(q -> q.kind() == RiverQuay.BOLLARD).count() >= 10, "bollards along the edge");
        assertTrue(c.stream().anyMatch(q -> q.kind() == RiverQuay.CRANE_ARM && q.z() > SHORE_Z + 2), "crane arm out over the berth");
        assertEquals(2, c.stream().filter(q -> q.kind() == RiverQuay.CRANE_POST).count(), "a crane per berth");
        for (var q : c) if (q.kind() == RiverQuay.STAIR) assertTrue(c.stream().noneMatch(d -> d.x() == q.x() && d.z() == q.z() && (d.kind() == RiverQuay.DECK_STONE || d.kind() == RiverQuay.DECK_PLANK)), "no stair on the deck " + q);
    }

    /** MM-D582 (Q285 A): two berths, each long enough for Small Ships' galleon (12.75) and a small Sable hull (14), clear of slipway and ramp. */
    @Test void twoBerthsSizedForShips() {
        assertEquals(2, BERTHS.size());
        int a = BERTHS.get(0), b = BERTHS.get(1);
        assertTrue(a >= X0 + 4 && b + RiverQuay.BERTH_LEN - 1 <= X1 - 4 && a + RiverQuay.BERTH_LEN <= b, "inside the run, not overlapping: " + BERTHS);
        assertTrue(RiverQuay.BERTH_LEN >= 14 && RiverQuay.BERTH_W >= 5 && RiverQuay.BERTH_DRAFT >= 2);
        assertEquals(1, RiverQuay.berthStarts(0, 30).size(), "a short run holds one berth");
        assertTrue(RiverQuay.berthStarts(0, 20).isEmpty());
        assertEquals(2, RiverQuay.berths(X0, X1, SHORE_Z, BERTHS).length);
        // a river bed 2 deep near the face, 5 deep further out: usable, dug to BERTH_DRAFT inside the box, untouched in land
        int face = SHORE_Z + RiverQuay.DEPTH - 1;
        java.util.function.IntBinaryOperator bed = (x, z) -> z <= face ? SEA : z <= face + 3 ? SEA - 3 : SEA - 6;
        assertTrue(RiverQuay.berthOk(bed, SEA, a, SHORE_Z));
        var dig = RiverQuay.dig(bed, SEA, a, SHORE_Z);
        for (int x = a; x < a + RiverQuay.BERTH_LEN; x++)
            for (int z = face + 1; z <= face + 3; z++) { int fx = x, fz = z; assertTrue(dig.stream().anyMatch(d -> d.x() == fx && d.z() == fz && d.y() == SEA - 1 - RiverQuay.BERTH_DRAFT), "dug " + x + "," + z); }
        assertTrue(dig.stream().allMatch(d -> d.z() > face), "never under the quay");
        java.util.function.IntBinaryOperator land = (x, z) -> z == face + 4 ? SEA : SEA - 5;
        assertFalse(RiverQuay.berthOk(land, SEA, a, SHORE_Z), "land in the box: not usable");
    }

    @Test void styles() {
        var stone = plan(RiverQuay.Style.STONE);
        assertTrue(stone.stream().anyMatch(q -> q.kind() == RiverQuay.DECK_STONE));
        assertTrue(stone.stream().anyMatch(q -> q.kind() == RiverQuay.DECK_PLANK && Math.abs(q.x() - (BERTHS.get(0) + RiverQuay.BERTH_LEN / 2)) <= 4), "timber where the crane works");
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
        assertArrayEquals(new int[]{0, 50}, RiverQuay.stretch(river.apply(100), SEA, 0, 50, SHORE_Z), "wide all along: the whole run");
        assertEquals(0, RiverQuay.channel(river.apply(12), SEA, 0, 50, SHORE_Z));
        assertArrayEquals(new int[]{18, 50}, RiverQuay.stretch(river.apply(12), SEA, 0, 50, SHORE_Z));
        assertArrayEquals(new int[]{0, 29}, RiverQuay.stretch(river.apply(30), SEA, 0, 50, SHORE_Z));
        assertNull(RiverQuay.stretch(river.apply(8), SEA, 0, 20, SHORE_Z), "no part long enough");
        assertNull(RiverQuay.stretch((x, z) -> z >= SHORE_Z + 11 ? SEA + 1 : SEA - 5, SEA, 0, 50, SHORE_Z), "a stream stays without");
        assertNull(RiverQuay.stretch(river.apply(100), SEA, 0, 10, SHORE_Z), "too short a run");
    }

    static long k(int x, int z) { return ((long) x << 32) ^ (z & 0xFFFFFFFFL); }

    /** MM-497 (his stop 3): with the design the lower berth has no along-wall flights, deck bollards, watermen's stairs or slipway; wall bollards stand opposite the fenders. */
    @Test void designLeavesTheBerthFaceOpen() {
        int x0 = 0, x1 = 40, shoreZ = 7, upper = 64, sea = 63;
        var cells = RiverQuay.plan(x0, x1, shoreZ, upper, sea, RiverQuay.berthStarts(x0, x1), RiverQuay.Style.STONE, true);
        for (var c : cells) {
            assertFalse(c.kind() == RiverQuay.STAIR || c.kind() == RiverQuay.CUT || c.kind() == RiverQuay.WATER_STAIR || c.kind() == RiverQuay.SLIP, "not built with the design: " + c);
            if (c.kind() == RiverQuay.BOLLARD) { assertEquals(shoreZ - 1, c.z(), "on the upper wall"); assertEquals(upper + 1, c.y()); assertTrue(cells.stream().anyMatch(f -> f.kind() == RiverQuay.FENDER && f.x() == c.x()), "opposite a fender"); }
        }
        assertTrue(cells.stream().anyMatch(c -> c.kind() == RiverQuay.BOLLARD));
        assertTrue(cells.stream().anyMatch(c -> c.kind() == RiverQuay.DECK_STONE || c.kind() == RiverQuay.DECK_PLANK), "the lower deck stays");
        var off = RiverQuay.plan(x0, x1, shoreZ, upper, sea, RiverQuay.berthStarts(x0, x1), RiverQuay.Style.STONE);
        assertTrue(off.stream().anyMatch(c -> c.kind() == RiverQuay.STAIR) && off.stream().anyMatch(c -> c.kind() == RiverQuay.WATER_STAIR), "flag off: unchanged");
    }
}
