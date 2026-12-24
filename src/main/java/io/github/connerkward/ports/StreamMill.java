package io.github.connerkward.ports;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.core.HolderLookup;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.LevelReader;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.Half;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.Predicate;

/**
 * The stream mill (DECISIONS 2026-12-09; a copy of canal-towns' StreamMill with ports' palette lookup, kept in step by hand: two jars, no shared library): a Create water wheel standing IN a natural stream or river that has a current, with the mill
 * house on the bank. Nothing is dug and no water is added: the wheel reads the current the water already has.
 *
 * <p>What a Create wheel needs (Create 6.0.10 {@code WaterWheelBlockEntity.determineAndApplyFlowScore}, read from the jar): every 60 ticks it
 * calls {@code FluidState.getFlow} on the cells of its ring (small wheel: the 4 neighbours in its plane; large wheel: the 12 cells at
 * distance 2 in its plane), projects the vector onto the wheel plane, normalises it, and counts +-1 per cell whose direction is within 60 degrees
 * of the paddle motion there. Any non-zero total turns it: speed = sign * 8 / size (small 8, large 4). Source water counts; it does not have to be a
 * flowing block. So the wheel's axis must be horizontal and across the current, and the cells under it must carry a current.</p>
 *
 * <p>What Streams Reflowing gives (measured in game, docs/experiments/2026-12-09-stream-mill.md): its streams are ordinary water SOURCE blocks (a
 * few steps of flowing and falling water), and {@code getFlow} on those cells returns the stream's own downstream vector, a smooth direction that
 * is often diagonal, not a block-level flow. With "Vanilla rivers flow too" (default) the same holds for river-biome water. A wheel placed over such
 * a cell therefore reads a real current. {@link #flow} is the one place that reads it, exactly as Create does.</p>
 *
 * <p>Siting ({@link #find}): scans the loaded surface water around a centre for a cell whose current is aligned with an axis (within 30 degrees), has
 * a flat run of water 3 cells long under the wheel and a straight 9 cell reach (a bend is refused), with dry bank on one side wide enough for the
 * house. The wheel stands against the bank on the stream's edge column; large wheel (centre 2 above the water surface, reading the three surface cells
 * under it) when the run allows, else a small wheel (centre 1 above the surface). The house is 7 along the stream by 6 away from it: stone ground
 * storey, timber upper storey, stair roof, no glass; the wheel axle passes through the stream wall to a gearbox and a millstone. Materials are the
 * village style's roles from the shared palette table.</p>
 */
final class StreamMill {
    private StreamMill() {}

    static final int HALF = 3, DEPTH = 6;               // house: u -3..3 along the stream, v 1..6 away from it
    static final double MAX_SKEW = 0.58;
    /** Test hook (/canaltowns streammill ... small): skip the large wheel. */
    static volatile boolean forceSmall;                // tan 30 degrees: current within 30 degrees of the axis

    /** A site: wheel centre column on the stream edge, the stream's downstream axis, the way to the bank, the water surface y. */
    record Spot(BlockPos wheel, boolean large, Direction flow, Direction bank, int waterY, int predicted, double score, String why) {
        int floorY() { return large ? waterY + 2 : waterY + 1; }   // standing level = wheel centre y
        BlockPos at(int u, int v, int y) {
            return new BlockPos(wheel.getX() + flow.getStepX() * u + bank.getStepX() * v, y, wheel.getZ() + flow.getStepZ() * u + bank.getStepZ() * v);
        }
        BoundingBox box() {
            BlockPos a = at(-HALF - 1, 0, waterY - 3), b = at(HALF + 1, DEPTH + 2, floorY() + 9);
            return BoundingBox.fromCorners(a, b);
        }
    }

    // ---------------------------------------------------------------------------------------------------- reading the world

    /** The current at a cell exactly as Create reads it. */
    static Vec3 flow(BlockGetter level, BlockPos p) {
        FluidState fs = level.getFluidState(p);
        return fs.isEmpty() ? Vec3.ZERO : fs.getFlow(level, p);
    }

