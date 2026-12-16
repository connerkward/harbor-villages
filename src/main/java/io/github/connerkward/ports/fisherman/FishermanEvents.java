package io.github.connerkward.ports.fisherman;

import net.minecraft.world.entity.npc.Villager;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.bus.api.SubscribeEvent;

/**
 * Safety cleanup hooks for Ambient Fisherman: restores a fisherman's held item if a chunk
 * unloaded or the server stopped mid-cast while a temporary fishing rod was equipped.
 */
public final class FishermanEvents {

    @SubscribeEvent
    public void onEntityJoinLevel(EntityJoinLevelEvent event) {
        if (event.getLevel().isClientSide()) return;
        if (event.getEntity() instanceof Villager villager && !AmbientFishingBehavior.isActivelyFishing(villager)) {
            AmbientFishingBehavior.restoreMainhand(villager);
        }
    }
}
