package io.github.connerkward.ports;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobSpawnType;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.npc.VillagerType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

/**
 * Dock-first port town (flag {@code dockTown}, default off; Q108): builds the {@link DockTownPlan} into the world. One large dock
 * (a 15x9 stone plaza, a 7-wide plank pier on log piles, our quay landing steps either side), a 7-wide spine road straight inland
 * with one-block stair steps over a plan-time height profile, a market square on the spine, two cross streets, buildings from the
 * harbour kit slotted flush on the street line with their doors on it, and at the inland end a flat reserved plot (for a stable / inn)
 * with a gate the caravan-roads graph attaches to ({@link DockTownData}, {@link DockTownRoads}).
 *
 * <p>Server thread, loaded chunks only (the command loads the area first).
 */
final class DockTown {
    private DockTown() {}

    record Result(boolean ok, String log, BlockPos centre, BlockPos gate, BoundingBox plot, String kind, BlockPos water, String inland) {}

    static final int PLOT_ROWS = 12, PLOT_HALF = 7;
    private static final String[] POOL = {"cottage", "cottage", "cottage", "house_tall", "house_tall", "house_wide", "house_wide", "tavern", "fish_market", "net_loft", "chandlery", "harbourmaster"};
    private static final Map<String, Integer> MAX = Map.of("tavern", 2, "fish_market", 1, "net_loft", 1, "chandlery", 1, "harbourmaster", 1);

