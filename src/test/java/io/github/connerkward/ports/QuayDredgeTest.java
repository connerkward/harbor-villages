package io.github.connerkward.ports;

import static org.junit.jupiter.api.Assertions.*;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.IntBinaryOperator;
import org.junit.jupiter.api.Test;

/** MM-556: no shelf of dirt in front of a quay. Sea level 63 (surface block y 62), wall row 6, water from row 7. */
class QuayDredgeTest {
    static final int SEA = 63, SHORE = 7;
    /** A bank that shelves one block a row down to {@code deep} blocks of water; {@code width} rows of water, then land. */
    static IntBinaryOperator shelf(int deep, int width) {
        return (x, z) -> { int k = z - SHORE; return k < 0 || k >= width ? 64 : 62 - Math.min(deep, Math.min(k + 1, width - k)); };
    }
    static Set<Integer> run(int a, int b) { Set<Integer> s = new HashSet<>(); for (int x = a; x <= b; x++) s.add(x); return s; }
    static Map<Long, Integer> bed(QuayDredge.Plan p) { Map<Long, Integer> m = new HashMap<>(); for (QuayFront.Cell c : p.cells()) if (c.kind() == QuayFront.DIG) m.put(k(c.x(), c.z()), c.y()); return m; }
    static long k(int x, int z) { return ((long) x << 32) | (z & 0xffffffffL); }

    @Test void riverIsAsDeepAtTheWallAsInTheMiddle() {
        IntBinaryOperator top = shelf(8, 50);
        QuayDredge.Plan p = QuayDredge.plan(QuayDredge.straight(run(0, 40), SHORE), List.of(), SHORE, QuayDredge.MIN_DEPTH, top, SEA, true, (x, z) -> false, (x, z) -> false);
        assertEquals(8, p.depth());
        Map<Long, Integer> b = bed(p);
        for (int x = 0; x <= 40; x++) for (int z = SHORE; z < SHORE + 20; z++) assertEquals(54, Math.min(top.applyAsInt(x, z), b.getOrDefault(k(x, z), 99)), "bed at " + x + "," + z);
    }

    @Test void theBankUnderTheWallIsStoneDownToTheNewBed() {
        QuayDredge.Plan p = QuayDredge.plan(QuayDredge.straight(run(0, 40), SHORE), List.of(), SHORE, QuayDredge.MIN_DEPTH, shelf(8, 50), SEA, true, (x, z) -> false, (x, z) -> false);
        assertEquals(41, p.cells().stream().filter(c -> c.kind() == QuayFront.FACE && c.z() == SHORE - 1 && c.y() == 54).count());
    }

    @Test void aBrigFitsEvenWhereTheWaterIsShallow() {
        assertEquals(QuayDredge.MIN_DEPTH, QuayDredge.plan(QuayDredge.straight(run(0, 40), SHORE), List.of(), SHORE, QuayDredge.MIN_DEPTH, shelf(3, 50), SEA, true, (x, z) -> false, (x, z) -> false).depth());
    }

    @Test void aDeepSeaIsCapped() {
        assertEquals(QuayDredge.MAX_SEA, QuayDredge.plan(QuayDredge.straight(run(0, 40), SHORE), List.of(), SHORE, QuayDredge.MIN_DEPTH, (x, z) -> z < SHORE ? 64 : 62 - Math.min(20, z - SHORE + 1), SEA, false, (x, z) -> false, (x, z) -> false).depth());
    }

    @Test void neverRaisesTheBedAndNeverDigsLand() {
        IntBinaryOperator top = (x, z) -> z < SHORE ? 64 : x == 20 && z == SHORE + 10 ? 70 : 62 - Math.min(9, z - SHORE + 1);
        QuayDredge.Plan p = QuayDredge.plan(QuayDredge.straight(run(0, 40), SHORE), List.of(), SHORE, QuayDredge.MIN_DEPTH, top, SEA, false, (x, z) -> false, (x, z) -> x == 5);
        assertFalse(bed(p).containsKey(k(20, SHORE + 10)), "an islet is left alone");
        for (QuayFront.Cell c : p.cells()) { assertTrue(c.x() != 5, "a blocked column is left alone"); assertTrue(c.y() >= SEA - 1 - p.depth()); }
    }

