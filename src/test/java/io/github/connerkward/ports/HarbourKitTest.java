package io.github.connerkward.ports;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class HarbourKitTest {
    @Test
    void sidecarHasEveryPieceAndDock() {
        for (String id : List.of("fish_market", "net_loft", "warehouse", "tavern", "chandlery", "harbourmaster", "customs_house", "boathouse",
                "cottage", "house_tall", "house_wide", "market_square")) {
            HarbourKit.Piece p = HarbourKit.piece(id);
            assertNotNull(p, id);
            // the body lies inside the template, the door cell is just outside the body
            assertTrue(p.bx() >= 0 && p.bz() >= 0 && p.bx() + p.bw() <= p.sx() && p.bz() + p.bd() <= p.sz(), id);
            boolean outside = p.doorX() < p.bx() || p.doorX() >= p.bx() + p.bw() || p.doorZ() < p.bz() || p.doorZ() >= p.bz() + p.bd();
            assertTrue(outside, id + " door cell must be outside the body");
        }
        for (int t = 1; t <= 3; t++) assertNotNull(HarbourKit.dock(t));
        assertEquals(7, HarbourKit.dock(2).shoreZ());
        assertFalse(HarbourKit.dock(3).stonePilings().isEmpty());
    }

    @Test
    void buildingsPerTier() {
        assertEquals(2, HarbourQuarter.buildings(1, 7).size());
        assertEquals(4, HarbourQuarter.buildings(2, 7).size());
        List<String> t3 = HarbourQuarter.buildings(3, 7);
        assertEquals(6, t3.size());
        assertTrue(t3.contains("harbourmaster") || t3.contains("customs_house"));
        assertEquals(HarbourQuarter.buildings(3, 7), HarbourQuarter.buildings(3, 7));
    }

    @Test
    void townFacesPointTheFrontWhereTheLayoutExpects() {
        int[][] want = {{0, 1}, {1, 0}, {0, -1}, {-1, 0}};
        for (int f = 0; f < 4; f++) {
            BlockPos d = StructureTemplate.transform(new BlockPos(0, 0, 1), Mirror.NONE, PortTown.inner(f), BlockPos.ZERO);
            assertEquals(want[f][0], d.getX(), "face " + f);
            assertEquals(want[f][1], d.getZ(), "face " + f);
        }
    }
}
