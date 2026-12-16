package io.github.connerkward.ports.fisherman;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.tags.FluidTags;
import net.minecraft.tags.ItemTags;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.Container;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Pure, testable mechanics for the Ambient Fisherman micro-module:
 * daily catch tracking, bounded shore search with open-water classification,
 * non-voiding barrel deposit, and recruit-ownership guard.
 */
public final class FishermanLogic {

    public static final String NBT_ROOT = "ports_fisherman";
    public static final String NBT_DAY = "Day";
    public static final String NBT_CATCHES = "CatchesToday";
    public static final String NBT_SAVED_MAINHAND = "SavedMainhand";
    public static final String NBT_HAS_SAVED_MAINHAND = "HasSavedMainhand";
    public static final String NBT_CAUGHT_MARK = "ports_fisherman_catch";

    private static final String[] RECRUIT_NBT_KEYS = {
            "Owner", "owner", "Recruit", "recruit", "recruits:owner", "isRecruit", "Group"
    };

    private FishermanLogic() {}

    public enum OpenWaterLayer {
        INVALID,
        ABOVE_WATER,
        INSIDE_WATER
    }

    public record ShoreSpot(BlockPos standPos, BlockPos waterPos, boolean openWater, int distSqFromPoi) {}

    /**
     * Minimal world-query abstraction so shore search and open-water checks share one code path
     * across both live Minecraft {@link BlockGetter}s and JUnit grid fixtures.
     */
    public interface ShoreGrid {
        OpenWaterLayer classifyOpenWater(int x, int y, int z);
        boolean isValidWaterTarget(int x, int y, int z);
        boolean isValidStandSpot(int x, int y, int z);
    }

    /**
     * Minimal slot-level inventory abstraction so deposit/merge/non-voiding rules share one code
     * path across live Minecraft {@link Container}s and pure JUnit tests.
     */
    public interface DepositTarget<S> {
        int size();
        int maxStackSize();
        boolean canPlace(int slot, S stack);
        boolean isEmpty(int slot);
        S get(int slot);
        void set(int slot, S stack);
        boolean sameItemAndTags(S a, S b);
        int countOf(S stack);
        int maxCountOf(S stack);
        S copyWithCount(S template, int count);
        void markDirty();
    }

    public static int effectiveCatchesToday(long savedDay, int savedCatches, long currentDay) {
        if (savedDay != currentDay) return 0;
        return Math.max(0, savedCatches);
    }

    public static boolean canFishToday(int catchesToday, int maxCatchesPerDay) {
        return maxCatchesPerDay > 0 && catchesToday < maxCatchesPerDay;
    }

