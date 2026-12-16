package io.github.connerkward.ports;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** MM-D507 Q201 A/D/E and Q195 A decision rules. */
class PortRulesTest {
    @Test void routelessPortWhenAnchorMeetsT1() {
        // Q201 A: no partner (routeTier 0) but the anchor's own probe is T1 -> a jetty
        assertEquals(1, PortRules.portTier(0, 1, 3, false));
        // the old rule kept it at 0
        assertEquals(0, PortRules.portTier(0, 1, 3, true));
        // routes only raise it; the village size caps it
        assertEquals(2, PortRules.portTier(2, 1, 3, false));
        assertEquals(1, PortRules.portTier(0, 3, 1, false));
        assertEquals(0, PortRules.portTier(0, 0, 3, false));
    }

    @Test void landBiomeWaterCountsOnlyAtTierDepth() {
        assertTrue(PortRules.waterCounts(true, 0, 2, false));     // ocean/river-tagged biome always
        assertTrue(PortRules.waterCounts(false, 2, 2, true));     // lake in a forest, 2 deep
        assertFalse(PortRules.waterCounts(false, 1, 2, true));    // shallow
        assertFalse(PortRules.waterCounts(false, 5, 2, false));   // switch off: only tagged biomes
    }

    @Test void centreOnOpenWater() {
        assertTrue(PortRules.centreOnOpenWater(true, 3, 0, true));
        assertFalse(PortRules.centreOnOpenWater(true, 2, 0, true));      // too shallow
        assertTrue(PortRules.centreOnOpenWater(false, 4, 1, true));      // land-biome lake meeting T1
        assertFalse(PortRules.centreOnOpenWater(false, 4, 1, false));
        assertFalse(PortRules.centreOnOpenWater(false, 4, 0, true));     // a pond under 4 wide
    }

    @Test void annexLiftsGapOnlyBeyondVillageMaxGap() {
        assertFalse(PortRules.annexNeeded(48, 48));
        assertTrue(PortRules.annexNeeded(49, 48));
        assertEquals(48, PortRules.effectiveMaxGap(30, 48, 224));
        assertEquals(124, PortRules.effectiveMaxGap(100, 48, 224));      // shore + 24 slack
        assertEquals(224, PortRules.effectiveMaxGap(400, 48, 224));      // clamped to annexMaxGap
        assertEquals(64, PortRules.pathMaxGap(false, 64, 224));
        assertEquals(224, PortRules.pathMaxGap(true, 64, 224));
    }

    @Test void dockPieceNamesAndBoxEnds() {
        assertTrue(PortRules.WATER_WALK.matcher("joshie:village_ocean/boardwalk_long").find());
        assertTrue(PortRules.WATER_WALK.matcher("mr_tidal_towns:houses/dock_end").find());
        assertFalse(PortRules.WATER_WALK.matcher("minecraft:village/plains/houses/plains_small_house_1").find());
        var ends = PortRules.boxEnds(0, 5, 20, 7);      // long along x
        assertArrayEquals(new int[]{-1, 6}, ends.get(0));
        assertArrayEquals(new int[]{21, 6}, ends.get(1));
        var zs = PortRules.boxEnds(3, 0, 5, 30);        // long along z
        assertArrayEquals(new int[]{4, -1}, zs.get(0));
        assertArrayEquals(new int[]{4, 31}, zs.get(1));
    }

    @Test void waterVillageBerthsAlwaysIncludeFallbackRing() {
        var b = WaterVillageDressing.berths(java.util.List.of(), new net.minecraft.core.BlockPos(100, 70, 200), 63);
        assertEquals(1 + 12, b.size());
        assertTrue(b.stream().allMatch(p -> p.getY() == 63));
    }
}
