package io.github.connerkward.ports.mixin;

import com.google.common.collect.ImmutableList;
import com.mojang.datafixers.util.Pair;
import io.github.connerkward.ports.fisherman.AmbientFishingBehavior;
import net.minecraft.world.entity.ai.behavior.BehaviorControl;
import net.minecraft.world.entity.ai.behavior.OneShot;
import net.minecraft.world.entity.ai.behavior.RunOne;
import net.minecraft.world.entity.ai.behavior.VillagerGoalPackages;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.npc.VillagerProfession;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Appends {@link AmbientFishingBehavior} to the end of vanilla's {@code WORK} package for
 * {@link VillagerProfession#FISHERMAN} only. Zero brain replacement, zero schedule edits,
 * and native core activities (panic, rest, meet, trading) preempt automatically.
 */
@Mixin(VillagerGoalPackages.class)
public abstract class VillagerGoalPackagesMixin {

    @SuppressWarnings("unchecked")
    @Inject(method = "getWorkPackage", at = @At("RETURN"), cancellable = true)
    private static void ports$appendAmbientFishing(
            VillagerProfession profession,
            float speedModifier,
            CallbackInfoReturnable<ImmutableList<Pair<Integer, ? extends BehaviorControl<? super Villager>>>> cir) {
        if (profession != VillagerProfession.FISHERMAN) {
            return;
        }
        // The standalone Working Fisherman mod owns this behaviour now; never run both.
        if (net.neoforged.fml.ModList.get() != null && net.neoforged.fml.ModList.get().isLoaded("tradewind_working_fisherman")) {
            return;
        }

        ImmutableList<Pair<Integer, ? extends BehaviorControl<? super Villager>>> original = cir.getReturnValue();
        ImmutableList.Builder<Pair<Integer, ? extends BehaviorControl<? super Villager>>> updated = ImmutableList.builder();

        for (Pair<Integer, ? extends BehaviorControl<? super Villager>> entry : original) {
            int priority = entry.getFirst();
            BehaviorControl<? super Villager> raw = entry.getSecond();
            if ((priority == 2 && raw instanceof OneShot) || raw instanceof RunOne) {
                BehaviorControl<Villager> typed = (BehaviorControl<Villager>) raw;
                updated.add(Pair.of(priority, AmbientFishingBehavior.yieldWhileFishing(typed)));
            } else {
                updated.add(entry);
            }
        }

        updated.add(Pair.of(90, new AmbientFishingBehavior()));
        cir.setReturnValue(updated.build());
    }
}
