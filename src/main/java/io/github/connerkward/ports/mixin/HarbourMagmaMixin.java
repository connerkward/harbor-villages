// Conner Ward via Opus 5.6 2026
package io.github.connerkward.ports.mixin;

import io.github.connerkward.ports.TownTreeShield;
import net.minecraft.world.level.levelgen.feature.FeaturePlaceContext;
import net.minecraft.world.level.levelgen.feature.UnderwaterMagmaFeature;
import net.minecraft.world.level.levelgen.feature.configurations.UnderwaterMagmaConfiguration;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** MM-556: no magma (and so no bubble columns) on a port town's dug harbour bed ({@link TownTreeShield#dugBed}). Everywhere else magma stays vanilla. */
@Mixin(UnderwaterMagmaFeature.class)
public abstract class HarbourMagmaMixin {
    @Inject(method = "place", at = @At("HEAD"), cancellable = true, remap = false, require = 1)
    private void ports$harbourBed(FeaturePlaceContext<UnderwaterMagmaConfiguration> ctx, CallbackInfoReturnable<Boolean> cir) {
        if (TownTreeShield.dugBed(ctx.level(), ctx.origin().getX(), ctx.origin().getZ())) cir.setReturnValue(false);
    }
}