    /**
     * Belt-and-braces guard: Recruits replace vanilla Villager entities with their own class,
     * and we additionally bail if any recruit ownership markers exist in tags or persistent NBT.
     */
    public static boolean hasRecruitMarkers(@Nullable CompoundTag persistentData, @Nullable Set<String> entityTags) {
        if (entityTags != null) {
            for (String tag : entityTags) {
                if (tag != null && tag.toLowerCase().contains("recruit")) {
                    return true;
                }
            }
        }
        if (persistentData != null) {
            for (String key : RECRUIT_NBT_KEYS) {
                if (persistentData.contains(key)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Computes randomized fishing wait ticks. Open water fishes faster (lower half of range),
     * while small puddles fish slower (upper half of range).
     */
    public static int rollWaitTicks(RandomSource random, int minWaitTicks, int maxWaitTicks, boolean openWater) {
        int min = Math.max(20, minWaitTicks);
        int max = Math.max(min, maxWaitTicks);
        int mid = min + (max - min) / 2;
        if (openWater) {
            return Mth.nextInt(random, min, Math.max(min, mid));
        }
        return Mth.nextInt(random, Math.min(max, mid), max);
    }

    public static int countFishesInContainer(@Nullable Container container) {
        if (container == null) return 0;
        int total = 0;
        int size = container.getContainerSize();
        for (int i = 0; i < size; i++) {
            ItemStack stack = container.getItem(i);
            if (!stack.isEmpty() && stack.is(ItemTags.FISHES)) {
                total += stack.getCount();
            }
        }
        return total;
    }

    public static boolean isBarrelStocked(@Nullable Container container, int cap) {
        return cap > 0 && countFishesInContainer(container) >= cap;
    }

    /**
     * Inserts {@code incoming} into {@code target} without voiding anything.
     * Returns the unplaced count (0 if fully deposited).
     */
    public static <S> int insertIntoTarget(DepositTarget<S> target, S incoming) {
        int remaining = target.countOf(incoming);
        if (remaining <= 0) return 0;

        int size = target.size();
        int limit = target.maxStackSize();

        // Pass 1: merge into existing compatible stacks.
        for (int i = 0; i < size && remaining > 0; i++) {
            if (!target.canPlace(i, incoming) || target.isEmpty(i)) continue;
            S slot = target.get(i);
            if (!target.sameItemAndTags(slot, incoming)) continue;
            int maxForSlot = Math.min(limit, target.maxCountOf(slot));
            int currentCount = target.countOf(slot);
            int space = maxForSlot - currentCount;
            if (space <= 0) continue;
            int move = Math.min(space, remaining);
            target.set(i, target.copyWithCount(slot, currentCount + move));
            remaining -= move;
        }

        // Pass 2: fill empty slots.
        for (int i = 0; i < size && remaining > 0; i++) {
            if (!target.canPlace(i, incoming) || !target.isEmpty(i)) continue;
            int maxForSlot = Math.min(limit, target.maxCountOf(incoming));
            int move = Math.min(maxForSlot, remaining);
            target.set(i, target.copyWithCount(incoming, move));
            remaining -= move;
        }

        if (remaining < target.countOf(incoming)) {
            target.markDirty();
        }
        return remaining;
    }

    /**
     * Moves matching catch stacks from {@code villagerInv} into the fisherman's own {@code barrel}.
     * Binding rule: if the barrel is full, any remainder stays in {@code villagerInv} — never voided, never rerouted.
     */
    public static int depositCatchesIntoBarrel(SimpleContainer villagerInv, Container barrel, Predicate<ItemStack> isCatch) {
        DepositTarget<ItemStack> target = containerTarget(barrel);
        int movedTotal = 0;
        for (int i = 0; i < villagerInv.getContainerSize(); i++) {
            ItemStack invStack = villagerInv.getItem(i);
            if (invStack.isEmpty() || !isCatch.test(invStack)) continue;
            int before = invStack.getCount();
            ItemStack clean = invStack.copy();
            unmarkCatchItem(clean);
            int leftover = insertIntoTarget(target, clean);
            int moved = before - leftover;
            if (moved > 0) {
                movedTotal += moved;
                if (leftover > 0) {
                    ItemStack rem = clean.copy();
                    rem.setCount(leftover);
                    markCatchItem(rem);
                    villagerInv.setItem(i, rem);
                } else {
                    villagerInv.setItem(i, ItemStack.EMPTY);
                }
            }
        }
        if (movedTotal > 0) {
            villagerInv.setChanged();
        }
        return movedTotal;
    }

    private static DepositTarget<ItemStack> containerTarget(Container container) {
        return new DepositTarget<>() {
            @Override public int size() { return container.getContainerSize(); }
            @Override public int maxStackSize() { return container.getMaxStackSize(); }
            @Override public boolean canPlace(int slot, ItemStack stack) { return container.canPlaceItem(slot, stack); }
            @Override public boolean isEmpty(int slot) { return container.getItem(slot).isEmpty(); }
            @Override public ItemStack get(int slot) { return container.getItem(slot); }
            @Override public void set(int slot, ItemStack stack) { container.setItem(slot, stack); }
            @Override public boolean sameItemAndTags(ItemStack a, ItemStack b) { return ItemStack.isSameItemSameComponents(a, b); }
            @Override public int countOf(ItemStack stack) { return stack.getCount(); }
            @Override public int maxCountOf(ItemStack stack) { return stack.getMaxStackSize(); }
            @Override public ItemStack copyWithCount(ItemStack template, int count) { return template.copyWithCount(count); }
            @Override public void markDirty() { container.setChanged(); }
        };
    }

    public static boolean isCatchMarked(ItemStack stack) {
        if (stack.isEmpty()) return false;
        CustomData data = stack.get(DataComponents.CUSTOM_DATA);
        return data != null && data.copyTag().getBoolean(NBT_CAUGHT_MARK);
    }

    public static void markCatchItem(ItemStack stack) {
        if (!stack.isEmpty()) {
            CustomData.update(DataComponents.CUSTOM_DATA, stack, tag -> tag.putBoolean(NBT_CAUGHT_MARK, true));
        }
    }

    public static void unmarkCatchItem(ItemStack stack) {
        CustomData data = stack.get(DataComponents.CUSTOM_DATA);
        if (data != null && data.copyTag().contains(NBT_CAUGHT_MARK)) {
            CustomData.update(DataComponents.CUSTOM_DATA, stack, tag -> tag.remove(NBT_CAUGHT_MARK));
            CustomData left = stack.get(DataComponents.CUSTOM_DATA);   // update() already drops an emptied component
            if (left != null && left.isEmpty()) {
                stack.remove(DataComponents.CUSTOM_DATA);
            }
        }
    }

    public static OpenWaterLayer classifyOpenWaterBlock(BlockGetter level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        if (state.isAir() || state.is(Blocks.LILY_PAD)) {
            return OpenWaterLayer.ABOVE_WATER;
        }
        FluidState fluid = state.getFluidState();
        if (fluid.is(FluidTags.WATER) && fluid.isSource() && state.getCollisionShape(level, pos).isEmpty()) {
            return OpenWaterLayer.INSIDE_WATER;
        }
        return OpenWaterLayer.INVALID;
    }

    public static ShoreGrid gridForLevel(BlockGetter level) {
        return new ShoreGrid() {
            @Override
            public OpenWaterLayer classifyOpenWater(int x, int y, int z) {
                return classifyOpenWaterBlock(level, new BlockPos(x, y, z));
            }

            @Override
            public boolean isValidWaterTarget(int x, int y, int z) {
                return FishermanLogic.isValidWaterTarget(level, new BlockPos(x, y, z));
            }

            @Override
            public boolean isValidStandSpot(int x, int y, int z) {
                return FishermanLogic.isValidStandSpot(level, new BlockPos(x, y, z));
            }
        };
    }

    /**
     * Evaluates a 5x4x5 region (dx/dz in [-2,2], dy in [-1,2]) around {@code waterSurfacePos}
     * for vanilla open-water fishing rules.
     */
    public static boolean isOpenWater(ShoreGrid grid, BlockPos waterSurfacePos) {
        OpenWaterLayer previousLayer = OpenWaterLayer.INVALID;
        int wx = waterSurfacePos.getX();
        int wy = waterSurfacePos.getY();
        int wz = waterSurfacePos.getZ();

        for (int dy = -1; dy <= 2; dy++) {
            OpenWaterLayer layerType = null;
            for (int dx = -2; dx <= 2; dx++) {
                for (int dz = -2; dz <= 2; dz++) {
                    OpenWaterLayer cell = grid.classifyOpenWater(wx + dx, wy + dy, wz + dz);
                    if (cell == OpenWaterLayer.INVALID) {
                        return false;
                    }
                    if (layerType == null) {
                        layerType = cell;
                    } else if (layerType != cell) {
                        return false;
                    }
                }
            }
            if (layerType == null) return false;
            if (layerType == OpenWaterLayer.ABOVE_WATER && previousLayer == OpenWaterLayer.INVALID) {
                return false;
            }
            if (layerType == OpenWaterLayer.INSIDE_WATER && previousLayer == OpenWaterLayer.ABOVE_WATER) {
                return false;
            }
            previousLayer = layerType;
        }
        return true;
    }

    public static boolean isOpenWater(BlockGetter level, BlockPos waterSurfacePos) {
        return isOpenWater(gridForLevel(level), waterSurfacePos);
    }

    public static boolean isValidWaterTarget(BlockGetter level, BlockPos waterPos) {
        BlockState waterState = level.getBlockState(waterPos);
        if (!waterState.getFluidState().is(FluidTags.WATER)) return false;
        BlockState above = level.getBlockState(waterPos.above());
        return above.isAir() || (above.getCollisionShape(level, waterPos.above()).isEmpty() && !above.getFluidState().is(FluidTags.WATER));
    }

    public static boolean isValidStandSpot(BlockGetter level, BlockPos standPos) {
        BlockState below = level.getBlockState(standPos.below());
        if (below.getCollisionShape(level, standPos.below()).isEmpty()) return false;
        if (!below.getFluidState().isEmpty()) return false;
        BlockState feet = level.getBlockState(standPos);
        BlockState head = level.getBlockState(standPos.above());
        if (!feet.getFluidState().isEmpty() || !head.getFluidState().isEmpty()) return false;
        return feet.getCollisionShape(level, standPos).isEmpty()
                && head.getCollisionShape(level, standPos.above()).isEmpty();
    }

    @Nullable
    public static ShoreSpot findNearestShore(BlockGetter level, BlockPos poiPos, int radius, int minY, int maxY) {
        return findNearestShore(gridForLevel(level), poiPos, radius, minY, maxY);
    }

    /**
     * Bounded scan around {@code poiPos} for standable shore blocks adjacent to water.
     * Prefers open-water spots first, then closest distance to the workstation.
     */
    @Nullable
    public static ShoreSpot findNearestShore(ShoreGrid grid, BlockPos poiPos, int radius, int minY, int maxY) {
        int r = Math.max(1, radius);
        List<ShoreSpot> candidates = new ArrayList<>();
        int lowY = Math.max(minY + 1, poiPos.getY() - 6);
        int highY = Math.min(maxY - 2, poiPos.getY() + 6);

        for (int dx = -r; dx <= r; dx++) {
            for (int dz = -r; dz <= r; dz++) {
                int horizSq = dx * dx + dz * dz;
                if (horizSq > r * r) continue;
                for (int dy = 0; dy <= 6; dy++) {
                    for (int sign = (dy == 0 ? 0 : -1); sign <= (dy == 0 ? 0 : 1); sign += 2) {
                        int sx = poiPos.getX() + dx;
                        int sy = poiPos.getY() + dy * sign;
                        int sz = poiPos.getZ() + dz;
                        if (sy < lowY || sy > highY) continue;
                        if (!grid.isValidStandSpot(sx, sy, sz)) continue;

                        BlockPos water = findBestCastWater(grid, sx, sy, sz);
                        if (water == null) continue;

                        BlockPos stand = new BlockPos(sx, sy, sz);
                        boolean open = isOpenWater(grid, water);
                        int distSq = (int) stand.distSqr(poiPos);
                        candidates.add(new ShoreSpot(stand, water, open, distSq));
                        break;
                    }
                }
            }
        }

        if (candidates.isEmpty()) return null;
        candidates.sort(Comparator
                .comparing(ShoreSpot::openWater).reversed()
                .thenComparingInt(ShoreSpot::distSqFromPoi));
        return candidates.get(0);
    }

    /**
     * Scans a placed {@code ports-mod} port footprint (extending seaward from {@code quay} toward
     * {@code waterAnchor}) for a standable pier/jetty spot, preferring open water at the seaward end of the jetty.
     */
    @Nullable
    public static ShoreSpot findPreferredPortJettySpot(ShoreGrid grid, BlockPos poiPos, BlockPos quay,
                                                       BlockPos waterAnchor, int tier, int minY, int maxY) {
        double dx = waterAnchor.getX() - quay.getX();
        double dz = waterAnchor.getZ() - quay.getZ();
        double len = Math.hypot(dx, dz);
        double ux = len > 1.0E-4 ? dx / len : 0.0D;
        double uz = len > 1.0E-4 ? dz / len : 1.0D;

        int advance = tier >= 3 ? 28 : 8;
        int radius = tier >= 3 ? 34 : 14;
        double minProj = -2.0D;
        double maxProj = Math.min(tier >= 3 ? 64.0D : 18.0D, Math.max(8.0D, len));
        int cx = quay.getX() + (int) Math.round(ux * advance);
        int cz = quay.getZ() + (int) Math.round(uz * advance);
        int lowY = Math.max(minY + 1, quay.getY() - 2);
        int highY = Math.min(maxY - 2, quay.getY() + 8);

        ShoreSpot best = null;
        double bestProj = Double.NEGATIVE_INFINITY;
        double bestAnchorDistSq = Double.MAX_VALUE;

        for (int ox = -radius; ox <= radius; ox++) {
            for (int oz = -radius; oz <= radius; oz++) {
                if (ox * ox + oz * oz > radius * radius) continue;
                int sx = cx + ox;
                int sz = cz + oz;
                double proj = (sx - quay.getX()) * ux + (sz - quay.getZ()) * uz;
                if (proj < minProj || proj > maxProj) continue;
                for (int sy = highY; sy >= lowY; sy--) {
                    if (!grid.isValidStandSpot(sx, sy, sz)) continue;
                    BlockPos water = findBestCastWater(grid, sx, sy, sz);
                    if (water == null) continue;

                    boolean open = isOpenWater(grid, water);
                    double anchorDistSq = waterAnchor.distSqr(new BlockPos(sx, sy, sz));
                    boolean better = false;
                    if (best == null) {
                        better = true;
                    } else if (open != best.openWater()) {
                        better = open;
                    } else if (Math.abs(proj - bestProj) > 1.5D) {
                        better = proj > bestProj;
                    } else {
                        better = anchorDistSq < bestAnchorDistSq;
                    }

                    if (better) {
                        BlockPos stand = new BlockPos(sx, sy, sz);
                        best = new ShoreSpot(stand, water, open, (int) stand.distSqr(poiPos));
                        bestProj = proj;
                        bestAnchorDistSq = anchorDistSq;
                    }
                    break;
                }
            }
        }
        return best;
    }

    /**
     * Scans 1..4 blocks horizontally from a standable shore block to pick a clear water target,
     * checking {@code yOff = 0..-3} to support both natural banks and elevated {@code ports-mod} jetties,
     * and preferring an open-water cast point (3-4 blocks offshore) over a shoreline puddle.
     */
    @Nullable
    private static BlockPos findBestCastWater(ShoreGrid grid, int sx, int sy, int sz) {
        BlockPos fallback = null;
        for (Direction dir : Direction.Plane.HORIZONTAL) {
            for (int yOff = 0; yOff >= -3; yOff--) {
                int wy = sy + yOff;
                for (int dist = 1; dist <= 4; dist++) {
                    int wx = sx + dir.getStepX() * dist;
                    int wz = sz + dir.getStepZ() * dist;
                    if (grid.classifyOpenWater(wx, sy, wz) != OpenWaterLayer.ABOVE_WATER
                            || grid.classifyOpenWater(wx, sy + 1, wz) != OpenWaterLayer.ABOVE_WATER) {
                        break;
                    }
                    if (!grid.isValidWaterTarget(wx, wy, wz)) {
                        if (dist == 1 && yOff == 0) {
                            break;
                        }
                        if (yOff < 0 && dist == 1 && grid.classifyOpenWater(wx, wy + 1, wz) == OpenWaterLayer.ABOVE_WATER) {
                            continue;
                        }
                        break;
                    }
                    BlockPos candidate = new BlockPos(wx, wy, wz);
                    if (isOpenWater(grid, candidate)) {
                        return candidate;
                    }
                    if (fallback == null) {
                        fallback = candidate;
                    }
                }
            }
        }
        return fallback;
    }
}
