// Conner Ward via Opus 5.6 2026
package io.github.connerkward.ports.mixin;

import io.github.connerkward.ports.PortsConfig;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.npc.AbstractVillager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** MM-528: Create Atmospherics' waves do not carry villagers, so one that falls off a quay can swim back to it. NaN is the mod's own answer for "no wave here".
 *  SeaContact is the one that pushes swimmers in 2.1.0; EntityWaves holds the same check for the older path (hooking only that one changed nothing in game).
 *  Absent mod: @Pseudo target missing, mixin skipped. */
@Pseudo
@Mixin(targets = {"com.enzonic.aeronauticswinds.ocean.contact.SeaContact", "com.enzonic.aeronauticswinds.ocean.waves.EntityWaves"}, remap = false)
public abstract class VillagerWavesMixin {
    @Inject(method = "surface", at = @At("HEAD"), cancellable = true, remap = false)
    private static void ports$villagersSwim(Entity entity, CallbackInfoReturnable<Double> cir) {
        if (entity instanceof AbstractVillager && PortsConfig.VILLAGERS_SWIM_THROUGH_WAVES.get()) cir.setReturnValue(Double.NaN);
    }
}
