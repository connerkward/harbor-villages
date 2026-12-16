package io.github.connerkward.ports;

import com.mojang.serialization.MapCodec;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntArrayTag;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobSpawnType;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.npc.VillagerType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.StructureType;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePieceSerializationContext;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePieceType;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePiecesBuilder;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredRegister;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Port town (Q72 A, flag {@code portTown}, structure set {@code tradewind_harbor_villages:port_towns}): a village whose whole layout is oriented around
 * its harbour. Clean-room composition (dock head first, then the town grown from it), our own kit ({@link HarbourKit}):
 * <pre>
 *            water (+z)
 *     ~~~~~~~~[ dock head T2 ]~~~~~~~~
 *   quay lane ===========================   (2 wide, along the shore)
 *   [fish][loft]   [ market  ]   [ware][tavern]  waterfront row, fronts to the water
 *                  [ square  ]
 *   houses  ======== side street ========  houses   (along the shore)
 *                    main street (up the slope, inland)
 *   houses  ======== side street ========  houses
 * </pre>
 * Layout is decided from noise heights (like vanilla villages): the shore direction is the nearest of four with water at least 3
 * deep in front, the dock head's shore row sits on that shoreline, streets follow the ground smoothed to one-block steps, every
 * piece stands on dry land within a few blocks of its street. Placement (postProcess) is per chunk: pads are cut / built up with a
 * stone plinth, the ground around them graded, streets laid in the palette path over the real ground, villagers (one per bed)
 * spawned at their houses; workstations are vanilla POIs (barrel, loom, smoker, smithing table, cartography table, lectern).
 */
public final class PortTown extends Structure {
    public static final MapCodec<PortTown> CODEC = Structure.simpleCodec(PortTown::new);

    static final DeferredRegister<StructureType<?>> TYPES = DeferredRegister.create(Registries.STRUCTURE_TYPE, PortsMod.MODID);
    static final DeferredRegister<StructurePieceType> PIECES = DeferredRegister.create(Registries.STRUCTURE_PIECE, PortsMod.MODID);
    static final DeferredHolder<StructureType<?>, StructureType<PortTown>> TYPE = TYPES.register("port_town", () -> () -> CODEC);
    static final DeferredHolder<StructurePieceType, StructurePieceType> PIECE = PIECES.register("port_town_piece", () -> (StructurePieceType.ContextlessType) TownPiece::new);

    static void register(IEventBus bus) { TYPES.register(bus); PIECES.register(bus); }

    public PortTown(StructureSettings settings) { super(settings); }

    @Override public StructureType<?> type() { return TYPE.get(); }

    // ---- layout (noise heights only) ----

    static final int DOCK_TIER = 2;
    /** Town-local frame = the dock head's: x along the shore, +z toward the water; the dock occupies x 0..sx-1, z 0..sz-1. */
    record Ctx(ChunkGenerator gen, net.minecraft.world.level.LevelHeightAccessor ha, net.minecraft.world.level.levelgen.RandomState rs, BlockPos origin, Rotation rot, int sea) {
        BlockPos w(int lx, int lz) { return StructureTemplate.transform(new BlockPos(lx, 0, lz), Mirror.NONE, rot, BlockPos.ZERO).offset(origin.getX(), 0, origin.getZ()); }
        int top(int lx, int lz) { BlockPos p = w(lx, lz); return gen.getBaseHeight(p.getX(), p.getZ(), Heightmap.Types.OCEAN_FLOOR_WG, ha, rs) - 1; }
    }

    static final String ID = "tradewind_harbor_villages:port_town";

    /**
     * Q201 B: a generated port town is a placed harbour of its own: its dock head's berth is adopted ({@link PortsApi#adoptPort}, cap T2) so it joins the
     * sea graph, and as a {@code #minecraft:village} structure Country Roads / civ-layer already give it a caravan-road node (same id cr:startChunk).
     * Berths: the middle of the dock template's berth box and one block either side along the shore.
     */
    static void adopt(net.minecraft.server.level.ServerLevel level, long key, BlockPos centre, StructureStart ss) {
        TownPiece dock = null;
        for (StructurePiece pc : ss.getPieces()) if (pc instanceof TownPiece tp && tp.kind == TownPiece.DOCK) dock = tp;
        if (dock == null) return;
        var b = PortManager.sidecar("port_t" + DOCK_TIER + "_plains").getAsJsonObject("berth");
        int bx = b.get("x").getAsInt() + b.get("w").getAsInt() / 2, bz = b.get("z").getAsInt() + b.get("d").getAsInt() / 2;
        List<BlockPos> berths = new ArrayList<>();
        for (int dx : new int[]{0, -3, 3}) berths.add(HarbourKit.world(bx + dx, 0, bz, dock.at, dock.rot).atY(level.getSeaLevel()));
        boolean ok = PortsApi.adoptPort(level, key, ID, centre.atY(level.getSeaLevel()), berths, DOCK_TIER);
        PortManager.LOG.info("[ports] port town {} (key {}) -> adoptPort {} (berth {})", centre.toShortString(), key, ok ? "queued" : "REFUSED", berths.get(0).toShortString());
    }
    static final Rotation[] TURNS = {Rotation.NONE, Rotation.CLOCKWISE_90, Rotation.CLOCKWISE_180, Rotation.COUNTERCLOCKWISE_90};

