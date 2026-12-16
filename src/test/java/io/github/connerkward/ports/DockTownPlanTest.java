package io.github.connerkward.ports;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class DockTownPlanTest {
    static final int N = DockTownPlan.NONE;

    /** Beach: sea at z > 0 (8 deep), land rises 1 block per {@code rise} blocks inland (z < 0); optional cliff wall at z <= -cliffAt. */
    static DockTownPlan.Land beach(int rise, int cliffAt) {
        return new DockTownPlan.Land() {
            public int sea() { return 63; }
            public boolean loaded(int x, int z) { return true; }
            public int ground(int x, int z) { return z > 0 ? 55 : 63 + (-z) / rise + (cliffAt > 0 && -z >= cliffAt ? 12 : 0); }
            public int depth(int x, int z) { return z > 0 ? 8 : 0; }
            public boolean blocked(int x, int z) { return false; }
        };
    }

    @Test void profileFollowsGroundOneBlockAtATime() {
        int[] g = new int[40];
        for (int i = 0; i < g.length; i++) g[i] = 64 + i / 3;       // rises 1 per 3 rows
        int[] h = DockTownPlan.profile(g, 64, null, 3);
        assertEquals(40, h.length);
        for (int i = 1; i < h.length; i++) assertTrue(Math.abs(h[i] - h[i - 1]) <= 1, "step at " + i);
        assertTrue(h[39] >= 75, "follows the climb, ended at " + h[39]);
    }

    @Test void profileNeverMakesAOneRowPeakAndStairsNeverConflict() {
        int[] g = new int[30];
        for (int i = 0; i < g.length; i++) g[i] = 64 + (i % 4 < 2 ? 0 : 1);   // wobble every 2 rows
        int[] h = DockTownPlan.profile(g, 64, null, 3);
        boolean[] st = DockTownPlan.stairRows(h);
        for (int i = 1; i + 1 < h.length; i++) {
            // a row that is the higher side of two transitions at once would need two facings
            assertFalse(h[i] > h[i - 1] && h[i] > h[i + 1], "single-row peak at " + i);
        }
    }

    @Test void profileStopsAtACliffAndAtWater() {
        int[] g = new int[30];
        for (int i = 0; i < g.length; i++) g[i] = i < 12 ? 64 : 80;
        assertEquals(12, DockTownPlan.profile(g, 64, null, 3).length);
        g[5] = N;
        assertEquals(5, DockTownPlan.profile(g, 64, null, 3).length);
    }

    @Test void lockedRowsStayFlat() {
        int[] g = new int[20];
        for (int i = 0; i < g.length; i++) g[i] = 64 + i / 2;
        boolean[] lock = new boolean[20];
        for (int i = 5; i <= 12; i++) lock[i] = true;
        int[] h = DockTownPlan.profile(g, 64, lock, 8);
        for (int i = 6; i <= 12; i++) assertEquals(h[5], h[i], "locked row " + i);
    }

    @Test void siteOnAGentleBeachGetsASpineSidesAndTheRightFrame() {
        String[] why = new String[1];
        DockTownPlan.Site s = DockTownPlan.evaluate(beach(6, 0), 0, 0, 0, 1, why);
        assertNotNull(s, why[0]);
        assertEquals("sea", s.kind().equals("river") || s.kind().equals("lake/bay") ? "x" : "sea");
        assertTrue(s.spine().n() >= DockTownPlan.SPINE_MIN, "spine rows " + s.spine().n());
        assertEquals(-1, s.spine().tz(), "spine runs inland (away from the water)");
        assertFalse(s.sides().isEmpty(), "side streets");
        for (int i = 1; i < s.spine().n(); i++) assertTrue(Math.abs(s.spine().h()[i] - s.spine().h()[i - 1]) <= 1);
        // the spine climbs with the beach
        assertTrue(s.spine().h()[s.spine().n() - 1] > s.spine().h()[0] + 3);
        // frame: side vector is W rotated so that Rotation maps +z to W and +x to S
        assertEquals(1, s.f().sx());
        assertEquals(0, s.f().sz());
    }

    @Test void aCliffShortensTheSpineAndATooSteepShoreIsRefused() {
        String[] why = new String[1];
        assertNull(DockTownPlan.evaluate(beach(6, 10), 0, 0, 0, 1, why));
        assertTrue(why[0].startsWith("spine only"), why[0]);
    }

    @Test void searchFindsTheShoreFromInland() {
        DockTownPlan.Site s = DockTownPlan.search(beach(6, 0), 0, -30, 40, null);
        assertNotNull(s);
        assertEquals(1, s.f().wz());
    }

    @Test void aShallowFlatGetsALongerPierThatEndsInDeepWater() {
        DockTownPlan.Land flat = new DockTownPlan.Land() {
            public int sea() { return 63; }
            public boolean loaded(int x, int z) { return true; }
            public int ground(int x, int z) { return z > 0 ? 60 : 63 + (-z) / 6; }
            public int depth(int x, int z) { return z <= 0 ? 0 : z <= 18 ? 1 : 8; }   // 18 rows of shallows, then deep
            public boolean blocked(int x, int z) { return false; }
        };
        String[] why = new String[1];
        DockTownPlan.Site s = DockTownPlan.evaluate(flat, 0, 0, 0, 1, why);
        assertNotNull(s, why[0]);
        assertTrue(s.pl() >= 18 + DockTownPlan.BERTH_ROWS, "pier reaches deep water: " + s.pl());
        // a flat shallower than the longest pier is refused
        DockTownPlan.Land tooShallow = new DockTownPlan.Land() {
            public int sea() { return 63; }
            public boolean loaded(int x, int z) { return true; }
            public int ground(int x, int z) { return z > 0 ? 60 : 63 + (-z) / 6; }
            public int depth(int x, int z) { return z <= 0 ? 0 : 1; }
            public boolean blocked(int x, int z) { return false; }
        };
        assertNull(DockTownPlan.evaluate(tooShallow, 0, 0, 0, 1, why));
    }
}
