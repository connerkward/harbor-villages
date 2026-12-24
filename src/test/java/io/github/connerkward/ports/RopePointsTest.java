// Conner Ward via Opus 5.6 2026
package io.github.connerkward.ports;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Conner 2026-12-23: "yes the quay should ahve rope points". */
class RopePointsTest {
    @Test void aboutEveryNinthColumnAndOnlyFreeOnes() {
        for (int len = 12; len < 80; len++) {
            int l = len;
            var at = RopePoints.columns(0, len, x -> x % 6 != 0 && x % 5 != 2);
            assertTrue(at.get(0) <= 2 + RopePoints.SHIFT && at.get(at.size() - 1) >= l - RopePoints.EVERY - RopePoints.SHIFT, len + ": " + at);
            for (int i = 0; i < at.size(); i++) {
                assertTrue(at.get(i) % 6 != 0 && at.get(i) % 5 != 2 && at.get(i) >= 0 && at.get(i) <= len, "free column inside the run");
                if (i > 0) assertTrue(at.get(i) - at.get(i - 1) >= RopePoints.MIN_APART && at.get(i) - at.get(i - 1) <= 13, "spacing " + at);
            }
        }
        assertTrue(RopePoints.columns(0, 30, x -> false).isEmpty());
    }

    /** On a planned river quay: only plain wall, never a stair or beside one, a ladder, a bollard, a post or a column the river berth uses. */
    @Test void neverOnOrBesideAStair() {
        int sea = 63, shoreZ = 7;
        var lane = QuayDesignTest.lane(-34, 55, sea + 1);
        var base = QuayFront.plan(lane, shoreZ, List.of(), QuayDesignTest.RIVER_END, QuayDesignTest.RIVER_END, sea);
        var dp = QuayDesign.plan(base, lane, shoreZ, List.of(), QuayDesignTest.RIVER_END, sea, true, (x, z) -> false, List.of(), Set.of());
        List<QuayFront.Cell> quay = new ArrayList<>(base);
        quay.removeIf(q -> dp.replaced().contains(QuayDesign.key(q.x(), q.z())));
        quay.addAll(dp.cells());
        Set<Integer> taken = Set.of(3, 9, 15), stairs = new HashSet<>();
        PortTown.ropePoints(quay, List.of(), taken, shoreZ - 1, sea + 1, List.of());
        for (var q : quay) if (q.z() == shoreZ - 1 && QuayDesign.isStair(q.kind())) stairs.add(q.x());
        var ropes = quay.stream().filter(q -> q.kind() == QuayFront.ROPE).toList();
        assertTrue(ropes.size() >= 6, "along the whole quay: " + ropes.size());
        for (var q : ropes) {
            for (int d = -1; d <= 1; d++) assertFalse(stairs.contains(q.x() + d), "beside a stair: " + q);
            assertFalse(QuayFront.isExitColumn(q.x(), true) || taken.contains(q.x()));
            assertTrue(base.contains(new QuayFront.Cell(q.x(), q.z(), q.y(), QuayFront.WALL)), "was plain wall");
        }
    }

    /** MM-D771: a rope point in line with each end of every berth, the rest still spread and apart. */
    @Test void everyBerthEndHasItsRopePoint() {
        for (int len = 20; len < 100; len++) {
            java.util.function.IntPredicate free = x -> x % 6 != 0 && x % 5 != 2 && x % 4 != 2;
            var berths = RiverQuay.berths(0, len, true);
            var at = RopePoints.columns(0, len, berths.stream().map(b -> new int[]{b.start(), b.end()}).toList(), free);
            assertTrue(len < 21 || !berths.isEmpty());
            for (var b : berths) {
                var in = at.stream().filter(x -> x >= b.start() - RopePoints.END_SHIFT && x <= b.end() + RopePoints.END_SHIFT).toList();
                assertTrue(in.stream().anyMatch(x -> Math.abs(x - b.start()) <= 3) && in.stream().anyMatch(x -> Math.abs(x - b.end()) <= 3), b + ": " + at);
                assertTrue(in.get(in.size() - 1) - in.get(0) >= b.len() - 6, "one at each end, not two at one: " + b + " " + at);
            }
            for (int x : at) assertTrue(free.test(x) && x >= 0 && x <= len);
            assertEquals(at.size(), new HashSet<>(at).size());
        }
        assertTrue(RopePoints.columns(0, 60, List.of(new int[]{5, 44}), x -> false).isEmpty());
    }
}
