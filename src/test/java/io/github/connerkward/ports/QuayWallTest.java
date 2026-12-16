package io.github.connerkward.ports;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class QuayWallTest {
    // dock: local x 0..12, land z < 5, water z >= 5; berth x 2..10, z 8..14
    static final int SX = 13, SHORE = 5;
    static final int[] BERTH = {2, 8, 9, 7};

    /** straight shore at z = SHORE-1 for every x, optional ground cut-off. */
    static QuayWall.Terrain shore(int blockedFrom, int blockedTo) {
        return new QuayWall.Terrain() {
            public boolean water(int x, int z) { return z >= SHORE; }
            public boolean ground(int x, int z) { return !(x >= blockedFrom && x <= blockedTo); }
            public int top(int x, int z) { return 64; }
        };
    }

    @Test
    void chanceByTier() {
        assertEquals(0.15, QuayWall.chance(1, 0.15, 0.6, 1.0));
        assertEquals(0.6, QuayWall.chance(2, 0.15, 0.6, 1.0));
        assertEquals(1.0, QuayWall.chance(3, 0.15, 0.6, 1.0));
        int[] hit = new int[4];
        for (int t = 1; t <= 3; t++)
            for (long k = 0; k < 20000; k++) if (QuayWall.wanted(k * 104729L, t, QuayWall.chance(t, 0.15, 0.6, 1.0))) hit[t]++;
        assertEquals(0.15, hit[1] / 20000.0, 0.02);
        assertEquals(0.6, hit[2] / 20000.0, 0.02);
        assertEquals(20000, hit[3], "T3 always");
        assertEquals(QuayWall.wanted(77L, 2, 0.6), QuayWall.wanted(77L, 2, 0.6), "deterministic");
        assertFalse(QuayWall.wanted(5L, 3, 0.0));
    }

    @Test
    void wallRunsBothSidesOutsideDockAndBerth() {
        List<QuayWall.Cell> cells = QuayWall.plan(SX, SHORE, BERTH, shore(1000, 1000));
        assertTrue(cells.stream().anyMatch(c -> c.lx() >= SX), "right side");
        assertTrue(cells.stream().anyMatch(c -> c.lx() < 0), "left side");
        assertTrue(cells.stream().anyMatch(c -> c.kind() == QuayWall.Kind.POST));
        assertTrue(cells.stream().anyMatch(c -> c.kind() == QuayWall.Kind.STEP));
        for (QuayWall.Cell c : cells) {
            assertTrue(c.lx() < 0 || c.lx() >= SX, "never inside the dock footprint: " + c);
            assertFalse(QuayWall.inBerth(BERTH, c.lx(), c.lz()), "never on a berth cell: " + c);
        }
    }

    @Test
    void wideBerthIsNeverTouched() {
        int[] wide = {-6, 3, 25, 9};   // berth wider than the dock: reaches past both ends
        for (QuayWall.Cell c : QuayWall.plan(SX, SHORE, wide, shore(1000, 1000))) assertFalse(QuayWall.inBerth(wide, c.lx(), c.lz()), c.toString());
    }

    @Test
    void stopsAtVillagePieces() {
        List<QuayWall.Cell> cells = QuayWall.plan(SX, SHORE, BERTH, shore(SX + 3, SX + 40));
        assertEquals(3, cells.stream().filter(c -> c.lx() >= SX && c.kind() != QuayWall.Kind.STEP).count());
        assertTrue(cells.stream().noneMatch(c -> c.lx() >= SX + 3));
    }

    @Test
    void noShorelineNoWall() {
        QuayWall.Terrain allWater = new QuayWall.Terrain() {
            public boolean water(int x, int z) { return true; }
            public boolean ground(int x, int z) { return true; }
            public int top(int x, int z) { return 64; }
        };
        assertTrue(QuayWall.plan(SX, SHORE, BERTH, allWater).isEmpty());
    }

    @Test
    void stopsAtASheerFace() {
        QuayWall.Terrain cliff = new QuayWall.Terrain() {
            public boolean water(int x, int z) { return z >= SHORE; }
            public boolean ground(int x, int z) { return true; }
            public int top(int x, int z) { return x < SX + 4 ? 64 : 67; }   // a 3-block step 4 columns out on the right
        };
        List<QuayWall.Cell> cells = QuayWall.plan(SX, SHORE, BERTH, cliff);
        assertTrue(cells.stream().noneMatch(c -> c.lx() >= SX + 4), "no wall past the sheer step");
        assertTrue(cells.stream().anyMatch(c -> c.lx() >= SX), "still walls the low bank before it");
    }
}
