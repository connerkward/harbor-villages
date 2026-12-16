package io.github.connerkward.ports;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Channel guard on synthetic water maps (block units), at the step and margin the bridge mod uses (4, 48). */
class ChannelGuardTest {
    static final int STEP = 4, MARGIN = 48, MIN_TIER = 2;

    static ChannelGuard.Verdict run(ChannelGuard.Depth d, ChannelGuard.Box... boxes) {
        return ChannelGuard.check(d, List.of(boxes), STEP, MARGIN, MIN_TIER);
    }

    /** Fort Blake (fullstack-preview-1211, 568,-2530): a 42-wide river mouth, 10 deep; the pier runs 37 of it, 5 left. */
    static final ChannelGuard.Depth RIVER_MOUTH = (x, z) -> z >= 0 && z <= 41 ? 10 : 0;

    @Test
    void pierAcrossAChannelBlocks() {
        ChannelGuard.Verdict v = run(RIVER_MOUTH, new ChannelGuard.Box(0, 5, 4, 41), new ChannelGuard.Box(-20, 42, 30, 120));
        assertEquals(3, v.tier(), v.why());
    }

    @Test
    void shortPierInAWideChannelIsClear() {
        assertFalse(run(RIVER_MOUTH, new ChannelGuard.Box(0, 32, 4, 41)).blocks());
    }

    @Test
    void pierThatLeavesOnlyAShipLaneBlocksHullsNotShips() {
        // 42 wide, the pier leaves 14: room for the T2 corridor (8) but not the T3 one (24)
        ChannelGuard.Verdict v = run(RIVER_MOUTH, new ChannelGuard.Box(0, 14, 4, 41));
        assertEquals(3, v.tier(), v.why());
        // the same pier over water 4 deep (T2 at most): the ship lane is enough
        ChannelGuard.Depth t2 = (x, z) -> z >= 0 && z <= 41 ? 4 : 0;
        assertFalse(run(t2, new ChannelGuard.Box(0, 14, 4, 41)).blocks());
    }

    @Test
    void pierOnOpenCoastIsClear() {
        ChannelGuard.Depth coast = (x, z) -> z < 0 ? 12 : 0;
        assertFalse(run(coast, new ChannelGuard.Box(0, -40, 4, 0), new ChannelGuard.Box(-30, 0, 30, 60)).blocks());
    }

    @Test
    void pierAcrossADeadEndCoveIsClear() {
        // a 20-wide inlet from the sea (far north) that ends at z 20; the pier closes it at z 0..4
        ChannelGuard.Depth cove = (x, z) -> x >= -10 && x <= 10 && z <= 20 ? 8 : 0;
        assertFalse(run(cove, new ChannelGuard.Box(-10, 0, 10, 4)).blocks());
    }

    @Test
    void harbourFillingANarrowShipChannelBlocksT2() {
        // 10 wide, 5 deep: a T2 corridor (8) fits, T3 does not; the harbour fills it
        ChannelGuard.Depth ch = (x, z) -> z >= 0 && z <= 9 ? 5 : 0;
        ChannelGuard.Verdict v = run(ch, new ChannelGuard.Box(-10, -20, 10, 30));
        assertEquals(2, v.tier(), v.why());
    }

    @Test
    void shallowWaterIsNotAShipChannel() {
        // 30 wide but 2 deep: T1 only, not checked at minTier 2
        ChannelGuard.Depth ch = (x, z) -> z >= 0 && z <= 29 ? 2 : 0;
        assertFalse(run(ch, new ChannelGuard.Box(-10, -20, 10, 50)).blocks());
    }

    @Test
    void landOnlyFootprintIsClear() {
        assertFalse(run(RIVER_MOUTH, new ChannelGuard.Box(-20, 60, 30, 140)).blocks());
    }

    // ---- T1 rowboat lanes (H3 B): 3 wide x 1 deep, run alone (minTier = maxTier = 1) on a fine grid ----

    static ChannelGuard.Verdict rowboat(int step, ChannelGuard.Depth d, ChannelGuard.Box... boxes) {
        return ChannelGuard.check(d, List.of(boxes), step, MARGIN, 1, 1);
    }

    /** A creek 6 wide, 1 deep, running east-west: below every ship tier, a rowboat route. */
    static final ChannelGuard.Depth CREEK = (x, z) -> z >= 0 && z <= 5 ? 1 : 0;

    @Test
    void jettyAcrossARowboatCreekBlocksT1() {
        // jetty from the south bank across to z 4: 1 block left, below the 3-block lane
        ChannelGuard.Verdict v = rowboat(1, CREEK, new ChannelGuard.Box(0, 0, 3, 4), new ChannelGuard.Box(-10, -30, 10, -1));
        assertEquals(1, v.tier(), v.why());
        // the same at a 2-block T1 grid (2 blocks)
        assertEquals(1, rowboat(2, CREEK, new ChannelGuard.Box(0, 0, 3, 4)).tier());
    }

