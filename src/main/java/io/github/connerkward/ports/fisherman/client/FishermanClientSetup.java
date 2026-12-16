package io.github.connerkward.ports.fisherman.client;

import io.github.connerkward.ports.PortsMod;
import io.github.connerkward.ports.fisherman.FishermanEntities;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.EntityRenderersEvent;

/**
 * Registers client-only renderers for the Ambient Fisherman module.
 */
@EventBusSubscriber(modid = PortsMod.MODID, bus = EventBusSubscriber.Bus.MOD, value = Dist.CLIENT)
public final class FishermanClientSetup {

    private FishermanClientSetup() {}

    @SubscribeEvent
    public static void onRegisterRenderers(EntityRenderersEvent.RegisterRenderers event) {
        event.registerEntityRenderer(FishermanEntities.VILLAGER_FISHING_HOOK.get(), VillagerFishingHookRenderer::new);
    }
}
