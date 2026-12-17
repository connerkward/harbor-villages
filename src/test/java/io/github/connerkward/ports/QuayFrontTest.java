// Conner Ward via Opus 5.5 2026
package io.github.connerkward.ports;

import static org.junit.jupiter.api.Assertions.*;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** River port fix 2026-12-16: the quay front runs under the whole lane, in line with the dock head's front, and a second pier needs real water. */
class QuayFrontTest {
    static final int SEA = 63, SHORE_Z = 7, SX = 21;

    static Map<Integer, Integer> lane(int x0, int x1) { Map<Integer, Integer> m = new HashMap<>(); for (int x = x0; x <= x1; x++) m.put(x, SEA); return m; }

    @Test void wallAlongTheWholeLaneOutsideTheDock() {
        Map<Integer, Integer> lane = lane(-34, SX + 34);
        List<int[]> docks = List.of(new int[]{0, SX - 1});
        var cells = QuayFront.plan(lane, SHORE_Z, docks, (x, z) -> SEA - 1 - z / 2);   // bank shelving into the river
        assertEquals(0, QuayFront.gaps(lane, docks, cells), "every lane column outside the dock has a wall");
        for (var c : cells) {
            assertFalse(c.x() >= 0 && c.x() < SX, "nothing on the dock head");
            if (!lane.containsKey(c.x())) continue;   // end tapers: endTaperCurvesBackIntoTheBank
            if (c.kind() == QuayFront.WALL || c.kind() == QuayFront.POST) assertEquals(SHORE_Z - 1, c.z(), "wall in line with the dock head's front");
            if (c.kind() == QuayFront.STEP) { assertEquals(SHORE_Z, c.z()); assertTrue(c.x() < -2 || c.x() > SX + 1, "no step beside the dock"); }
        }
        long pave = cells.stream().filter(c -> c.kind() == QuayFront.PAVE && lane.containsKey(c.x())).count();
        assertEquals((lane.size() - SX) * (SHORE_Z - 1), pave, "apron rows 0..shoreZ-2 paved");
        assertTrue(cells.stream().anyMatch(c -> c.kind() == QuayFront.POST));
        assertTrue(cells.stream().anyMatch(c -> c.kind() == QuayFront.STEP));
    }

    @Test void tooDeepBedEndsTheQuay() {
        Map<Integer, Integer> lane = lane(-10, SX + 10);
        var cells = QuayFront.plan(lane, SHORE_Z, List.of(new int[]{0, SX - 1}), (x, z) -> x < -5 ? SEA - 30 : SEA - 2);
        assertEquals(5, QuayFront.gaps(lane, List.of(new int[]{0, SX - 1}), cells), "x -10..-6 have no foundation");
    }

    @Test void secondPierNeedsWaterUnderEveryPilingAndALane() {
        List<int[]> pilings = List.of(new int[]{13, 10, 0}, new int[]{19, 24, 0});
        int[] berth = {2, 8, 11, 8};
        Map<Integer, Integer> lane = lane(-90, SX + 90);
        // river 6 deep from z 7 on: a pier fits, farthest first (gap 40 east)
        Integer ox = PortTown.secondPier((x, z) -> z >= SHORE_Z ? SEA - 7 : SEA, SEA, SX, pilings, berth, lane, true);
        assertEquals(SX + PortTown.PIER_GAP_MAX, ox);
        // no lane beyond x 30: the east side is out, the west side (gap 40) is taken
        Integer west = PortTown.secondPier((x, z) -> z >= SHORE_Z ? SEA - 7 : SEA, SEA, SX, pilings, berth, lane(-90, 30), true);
        assertEquals(-PortTown.PIER_GAP_MAX - SX, west);
        // a flat at the waterline (no open water over the berth): no second pier, nothing is dug out of land
        assertNull(PortTown.secondPier((x, z) -> z >= 20 ? SEA - 7 : z >= SHORE_Z ? SEA - 1 : SEA, SEA, SX, pilings, berth, lane, true));
        // land under a piling: no pier there
        assertNull(PortTown.secondPier((x, z) -> z >= 20 ? SEA : z >= SHORE_Z ? SEA - 7 : SEA, SEA, SX, pilings, berth, lane, true));
    }

    static long key(int x, int z) { return ((long) x << 32) ^ (z & 0xffffffffL); }

    @Test void landInFrontOfTheWallIsCutToWater() {
        Map<Integer, Integer> lane = lane(-20, SX + 5);
        List<int[]> docks = List.of(new int[]{0, SX - 1});
        // the bank juts out past the dock line west of x -10: land (top = sea) in rows 7..9 there
        var cells = QuayFront.plan(lane, SHORE_Z, docks, (x, z) -> x < -10 ? SEA : (z >= SHORE_Z ? SEA - 6 : SEA - 1), SEA);
        long cut = cells.stream().filter(c -> c.kind() == QuayFront.DREDGE).count();
        assertEquals(10 * QuayFront.DREDGE_ROWS, cut, "x -20..-11, rows 7..9 cut");
        assertTrue(cells.stream().filter(c -> c.kind() == QuayFront.DREDGE).allMatch(c -> c.x() < -10 && c.z() >= SHORE_Z && c.y() == SEA - 1));
        assertEquals(0, QuayFront.plan(lane, SHORE_Z, docks, (x, z) -> z >= SHORE_Z ? SEA - 6 : SEA - 1, SEA).stream().filter(c -> c.kind() == QuayFront.DREDGE).count(), "water already in front: nothing cut");
    }

