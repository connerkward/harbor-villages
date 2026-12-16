package io.github.connerkward.ports.mixin;

import io.github.connerkward.ports.BridgeGate;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.levelgen.structure.Structure;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Abridged: veto a bridge layout right after it is chosen. Returning null from getBridgeData makes Abridged try its next
 * bridge config at the same spot (e.g. a canyon span), so a rejected creek bridge can still become a passable one.
 */
@Pseudo
@Mixin(targets = "dev.worldgen.abridged.worldgen.structure.BridgeStructure", remap = false)
public abstract class AbridgedBridgeStructureMixin {
    @Inject(method = "getBridgeData", at = @At("RETURN"), cancellable = true, remap = false)
    private void ports$gate(Structure.GenerationContext ctx, BlockPos pos, @Coerce Object heightmaps, @Coerce Object config,
                            CallbackInfoReturnable<Object> cir) {
        if (BridgeGate.abridgedRejects(ctx, pos, config, cir.getReturnValue())) cir.setReturnValue(null);
    }
}
