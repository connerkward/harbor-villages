package io.github.connerkward.ports;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Port placement reads ice as water: the real-terrain snapshot's depth and flood-fill, on synthetic columns. */
class IcePlacementTest {
    static final int SEA = 63;

    /** 64x64 snapshot at the origin, all land at sea level (surface and floor at y=62). */
    static PortManager.Snap land() {
        PortManager.Snap s = new PortManager.Snap(0, 0, 64, 64, SEA, List.of());
        for (int i = 0; i < 64 * 64; i++) { s.ws[i] = SEA; s.of[i] = SEA; }
        return s;
    }

    /** Open water, depth d, over [x0..x1] x [z0..z1]: surface at sea-1, floor d below. */
    static void water(PortManager.Snap s, int x0, int z0, int x1, int z1, int d) {
        for (int x = x0; x <= x1; x++) for (int z = z0; z <= z1; z++) { int i = s.idx(x, z); s.water.set(i); s.of[i] = SEA - d; }
    }

    /** Ice over water: OCEAN_FLOOR stops at the ice (of = sea), no water bit, until markIceWater reads it. */
    static void iceRaw(PortManager.Snap s, int x0, int z0, int x1, int z1) {
        for (int x = x0; x <= x1; x++) for (int z = z0; z <= z1; z++) { int i = s.idx(x, z); s.water.clear(i); s.of[i] = SEA; }
    }

    static void thaw(PortManager.Snap s, int x0, int z0, int x1, int z1, int d) {
        for (int x = x0; x <= x1; x++) for (int z = z0; z <= z1; z++) s.markIceWater(s.idx(x, z), d);
    }

    @Test
    void iceColumnIsLandUntilMarkedThenItsThawedDepth() {
        var s = land();
        iceRaw(s, 10, 10, 20, 20);
        assertEquals(0, s.waterDepth(15, 15), "raw ice column reads dry (the bug)");
        thaw(s, 10, 10, 20, 20, 4);
        assertEquals(4, s.waterDepth(15, 15));
        assertEquals(0, s.waterDepth(9, 15), "land beside the ice stays land");
    }

    @Test
    void thawedIceMatchesOpenWater() {
        var open = land();
        water(open, 10, 10, 20, 20, 3);
        var iced = land();
        iceRaw(iced, 10, 10, 20, 20);
        thaw(iced, 10, 10, 20, 20, 3);
        for (int x = 8; x < 23; x++) for (int z = 8; z < 23; z++) assertEquals(open.waterDepth(x, z), iced.waterDepth(x, z), x + "," + z);
    }

    @Test
    void frozenBayConnectsToTheRoutesWater() {
        // a frozen bay (ice, x 10..30) joined to open river water (x 31..50); the route anchors in the river
        var s = land();
        iceRaw(s, 10, 20, 30, 30);
        water(s, 31, 20, 50, 30, 4);
        BlockPos berth = new BlockPos(15, 62, 25), anchor = new BlockPos(48, 62, 25);
        assertFalse(PortManager.connected(s, berth, anchor, new LongOpenHashSet(), new LongOpenHashSet()), "ice as land: berth is cut off");
        thaw(s, 10, 20, 30, 30, 4);
        assertTrue(PortManager.connected(s, berth, anchor, new LongOpenHashSet(), new LongOpenHashSet()), "ice as water: berth reaches the route");
    }

    @Test
    void shallowIceIsOneBlockOfWater() {
        var s = land();
        iceRaw(s, 5, 5, 6, 6);
        thaw(s, 5, 5, 6, 6, 1);
        assertEquals(1, s.waterDepth(5, 5));
    }
}
