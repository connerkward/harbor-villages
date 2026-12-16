package io.github.connerkward.ports;

import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SpawnHarbourBerthsTest {
    @Test
    void anchorOriginThenSamplesAlongRouteUpToReach() {
        BlockPos anchor = new BlockPos(0, 62, 0);
        List<BlockPos> line = List.of(new BlockPos(0, 62, 0), new BlockPos(1000, 62, 0));
        List<BlockPos> b = SpawnHarbour.berths(anchor, new BlockPos(100, 62, 100), List.of(line));
        assertEquals(anchor, b.get(0));
        assertEquals(new BlockPos(100, 62, 100), b.get(1));
        // line start duplicates the anchor; samples at 16..192 step 16 = 12 points
        assertEquals(2 + 12, b.size());
        assertEquals(new BlockPos(192, 62, 0), b.get(b.size() - 1));
        for (BlockPos p : b) assertTrue(p.getX() <= SpawnHarbour.BERTH_REACH);
    }

    @Test
    void nullsAndNearDuplicatesAreDropped() {
        BlockPos a = new BlockPos(10, 62, 10);
        List<BlockPos> b = SpawnHarbour.berths(a, new BlockPos(13, 62, 12), List.of());
        assertEquals(List.of(a), b);
        assertEquals(List.of(), SpawnHarbour.berths(null, null, List.of()));
    }

    @Test
    void followsBendsAcrossSegments() {
        List<BlockPos> line = List.of(new BlockPos(0, 62, 0), new BlockPos(20, 62, 0), new BlockPos(20, 62, 100));
        List<BlockPos> b = SpawnHarbour.berths(null, null, List.of(line));
        assertTrue(b.contains(new BlockPos(16, 62, 0)));
        assertTrue(b.contains(new BlockPos(20, 62, 16)));
    }
}
