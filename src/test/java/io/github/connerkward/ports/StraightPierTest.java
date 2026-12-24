// Conner Ward via Opus 5.5 2026
package io.github.connerkward.ports;

import static org.junit.jupiter.api.Assertions.*;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Conner 2026-12-17 (MM-D591): the jutting pier is one straight line, no wood at water level beside it, a high side and a low side, stairs into the water on each. */
class StraightPierTest {
    /** Final kind per cell after the edits in order. */
    static Map<List<Integer>, Integer> result() {
        Map<List<Integer>, Integer> m = new HashMap<>();
        for (var e : StraightPier.plan()) m.put(List.of(e.x(), e.y(), e.z()), e.kind());
        return m;
    }

    @Test void straightLineNothingBesideIt() {
        for (var e : result().entrySet()) {
            int x = e.getKey().get(0), z = e.getKey().get(2);
            if (x < StraightPier.X0 || x > StraightPier.X1 || z > StraightPier.END_Z) assertEquals(StraightPier.AIR, e.getValue(), "only cleared beside the pier: " + e);
        }
        for (int z = 20; z <= 23; z++) for (int x : new int[]{StraightPier.X0 - 1, StraightPier.X1 + 1})
            assertEquals(StraightPier.AIR, result().get(List.of(x, StraightPier.DECK, z)), "T-head wing gone at " + x + "," + z);
        assertTrue(StraightPier.pilings(List.of(new int[]{13, 21}, new int[]{19, 21}, new int[]{14, 17})).isEmpty(), "wing and stair pilings dropped");
        assertEquals(2, StraightPier.pilings(List.of(new int[]{14, 8}, new int[]{18, 17})).size());
    }

    @Test void highSideLowSideAndStairsIntoTheWater() {
        var r = result();
        for (int z = StraightPier.SHORE_Z; z <= StraightPier.END_Z; z++) {
            assertEquals(StraightPier.AIR, r.get(List.of(StraightPier.X1, StraightPier.DECK, z)), "low side has no deck at sea level, z " + z);
            if (z < StraightPier.LOW_STAIR || z > StraightPier.LOW_STAIR + 1)
                assertEquals(StraightPier.PLANK, r.get(List.of(StraightPier.X1, StraightPier.DECK - 1, z)), "low ledge at the water surface, z " + z);
        }
        // high side: stairs from the deck (y 3) down to y 0, one block lower per row
        for (int i = 0; i < 4; i++) assertEquals(StraightPier.STAIR, r.get(List.of(StraightPier.X0, StraightPier.DECK - i, StraightPier.HIGH_STAIR + i)));
        // low side: from the ledge down under the surface
        assertEquals(StraightPier.STAIR, r.get(List.of(StraightPier.X1, StraightPier.DECK - 2, StraightPier.LOW_STAIR + 1)));
        // the rest of the high deck stays at sea level
        assertEquals(StraightPier.PLANK, r.get(List.of(StraightPier.X0 + 1, StraightPier.DECK, 12)));
    }

    /** Conner 2026-12-17: the quay type follows the river's width: the 18-row pier only where it takes at most 20% of the channel. */
    @Test void juttingOnlyOnWideWater() {
        var d = new HarbourKit.Dock("dock_t2", 21, 13, 25, 7, List.of(), List.of());
        assertFalse(PortTown.jutting(58, d), "river-port2's river (58 wide): parallel quay");
        assertFalse(PortTown.jutting(89, d));
        assertTrue(PortTown.jutting(90, d), "90 wide: the pier takes 18 (20%), 72 left");
        assertTrue(PortTown.jutting(200, d));
    }

    /** MM-497 (his docks, stops 1-2): design v1 keeps the high side flush, stairs from the ledge up onto the deck, no barrel, posts at the root. */
    @Test void designLedgeStairsFlushHighSideRootPosts() {
        Map<List<Integer>, Integer> r = new HashMap<>();
        for (var e : StraightPier.plan(true)) r.put(List.of(e.x(), e.y(), e.z()), e.kind());
        for (int z = StraightPier.SHORE_Z + 1; z <= StraightPier.END_Z; z++) {
            assertEquals(StraightPier.PLANK, r.get(List.of(StraightPier.X0, StraightPier.DECK, z)), "high side flush plank deck, z " + z);
            Integer edge = r.get(List.of(StraightPier.X1 - 1, StraightPier.DECK, z));
            assertEquals(StraightPier.ledgeStair(z) ? StraightPier.LEDGE_STAIR : StraightPier.PLANK, edge, "deck edge over the ledge, z " + z);
            if (StraightPier.ledgeStair(z)) {
                assertEquals(StraightPier.PLANK, r.get(List.of(StraightPier.X1, StraightPier.DECK - 1, z)), "the ledge under the stair");
                for (int y = StraightPier.DECK + 1; y <= StraightPier.DECK + 5; y++) assertEquals(StraightPier.AIR, r.get(List.of(StraightPier.X1 - 1, y, z)), "nothing on the stair");
            }
        }
        assertFalse(r.containsValue(StraightPier.BARREL), "no barrel on the deck");
        for (int z = StraightPier.LOW_STAIR; z <= StraightPier.END_Z; z++) assertEquals(StraightPier.PLANK, r.get(List.of(StraightPier.X1, StraightPier.DECK, z)), "ledge head at deck level, z " + z);
        assertEquals(StraightPier.TIP_STAIR, r.get(List.of(StraightPier.X1, StraightPier.DECK, StraightPier.LOW_STAIR - 1)), "stair from the ledge up to its head");
        assertFalse(r.containsValue(StraightPier.STAIR) && r.entrySet().stream().anyMatch(e -> e.getValue() == StraightPier.STAIR && e.getKey().get(0) == StraightPier.X0), "no watermen's stairs cut into the high side");
        assertEquals(StraightPier.POST, r.get(List.of(StraightPier.X0, StraightPier.DECK, StraightPier.SHORE_Z)));
        assertEquals(StraightPier.POST, r.get(List.of(StraightPier.X1 - 1, StraightPier.DECK, StraightPier.SHORE_Z)));
        assertEquals(3, StraightPier.pilings(List.of(new int[]{14, 8}, new int[]{18, 17}, new int[]{14, 17}), true).size(), "high-side piling kept");
        for (int x : StraightPier.WALL_STAIRS) assertEquals(StraightPier.STAIR, r.get(List.of(x, StraightPier.DECK, StraightPier.SHORE_Z - 1)), "wall-top stair at template x " + x);
        for (int x = 5; x <= 6; x++) { assertEquals(StraightPier.STONE, r.get(List.of(x, StraightPier.DECK, StraightPier.SHORE_Z - 1))); assertEquals(StraightPier.AIR, r.get(List.of(x, StraightPier.DECK - 1, StraightPier.SHORE_Z)), "the landing block in the water goes"); }
        assertEquals(result(), toMap(StraightPier.plan(false)), "flag off: unchanged");
    }

    static Map<List<Integer>, Integer> toMap(List<StraightPier.Edit> es) { Map<List<Integer>, Integer> m = new HashMap<>(); for (var e : es) m.put(List.of(e.x(), e.y(), e.z()), e.kind()); return m; }
}