    /** Raw coarse site per placement cell (pure function of seed + terrain), for the thinning rule; bounded. Held per level (RandomState, weak) and per height-source mode. */
    private static final java.util.Map<net.minecraft.world.level.levelgen.RandomState, java.util.Map<String, java.util.Optional<PortTownSite.Cand>>> RAW_BY_LEVEL =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());
    private static final ThreadLocal<int[]> FAST_DEPTH = fastDepth();

    @SuppressWarnings("unchecked")
    private static ThreadLocal<int[]> fastDepth() {
        try {
            Class<?> c = Class.forName("io.github.profetgit.countryroads.world.FastHeights");
            java.lang.reflect.Field f = c.getDeclaredField("DEPTH");
            f.setAccessible(true);
            return (ThreadLocal<int[]>) f.get(null);
        } catch (Throwable t) { return null; }
    }

    /** 0 = generator heights; 1 = inside Country Roads' FastHeights oracle with a level accessor; 2 = inside the oracle, other accessor. */
    @SuppressWarnings("unchecked")
    static int heightMode(net.minecraft.world.level.LevelHeightAccessor acc) {
        if (FAST_DEPTH == null) return 0;
        try {
            int[] d = FAST_DEPTH.get();
            if (d == null || d[0] <= 0) return 0;
            return acc instanceof net.minecraft.server.level.ServerLevel ? 1 : 2;
        } catch (Throwable t) { return 0; }
    }

    static final int MAX_SCAN_RADIUS = 64;
    /** The configured scan radius, clamped to 64 (pieces must stay within 8 chunks of the start). */
    static int scanRadius() { return clampRadius(PortsConfig.PORT_TOWN_SCAN_RADIUS.get()); }
    static int clampRadius(int r) { return Math.max(1, Math.min(MAX_SCAN_RADIUS, r)); }

    /**
     * The cell's coarse site: BIOME-ONLY (no height sample at all), so it is identical in Country Roads' oracle and in real generation, cold or warm,
     * and so neighbour-cell dominance costs no height probes. Cached per level (the key is seed + cell; the level is the outer map's key).
     */
    private static PortTownSite.Cand coarseSite(GenerationContext ctx, int i, int j) {
        var raw = RAW_BY_LEVEL.computeIfAbsent(ctx.randomState(), r -> new java.util.concurrent.ConcurrentHashMap<>());
        String key = ctx.seed() + ":" + i + ":" + j;
        var hit = raw.get(key);
        if (hit == null) {
            if (raw.size() > 8192) raw.clear();
            int[] sc = PortTownSite.startChunk(ctx.seed(), i, j);
            ChunkPos cp = new ChunkPos(sc[0], sc[1]);
            int sea = ctx.chunkGenerator().getSeaLevel();
            var src = ctx.biomeSource();
            var sampler = ctx.randomState().sampler();
            hit = java.util.Optional.ofNullable(PortTownSite.coarse((x, z) ->
                    waterBiome(src.getNoiseBiome(QuartPos.fromBlock(x), QuartPos.fromBlock(sea), QuartPos.fromBlock(z), sampler)),
                    cp.getMiddleBlockX(), cp.getMiddleBlockZ(), PortTown.scanRadius()));
            raw.put(key, hit);
        }
        return hit.orElse(null);
    }

    /** Hard cap on height lookups (cached or not, so it is deterministic) for one findGenerationPoint. Worst case used: 5 fine points x 31 + exactShore ~34 = ~190. Neighbour cells cost 0 (biome-only). */
    static final int MAX_SAMPLES = 300;

    /** Per-start sample budget; exceeding it fails the site (the start gets no town). */
    static final class Budget {
        int used;
        static final class Exceeded extends RuntimeException { Exceeded() { super("port town height budget", null, false, false); } }
        void spend() { if (++used > MAX_SAMPLES) throw new Exceeded(); }
    }

    /** Ground heights per column, shared by scan / shoreDistance / padRange / exactShore and by neighbouring starts of the same level. Key packs x, z and the height mode; bounded. */
    private static final java.util.Map<net.minecraft.world.level.levelgen.RandomState, java.util.Map<Long, Integer>> HEIGHTS_BY_LEVEL =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());
    static final int HEIGHT_CACHE_MAX = 200_000;

    static long heightKey(int x, int z, int mode) { return ((((long) x & 0x3FFFFFFL) << 26 | ((long) z & 0x3FFFFFFL)) << 2) | (mode & 3); }

    private static java.util.function.IntBinaryOperator heights(GenerationContext ctx, Budget bud) {
        ChunkGenerator gen = ctx.chunkGenerator();
        var cache = HEIGHTS_BY_LEVEL.computeIfAbsent(ctx.randomState(), r -> new java.util.concurrent.ConcurrentHashMap<>());
        return cachedHeights(cache, heightMode(ctx.heightAccessor()),
                (x, z) -> gen.getBaseHeight(x, z, Heightmap.Types.OCEAN_FLOOR_WG, ctx.heightAccessor(), ctx.randomState()) - 1, bud);
    }

    /** Every lookup (hit or miss) is charged to the budget, so the outcome never depends on cache warmth, thread or generation order. */
    static java.util.function.IntBinaryOperator cachedHeights(java.util.Map<Long, Integer> cache, int mode, java.util.function.IntBinaryOperator raw, Budget bud) {
        return (x, z) -> {
            bud.spend();
            long k = heightKey(x, z, mode);
            Integer v = cache.get(k);
            if (v != null) return v;
            if (cache.size() > HEIGHT_CACHE_MAX) cache.clear();
            int h = raw.applyAsInt(x, z);
            cache.put(k, h);
            return h;
        };
    }

    static boolean waterBiome(Holder<Biome> b) {
        if (b.is(net.minecraft.tags.BiomeTags.IS_OCEAN) || b.is(net.minecraft.tags.BiomeTags.IS_RIVER) || b.is(net.minecraft.tags.BiomeTags.IS_BEACH)) return true;
        String p = b.unwrapKey().map(k -> k.location().getPath()).orElse("");
        return p.contains("ocean") || p.contains("river") || p.contains("beach") || p.contains("shore") || p.contains("coast");
    }

    @Override
    protected Optional<GenerationStub> findGenerationPoint(GenerationContext ctx) {
        if (!PortsConfig.PORT_TOWN.get()) return Optional.empty();
        ChunkGenerator gen = ctx.chunkGenerator();
        int sea = gen.getSeaLevel();
        // Q201 B. EXISTENCE of a town in a cell is decided from the biome source alone (coarseSite + thinning to MIN_APART over the neighbours'
        // coarse sites): zero height samples, identical in Country Roads' oracle and real generation, cold or warm. Heights only fine-tune WHERE the
        // town sits (within the coarse site's neighbourhood) and are hard-capped at MAX_SAMPLES; if the fine search fails the coarse point is used.
        int ci = Math.floorDiv(ctx.chunkPos().x, PortTownSite.SPACING), cj = Math.floorDiv(ctx.chunkPos().z, PortTownSite.SPACING);
        PortTownSite.Cand coarse = coarseSite(ctx, ci, cj);
        if (coarse == null) return Optional.empty();
        if (!PortTownSite.kept(ctx.seed(), ci, cj, coarse.x(), coarse.z(), (a, b) -> {
            PortTownSite.Cand o = coarseSite(ctx, a, b);
            return o == null ? null : new int[]{o.x(), o.z()};
        })) return Optional.empty();
        Budget bud = new Budget();
        PortTownSite.Cand cand = coarse;
        int bestT = Math.min(coarse.shore(), PortTownSite.MAX_SHORE);
        var h = heights(ctx, bud);
        int cx = coarse.x(), cz = coarse.z(), c0 = sea;
        try {
            PortTownSite.Cand fine = PortTownSite.fine(h, sea, coarse, PortsConfig.PORT_TOWN_MAX_RANGE.get());
            if (fine != null) {
                int shore = exactShore(h, sea, fine);
                if (shore >= 0) { cand = fine; bestT = shore; }
            }
            cx = cand.x(); cz = cand.z();
            c0 = h.applyAsInt(cx, cz);
        } catch (Budget.Exceeded e) {
            PortManager.LOG.debug("[ports] port town start {}: fine siting over {} height samples, using the coarse site", ctx.chunkPos(), MAX_SAMPLES);
            cand = coarse; bestT = Math.min(coarse.shore(), PortTownSite.MAX_SHORE); cx = cand.x(); cz = cand.z(); c0 = sea;
        }
        Rotation best = TURNS[cand.dir()];
        HarbourKit.Dock dock = HarbourKit.dock(DOCK_TIER);
        // the dock's shore row (local z = shoreZ) at the shoreline, its centre on the probe line
        BlockPos d = StructureTemplate.transform(new BlockPos(0, 0, 1), Mirror.NONE, best, BlockPos.ZERO);
        BlockPos shoreAt = new BlockPos(cx + d.getX() * bestT, 0, cz + d.getZ() * bestT);
        BlockPos off = StructureTemplate.transform(new BlockPos(dock.sx() / 2, 0, dock.shoreZ()), Mirror.NONE, best, BlockPos.ZERO);
        BlockPos origin = shoreAt.subtract(off);
        Ctx c = new Ctx(gen, ctx.heightAccessor(), ctx.randomState(), origin, best, sea);
        BlockPos sq = c.w(dock.sx() / 2, -8);
        if (heightMode(ctx.heightAccessor()) != 0)   // Country Roads' oracle reads only the stub's position: no layout (it is hundreds of height probes)
            return Optional.of(new GenerationStub(sq.atY(c0), b -> { }));
        Holder<Biome> biome = ctx.biomeSource().getNoiseBiome(QuartPos.fromBlock(cx), QuartPos.fromBlock(c0), QuartPos.fromBlock(cz), ctx.randomState().sampler());
        String pal = Palettes.styleId(null, null, biome.unwrapKey().map(k -> k.location().toString()).orElse("minecraft:plains"), Palettes.loadedMods());
        List<TownPiece> pieces = layout(c, pal, ctx.random());
        if (pieces.isEmpty()) return Optional.empty();   // no dry land at all behind the shore (a reduced layout is kept, not cancelled, so the oracle's answer holds)
        int c1 = c0;
        return Optional.of(new GenerationStub(sq.atY(c1), b -> { for (TownPiece p : pieces) b.addPiece(p); }));
    }

    /** The exact probe of one candidate (Q201 B): shore 6..40 along its direction (1-block resolution inside the coarse 4-block bracket), 4 deep over the berth and pier. Shore distance or -1. */
    static int exactShore(java.util.function.IntBinaryOperator h, int sea, PortTownSite.Cand cand) {
        Rotation r = TURNS[cand.dir()];
        BlockPos d = StructureTemplate.transform(new BlockPos(0, 0, 1), Mirror.NONE, r, BlockPos.ZERO);
        int shore = -1;
        for (int t = Math.max(0, cand.shore() - PortTownSite.SHORE_STEP); t <= Math.min(40, cand.shore()); t++) {
            if (h.applyAsInt(cand.x() + d.getX() * t, cand.z() + d.getZ() * t) < sea - 1) { shore = t; break; }
        }
        if (shore < 6) return -1;
        BlockPos side = StructureTemplate.transform(new BlockPos(1, 0, 0), Mirror.NONE, r, BlockPos.ZERO);
        for (int t = shore + 3; t <= shore + 18; t += 3)
            for (int s = -10; s <= 10; s += 5)
                if (h.applyAsInt(cand.x() + d.getX() * t + side.getX() * s, cand.z() + d.getZ() * t + side.getZ() * s) > sea - 4) return -1;
        return shore;
    }

    /** Occupancy of town-local cells (pieces + 1 margin, streets). */
    private static final class Occ {
        final Set<Long> cells = new HashSet<>();      // streets
        final Set<Long> built = new HashSet<>();      // pieces
        /** Body free of streets; body + 1 margin free of other pieces. */
        boolean free(int x0, int z0, int x1, int z1) {
            for (int x = x0 - 1; x <= x1 + 1; x++) for (int z = z0 - 1; z <= z1 + 1; z++) {
                if (built.contains(key(x, z))) return false;
                if (x >= x0 && x <= x1 && z >= z0 && z <= z1 && cells.contains(key(x, z))) return false;
            }
            return true;
        }
        void take(int x0, int z0, int x1, int z1) { for (int x = x0; x <= x1; x++) for (int z = z0; z <= z1; z++) built.add(key(x, z)); }
        static long key(int x, int z) { return ((long) x << 32) ^ (z & 0xFFFFFFFFL); }
    }

    static List<TownPiece> layout(Ctx c, String pal, RandomSource rnd) {
        HarbourKit.Dock dock = HarbourKit.dock(DOCK_TIER);
        int mid = dock.sx() / 2;
        List<TownPiece> out = new ArrayList<>(), streets = new ArrayList<>();
        Occ occ = new Occ();
        // dock head
        out.add(TownPiece.dock(dock, c.w(0, 0).atY(c.sea - 3), c.rot, pal));
        occ.take(-1, -1, dock.sx(), dock.sz());
        // market square at the quay head
        int sqY = Math.max(c.sea, median(c, mid - 5, -13, mid + 5, -3));
        sqY = Math.min(sqY, c.sea + 3);
        TownPiece square = template(c, "market_square", mid - 5, -13, 0, sqY, pal, occ, true);
        if (square == null) return out;
        out.add(square);
        // quay lane along the shore (2 wide, rows -2..-1), out from the dock both ways while the ground is dry and gentle
        List<int[]> quay = new ArrayList<>();
        int qy = c.sea;
        for (int dir : new int[]{-1, 1}) {
            int prev = qy;
            for (int i = 0; ; i++) {
                int x = dir < 0 ? -1 - i + 0 : dock.sx() + i;
                if (i > 34) break;
                int t = Math.max(c.top(x, -1), c.top(x, -2));
                if (c.top(x, -1) < c.sea - 1 || c.top(x, -2) < c.sea - 1 || Math.abs(t - prev) > 2) break;
                int y = Math.max(prev - 1, Math.min(prev + 1, Math.max(t, c.sea)));
                quay.add(new int[]{x, y, -1}); quay.add(new int[]{x, y, -2});
                prev = y;
            }
        }
        for (int x = 0; x < dock.sx(); x++) { quay.add(new int[]{x, c.sea, -1}); quay.add(new int[]{x, c.sea, -2}); }
        for (int[] q : quay) occ.cells.add(Occ.key(q[0], q[2]));
        streets.add(TownPiece.street(c, quay, pal));
        java.util.Map<Integer, Integer> quayY = new java.util.HashMap<>();
        for (int[] q : quay) quayY.put(q[0], q[1]);
        // waterfront row: fronts to the water, doors on the quay lane, outward from the square
        String[] front = {"fish_market", "net_loft", "warehouse", "tavern", "chandlery", "harbourmaster"};
        int west = mid - 7, east = mid + 7, fi = 0;   // body edges nearest the square
        for (int k = 0; k < 40 && fi < front.length; k++) {
            boolean goWest = fi % 2 == 0;
            HarbourKit.Piece p = HarbourKit.piece(front[fi]);
            int doorX = goWest ? west - (p.bx() + p.bw() - 1) + p.doorX() : east - p.bx() + p.doorX();
            Integer y = quayY.get(doorX);
            TownPiece t = y == null ? null : atDoor(c, p, doorX, -2, 0, y, pal, occ);   // door cell on the lane's inland row
            if (t != null) {
                out.add(t); fi++;
                int left = doorX - p.doorX() + p.bx();
                if (goWest) west = left - 2; else east = left + p.bw() + 1;
            } else if (goWest) west -= 2; else east += 2;
            if (west < -34 && east > dock.sx() + 34) break;
        }
        // main street inland from the square, side streets along the shore
        List<int[]> main = new ArrayList<>();
        int prev = sqY, len = 38;
        int[] prof = new int[len];
        for (int i = 0; i < len; i++) {
            int z = -14 - i;
            int t = Math.max(c.top(mid, z), c.sea);
            int y = Math.max(prev - 1, Math.min(prev + 1, t));
            if (Math.abs(t - y) > 4 || c.top(mid, z) < c.sea - 1) { len = i; break; }
            prof[i] = y; prev = y;
            for (int dx = -1; dx <= 1; dx++) main.add(new int[]{mid + dx, y, z});
        }
        for (int[] m : main) occ.cells.add(Occ.key(m[0], m[2]));
        if (!main.isEmpty()) streets.add(TownPiece.street(c, main, pal));
        String[] houses = {"house_tall", "cottage", "house_wide", "cottage", "house_tall", "house_wide"};
        int hi = 0;
        for (int sIdx = 0; sIdx < 2; sIdx++) {
            int i0 = sIdx == 0 ? 9 : 23;
            if (i0 >= len) break;
            int rz = -14 - i0, ry = prof[i0];
            List<int[]> side = new ArrayList<>();
            for (int dir : new int[]{-1, 1}) {
                int p2 = ry;
                for (int i = 2; i <= 24; i++) {
                    int x = mid + dir * i;
                    int t = Math.max(c.top(x, rz), c.sea);
                    if (c.top(x, rz) < c.sea - 1) break;
                    int y = Math.max(p2 - 1, Math.min(p2 + 1, t));
                    if (Math.abs(t - y) > 4) break;
                    boolean taken = false;
                    for (int dz = -1; dz <= 1; dz++) if (occ.cells.contains(Occ.key(x, rz + dz))) taken = true;
                    if (taken) break;
                    for (int dz = -1; dz <= 1; dz++) side.add(new int[]{x, y, rz + dz});
                    p2 = y;
                }
            }
            for (int[] s : side) occ.cells.add(Occ.key(s[0], s[2]));
            if (side.isEmpty()) continue;
            streets.add(TownPiece.street(c, side, pal));
            java.util.Map<Integer, Integer> sy = new java.util.HashMap<>();
            for (int[] s : side) sy.put(s[0], s[1]);
            // houses both sides of the side street: north side fronts to the water (+z), south side fronts inland (-z)
            for (int face : new int[]{0, 2}) {
                for (int x = mid - 22; x <= mid + 22; ) {
                    HarbourKit.Piece p = HarbourKit.piece(houses[hi % houses.length]);
                    Integer y = sy.get(x);
                    TownPiece t = y == null ? null : atDoor(c, p, x, face == 0 ? rz - 1 : rz + 1, face, y, pal, occ);
                    if (t != null) { out.add(t); hi++; x += p.bw() + 2; } else x++;
                }
            }
        }
        // houses along the main street, both sides, fronts to the street
        for (int i = 3; i < len - 2; i++) {
            int z = -14 - i;
            for (int face : new int[]{1, 3}) {
                HarbourKit.Piece p = HarbourKit.piece(houses[hi % houses.length]);
                int doorX = face == 1 ? mid - 1 : mid + 1;   // face 1: front +x (west side of the street), 3: front -x
                TownPiece t = atDoor(c, p, doorX, z, face, prof[i], pal, occ);
                if (t != null) { out.add(t); hi++; }
            }
        }
        out.addAll(streets);   // streets last: they are laid over the graded ground
        return out;
    }

    private static int median(Ctx c, int x0, int z0, int x1, int z1) {
        List<Integer> hs = new ArrayList<>();
        for (int x = x0; x <= x1; x += 2) for (int z = z0; z <= z1; z += 2) hs.add(c.top(x, z));
        hs.sort(Integer::compare);
        return hs.get(hs.size() / 2);
    }

    /** Quarter turns of a piece in the town frame: 0 front +z, 1 front +x, 2 front -z, 3 front -x. */
    static Rotation inner(int face) {
        return switch (face & 3) { case 1 -> Rotation.COUNTERCLOCKWISE_90; case 2 -> Rotation.CLOCKWISE_180; case 3 -> Rotation.CLOCKWISE_90; default -> Rotation.NONE; };
    }

    /** A piece whose door cell (the cell outside its door) lands on street cell (dx, dz). */
    private static TownPiece atDoor(Ctx c, HarbourKit.Piece p, int dx, int dz, int face, int y, String pal, Occ occ) {
        BlockPos dl = StructureTemplate.transform(new BlockPos(p.doorX(), 0, p.doorZ()), Mirror.NONE, inner(face), BlockPos.ZERO);
        int ox = dx - dl.getX(), oz = dz - dl.getZ();
        return template(c, p.id(), ox, oz, face, y, pal, occ, false);
    }

    /** A kit template at town cell (ox, oz) (its template origin), turned by {@code face}; null if it overlaps or the ground does not suit. */
    private static TownPiece template(Ctx c, String id, int ox, int oz, int face, int y, String pal, Occ occ, boolean flat) {
        HarbourKit.Piece p = HarbourKit.piece(id);
        Rotation in = inner(face);
        int x0 = Integer.MAX_VALUE, z0 = Integer.MAX_VALUE, x1 = Integer.MIN_VALUE, z1 = Integer.MIN_VALUE;
        int bx0 = Integer.MAX_VALUE, bz0 = Integer.MAX_VALUE, bx1 = Integer.MIN_VALUE, bz1 = Integer.MIN_VALUE;
        for (int u : new int[]{0, p.sx() - 1}) for (int v : new int[]{0, p.sz() - 1}) {
            BlockPos q = StructureTemplate.transform(new BlockPos(u, 0, v), Mirror.NONE, in, BlockPos.ZERO);
            x0 = Math.min(x0, ox + q.getX()); x1 = Math.max(x1, ox + q.getX()); z0 = Math.min(z0, oz + q.getZ()); z1 = Math.max(z1, oz + q.getZ());
        }
        for (int u : new int[]{p.bx(), p.bx() + p.bw() - 1}) for (int v : new int[]{p.bz(), p.bz() + p.bd() - 1}) {
            BlockPos q = StructureTemplate.transform(new BlockPos(u, 0, v), Mirror.NONE, in, BlockPos.ZERO);
            bx0 = Math.min(bx0, ox + q.getX()); bx1 = Math.max(bx1, ox + q.getX()); bz0 = Math.min(bz0, oz + q.getZ()); bz1 = Math.max(bz1, oz + q.getZ());
        }
        if (!occ.free(bx0, bz0, bx1, bz1)) return null;
        // dry ground under the whole body, within 3 below / 2 above the floor
        for (int x = bx0; x <= bx1; x += 2) for (int z = bz0; z <= bz1; z += 2) {
            int t = c.top(x, z);
            if (t < c.sea - 1 || t > y + 2 || t < y - (flat ? 3 : 4)) return null;
        }
        occ.take(bx0, bz0, bx1, bz1);
        BlockPos at = c.w(ox, oz).atY(y);
        Rotation rot = c.rot().getRotated(in);
        return TownPiece.building(p, at, rot, pal);
    }

    // ---- piece ----

    static final class TownPiece extends StructurePiece {
        static final int DOCK = 0, BUILDING = 1, STREET = 2;
        final int kind;
        final String id, pal;
        final BlockPos at;
        final Rotation rot;
        final int[] cells;   // street: x, y, z triples (world)

        private TownPiece(int kind, String id, String pal, BlockPos at, Rotation rot, int[] cells, BoundingBox box) {
            super(PIECE.get(), 0, box);
            this.kind = kind; this.id = id; this.pal = pal; this.at = at; this.rot = rot; this.cells = cells;
        }

        TownPiece(CompoundTag t) {
            super(PIECE.get(), t);
            kind = t.getInt("Kind"); id = t.getString("Tpl"); pal = t.getString("Pal");
            at = new BlockPos(t.getInt("X"), t.getInt("Y"), t.getInt("Z")); rot = Rotation.valueOf(t.getString("Rot"));
            cells = t.getIntArray("Cells");
        }

        @Override
        protected void addAdditionalSaveData(StructurePieceSerializationContext ctx, CompoundTag t) {
            t.putInt("Kind", kind); t.putString("Tpl", id); t.putString("Pal", pal);
            t.putInt("X", at.getX()); t.putInt("Y", at.getY()); t.putInt("Z", at.getZ()); t.putString("Rot", rot.name());
            t.put("Cells", new IntArrayTag(cells));
        }

        static BoundingBox box(int sx, int sy, int sz, BlockPos at, Rotation rot) {
            BlockPos a = HarbourKit.world(0, 0, 0, at, rot), b = HarbourKit.world(sx - 1, sy - 1, sz - 1, at, rot);
            return BoundingBox.fromCorners(a, b);
        }

        static TownPiece dock(HarbourKit.Dock d, BlockPos at, Rotation rot, String pal) {
            return new TownPiece(DOCK, d.id(), pal, at, rot, new int[0], box(d.sx(), d.sy(), d.sz(), at.below(16), rot).encapsulate(HarbourKit.world(d.sx() - 1, d.sy(), d.sz() - 1, at, rot)));
        }

        static TownPiece building(HarbourKit.Piece p, BlockPos at, Rotation rot, String pal) {
            return new TownPiece(BUILDING, p.id(), pal, at, rot, new int[0], box(p.sx(), p.sy(), p.sz(), at.below(4), rot).encapsulate(HarbourKit.world(p.sx() - 1, p.sy(), p.sz() - 1, at, rot)));
        }

        static TownPiece street(Ctx c, List<int[]> local, String pal) {
            int[] cells = new int[local.size() * 3];
            int x0 = Integer.MAX_VALUE, y0 = Integer.MAX_VALUE, z0 = Integer.MAX_VALUE, x1 = Integer.MIN_VALUE, y1 = Integer.MIN_VALUE, z1 = Integer.MIN_VALUE;
            for (int i = 0; i < local.size(); i++) {
                int[] l = local.get(i);
                BlockPos w = c.w(l[0], l[2]);
                cells[i * 3] = w.getX(); cells[i * 3 + 1] = l[1]; cells[i * 3 + 2] = w.getZ();
                x0 = Math.min(x0, w.getX()); x1 = Math.max(x1, w.getX()); z0 = Math.min(z0, w.getZ()); z1 = Math.max(z1, w.getZ());
                y0 = Math.min(y0, l[1]); y1 = Math.max(y1, l[1]);
            }
            return new TownPiece(STREET, "street", pal, new BlockPos(x0, y0, z0), Rotation.NONE, cells, new BoundingBox(x0, y0 - 4, z0, x1, y1 + 4, z1));
        }

        @Override
        public void postProcess(WorldGenLevel level, StructureManager sm, ChunkGenerator gen, RandomSource rnd, BoundingBox chunk, ChunkPos cp, BlockPos pivot) {
            switch (kind) {
                case DOCK -> dock(level, chunk);
                case BUILDING -> building(level, chunk);
                default -> street(level, chunk);
            }
        }

        private void dock(WorldGenLevel level, BoundingBox chunk) {
            HarbourKit.Dock d = HarbourKit.dock(DOCK_TIER);
            BlockPos.MutableBlockPos mp = new BlockPos.MutableBlockPos();
            // land head: clear the ground above the deck, fill under it (as PortManager.terraform)
            for (int i = 0; i < d.sx(); i++) for (int k = 0; k < d.shoreZ(); k++) {
                BlockPos w = HarbourKit.world(i, 0, k, at, rot);
                if (!chunk.isInside(w.getX(), chunk.minY(), w.getZ())) continue;
                for (int y = at.getY() + 4; y <= at.getY() + 20; y++) {
                    BlockState st = level.getBlockState(mp.set(w.getX(), y, w.getZ()));
                    if (!st.isAir() && PortManager.natural(st)) level.setBlock(mp, Blocks.AIR.defaultBlockState(), 2);
                }
                for (int y = at.getY() - 1; y > at.getY() - 16; y--) {
                    BlockState st = level.getBlockState(mp.set(w.getX(), y, w.getZ()));
                    if (st.isAir() || st.getFluidState().is(FluidTags.WATER) || st.canBeReplaced()) level.setBlock(mp, HarbourKit.role(pal, "stone").defaultBlockState(), 2);
                    else break;
                }
            }
            HarbourKit.place(level, level.getLevel().getStructureManager(), d.id(), at, rot, pal, chunk);
            HarbourKit.extendPilings(level, d.pilings(), at, rot, HarbourKit.role(pal, "log"), chunk);
        }

        private void building(WorldGenLevel level, BoundingBox chunk) {
            HarbourKit.Piece p = HarbourKit.piece(id);
            int pad = at.getY();
            Block plinth = HarbourKit.role(pal, "stone");
            BlockPos.MutableBlockPos mp = new BlockPos.MutableBlockPos();
            for (int u = 0; u < p.sx(); u++) for (int v = 0; v < p.sz(); v++) {
                BlockPos w = HarbourKit.world(u, 0, v, at, rot);
                int x = w.getX(), z = w.getZ();
                if (!chunk.isInside(x, chunk.minY(), z)) continue;
                boolean body = u >= p.bx() && u < p.bx() + p.bw() && v >= p.bz() && v < p.bz() + p.bd();
                int top = level.getHeight(Heightmap.Types.WORLD_SURFACE_WG, x, z) - 1;
                for (int y = Math.max(top, pad + 1); y > pad; y--) {
                    BlockState st = level.getBlockState(mp.set(x, y, z));
                    if (!st.isAir() && (PortManager.natural(st) || st.getFluidState().is(FluidTags.WATER))) level.setBlock(mp, Blocks.AIR.defaultBlockState(), 2);
                }
                for (int y = pad + p.sy(); y > pad; y--) {   // tree crowns overhanging the footprint
                    BlockState st = level.getBlockState(mp.set(x, y, z));
                    if (st.is(BlockTags.LEAVES) || st.is(BlockTags.LOGS)) level.setBlock(mp, Blocks.AIR.defaultBlockState(), 2);
                }
                if (body) for (int y = pad - 1; y > pad - 12; y--) {
                    BlockState st = level.getBlockState(mp.set(x, y, z));
                    if (st.isAir() || st.canBeReplaced() || st.getFluidState().is(FluidTags.WATER) || st.is(BlockTags.LEAVES)) level.setBlock(mp, plinth.defaultBlockState(), 2);
                    else break;
                }
            }
            HarbourKit.place(level, level.getLevel().getStructureManager(), id, at, rot, pal, chunk);
            grade(level, chunk, p, pad);
            // villagers (one per bed) inside, spawned once: in the chunk that holds the door
            BlockPos door = HarbourKit.world(p.doorX(), 1, p.doorZ(), at, rot);
            if (p.villagers() > 0 && chunk.isInside(door.getX(), chunk.minY(), door.getZ())) {
                BlockPos in = HarbourKit.world(p.bx() + p.bw() / 2, 1, p.bz() + p.bd() / 2, at, rot);
                for (int n = 0; n < p.villagers(); n++) {
                    Villager v = EntityType.VILLAGER.create(level.getLevel());
                    if (v == null) continue;
                    v.moveTo(in.getX() + 0.5, in.getY(), in.getZ() + 0.5, 0, 0);
                    v.setVillagerData(v.getVillagerData().setType(VillagerType.byBiome(level.getBiome(in))));
                    v.finalizeSpawn(level, level.getCurrentDifficultyAt(in), MobSpawnType.STRUCTURE, null);
                    v.setPersistenceRequired();
                    level.addFreshEntityWithPassengers(v);
                }
            }
        }

        /** Two rings around the body: natural ground more than {@code ring} from the floor is cut / built up to it. */
        private void grade(WorldGenLevel level, BoundingBox chunk, HarbourKit.Piece p, int pad) {
            BlockPos.MutableBlockPos mp = new BlockPos.MutableBlockPos();
            int sea = level.getSeaLevel();
            for (int u = p.bx() - 2; u < p.bx() + p.bw() + 2; u++) for (int v = p.bz() - 2; v < p.bz() + p.bd() + 2; v++) {
                int di = u < p.bx() ? p.bx() - u : u >= p.bx() + p.bw() ? u - (p.bx() + p.bw() - 1) : 0;
                int dk = v < p.bz() ? p.bz() - v : v >= p.bz() + p.bd() ? v - (p.bz() + p.bd() - 1) : 0;
                int ring = Math.max(di, dk);
                if (ring == 0) continue;
                BlockPos w = HarbourKit.world(u, 0, v, at, rot);
                int x = w.getX(), z = w.getZ();
                if (!chunk.isInside(x, chunk.minY(), z)) continue;
                int nat = ground(level, x, z);
                if (nat == Integer.MIN_VALUE || nat < sea - 1) continue;
                int target = PadBlend.target(pad - 1, nat, ring);
                if (target == nat) continue;
                BlockState old = level.getBlockState(mp.set(x, nat, z));
                BlockState cap = PortManager.ownCap(old) != null ? old : Blocks.GRASS_BLOCK.defaultBlockState();
                if (target < nat) {
                    for (int y = level.getHeight(Heightmap.Types.WORLD_SURFACE_WG, x, z) - 1; y > target; y--) {
                        BlockState st = level.getBlockState(mp.set(x, y, z));
                        if (!st.isAir() && PortManager.natural(st)) level.setBlock(mp, Blocks.AIR.defaultBlockState(), 2);
                    }
                    if (PortManager.terrain(level.getBlockState(mp.set(x, target, z)))) level.setBlock(mp, cap, 2);
                } else {
                    BlockState fill = PortManager.fillUnder(cap);
                    level.setBlock(mp.set(x, nat, z), fill, 2);
                    for (int y = nat + 1; y <= target; y++) {
                        BlockState st = level.getBlockState(mp.set(x, y, z));
                        if (st.isAir() || st.canBeReplaced() || st.getFluidState().is(FluidTags.WATER)) level.setBlock(mp, y == target ? cap : fill, 2);
                    }
                }
            }
        }

        /** First natural ground block from the surface down (trees and plants skipped). */
        static int ground(WorldGenLevel level, int x, int z) {
            BlockPos.MutableBlockPos mp = new BlockPos.MutableBlockPos();
            int top = level.getHeight(Heightmap.Types.WORLD_SURFACE_WG, x, z) - 1;
            for (int y = top; y > top - 48; y--) if (PortManager.terrain(level.getBlockState(mp.set(x, y, z)))) return y;
            return Integer.MIN_VALUE;
        }

        private void street(WorldGenLevel level, BoundingBox chunk) {
            BlockState path = HarbourKit.role(pal, "path").defaultBlockState();
            BlockState fill = Blocks.DIRT.defaultBlockState();
            BlockPos.MutableBlockPos mp = new BlockPos.MutableBlockPos();
            for (int i = 0; i + 2 < cells.length; i += 3) {
                int x = cells[i], y = cells[i + 1], z = cells[i + 2];
                if (!chunk.isInside(x, chunk.minY(), z)) continue;
                BlockState cur = level.getBlockState(mp.set(x, y, z));
                if (!cur.isAir() && !PortManager.natural(cur) && !cur.getFluidState().is(FluidTags.WATER) && !cur.is(BlockTags.LEAVES)) continue;   // a piece already stands here (the dock deck)
                for (int k = 1; k <= 4; k++) {
                    BlockState st = level.getBlockState(mp.set(x, y + k, z));
                    if (!st.isAir() && (PortManager.natural(st) || st.getFluidState().is(FluidTags.WATER))) level.setBlock(mp, Blocks.AIR.defaultBlockState(), 2);
                }
                level.setBlock(mp.set(x, y, z), path, 2);
                for (int yy = y - 1; yy > y - 10; yy--) {
                    BlockState st = level.getBlockState(mp.set(x, yy, z));
                    if (st.isAir() || st.canBeReplaced() || st.getFluidState().is(FluidTags.WATER) || st.is(BlockTags.LEAVES)) level.setBlock(mp, fill, 2);
                    else break;
                }
            }
        }
    }
}