    @Test void waterInsideTheTownIsReclaimed() {
        // two buildings with a 6-wide gap over a backwater (top sea - 4) between them; deep water far off is not town ground
        java.util.Set<Long> occ = new java.util.HashSet<>();
        for (int x = 0; x < 8; x++) for (int z = -12; z <= -3; z++) { occ.add(key(x, z)); occ.add(key(x + 14, z)); }
        var fill = QuayFront.reclaim(occ, (x, z) -> (x >= 8 && x <= 13) ? SEA - 4 : (x > 40 ? SEA - 30 : SEA), SEA);
        assertEquals(6 * 15, fill.size(), "the whole gap x 8..13, z -15..-1 (margin 3 round the buildings, never z >= 0)");
        assertTrue(fill.stream().allMatch(c -> c.kind() == QuayFront.FILL && c.y() == SEA - 1 && c.z() < 0));
        assertTrue(QuayFront.reclaim(occ, (x, z) -> SEA, SEA).isEmpty(), "dry town: nothing to reclaim");
    }

    @Test void secondPierBerthIsCheckedEveryColumnAndDug() {
        int[] berth = {2, 8, 11, 8};
        // one column of the berth is land: no pier (sampled every 2 it could pass)
        assertFalse(PortTown.pierBerth((x, z) -> (x == 7 && z == 13) ? SEA : SEA - 7, SEA, 0, berth, true));
        // too shallow to dig (outer rows need 4 water blocks, 0 + MAX_DIG short is the limit): 1 block short everywhere is fine
        assertTrue(PortTown.pierBerth((x, z) -> SEA - 4, SEA, 0, berth, true), "3 deep, dug to 4 at placement");
        assertTrue(PortTown.pierBerth((x, z) -> SEA - 5, SEA, 0, berth, false));
        // the dig: every berth column reaches its depth, slope ring back to the bed, never under a piling or landward of row shoreZ + 1
        List<int[]> piles = List.of(new int[]{13, 10, 0});
        var dig = PortTown.pierDig((x, z) -> SEA - 3, SEA, 0, SHORE_Z, piles, berth, true);
        for (int lx = 2; lx < 13; lx++) for (int lz = 8; lz < 16; lz++) {
            final int fx = lx, fz = lz;
            int need = lz < 12 ? 2 : 4;
            var cell = dig.stream().filter(c -> c.x() == fx && c.z() == fz).findFirst();
            if (need <= 2) assertTrue(cell.isEmpty(), "2 water blocks already there");
            else assertEquals(SEA - 1 - need, cell.orElseThrow().y());
        }
        assertTrue(dig.stream().noneMatch(c -> c.x() == 13 && c.z() == 10), "no dig under a piling");
        assertTrue(dig.stream().allMatch(c -> c.z() > SHORE_Z && c.kind() == QuayFront.DIG));
    }

