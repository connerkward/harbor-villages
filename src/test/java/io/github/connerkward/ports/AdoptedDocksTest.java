package io.github.connerkward.ports;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Which adopted harbours get a dock of ports' own: bare villages yes, harbour towns from other mods and villages with harbour pieces no. */
class AdoptedDocksTest {
    static final List<String> PLAINS = List.of(
            "LegacySingle[Left[minecraft:village/plains/town_centers/plains_meeting_point_1]]",
            "LegacySingle[Left[minecraft:village/plains/houses/plains_small_house_3]]",
            "LegacySingle[Left[minecraft:village/plains/streets/straight_02]]",
            "LegacySingle[Left[minecraft:village/plains/houses/plains_fisher_cottage_1]]");

    @Test
    void vanillaVillageGetsADock() {
        assertEquals(AdoptedDocks.Verdict.BUILD, AdoptedDocks.decide("minecraft:village", PLAINS));
    }

    @Test
    void otherModTownsKeepTheirOwnDocks() {
        assertEquals(AdoptedDocks.Verdict.SKIP_FOREIGN_HARBOUR, AdoptedDocks.decide("pirates_n_ships:seafarer_village", List.of()));
        assertEquals(AdoptedDocks.Verdict.SKIP_FOREIGN_HARBOUR, AdoptedDocks.decide("pirates_n_ships:navy_outpost", PLAINS));
    }

    @Test
    void villageWithHarbourPiecesIsSkipped() {
        for (String piece : List.of("Single[Left[ctov:village/beach/docks/dock_1]]", "Single[Left[x:village/harbor/pier_end]]",
                "Single[Left[x:town/Wharf_2]]", "Single[Left[x:town/jetty]]", "Single[Left[x:town/harbour_master]]")) {
            List<String> pieces = new java.util.ArrayList<>(PLAINS);
            pieces.add(piece);
            assertEquals(AdoptedDocks.Verdict.SKIP_HAS_HARBOUR_PIECES, AdoptedDocks.decide("ctov:small/village_beach", pieces), piece);
        }
    }

    @Test
    void ordinaryWordsAreNotHarbours() {
        // "port" alone is not a harbour piece (portal, transport, support); a fisher cottage is not a dock
        assertFalse(AdoptedDocks.hasHarbourPieces(List.of("x:village/support_beam", "x:village/portal_ruin", "minecraft:village/plains/houses/plains_fisher_cottage_1")));
    }

    @Test
    void dockIdIsTierAndStyle() {
        assertEquals("port_t1_plains", AdoptedDocks.dockId(1, "plains"));
        assertEquals("port_t3_desert_ruined", AdoptedDocks.dockId(3, "desert_ruined"));
        assertEquals("port_t1_plains", AdoptedDocks.dockId(0, "plains"));
        assertEquals("port_t3_plains", AdoptedDocks.dockId(9, "plains"));
    }

    @Test
    void passDecidesEachAdoptedNodeOnceAndSurvivesSave() {
        PortSavedData d = new PortSavedData();
        var a = new net.minecraft.core.BlockPos(-952, 62, -2304);
        d.nodes.add(new PortSavedData.Node(-627065225275L, "minecraft:village", new net.minecraft.core.BlockPos(-936, 63, -2344), a, a, 1,
                PortsApi.ADOPTED, "minecraft:plains", true));
        d.nodes.add(new PortSavedData.Node(42L, "minecraft:village", a, a, a, 2, "plains", "minecraft:plains", true));
        assertEquals(1, AdoptedDocks.undecided(d).size());
        d.adoptedDocks.add(-627065225275L);
        assertTrue(AdoptedDocks.undecided(d).isEmpty());
        PortSavedData back = PortSavedData.load(d.save(new net.minecraft.nbt.CompoundTag(), null), null);
        assertTrue(back.adoptedDocks.contains(-627065225275L));
        assertTrue(AdoptedDocks.undecided(back).isEmpty());
        assertTrue(AdoptedDocks.recheck(back, -627065225275L));
        assertEquals(1, AdoptedDocks.undecided(back).size());
        assertFalse(AdoptedDocks.recheck(back, 42L));
    }

    @Test
    void builtQuayBlocksAreRecognisedNaturalOnesAreNot() {
        for (String b : List.of("minecraft:stone_bricks", "minecraft:polished_andesite", "minecraft:smooth_stone_slab", "minecraft:cobblestone",
                "minecraft:spruce_planks", "minecraft:oak_fence", "minecraft:stone_brick_wall", "minecraft:spruce_log", "minecraft:stripped_oak_log"))
            assertTrue(AdoptedDocks.quayBlock(b), b);
        for (String b : List.of("minecraft:stone", "minecraft:sand", "minecraft:gravel", "minecraft:dirt", "minecraft:grass_block",
                "minecraft:water", "minecraft:seagrass", "minecraft:kelp_plant", "minecraft:clay", "minecraft:andesite", "minecraft:sandstone"))
            assertFalse(AdoptedDocks.quayBlock(b), b);
    }

    @Test
    void canalTownsAreSkipped() {
        assertEquals(AdoptedDocks.Verdict.SKIP_HAS_HARBOUR_PIECES, AdoptedDocks.decide("tradewind:canal_town", List.of()));
    }
}