    private static Vec3 rotate90(Vec3 v, Direction.Axis a) {
        return switch (a) { case X -> new Vec3(v.x, -v.z, v.y); case Y -> new Vec3(v.z, v.y, -v.x); case Z -> new Vec3(-v.y, v.x, v.z); };
    }

    /** Create's flow score for a wheel centred at {@code c} with horizontal axis {@code axis} (same arithmetic as determineAndApplyFlowScore). */
    static int predictScore(BlockGetter level, BlockPos c, Direction.Axis axis, boolean large) {
        List<BlockPos> offs = new ArrayList<>();
        for (Direction d : Direction.values()) {
            if (d.getAxis() == axis) continue;
            if (!large) { offs.add(BlockPos.ZERO.relative(d)); continue; }
            BlockPos cen = BlockPos.ZERO.relative(d, 2);
            offs.add(cen);
            for (Direction d2 : Direction.values())
                if (d2.getAxis() != axis && d2.getAxis() != d.getAxis()) offs.add(cen.relative(d2));
        }
        Vec3 plane = new Vec3(1, 1, 1).subtract(Vec3.atLowerCornerOf(Direction.get(Direction.AxisDirection.POSITIVE, axis).getNormal()));
        int score = 0;
        for (BlockPos o : offs) {
            Vec3 f = flow(level, c.offset(o)).multiply(plane);
            if (f.lengthSqr() == 0) continue;
            f = f.normalize();
            Vec3 pm = rotate90(Vec3.atLowerCornerOf(o).normalize(), axis);
            double dot = f.dot(pm);
            if (Math.abs(dot) > 0.5) score += (int) Math.signum(dot);
        }
        return score;
    }

