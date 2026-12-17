// Conner Ward via Opus 5.5 2026
package io.github.connerkward.ports;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** MM-240: the archipelago plan records which routes it planned, so later starts plan the routes that appeared since. */
class ArchipelagoSavedDataTest {
    private static ArchipelagoPlan.Stop stop(int leg) {
        return new ArchipelagoPlan.Stop(10, -4, 11, -4, true, leg);
    }

    @Test void saveLoadKeepsPlannedRoutesAndStops() {
        ArchipelagoSavedData d = new ArchipelagoSavedData();
        d.plannedRoutes.add("1:2");
        d.plannedRoutes.add("-5:7");
        d.stops.add(stop(0));
        d.stops.add(stop(1));
        ArchipelagoSavedData back = ArchipelagoSavedData.load(d.save(new CompoundTag(), null), null);
        assertEquals(d.plannedRoutes, back.plannedRoutes);
        assertEquals(d.stops, back.stops);
        assertFalse(back.legacyPlanned);
    }

    @Test void legacyEmptyPlanIsPlannedAfresh() {
        CompoundTag old = new CompoundTag();
        old.putBoolean("generated", true);
        old.put("stops", new ListTag());
        ArchipelagoSavedData back = ArchipelagoSavedData.load(old, null);
        assertTrue(back.plannedRoutes.isEmpty());
        assertFalse(back.legacyPlanned, "a fresh world's empty first plan must not block later routes");
    }

    @Test void legacyPlanWithStopsIsKept() {
        ArchipelagoSavedData pre = new ArchipelagoSavedData();
        pre.stops.add(stop(0));
        CompoundTag old = pre.save(new CompoundTag(), null);
        old.remove("plannedRoutes");
        old.putBoolean("generated", true);
        ArchipelagoSavedData back = ArchipelagoSavedData.load(old, null);
        assertTrue(back.legacyPlanned);
        assertEquals(1, back.stops.size());
    }
}
