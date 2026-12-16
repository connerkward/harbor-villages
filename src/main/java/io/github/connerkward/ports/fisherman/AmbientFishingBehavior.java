package io.github.connerkward.ports.fisherman;

import com.google.common.collect.ImmutableMap;
import io.github.connerkward.ports.PortSavedData;
import io.github.connerkward.ports.PortsConfig;
import net.minecraft.core.BlockPos;
import net.minecraft.core.GlobalPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.Container;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.ai.Brain;
import net.minecraft.world.entity.ai.behavior.Behavior;
import net.minecraft.world.entity.ai.behavior.BehaviorControl;
import net.minecraft.world.entity.ai.behavior.BehaviorUtils;
import net.minecraft.world.entity.ai.behavior.BlockPosTracker;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.memory.MemoryStatus;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.npc.VillagerProfession;
import net.minecraft.world.entity.schedule.Activity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.entity.BarrelBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.storage.loot.BuiltInLootTables;
import net.minecraft.world.level.storage.loot.LootParams;
import net.minecraft.world.level.storage.loot.LootTable;
import net.minecraft.world.level.storage.loot.parameters.LootContextParamSets;
import net.minecraft.world.level.storage.loot.parameters.LootContextParams;
import net.minecraft.world.phys.Vec3;

import javax.annotation.Nullable;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Brain-native ambient fishing task for vanilla {@link VillagerProfession#FISHERMAN} during {@link Activity#WORK}.
 *
 * <p>Sits at the end of the work task list, leaves Recruits and Living Villages completely untouched,
 * and deposits catches only into the villager's own workstation barrel (never voided or rerouted).
 */
public class AmbientFishingBehavior extends Behavior<Villager> {

    private enum Phase {
        WALK_TO_SHORE,
        FISHING,
        WALK_TO_BARREL
    }

    private static final int MAX_TRIP_DURATION_TICKS = 4800;
    private static final int STUCK_CHECK_INTERVAL = 20;
    private static final int MAX_STUCK_TICKS = 160;
    private static final int MAX_DEPOSIT_WALK_TICKS = 1200;
    private static final float WALK_SPEED = 0.5F;

    private static final Set<UUID> ACTIVELY_FISHING = ConcurrentHashMap.newKeySet();

    private Phase phase = Phase.WALK_TO_SHORE;
    @Nullable
    private BlockPos barrelPos;
    @Nullable
    private FishermanLogic.ShoreSpot targetShore;
    @Nullable
    private UUID activeHookUuid;
    private int waitTicksRemaining;
    private int stuckTicks;
    private int depositWalkTicks;
    private double lastCheckDistSq = Double.MAX_VALUE;
    private int consecutivePathFails;
    private long nextEligibleGameTime;

    public AmbientFishingBehavior() {
        super(ImmutableMap.of(
                MemoryModuleType.JOB_SITE, MemoryStatus.VALUE_PRESENT,
                MemoryModuleType.LOOK_TARGET, MemoryStatus.REGISTERED,
                MemoryModuleType.WALK_TARGET, MemoryStatus.REGISTERED
        ), MAX_TRIP_DURATION_TICKS, MAX_TRIP_DURATION_TICKS);
    }

    public static boolean isActivelyFishing(Villager villager) {
        return ACTIVELY_FISHING.contains(villager.getUUID());
    }

    /**
     * Wraps native work-stroll / return-to-POI tasks so they pause while a fisherman is mid-trip,
     * preserving 100% vanilla behavior at all other times.
     */
    public static BehaviorControl<Villager> yieldWhileFishing(BehaviorControl<Villager> delegate) {
        return new BehaviorControl<>() {
            @Override
            public Status getStatus() {
                return delegate.getStatus();
            }

            @Override
            public boolean tryStart(ServerLevel level, Villager entity, long gameTime) {
                if (isActivelyFishing(entity)) return false;
                return delegate.tryStart(level, entity, gameTime);
            }

            @Override
            public void tickOrStop(ServerLevel level, Villager entity, long gameTime) {
                if (isActivelyFishing(entity)) {
                    if (delegate.getStatus() == Status.RUNNING) {
                        delegate.doStop(level, entity, gameTime);
                    }
                    return;
                }
                delegate.tickOrStop(level, entity, gameTime);
            }

            @Override
            public void doStop(ServerLevel level, Villager entity, long gameTime) {
                delegate.doStop(level, entity, gameTime);
            }

            @Override
            public String debugString() {
                return delegate.debugString();
            }
        };
    }

    @Override
    protected boolean checkExtraStartConditions(ServerLevel level, Villager villager) {
        if (!PortsConfig.FISHERMAN_ENABLED.get()) return false;
        if (!isEligibleVanillaFisherman(villager)) return false;
        if (level.getGameTime() < nextEligibleGameTime) return false;

        Brain<Villager> brain = villager.getBrain();
        if (!brain.isActive(Activity.WORK)) return false;
        if (villager.isTrading() || villager.shouldRestock()) return false;
        if (brain.hasMemoryValue(MemoryModuleType.WALK_TARGET)
                || brain.hasMemoryValue(MemoryModuleType.IS_PANICKING)
                || brain.hasMemoryValue(MemoryModuleType.AVOID_TARGET)
                || brain.hasMemoryValue(MemoryModuleType.NEAREST_HOSTILE)) {
            return false;
        }

        Optional<GlobalPos> jobSiteOpt = brain.getMemory(MemoryModuleType.JOB_SITE);
        if (jobSiteOpt.isEmpty()) return false;
        GlobalPos jobSite = jobSiteOpt.get();
        if (jobSite.dimension() != level.dimension()) return false;

        BlockPos poiPos = jobSite.pos();
        if (!level.isLoaded(poiPos)) return false;
        Container barrel = getWorkstationBarrel(level, poiPos);
        if (barrel == null) return false;

        if (FishermanLogic.isBarrelStocked(barrel, PortsConfig.FISHERMAN_BARREL_FISH_CAP.get())) {
            nextEligibleGameTime = level.getGameTime() + PortsConfig.FISHERMAN_COOLDOWN_TICKS.get();
            return false;
        }

        if (!hasEmptyInventorySlot(villager.getInventory())) {
            nextEligibleGameTime = level.getGameTime() + PortsConfig.FISHERMAN_COOLDOWN_TICKS.get();
            return false;
        }

        long currentDay = level.getDayTime() / 24000L;
        int catchesToday = readCatchesToday(villager, currentDay);
        if (!FishermanLogic.canFishToday(catchesToday, PortsConfig.FISHERMAN_MAX_CATCHES_PER_DAY.get())) {
            nextEligibleGameTime = level.getGameTime() + PortsConfig.FISHERMAN_COOLDOWN_TICKS.get();
            return false;
        }

        FishermanLogic.ShoreSpot spot = resolveOrScanShore(level, villager, poiPos, currentDay);
        if (spot == null) {
            nextEligibleGameTime = level.getGameTime() + PortsConfig.FISHERMAN_COOLDOWN_TICKS.get();
            return false;
        }

        this.barrelPos = poiPos;
        this.targetShore = spot;
        return true;
    }

    @Override
    protected void start(ServerLevel level, Villager villager, long gameTime) {
        this.phase = Phase.WALK_TO_SHORE;
        this.stuckTicks = 0;
        this.depositWalkTicks = 0;
        this.lastCheckDistSq = villager.distanceToSqr(Vec3.atCenterOf(targetShore.standPos()));
        ACTIVELY_FISHING.add(villager.getUUID());
        BehaviorUtils.setWalkAndLookTargetMemories(villager, targetShore.standPos(), WALK_SPEED, 1);
    }

    @Override
    protected boolean canStillUse(ServerLevel level, Villager villager, long gameTime) {
        if (!PortsConfig.FISHERMAN_ENABLED.get()) return false;
        if (!isEligibleVanillaFisherman(villager)) return false;
        Brain<Villager> brain = villager.getBrain();
        if (!brain.isActive(Activity.WORK)) return false;
        if (villager.isTrading() || villager.hurtTime > 0) return false;
        if (brain.hasMemoryValue(MemoryModuleType.IS_PANICKING)
                || brain.hasMemoryValue(MemoryModuleType.AVOID_TARGET)
                || brain.hasMemoryValue(MemoryModuleType.NEAREST_HOSTILE)) {
            return false;
        }
        return barrelPos != null && targetShore != null && level.isLoaded(barrelPos);
    }

    @Override
    protected void tick(ServerLevel level, Villager villager, long gameTime) {
        switch (phase) {
            case WALK_TO_SHORE -> tickWalkToShore(level, villager, gameTime);
            case FISHING -> tickFishing(level, villager, gameTime);
            case WALK_TO_BARREL -> tickWalkToBarrel(level, villager, gameTime);
        }
    }

    private void tickWalkToShore(ServerLevel level, Villager villager, long gameTime) {
        if (!FishermanLogic.isValidWaterTarget(level, targetShore.waterPos())
                || !FishermanLogic.isValidStandSpot(level, targetShore.standPos())) {
            clearCachedShore(villager);
            doStop(level, villager, gameTime);
            return;
        }

        Vec3 standCenter = Vec3.atBottomCenterOf(targetShore.standPos());
        double distSq = villager.distanceToSqr(standCenter);
        if (distSq <= 4.0D) {
            beginCasting(level, villager);
            return;
        }

        if (!villager.getBrain().hasMemoryValue(MemoryModuleType.WALK_TARGET)) {
            BehaviorUtils.setWalkAndLookTargetMemories(villager, targetShore.standPos(), WALK_SPEED, 1);
        }

        stuckTicks++;
        if (stuckTicks % STUCK_CHECK_INTERVAL == 0) {
            if (distSq < lastCheckDistSq - 0.35D) {
                lastCheckDistSq = distSq;
                stuckTicks = 0;
            }
        }
        if (stuckTicks >= MAX_STUCK_TICKS) {
            consecutivePathFails++;
            clearCachedShore(villager);
            if (consecutivePathFails >= 2) {
                nextEligibleGameTime = gameTime + PortsConfig.FISHERMAN_FAIL_COOLDOWN_TICKS.get();
                consecutivePathFails = 0;
            } else {
                nextEligibleGameTime = gameTime + PortsConfig.FISHERMAN_COOLDOWN_TICKS.get();
            }
            doStop(level, villager, gameTime);
        }
    }

    private void beginCasting(ServerLevel level, Villager villager) {
        consecutivePathFails = 0;
        villager.getNavigation().stop();
        villager.getBrain().eraseMemory(MemoryModuleType.WALK_TARGET);
        villager.getBrain().eraseMemory(MemoryModuleType.PATH);
        villager.getBrain().setMemory(MemoryModuleType.LOOK_TARGET, new BlockPosTracker(targetShore.waterPos()));

        swapToFishingRod(villager);
        villager.swing(InteractionHand.MAIN_HAND);

        boolean openWater = FishermanLogic.isOpenWater(level, targetShore.waterPos());
        this.waitTicksRemaining = FishermanLogic.rollWaitTicks(
                level.random,
                PortsConfig.FISHERMAN_MIN_WAIT_TICKS.get(),
                PortsConfig.FISHERMAN_MAX_WAIT_TICKS.get(),
                openWater
        );

        Vec3 castPoint = Vec3.atCenterOf(targetShore.waterPos()).add(0.0D, 0.35D, 0.0D);
        if (PortsConfig.FISHERMAN_SPAWN_BOBBER_ENTITY.get()) {
            VillagerFishingHook hook = new VillagerFishingHook(level, villager, castPoint.x, castPoint.y, castPoint.z);
            if (level.addFreshEntity(hook)) {
                this.activeHookUuid = hook.getUUID();
            }
        }
        level.playSound(null, villager.blockPosition(), SoundEvents.FISHING_BOBBER_THROW, SoundSource.NEUTRAL,
                0.5F, 0.4F / (level.random.nextFloat() * 0.4F + 0.8F));
        level.sendParticles(ParticleTypes.SPLASH, castPoint.x, castPoint.y + 0.1D, castPoint.z,
                6, 0.15D, 0.05D, 0.15D, 0.02D);

        this.phase = Phase.FISHING;
    }

    private void tickFishing(ServerLevel level, Villager villager, long gameTime) {
        if (!FishermanLogic.isValidWaterTarget(level, targetShore.waterPos())) {
            clearCachedShore(villager);
            doStop(level, villager, gameTime);
            return;
        }

        villager.getNavigation().stop();
        villager.getBrain().setMemory(MemoryModuleType.LOOK_TARGET, new BlockPosTracker(targetShore.waterPos()));

        Vec3 castPoint = Vec3.atCenterOf(targetShore.waterPos()).add(0.0D, 0.45D, 0.0D);
        if (waitTicksRemaining % 20 == 0 || (waitTicksRemaining < 30 && waitTicksRemaining % 5 == 0)) {
            level.sendParticles(ParticleTypes.FISHING, castPoint.x, castPoint.y, castPoint.z,
                    2, 0.12D, 0.02D, 0.12D, 0.01D);
        }
        if (waitTicksRemaining == 12) {
            level.sendParticles(ParticleTypes.BUBBLE, castPoint.x, castPoint.y - 0.1D, castPoint.z,
                    4, 0.15D, 0.05D, 0.15D, 0.02D);
        }

        waitTicksRemaining--;
        if (waitTicksRemaining <= 0) {
            reelInCatch(level, villager, castPoint);
        }
    }

    private void reelInCatch(ServerLevel level, Villager villager, Vec3 castPoint) {
        discardActiveHook(level);
        villager.swing(InteractionHand.MAIN_HAND);
        level.playSound(null, targetShore.waterPos(), SoundEvents.FISHING_BOBBER_SPLASH, SoundSource.NEUTRAL,
                0.35F, 1.0F + (level.random.nextFloat() - level.random.nextFloat()) * 0.3F);
        level.playSound(null, villager.blockPosition(), SoundEvents.FISHING_BOBBER_RETRIEVE, SoundSource.NEUTRAL,
                0.6F, 0.4F / (level.random.nextFloat() * 0.4F + 0.8F));
        level.sendParticles(ParticleTypes.SPLASH, castPoint.x, castPoint.y + 0.1D, castPoint.z,
                10, 0.2D, 0.1D, 0.2D, 0.04D);

        boolean openWater = FishermanLogic.isOpenWater(level, targetShore.waterPos());
        List<ItemStack> rolled = rollFishingCatch(level, villager, castPoint, openWater);
        for (ItemStack caught : rolled) {
            if (caught.isEmpty()) continue;
            FishermanLogic.markCatchItem(caught);
            villager.getInventory().addItem(caught);
        }

        long currentDay = level.getDayTime() / 24000L;
        incrementCatchesToday(villager, currentDay);

        restoreMainhand(villager);
        this.depositWalkTicks = 0;
        this.phase = Phase.WALK_TO_BARREL;
        BehaviorUtils.setWalkAndLookTargetMemories(villager, barrelPos, WALK_SPEED, 1);
    }

    private void tickWalkToBarrel(ServerLevel level, Villager villager, long gameTime) {
        double distSq = villager.distanceToSqr(Vec3.atCenterOf(barrelPos));
        if (distSq <= 5.3D) {
            villager.getNavigation().stop();
            villager.getBrain().eraseMemory(MemoryModuleType.WALK_TARGET);
            villager.getBrain().setMemory(MemoryModuleType.LOOK_TARGET, new BlockPosTracker(barrelPos));
            Container barrel = getWorkstationBarrel(level, barrelPos);
            if (barrel != null) {
                int moved = FishermanLogic.depositCatchesIntoBarrel(
                        villager.getInventory(), barrel, FishermanLogic::isCatchMarked);
                if (moved > 0) {
                    villager.swing(InteractionHand.MAIN_HAND);
                    level.playSound(null, barrelPos, SoundEvents.VILLAGER_WORK_FISHERMAN, SoundSource.NEUTRAL, 0.7F, 1.0F);
                }
            }
            nextEligibleGameTime = gameTime + PortsConfig.FISHERMAN_COOLDOWN_TICKS.get();
            doStop(level, villager, gameTime);
            return;
        }

        depositWalkTicks++;
        if (!villager.getBrain().hasMemoryValue(MemoryModuleType.WALK_TARGET)) {
            BehaviorUtils.setWalkAndLookTargetMemories(villager, barrelPos, WALK_SPEED, 1);
        }
        if (depositWalkTicks >= MAX_DEPOSIT_WALK_TICKS) {
            nextEligibleGameTime = gameTime + PortsConfig.FISHERMAN_COOLDOWN_TICKS.get();
            doStop(level, villager, gameTime);
        }
    }

    @Override
    protected void stop(ServerLevel level, Villager villager, long gameTime) {
        ACTIVELY_FISHING.remove(villager.getUUID());
        discardActiveHook(level);
        restoreMainhand(villager);
        villager.getBrain().eraseMemory(MemoryModuleType.WALK_TARGET);
        if (nextEligibleGameTime <= gameTime) {
            nextEligibleGameTime = gameTime + PortsConfig.FISHERMAN_COOLDOWN_TICKS.get();
        }
        this.barrelPos = null;
        this.targetShore = null;
    }

    private List<ItemStack> rollFishingCatch(ServerLevel level, Villager villager, Vec3 castPoint, boolean openWater) {
        double treasureChance = PortsConfig.FISHERMAN_TREASURE_CHANCE.get();
        ResourceKey<LootTable> tableId = (openWater && treasureChance > 0.0D && level.random.nextDouble() < treasureChance)
                ? BuiltInLootTables.FISHING_TREASURE
                : BuiltInLootTables.FISHING;

        LootParams params = new LootParams.Builder(level)
                .withParameter(LootContextParams.ORIGIN, castPoint)
                .withParameter(LootContextParams.TOOL, new ItemStack(Items.FISHING_ROD))
                .withParameter(LootContextParams.THIS_ENTITY, villager)
                .withParameter(LootContextParams.ATTACKING_ENTITY, villager)
                .create(LootContextParamSets.FISHING);

        LootTable table = level.getServer().reloadableRegistries().getLootTable(tableId);
        return table.getRandomItems(params);
    }

    private void discardActiveHook(ServerLevel level) {
        if (activeHookUuid == null) return;
        Entity e = level.getEntity(activeHookUuid);
        if (e != null) {
            e.discard();
        }
        activeHookUuid = null;
    }

    public static void swapToFishingRod(Villager villager) {
        CompoundTag root = villager.getPersistentData().getCompound(FishermanLogic.NBT_ROOT);
        if (!root.getBoolean(FishermanLogic.NBT_HAS_SAVED_MAINHAND)) {
            ItemStack current = villager.getItemBySlot(EquipmentSlot.MAINHAND);
            root.put(FishermanLogic.NBT_SAVED_MAINHAND, current.saveOptional(villager.level().registryAccess()));
            root.putBoolean(FishermanLogic.NBT_HAS_SAVED_MAINHAND, true);
            villager.getPersistentData().put(FishermanLogic.NBT_ROOT, root);
        }
        villager.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.FISHING_ROD));
    }

    public static void restoreMainhand(Villager villager) {
        CompoundTag persistent = villager.getPersistentData();
        if (!persistent.contains(FishermanLogic.NBT_ROOT)) return;
        CompoundTag root = persistent.getCompound(FishermanLogic.NBT_ROOT);
        if (!root.getBoolean(FishermanLogic.NBT_HAS_SAVED_MAINHAND)) return;

        ItemStack saved = ItemStack.parseOptional(villager.level().registryAccess(), root.getCompound(FishermanLogic.NBT_SAVED_MAINHAND));
        villager.setItemSlot(EquipmentSlot.MAINHAND, saved);
        root.remove(FishermanLogic.NBT_SAVED_MAINHAND);
        root.putBoolean(FishermanLogic.NBT_HAS_SAVED_MAINHAND, false);
        persistent.put(FishermanLogic.NBT_ROOT, root);
    }

    private static boolean isEligibleVanillaFisherman(Villager villager) {
        if (villager.getClass() != Villager.class) return false;
        if (!villager.isAlive() || villager.isBaby()) return false;
        if (villager.getVillagerData().getProfession() != VillagerProfession.FISHERMAN) return false;
        return !FishermanLogic.hasRecruitMarkers(villager.getPersistentData(), villager.getTags());
    }

    @Nullable
    private static Container getWorkstationBarrel(ServerLevel level, BlockPos pos) {
        BlockEntity be = level.getBlockEntity(pos);
        if (be instanceof BarrelBlockEntity barrel) {
            return barrel;
        }
        return be instanceof Container c ? c : null;
    }

    private static boolean hasEmptyInventorySlot(SimpleContainer inv) {
        for (int i = 0; i < inv.getContainerSize(); i++) {
            if (inv.getItem(i).isEmpty()) return true;
        }
        return false;
    }

    private static int readCatchesToday(Villager villager, long currentDay) {
        CompoundTag root = villager.getPersistentData().getCompound(FishermanLogic.NBT_ROOT);
        return FishermanLogic.effectiveCatchesToday(
                root.getLong(FishermanLogic.NBT_DAY),
                root.getInt(FishermanLogic.NBT_CATCHES),
                currentDay
        );
    }

    private static void incrementCatchesToday(Villager villager, long currentDay) {
        CompoundTag root = villager.getPersistentData().getCompound(FishermanLogic.NBT_ROOT);
        int updated = FishermanLogic.effectiveCatchesToday(
                root.getLong(FishermanLogic.NBT_DAY),
                root.getInt(FishermanLogic.NBT_CATCHES),
                currentDay
        ) + 1;
        root.putLong(FishermanLogic.NBT_DAY, currentDay);
        root.putInt(FishermanLogic.NBT_CATCHES, updated);
        villager.getPersistentData().put(FishermanLogic.NBT_ROOT, root);
    }

    @Nullable
    private static FishermanLogic.ShoreSpot resolveOrScanShore(ServerLevel level, Villager villager,
                                                               BlockPos poiPos, long currentDay) {
        CompoundTag root = villager.getPersistentData().getCompound(FishermanLogic.NBT_ROOT);
        if (root.getLong("ShoreDay") == currentDay && root.contains("ShoreX")) {
            BlockPos stand = new BlockPos(root.getInt("ShoreX"), root.getInt("ShoreY"), root.getInt("ShoreZ"));
            BlockPos water = new BlockPos(root.getInt("WaterX"), root.getInt("WaterY"), root.getInt("WaterZ"));
            if (level.isLoaded(stand) && level.isLoaded(water)
                    && FishermanLogic.isValidStandSpot(level, stand)
                    && FishermanLogic.isValidWaterTarget(level, water)) {
                boolean open = FishermanLogic.isOpenWater(level, water);
                return new FishermanLogic.ShoreSpot(stand, water, open, (int) stand.distSqr(poiPos));
            }
            clearCachedShore(villager);
        }

        FishermanLogic.ShoreSpot found = null;
        if (PortsConfig.FISHERMAN_PREFER_PORT_JETTY.get()) {
            List<PortSavedData.Node> ports = nearbyPlacedPorts(
                    level, poiPos, PortsConfig.FISHERMAN_PORT_SEARCH_RADIUS.get());
            ports.sort((a, b) -> Double.compare(a.quay().distSqr(poiPos), b.quay().distSqr(poiPos)));
            for (PortSavedData.Node port : ports) {
                if (!level.isLoaded(port.quay())) continue;
                found = FishermanLogic.findPreferredPortJettySpot(
                        FishermanLogic.gridForLevel(level), poiPos, port.quay(), port.waterAnchor(),
                        port.tier(), level.getMinBuildHeight(), level.getMaxBuildHeight());
                if (found != null) break;
            }
        }
        if (found == null) {
            found = FishermanLogic.findNearestShore(
                    level, poiPos, PortsConfig.FISHERMAN_SEARCH_RADIUS.get(),
                    level.getMinBuildHeight(), level.getMaxBuildHeight());
        }
        if (found != null) {
            CompoundTag updated = villager.getPersistentData().getCompound(FishermanLogic.NBT_ROOT);
            updated.putLong("ShoreDay", currentDay);
            updated.putInt("ShoreX", found.standPos().getX());
            updated.putInt("ShoreY", found.standPos().getY());
            updated.putInt("ShoreZ", found.standPos().getZ());
            updated.putInt("WaterX", found.waterPos().getX());
            updated.putInt("WaterY", found.waterPos().getY());
            updated.putInt("WaterZ", found.waterPos().getZ());
            villager.getPersistentData().put(FishermanLogic.NBT_ROOT, updated);
        }
        return found;
    }

    /** Placed (not pending) overworld ports whose quay or village lies within {@code maxDistance} of {@code near}. */
    private static List<PortSavedData.Node> nearbyPlacedPorts(ServerLevel level, BlockPos near, int maxDistance) {
        if (level.dimension() != net.minecraft.world.level.Level.OVERWORLD) return new java.util.ArrayList<>();
        PortSavedData data = PortSavedData.get(level);
        double maxSq = (double) maxDistance * maxDistance;
        List<PortSavedData.Node> out = new java.util.ArrayList<>();
        for (PortSavedData.Node n : data.nodes) {
            if (!n.placed() || n.quay() == null || n.waterAnchor() == null) continue;
            boolean pending = false;
            for (PortSavedData.Pending p : data.pending) {
                if (n.quay().equals(p.quay())) { pending = true; break; }
            }
            if (pending) continue;
            if (n.quay().distSqr(near) <= maxSq || (n.village() != null && n.village().distSqr(near) <= maxSq)) out.add(n);
        }
        return out;
    }

    private static void clearCachedShore(Villager villager) {
        CompoundTag persistent = villager.getPersistentData();
        if (!persistent.contains(FishermanLogic.NBT_ROOT)) return;
        CompoundTag root = persistent.getCompound(FishermanLogic.NBT_ROOT);
        root.remove("ShoreDay");
        root.remove("ShoreX");
        root.remove("ShoreY");
        root.remove("ShoreZ");
        root.remove("WaterX");
        root.remove("WaterY");
        root.remove("WaterZ");
        persistent.put(FishermanLogic.NBT_ROOT, root);
    }
}