    /** y of the top block of a column, or Integer.MIN_VALUE if its chunk is not loaded / generated here. */
    private static int surfaceY(LevelReader level, int x, int z) {
        if (!level.hasChunk(x >> 4, z >> 4)) return Integer.MIN_VALUE;
        return level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z) - 1;
    }

    /** y of the top block of the column when it is water (not under leaves or ice), else Integer.MIN_VALUE. Loaded chunks only. */
    static int waterTop(LevelReader level, int x, int z) {
        int y = surfaceY(level, x, z);
        if (y == Integer.MIN_VALUE) return y;
        BlockState s = level.getBlockState(new BlockPos(x, y, z));
        return s.is(Blocks.WATER) ? y : Integer.MIN_VALUE;
    }

    /** y of the top solid ground of a dry column (trees ignored), or Integer.MIN_VALUE if it is water, unloaded or void. */
    static int groundTop(LevelReader level, int x, int z) {
        int y = surfaceY(level, x, z);
        if (y == Integer.MIN_VALUE) return y;
        BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos(x, y, z);
        for (int guard = 0; guard < 40 && y > level.getMinBuildHeight(); guard++, y--) {
            BlockState s = level.getBlockState(m.setY(y));
            if (!s.getFluidState().isEmpty()) return Integer.MIN_VALUE;
            if (s.isAir() || s.is(BlockTags.LEAVES) || s.is(BlockTags.LOGS) || s.canBeReplaced() || s.is(BlockTags.FLOWERS)) continue;
            return y;
        }
        return Integer.MIN_VALUE;
    }

    // ---------------------------------------------------------------------------------------------------- siting

    /**
     * Best site within {@code radius} of {@code centre} on the loaded surface, or null. {@code blocked} says whether a column is taken by another
     * structure. {@code why} (length 8) counts rejections: [0] no current / not axis aligned, [1] run not flat or not straight, [2] no dry bank,
     * [3] house footprint wet or too steep, [4] blocked, [5] wheel cells not clear, [6] score would be zero, [7] candidates.
     */
    static Spot find(LevelReader level, BlockPos centre, int radius, Predicate<BoundingBox> blocked, int[] why) {
        List<Spot> cands = new ArrayList<>();
        for (int x = centre.getX() - radius; x <= centre.getX() + radius; x++)
            for (int z = centre.getZ() - radius; z <= centre.getZ() + radius; z++) {
                int w = waterTop(level, x, z);
                if (w == Integer.MIN_VALUE) continue;
                BlockPos p = new BlockPos(x, w, z);
                Vec3 f = flow(level, p);
                double ax = Math.abs(f.x), az = Math.abs(f.z), dom = Math.max(ax, az), minor = Math.min(ax, az);
                if (dom < 0.02 || minor > MAX_SKEW * dom) { why[0]++; continue; }
                Direction down = ax >= az ? (f.x > 0 ? Direction.EAST : Direction.WEST) : (f.z > 0 ? Direction.SOUTH : Direction.NORTH);
                for (Direction bank : new Direction[]{down.getClockWise(), down.getCounterClockWise()}) {
                    Spot sp = consider(level, p, w, down, bank, why);
                    if (sp == null) continue;
                    BoundingBox bb = sp.box();
                    if (blocked != null && blocked.test(bb)) { why[4]++; continue; }
                    why[7]++;
                    cands.add(new Spot(sp.wheel, sp.large, sp.flow, sp.bank, sp.waterY, sp.predicted,
                            sp.score + 0.05 * Math.hypot(x - centre.getX(), z - centre.getZ()), sp.why));
                }
            }
        cands.sort(Comparator.comparingDouble(Spot::score));
        return cands.isEmpty() ? null : cands.get(0);
    }

    /** One candidate: wheel on water cell {@code p} (surface y w), stream flowing {@code down}, bank on the {@code bank} side. */
    private static Spot consider(LevelReader level, BlockPos p, int w, Direction down, Direction bank, int[] why) {
        // a dry bank column beside the wheel column, its ground between the water surface and +3
        for (int k = -2; k <= 2; k++) {
            BlockPos c = p.relative(down, k), b = c.relative(bank);
            int g = groundTop(level, b.getX(), b.getZ());
            if (g == Integer.MIN_VALUE || g < w || g > w + 3) { why[2]++; return null; }
        }
        // straight, flat run: surface water at w under the wheel (k -1..1), water within one block of w for k -4..4, current within 30 degrees of down
        for (int k = -4; k <= 4; k++) {
            BlockPos c = p.relative(down, k);
            int wt = waterTop(level, c.getX(), c.getZ());
            if (wt == Integer.MIN_VALUE || Math.abs(wt - w) > (Math.abs(k) <= 1 ? 0 : 1)) { why[1]++; return null; }
            Vec3 f = flow(level, new BlockPos(c.getX(), wt, c.getZ()));
            double along = f.x * down.getStepX() + f.z * down.getStepZ();
            double h = Math.hypot(f.x, f.z);
            if (h < 0.02 || along / h < 0.85) { why[1]++; return null; }
            // the edge column stays at the bank: the cell beyond is dry (no bend away from the bank)
            if (Math.abs(k) <= 3) {
                int g = groundTop(level, c.getX() + bank.getStepX(), c.getZ() + bank.getStepZ());
                if (g == Integer.MIN_VALUE) { why[2]++; return null; }
            }
        }
        // wheel choice: large when the three surface cells give a score, else small
        Direction.Axis axis = bank.getAxis();
        boolean large = true;
        int yc = w + 2;
        BlockPos centre = new BlockPos(p.getX(), yc, p.getZ());
        int pred = forceSmall ? 0 : predictScore(level, centre, axis, true);
        if (pred == 0) {
            large = false; yc = w + 1; centre = new BlockPos(p.getX(), yc, p.getZ());
            pred = predictScore(level, centre, axis, false);
            if (pred == 0) { why[6]++; return null; }
        }
        // the wheel's own cells are clear air above the water (the structure blocks go there)
        int r = large ? 1 : 0;
        for (int k = -r; k <= r; k++) for (int dy = -r; dy <= r; dy++) {
            BlockPos q = centre.relative(down, k).above(dy);
            BlockState s = level.getBlockState(q);
            if (!(s.isAir() || s.canBeReplaced() || s.is(BlockTags.LEAVES)) || !s.getFluidState().isEmpty()) { why[5]++; return null; }
        }
        // the house footprint: dry ground within -2..+5 of the water, not too much to cut
        Spot spot = new Spot(new BlockPos(p.getX(), yc, p.getZ()), large, down, bank, w, pred, 0, "");
        int floorTop = spot.floorY() - 1;
        double cost = 0; int n = 0;
        for (int u = -HALF; u <= HALF; u++) for (int v = 1; v <= DEPTH; v++) {
            BlockPos q = spot.at(u, v, 0);
            int g = groundTop(level, q.getX(), q.getZ());
            if (g == Integer.MIN_VALUE || g < w - 2 || g > w + 5) { why[3]++; return null; }
            cost += g > floorTop ? (g - floorTop) * 1.0 : (floorTop - g) * 0.5;
            n++;
        }
        double score = cost / n * 10 + (large ? 0 : 6);
        return new Spot(spot.wheel, large, down, bank, w, pred, score,
                String.format("%s wheel, water y=%d, flow %s, bank %s, score %+d, earthwork %.1f/col", large ? "large" : "small", w, down, bank, pred, cost / n));
    }

    // ---------------------------------------------------------------------------------------------------- building

    private static final java.util.Set<String> BANNED = java.util.Set.of("white", "quartz", "snow_block", "glass");

    private static Block role(String style, String role, Block fallback) {
        String v = Palettes.roles(style).get(role);
        if (v == null) return fallback;
        Block b = BuiltInRegistries.BLOCK.get(ResourceLocation.parse(v.contains(":") ? v : "minecraft:" + v));
        if (b == Blocks.AIR) return fallback;
        ResourceLocation id = BuiltInRegistries.BLOCK.getKey(b);
        for (String bad : BANNED) if (id.getPath().contains(bad)) return fallback;
        return b;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static BlockState with(BlockState s, String prop, Comparable value) {
        for (Property p : s.getProperties()) if (p.getName().equals(prop)) return s.setValue(p, value);
        return s;
    }

    /** Writes inside {@code clip} only (null = everywhere): worldgen calls build once per chunk of the piece. */
    private static final class W {
        final LevelAccessor level; final BoundingBox clip;
        W(LevelAccessor level, BoundingBox clip) { this.level = level; this.clip = clip; }
        boolean in(BlockPos p) { return clip == null || clip.isInside(p); }
        void put(BlockPos p, BlockState s) { if (in(p)) level.setBlock(p, s, Block.UPDATE_CLIENTS); }
        BlockState get(BlockPos p) { return in(p) ? level.getBlockState(p) : Blocks.BEDROCK.defaultBlockState(); }
    }

    private static Block create(String name) { return BuiltInRegistries.BLOCK.get(ResourceLocation.fromNamespaceAndPath("create", name)); }

    static boolean createLoaded() { return create("large_water_wheel") != Blocks.AIR; }

    /** Village mill: gearbox right behind the wall (2 rows from the wheel), nothing under the floor. */
    static BlockPos build(LevelAccessor level, Spot sp, String style) { return build(level, sp, style, null, 2, Integer.MAX_VALUE); }

    /**
     * Place the mill (or, with {@code clip}, the part of it inside that box). {@code gearV}: rows from the wheel to the gearbox column (the
     * axle runs through the house as shafts to it). {@code riserBottom}: if below the floor, a vertical shaft runs from there up into the gearbox
     * (the river-town drawbridge's trunk riser meets it). Returns the wheel position, or null if Create is missing.
     */
    static BlockPos build(LevelAccessor level, Spot sp, String style, BoundingBox clip, int gearV, int riserBottom) {
        Block largeWheel = create("large_water_wheel"), smallWheel = create("water_wheel"), shaft = create("andesite_encased_shaft"),
                plainShaft = create("shaft"), gearbox = create("gearbox"), millstone = create("millstone");
        if (largeWheel == Blocks.AIR || shaft == Blocks.AIR) return null;
        W w = new W(level, clip);
        Block planksB = role(style, "planks", Blocks.OAK_PLANKS), logB = role(style, "log", Blocks.OAK_LOG), stoneB = role(style, "stone", Blocks.COBBLESTONE);
        BlockState planks = planksB.defaultBlockState(), log = logB.defaultBlockState(), stone = stoneB.defaultBlockState();
        BlockState door = role(style, "door", Blocks.OAK_DOOR).defaultBlockState();
        BlockState trap = role(style, "trapdoor", Blocks.OAK_TRAPDOOR).defaultBlockState();
        BlockState roofSt = role(style, "roof", Blocks.OAK_STAIRS).defaultBlockState();
        BlockState roofSlab = role(style, "roof_slab", Blocks.OAK_SLAB).defaultBlockState();
        Block inner = Palettes.roofField(style);
        BlockState fieldSt = inner == null ? roofSt : inner.defaultBlockState(); // inside the rim
        BlockState path = role(style, "path", Blocks.DIRT_PATH).defaultBlockState();
        BlockState torch = role(style, "light", Blocks.TORCH).defaultBlockState();
        BlockState air = Blocks.AIR.defaultBlockState();

        Direction f = sp.flow(), s = sp.bank();
        int S = sp.floorY();
        // 1. clear the volume above the floor, house and wheel
        for (int u = -HALF - 1; u <= HALF + 1; u++) for (int v = 0; v <= DEPTH + 1; v++)
            for (int y = S; y <= S + 10; y++) {
                BlockPos q = sp.at(u, v, y);
                if (!w.in(q)) continue;
                BlockState cur = level.getBlockState(q);
                if (!cur.isAir() && cur.getFluidState().isEmpty()) w.put(q, air);
            }
        // 2. foundation: floor layer at S-1, a stone plinth below it down to something solid
        for (int u = -HALF; u <= HALF; u++) for (int v = 1; v <= DEPTH; v++) {
            w.put(sp.at(u, v, S - 1), planks);
            for (int y = S - 2; y >= S - 30; y--) {
                BlockPos q = sp.at(u, v, y);
                if (!w.in(q)) continue;
                BlockState cur = level.getBlockState(q);
                if (!cur.isAir() && cur.getFluidState().isEmpty() && !cur.canBeReplaced() && !cur.is(BlockTags.LEAVES) && !cur.is(BlockTags.LOGS)) break;
                w.put(q, stone);
            }
        }
        // 3. walls: stone ground storey (S..S+2), timber upper storey (S+3..S+4); log corner posts; v=1 is the stream wall, v=6 the back wall
        for (int u = -HALF; u <= HALF; u++) for (int v = 1; v <= DEPTH; v++) {
            if (!(Math.abs(u) == HALF || v == 1 || v == DEPTH)) continue;
            boolean corner = Math.abs(u) == HALF && (v == 1 || v == DEPTH);
            for (int y = S; y <= S + 4; y++) w.put(sp.at(u, v, y), corner ? log : y <= S + 2 ? stone : planks);
        }
        // gable ends (v = 1 and v = 6): planks up under the roof stairs
        for (int v : new int[]{1, DEPTH}) for (int u = -HALF + 1; u <= HALF - 1; u++)
            for (int y = S + 5; y <= S + 4 + (HALF - Math.abs(u)); y++) w.put(sp.at(u, v, y), planks);
        // 4. roof: stairs rising toward a slab ridge, one row of overhang at the stream end and at the door end.
        //    A stair's facing is the way it ascends: toward the ridge.
        for (int v = 0; v <= DEPTH + 1; v++) for (int u = -HALF; u <= HALF; u++) {
            int h = S + 5 + (HALF - Math.abs(u));
            if (u == 0) { w.put(sp.at(u, v, h), roofSlab); continue; }
            Direction up = u > 0 ? f.getOpposite() : f;
            w.put(sp.at(u, v, h), with(with(v == 0 || v == DEPTH + 1 || Math.abs(u) == HALF ? roofSt : fieldSt, "facing", up), "half", Half.BOTTOM));
        }
        // 5. openings: door in the back wall, open window gaps in the side walls with trapdoor shutters, torches inside
        BlockPos d0 = sp.at(0, DEPTH, S);
        BlockState dl = with(with(door, "facing", s.getOpposite()), "hinge", net.minecraft.world.level.block.state.properties.DoorHingeSide.LEFT);
        w.put(d0, with(dl, "half", net.minecraft.world.level.block.state.properties.DoubleBlockHalf.LOWER));
        w.put(d0.above(), with(dl, "half", net.minecraft.world.level.block.state.properties.DoubleBlockHalf.UPPER));
        w.put(sp.at(0, DEPTH + 1, S - 1), path);
        w.put(sp.at(0, DEPTH + 2, S - 1), path);
        for (int su : new int[]{-HALF, HALF}) for (int v : new int[]{3, 4}) {
            w.put(sp.at(su, v, S + 1), air);
            Direction out = su > 0 ? f : f.getOpposite();
            w.put(sp.at(su + (su > 0 ? 1 : -1), v, S + 1), with(with(with(trap, "facing", out), "open", true), "half", Half.BOTTOM));
            w.put(sp.at(su, v, S + 3), air);
        }
        w.put(sp.at(2, 5, S), torch);
        w.put(sp.at(-2, 5, S), torch);
        // 6. the wheel, its axle through the stream wall, shafts to the gearbox column, gearbox and millstone
        BlockPos wc = sp.wheel();
        Direction.Axis axle = s.getAxis();
        BlockState ws = (sp.large() ? largeWheel : smallWheel).defaultBlockState();
        ws = sp.large() ? with(ws, "axis", axle) : with(ws, "facing", s);
        w.put(wc, ws);
        if (w.in(wc)) {
            BlockEntity be = level.getBlockEntity(wc);
            if (be != null) {
                HolderLookup.Provider reg = level.registryAccess();
                CompoundTag t = be.saveWithoutMetadata(reg);
                t.put("Material", NbtUtils.writeBlockState(planks));
                be.loadWithComponents(t, reg);
                be.setChanged();
            }
        }
        w.put(sp.at(0, 1, S), with(shaft.defaultBlockState(), "axis", axle));
        for (int v = 2; v < gearV; v++) w.put(sp.at(0, v, S), with(plainShaft.defaultBlockState(), "axis", axle));
        w.put(sp.at(0, gearV, S), with(gearbox.defaultBlockState(), "axis", f.getAxis()));
        w.put(sp.at(0, gearV, S + 1), millstone.defaultBlockState());
        for (int y = Math.max(riserBottom, S - 6); y <= S - 1 && riserBottom < S - 1; y++) w.put(sp.at(0, gearV, y), with(plainShaft.defaultBlockState(), "axis", Direction.Axis.Y));
        if (w.in(wc) && largeWheel == level.getBlockState(wc).getBlock()) level.scheduleTick(wc, largeWheel, 1);
        return wc;
    }

    /** The measured result of a placed mill: block-entity Speed and FlowScore of the wheel (read back from the live block entity). */
    static String readout(LevelAccessor level, BlockPos wheel) {
        BlockEntity be = level.getBlockEntity(wheel);
        if (be == null) return "no block entity at " + wheel.toShortString();
        CompoundTag t = be.saveWithoutMetadata(level.registryAccess());
        return "FlowScore " + t.getInt("FlowScore") + " Speed " + t.getFloat("Speed");
    }

    /**
     * The mill site whose wheel stands on water cell {@code water} (surface y = its y), the stream flowing along {@code bank}'s perpendicular axis
     * in the direction of the current there, bank on the {@code bank} side. Same checks as {@link #find}; for a caller that already knows where
     * the mill goes (a river town's mill slot). null if the cell has no usable current.
     */
    static Spot siteAt(LevelReader level, BlockPos water, Direction bank, int[] why) {
        Vec3 f = flow(level, water);
        Direction.Axis fa = bank.getClockWise().getAxis();
        double along = fa == Direction.Axis.X ? f.x : f.z;
        if (Math.abs(along) < 0.02) { why[0]++; return null; }
        Direction down = Direction.fromAxisAndDirection(fa, along > 0 ? Direction.AxisDirection.POSITIVE : Direction.AxisDirection.NEGATIVE);
        return consider(level, water, water.getY(), down, bank, why);
    }
}
