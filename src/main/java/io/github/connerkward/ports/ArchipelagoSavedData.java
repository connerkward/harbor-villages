package io.github.connerkward.ports;

import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.saveddata.SavedData;

import java.util.ArrayList;
import java.util.List;

/**
 * {@code ports_archipelago} (overworld): the archipelago stop plan made at world start (MM-188), copied from the
 * {@link PortSavedData} pattern. Stops are kept in absolute 16-block cell coordinates (not mask-relative), so the later
 * placement step can use them without the sampling rectangle. Written once per world; no blocks are placed here.
 */
public final class ArchipelagoSavedData extends SavedData {
    public static final String NAME = "tradewind_harbors_archipelago";
    public static final SavedData.Factory<ArchipelagoSavedData> FACTORY =
            new SavedData.Factory<>(ArchipelagoSavedData::new, ArchipelagoSavedData::load, null);

    /** True once the plan was made (even with no routes or no stops), so a later start does not resample. */
    public boolean generated;
    public final List<ArchipelagoPlan.Stop> stops = new ArrayList<>();

    public static ArchipelagoSavedData get(ServerLevel level) {
        return PortsMod.savedData(level, FACTORY, NAME, "ports_archipelago");
    }

    @Override
    public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        tag.putBoolean("generated", generated);
        ListTag list = new ListTag();
        for (ArchipelagoPlan.Stop s : stops) {
            CompoundTag c = new CompoundTag();
            c.putInt("landX", s.landX());
            c.putInt("landZ", s.landZ());
            c.putInt("waterX", s.waterX());
            c.putInt("waterZ", s.waterZ());
            c.putBoolean("island", s.island());
            c.putInt("leg", s.leg());
            list.add(c);
        }
        tag.put("stops", list);
        return tag;
    }

    public static ArchipelagoSavedData load(CompoundTag tag, HolderLookup.Provider registries) {
        ArchipelagoSavedData d = new ArchipelagoSavedData();
        d.generated = tag.getBoolean("generated");
        for (Tag raw : tag.getList("stops", Tag.TAG_COMPOUND)) {
            CompoundTag c = (CompoundTag) raw;
            d.stops.add(new ArchipelagoPlan.Stop(c.getInt("landX"), c.getInt("landZ"),
                    c.getInt("waterX"), c.getInt("waterZ"), c.getBoolean("island"), c.getInt("leg")));
        }
        return d;
    }
}
