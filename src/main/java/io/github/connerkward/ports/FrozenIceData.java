package io.github.connerkward.ports;

import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.saveddata.SavedData;

/**
 * The ice {@link TemperateFreeze} created (per chunk, packed local positions), so only that ice is thawed later: never packed
 * or blue ice, never player-placed ice on land. Entries are dropped when the block is no longer ice.
 */
public class FrozenIceData extends SavedData {
    public static final String NAME = "tradewind_harbors_temperate_ice";
    public static final SavedData.Factory<FrozenIceData> FACTORY = new SavedData.Factory<>(FrozenIceData::new, FrozenIceData::load, null);
    private static final int Y_BIAS = 64;

    private final Long2ObjectOpenHashMap<IntOpenHashSet> chunks = new Long2ObjectOpenHashMap<>();

    public static FrozenIceData get(ServerLevel level) {
        return PortsMod.savedData(level, FACTORY, NAME, "ports_temperate_ice");
    }

    static int pack(BlockPos p) {
        return ((p.getY() + Y_BIAS) << 8) | ((p.getZ() & 15) << 4) | (p.getX() & 15);
    }

    static BlockPos unpack(ChunkPos cp, int v) {
        return new BlockPos(cp.getMinBlockX() + (v & 15), (v >>> 8) - Y_BIAS, cp.getMinBlockZ() + ((v >> 4) & 15));
    }

    public void add(BlockPos p) {
        chunks.computeIfAbsent(ChunkPos.asLong(p), k -> new IntOpenHashSet()).add(pack(p));
        setDirty();
    }

    Long2ObjectMap<IntOpenHashSet> chunks() { return chunks; }

    boolean isEmpty() { return chunks.isEmpty(); }

    int size() {
        int n = 0;
        for (IntOpenHashSet s : chunks.values()) n += s.size();
        return n;
    }

    public static FrozenIceData load(CompoundTag tag, HolderLookup.Provider registries) {
        FrozenIceData d = new FrozenIceData();
        for (Tag t : tag.getList("chunks", Tag.TAG_COMPOUND)) {
            CompoundTag c = (CompoundTag) t;
            d.chunks.put(c.getLong("c"), new IntOpenHashSet(c.getIntArray("p")));
        }
        return d;
    }

    @Override
    public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        ListTag list = new ListTag();
        for (Long2ObjectMap.Entry<IntOpenHashSet> e : chunks.long2ObjectEntrySet()) {
            if (e.getValue().isEmpty()) continue;
            CompoundTag c = new CompoundTag();
            c.putLong("c", e.getLongKey());
            c.putIntArray("p", e.getValue().toIntArray());
            list.add(c);
        }
        tag.put("chunks", list);
        return tag;
    }
}