    /** Terrain read through the level. */
    static final class LevelLand implements DockTownPlan.Land {
        final ServerLevel level;
        final List<BoundingBox> avoid;
        final Map<Long, Integer> gc = new HashMap<>();
        LevelLand(ServerLevel level, List<BoundingBox> avoid) { this.level = level; this.avoid = avoid; }
        public int sea() { return level.getSeaLevel(); }
        public boolean loaded(int x, int z) { return PortManager.loaded(level, x, z); }
        public int ground(int x, int z) {
            return gc.computeIfAbsent(BlockPos.asLong(x, 0, z), k -> PortManager.realTop(level, x, z));
        }
        public int depth(int x, int z) {
            if (level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z) != level.getSeaLevel()) return 0;
            if (!level.getFluidState(new BlockPos(x, level.getSeaLevel() - 1, z)).is(FluidTags.WATER)) return 0;
            return Math.max(1, level.getSeaLevel() - level.getHeight(Heightmap.Types.OCEAN_FLOOR, x, z));
        }
        public boolean blocked(int x, int z) { return PortManager.inAny(avoid, x, z); }
        void forget(int x, int z) { gc.remove(BlockPos.asLong(x, 0, z)); }
    }

    /** Builds a dock town at the best site within {@code radius} of (cx, cz). Chunks must be loaded. */
    static Result build(ServerLevel level, int cx, int cz, int radius, long seed) {
        int sea = level.getSeaLevel();
        List<BoundingBox> avoid = PortManager.buildingBoxes(level, (cx - radius - 40) >> 4, (cz - radius - 40) >> 4, (cx + radius + 40) >> 4, (cz + radius + 40) >> 4, true);
        LevelLand land = new LevelLand(level, avoid);
        Map<String, Integer> tally = new HashMap<>();
        DockTownPlan.DEBUG.clear();
        DockTownPlan.Site site = DockTownPlan.search(land, cx, cz, radius, tally);
        if (site == null) return new Result(false, "no site within " + radius + " of " + cx + "," + cz + ": " + tally + " " + DockTownPlan.DEBUG, null, null, null, "", null, "");
        DockTownPlan.Frame f = site.f();
        Rotation rot = null;
        for (Rotation r : Rotation.values()) {
            BlockPos w = StructureTemplate.transform(new BlockPos(0, 0, 1), Mirror.NONE, r, BlockPos.ZERO);
            BlockPos s = StructureTemplate.transform(new BlockPos(1, 0, 0), Mirror.NONE, r, BlockPos.ZERO);
            if (w.getX() == f.wx() && w.getZ() == f.wz() && s.getX() == f.sx() && s.getZ() == f.sz()) rot = r;
        }
        if (rot == null) return new Result(false, "frame/rotation mismatch", null, null, null, "", null, "");
        String biome = level.getBiome(new BlockPos(f.ox(), sea, f.oz())).unwrapKey().map(k -> k.location().toString()).orElse("minecraft:plains");
        String pal = Palettes.styleId(null, null, biome, Palettes.loadedMods());
        Ctx c = new Ctx(level, land, site, rot, pal, avoid, new Random(seed ^ (f.ox() * 31L + f.oz())));
        StringBuilder log = new StringBuilder();
        log.append("site ").append(f.ox()).append(',').append(f.oz()).append(" water ").append(f.wx()).append(',').append(f.wz()).append(" kind ").append(site.kind())
                .append(" ").append(site.why()).append(" h0 ").append(site.h0()).append(" pal ").append(pal);
        // the private pack can swap in an imported piece set (DockTownPns); the public build has a stub that always says no, so our kit is used
        if (DockTownPns.available(level)) return DockTownPns.build(c, log, seed);

        dock(c, log);
        List<DockTownPlan.Street> streets = new ArrayList<>();
        streets.add(site.spine());
        streets.addAll(site.sides());
        for (DockTownPlan.Street st : streets) {
            layStreet(c, st);
            int e = st.n() - 1;
            c.part(st.name() + " street", st.cx(0, -st.hw()), st.h()[0], st.cz(0, -st.hw()), st.cx(e, st.hw()), st.h()[e] + 3, st.cz(e, st.hw()));
        }
        market(c, log);
        BoundingBox plot = plot(c, log);
        int built = 0;
        for (DockTownPlan.Street st : streets) built += frontage(c, st, st == site.spine() ? st.n() - PLOT_ROWS - 1 : st.n());
        log.append(" | buildings ").append(built).append(" ").append(c.names).append(", lamps ").append(lamps(c, streets)).append(", villagers ").append(c.villagers);
        int ek = site.spine().n() - 1;
        BlockPos gate = new BlockPos(site.spine().cx(ek, 0), site.spine().h()[ek] + 1, site.spine().cz(ek, 0));
        BlockPos centre = new BlockPos(f.x(0, site.vF() - DockTownPlan.PD - 14), site.h0() + 1, f.z(0, site.vF() - DockTownPlan.PD - 14));
        log.append(" | DOCKTOWN [").append(String.join(",", c.parts)).append("]");
        BlockPos water = new BlockPos(f.x(0, site.vF() + site.pl() + 2), sea, f.z(0, site.vF() + site.pl() + 2));
        return new Result(true, log.toString(), centre, gate, plot, site.kind(), water, Direction.fromDelta(-f.wx(), 0, -f.wz()).getName());
    }

    // ---- context ----

    static final class Ctx {
        final ServerLevel level;
        final LevelLand land;
        final DockTownPlan.Site site;
        final DockTownPlan.Frame f;
        final Rotation rot;
        final String pal;
        final List<BoundingBox> avoid;
        final Random rnd;
        final int sea;
        final Set<Long> road = new HashSet<>();     // street, plaza, square, plot columns
        final Set<Long> used = new HashSet<>();     // building bodies
        final Set<Long> doors = new HashSet<>();    // door cells (lamps keep clear)
        final Map<String, Integer> count = new HashMap<>();
        final List<String> names = new ArrayList<>();
        final List<String> parts = new ArrayList<>();   // ["name",x0,y0,z0,x1,y1,z1] for the town viewer
        int villagers;
        final BlockState stone, aged, alt, stairs, pathB, fence, plank, log, plinth;

        Ctx(ServerLevel level, LevelLand land, DockTownPlan.Site site, Rotation rot, String pal, List<BoundingBox> avoid, Random rnd) {
            this.level = level; this.land = land; this.site = site; this.f = site.f(); this.rot = rot; this.pal = pal; this.avoid = avoid; this.rnd = rnd; this.sea = level.getSeaLevel();
            stone = HarbourKit.role(pal, "stone").defaultBlockState();
            aged = HarbourKit.role(pal, "stone_aged").defaultBlockState();
            BlockState a = HarbourKit.role(pal, "stone_alt").defaultBlockState();
            String id = net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(a.getBlock()).getPath();
            alt = id.contains("calcite") || id.contains("diorite") || id.contains("white") || id.contains("quartz") || id.contains("snow") ? stone : a;
            stairs = HarbourKit.role(pal, "stone_stairs").defaultBlockState();
            pathB = HarbourKit.role(pal, "path").defaultBlockState();
            fence = HarbourKit.role(pal, "fence").defaultBlockState();
            plank = HarbourKit.role(pal, "planks").defaultBlockState();
            log = HarbourKit.role(pal, "log").defaultBlockState();
            plinth = stone;
        }

        void part(String name, int x0, int y0, int z0, int x1, int y1, int z1) {
            parts.add("[\"" + name + "\"," + Math.min(x0, x1) + "," + y0 + "," + Math.min(z0, z1) + "," + Math.max(x0, x1) + "," + y1 + "," + Math.max(z0, z1) + "]");
        }

        long key(int x, int z) { return BlockPos.asLong(x, 0, z); }
        BlockPos w(int u, int v, int y) { return new BlockPos(f.x(u, v), y, f.z(u, v)); }
    }

    // ---- terrain helpers ----

    static void clearAbove(Ctx c, int x, int z, int y, int height) {
        BlockPos.MutableBlockPos mp = new BlockPos.MutableBlockPos();
        int top = Math.max(c.level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z) - 1, y);
        for (int yy = top; yy > y; yy--) {
            BlockState st = c.level.getBlockState(mp.set(x, yy, z));
            if (!st.isAir() && PortManager.natural(st)) c.level.setBlock(mp, Blocks.AIR.defaultBlockState(), 2);
        }
        for (int k = 1; k <= height; k++) {
            BlockState st = c.level.getBlockState(mp.set(x, y + k, z));
            if (!st.isAir() && (PortManager.natural(st) || st.canBeReplaced())) c.level.setBlock(mp, Blocks.AIR.defaultBlockState(), 2);
        }
    }

    /** Makes the column's top block at y: cut natural ground above, build natural ground below, set {@code top}. */
    static void level(Ctx c, int x, int z, int y, BlockState top, boolean fillWater) {
        BlockPos.MutableBlockPos mp = new BlockPos.MutableBlockPos();
        int gy = PortManager.realTop(c.level, x, z);
        clearAbove(c, x, z, y, 3);
        if (gy != Integer.MIN_VALUE && gy < y) {
            BlockState cap = c.level.getBlockState(mp.set(x, gy, z));
            BlockState fill = PortManager.fillUnder(PortManager.ownCap(cap) != null ? cap : Blocks.GRASS_BLOCK.defaultBlockState());
            for (int yy = gy + 1; yy < y; yy++) {
                BlockState st = c.level.getBlockState(mp.set(x, yy, z));
                if (st.isAir() || st.canBeReplaced() || st.getFluidState().is(FluidTags.WATER) || PortManager.natural(st) && !PortManager.terrain(st)) c.level.setBlock(mp, fill, 2);
            }
            if (fillWater) for (int yy = gy; yy < y; yy++) {
                BlockState st = c.level.getBlockState(mp.set(x, yy, z));
                if (st.getFluidState().is(FluidTags.WATER)) c.level.setBlock(mp, c.plinth, 2);
            }
        } else if (gy == Integer.MIN_VALUE) {
            for (int yy = y - 1; yy > y - 12; yy--) {
                BlockState st = c.level.getBlockState(mp.set(x, yy, z));
                if (st.isAir() || st.canBeReplaced() || st.getFluidState().is(FluidTags.WATER)) c.level.setBlock(mp, c.plinth, 2); else break;
            }
        }
        c.level.setBlock(mp.set(x, y, z), top, 2);
        c.land.forget(x, z);
    }

    /** Two rings around a world box: ground more than {@code ring} from the pad is cut / built up to it (natural dry ground only). */
    static void grade(Ctx c, int x0, int z0, int x1, int z1, int pad) {
        for (int x = x0 - 2; x <= x1 + 2; x++) for (int z = z0 - 2; z <= z1 + 2; z++) {
            int ring = Math.max(Math.max(x0 - x, x - x1), Math.max(z0 - z, z - z1));
            if (ring > 0) gradeCol(c, x, z, pad, ring);
        }
    }

    private static void gradeCol(Ctx c, int x, int z, int pad, int ring) {
        BlockPos.MutableBlockPos mp = new BlockPos.MutableBlockPos();
        long k = c.key(x, z);
        if (c.road.contains(k) || c.used.contains(k) || PortManager.inAny(c.avoid, x, z) || !PortManager.loaded(c.level, x, z)) return;
        int nat = PortManager.realTop(c.level, x, z);
        if (nat == Integer.MIN_VALUE || nat < c.sea - 1) return;
        if (c.level.getBlockState(mp.set(x, nat + 1, z)).getFluidState().is(FluidTags.WATER)) return;
        int target = PadBlend.target(pad, nat, ring);
        if (target == nat) return;
        BlockState cap = c.level.getBlockState(mp.set(x, nat, z));
        if (PortManager.ownCap(cap) == null) cap = Blocks.GRASS_BLOCK.defaultBlockState();
        if (target < nat) {
            int top = c.level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z) - 1;
            for (int y = top; y > target; y--) {
                BlockState st = c.level.getBlockState(mp.set(x, y, z));
                if (!st.isAir() && PortManager.natural(st)) c.level.setBlock(mp, Blocks.AIR.defaultBlockState(), 2);
            }
            if (PortManager.terrain(c.level.getBlockState(mp.set(x, target, z)))) c.level.setBlock(mp, cap, 2);
        } else {
            BlockState fill = PortManager.fillUnder(cap);
            for (int y = nat + 1; y <= target; y++) {
                BlockState st = c.level.getBlockState(mp.set(x, y, z));
                if (st.isAir() || st.canBeReplaced() || PortManager.natural(st) && !PortManager.terrain(st)) c.level.setBlock(mp, y == target ? cap : fill, 2);
            }
            c.level.setBlock(mp.set(x, nat, z), fill, 2);
        }
        c.land.forget(x, z);
    }

    // ---- dock ----

    private static void dock(Ctx c, StringBuilder log) {
        DockTownPlan.Site s = c.site;
        int vF = s.vF(), h0 = s.h0(), pl = s.pl(), hp = DockTownPlan.PW / 2;
        // plaza: stone, a lighter border, a plank loading deck in the middle; water columns inside are reclaimed on a stone footing
        for (int u = -hp; u <= hp; u++) for (int v = vF - DockTownPlan.PD + 1; v <= vF; v++) {
            BlockPos p = c.w(u, v, h0);
            boolean edge = Math.abs(u) == hp || v == vF || v == vF - DockTownPlan.PD + 1;
            boolean deck = Math.abs(u) <= 2 && v >= vF - 5 && v <= vF - 2;
            int hsh = (p.getX() * 73 + p.getZ() * 151 + u * 7) & 15;
            BlockState top = deck ? c.plank : edge ? (hsh < 9 ? c.alt : c.stone) : hsh < 2 ? c.aged : hsh < 4 ? c.alt : c.stone;
            level(c, p.getX(), p.getZ(), h0, top, true);
            c.road.add(c.key(p.getX(), p.getZ()));
        }
        // bollards and lamps along the quay edge
        for (int u : new int[]{-7, -4, 4, 7}) {
            BlockPos p = c.w(u, vF, h0 + 1);
            c.level.setBlock(p, HarbourKit.role(c.pal, "wall").defaultBlockState(), 2);
            if (Math.abs(u) == 7) { c.level.setBlock(p.above(), c.fence, 2); c.level.setBlock(p.above(2), Blocks.LANTERN.defaultBlockState(), 2); }
        }
        // pier: planks on log piles, rails with boarding gaps, lanterns, bollards
        for (int v = vF + 1; v <= vF + pl; v++) for (int u = -3; u <= 3; u++) {
            BlockPos p = c.w(u, v, h0);
            c.level.setBlock(p, c.plank, 2);
            c.road.add(c.key(p.getX(), p.getZ()));
            boolean pile = (Math.abs(u) == 3 || u == 0) && (v - vF) % 4 == 1;
            if (pile) for (int y = h0 - 1; y > h0 - 40; y--) {
                BlockPos q = new BlockPos(p.getX(), y, p.getZ());
                BlockState st = c.level.getBlockState(q);
                if (st.isAir() || st.getFluidState().is(FluidTags.WATER) || st.canBeReplaced()) c.level.setBlock(q, c.log, 2); else break;
            }
            if (Math.abs(u) == 3) {
                int d = v - vF;
                boolean gap = d == 7 || d == 15 || v == vF + pl;
                if (!gap && v != vF + 1) c.level.setBlock(p.above(), c.fence, 2);
                if (d % 8 == 4) { c.level.setBlock(p.above(), c.fence, 2); c.level.setBlock(p.above(2), c.fence, 2); c.level.setBlock(p.above(3), Blocks.LANTERN.defaultBlockState(), 2); }
            }
        }
        for (int u = -3; u <= 3; u++) c.level.setBlock(c.w(u, vF + pl, h0 + 1), u % 2 == 0 ? c.fence : Blocks.AIR.defaultBlockState(), 2);
        // T-head: the last 3 rows widen to 11 on their own piles (a large dock, ships tie up along the head)
        for (int v = vF + pl - 2; v <= vF + pl; v++) for (int u = -5; u <= 5; u++) {
            if (Math.abs(u) <= 3) continue;
            BlockPos p = c.w(u, v, h0);
            c.level.setBlock(p, c.plank, 2);
            c.road.add(c.key(p.getX(), p.getZ()));
            if (Math.abs(u) == 5 && (v == vF + pl - 2 || v == vF + pl))
                for (int y = h0 - 1; y > h0 - 40; y--) {
                    BlockPos q = new BlockPos(p.getX(), y, p.getZ());
                    BlockState st = c.level.getBlockState(q);
                    if (st.isAir() || st.getFluidState().is(FluidTags.WATER) || st.canBeReplaced()) c.level.setBlock(q, c.log, 2); else break;
                }
            if (Math.abs(u) == 5) c.level.setBlock(p.above(), c.fence, 2);
        }
        for (int u = -5; u <= 5; u++) if (Math.abs(u) > 3) c.level.setBlock(c.w(u, vF + pl, h0 + 1), c.fence, 2);
        // ladders from the water to the deck (walkers who fall in must be able to climb out within a few blocks): the pier end, both T-head
        // ends and the pier's middle on both flanks. Each ladder climbs a log pile carried to the seabed.
        int ladders = 0;
        ladders += ladder(c, c.w(0, vF + pl, 0), c.w(0, vF + pl + 1, 0), dir(c.f.wx(), c.f.wz()), h0);
        for (int side : new int[]{-1, 1}) {
            BlockPos out = dirOf(c, side);
            ladders += ladder(c, c.w(5 * side, vF + pl, 0), c.w(6 * side, vF + pl, 0), dir(c.f.sx() * side, c.f.sz() * side), h0);
            int mid = (pl / 2 / 4) * 4 + 1;   // a row where the pier has a pile on its flank
            ladders += ladder(c, c.w(3 * side, vF + mid, 0), c.w(4 * side, vF + mid, 0), dir(c.f.sx() * side, c.f.sz() * side), h0);
        }
        // landing steps: two flights of stairs from the plaza edge down into the water either side of the pier (stairs climb toward the land)
        int landing = 0;
        for (int u : new int[]{-6, 6}) {
            for (int d = 1; d <= 3; d++) {
                int y = h0 - (d - 1);
                if (y < c.sea - 3) break;
                BlockPos p = c.w(u, vF + d, y);
                BlockState st = c.stairs;
                if (st.hasProperty(BlockStateProperties.HORIZONTAL_FACING)) st = st.setValue(BlockStateProperties.HORIZONTAL_FACING, dir(-c.f.wx(), -c.f.wz()));
                if (st.hasProperty(BlockStateProperties.WATERLOGGED)) st = st.setValue(BlockStateProperties.WATERLOGGED, y < c.sea);
                BlockState cur = c.level.getBlockState(p);
                if (!cur.isAir() && !cur.getFluidState().is(FluidTags.WATER) && !PortManager.natural(cur)) break;
                c.level.setBlock(p, st, 2);
                for (int k = y + 1; k <= h0 + 1; k++) { BlockPos q = c.w(u, vF + d, k); if (c.level.getBlockState(q).getFluidState().is(FluidTags.WATER)) c.level.setBlock(q, k <= c.sea - 1 ? Blocks.WATER.defaultBlockState() : Blocks.AIR.defaultBlockState(), 2); }
                landing++;
            }
        }
        // our quay: wall + landing steps either side of the plaza (reuse QuayWall.plan/build)
        com.google.gson.JsonObject sc = new com.google.gson.JsonObject();
        com.google.gson.JsonArray size = new com.google.gson.JsonArray();
        size.add(DockTownPlan.PW); size.add(8); size.add(DockTownPlan.PD + pl);
        sc.add("size", size);
        sc.addProperty("shoreZ", DockTownPlan.PD - 1);
        com.google.gson.JsonObject bt = new com.google.gson.JsonObject();
        bt.addProperty("x", 3); bt.addProperty("z", DockTownPlan.PD); bt.addProperty("w", 9); bt.addProperty("d", pl);
        sc.add("berth", bt);
        BlockPos origin = new BlockPos(c.f.x(-hp, vF - DockTownPlan.PD + 1), c.sea - 3, c.f.z(-hp, vF - DockTownPlan.PD + 1));
        List<QuayWall.Cell> cells = new ArrayList<>();
        int wall = QuayWall.buildCells(c.level, sc, origin, c.rot, c.pal, c.avoid, cells);
        int steps = 0;
        for (QuayWall.Cell q : cells) if (q.kind() == QuayWall.Kind.STEP) steps++;
        // rowboats on both flanks of the pier
        int boats = 0;
        for (int[] b : new int[][]{{-6, 10}, {6, 14}}) {
            BlockPos p = c.w(b[0], vF + b[1], c.sea);
            if (HarbourQuarter.moor(c.level, p.getX(), p.getZ())) boats++;
        }
        c.part("dock plaza", c.f.x(-hp, vF - DockTownPlan.PD + 1), h0, c.f.z(-hp, vF - DockTownPlan.PD + 1), c.f.x(hp, vF), h0 + 3, c.f.z(hp, vF));
        c.part("pier", c.f.x(-3, vF + 1), h0 - 2, c.f.z(-3, vF + 1), c.f.x(3, vF + pl), h0 + 3, c.f.z(3, vF + pl));
        log.append(" | dock plaza ").append(DockTownPlan.PW).append('x').append(DockTownPlan.PD).append(" at y").append(h0).append(", pier 7x").append(pl)
                .append(", quay wall ").append(wall).append(" blocks / ").append(steps).append(" quay-wall steps + ").append(landing).append(" plaza landing steps, ").append(ladders).append(" ladder blocks, boats ").append(boats);
    }



    /**
     * Quay extras for a straight 7-wide pier (u -3..3) of length {@code pl} leaving the plaza front row: ladders (pier end and the
     * middle of both flanks, each on a log pile to the seabed), two flights of landing stairs into the water either side of the pier,
     * our quay wall either side of the plaza where the bank allows, and two moored rowboats.
     */
    static void quayExtras(Ctx c, int pl, int u0, int u1, StringBuilder log) {
        DockTownPlan.Site s = c.site;
        int vF = s.vF(), h0 = s.h0(), hp = DockTownPlan.PW / 2;
        int ladders = ladder(c, c.w(0, vF + pl, 0), c.w(0, vF + pl + 1, 0), dir(c.f.wx(), c.f.wz()), h0);
        for (int side : new int[]{-1, 1}) {
            int edge = side < 0 ? u0 : u1;
            for (int v = 6; v < pl - 2; v += 7)   // a swimmer beside the pier is never more than ~4 blocks from a way out
                ladders += ladder(c, c.w(edge, vF + v, 0), c.w(edge + side, vF + v, 0), dir(c.f.sx() * side, c.f.sz() * side), h0);
            ladders += ladder(c, c.w(edge, vF + pl, 0), c.w(edge + side, vF + pl, 0), dir(c.f.sx() * side, c.f.sz() * side), h0);
        }
        int landing = 0;
        for (int u : new int[]{-6, 6}) {   // either side of the pier, outside the plaza / dock head
            for (int d = 1; d <= 3; d++) {
                int y = h0 - (d - 1);
                if (y < c.sea - 3) break;
                BlockPos p = c.w(u, vF + d, y);
                BlockState st = c.stairs;
                if (st.hasProperty(BlockStateProperties.HORIZONTAL_FACING)) st = st.setValue(BlockStateProperties.HORIZONTAL_FACING, dir(-c.f.wx(), -c.f.wz()));
                if (st.hasProperty(BlockStateProperties.WATERLOGGED)) st = st.setValue(BlockStateProperties.WATERLOGGED, y < c.sea);
                BlockState cur = c.level.getBlockState(p);
                if (!cur.isAir() && !cur.getFluidState().is(FluidTags.WATER) && !PortManager.natural(cur)) break;
                c.level.setBlock(p, st, 2);
                for (int k = y + 1; k <= h0 + 1; k++) { BlockPos q = c.w(u, vF + d, k); BlockState w = c.level.getBlockState(q); if (w.getFluidState().is(FluidTags.WATER) || PortManager.natural(w) && !w.isAir()) c.level.setBlock(q, k <= c.sea - 1 ? Blocks.WATER.defaultBlockState() : Blocks.AIR.defaultBlockState(), 2); }
                landing++;
            }
        }
        com.google.gson.JsonObject sc = new com.google.gson.JsonObject();
        com.google.gson.JsonArray size = new com.google.gson.JsonArray();
        size.add(DockTownPlan.PW); size.add(8); size.add(DockTownPlan.PD + pl);
        sc.add("size", size);
        sc.addProperty("shoreZ", DockTownPlan.PD - 1);
        com.google.gson.JsonObject bt = new com.google.gson.JsonObject();
        bt.addProperty("x", 3); bt.addProperty("z", DockTownPlan.PD); bt.addProperty("w", 9); bt.addProperty("d", pl);
        sc.add("berth", bt);
        BlockPos origin = new BlockPos(c.f.x(-hp, vF - DockTownPlan.PD + 1), c.sea - 3, c.f.z(-hp, vF - DockTownPlan.PD + 1));
        List<QuayWall.Cell> cells = new ArrayList<>();
        int wall = QuayWall.buildCells(c.level, sc, origin, c.rot, c.pal, c.avoid, cells);
        int steps = 0;
        for (QuayWall.Cell q : cells) if (q.kind() == QuayWall.Kind.STEP) steps++;
        int boats = 0;
        for (int[] b : new int[][]{{-6, 10}, {6, 14}}) {
            BlockPos p = c.w(b[0], vF + b[1], c.sea);
            if (HarbourQuarter.moor(c.level, p.getX(), p.getZ())) boats++;
        }
        log.append(" | quay wall ").append(wall).append(" blocks / ").append(steps).append(" quay-wall steps + ").append(landing).append(" landing steps, ").append(ladders).append(" ladder blocks, boats ").append(boats);
    }

    private static BlockPos dirOf(Ctx c, int side) { return new BlockPos(c.f.sx() * side, 0, c.f.sz() * side); }

    /** A log pile at {@code pile} (down to the seabed) with a ladder column on {@code at}, facing {@code facing}, from 3 below the sea to the deck row. */
    private static int ladder(Ctx c, BlockPos pile, BlockPos at, Direction facing, int h0) {
        int n = 0;
        for (int y = h0 - 1; y > h0 - 40; y--) {   // the pile under the deck edge to the seabed (deck beams on the way are kept), so every rung has a block behind it
            BlockPos q = new BlockPos(pile.getX(), y, pile.getZ());
            BlockState st = c.level.getBlockState(q);
            if (st.isAir() || st.getFluidState().is(FluidTags.WATER) || st.canBeReplaced()) c.level.setBlock(q, c.log, 2);
            else if (PortManager.terrain(st)) break;
        }
        // the rail above the pile is opened (2 clear) so the climber steps off the top rung onto the deck edge
        for (int k = 1; k <= 2; k++) { BlockPos q = new BlockPos(pile.getX(), h0 + k, pile.getZ()); if (!c.level.getBlockState(q).isAir()) c.level.setBlock(q, Blocks.AIR.defaultBlockState(), 2); }
        for (int y = Math.max(c.sea - 3, 1); y <= h0; y++) {
            BlockPos q = new BlockPos(at.getX(), y, at.getZ());
            BlockState cur = c.level.getBlockState(q);
            if (!cur.isAir() && !cur.getFluidState().is(FluidTags.WATER) && !cur.canBeReplaced()) continue;
            BlockState l = Blocks.LADDER.defaultBlockState().setValue(BlockStateProperties.HORIZONTAL_FACING, facing);
            if (l.hasProperty(BlockStateProperties.WATERLOGGED)) l = l.setValue(BlockStateProperties.WATERLOGGED, y < c.sea);
            c.level.setBlock(q, l, 2);
            n++;
        }
        return n;
    }

    // ---- streets ----

    private static BlockState surface(Ctx c, DockTownPlan.Street st, int k, int m) {
        int x = st.cx(k, m), z = st.cz(k, m);
        int r = Math.floorMod(x * 73856093 ^ z * 19349663, 100);
        int am = Math.abs(m);
        boolean wide = st.hw() >= 3;
        int centre = wide ? 1 : 0;
        if (am <= centre) return r < 82 ? c.stone : r < 92 ? c.aged : c.alt;
        if (am < st.hw()) return r < 45 ? c.stone : r < 75 ? c.alt : r < 88 ? c.aged : Blocks.GRAVEL.defaultBlockState();
        return r < 30 ? c.alt : r < 52 ? c.pathB : r < 70 ? Blocks.COARSE_DIRT.defaultBlockState() : r < 85 ? c.stone : Blocks.GRAVEL.defaultBlockState();
    }

    private static Direction dir(int dx, int dz) { return Direction.fromDelta(dx, 0, dz); }

    private static void layStreet(Ctx c, DockTownPlan.Street st) {
        boolean[] stair = DockTownPlan.stairRows(st.h());
        for (int k = 0; k < st.n(); k++) {
            int y = st.h()[k];
            for (int m = -st.hw(); m <= st.hw(); m++) {
                int x = st.cx(k, m), z = st.cz(k, m);
                BlockState top = surface(c, st, k, m);
                if (stair[k]) {
                    int f = DockTownPlan.stairFacing(st.h(), k);
                    top = c.stairs.hasProperty(BlockStateProperties.HORIZONTAL_FACING) ? c.stairs.setValue(BlockStateProperties.HORIZONTAL_FACING, dir(f * st.tx(), f * st.tz())) : c.stairs;
                }
                level(c, x, z, y, top, false);
                c.road.add(c.key(x, z));
            }
        }
        // flank grading: one block per ring back to the natural ground (not under planned bodies; they grade themselves)
        for (int k = 0; k < st.n(); k++) for (int side : new int[]{-1, 1}) {
            int y = st.h()[k];
            for (int ring = 1; ring <= 2; ring++) {
                int m = side * (st.hw() + ring);
                int x = st.cx(k, m), z = st.cz(k, m);
                gradeCol(c, x, z, y, ring);
            }
        }
    }

    // ---- market square, plot ----

    private static void market(Ctx c, StringBuilder log) {
        DockTownPlan.Street sp = c.site.spine();
        HarbourKit.Piece p = HarbourKit.piece("market_square");
        int k0 = DockTownPlan.MARKET_FROM;
        if (p == null || sp.n() < k0 + 12) { log.append(" | market refused"); return; }
        int vF = c.site.vF(), pad = sp.h()[k0 + 5];
        int vmin = vF - DockTownPlan.PD - k0 - (p.sz() - 1);
        int u0 = -p.sx() / 2;
        for (int u = 0; u < p.sx(); u++) for (int v = 0; v < p.sz(); v++) {
            BlockPos w = c.w(u0 + u, vmin + v, pad);
            if (PortManager.inAny(c.avoid, w.getX(), w.getZ())) { log.append(" | market refused (blocked)"); return; }
        }
        for (int u = 0; u < p.sx(); u++) for (int v = 0; v < p.sz(); v++) {
            BlockPos w = c.w(u0 + u, vmin + v, pad);
            level(c, w.getX(), w.getZ(), pad, c.stone, false);
            c.road.add(c.key(w.getX(), w.getZ()));
        }
        BlockPos at = c.w(u0, vmin, pad);
        HarbourKit.place(c.level, c.level.getStructureManager(), "market_square", at, c.rot, c.pal, null);
        grade(c, Math.min(c.w(u0, vmin, 0).getX(), c.w(u0 + p.sx() - 1, vmin + p.sz() - 1, 0).getX()), Math.min(c.w(u0, vmin, 0).getZ(), c.w(u0 + p.sx() - 1, vmin + p.sz() - 1, 0).getZ()),
                Math.max(c.w(u0, vmin, 0).getX(), c.w(u0 + p.sx() - 1, vmin + p.sz() - 1, 0).getX()), Math.max(c.w(u0, vmin, 0).getZ(), c.w(u0 + p.sx() - 1, vmin + p.sz() - 1, 0).getZ()), pad);
        c.part("market square", c.w(u0, vmin, 0).getX(), pad, c.w(u0, vmin, 0).getZ(), c.w(u0 + p.sx() - 1, vmin + p.sz() - 1, 0).getX(), pad + p.sy(), c.w(u0 + p.sx() - 1, vmin + p.sz() - 1, 0).getZ());
        log.append(" | market square ").append(p.sx()).append('x').append(p.sz()).append(" at spine rows ").append(k0).append("..").append(k0 + p.sz() - 1);
    }

    /** The reserved plot: the last PLOT_ROWS spine rows widened to 15; a yard of gravel and path, a gate pair of lamp posts. */
    private static BoundingBox plot(Ctx c, StringBuilder log) {
        DockTownPlan.Street sp = c.site.spine();
        int n = sp.n(), k1 = n - 1, k0 = n - PLOT_ROWS;
        int pad = sp.h()[k0 + PLOT_ROWS / 2];
        int half = PLOT_HALF;
        // shrink the width until every column is dry, free and within 3 of the pad
        for (; half > DockTownPlan.SPINE_W / 2; half--) {
            boolean ok = true;
            for (int k = k0; k <= k1 && ok; k++) for (int m = -half; m <= half && ok; m++) {
                int x = sp.cx(k, m), z = sp.cz(k, m);
                if (!c.land.loaded(x, z) || c.land.blocked(x, z) || c.land.depth(x, z) > 0) { ok = false; break; }
                int g = c.land.ground(x, z);
                if (g == DockTownPlan.NONE || Math.abs(g - pad) > 3) ok = false;
            }
            if (ok) break;
        }
        int minX = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
        for (int k = k0; k <= k1; k++) for (int m = -half; m <= half; m++) {
            int x = sp.cx(k, m), z = sp.cz(k, m);
            minX = Math.min(minX, x); maxX = Math.max(maxX, x); minZ = Math.min(minZ, z); maxZ = Math.max(maxZ, z);
            c.road.add(c.key(x, z));
            if (Math.abs(m) <= sp.hw()) continue;   // the spine already paved its own cells
            int r = Math.floorMod(x * 73856093 ^ z * 19349663, 100);
            level(c, x, z, sp.h()[k], r < 50 ? Blocks.GRAVEL.defaultBlockState() : r < 80 ? c.pathB : Blocks.COARSE_DIRT.defaultBlockState(), false);
        }
        // gate: a lamp post either side of the last row
        for (int side : new int[]{-1, 1}) {
            int x = sp.cx(k1, side * (sp.hw() + 1)), z = sp.cz(k1, side * (sp.hw() + 1)), y = sp.h()[k1];
            c.level.setBlock(new BlockPos(x, y + 1, z), c.fence, 2);
            c.level.setBlock(new BlockPos(x, y + 2, z), c.fence, 2);
            c.level.setBlock(new BlockPos(x, y + 3, z), Blocks.LANTERN.defaultBlockState(), 2);
        }
        grade(c, minX, minZ, maxX, maxZ, pad);
        log.append(" | plot ").append(2 * half + 1).append('x').append(PLOT_ROWS).append(" at spine end, pad y").append(pad);
        c.part("stable / inn plot (reserved)", minX, pad, minZ, maxX, pad + 8, maxZ);
        return new BoundingBox(minX, pad - 1, minZ, maxX, pad + 10, maxZ);
    }

    // ---- frontage ----

    private static int frontage(Ctx c, DockTownPlan.Street st, int limit) {
        int built = 0;
        boolean spine = st.name().equals("spine");
        boolean[] stair = DockTownPlan.stairRows(st.h());
        for (int side : new int[]{-1, 1}) {
            int cursor = spine ? 0 : 1;
            int guard = 0;
            while (cursor < limit - 3 && guard++ < 80) {
                String id;
                if (spine && cursor < 3 && !c.count.containsKey(side < 0 ? "warehouse" : "customs_house")) id = side < 0 ? "warehouse" : "customs_house";
                else id = pick(c);
                HarbourKit.Piece p = HarbourKit.piece(id);
                int end = p == null ? -1 : place(c, st, stair, side, cursor, limit, p);
                if (end < 0) { cursor += 2; continue; }
                built++;
                cursor = end + 2;
            }
        }
        return built;
    }

    private static String pick(Ctx c) {
        for (int t = 0; t < 8; t++) {
            String id = POOL[c.rnd.nextInt(POOL.length)];
            Integer max = MAX.get(id);
            if (max == null || c.count.getOrDefault(id, 0) < max) return id;
        }
        return "cottage";
    }

    /** Tries one building at the cursor on one side; returns the last row it occupies, or -1. */
    private static int place(Ctx c, DockTownPlan.Street st, boolean[] stair, int side, int cursor, int limit, HarbourKit.Piece p) {
        // the building faces the street: world front direction f = -(side * normal)
        int fx = -side * st.nx(), fz = -side * st.nz();
        Rotation rb = null;
        for (Rotation r : Rotation.values()) {
            BlockPos q = StructureTemplate.transform(new BlockPos(0, 0, 1), Mirror.NONE, r, BlockPos.ZERO);
            if (q.getX() == fx && q.getZ() == fz) rb = r;
        }
        if (rb == null) return -1;
        // local +x direction in the world, and its projection on the street direction
        BlockPos lx = StructureTemplate.transform(new BlockPos(1, 0, 0), Mirror.NONE, rb, BlockPos.ZERO);
        int along = lx.getX() * st.tx() + lx.getZ() * st.tz();   // +1 or -1
        // door row: put the body's first row at the cursor
        int doorK = along > 0 ? cursor + (p.doorX() - p.bx()) : cursor + (p.bx() + p.bw() - 1 - p.doorX());
        if (doorK < 0 || doorK + p.bw() > limit) return -1;
        int dk = Math.min(doorK, st.n() - 1);
        if (stair[dk]) return -1;
        int pad = st.h()[dk];
        int dx = st.cx(dk, side * st.hw()), dz = st.cz(dk, side * st.hw());
        BlockPos off = StructureTemplate.transform(new BlockPos(p.doorX(), 0, p.doorZ()), Mirror.NONE, rb, BlockPos.ZERO);
        BlockPos at = new BlockPos(dx - off.getX(), pad, dz - off.getZ());
        // body cells, ring, terrain tolerance
        List<long[]> body = new ArrayList<>();
        int bx0 = Integer.MAX_VALUE, bz0 = Integer.MAX_VALUE, bx1 = Integer.MIN_VALUE, bz1 = Integer.MIN_VALUE;
        List<Integer> hs = new ArrayList<>();
        int kmin = Integer.MAX_VALUE, kmax = Integer.MIN_VALUE;
        for (int u = p.bx(); u < p.bx() + p.bw(); u++) for (int v = p.bz(); v < p.bz() + p.bd(); v++) {
            BlockPos w = StructureTemplate.transform(new BlockPos(u, 0, v), Mirror.NONE, rb, BlockPos.ZERO).offset(at.getX(), 0, at.getZ());
            int x = w.getX(), z = w.getZ();
            if (!c.land.loaded(x, z) || c.land.blocked(x, z) || c.land.depth(x, z) > 0) return -1;
            long k = c.key(x, z);
            if (c.road.contains(k) || c.used.contains(k)) return -1;
            int g = c.land.ground(x, z);
            if (g == DockTownPlan.NONE || g < c.sea - 1) return -1;
            // nothing built standing in the way
            for (int dy = 1; dy <= 6; dy++) {
                BlockState s = c.level.getBlockState(new BlockPos(x, g + dy, z));
                if (!s.isAir() && !PortManager.natural(s) && !s.getFluidState().is(FluidTags.WATER)) return -1;
            }
            hs.add(g);
            body.add(new long[]{x, z});
            bx0 = Math.min(bx0, x); bx1 = Math.max(bx1, x); bz0 = Math.min(bz0, z); bz1 = Math.max(bz1, z);
            int kk = (x - st.x0()) * st.tx() + (z - st.z0()) * st.tz();
            kmin = Math.min(kmin, kk); kmax = Math.max(kmax, kk);
        }
        hs.sort(Integer::compare);
        int cut = hs.get(hs.size() - 1) - pad, fill = pad - hs.get(0);
        if (cut > 3 || fill > 4 || pad - hs.get(hs.size() / 2) > 2 || hs.get(hs.size() / 2) - pad > 2) return -1;
        // frontage rows must sit at about the door row's level
        for (int k = Math.max(0, kmin); k <= Math.min(st.n() - 1, kmax); k++) if (Math.abs(st.h()[k] - pad) > 2) return -1;
        // build the pad, place, grade
        for (long[] b : body) {
            int x = (int) b[0], z = (int) b[1];
            int g = PortManager.realTop(c.level, x, z);
            clearAbove(c, x, z, pad, 12);
            if (g != Integer.MIN_VALUE) for (int y = g + 1; y < pad; y++) c.level.setBlock(new BlockPos(x, y, z), c.plinth, 2);
            c.used.add(c.key(x, z));
            c.land.forget(x, z);
        }
        HarbourKit.place(c.level, c.level.getStructureManager(), p.id(), at, rb, c.pal, null);
        grade(c, bx0, bz0, bx1, bz1, pad);
        c.part(p.id(), bx0, pad, bz0, bx1, pad + p.sy(), bz1);
        c.count.merge(p.id(), 1, Integer::sum);
        c.names.add(p.id());
        c.doors.add(c.key(dx, dz));
        for (int d = -1; d <= 1; d++) { c.doors.add(c.key(dx + st.tx() * d, dz + st.tz() * d)); }
        if (p.villagers() > 0) {
            BlockPos in = StructureTemplate.transform(new BlockPos(p.bx() + p.bw() / 2, 1, p.bz() + p.bd() / 2), Mirror.NONE, rb, BlockPos.ZERO).offset(at.getX(), at.getY(), at.getZ());
            for (int n = 0; n < p.villagers(); n++) {
                Villager v = EntityType.VILLAGER.create(c.level);
                if (v == null) continue;
                v.moveTo(in.getX() + 0.5, in.getY(), in.getZ() + 0.5, 0, 0);
                v.setVillagerData(v.getVillagerData().setType(VillagerType.byBiome(c.level.getBiome(in))));
                v.finalizeSpawn(c.level, c.level.getCurrentDifficultyAt(in), MobSpawnType.STRUCTURE, null);
                v.setPersistenceRequired();
                c.level.addFreshEntityWithPassengers(v);
                c.villagers++;
            }
        }
        return kmax;
    }

    // ---- lamps ----

    private static int lamps(Ctx c, List<DockTownPlan.Street> streets) {
        int n = 0;
        for (DockTownPlan.Street st : streets) {
            int every = st.hw() >= 3 ? 8 : 10;
            boolean[] stair = DockTownPlan.stairRows(st.h());
            int flip = 0;
            for (int k = 4; k < st.n() - 1; k += every) {
                if (stair[k]) continue;
                for (int tryAt = 0; tryAt < 2; tryAt++) {
                    int side = (flip + tryAt) % 2 == 0 ? -1 : 1;
                    int x = st.cx(k, side * st.hw()), z = st.cz(k, side * st.hw());
                    if (c.doors.contains(c.key(x, z))) continue;
                    BlockPos p = new BlockPos(x, st.h()[k] + 1, z);
                    if (!c.level.getBlockState(p).isAir() || !c.level.getBlockState(p.above(2)).isAir()) continue;
                    c.level.setBlock(p, c.fence, 2);
                    c.level.setBlock(p.above(), c.fence, 2);
                    c.level.setBlock(p.above(2), Blocks.LANTERN.defaultBlockState(), 2);
                    n++;
                    break;
                }
                flip++;
            }
        }
        return n;
    }
}
