package io.github.connerkward.ports;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ChunkPos;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Pure logic of the seasonal ice check: column depth under ice, the per-block "ice is the only reason" rule, whole-line
 * verdicts, berths, and unknown (unloaded) neighbourhoods. Worlds are synthetic column maps in verifier units.
 */
class IceNavigabilityTest {
    static final int SEA = 63;

    /** A column grid over chunks [-4, 8) x [-4, 4): land everywhere unless painted. */
    static final class Grid {
        final Map<Long, byte[]> now = new HashMap<>(), thawed = new HashMap<>();

        Grid() {
            for (int cx = -4; cx < 8; cx++)
                for (int cz = -4; cz < 4; cz++) {
                    now.put(ChunkPos.asLong(cx, cz), new byte[256]);
                    thawed.put(ChunkPos.asLong(cx, cz), new byte[256]);
                }
        }

        void set(Map<Long, byte[]> m, int x, int z, int d) {
            m.get(ChunkPos.asLong(x >> 4, z >> 4))[(z & 15) * 16 + (x & 15)] = (byte) d;
        }

        /** Open water of depth d over a box. */
        Grid water(int x0, int z0, int x1, int z1, int d) {
            for (int x = x0; x <= x1; x++) for (int z = z0; z <= z1; z++) { set(now, x, z, d); set(thawed, x, z, d); }
            return this;
        }

        /** Ice over water of thawed depth d: 0 now, d thawed. */
        Grid ice(int x0, int z0, int x1, int z1, int d) {
            for (int x = x0; x <= x1; x++) for (int z = z0; z <= z1; z++) { set(now, x, z, 0); set(thawed, x, z, d); }
            return this;
        }

        Grid land(int x0, int z0, int x1, int z1) {
            for (int x = x0; x <= x1; x++) for (int z = z0; z <= z1; z++) { set(now, x, z, 0); set(thawed, x, z, 0); }
            return this;
        }
    }

    /** An east-west channel 20 wide, 5 deep, from x=0 to x=100 at z in [-10, 9]. */
    static Grid channel() {
        return new Grid().water(-8, -10, 108, 9, 5);
    }

    static final List<BlockPos> LINE = List.of(new BlockPos(0, SEA - 1, 0), new BlockPos(100, SEA - 1, 0));

    @Test
    void iceColumnDepthCountsTheIceAndTheWaterBelow() {
        // water from y=58..61 under ice at 62 -> thawed depth 5 (ice block + 4 water)
        assertEquals(5, IceNavigability.iceColumnDepth(SEA, -64, y -> y >= 58));
        // ice resting on the floor -> 1 (melts into one block of water, still not class 1)
        assertEquals(1, IceNavigability.iceColumnDepth(SEA, -64, y -> false));
        // capped at the verifier's byte range
        assertEquals(127, IceNavigability.iceColumnDepth(SEA, -64, y -> true));
    }

    @Test
    void openChannelIsOpen() {
        Grid g = channel();
        var a = IceNavigability.assess(LINE, g.now, g.thawed, IceNavigability.ALL, SEA);
        assertEquals(IceNavigability.Verdict.OPEN, a.verdict());
        assertEquals(0, a.iceSamples());
        assertEquals(0, a.blocked());
        assertEquals(2, a.clsNow());   // 20 wide x 5 deep: class 2 (cog), not 3 (needs 24 wide)
    }

    @Test
    void iceBandAcrossTheChannelBlocksItAndOnlyIce() {
        Grid g = channel().ice(40, -10, 46, 9, 5);
        var a = IceNavigability.assess(LINE, g.now, g.thawed, IceNavigability.ALL, SEA);
        assertEquals(IceNavigability.Verdict.ICE_BLOCKED, a.verdict());
        assertEquals(7, a.iceSamples());
        assertEquals(7, a.longestIceRun());
        assertEquals(0, a.clsNow());
        assertEquals(2, a.clsThawed());
        // width is measured across the line, so only the band's own 7 blocks fail
        assertEquals(7, a.blocked());
        assertEquals(new BlockPos(40, SEA - 1, 0), a.firstBlocked());
    }

