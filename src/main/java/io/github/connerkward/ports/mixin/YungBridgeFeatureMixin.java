package io.github.connerkward.ports.mixin;

import io.github.connerkward.ports.BridgeGate;
import net.minecraft.world.level.levelgen.feature.FeaturePlaceContext;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** YUNG's Bridges: gate each bridge before it is placed. Absent mod -> @Pseudo target missing, mixin silently skipped. */
@Pseudo
@Mixin(targets = "com.yungnickyoung.minecraft.yungsbridges.world.feature.BridgeFeature", remap = false)
public abstract class YungBridgeFeatureMixin {
    // NeoForge 1.21.1 runs on Mojang names: Feature#place.
    @Inject(method = "place", at = @At("HEAD"), cancellable = true, remap = false)
    private void ports$gate(FeaturePlaceContext<?> ctx, CallbackInfoReturnable<Boolean> cir) {
        Boolean r = BridgeGate.yung(ctx);
        if (r != null) cir.setReturnValue(r);
    }
}
