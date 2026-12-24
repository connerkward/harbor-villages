// Conner Ward via Opus 5.5 2026
package io.github.connerkward.ports;

import static org.junit.jupiter.api.Assertions.*;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntBinaryOperator;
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
            if (!lane.containsKey(c.x())) continue;   // end tapers: beachEndGradesDownAndTapersTheFace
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

    static List<QuayFront.Cell> east(IntBinaryOperator bed) {
        return QuayFront.plan(lane(-10, SX + 10), SHORE_Z, List.of(new int[]{0, SX - 1}), bed, SEA).stream().filter(c -> c.x() > SX + 10).toList();
    }

    static int topOf(List<QuayFront.Cell> cells, int x) { return cells.stream().filter(c -> c.x() == x && c.kind() != QuayFront.RUBBLE).mapToInt(QuayFront.Cell::y).max().orElse(Integer.MIN_VALUE); }
    static int edgeOf(List<QuayFront.Cell> cells, int x) { return cells.stream().filter(c -> c.x() == x && c.kind() != QuayFront.RUBBLE).mapToInt(QuayFront.Cell::z).max().orElse(Integer.MIN_VALUE); }

    /** MM-D635: whatever the shore, the end's top never jumps more than a block between columns and its water edge never steps out again. */
    static void assertGraded(List<QuayFront.Cell> end, int xc, int s, int yQuay) {
        int prevTop = yQuay, prevEdge = SHORE_Z - 1;
        for (int k = 1; ; k++) {
            int x = xc + s * k;
            if (edgeOf(end, x) == Integer.MIN_VALUE) break;
            assertTrue(Math.abs(topOf(end, x) - prevTop) <= 1, "top steps at most one block at x " + x);
            assertTrue(edgeOf(end, x) <= prevEdge, "water edge never steps out again at x " + x);
            prevTop = topOf(end, x); prevEdge = edgeOf(end, x);
        }
    }

    /** Beach: low sand ground behind the end, the shore line bending landward. The quay grades down to the bank and ends in weathered stone. */
    @Test void beachEndGradesDownAndTapersTheFace() {
        int xc = SX + 10;
        // dry beach at sea level behind the end; the waterline recedes landward past the quay (row of first water falls by 1 every 2 columns)
        IntBinaryOperator bed = (x, z) -> x <= xc ? (z < 0 ? SEA : SEA - 4) : (z <= SHORE_Z - 1 - (x - xc) / 2 ? SEA - 1 : SEA - 4);
        var end = east(bed);
        assertFalse(end.isEmpty());
        assertGraded(end, xc, 1, SEA);
        int last = end.stream().filter(c -> c.kind() != QuayFront.RUBBLE).mapToInt(QuayFront.Cell::x).max().getAsInt();
        assertTrue(last - xc >= 3, "a real taper, not a corner: " + (last - xc) + " columns");
        assertEquals(SEA - 1, topOf(end, last), "ends level with the bank");
        assertTrue(edgeOf(end, last) < SHORE_Z - 1, "the face has stepped back toward land");
        assertTrue(end.stream().anyMatch(c -> c.x() == last && c.kind() == QuayFront.AGED), "weathered at the foot");
        assertTrue(end.stream().noneMatch(c -> c.kind() == QuayFront.WALL && bed.applyAsInt(c.x(), c.z() + 1) >= SEA - 1), "no wall face against dry land");
    }

    /** Steep bank: ground well above the quay top behind the end. The quay climbs it a block per column and ends in it. */
    @Test void steepBankIsClimbedNotCutSquare() {
        int xc = SX + 10;
        IntBinaryOperator bed = (x, z) -> x <= xc ? (z < 0 ? SEA : SEA - 4) : (z < 0 ? SEA + 3 + (x - xc) : SEA + 2);
        var end = east(bed);
        assertGraded(end, xc, 1, SEA);
        assertTrue(topOf(end, xc + 1) > SEA - 1 || topOf(end, xc + 1) == SEA, "first column");
        int last = end.stream().filter(c -> c.kind() != QuayFront.RUBBLE).mapToInt(QuayFront.Cell::x).max().getAsInt();
        assertTrue(topOf(end, last) > SEA, "the top rose toward the bank");
        assertTrue(topOf(end, last) <= SEA + QuayFront.TAPER_MAX, "bounded");
    }

    /** Marsh: the ground behind the end is at water level. The quay drops to it quickly and stops short of the water, never a wall into a bog. */
    @Test void marshEndDropsToTheWaterline() {
        int xc = SX + 10;
        IntBinaryOperator bed = (x, z) -> x <= xc ? (z < 0 ? SEA : SEA - 4) : (z < 0 ? SEA - 1 : SEA - 4);
        var end = east(bed);
        assertGraded(end, xc, 1, SEA);
        int last = end.stream().filter(c -> c.kind() != QuayFront.RUBBLE).mapToInt(QuayFront.Cell::x).max().getAsInt();
        assertEquals(SEA - 1, topOf(end, last));
    }

    /** A deep channel just beyond the wall (a steep river bank) does not stop the taper: only the bed under the quay itself is foundation. */
    @Test void deepChannelBeyondTheFaceDoesNotStopTheTaper() {
        int xc = SX + 10;
        IntBinaryOperator bed = (x, z) -> x <= xc ? (z < 0 ? SEA : SEA - 4) : (z <= SHORE_Z - 3 ? SEA : SEA - 40);
        var end = east(bed);
        assertFalse(end.isEmpty(), "the end still tapers");
        assertGraded(end, xc, 1, SEA);
    }

    /** The result differs with the terrain at the end. */
    @Test void endShapeFollowsTheTerrain() {
        int xc = SX + 10;
        var beach = east((x, z) -> x <= xc ? (z < 0 ? SEA : SEA - 4) : (z <= SHORE_Z - 1 - (x - xc) / 2 ? SEA - 1 : SEA - 4));
        var bank = east((x, z) -> x <= xc ? (z < 0 ? SEA : SEA - 4) : (z < 0 ? SEA + 3 + (x - xc) : SEA + 2));
        assertNotEquals(beach, bank);
        assertTrue(topOf(bank, xc + 2) > topOf(beach, xc + 2));
    }

    /** Where the bank behind the end is water, the quay runs on along the shore until the taper reaches dry ground. */
    @Test void endRunsOnUntilDryGround() {
        Map<Integer, Integer> lane = lane(-10, SX + 10);
        List<int[]> docks = List.of(new int[]{0, SX - 1});
        int east = SX + 10, dryFrom = east + 5 + SHORE_Z;   // the bank is dry from here on
        var cells = QuayFront.plan(lane, SHORE_Z, docks, (x, z) -> z < 0 && x >= dryFrom ? SEA : (z < 0 && x <= east ? SEA : SEA - 4), SEA);
        assertTrue(cells.stream().anyMatch(c -> c.x() == east + 5 && c.z() == SHORE_Z - 1 && c.kind() == QuayFront.WALL), "straight run-on to x end+5");
        assertTrue(cells.stream().anyMatch(c -> c.x() > east + 11 && c.x() < east + 11 + QuayFront.TAPER_MAX + 3), "the taper starts where the bank is dry");
        assertTrue(cells.stream().noneMatch(c -> c.x() > east + 11 + QuayFront.TAPER_MAX + 2), "nothing beyond the taper");
        assertTrue(cells.stream().noneMatch(c -> c.x() >= 0 && c.x() < SX), "no taper at a dock head");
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

    /** When the shore drops into water past the end, the quay still extends for at least the 0.7.18 arc length (wallZ+1=7) and grades down to the waterline. */
    @Test void waterEndIsNotShortenedAndGradesToWaterline() {
        int xc = SX + 10;
        IntBinaryOperator bed = (x, z) -> x <= xc ? (z < 0 ? SEA : SEA - 4) : SEA - 4;
        var end = east(bed);
        assertFalse(end.isEmpty(), "water end must still taper, never chop off square");
        assertGraded(end, xc, 1, SEA);
        int last = end.stream().filter(c -> c.kind() != QuayFront.RUBBLE).mapToInt(QuayFront.Cell::x).max().getAsInt();
        assertTrue(last - xc >= SHORE_Z, "never shorter than 0.7.18 arc (7 cols): got " + (last - xc));
        assertEquals(SEA - 1, topOf(end, last), "tapers flush with water");
        assertTrue(end.stream().anyMatch(c -> c.x() == last && c.kind() == QuayFront.AGED), "weathered foot");
    }

    /** A shallow water indentation at k=1 does not snap the wall width from 6 to -1 in a single column; width steps back smoothly by 1 per column. */
    @Test void widthNeverJumpsMoreThanOneRowPerColumn() {
        int xc = SX + 10;
        IntBinaryOperator bed = (x, z) -> (x > xc && z >= 0) ? SEA - 4 : SEA;
        var end = east(bed);
        int prevEdge = SHORE_Z - 1;
        for (int k = 1; ; k++) {
            int edge = edgeOf(end, xc + k);
            if (edge == Integer.MIN_VALUE) break;
            assertTrue(prevEdge - edge <= 1 && edge <= prevEdge, "edge steps smoothly at k=" + k + ": " + prevEdge + " -> " + edge);
            prevEdge = edge;
        }
        assertTrue(prevEdge < SHORE_Z - 1);
    }

    /** On a sloped riverbank (high inland, low toward water), each cell grades in both x and z so neither side gets a 2+ block lip or sunken pit. */
    @Test void slopedBankGradesInBothXAndZ() {
        int xc = SX + 10;
        Map<Integer, Integer> lane = new HashMap<>();
        for (int x = -10; x <= xc; x++) lane.put(x, SEA + 5);
        IntBinaryOperator bed = (x, z) -> SEA + 5 - Math.max(0, z + 1);
        var cells = QuayFront.plan(lane, SHORE_Z, List.of(new int[]{0, SX - 1}), bed, SEA);
        var end = cells.stream().filter(c -> c.x() > xc && c.kind() != QuayFront.RUBBLE).toList();
        int last = end.stream().mapToInt(QuayFront.Cell::x).max().getAsInt();
        assertTrue(last - xc >= SHORE_Z);
        // Check landward row z=-1 matches high bank (SEA+5) instead of dipping into a pit
        int zMinus1Last = end.stream().filter(c -> c.x() == xc + 3 && c.z() == -1).mapToInt(QuayFront.Cell::y).findFirst().getAsInt();
        assertEquals(SEA + 5, zMinus1Last, "landward row stays flush with high bank");
        // Check adjacent cells in x and z never differ by more than 1
        Map<Long, Integer> grid = new HashMap<>();
        for (var c : end) grid.put(key(c.x(), c.z()), c.y());
        for (var c : end) {
            Integer nx = grid.get(key(c.x() + 1, c.z()));
            Integer nz = grid.get(key(c.x(), c.z() + 1));
            if (nx != null) assertTrue(Math.abs(nx - c.y()) <= 1);
            if (nz != null) assertTrue(Math.abs(nz - c.y()) <= 1);
        }
    }

    /** Every end reaches at least SHORE_Z (7) columns past xc, matching 0.7.18 baseline length across beach, marsh, steep bank, and open water. */
    @Test void endNeverShortensBelowArcBaseline() {
        int xc = SX + 10;
        List<IntBinaryOperator> cases = List.of(
                (x, z) -> x <= xc ? (z < 0 ? SEA : SEA - 4) : (z <= SHORE_Z - 1 - (x - xc) / 2 ? SEA - 1 : SEA - 4),
                (x, z) -> x <= xc ? (z < 0 ? SEA : SEA - 4) : (z < 0 ? SEA + 3 + (x - xc) : SEA + 2),
                (x, z) -> x <= xc ? (z < 0 ? SEA : SEA - 4) : (z < 0 ? SEA - 1 : SEA - 4),
                (x, z) -> x <= xc ? (z < 0 ? SEA : SEA - 4) : SEA - 4
        );
        for (var bed : cases) {
            var end = east(bed);
            int last = end.stream().filter(c -> c.kind() != QuayFront.RUBBLE).mapToInt(QuayFront.Cell::x).max().getAsInt();
            assertTrue(last - xc >= SHORE_Z, "length >= " + SHORE_Z + " but was " + (last - xc));
        }
    }

    static final int XC = SX + 10, XW = -30;   // east / west last lane column

    /** Bank behind an end at offset o (columns past the last lane column) for variant v; d = first dry offset. */
    static int bank(int v, int d, int o) {
        if (o < d) return SEA - 4;
        return switch (v) { case 0 -> SEA; case 1 -> SEA - 1; case 2 -> SEA + (o - d + 1); case 3 -> Math.max(SEA - 1, SEA - (o - d));
            case 4 -> o >= d + 2 ? SEA - 40 : SEA; default -> SEA; };
    }
    static final String[] VARIANTS = {"dry", "flat sea-level", "rising", "falling", "deep channel behind"};

    static int[] compareToOld(String name, Map<Integer, Integer> lane, List<int[]> docks, IntBinaryOperator bed, int sea) { return compareToOld(name, lane, docks, bed, bed, sea); }

    /** Same inputs through the 0.7.22 algorithm and the new one, FINAL result per x,z (a later cell overwrites an earlier one, as PortTown places them): every old cell exists at the same x,z, at y >= old y and with the SAME kind (RUBBLE: any); ends never shorter. Returns {oldLen, newLen} (east, west). */
    static int[] compareToOld(String name, Map<Integer, Integer> lane, List<int[]> docks, IntBinaryOperator bed, IntBinaryOperator taperBed, int sea) {
        List<QuayFront.Cell> q = (sea == Integer.MIN_VALUE ? QuayFront.plan(lane, SHORE_Z, docks, bed) : QuayFront.plan(lane, SHORE_Z, docks, bed, sea)).stream().filter(c -> lane.containsKey(c.x())).toList();
        var oldEnd = OldQuay.ends(q, lane, SHORE_Z - 1, docks, bed, sea);
        var newEnd = QuayFront.ends(q, lane, SHORE_Z - 1, docks, bed, taperBed, sea);
        Map<Long, QuayFront.Cell> oldFinal = new HashMap<>(), newFinal = new HashMap<>();
        for (var c : oldEnd) oldFinal.put(key(c.x(), c.z()), c);
        for (var c : newEnd) newFinal.put(key(c.x(), c.z()), c);
        for (var c : oldFinal.values()) {
            var n = newFinal.get(key(c.x(), c.z()));
            assertNotNull(n, name + ": old cell missing " + c);
            assertTrue(n.y() >= c.y(), name + ": old cell lowered " + c + " -> " + n);
            assertTrue(c.kind() == QuayFront.RUBBLE || n.kind() == c.kind(), name + ": old cell changed kind " + c + " -> " + n);
        }
        int[] lens = new int[4];
        if (!lane.containsKey(XC) || !lane.containsKey(XW)) return lens;   // gap layouts: per-cell comparison only
        lens[0] = oldEnd.stream().filter(c -> c.kind() != QuayFront.RUBBLE && c.x() > 0).mapToInt(c -> c.x() - XC).max().orElse(0);
        lens[1] = newEnd.stream().filter(c -> c.kind() != QuayFront.RUBBLE && c.x() > 0).mapToInt(c -> c.x() - XC).max().orElse(0);
        lens[2] = oldEnd.stream().filter(c -> c.kind() != QuayFront.RUBBLE && c.x() < 0).mapToInt(c -> XW - c.x()).max().orElse(0);
        lens[3] = newEnd.stream().filter(c -> c.kind() != QuayFront.RUBBLE && c.x() < 0).mapToInt(c -> XW - c.x()).max().orElse(0);
        assertTrue(lens[1] >= lens[0], name + ": east end shorter, old " + lens[0] + " new " + lens[1]);
        assertTrue(lens[3] >= lens[2], name + ": west end shorter, old " + lens[2] + " new " + lens[3]);
        return lens;
    }

    /** MM-406 / Conner's rule, kind-aware: d = 1..14 (14 = HEAD finds no dry column in range), both ends, five bank variants, with and without sea level. */
    @Test void endsNeverShorterLowerOrUnfoundedVersusOldAlgorithm() {
        Map<Integer, Integer> lane = lane(XW, XC);
        List<int[]> docks = List.of(new int[]{0, SX - 1});
        StringBuilder table = new StringBuilder();
        for (int v = 0; v < VARIANTS.length; v++) for (int d = 1; d <= 14; d++) {
            final int vv = v, dd = d;
            IntBinaryOperator bed = (x, z) -> {
                if (x >= XW && x <= XC) return z < 0 ? SEA : SEA - 4;
                int o = x > XC ? x - XC : XW - x;
                return vv == 4 && z < 0 ? Math.max(SEA, bank(0, dd, o)) : bank(vv, dd, o);
            };
            int[] l = compareToOld(VARIANTS[v] + " d=" + d, lane, docks, bed, SEA);
            if (v <= 1) table.append(VARIANTS[v]).append(" d=").append(d).append(" east old=").append(l[0]).append(" new=").append(l[1]).append(" west old=").append(l[2]).append(" new=").append(l[3]).append('\n');
        }
        System.out.print(table);
    }

    /** No sea level (no dry-ground search), a wall / dock collision (lane meets the dock head), and a too-deep bed behind the end (the !ok exit and the MAX_FILL pull-in). */
    @Test void endsNeverShorterLowerOrUnfoundedInSpecialCases() {
        List<int[]> docks = List.of(new int[]{0, SX - 1});
        IntBinaryOperator shelf = (x, z) -> x >= XW && x <= XC ? (z < 0 ? SEA : SEA - 4) : SEA - 4;
        compareToOld("no sea", lane(XW, XC), docks, shelf, Integer.MIN_VALUE);
        compareToOld("dock collision (west end meets the dock)", lane(-10, XC), docks, shelf, SEA);
        compareToOld("lane to the dock head both sides", lane(SX + 1, XC), docks, shelf, SEA);
        // deep channel: the bed under the first columns past the end drops below MAX_FILL (the old run-on stops: !ok), and a bed that deepens one column later
        for (int dd = 1; dd <= 5; dd++) {
            final int d0 = dd;
            IntBinaryOperator deep = (x, z) -> {
                if (x >= XW && x <= XC) return z < 0 ? SEA : SEA - 4;
                int o = x > XC ? x - XC : XW - x;
                return o < d0 + 8 ? SEA - 4 - QuayFront.MAX_FILL - 3 : SEA;
            };
            compareToOld("deep channel run-on !ok d=" + d0, lane(XW, XC), docks, deep, SEA);
            IntBinaryOperator pull = (x, z) -> {
                if (x >= XW && x <= XC) return z < 0 ? SEA : SEA - 4;
                int o = x > XC ? x - XC : XW - x;
                return o < d0 ? SEA - 4 : z >= 2 ? SEA - QuayFront.MAX_FILL - 4 : SEA;   // dry lane rows, a deep hole under the outer rows: the face pulls in
            };
            compareToOld("MAX_FILL pull-in d=" + d0, lane(XW, XC), docks, pull, SEA);
        }
    }

    /** Beyond the old (0.7.22) footprint the new end only descends toward the bank (never above its previous column unless the bank itself rises) and carries no lip above the bank except against an old-footprint cell. */
    @Test void newOnlyCellsBeyondOldFootprintDescendToTheBank() {
        Map<Integer, Integer> lane = lane(XW, XC);
        List<int[]> docks = List.of(new int[]{0, SX - 1});
        int checked = 0;
        for (int v = 0; v < 4; v++) for (int d = 1; d <= 14; d++) {
            final int vv = v, dd = d;
            IntBinaryOperator bed = (x, z) -> (x >= XW && x <= XC) ? (z < 0 ? SEA : SEA - 4) : bank(vv, dd, x > XC ? x - XC : XW - x);
            List<QuayFront.Cell> q = QuayFront.plan(lane, SHORE_Z, docks, bed, SEA).stream().filter(c -> lane.containsKey(c.x())).toList();
            var oldEnd = OldQuay.ends(q, lane, SHORE_Z - 1, docks, bed, SEA);
            var newEnd = QuayFront.ends(q, lane, SHORE_Z - 1, docks, bed, bed, SEA);
            Map<Long, Integer> oldAt = new HashMap<>(), newAt = new HashMap<>();
            for (var c : oldEnd) oldAt.put(key(c.x(), c.z()), c.y());
            for (var c : newEnd) if (c.kind() != QuayFront.RUBBLE && c.kind() != QuayFront.DREDGE) newAt.put(key(c.x(), c.z()), c.y());
            for (var c : newEnd) {
                if (c.kind() == QuayFront.RUBBLE || c.kind() == QuayFront.DREDGE || oldAt.containsKey(key(c.x(), c.z()))) continue;
                int dir = c.x() > 0 ? 1 : -1, target = Math.max(SEA - 1, bed.applyAsInt(c.x(), c.z()));
                boolean nearOld = false;
                for (int[] n : new int[][]{{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) nearOld |= oldAt.containsKey(key(c.x() + n[0], c.z() + n[1]));
                Integer prev = newAt.get(key(c.x() - dir, c.z()));
                String w = VARIANTS[v] + " d=" + d + " " + c;
                assertTrue(c.y() <= Math.max(prev == null ? Integer.MIN_VALUE : prev, target) || nearOld, w + ": rises above its previous column (" + prev + ") and the bank (" + target + ")");
                assertTrue(c.y() - target <= 1 || nearOld, w + ": lip above the bank " + target);
                checked++;
            }
        }
        System.out.println("new-only cells beyond the old footprint checked: " + checked);
    }

    /** gradeEnds only grades the END columns: full-width columns (middle, run-on) are never selected, the taper is, in both axes (sign: d grows toward the water). */
    @Test void gradeEndColumnsAreOnlyTheTaperNotTheMiddle() {
        int xc = SX + 10;
        Map<Integer, Integer> lane = lane(-30, xc);
        IntBinaryOperator bed = (x, z) -> x <= xc ? (z < 0 ? SEA : SEA - 4) : SEA;
        var cells = QuayFront.plan(lane, SHORE_Z, List.of(new int[]{0, SX - 1}), bed, SEA).stream().filter(c -> c.kind() <= QuayFront.AGED && c.kind() != QuayFront.STEP && c.kind() != QuayFront.DREDGE).toList();
        int last = cells.stream().mapToInt(QuayFront.Cell::x).max().getAsInt();
        assertTrue(last > xc, "there is a taper");
        for (int rot = 0; rot < 2; rot++) {
            int[] q = new int[cells.size() * 4];
            int i = 0;
            for (var c : cells) { q[i++] = rot == 0 ? c.x() : -c.z(); q[i++] = c.y(); q[i++] = rot == 0 ? c.z() : c.x(); q[i++] = c.kind(); }
            var ends = PortTown.TownPiece.endColumns(q, rot == 0 ? 0 : 1, rot == 0 ? -1 : 0);
            assertFalse(ends.isEmpty());
            for (int x = -29; x <= -1; x++) assertFalse(ends.contains(x), "west end/middle col " + x + (x < -11 ? "" : "") + " rot " + rot + (ends.contains(x) ? " in set" : ""));
            for (int x = SX; x <= xc; x++) assertFalse(ends.contains(x), "full-width col " + x + " rot " + rot);
            assertTrue(ends.contains(last), "last taper column is an end column, rot " + rot);
            int first = cells.stream().mapToInt(QuayFront.Cell::x).min().getAsInt();
            assertTrue(first < XW, "there is a west taper");
            assertTrue(ends.contains(first), "west end column, rot " + rot);
            assertTrue(ends.contains(xc + 3) && ends.contains(XW - 3), "mid-taper columns, rot " + rot);
        }
    }

    /** A RUBBLE cell (no foundation) never displaces a HEAD paved / aged cell at the same x,z, even when higher; the top is still never lowered. */
    @Test void rubbleNeverDisplacesAFoundedOldCell() {
        for (int kind : new int[]{QuayFront.PAVE, QuayFront.AGED, QuayFront.WALL}) {
            var m = QuayFront.floorMerge(List.of(new QuayFront.Cell(5, 0, SEA + 6, QuayFront.RUBBLE)), List.of(new QuayFront.Cell(5, 0, SEA + 1, kind)));
            assertEquals(1, m.size());
            assertEquals(kind, m.get(0).kind(), "old founded cell keeps a founded kind");
            assertEquals(SEA + 1, m.get(0).y(), "and its y is untouched: a smooth RUBBLE never changes a HEAD cell");
            var m2 = QuayFront.floorMerge(List.of(new QuayFront.Cell(5, 0, SEA + 1, kind)), List.of(new QuayFront.Cell(5, 0, SEA + 6, QuayFront.RUBBLE)));
            assertEquals(kind, m2.get(0).kind());
        }
    }

    /** The planner passes a margin bed to the floor and an exact bed to the taper; HEAD parity must hold when they differ (rising +1, falling -1, plus a bank both ways). */
    @Test void parityHoldsWhenTaperBedDiffersFromBed() {
        List<int[]> docks = List.of(new int[]{0, SX - 1});
        for (int v = 0; v < 4; v++) for (int d = 1; d <= 14; d++) for (int dl : new int[]{-1, 1}) {
            final int vv = v, dd = d;
            IntBinaryOperator bed = (x, z) -> (x >= XW && x <= XC) ? (z < 0 ? SEA : SEA - 4) : bank(vv, dd, x > XC ? x - XC : XW - x);
            IntBinaryOperator exact = (x, z) -> { int b = bed.applyAsInt(x, z); return (x >= XW && x <= XC) ? b : b + (vv == 2 ? dl : vv == 3 ? -dl : 0); };
            compareToOld(VARIANTS[v] + " d=" + d + " taperBed" + (dl > 0 ? "+" : "-"), lane(XW, XC), docks, bed, exact, SEA);
        }
    }

    /** Two quay segments facing each other across a gap of 2..14 columns: the FINAL map per x,z (last placed wins) is never lower or different in kind than HEAD's. */
    @Test void twoEndsInAGapNeverOverwriteEachOtherLowerThanOld() {
        for (int gap = 2; gap <= 14; gap++) for (int mode = 0; mode < 5; mode++) {
            Map<Integer, Integer> lane = new HashMap<>();
            for (int x = -40; x <= -20; x++) lane.put(x, SEA);
            int bx0 = -20 + gap + 1;
            for (int x = bx0; x <= bx0 + 20; x++) lane.put(x, SEA + (mode == 2 ? 2 : 0));
            final int gx0 = -20, gx1 = bx0, m = mode;
            IntBinaryOperator bed = (x, z) -> {
                if (x > gx0 && x < gx1) return m == 3 ? SEA : m == 4 ? SEA - 1 : m == 0 ? SEA - 4 : m == 1 ? (z < 0 ? SEA : SEA - 4) : (z < 0 ? SEA + 1 + (x - gx0) / 2 : SEA - 4);
                return z < 0 ? SEA : SEA - 4;
            };
            compareToOld("gap " + gap + " mode " + mode, lane, List.of(), bed, SEA);
            compareToOld("gap " + gap + " mode " + mode + " no sea", lane, List.of(), bed, Integer.MIN_VALUE);
        }
    }

    /** floorMerge keeps the kind of every floor (HEAD) cell: a WALL stays WALL under a PAVE / AGED smooth cell at an equal or higher top. */
    @Test void floorMergeKeepsTheOldKind() {
        for (int kind : new int[]{QuayFront.PAVE, QuayFront.AGED})
            for (int dy : new int[]{0, 3}) {
                var m = QuayFront.floorMerge(List.of(new QuayFront.Cell(5, 0, SEA + dy, kind)), List.of(new QuayFront.Cell(5, 0, SEA, QuayFront.WALL)));
                assertEquals(1, m.size());
                assertEquals(QuayFront.WALL, m.get(0).kind());
                assertEquals(SEA + dy, m.get(0).y());
            }
    }

    /** Smooth-only cells ramp from the old footprint: at most 1 per column, no step of 2+ anywhere in the end set (adjacent pairs involving a new cell), none above its bound. */
    @Test void newEndHasNoDropsAndRampsFromTheOldFootprint() {
        Map<Integer, Integer> lane = lane(XW, XC);
        List<int[]> docks = List.of(new int[]{0, SX - 1});
        int[] rampChecked = {0};
        for (int v = 0; v < VARIANTS.length; v++) for (int d = 1; d <= 14; d++) {
            final int vv = v, dd = d;
            IntBinaryOperator bed = (x, z) -> (x >= XW && x <= XC) ? (z < 0 ? SEA : SEA - 4) : bank(vv, dd, x > XC ? x - XC : XW - x);
            List<QuayFront.Cell> q = QuayFront.plan(lane, SHORE_Z, docks, bed, SEA).stream().filter(c -> lane.containsKey(c.x())).toList();
            var oldEnd = OldQuay.ends(q, lane, SHORE_Z - 1, docks, bed, SEA);
            var newEnd = QuayFront.ends(q, lane, SHORE_Z - 1, docks, bed, bed, SEA);
            Map<Long, QuayFront.Cell> oldAt = new HashMap<>(), at = new HashMap<>();
            for (var c : oldEnd) if (c.kind() != QuayFront.RUBBLE && c.kind() != QuayFront.DREDGE) oldAt.put(key(c.x(), c.z()), c);
            for (var c : newEnd) if (c.kind() != QuayFront.RUBBLE && c.kind() != QuayFront.DREDGE) at.put(key(c.x(), c.z()), c);
            for (var c : at.values()) {
                boolean fresh = !oldAt.containsKey(key(c.x(), c.z()));
                int target = Math.max(SEA - 1, bed.applyAsInt(c.x(), c.z())), ramp = Integer.MIN_VALUE;
                if (fresh) {
                    for (var o : oldAt.values()) ramp = Math.max(ramp, at.get(key(o.x(), o.z())).y() - Math.max(Math.abs(o.x() - c.x()), Math.abs(o.z() - c.z())));
                    assertTrue(c.y() >= ramp, VARIANTS[v] + " d=" + d + ": below its ramp " + ramp + ": " + c);
                    assertTrue(c.y() <= Math.max(ramp, target + 1), VARIANTS[v] + " d=" + d + ": above its ramp " + ramp + " and bank " + target + ": " + c);
                    rampChecked[0]++;
                }
                for (int[] n : new int[][]{{1, 0}, {0, 1}}) {
                    var o = at.get(key(c.x() + n[0], c.z() + n[1]));
                    if (o == null) continue;
                    boolean oFresh = !oldAt.containsKey(key(o.x(), o.z()));
                    if (!fresh && !oFresh) continue;
                    assertTrue(Math.abs(o.y() - c.y()) <= 1, VARIANTS[v] + " d=" + d + ": step of 2+ between " + c + " and " + o);
                }
            }
        }
        assertTrue(rampChecked[0] > 20, "the ramp bound was exercised: " + rampChecked[0]);
    }

    /** A DREDGE cut level never moves, and a smooth RUBBLE never touches any HEAD cell (PAVE, AGED, WALL, DREDGE, STEP, POST); a founded smooth cell over a HEAD RUBBLE keeps y >= HEAD y. */
    @Test void floorMergeKeepsDredgeAndIgnoresSmoothRubble() {
        for (int kind : new int[]{QuayFront.PAVE, QuayFront.AGED, QuayFront.WALL, QuayFront.DREDGE, QuayFront.STEP, QuayFront.POST}) {
            var m = QuayFront.floorMerge(List.of(new QuayFront.Cell(5, 7, SEA + 6, QuayFront.RUBBLE)), List.of(new QuayFront.Cell(5, 7, SEA - 1, kind)));
            assertEquals(List.of(new QuayFront.Cell(5, 7, SEA - 1, kind)), m, "smooth RUBBLE discarded over kind " + kind);
        }
        for (int smoothKind : new int[]{QuayFront.PAVE, QuayFront.AGED, QuayFront.WALL, QuayFront.RUBBLE}) {
            var m = QuayFront.floorMerge(List.of(new QuayFront.Cell(5, 7, SEA + 3, smoothKind)), List.of(new QuayFront.Cell(5, 7, SEA - 1, QuayFront.DREDGE)));
            assertEquals(List.of(new QuayFront.Cell(5, 7, SEA - 1, QuayFront.DREDGE)), m, "smooth " + smoothKind + " discarded over a DREDGE");
        }
        var up = QuayFront.floorMerge(List.of(new QuayFront.Cell(5, 0, SEA + 2, QuayFront.PAVE)), List.of(new QuayFront.Cell(5, 0, SEA + 5, QuayFront.RUBBLE)));
        assertEquals(1, up.size());
        assertTrue(up.get(0).y() >= SEA + 5 && up.get(0).kind() == QuayFront.PAVE, "founded cell over a HEAD RUBBLE: y never lower");
    }

    /** The ramp: a smooth-only cell is raised to (HEAD top - Chebyshev distance), so heights fall at most 1 per column away from the old footprint; HEAD cells and DREDGE/RUBBLE smooth cells are not ramped. */
    @Test void smoothOnlyCellsRampFromTheOldFootprint() {
        var head = List.of(new QuayFront.Cell(0, 0, SEA + 10, QuayFront.PAVE));
        var smooth = List.of(new QuayFront.Cell(1, 0, SEA, QuayFront.PAVE), new QuayFront.Cell(4, 2, SEA, QuayFront.AGED), new QuayFront.Cell(20, 0, SEA, QuayFront.PAVE), new QuayFront.Cell(2, 0, SEA, QuayFront.RUBBLE));
        Map<Long, Integer> y = new HashMap<>();
        for (var c : QuayFront.floorMerge(smooth, head)) y.put(key(c.x(), c.z()), c.y());
        assertEquals(SEA + 10, y.get(key(0, 0)));
        assertEquals(SEA + 9, y.get(key(1, 0)));
        assertEquals(SEA + 6, y.get(key(4, 2)), "Chebyshev distance 4");
        assertEquals(SEA, y.get(key(20, 0)), "far from the footprint: its own grade");
        assertEquals(SEA, y.get(key(2, 0)), "smooth RUBBLE is not ramped");
    }

    /** Repeated floor cells at one x,z: HEAD's last write wins. A last DREDGE keeps exactly its sea-1 cut level whatever came before; a later RUBBLE after a DREDGE is what HEAD left (top never lower). */
    @Test void lastFloorDredgeWinsOutright() {
        var d = new QuayFront.Cell(5, 7, SEA - 1, QuayFront.DREDGE);
        var r = new QuayFront.Cell(5, 7, SEA + 1, QuayFront.RUBBLE);
        assertEquals(List.of(d), QuayFront.floorMerge(List.of(), List.of(r, d)));
        var head = new HashMap<Long, QuayFront.Cell>();
        for (var c : List.of(d, r)) head.put(key(c.x(), c.z()), c);   // HEAD order: last write wins
        var m = QuayFront.floorMerge(List.of(), List.of(d, r));
        assertEquals(1, m.size());
        assertEquals(head.get(key(5, 7)).kind(), m.get(0).kind());
        assertTrue(m.get(0).y() >= head.get(key(5, 7)).y());
    }

    /** MM-488: a wet wall column is never more than EXIT_REACH columns from an exit stair along a straight run; exits only add cells; flag off = 0.7.22. */
    @Test void waterExitWithinReachOfEveryWallColumnAndOnlyAdded() {
        IntBinaryOperator bed = (x, z) -> SEA - 3;
        var lane = lane(0, 59);
        var before = QuayFront.plan(lane, SHORE_Z, List.of(), bed, bed, SEA, false);
        var after = QuayFront.plan(lane, SHORE_Z, List.of(), bed, bed, SEA, true);
        assertTrue(after.containsAll(before), "no cell of the 0.7.22 quay is lowered, removed or re-kinded");
        var steps = after.stream().filter(c -> c.kind() == QuayFront.STEP || c.kind() == QuayFront.LADDER).map(QuayFront.Cell::x).collect(java.util.stream.Collectors.toSet());
        var walls = after.stream().filter(c -> c.kind() == QuayFront.WALL || c.kind() == QuayFront.POST).map(QuayFront.Cell::x).sorted().toList();
        for (int x : walls) {
            if (x < 6 || x > 53) continue;   // the lane's own ends
            int d = Integer.MAX_VALUE;
            for (int s : steps) d = Math.min(d, Math.abs(s - x));
            assertTrue(d <= QuayFront.EXIT_REACH + 1, "wall column " + x + " is " + d + " from an exit (bollard columns cannot carry a step)");
        }
        for (var c : after) if (c.kind() == QuayFront.STEP) assertEquals(SEA, c.y() + 1, "exit stair sits one under the deck, in the first water row");
        for (var c : after) if (c.kind() == QuayFront.LADDER) { assertEquals(SHORE_Z, c.z(), "ladder in the first water row"); assertEquals(SEA, c.y(), "ladder tops out at the deck block"); assertTrue(after.stream().anyMatch(w -> w.x() == c.x() && w.z() == SHORE_Z - 1 && w.y() == c.y() && (w.kind() == QuayFront.WALL)), "ladder backed by a wall cell at its own height"); }
        assertTrue(after.stream().filter(c -> c.kind() == QuayFront.LADDER).count() > 0 && before.stream().noneMatch(c -> c.kind() == QuayFront.LADDER));
    }

    /** MM-488: every planned LADDER cell yields a placed run of ladder blocks from the deck block down under the surface (the placement code uses QuayFront.ladderRun), even where the wall behind is unread. */
    @Test void everyPlannedLadderCellIsPlacedFromDeckToUnderWater() {
        IntBinaryOperator bed = (x, z) -> SEA - 3;
        var lane = lane(0, 59);
        var cells = QuayFront.plan(lane, SHORE_Z, List.of(), bed, bed, SEA, true);
        int ladders = 0;
        for (var c : cells) if (c.kind() == QuayFront.LADDER) {
            ladders++;
            // water below the surface and air above it are open; nothing behind is consulted
            var run = QuayFront.ladderRun(c.y(), SEA, yy -> yy >= SEA - 3);
            assertFalse(run.isEmpty(), "ladder cell " + c + " places no block");
            assertEquals(c.y(), (int) run.get(0), "top at the deck block");
            assertTrue(run.get(run.size() - 1) <= SEA - 2, "reaches below the water surface");
            assertEquals(c.y() - (SEA - 1 - QuayFront.LADDER_DEPTH) + 1, run.size());
        }
        assertTrue(ladders > 0);
        assertTrue(QuayFront.ladderRun(SEA + 1, SEA, yy -> yy > SEA).size() == 1, "stops at the first closed cell");
    }

    /** 87,72: the lane stood 65 65 64 65 65, a slot through the whole quay. */
    @Test void aNarrowPitInTheLaneIsFilledAndASlopeOrAWideDipIsLeft() {
        java.util.function.Function<int[], int[]> run = in -> {
            java.util.Map<Integer, Integer> m = new java.util.HashMap<>();
            for (int i = 0; i < in.length; i++) m.put(i, in[i]);
            QuayFront.fillPits(m);
            int[] out = new int[in.length]; for (int i = 0; i < in.length; i++) out[i] = m.get(i);
            return out;
        };
        org.junit.jupiter.api.Assertions.assertArrayEquals(new int[]{65, 65, 65, 65, 65}, run.apply(new int[]{65, 65, 64, 65, 65}));
        org.junit.jupiter.api.Assertions.assertArrayEquals(new int[]{66, 65, 65, 65, 65}, run.apply(new int[]{66, 65, 64, 64, 65}));
        org.junit.jupiter.api.Assertions.assertArrayEquals(new int[]{65, 64, 64, 64, 64, 65}, run.apply(new int[]{65, 64, 64, 64, 64, 65}));   // a wide low stretch is ground, not a slot
        org.junit.jupiter.api.Assertions.assertArrayEquals(new int[]{64, 65, 66, 65, 64}, run.apply(new int[]{64, 65, 66, 65, 64}));
        org.junit.jupiter.api.Assertions.assertArrayEquals(new int[]{63, 64, 65}, run.apply(new int[]{63, 64, 65}));
    }

    private static java.util.Set<Integer> cols(int a, int b) { return java.util.stream.IntStream.rangeClosed(a, b).boxed().collect(java.util.stream.Collectors.toSet()); }

    /** 157,42: a lane of 60 columns whose last 28 had a bank in front of the quay wall. */
    @Test void theQuayStopsWhereItsWaterStops() {
        assertArrayEquals(new int[]{0, 31}, QuayFront.fronting(cols(0, 59), SHORE_Z, List.of(), 14, 8, (x, z) -> x < 32 ? SEA - 6 : SEA + 1, SEA));
        // a spit of up to three columns is passed, a wider one is not
        assertArrayEquals(new int[]{0, 59}, QuayFront.fronting(cols(0, 59), SHORE_Z, List.of(), 14, 8, (x, z) -> x >= 30 && x < 33 ? SEA + 1 : SEA - 6, SEA));
        assertArrayEquals(new int[]{0, 29}, QuayFront.fronting(cols(0, 59), SHORE_Z, List.of(), 14, 8, (x, z) -> x >= 30 && x < 34 ? SEA + 1 : SEA - 6, SEA));
        // a bank a row or two wide before the water is still a waterfront; the dry middle of a town goes to the nearest water; no water at all leaves the lane's length
        assertArrayEquals(new int[]{0, 59}, QuayFront.fronting(cols(0, 59), SHORE_Z, List.of(), 14, 8, (x, z) -> z < SHORE_Z + 2 ? SEA : SEA - 6, SEA));
        assertArrayEquals(new int[]{20, 59}, QuayFront.fronting(cols(0, 59), SHORE_Z, List.of(), 14, 8, (x, z) -> x >= 20 || x < 4 ? SEA - 6 : SEA + 1, SEA));
        org.junit.jupiter.api.Assertions.assertNull(QuayFront.fronting(cols(0, 59), SHORE_Z, List.of(), 14, 8, (x, z) -> SEA + 1, SEA));
    }

    /** -42,-42: the taper ran out at the lane's row and the beach began two rows behind it, with open water between. */
    @Test void aQuayEndIsJoinedToTheBankBehindIt() {
        java.util.function.IntBinaryOperator bed = (x, z) -> z <= -3 && x <= 8 ? SEA - 1 : SEA - 4;
        List<QuayFront.Cell> quay = new java.util.ArrayList<>();
        for (int x = -5; x <= 0; x++) for (int z = -1; z <= SHORE_Z - 1; z++) quay.add(new QuayFront.Cell(x, z, SEA, z == SHORE_Z - 1 ? QuayFront.WALL : QuayFront.PAVE));
        for (int k = 1; k <= 6; k++) for (int z = -1; z <= SHORE_Z - 1 - k; z++) quay.add(new QuayFront.Cell(k, z, SEA - 1, QuayFront.PAVE));
        java.util.Set<List<Integer>> got = new java.util.HashSet<>();
        for (QuayFront.Cell c : QuayFront.seat(quay, SHORE_Z - 1, bed, (x, z) -> false, SEA)) {
            assertEquals(QuayFront.SHORE, c.kind()); assertEquals(SEA - 1, c.y());
            assertTrue(bed.applyAsInt(c.x(), c.z()) < SEA - 1, "only water is filled");
            got.add(List.of(c.x(), c.z()));
        }
        int tip = Math.min(6, SHORE_Z);
        for (int x = 1; x <= tip; x++) assertTrue(got.contains(List.of(x, -2)), "slit at column " + x);
        assertTrue(got.contains(List.of(tip + 1, -2)), "the shore runs on past the tip");
        assertTrue(got.stream().noneMatch(c -> c.get(0) > 8), "nothing where no bank lies behind");
        assertTrue(got.stream().noneMatch(c -> c.get(0) == 0), "nothing behind the quay itself");
        assertEquals(0, QuayFront.seat(quay, SHORE_Z - 1, (x, z) -> SEA - 6, (x, z) -> false, SEA).size(), "an end in open water stays open");
    }
}