    @Test void slopesBackPastTheEndsAndLeavesTheFarBankItsFoot() {
        IntBinaryOperator top = shelf(8, 30);
        Map<Long, Integer> b = bed(QuayDredge.plan(QuayDredge.straight(run(0, 40), SHORE), List.of(), SHORE, QuayDredge.MIN_DEPTH, top, SEA, true, (x, z) -> false, (x, z) -> false));
        int z = SHORE + 1, prev = 54;
        for (int x = 41; x <= 41 + BerthBasin.SLOPE; x++) { int y = b.getOrDefault(k(x, z), top.applyAsInt(x, z)); assertTrue(y >= prev, "rises away from the quay"); prev = y; }
        assertEquals(top.applyAsInt(41 + BerthBasin.SLOPE, z), prev);
        assertFalse(b.containsKey(k(20, SHORE + 28)), "the far bank is not undercut");
    }

    @Test void aShipCanLieOnEverySideOfAPier() {
        IntBinaryOperator top = (x, z) -> z < SHORE ? 64 : 58;
        Map<Long, Integer> b = bed(QuayDredge.plan(QuayDredge.straight(run(0, 32), SHORE), List.of(new int[]{14, 18, 23}), SHORE, QuayDredge.MIN_DEPTH, top, SEA, false, (x, z) -> false, (x, z) -> false));
        for (int[] c : new int[][]{{8, 20}, {24, 20}, {16, 30}, {16, 12}}) assertEquals(62 - QuayDredge.MIN_DEPTH, b.get(k(c[0], c[1])), "beside, past and under the pier");
    }

    @Test void aDryEndIsNotDug() {
        assertTrue(QuayDredge.plan(QuayDredge.straight(run(0, 10), SHORE), List.of(), SHORE, QuayDredge.MIN_DEPTH, (x, z) -> 64, SEA, false, (x, z) -> false, (x, z) -> false).cells().isEmpty());
    }

    @Test void aCrookedVillageShoreIsDugFromItsOwnEdge() {
        Map<Integer, Integer> edge = new HashMap<>(); for (int x = 0; x <= 20; x++) edge.put(x, x < 10 ? SHORE : SHORE - 3);
        IntBinaryOperator top = (x, z) -> { int k = z - edge.getOrDefault(x, SHORE); return k < 0 ? 64 : 62 - Math.min(5, k + 1); };
        QuayDredge.Plan p = QuayDredge.plan(edge, List.of(), SHORE, 3, top, SEA, false, (x, z) -> false, (x, z) -> false);
        assertEquals(5, p.depth());
        Map<Long, Integer> b = bed(p);
        assertEquals(57, b.get(k(5, SHORE))); assertEquals(57, b.get(k(15, SHORE - 3)));
        assertFalse(b.containsKey(k(5, SHORE - 1)), "nothing behind the wall");
        assertTrue(p.cells().stream().anyMatch(c -> c.kind() == QuayFront.FACE && c.x() == 15 && c.z() == SHORE - 4));
    }

