// Conner Ward via Opus 5.6 2026
package io.github.connerkward.ports;

import static org.junit.jupiter.api.Assertions.*;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import org.junit.jupiter.api.Test;

/** Conner 2026-12-23: "for now lets remove the cranes, they interfere with the ships". */
class CranesTest {
    record B(BlockPos p, String name) { }

    static List<B> blocks(String file) throws Exception {
        try (InputStream in = CranesTest.class.getResourceAsStream("/data/tradewind_harbor_villages/structure/" + file + ".nbt")) {
            CompoundTag t = NbtIo.readCompressed(in, NbtAccounter.unlimitedHeap());
            ListTag pal = t.getList("palette", 10), bl = t.getList("blocks", 10);
            List<B> out = new ArrayList<>();
            for (int i = 0; i < bl.size(); i++) {
                ListTag q = bl.getCompound(i).getList("pos", 3);
                out.add(new B(new BlockPos(q.getInt(0), q.getInt(1), q.getInt(2)), pal.getCompound(bl.getCompound(i).getInt("state")).getString("Name")));
            }
            return out;
        }
    }

    static String file(String id) { return id.startsWith("port_") ? id : "harbour/" + id; }

    /** No chain is left in any dock, quay or port template, and nothing but crane parts is taken. */
    @Test void boxesCoverEveryCraneAndNothingElse() throws Exception {
        for (String id : List.of("dock_t1", "dock_t2", "dock_t3", "quay_t1", "quay_t2", "quay_t3", "port_t1_plains", "port_t2_plains", "port_t3_plains",
                "port_t1_plains_ruined", "port_t2_plains_ruined", "port_t3_plains_ruined")) {
            Set<String> taken = new TreeSet<>();
            int n = 0;
            for (B b : blocks(file(id))) {
                if (Cranes.isCrane(id, b.p())) { if (!b.name().equals("minecraft:air")) { taken.add(b.name()); n++; } }
                else assertNotEquals("minecraft:chain", b.name(), id + " keeps a crane chain at " + b.p());
            }
            assertEquals(Cranes.BOXES.containsKey(id), n >= 12, id + ": " + n + " crane blocks");
            assertTrue(Set.of("minecraft:oak_log", "minecraft:chain", "minecraft:barrel", "minecraft:oak_stairs", "minecraft:oak_slab", "minecraft:oak_fence", "minecraft:lantern",
                    "minecraft:cobblestone").containsAll(taken), id + " takes " + taken);
        }
    }

    /** Nothing left standing on, or hanging from, a crane that is gone. */
    @Test void nothingFloatsWhereTheCraneWas() throws Exception {
        for (String id : Cranes.BOXES.keySet()) {
            Set<BlockPos> left = new java.util.HashSet<>();
            for (B b : blocks(file(id))) if (!b.name().equals("minecraft:air") && !Cranes.isCrane(id, b.p())) left.add(b.p());
            for (B b : blocks(file(id))) {
                if (!Cranes.isCrane(id, b.p()) || b.name().equals("minecraft:air")) continue;
                for (var d : net.minecraft.core.Direction.values()) {
                    BlockPos q = b.p().relative(d);
                    if (!left.contains(q) || d == net.minecraft.core.Direction.DOWN) continue;
                    assertTrue(left.contains(q.below()) || q.getY() <= 3, id + ": " + q + " hung on the crane");
                }
            }
        }
    }

    @Test void riverPlanLosesOnlyItsCranes() {
        var all = RiverQuay.plan(0, 60, 7, 65, 64, RiverQuay.berths(0, 60, true), RiverQuay.Style.STONE, true);
        var some = new ArrayList<>(all);
        Cranes.strip(some);
        assertTrue(all.size() > some.size(), "there were cranes");
        assertEquals(all.stream().filter(q -> q.kind() < RiverQuay.CRANE_POST || q.kind() > RiverQuay.CRANE_HOOK).toList(), some);
    }
}
