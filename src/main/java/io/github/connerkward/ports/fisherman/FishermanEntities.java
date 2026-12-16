package io.github.connerkward.ports.fisherman;

import io.github.connerkward.ports.PortsMod;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredRegister;

/**
 * Registers the lightweight ambient fishing bobber entity used by fisherman villagers.
 */
public final class FishermanEntities {

    public static final DeferredRegister<EntityType<?>> ENTITY_TYPES =
            DeferredRegister.create(Registries.ENTITY_TYPE, PortsMod.MODID);

    public static final DeferredHolder<EntityType<?>, EntityType<VillagerFishingHook>> VILLAGER_FISHING_HOOK =
            ENTITY_TYPES.register("villager_fishing_hook", () ->
                    EntityType.Builder.<VillagerFishingHook>of(VillagerFishingHook::new, MobCategory.MISC)
                            .noSummon()
                            .noSave()
                            .sized(0.25F, 0.25F)
                            .clientTrackingRange(4)
                            .updateInterval(5)
                            .build("villager_fishing_hook"));

    private FishermanEntities() {}

    public static void register(IEventBus modBus) {
        ENTITY_TYPES.register(modBus);
    }
}
