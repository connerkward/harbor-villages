// Conner Ward via Opus 5.5 2026
package io.github.connerkward.ports;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Walkability fix 2026-12-16 (Conner: "the houses are not walkable to the port, there's a two block drop-off between town center and quay"):
 * the planned walk surfaces of a port town (quay lane, market square, main street) join with steps of at most one block, so a walker
 * from every street cell reaches the lane in front of the dock head without leaving the town's paving.
 */
class PortTownWalkTest {
    static final int SEA = 63, SX = 21, MID = SX / 2;

    /** Town-local (x, z) -> path height: lane rows -1/-2 at sea level, square rows -13..-3, main street from row -14 inland. */
    static Map<Long, Integer> plan(int median, int ground) {
        Map<Long, Integer> s = new HashMap<>();
        for (int x = -10; x < SX + 10; x++) { s.put(k(x, -1), SEA); s.put(k(x, -2), SEA); }
        int sq = PortTown.squareY(median, SEA);
        for (int x = MID - 5; x <= MID + 5; x++) for (int z = -13; z <= -3; z++) s.put(k(x, z), sq);
        int[] main = PortTown.mainStreet(sq, i -> ground + i / 3, SEA, 38);   // a hillside rising inland
        for (int i = 0; i < main.length; i++) for (int dx = -1; dx <= 1; dx++) s.put(k(MID + dx, -14 - i), main[i]);
        return s;
    }

    /** Cells of {@code surf} not reached from {@code start} with steps of at most one block up or down (4-neighbour). */
    static Set<Long> unreachable(Map<Long, Integer> surf, long start) {
        Set<Long> seen = new HashSet<>(); ArrayDeque<Long> q = new ArrayDeque<>();
        seen.add(start); q.add(start);
        while (!q.isEmpty()) {
            long c = q.poll(); int x = (int) (c >> 32), z = (int) c, y = surf.get(c);
            for (int[] d : new int[][]{{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) {
                long n = k(x + d[0], z + d[1]);
                Integer ny = surf.get(n);
                if (ny == null || Math.abs(ny - y) > 1 || !seen.add(n)) continue;
                q.add(n);
            }
        }
        Set<Long> out = new HashSet<>(surf.keySet()); out.removeAll(seen);
        return out;
    }

    static long k(int x, int z) { return ((long) x << 32) ^ (z & 0xFFFFFFFFL); }

    @Test void squareAndMainStreetWalkDownToTheQuay() {
        for (int median = SEA - 1; median <= SEA + 8; median++) {
            int sq = PortTown.squareY(median, SEA);
            assertTrue(sq - SEA <= 1 && sq >= SEA, "square at most one block over the lane (median " + median + ")");
            for (int ground = SEA; ground <= SEA + 6; ground++) {
                var surf = plan(median, ground);
                assertEquals(Set.of(), unreachable(surf, k(MID, -2)), "median " + median + ", ground " + ground);
            }
        }
    }

    @Test void theOldSquareHeightIsCaught() {   // the check fails on the 0.7.3 rule (square median-graded up to sea + 3)
        Map<Long, Integer> surf = plan(SEA, SEA);
        for (int x = MID - 5; x <= MID + 5; x++) for (int z = -13; z <= -3; z++) surf.put(k(x, z), SEA + 2);
        assertFalse(unreachable(surf, k(MID, -2)).isEmpty());
    }

    @Test void mainStreetStepsOneBlockAtATime() {
        int[] p = PortTown.mainStreet(SEA + 1, i -> SEA + 6, SEA, 38);   // ground 5 over the square: the street climbs out of the cut
        assertTrue(p.length > 10);
        assertTrue(Math.abs(p[0] - (SEA + 1)) <= 1);
        for (int i = 1; i < p.length; i++) assertTrue(Math.abs(p[i] - p[i - 1]) <= 1);
        assertEquals(SEA + 6, p[p.length - 1]);
    }
}
