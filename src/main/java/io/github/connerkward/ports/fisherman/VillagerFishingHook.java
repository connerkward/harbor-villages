package io.github.connerkward.ports.fisherman;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;

import javax.annotation.Nullable;

/**
 * Lightweight ambient bobber entity attached to a fishing {@link Villager}.
 * Never saved to chunk NBT and auto-discards whenever the villager stops fishing.
 */
public class VillagerFishingHook extends Entity {

    private static final EntityDataAccessor<Integer> DATA_OWNER_ID =
            SynchedEntityData.defineId(VillagerFishingHook.class, EntityDataSerializers.INT);

    private static final int MAX_LIFETIME_TICKS = 2400;
    private double anchorY;
    private boolean anchorInitialized;

    public VillagerFishingHook(EntityType<? extends VillagerFishingHook> type, Level level) {
        super(type, level);
        this.noCulling = true;
        this.noPhysics = true;
    }

    public VillagerFishingHook(Level level, Villager owner, double x, double y, double z) {
        this(FishermanEntities.VILLAGER_FISHING_HOOK.get(), level);
        setOwner(owner);
        setPos(x, y, z);
        this.xo = x;
        this.yo = y;
        this.zo = z;
        this.anchorY = y;
        this.anchorInitialized = true;
    }

    @Override
    protected void defineSynchedData(SynchedEntityData.Builder builder) {
        builder.define(DATA_OWNER_ID, -1);
    }

    public void setOwner(@Nullable Villager owner) {
        this.entityData.set(DATA_OWNER_ID, owner == null ? -1 : owner.getId());
    }

    @Nullable
    public Villager getVillagerOwner() {
        int id = this.entityData.get(DATA_OWNER_ID);
        if (id < 0) return null;
        Entity e = level().getEntity(id);
        return e instanceof Villager v ? v : null;
    }

    @Override
    public void tick() {
        super.tick();
        if (!anchorInitialized) {
            anchorY = getY();
            anchorInitialized = true;
        }
        if (!level().isClientSide) {
            Villager owner = getVillagerOwner();
            if (owner == null
                    || !owner.isAlive()
                    || !owner.getMainHandItem().is(Items.FISHING_ROD)
                    || tickCount > MAX_LIFETIME_TICKS
                    || !level().getFluidState(blockPosition()).is(FluidTags.WATER)) {
                discard();
                return;
            }
            double bob = Math.sin((tickCount + getId() * 7) * 0.14) * 0.03;
            setPos(getX(), anchorY + bob, getZ());
        }
    }

    @Override
    public boolean shouldRenderAtSqrDistance(double distanceSq) {
        return distanceSq < 4096.0D;
    }

    @Override
    protected void readAdditionalSaveData(CompoundTag tag) {}

    @Override
    protected void addAdditionalSaveData(CompoundTag tag) {}
}
