package io.github.connerkward.ports;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ChunkPos;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class SpawnFloodTest {
    /** A 3-deep channel 10 wide (z 0..9) from x 0 to x 255; everything else dry. */
    static Map<Long, byte[]> channel() {
        Map<Long, byte[]> cols = new HashMap<>();
        for (int cx = 0; cx < 16; cx++) {
            byte[] c = new byte[256];
            for (int x = 0; x < 16; x++) for (int z = 0; z < 10; z++) c[z * 16 + x] = 3;
            cols.put(ChunkPos.asLong(cx, 0), c);
        }
        return cols;
    }

    @Test
    void nearestWaterFindsClosestDeepCellWithinRadius() {
        Map<Long, byte[]> cols = channel();
        assertEquals(new BlockPos(100, 0, 9), SpawnFlood.nearestWater(cols, new BlockPos(100, 70, 40), 64));
        assertNull(SpawnFlood.nearestWater(cols, new BlockPos(100, 70, 200), 64));
    }

    @Test
    void corridorAlongTheChannelMeasuresClassOne() {
        Map<Long, byte[]> cols = channel();
        List<BlockPos> line = RouteVerifier.bestCorridor(cols, new BlockPos(5, 62, 4), new BlockPos(250, 62, 4), 63);
        assertNotNull(line);
        assertEquals(1, RouteVerifier.measure(line, cols, 63).cls());
        // a gap of land cuts it
        cols.get(ChunkPos.asLong(8, 0))[0] = 0;
        for (int z = 0; z < 10; z++) cols.get(ChunkPos.asLong(8, 0))[z * 16 + 3] = 0;
        assertNull(RouteVerifier.bestCorridor(cols, new BlockPos(5, 62, 4), new BlockPos(250, 62, 4), 63));
    }
}