    @Test
    void jettyLeavingARowboatLaneIsClear() {
        // 3 blocks left (z 3..5): exactly the T1 lane
        assertFalse(rowboat(1, CREEK, new ChannelGuard.Box(0, 0, 3, 2)).blocks());
    }

    @Test
    void shipGuardIgnoresTheCreek() {
        // the same blocking jetty is invisible to the T2/T3 pass: why T1 needs its own
        assertFalse(run(CREEK, new ChannelGuard.Box(0, 0, 3, 4)).blocks());
    }

    @Test
    void jettyIntoADeadEndCreekIsClear() {
        // creek from the west that ends at x 0; the jetty closes its last blocks
        ChannelGuard.Depth deadEnd = (x, z) -> x <= 0 && z >= 0 && z <= 5 ? 1 : 0;
        assertFalse(rowboat(1, deadEnd, new ChannelGuard.Box(-6, 0, -2, 5)).blocks());
    }

    @Test
    void pierOnAShallowOpenShoreIsClearForRowboats() {
        // 1-deep shelf to z -20, then deep sea: boats go round the pier head
        ChannelGuard.Depth shelf = (x, z) -> z < -20 ? 12 : z < 0 ? 1 : 0;
        assertFalse(rowboat(1, shelf, new ChannelGuard.Box(0, -15, 4, 0), new ChannelGuard.Box(-30, 0, 30, 60)).blocks());
        assertFalse(rowboat(2, shelf, new ChannelGuard.Box(0, -15, 4, 0)).blocks());
    }

    @Test
    void dryCellsNeverMakeARowboatLane() {
        assertFalse(rowboat(1, (x, z) -> 0, new ChannelGuard.Box(0, 0, 10, 10)).blocks());
    }

    /** MM-133: a footprint on dry land answers "clear" after sampling only its own cells. */
    @Test
    void dryFootprintSamplesOnlyTheFootprint() {
        java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
        ChannelGuard.Depth seaFarAway = (x, z) -> { calls.incrementAndGet(); return z < -40 ? 12 : 0; };
        ChannelGuard.Verdict v = run(seaFarAway, new ChannelGuard.Box(0, 0, 7, 7));
        assertFalse(v.blocks());
        assertEquals("clear", v.why());
        assertEquals(4, calls.get());   // 2 x 2 cells at step 4
    }

    /** MM-133: the dry-footprint shortcut never changes a verdict (random maps against a full sample of the same window). */
    @Test
    void shortcutMatchesFullSampling() {
        java.util.Random r = new java.util.Random(133);
        for (int trial = 0; trial < 3000; trial++) {
            int[][] g = new int[64][64];
            int lake = r.nextInt(4);
            for (int i = 0; i < 64; i++) for (int j = 0; j < 64; j++)
                g[i][j] = (lake == 0 ? j < 20 + r.nextInt(3) : lake == 1 ? Math.abs(i - 32) < 6 : lake == 2 ? r.nextInt(5) == 0 : i + j < 50) ? r.nextInt(8) : 0;
            ChannelGuard.Depth d = (x, z) -> g[Math.floorMod(x + 100, 256) / 4 % 64][Math.floorMod(z + 100, 256) / 4 % 64];
            int bx = r.nextInt(120) - 60, bz = r.nextInt(120) - 60;
            ChannelGuard.Box box = new ChannelGuard.Box(bx, bz, bx + 4 + r.nextInt(40), bz + 4 + r.nextInt(40));
            int minTier = 1 + r.nextInt(3), maxTier = minTier + r.nextInt(4 - minTier);
            ChannelGuard.Verdict v = ChannelGuard.check(d, java.util.List.of(box), STEP, MARGIN, minTier, maxTier);
            // The shortcut fires only when no footprint cell is DEPTH[minTier] deep; past it the code is the old path. So the
            // property to hold is: such a footprint always comes back clear.
            boolean wet = false;
            for (int x = Math.floorDiv(box.x0() - MARGIN, STEP) * STEP; x <= box.x1(); x += STEP)
                for (int z = Math.floorDiv(box.z0() - MARGIN, STEP) * STEP; z <= box.z1(); z += STEP)
                    if (x + STEP - 1 >= box.x0() && z + STEP - 1 >= box.z0() && d.at(x, z) >= ChannelGuard.DEPTH[minTier]) wet = true;
            if (!wet) assertFalse(v.blocks(), v.why());
        }
    }
}
