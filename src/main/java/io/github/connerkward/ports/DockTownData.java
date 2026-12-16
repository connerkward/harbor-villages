package io.github.connerkward.ports;

import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.saveddata.SavedData;

import java.util.ArrayList;
import java.util.List;

/**
 * Dock towns built by {@link DockTown}: the key (start-chunk long of the town centre, the caravan-roads village id scheme), the gate
 * (where a road enters, the inland end of the spine), the direction roads arrive from, and the reserved plot at the inland end that a
 * stable / inn fills. Read by {@link DockTownRoads} (graph registration) and by whatever places the stable.
 */
public final class DockTownData extends SavedData {
    public static final String NAME = "tradewind_harbors_dock_towns";
    public static final SavedData.Factory<DockTownData> FACTORY = new SavedData.Factory<>(DockTownData::new, DockTownData::load, null);

    /** {@code inland} is the compass name (north..) roads arrive from, i.e. away from the water. */
    public record Town(long key, BlockPos centre, BlockPos gate, String inland, BoundingBox plot, BlockPos waterAnchor, String kind, boolean plotFilled) {}

    public final List<Town> towns = new ArrayList<>();

    public static DockTownData get(ServerLevel level) { return PortsMod.savedData(level, FACTORY, NAME, "ports_dock_towns"); }

    static DockTownData load(CompoundTag tag, HolderLookup.Provider r) {
        DockTownData d = new DockTownData();
        for (Tag t : tag.getList("towns", Tag.TAG_COMPOUND)) {
            CompoundTag c = (CompoundTag) t;
            int[] b = c.getIntArray("plot");
            d.towns.add(new Town(c.getLong("key"), BlockPos.of(c.getLong("centre")), BlockPos.of(c.getLong("gate")), c.getString("inland"),
                    new BoundingBox(b[0], b[1], b[2], b[3], b[4], b[5]), BlockPos.of(c.getLong("water")), c.getString("kind"), c.getBoolean("filled")));
        }
        return d;
    }

    @Override
    public CompoundTag save(CompoundTag tag, HolderLookup.Provider r) {
        ListTag l = new ListTag();
        for (Town t : towns) {
            CompoundTag c = new CompoundTag();
            c.putLong("key", t.key());
            c.putLong("centre", t.centre().asLong());
            c.putLong("gate", t.gate().asLong());
            c.putString("inland", t.inland());
            c.putIntArray("plot", new int[]{t.plot().minX(), t.plot().minY(), t.plot().minZ(), t.plot().maxX(), t.plot().maxY(), t.plot().maxZ()});
            c.putLong("water", t.waterAnchor().asLong());
            c.putString("kind", t.kind());
            c.putBoolean("filled", t.plotFilled());
            l.add(c);
        }
        tag.put("towns", l);
        return tag;
    }
}
