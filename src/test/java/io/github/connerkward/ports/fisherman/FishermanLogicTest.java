package io.github.connerkward.ports.fisherman;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.util.RandomSource;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class FishermanLogicTest {

    private enum CellKind {
        AIR,
        SOLID,
        WATER
    }

    private static final class TestShoreGrid implements FishermanLogic.ShoreGrid {
        private final Map<BlockPos, CellKind> cells = new HashMap<>();

        void set(int x, int y, int z, CellKind kind) {
            cells.put(new BlockPos(x, y, z), kind);
        }

        void fill(int x0, int y0, int z0, int x1, int y1, int z1, CellKind kind) {
            for (int x = x0; x <= x1; x++) {
                for (int y = y0; y <= y1; y++) {
                    for (int z = z0; z <= z1; z++) {
                        set(x, y, z, kind);
                    }
                }
            }
        }

        CellKind get(int x, int y, int z) {
            return cells.getOrDefault(new BlockPos(x, y, z), CellKind.AIR);
        }

        @Override
        public FishermanLogic.OpenWaterLayer classifyOpenWater(int x, int y, int z) {
            return switch (get(x, y, z)) {
                case AIR -> FishermanLogic.OpenWaterLayer.ABOVE_WATER;
                case WATER -> FishermanLogic.OpenWaterLayer.INSIDE_WATER;
                case SOLID -> FishermanLogic.OpenWaterLayer.INVALID;
            };
        }

        @Override
        public boolean isValidWaterTarget(int x, int y, int z) {
            return get(x, y, z) == CellKind.WATER && get(x, y + 1, z) == CellKind.AIR;
        }

        @Override
        public boolean isValidStandSpot(int x, int y, int z) {
            return get(x, y - 1, z) == CellKind.SOLID
                    && get(x, y, z) == CellKind.AIR
                    && get(x, y + 1, z) == CellKind.AIR;
        }
    }

    private record FakeStack(String id, int count, int maxCount) {
        static final FakeStack EMPTY = new FakeStack("", 0, 64);
        boolean isEmpty() { return count <= 0 || id.isEmpty(); }
    }

    private static final class FakeDepositTarget implements FishermanLogic.DepositTarget<FakeStack> {
        final FakeStack[] slots;
        final boolean[] allowed;
        boolean dirty;

        FakeDepositTarget(int size) {
            this.slots = new FakeStack[size];
            this.allowed = new boolean[size];
            for (int i = 0; i < size; i++) {
                this.slots[i] = FakeStack.EMPTY;
                this.allowed[i] = true;
            }
        }

        @Override public int size() { return slots.length; }
        @Override public int maxStackSize() { return 64; }
        @Override public boolean canPlace(int slot, FakeStack stack) { return allowed[slot]; }
        @Override public boolean isEmpty(int slot) { return slots[slot].isEmpty(); }
        @Override public FakeStack get(int slot) { return slots[slot]; }
        @Override public void set(int slot, FakeStack stack) { slots[slot] = stack; }
        @Override public boolean sameItemAndTags(FakeStack a, FakeStack b) { return Objects.equals(a.id(), b.id()); }
        @Override public int countOf(FakeStack stack) { return stack.count(); }
        @Override public int maxCountOf(FakeStack stack) { return stack.maxCount(); }
        @Override public FakeStack copyWithCount(FakeStack template, int count) {
            return count <= 0 ? FakeStack.EMPTY : new FakeStack(template.id(), count, template.maxCount());
        }
        @Override public void markDirty() { dirty = true; }
    }

    @Test
    void dailyCounterResetsOnNewDayAndRespectsCap() {
        assertEquals(3, FishermanLogic.effectiveCatchesToday(10L, 3, 10L));
        assertEquals(0, FishermanLogic.effectiveCatchesToday(10L, 6, 11L));
        assertEquals(0, FishermanLogic.effectiveCatchesToday(10L, -2, 10L));

        assertTrue(FishermanLogic.canFishToday(5, 6));
        assertFalse(FishermanLogic.canFishToday(6, 6));
        assertFalse(FishermanLogic.canFishToday(0, 0));
    }

    @Test
    void recruitMarkersRejectRecruitsAndAllowVanillaVillagers() {
        assertFalse(FishermanLogic.hasRecruitMarkers(null, null));
        assertFalse(FishermanLogic.hasRecruitMarkers(new CompoundTag(), Set.of("village_resident")));

        CompoundTag withOwner = new CompoundTag();
        withOwner.putString("Owner", "00000000-0000-0000-0000-000000000001");
        assertTrue(FishermanLogic.hasRecruitMarkers(withOwner, Set.of()));

        assertTrue(FishermanLogic.hasRecruitMarkers(new CompoundTag(), Set.of("talhanation_recruit")));
    }

    @Test
    void openWaterFishesFasterThanPuddle() {
        RandomSource rng = RandomSource.create(42L);
        for (int i = 0; i < 40; i++) {
            int openWait = FishermanLogic.rollWaitTicks(rng, 120, 320, true);
            int puddleWait = FishermanLogic.rollWaitTicks(rng, 120, 320, false);
            assertTrue(openWait >= 120 && openWait <= 220, "open water wait out of fast half: " + openWait);
            assertTrue(puddleWait >= 220 && puddleWait <= 320, "puddle wait out of slow half: " + puddleWait);
        }
    }

    @Test
    void depositMergesStacksAndNeverVoidsWhenBarrelFull() {
        FakeDepositTarget barrel = new FakeDepositTarget(2);
        barrel.slots[0] = new FakeStack("minecraft:cod", 60, 64);
        barrel.slots[1] = new FakeStack("minecraft:cobblestone", 64, 64);

        int leftover = FishermanLogic.insertIntoTarget(barrel, new FakeStack("minecraft:cod", 10, 64));
        assertEquals(6, leftover, "4 should fit in slot 0 and 6 remain unplaced (never voided)");
        assertEquals(64, barrel.slots[0].count());
        assertEquals("minecraft:cobblestone", barrel.slots[1].id());
        assertTrue(barrel.dirty);

        // Fully blocked barrel leaves full count intact without marking dirty
        FakeDepositTarget full = new FakeDepositTarget(1);
        full.slots[0] = new FakeStack("minecraft:cod", 64, 64);
        int leftoverFull = FishermanLogic.insertIntoTarget(full, new FakeStack("minecraft:salmon", 3, 64));
        assertEquals(3, leftoverFull);
        assertFalse(full.dirty);
    }

    @Test
    void shoreSearchClassifiesOpenWaterAndPrefersItOverCloserPuddle() {
        TestShoreGrid grid = new TestShoreGrid();
        // Ground platform at y=63 from x=-12..12, z=-12..12
        grid.fill(-12, 63, -12, 12, 63, 12, CellKind.SOLID);

        // Close 1x1 puddle next to POI (0, 64, 0) at (2, 63, 0)
        grid.set(2, 63, 0, CellKind.WATER);

        // Open 5x5 water lake at y=62..63 centered on (8, 63, 0), shoreline at (5, 64, 0)
        grid.fill(6, 61, -3, 10, 61, 3, CellKind.SOLID);
        grid.fill(6, 62, -3, 10, 63, 3, CellKind.WATER);

        BlockPos poi = new BlockPos(0, 64, 0);
        FishermanLogic.ShoreSpot spot = FishermanLogic.findNearestShore(grid, poi, 14, -64, 256);

        assertNotNull(spot);
        assertTrue(spot.openWater(), "Expected open-water lake to outrank closer 1x1 puddle");
        assertTrue(FishermanLogic.isOpenWater(grid, spot.waterPos()));
        assertFalse(FishermanLogic.isOpenWater(grid, new BlockPos(2, 63, 0)));
        assertTrue(grid.isValidStandSpot(spot.standPos().getX(), spot.standPos().getY(), spot.standPos().getZ()));
    }

    @Test
    void shoreSearchReturnsNullWhenNoWaterInRadius() {
        TestShoreGrid grid = new TestShoreGrid();
        grid.fill(-8, 63, -8, 8, 63, 8, CellKind.SOLID);
        assertNull(FishermanLogic.findNearestShore(grid, new BlockPos(0, 64, 0), 8, -64, 256));
    }

    @Test
    void elevatedPortJettyPreferredAtSeawardEnd() {
        TestShoreGrid grid = new TestShoreGrid();
        // Water body at y=61..62 from z=5..30, x=-10..10
        grid.fill(-10, 60, 5, 10, 60, 30, CellKind.SOLID);
        grid.fill(-10, 61, 5, 10, 62, 30, CellKind.WATER);

        // Landward quay apron at z=0..5, y=63 (standPos y=64)
        grid.fill(-4, 63, 0, 4, 63, 5, CellKind.SOLID);

        // Wooden jetty extending from z=6..13 at deck y=63 (standPos y=64, 2 blocks above water surface y=62!)
        grid.fill(-1, 63, 6, 1, 63, 13, CellKind.SOLID);
        // Bollard posts on jetty corners (-1,64,13) and (1,64,13), leaving tip center (0,64,13) open
        grid.set(-1, 64, 13, CellKind.SOLID);
        grid.set(1, 64, 13, CellKind.SOLID);

        BlockPos villageBarrel = new BlockPos(0, 64, -20);
        BlockPos quay = new BlockPos(0, 62, 5);
        BlockPos waterAnchor = new BlockPos(0, 62, 24);

        FishermanLogic.ShoreSpot spot = FishermanLogic.findPreferredPortJettySpot(
                grid, villageBarrel, quay, waterAnchor, 1, -64, 256);

        assertNotNull(spot);
        assertEquals(new BlockPos(0, 64, 13), spot.standPos(), "Fisherman must pick the open seaward tip of the jetty");
        assertTrue(spot.openWater(), "Cast from jetty tip should land in open water");
        assertTrue(spot.waterPos().getZ() >= 15, "Cast target should extend seaward from jetty tip");
    }
}