    /** Open water is sampled sparsely, the shore exactly: same dry/wet answer everywhere, depth within a block, far fewer terrain reads. */
    @Test void coarseSamplingKeepsTheShoreAndSavesReads() {
        java.util.Set<Long> asked = new java.util.HashSet<>();
        java.util.function.IntBinaryOperator real = (x, z) -> Math.max(50, 64 - Math.floorDiv(z, 2) + (int) Math.round(Math.sin(x / 9.0)));
        java.util.function.IntBinaryOperator co = QuayDredge.coarse((x, z) -> { asked.add(((long) x << 32) | (z & 0xffffffffL)); return real.applyAsInt(x, z); }, 63);
        int n = 0;
        for (int x = -60; x < 60; x++) for (int z = -10; z < 60; z++) {
            int r = real.applyAsInt(x, z), g = co.applyAsInt(x, z); n++;
            org.junit.jupiter.api.Assertions.assertEquals(r >= 62, g >= 62, "wet or dry at " + x + "," + z);
            org.junit.jupiter.api.Assertions.assertTrue(Math.abs(r - g) <= 1, "depth at " + x + "," + z);
        }
        org.junit.jupiter.api.Assertions.assertTrue(asked.size() < n * 0.55, asked.size() + " of " + n);
    }

    /** A plains village kept two rows of gravel between the dock's stone face and the deep water (2026-12-23). */
    @Test void theLowStripInFrontOfTheFaceIsDugAway() {
        IntBinaryOperator top = (x, z) -> z < SHORE ? 64 : z < SHORE + 2 ? SEA - 1 : x == 30 && z < SHORE + 4 ? 70 : 62 - 8;
        Map<Integer, Integer> edge = QuayDredge.straight(run(0, 40), SHORE);
        Map<Long, Integer> kept = bed(QuayDredge.plan(edge, List.of(), SHORE, 4, top, SEA, false, (x, z) -> false, (x, z) -> false));
        assertFalse(kept.containsKey(k(10, SHORE)), "without the rule the strip stays (the bug)");
        Map<Long, Integer> b = bed(QuayDredge.plan(edge, List.of(), SHORE, 4, top, SEA, false, (x, z) -> QuayDredge.strip(edge.get(x), z, top.applyAsInt(x, z), SEA), (x, z) -> false));
        for (int z = SHORE; z < SHORE + 2; z++) assertEquals(SEA - 1 - 8, b.get(k(10, z)), "full depth at the face, row " + z);
        assertFalse(b.containsKey(k(30, SHORE + 2)), "ground that stands well over the water is no strip");
    }

    @Test void calciteAndOreAreDugLikeStone() {
        assertTrue(PortManager.diggable(net.minecraft.world.level.block.Blocks.CALCITE.defaultBlockState()));
        assertFalse(PortManager.natural(net.minecraft.world.level.block.Blocks.CALCITE.defaultBlockState()), "elsewhere calcite may be a building block");
        assertFalse(PortManager.diggable(net.minecraft.world.level.block.Blocks.COBBLESTONE.defaultBlockState()));
    }

    /** 99,4 in 0.7.44: the stone face filled the river steps' lower half in, so they led nowhere. */
    @Test void theStoneFaceStaysUnderRiverSteps() {
        var ly = QuayDesignTest.lane(-34, 55, 63);
        var base = QuayFront.plan(ly, 7, QuayDesignTest.DOCKS, QuayDesignTest.BED, QuayDesignTest.BED, 63);
        var steps = QuayDesign.plan(base, ly, 7, QuayDesignTest.DOCKS, QuayDesignTest.BED, 63, false, (x, z) -> false, true).cells();
        List<QuayFront.Cell> bed = new java.util.ArrayList<>();
        for (int x = -34; x <= 55; x++) bed.add(new QuayFront.Cell(x, 6, 53, QuayFront.FACE));
        var out = QuayDredge.underSteps(bed, steps, 63);
        java.util.Set<Integer> wet = new java.util.TreeSet<>(), low = new java.util.TreeSet<>();
        for (var c : steps) if (c.z() == 6 && QuayDesign.isGhat(c.kind()) && c.y() < 63) { wet.add(c.x()); assertTrue(c.y() >= 63 - QuayDredge.STEP_DEPTH, "deeper than the face leaves open: " + c); }
        for (var c : out) if (c.kind() == QuayFront.FACE_LOW) low.add(c.x());
        assertTrue(wet.size() >= 3); assertEquals(wet, low); assertEquals(bed.size(), out.size());
    }
}
