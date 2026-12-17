// Conner Ward via Opus 5.5 2026
package io.github.connerkward.ports.mixin;

import io.github.connerkward.ports.TownTreeShield;
import net.minecraft.world.level.levelgen.feature.FeaturePlaceContext;
import net.minecraft.world.level.levelgen.feature.TreeFeature;
import net.minecraft.world.level.levelgen.feature.configurations.TreeConfiguration;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Walkability fix 2026-12-16: no tree over a port town's streets ({@link TownTreeShield}). */
@Mixin(TreeFeature.class)
public abstract class TreeTownShieldMixin {
    @Inject(method = "place", at = @At("HEAD"), cancellable = true, remap = false, require = 1)
    private void ports$streetShield(FeaturePlaceContext<TreeConfiguration> ctx, CallbackInfoReturnable<Boolean> cir) {
        if (TownTreeShield.blocks(ctx.level(), ctx.origin().getX(), ctx.origin().getZ())) cir.setReturnValue(false);
    }
}