    /** A beard box under a piece whose box starts below the waterline digs a pit the aquifer floods (river-port: 31 water columns in the town). */
    @Test void portTownHasNoBeardifier() throws Exception {
        try (var in = QuayFrontTest.class.getResourceAsStream("/data/tradewind_harbor_villages/worldgen/structure/port_town.json")) {
            var o = com.google.gson.JsonParser.parseString(new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8)).getAsJsonObject();
            assertEquals("none", o.get("terrain_adaptation").getAsString());
        }
    }

    /** Conner 2026-12-16: from above the quay must round off at its ends (a long, wide U), not end in a square corner. */
    @Test void endsRoundOffOnAQuarterCircle() {
        Map<Integer, Integer> lane = lane(-10, SX + 10);
        List<int[]> docks = List.of(new int[]{0, SX - 1});
        int r = SHORE_Z, zc = -1;   // wallZ + 1
        // dry bank right behind both ends: no run-on, the arc starts at the lane's last column
        var cells = QuayFront.plan(lane, SHORE_Z, docks, (x, z) -> z < 0 ? SEA : SEA - 4, SEA);
        for (int s : new int[]{-1, 1}) {
            int xc = s < 0 ? -10 : SX + 10;
            var arc = cells.stream().filter(c -> (c.x() - xc) * s > 0).toList();
            assertFalse(arc.isEmpty());
            var walls = arc.stream().filter(c -> c.kind() == QuayFront.WALL).toList();
            for (var c : walls) assertEquals(r, Math.hypot(c.x() - xc, c.z() - zc), 0.7, "wall on the arc: " + c);
            // the arc leaves the straight wall tangentially and lands on the bank row
            assertTrue(walls.stream().anyMatch(c -> c.x() == xc + s && c.z() == SHORE_Z - 1), "first arc column continues the wall line");
            assertTrue(walls.stream().anyMatch(c -> c.x() == xc + s * r && c.z() == zc), "last arc column meets the bank row");
            assertTrue(arc.stream().allMatch(c -> Math.abs(c.x() - xc) <= r && c.z() >= zc), "inside the quarter");
            // every column's water edge steps back (or holds) toward land: no square corner in plan
            int prev = Integer.MAX_VALUE;
            for (int dx = 1; dx <= r; dx++) {
                final int x = xc + s * dx;
                int edge = arc.stream().filter(c -> c.x() == x).mapToInt(QuayFront.Cell::z).max().orElseThrow();
                assertTrue(edge <= prev, "edge never steps out again");
                prev = edge;
            }
            // paved inside: no hole between the arc and the lane
            for (int dx = 1; dx < r; dx++) for (int z = zc; z < SHORE_Z; z++) {
                final int x = xc + s * dx, zz = z;
                if (Math.hypot(dx, z - zc) < r - 0.7) assertTrue(arc.stream().anyMatch(c -> c.x() == x && c.z() == zz), "paved " + x + "," + z);
            }
        }
        long lanePave = cells.stream().filter(c -> lane.containsKey(c.x()) && c.kind() == QuayFront.PAVE).count();
        assertEquals((lane.size() - SX) * (SHORE_Z - 1), lanePave, "the quay over the lane is unchanged");
        assertTrue(cells.stream().noneMatch(c -> c.x() >= 0 && c.x() < SX), "no arc at a dock head");
    }

    /** Where the bank behind the end is water, the quay runs on along the shore until the arc lands on dry ground. */
    @Test void endRunsOnUntilDryGround() {
        Map<Integer, Integer> lane = lane(-10, SX + 10);
        List<int[]> docks = List.of(new int[]{0, SX - 1});
        int east = SX + 10, dryFrom = east + 5 + SHORE_Z;   // the bank is dry from here on
        var cells = QuayFront.plan(lane, SHORE_Z, docks, (x, z) -> z < 0 && x >= dryFrom ? SEA : (z < 0 && x <= east ? SEA : SEA - 4), SEA);
        assertTrue(cells.stream().anyMatch(c -> c.x() == east + 5 && c.z() == SHORE_Z - 1 && c.kind() == QuayFront.WALL), "straight run-on to x end+5");
        assertTrue(cells.stream().anyMatch(c -> c.x() == dryFrom && c.z() == -1 && c.kind() == QuayFront.WALL), "the arc lands where the bank is dry");
        assertTrue(cells.stream().noneMatch(c -> c.x() > dryFrom), "nothing beyond the landing");
    }
    /** A gravel spit a few rows out with water between it and the wall is cut, so no moat of still water is shut against the quay. */
    @Test void spitThatWouldShutAMoatIsCut() {
        // rows 7..8 water, rows 9..11 a spit (land at sea level), open river beyond
        var cut = QuayFront.dredge(0, SHORE_Z, (x, z) -> z >= SHORE_Z + 2 && z <= SHORE_Z + 4 ? SEA : SEA - 4, SEA);
        assertEquals(java.util.Set.of(SHORE_Z + 2, SHORE_Z + 3, SHORE_Z + 4), cut.stream().map(QuayFront.Cell::z).collect(java.util.stream.Collectors.toSet()));
        // land straight in front, river beyond: only the first DREDGE_ROWS
        var front = QuayFront.dredge(0, SHORE_Z, (x, z) -> z < SHORE_Z + 5 ? SEA : SEA - 4, SEA);
        assertEquals(QuayFront.DREDGE_ROWS, front.size());
    }
    /** The south-end pocket at 1479,1156 (river-port2): water, a gravel spit, river. The spit is cut; a bank that runs on is left. */
    @Test void moatSpitIsCutBankIsKept() {
        assertArrayEquals(new int[]{4, 7}, QuayFront.moatCut(new int[]{0, 0, 0, 0, 1, 1, 1, 0}));
        // a strip of at most 3 rows of water against the shore is paved: the quay runs on into the bank (the 1479,1156 case)
        assertEquals(3, QuayFront.moatFill(new int[]{0, 0, 0, 0, 1, 1, 1, 1}));
        assertEquals(0, QuayFront.moatFill(new int[]{0, 0, 0, 0, 0, 1, 1, 0}), "4 rows of water: not filled");
        assertEquals(0, QuayFront.moatFill(new int[]{0, 0, 0, 0, 0, 0, 0, 0}), "open water: never filled");
        assertEquals(0, QuayFront.moatFill(new int[]{0, 0, 2, 0, 0, 0, 0, 0}), "a piling: never filled");
        assertNull(QuayFront.moatCut(new int[]{0, 0, 0, 1, 1, 1, 1, 1}), "land to the end: a bank, not a spit");
        assertNull(QuayFront.moatCut(new int[]{0, 1, 1, 0, 0, 0, 0, 0}), "land right against the wall: no moat");
        assertNull(QuayFront.moatCut(new int[]{0, 0, 0, 0, 0, 0, 0, 0}), "open water");
        assertNull(QuayFront.moatCut(new int[]{0, 0, 2, 0, 0, 0, 0, 0}), "something built (a pier piling) is never cut");
    }
}
