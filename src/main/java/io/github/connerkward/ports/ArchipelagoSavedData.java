package io.github.connerkward.ports;

import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.saveddata.SavedData;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * {@code ports_archipelago} (overworld): the archipelago stop plan made at world start (MM-188), copied from the
 * {@link PortSavedData} pattern. Stops are kept in absolute 16-block cell coordinates (not mask-relative), so the later
 * placement step can use them without the sampling rectangle. Planned incrementally: each server start plans the WATER
 * routes not yet in {@link #plannedRoutes} (routes appear as ports generate, so a fresh world has none at its first
 * start). No blocks are placed here.
 */
public final class ArchipelagoSavedData extends SavedData {
    public static final String NAME = "tradewind_harbors_archipelago";
    public static final SavedData.Factory<ArchipelagoSavedData> FACTORY =
            new SavedData.Factory<>(ArchipelagoSavedData::new, ArchipelagoSavedData::load, null);

    /**
     * Routes already planned, as {@code fromKey:toKey}; a route is sampled once. Saves from before MM-240 carry only a
     * {@code generated} flag: an empty legacy plan is planned afresh, a legacy plan with stops marks every route then
     * present as planned at the next start (see {@link #legacyPlanned}).
     */
    public final Set<String> plannedRoutes = new LinkedHashSet<>();
    /** Loaded from a pre-MM-240 save that had stops but no route list. Cleared once its routes are recorded. */
    public boolean legacyPlanned;
    public final List<ArchipelagoPlan.Stop> stops = new ArrayList<>();

    public static String routeId(PortSavedData.Route r) {
        return r.fromKey() + ":" + r.toKey();
    }

    public static ArchipelagoSavedData get(ServerLevel level) {
        return PortsMod.savedData(level, FACTORY, NAME, "ports_archipelago");
    }

    @Override
    public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        ListTag planned = new ListTag();
        for (String id : plannedRoutes) planned.add(net.minecraft.nbt.StringTag.valueOf(id));
        tag.put("plannedRoutes", planned);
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
        for (Tag raw : tag.getList("plannedRoutes", Tag.TAG_STRING)) d.plannedRoutes.add(raw.getAsString());
        for (Tag raw : tag.getList("stops", Tag.TAG_COMPOUND)) {
            CompoundTag c = (CompoundTag) raw;
            d.stops.add(new ArchipelagoPlan.Stop(c.getInt("landX"), c.getInt("landZ"),
                    c.getInt("waterX"), c.getInt("waterZ"), c.getBoolean("island"), c.getInt("leg")));
        }
        d.legacyPlanned = tag.getBoolean("generated") && !tag.contains("plannedRoutes") && !d.stops.isEmpty();
        return d;
    }
}
