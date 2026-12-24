package io.github.connerkward.ports;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ChunkPos;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/** MM-384: each round of the spawn harbour search goes on to village candidates no earlier round took. */
class SpawnCandidatesTest {
    private static final BlockPos CENTRE = new BlockPos(0, 63, 0);
    private static final List<BlockPos> ALL = List.of(new BlockPos(500, 63, 0), new BlockPos(-104, 63, 8), new BlockPos(8, 63, 300), new BlockPos(-900, 63, -900));

    @Test void nearestFirst() {
        assertEquals(List.of(ALL.get(1), ALL.get(2), ALL.get(0), ALL.get(3)), PortsMod.nearestUntried(ALL, CENTRE, Set.of()));
    }

    @Test void aSecondRoundSkipsTheFirst() {
        Set<Long> tried = new HashSet<>();
        for (BlockPos p : PortsMod.nearestUntried(ALL, CENTRE, tried).subList(0, 2)) tried.add(ChunkPos.asLong(p));
        assertEquals(List.of(ALL.get(0), ALL.get(3)), PortsMod.nearestUntried(ALL, CENTRE, tried));
    }

    private static PortSavedData.Node node(String structure, int x, int z) {
        BlockPos p = new BlockPos(x, 63, z);
        return new PortSavedData.Node(ChunkPos.asLong(p), structure, p, p, p, 1, "", "", true);
    }

    @Test void theBoardGoesToAVillageNotABareLanding() {
        PortSavedData.Node landing = node(SpawnFlood.LANDING, 631, 110), port = node("minecraft:village_plains", 673, 408), nearer = node("minecraft:village_plains", 200, 0);
        assertTrue(SpawnHarbour.betterSpawnPort(port, landing, CENTRE));
        assertFalse(SpawnHarbour.betterSpawnPort(landing, port, CENTRE));
        assertTrue(SpawnHarbour.betterSpawnPort(nearer, port, CENTRE));
        assertFalse(SpawnHarbour.betterSpawnPort(port, nearer, CENTRE));
    }
}
