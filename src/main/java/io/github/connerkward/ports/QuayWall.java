package io.github.connerkward.ports;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Stone quay wall along the natural shoreline either side of a placed port (DECISIONS 2026-12-08 Q59 A, flag {@code quayWalls}):
 * a capped stone edge at the waterline, a bollard post every few blocks, a landing step into the water now and then, in the village
 * style's stone / stone_aged / stone_stairs / wall roles. Chance by tier (T1 rare, T2 common, T3 always) rolled from the village key,
 * so a reload gives the same answer. The wall stops at the first column that is not clean natural ground (village piece, existing
 * quay, road, bridge, unloaded chunk), whose shoreline jumps, or whose bank is over {@link #MAX_BANK} blocks high or steps more than {@link #MAX_STEP} (no sheer faces); it never touches the dock footprint, the berth or its one-block margin.
 * {@link #plan} is pure (local port coordinates: x along the quay, z land -> water, land z < shoreZ) and unit-tested.
 */
final class QuayWall {
    private QuayWall() {}

    enum Kind { WALL, POST, STEP }
    record Cell(int lx, int lz, Kind kind) {}

    /** Port-local terrain: water at sea level, and "land the wall may stand on" (natural ground, loaded, outside every village piece, not an existing quay). */
    interface Terrain {
        boolean water(int lx, int lz);
        boolean ground(int lx, int lz);
        /** Surface height (y of the top block) of the ground at the column. */
        int top(int lx, int lz);
    }

    static final int MAX_BANK = 2;    // wall top at most this far above sea level
    static final int REACH = 14;      // blocks of wall each side of the dock
    static final int MAX_STEP = 1;    // ground height change between neighbouring wall columns; more = a sheer face, the wall stops
    static final int MAX_JUMP = 2;    // shoreline step between neighbouring columns that still counts as one shore
    static final int STEP_EVERY = 6;  // landing steps: two adjacent columns in every 6 along the wall (DECISIONS 2026-12-09 quay steps)
    static final int SCAN_BACK = 9;   // how far inland of the dock's waterline the edge is looked for

    /** Chance of a wall for a tier (1..3). */
    static double chance(int tier, double t1, double t2, double t3) {
        return tier <= 1 ? t1 : tier == 2 ? t2 : t3;
    }

    /** Deterministic roll for one village + tier: the same answer on every run. */
    static boolean wanted(long villageKey, int tier, double chance) {
        if (chance <= 0) return false;
        return new Random(villageKey * 0x9E3779B97F4A7C15L + tier * 7919L).nextDouble() < chance;
    }

    /**
     * @param sx     dock width (local x 0..sx-1 is the dock's own footprint)
     * @param berth  {x, z, w, d} of the berth in local coordinates
     */
    static List<Cell> plan(int sx, int shoreZ, int[] berth, Terrain t) {
        List<Cell> out = new ArrayList<>();
        for (int dir : new int[]{1, -1}) {
            int prev = Integer.MIN_VALUE, prevTop = Integer.MIN_VALUE;
            for (int i = 0; i < REACH; i++) {
                int x = dir > 0 ? sx + i : -1 - i;
                int ez = Integer.MIN_VALUE;
                for (int z = shoreZ + 2; z >= shoreZ - SCAN_BACK; z--)
                    if (t.water(x, z + 1) && !t.water(x, z)) { ez = z; break; }
                if (ez == Integer.MIN_VALUE || !t.ground(x, ez)) break;
                if (prev != Integer.MIN_VALUE && Math.abs(ez - prev) > MAX_JUMP) break;
                int top = t.top(x, ez);
                if (prevTop != Integer.MIN_VALUE && Math.abs(top - prevTop) > MAX_STEP) break;
                prev = ez;
                prevTop = top;
                if (inBerth(berth, x, ez)) break;
                boolean step = i % STEP_EVERY >= STEP_EVERY - 2 && i % 5 != 2 && !inBerth(berth, x, ez + 1);   // pairs of landings, never on a bollard
                out.add(new Cell(x, ez, i % 5 == 2 ? Kind.POST : Kind.WALL));
                if (step) out.add(new Cell(x, ez + 1, Kind.STEP));
            }
        }
        return out;
    }

    /** Wall columns with a rope point ({@link RopePoints}): the 4th and 14th from the dock, never a bollard or a landing step. */
    static boolean ropeColumn(int lx, int sx) { int i = lx >= sx ? lx - sx : -1 - lx; return i == 3 || i == 13; }

    private static long key(int lx, int lz) { return ((long) lx << 32) ^ (lz & 0xffffffffL); }

    /** The berth rectangle plus a one-block margin. */
    static boolean inBerth(int[] berth, int x, int z) {
        return x >= berth[0] - 1 && x <= berth[0] + berth[2] && z >= berth[1] - 1 && z <= berth[1] + berth[3];
    }

    /** The live ground round a port at {@code origin}, in port-local columns. */
    static Terrain terrain(ServerLevel level, BlockPos origin, Rotation rot, List<BoundingBox> pieces) {
        int sea = level.getSeaLevel();
        return new Terrain() {
            BlockPos w(int lx, int lz) { return StructureTemplate.transform(new BlockPos(lx, 0, lz), Mirror.NONE, rot, BlockPos.ZERO).offset(origin.getX(), 0, origin.getZ()); }
            public boolean water(int lx, int lz) {
                BlockPos p = w(lx, lz);
                if (!level.hasChunkAt(p)) return false;
                return level.getFluidState(new BlockPos(p.getX(), sea - 1, p.getZ())).is(net.minecraft.tags.FluidTags.WATER);
            }
            public int top(int lx, int lz) {
                BlockPos p = w(lx, lz);
                return level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, p.getX(), p.getZ()) - 1;
            }
            public boolean ground(int lx, int lz) {
                BlockPos p = w(lx, lz);
                if (!level.hasChunkAt(p)) return false;
                for (BoundingBox bb : pieces) if (bb.intersects(p.getX() - 1, p.getZ() - 1, p.getX() + 1, p.getZ() + 1)) return false;
                int y = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, p.getX(), p.getZ()) - 1;
                if (y < sea - 1 || y > sea + MAX_BANK) return false;   // low bank only: a taller one would make a sheer wall
                BlockState st = level.getBlockState(new BlockPos(p.getX(), y, p.getZ()));
                // roads (dirt path, gravel) and bridge decks / any built block are not natural ground: the wall stops there, it never crosses a road or bridge
                if (st.is(net.minecraft.world.level.block.Blocks.DIRT_PATH) || st.is(net.minecraft.world.level.block.Blocks.GRAVEL)) return false;
                BlockState above = level.getBlockState(new BlockPos(p.getX(), y + 1, p.getZ()));
                if (!above.isAir() && !above.canBeReplaced()) return false;   // something stands or hangs over the bank
                return PortManager.natural(st) && !st.canBeReplaced() && !AdoptedDocks.quayBlock(net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(st.getBlock()).toString());
            }
        };
    }

    /** Builds the wall for a placed port; returns the number of blocks set (0 = none). Server thread. */
    static int build(ServerLevel level, com.google.gson.JsonObject sc, BlockPos origin, Rotation rot, String palette, List<BoundingBox> pieces) {
        return buildCells(level, sc, origin, rot, palette, pieces, null);
    }

    /** As {@link #build}; the planned wall cells (port-local) are added to {@code outCells} when it is not null. */
    static int buildCells(ServerLevel level, com.google.gson.JsonObject sc, BlockPos origin, Rotation rot, String palette, List<BoundingBox> pieces, List<Cell> outCells) {
        int sea = level.getSeaLevel();
        int sx = sc.getAsJsonArray("size").get(0).getAsInt(), shoreZ = sc.get("shoreZ").getAsInt();
        var bt = sc.getAsJsonObject("berth");
        int[] berth = {bt.get("x").getAsInt(), bt.get("z").getAsInt(), bt.get("w").getAsInt(), bt.get("d").getAsInt()};
        var roles = Palettes.roles(palette);
        Terrain t = terrain(level, origin, rot, pieces);
        List<Cell> cells = plan(sx, shoreZ, berth, t);
        if (outCells != null) outCells.addAll(cells);
        Block stone = Palettes.block(roles.get("stone")), aged = Palettes.block(roles.get("stone_aged")), stairs = Palettes.block(roles.get("stone_stairs")), post = Palettes.block(roles.get("wall"));
        BlockPos dirW = StructureTemplate.transform(new BlockPos(0, 0, 1), Mirror.NONE, rot, BlockPos.ZERO);
        Direction toWater = Direction.fromDelta(dirW.getX(), 0, dirW.getZ());
        int n = 0;
        java.util.Map<Long, Integer> wallTop = new java.util.HashMap<>();
        for (Cell c : cells) {
            BlockPos p = StructureTemplate.transform(new BlockPos(c.lx(), 0, c.lz()), Mirror.NONE, rot, BlockPos.ZERO).offset(origin.getX(), 0, origin.getZ());
            if (c.kind() == Kind.STEP) {
                // landing: wl-block (top 1 above the water's top layer) in the first water cell, stairs up the wall top
                Integer wt = wallTop.get(key(c.lx(), c.lz() - 1));
                if (wt == null) continue;
                int top = wt;
                if (top <= sea - 1) continue;                       // wall top at the water: nothing to climb
                int run = top - sea + 1;                            // stair cells: the wall row, then one per block above the surface
                if (run > 3) continue;
                boolean ok = true;
                for (int j = 1; j <= run; j++) {
                    BlockPos wp = p.relative(toWater, j - 1);
                    ok &= level.getFluidState(new BlockPos(wp.getX(), sea - 1, wp.getZ())).is(net.minecraft.tags.FluidTags.WATER);
                }
                if (!ok) continue;
                for (int j = 0; j < run; j++) {
                    BlockPos wp = p.relative(toWater, j - 1);
                    BlockPos sp = new BlockPos(wp.getX(), top - j, wp.getZ());
                    BlockState st = stairs.defaultBlockState();
                    if (st.hasProperty(BlockStateProperties.HORIZONTAL_FACING)) st = st.setValue(BlockStateProperties.HORIZONTAL_FACING, toWater.getOpposite());
                    level.setBlock(sp, st, 2);
                    for (int y = sp.getY() + 1; y <= top + 2; y++) level.setBlock(new BlockPos(sp.getX(), y, sp.getZ()), net.minecraft.world.level.block.Blocks.AIR.defaultBlockState(), 2);
                    n++;
                }
                BlockPos wl = p.relative(toWater, run - 1);
                level.setBlock(new BlockPos(wl.getX(), sea - 1, wl.getZ()), stone.defaultBlockState(), 2);
                n++;
                continue;
            }
            int top = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, p.getX(), p.getZ()) - 1;
            wallTop.put(key(c.lx(), c.lz()), top);
            for (int y = top; y >= sea - 3; y--) {
                BlockPos bp = new BlockPos(p.getX(), y, p.getZ());
                if (y < top && !level.getBlockState(bp).canBeReplaced() && !PortManager.natural(level.getBlockState(bp))) break;
                boolean old = y < top && Moss.at(level.getSeed(), p.getX(), y, p.getZ());
                level.setBlock(bp, (old ? aged : stone).defaultBlockState(), 2);
                n++;
            }
            if (c.kind() == Kind.POST) {
                BlockPos up = new BlockPos(p.getX(), top + 1, p.getZ());
                if (level.getBlockState(up).isAir() || level.getBlockState(up).canBeReplaced()) { level.setBlock(up, post.defaultBlockState(), 2); n++; }
            }
            if (c.kind() == Kind.WALL && ropeColumn(c.lx(), sx) && RopePoints.stand(level, new BlockPos(p.getX(), top, p.getZ()))) n++;
        }
        return n;
    }
}
