// Conner Ward via Sonnet 5.5 2026
package io.github.connerkward.ports;

import net.minecraft.world.level.levelgen.structure.BoundingBox;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class MineStreetsTest {
    @Test void runsMergeAdjacentColumnsPerRow() {
        int[] cols = {12, 5, 10, 5, 11, 6, 20, 5, 11, 5, 11, 5};
        List<BoundingBox> b = MineStreets.runs(cols, 60, 70);
        assertEquals(3, b.size());
        assertTrue(b.stream().anyMatch(x -> x.minX() == 10 && x.maxX() == 12 && x.minZ() == 5 && x.maxZ() == 5 && x.minY() == 60 && x.maxY() == 70));
        assertTrue(b.stream().anyMatch(x -> x.minX() == 20 && x.maxX() == 20 && x.minZ() == 5));
        assertTrue(b.stream().anyMatch(x -> x.minX() == 11 && x.maxX() == 11 && x.minZ() == 6));
    }

    @Test void negativeCoordinatesSortCorrectly() {
        List<BoundingBox> b = MineStreets.runs(new int[]{-1, -3, -2, -3, 0, -3}, 0, 1);
        assertEquals(1, b.size());
        assertEquals(-2, b.get(0).minX()); assertEquals(0, b.get(0).maxX()); assertEquals(-3, b.get(0).minZ());
    }

    @Test void emptyColumnsGiveNoBoxes() { assertTrue(MineStreets.runs(new int[0], 0, 1).isEmpty()); }

    @Test void mineTownBuildingsPutItInTheVillageTier() {
        assertEquals("village", PortStyle.sizeOf(PortStyle.MINE_TOWN_BUILDINGS));
    }
}
