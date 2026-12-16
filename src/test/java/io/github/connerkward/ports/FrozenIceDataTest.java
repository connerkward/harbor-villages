package io.github.connerkward.ports;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.ChunkPos;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** The record of ice the temperate freeze created: position packing and the save/load round trip. */
class FrozenIceDataTest {
    @Test void packRoundTripsNegativeChunksAndHeights() {
        for (BlockPos p : new BlockPos[]{new BlockPos(-1, -64, -1), new BlockPos(511, 62, -289), new BlockPos(-1000, 319, 777), new BlockPos(0, 0, 0)}) {
            assertEquals(p, FrozenIceData.unpack(new ChunkPos(p), FrozenIceData.pack(p)), p.toShortString());
        }
    }

    @Test void saveLoadKeepsEveryPosition() {
        FrozenIceData d = new FrozenIceData();
        BlockPos a = new BlockPos(440, 62, -296), b = new BlockPos(441, 62, -296), c = new BlockPos(-20, 63, 5);
        d.add(a); d.add(b); d.add(c); d.add(a);   // duplicate is one entry
        assertEquals(3, d.size());
        FrozenIceData back = FrozenIceData.load(d.save(new CompoundTag(), null), null);
        assertEquals(3, back.size());
        assertTrue(back.chunks().get(ChunkPos.asLong(a)).contains(FrozenIceData.pack(a)));
        assertTrue(back.chunks().get(ChunkPos.asLong(c)).contains(FrozenIceData.pack(c)));
    }
}
