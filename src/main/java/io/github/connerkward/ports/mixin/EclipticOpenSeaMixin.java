package io.github.connerkward.ports.mixin;

import io.github.connerkward.ports.OpenSeaGuard;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.biome.Biome;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Ecliptic Seasons (IceAndSnow = true): its tickPrecipitation freeze wrapper replaces Biome.shouldFreeze, so the Atmospherics
 * and Cold Sweat guards on that method never run. Veto the freeze for open sea here; rivers, lakes and bays still freeze
 * (DECISIONS 2026-12-05 21:48, I4b B). Also vetoes temperate-biome freezing outside the freeze window (DECISIONS 2026-12-06).
 */
@Pseudo
@Mixin(targets = "com.teamtea.eclipticseasons.common.handler.CustomRandomTickHandler", remap = false)
public abstract class EclipticOpenSeaMixin {
    @Inject(method = "checkExtraFreezeCondition", at = @At("HEAD"), cancellable = true, remap = false)
    private static void ports$seaStaysOpen(ServerLevel level, Holder<Biome> biome, BlockPos water, CallbackInfoReturnable<Boolean> cir) {
        if (OpenSeaGuard.isOpenSea(level, biome, water) || io.github.connerkward.ports.TemperateFreeze.vetoEclipticFreeze(level, biome)) cir.setReturnValue(false);
    }
}