    @Test
    void meltingTheBandReopensAndRefreezingClosesAgain() {
        Grid g = channel().ice(40, -10, 46, 9, 5);
        assertEquals(IceNavigability.Verdict.ICE_BLOCKED, IceNavigability.assess(LINE, g.now, g.thawed, IceNavigability.ALL, SEA).verdict());
        g.water(40, -10, 46, 9, 5);   // a player clears it with torches
        assertEquals(IceNavigability.Verdict.OPEN, IceNavigability.assess(LINE, g.now, g.thawed, IceNavigability.ALL, SEA).verdict());
        g.ice(40, -10, 46, 9, 5);     // winter refreezes it
        assertEquals(IceNavigability.Verdict.ICE_BLOCKED, IceNavigability.assess(LINE, g.now, g.thawed, IceNavigability.ALL, SEA).verdict());
    }

    @Test
    void shoreIceThatNarrowsTheChannelBelowTheWidthBarBlocks() {
        // 20-wide channel; ice on both banks leaves a 3-wide lead at the line: below T1's 4-wide bar
        Grid g = channel().ice(40, -10, 60, -2, 5).ice(40, 2, 60, 9, 5);
        var a = IceNavigability.assess(LINE, g.now, g.thawed, IceNavigability.ALL, SEA);
        assertEquals(IceNavigability.Verdict.ICE_BLOCKED, a.verdict());
        assertEquals(0, a.iceSamples());   // no ice ON the line, the lead is open water...
        assertTrue(a.blocked() > 0);       // ...but too narrow for any vessel until it thaws
    }

    @Test
    void aLeadWideEnoughForABoatStaysOpenButAtALowerClass() {
        // shore ice leaves an 8-wide lead: class 1 (4w x 2d) now, class 2 once thawed
        Grid g = channel().ice(40, -10, 60, -5, 5).ice(40, 4, 60, 9, 5);
        var a = IceNavigability.assess(LINE, g.now, g.thawed, IceNavigability.ALL, SEA);
        assertEquals(IceNavigability.Verdict.OPEN, a.verdict());
        assertEquals(1, a.clsNow());
        assertEquals(2, a.clsThawed());
    }

    @Test
    void landIsNotIce() {
        Grid g = channel().land(40, -10, 46, 9);
        assertEquals(IceNavigability.Verdict.DRY, IceNavigability.assess(LINE, g.now, g.thawed, IceNavigability.ALL, SEA).verdict());
        // land AND ice: melting would not open it, so it is DRY, not iced in
        g.ice(70, -10, 72, 9, 5);
        var a = IceNavigability.assess(LINE, g.now, g.thawed, IceNavigability.ALL, SEA);
        assertEquals(IceNavigability.Verdict.DRY, a.verdict());
        assertEquals(3, a.iceSamples());
    }

    @Test
    void shallowIceOverAShoalIsDryNotIced() {
        // ice on 1 block of water (thawed depth 1 < T1's 2): melting it gives no passage
        Grid g = channel().ice(40, -10, 46, 9, 1);
        assertEquals(IceNavigability.Verdict.DRY, IceNavigability.assess(LINE, g.now, g.thawed, IceNavigability.ALL, SEA).verdict());
    }

    @Test
    void unknownNeighbourhoodsAreSkipped() {
        Grid g = channel().ice(40, -10, 46, 9, 5);
        // nothing known -> UNKNOWN
        assertEquals(IceNavigability.Verdict.UNKNOWN,
                IceNavigability.assess(LINE, g.now, g.thawed, (x, z) -> false, SEA).verdict());
        // drop the chunks under the ice band: what remains is open
        Map<Long, byte[]> partial = new HashMap<>(g.now);
        partial.remove(ChunkPos.asLong(2, 0));
        partial.remove(ChunkPos.asLong(2, -1));
        var a = IceNavigability.assess(LINE, g.now, g.thawed, IceNavigability.knownIn(partial), SEA);
        assertEquals(IceNavigability.Verdict.OPEN, a.verdict());
        assertTrue(a.known() < a.samples());
        // with full knowledge the same world is iced in
        assertEquals(IceNavigability.Verdict.ICE_BLOCKED,
                IceNavigability.assess(LINE, g.now, g.thawed, IceNavigability.knownIn(g.now), SEA).verdict());
    }

    @Test
    void berthVerdicts() {
        Grid g = channel().ice(0, -10, 10, 9, 5);
        assertEquals(IceNavigability.Verdict.ICE_BLOCKED, IceNavigability.berth(g.now, g.thawed, new BlockPos(5, SEA - 1, 0)));
        assertEquals(IceNavigability.Verdict.OPEN, IceNavigability.berth(g.now, g.thawed, new BlockPos(60, SEA - 1, 0)));
        assertEquals(IceNavigability.Verdict.DRY, IceNavigability.berth(g.now, g.thawed, new BlockPos(60, SEA - 1, 30)));
    }
}
