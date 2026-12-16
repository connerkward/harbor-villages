package io.github.connerkward.ports;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.material.FluidState;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.event.entity.EntityLeaveLevelEvent;

import java.util.function.Predicate;

/**
 * A Small Ships cog moored at the spawn harbour's berth (DECISIONS 2026-12-06 M3: "a small multiplayer ship is moored at
 * spawn"), so a new player can take a SEA contract without building a ship first (contract-loop D3). The cog is Small
 * Ships' smallest ship with crate slots: 3 seats (helm + 2) and 6 deck slots for contract crates.
 *
 * <p>Placed once, after the spawn harbour's sea route and board exist, on open water next to the port's water anchor.
 * Its uuid is saved in {@code data/ports_spawn_harbour}, so a restart never adds a second one. If the ship is destroyed
 * or sinks (its entity is killed or discarded), a new one is moored {@code spawnHarbourShipRespawnMinutes} later. A ship
 * sailed away and left somewhere still exists, so it is not replaced: one harbour ship at a time, and no free ship each
 * time someone sails off.
 */
final class SpawnHarbourShip {
    private SpawnHarbourShip() {}

    static final String SHIP = "smallships:cog";
    /** Open water needed around the mooring: a square of 2 * CLEAR + 1 water cells with air above (a cog is about 3 x 7). */
    static final int CLEAR = 3, SEARCH = 32;

    enum Step { DONE, WAIT, LOADING }

    /** Called every 100 ticks once the board is placed. */
    static Step step(ServerLevel level, SpawnHarbour.State st, PortSavedData.Node port, Predicate<BlockPos> loaded) {
        if (!PortsConfig.SPAWN_HARBOUR_SHIP.get() || !ModList.get().isLoaded("smallships") || port == null || st.shipGaveUp) return Step.DONE;
        if (st.ship != null && st.shipGoneAt < 0) return Step.DONE; // moored, or sailed away: either way it still exists
        if (st.ship != null) {
            int min = PortsConfig.SPAWN_HARBOUR_SHIP_RESPAWN_MINUTES.get();
            if (min <= 0) return Step.DONE;
            if (level.getGameTime() - st.shipGoneAt < min * 1200L) return Step.WAIT;
        }
        BlockPos anchor = port.waterAnchor();
        int sea = level.getSeaLevel();
        BlockPos spot = null;
        search:
        for (int r = 0; r <= SEARCH; r++) {
            for (int dx = -r; dx <= r; dx++) {
                for (int dz = -r; dz <= r; dz++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != r) continue;
                    int x = anchor.getX() + dx, z = anchor.getZ() + dz;
                    for (int cx = -CLEAR; cx <= CLEAR; cx += CLEAR)
                        for (int cz = -CLEAR; cz <= CLEAR; cz += CLEAR)
                            if (!loaded.test(new BlockPos(x + cx, sea, z + cz))) return Step.LOADING;
                    if (open(level, x, z, sea)) { spot = new BlockPos(x, sea - 1, z); break search; }
                }
            }
        }
        if (spot == null) {
            st.shipGaveUp = true;
            st.setDirty();
            SpawnHarbour.LOG.warn("[ports] spawn harbour: no open water for a ship within {} of the berth {}", SEARCH, anchor.toShortString());
            return Step.DONE;
        }
        EntityType<?> type = EntityType.byString(SHIP).orElse(null);
        Entity ship = type == null ? null : type.create(level);
        if (ship == null) {
            st.shipGaveUp = true;
            st.setDirty();
            SpawnHarbour.LOG.warn("[ports] spawn harbour: {} is not a known entity; no ship moored", SHIP);
            return Step.DONE;
        }
        // bow out to sea: from the village through the berth
        double vx = anchor.getX() - port.village().getX(), vz = anchor.getZ() - port.village().getZ();
        float yaw = (vx == 0 && vz == 0) ? 0f : (float) Math.toDegrees(Math.atan2(-vx, vz));
        ship.moveTo(spot.getX() + 0.5, sea - 0.4, spot.getZ() + 0.5, yaw, 0f);
        if (!level.addFreshEntity(ship)) {
            SpawnHarbour.LOG.warn("[ports] spawn harbour: the {} at {} was not added; retrying", SHIP, spot.toShortString());
            return Step.WAIT;
        }
        boolean again = st.ship != null;
        st.ship = ship.getUUID();
        st.shipAt = spot;
        st.shipGoneAt = -1;
        st.shipsMoored++;
        st.setDirty();
        SpawnHarbour.LOG.info("[ports] spawn harbour: {} {} moored at {} ({} blocks from the berth {}){}", SHIP, ship.getUUID(),
                spot.toShortString(), Math.round(Math.sqrt(spot.distSqr(anchor.atY(spot.getY())))), anchor.toShortString(),
                again ? ", replacing the one that was destroyed" : "");
        return Step.DONE;
    }

    /** Water source on the surface row of every cell within {@link #CLEAR}, two blocks deep in the middle, air above. */
    static boolean open(ServerLevel level, int x, int z, int sea) {
        for (int dx = -CLEAR; dx <= CLEAR; dx++) {
            for (int dz = -CLEAR; dz <= CLEAR; dz++) {
                BlockPos p = new BlockPos(x + dx, sea - 1, z + dz);
                FluidState f = level.getFluidState(p);
                if (!f.is(FluidTags.WATER) || !f.isSource()) return false;
                if (!level.getBlockState(p.above()).isAir() || !level.getBlockState(p.above(2)).isAir()) return false;
            }
        }
        return level.getFluidState(new BlockPos(x, sea - 2, z)).is(FluidTags.WATER);
    }

    /** The moored ship's entity was killed or discarded (destroyed, or sunk): note when, so a new one is moored later. */
    static void onLeave(EntityLeaveLevelEvent e) {
        if (!(e.getLevel() instanceof ServerLevel level) || level.dimension() != Level.OVERWORLD) return;
        Entity ent = e.getEntity();
        Entity.RemovalReason why = ent.getRemovalReason();
        if (why != Entity.RemovalReason.KILLED && why != Entity.RemovalReason.DISCARDED) return;
        SpawnHarbour.State st = SpawnHarbour.State.get(level);
        if (st.ship == null || !st.ship.equals(ent.getUUID()) || st.shipGoneAt >= 0) return;
        st.shipGoneAt = level.getGameTime();
        st.setDirty();
        SpawnHarbour.wakeShip();
        SpawnHarbour.LOG.info("[ports] spawn harbour: its ship {} is gone ({} at {}); a new one is moored in {} min", ent.getUUID(), why,
                ent.blockPosition().toShortString(), PortsConfig.SPAWN_HARBOUR_SHIP_RESPAWN_MINUTES.get());
    }
}
