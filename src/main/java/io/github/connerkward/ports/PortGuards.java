package io.github.connerkward.ports;

import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.MobSpawnType;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import net.neoforged.fml.ModList;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Guard Villagers staffs a village only through its own jigsaw hook, which never sees a port (ports are NBT templates placed
 * by {@link PortManager#place}). So a placed port spawns the guards itself: same entity, same {@code finalizeSpawn} call
 * with {@link MobSpawnType#STRUCTURE} (that call fills the guard's gear from the mod's loot table), count scaled by size (see docs/specs/guard-scaling.md).
 * Soft dependency: no compile-time reference, inert unless {@code guardvillagers} is loaded.
 */
final class PortGuards {
    private static final Logger LOG = LoggerFactory.getLogger("ports");
    private static final ResourceLocation GUARD = ResourceLocation.fromNamespaceAndPath("guardvillagers", "guard");

    /** Spawns guards on the port's land head. Ruined ports (abandoned villages) get none. Returns the number spawned. */
    static int spawn(ServerLevel level, String id, JsonObject sc, BlockPos origin, Rotation rot) {
        if (!PortsConfig.PORT_GUARDS_ENABLED.get() || id.endsWith("_ruined") || !ModList.get().isLoaded("guardvillagers")) return 0;
        EntityType<?> type = BuiltInRegistries.ENTITY_TYPE.getOptional(GUARD).orElse(null);
        if (type == null) return 0;
        BlockPos lp = StructureTemplate.transform(new BlockPos(sc.getAsJsonArray("size").get(0).getAsInt() / 2, 0,
                sc.get("shoreZ").getAsInt()), Mirror.NONE, rot, BlockPos.ZERO).offset(origin);
        int sx = sc.getAsJsonArray("size").get(0).getAsInt(), sz = sc.getAsJsonArray("size").get(2).getAsInt();
        double pieces = (double) sx * sz / PortsConfig.PORT_AREA_PER_PIECE.get();
        int min = PortsConfig.PORT_MIN_GUARDS.get(), max = Math.max(min, PortsConfig.PORT_MAX_GUARDS.get());
        int n = (int) Math.max(min, Math.min(max, Math.round(pieces / PortsConfig.PORT_PIECES_PER_GUARD.get())));
        int spawned = 0, muskets = 0;
        // Musket Mod soft dependency: a port is a harbour, so a good share of its guards carry one, but never all (the
        // sword / crossbow gear from the mod's loot table stays on the rest).
        var musket = BuiltInRegistries.ITEM.getOptional(ResourceLocation.fromNamespaceAndPath("musketmod", "musket")).orElse(null);
        int maxMuskets = Math.max(0, n - 2);
        for (int i = 0; i < n; i++) {
            int x = lp.getX() + (i % 3) - 1, z = lp.getZ() + (i / 3) % 3 - 1;
            BlockPos pos = new BlockPos(x, level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z), z);
            Entity e = type.create(level);
            if (!(e instanceof Mob guard)) continue;
            guard.moveTo(pos, 0f, 0f);
            guard.finalizeSpawn(level, level.getCurrentDifficultyAt(pos), MobSpawnType.STRUCTURE, null);
            if (musket != null && muskets < maxMuskets && level.random.nextDouble() < PortsConfig.PORT_GUARD_MUSKET_CHANCE.get()) {
                guard.setItemSlot(net.minecraft.world.entity.EquipmentSlot.MAINHAND, new net.minecraft.world.item.ItemStack(musket));
                guard.addTag("musket_rain_musket"); // Guard Villagers re-equips from its loot table on the first tick; musketmod-rainmisfire re-applies the musket for this tag
                muskets++;
            }
            level.addFreshEntityWithPassengers(guard);
            spawned++;
        }
        LOG.info("[ports] {} guards ({} with a musket) spawned at port {} near {}", spawned, muskets, id, lp.toShortString());
        return spawned;
    }

    private PortGuards() {}
}
