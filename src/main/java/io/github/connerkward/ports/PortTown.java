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
public class PortTown extends Structure {
    /** With Tradewind Lib loaded the structure is {@link PortTownRival} (the lib's rival-existence test sees the confirmed site, MM-D556). */
    public static final MapCodec<PortTown> CODEC = Structure.simpleCodec(s -> KeepLinkGuard.lib() ? PortTownRival.make(s) : new PortTown(s));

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
        int top(int lx, int lz) { return top(lx, lz, true); }
        int topExact(int lx, int lz) { return top(lx, lz, false); }
        private int top(int lx, int lz, boolean margin) {
            BlockPos p = w(lx, lz);
            int k = KeepLink.floorTop(p.getX(), p.getZ());   // kept (older-world) chunk: its real ground (MM-D556 Q273 A)
            if (k != Integer.MIN_VALUE) return k;
            int g = townGround(gen, ha, rs, p.getX(), p.getZ());
            return margin ? KeepLink.ground(p.getX(), p.getZ(), g) : KeepLink.groundExact(p.getX(), p.getZ(), g);   // MM-D561: blended toward kept chunks within 7 chunks
        }
        /** Town cell (lx, lz) lies in or within {@link KeepLink#MARGIN} of a kept chunk: nothing of the town is placed there. */
        boolean kept(int lx, int lz) { BlockPos p = w(lx, lz); return KeepLink.keptNear(p.getX(), p.getZ()); }
        /** Any column of the town-local box (sampled every 8 blocks and at the edges) in a kept chunk. */
        boolean kept(int x0, int z0, int x1, int z1) {
            for (int x = x0; ; x = Math.min(x + 8, x1)) {
                for (int z = z0; ; z = Math.min(z + 8, z1)) { if (kept(x, z)) return true; if (z >= z1) break; }
                if (x >= x1) break;
            }
            return false;
        }
    }

    /** Is Tradewind Lib loaded (checked without touching its classes)? */
    static final class KeepLinkGuard {
        static boolean lib() { try { return net.neoforged.fml.ModList.get() != null && net.neoforged.fml.ModList.get().isLoaded("tradewind_lib"); } catch (Throwable t) { return false; } }
    }

    static final String ID = "tradewind_harbor_villages:port_town";

    /**
     * Q201 B: a generated port town is a placed harbour of its own: its dock head's berth is adopted ({@link PortsApi#adoptPort}, cap T2) so it joins the
     * sea graph, and as a {@code #minecraft:village} structure Country Roads / civ-layer already give it a caravan-road node (same id cr:startChunk).
     * Berths: the middle of the dock template's berth box and one block either side along the shore.
     */
    static void adopt(net.minecraft.server.level.ServerLevel level, long key, BlockPos centre, StructureStart ss) {
        TownPiece dock = null;
        for (StructurePiece pc : ss.getPieces()) if (pc instanceof TownPiece tp && (tp.kind == TownPiece.DOCK || tp.kind == TownPiece.STAGE)) { dock = tp; break; }   // the main dock head (a second pier is not adopted)
        if (dock == null) return;
        if (dock.kind == TownPiece.STAGE) {   // river landing stage: ships berth alongside it
            HarbourKit.Dock d = HarbourKit.dock(DOCK_TIER);
            List<BlockPos> sb = new ArrayList<>();
            String[] q = dock.id.split(":");
            List<RiverQuay.Berth> usable = new ArrayList<>();
            for (int i = 3; i < q.length; i++) usable.add(RiverQuay.Berth.load(q[i]));
            for (int[] p : RiverQuay.shipPoints(Integer.parseInt(q[1]), Integer.parseInt(q[2]), d.shoreZ(), usable)) sb.add(HarbourKit.world(p[0], 0, p[1], dock.at, dock.rot).atY(level.getSeaLevel()));
            boolean ok = PortsApi.adoptPort(level, key, ID, centre.atY(level.getSeaLevel()), sb, DOCK_TIER);
            PortManager.LOG.info("[ports] port town {} (key {}) -> adoptPort {} (river stage, berth {})", centre.toShortString(), key, ok ? "queued" : "REFUSED", sb.get(0).toShortString());
            return;
        }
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
            hit = java.util.Optional.ofNullable(PortTownSite.coarse(
                    (x, z) -> { Boolean k = KeepLink.wet(x, z); return k != null ? k : waterBiome(src.getNoiseBiome(QuartPos.fromBlock(x), QuartPos.fromBlock(sea), QuartPos.fromBlock(z), sampler)); },
                    (x, z) -> KeepLink.wet(x, z) == null && riverBiome(src.getNoiseBiome(QuartPos.fromBlock(x), QuartPos.fromBlock(sea), QuartPos.fromBlock(z), sampler)),
                    cp.getMiddleBlockX(), cp.getMiddleBlockZ(), PortTown.scanRadius()));
            raw.put(key, hit);
        }
        return hit.orElse(null);
    }

    /** Hard cap on height lookups (cached or not, so it is deterministic) for one findGenerationPoint. Worst case used: 5 fine points x 31 + exactShore ~34 = ~190. Neighbour cells cost 0 (biome-only). */
    static final int MAX_SAMPLES = 1200;
    /** portTownSeaShelf (MM-D556 Q272 A): the wide search over the cell's 16-block grid reads up to ~2,700 heights (gen8 replay); per cell. */
    static final int MAX_SAMPLES_WIDE = 4000;

    /** Per-start sample budget; exceeding it fails the site (the start gets no town). */
    static final class Budget {
        int used;
        final int max;
        Budget() { this(MAX_SAMPLES); }
        Budget(int max) { this.max = max; }
        static final class Exceeded extends RuntimeException { Exceeded() { super("port town height budget", null, false, false); } }
        void spend() { if (++used > max) throw new Exceeded(); }
    }

    /** Ground heights per column, shared by scan / shoreDistance / padRange / exactShore and by neighbouring starts of the same level. Key packs x, z and the height mode; bounded. */
    private static final java.util.Map<net.minecraft.world.level.levelgen.RandomState, java.util.Map<Long, Integer>> HEIGHTS_BY_LEVEL =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());
    static final int HEIGHT_CACHE_MAX = 200_000;

    static long heightKey(int x, int z, int mode) { return ((((long) x & 0x3FFFFFFL) << 26 | ((long) z & 0x3FFFFFFL)) << 2) | (mode & 3); }

    /** Generator ground under a town being laid out, before any blending. One town is laid out more than once (the game asks for its start again about a
     *  minute later, 2-4 s each time, MM-556): the second time the heights are already here. Bounded like the map above. */
    private static final java.util.Map<net.minecraft.world.level.levelgen.RandomState, java.util.Map<Long, Integer>> TOWN_GROUND =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());

    private static int townGround(ChunkGenerator gen, net.minecraft.world.level.LevelHeightAccessor ha, net.minecraft.world.level.levelgen.RandomState rs, int x, int z) {
        var cache = TOWN_GROUND.computeIfAbsent(rs, r -> new java.util.concurrent.ConcurrentHashMap<>());
        return cachedHeights(cache, heightMode(ha), (a, b) -> gen.getBaseHeight(a, b, Heightmap.Types.OCEAN_FLOOR_WG, ha, rs) - 1, new Budget(Integer.MAX_VALUE)).applyAsInt(x, z);
    }

    private static java.util.function.IntBinaryOperator heights(GenerationContext ctx, Budget bud) {
        ChunkGenerator gen = ctx.chunkGenerator();
        var cache = HEIGHTS_BY_LEVEL.computeIfAbsent(ctx.randomState(), r -> new java.util.concurrent.ConcurrentHashMap<>());
        return cachedHeights(cache, heightMode(ctx.heightAccessor()), (x, z) -> {
            int k = KeepLink.floorTop(x, z);   // kept (older-world) chunk: its real ground, not the generator's (MM-D556 Q273 A)
            if (k != Integer.MIN_VALUE) return k;
            int g = gen.getBaseHeight(x, z, Heightmap.Types.OCEAN_FLOOR_WG, ctx.heightAccessor(), ctx.randomState()) - 1;
            return KeepLink.ground(x, z, g);   // MM-D561: a new chunk within 7 chunks of kept ones is blended toward them (vanilla Blender)
        }, bud);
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
        // The sea only. River, beach, shore and coast biomes are land or too narrow for a harbour: heights confirm real water (resolve()).
        if (b.is(net.minecraft.tags.BiomeTags.IS_OCEAN)) return true;
        return b.unwrapKey().map(k -> k.location().getPath()).orElse("").contains("ocean");
    }

    /** Big-river biomes (MM-D547 Q258 A): heights decide whether the channel is wide, deep and long enough ({@link PortTownSite#riverBody}). */
    static boolean riverBiome(Holder<Biome> b) {
        if (b.is(net.minecraft.tags.BiomeTags.IS_RIVER)) return true;
        String p = b.unwrapKey().map(k -> k.location().getPath()).orElse("");
        return p.equals("river") || p.equals("frozen_river");
    }

    @Override
    protected Optional<GenerationStub> findGenerationPoint(GenerationContext ctx) {
        return plan(ctx, true).map(p -> new GenerationStub(p.at(), b -> { for (TownPiece t : p.pieces()) b.addPiece(t); }));
    }

    /** A planned town: the start position and its pieces. */
    record Plan(BlockPos at, List<TownPiece> pieces) {}

    static boolean shelf() { try { return PortsConfig.PORT_TOWN_SEA_SHELF.get(); } catch (IllegalStateException e) { return false; } }

    static int[] berthBox() {
        var sc = PortManager.sidecar("port_t" + DOCK_TIER + "_plains").getAsJsonObject("berth");
        HarbourKit.Dock dock0 = HarbourKit.dock(DOCK_TIER);
        return new int[]{dock0.sx(), dock0.shoreZ(), sc.get("x").getAsInt(), sc.get("z").getAsInt(), sc.get("w").getAsInt(), sc.get("d").getAsInt()};
    }

    private static final java.util.Map<net.minecraft.world.level.levelgen.RandomState, java.util.Map<String, Optional<Site>>> CONFIRMED_BY_LEVEL =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());

    /**
     * MM-D556 Q272 A (portTownSeaShelf): the cell's CONFIRMED site: its biome-only coarse site resolved on heights (wide search, shelving rules), or
     * empty. Depends only on the cell (scan centred on the cell's start chunk, its own budget), so a neighbour's answer is the one that cell's own start
     * gets; cached per level.
     */
    static Optional<Site> confirmed(GenerationContext ctx, int i, int j) {
        var m = CONFIRMED_BY_LEVEL.computeIfAbsent(ctx.randomState(), r -> new java.util.concurrent.ConcurrentHashMap<>());
        String key = ctx.seed() + ":" + i + ":" + j + ":" + heightMode(ctx.heightAccessor());
        Optional<Site> hit = m.get(key);
        if (hit != null) return hit;
        Optional<Site> r = Optional.empty();
        PortTownSite.Cand coarse = coarseSite(ctx, i, j);
        int[] sc = PortTownSite.startChunk(ctx.seed(), i, j);
        ChunkPos cp = new ChunkPos(sc[0], sc[1]);
        // a start chunk that is kept (older-world) is never generated, so that cell has no town and must not thin a neighbour away
        // (port-sites test: cell -11,-55 confirmed a town at -118,-856 whose start chunk is kept)
        if (coarse != null && !KeepLink.kept(cp.getMiddleBlockX(), cp.getMiddleBlockZ())) {
            r = resolve(heights(ctx, new Budget(MAX_SAMPLES_WIDE)), ctx.chunkGenerator().getSeaLevel(), coarse, PortsConfig.PORT_TOWN_MAX_RANGE.get(), berthBox(),
                    true, cp.getMiddleBlockX(), cp.getMiddleBlockZ(), scanRadius());
        }
        if (m.size() > 8192) m.clear();
        m.put(key, r);
        return r;
    }

    /** Everything findGenerationPoint decides (site, thinning, berth, body, layout, viability); empty = no town in this cell. Deterministic per cell. */
    static Optional<Plan> plan(GenerationContext ctx, boolean log) {
        if (!PortsConfig.PORT_TOWN.get()) return Optional.empty();
        ChunkGenerator gen = ctx.chunkGenerator();
        int sea = gen.getSeaLevel();
        boolean shelf = shelf();
        // Q201 B. A cell's coarse site is decided from the biome source alone (coarseSite); heights confirm real water (hard water rule,
        // porttown-fix 2026-12-16: no fallback to the coarse point, which put towns 80-200 blocks from water, gen7 -755,-1760 and -446,-1976).
        // Thinning to MIN_APART: 0.7.3 among the neighbours' biome-only coarse sites (zero height samples); with portTownSeaShelf (MM-D556 Q272 A)
        // among CONFIRMED sites only, so a coarse site whose water fails no longer thins a real one away.
        int ci = Math.floorDiv(ctx.chunkPos().x, PortTownSite.SPACING), cj = Math.floorDiv(ctx.chunkPos().z, PortTownSite.SPACING);
        PortTownSite.Cand coarse = coarseSite(ctx, ci, cj);
        if (coarse == null) return Optional.empty();
        Optional<Site> site;
        Budget bud;
        if (shelf) {
            site = confirmed(ctx, ci, cj);
            if (site.isPresent()) {
                PortTownSite.Cand own = site.get().cand();
                if (!PortTownSite.kept(ctx.seed(), ci, cj, own.x(), own.z(), (a, b) -> confirmed(ctx, a, b).map(o -> new int[]{o.cand().x(), o.cand().z()}).orElse(null)))
                    return Optional.empty();
            }
            bud = new Budget(MAX_SAMPLES_WIDE);
        } else {
            if (!PortTownSite.kept(ctx.seed(), ci, cj, coarse.x(), coarse.z(), (a, b) -> {
                PortTownSite.Cand o = coarseSite(ctx, a, b);
                return o == null ? null : new int[]{o.x(), o.z()};
            })) return Optional.empty();
            bud = new Budget();
            site = resolve(heights(ctx, bud), sea, coarse, PortsConfig.PORT_TOWN_MAX_RANGE.get(), berthBox());
        }
        var h = heights(ctx, bud);
        if (site.isEmpty()) {
            if (log) PortManager.LOG.debug("[ports] port town start {}: no confirmed water at the coarse site, no harbor here", ctx.chunkPos());
            return Optional.empty();
        }
        PortTownSite.Cand cand = site.get().cand();
        int bestT = site.get().shore();
        int cx = cand.x(), cz = cand.z(), c0;
        try { c0 = h.applyAsInt(cx, cz); } catch (Budget.Exceeded e) { return Optional.empty(); }
        Rotation best = TURNS[cand.dir()];
        HarbourKit.Dock dock = HarbourKit.dock(DOCK_TIER);
        // the dock's shore row (local z = shoreZ) at the shoreline, its centre on the probe line
        BlockPos d = StructureTemplate.transform(new BlockPos(0, 0, 1), Mirror.NONE, best, BlockPos.ZERO);
        BlockPos shoreAt = new BlockPos(cx + d.getX() * bestT, 0, cz + d.getZ() * bestT);
        BlockPos off = StructureTemplate.transform(new BlockPos(dock.sx() / 2, 0, dock.shoreZ()), Mirror.NONE, best, BlockPos.ZERO);
        BlockPos origin = shoreAt.subtract(off);
        Ctx c = new Ctx(gen, ctx.heightAccessor(), ctx.randomState(), origin, best, sea);
        BlockPos sq = c.w(dock.sx() / 2, -8);
        // The berth and the open water behind it are decided from heights alone.
        boolean berthOk, deepOk;
        try {
            berthOk = berthOk(h, c, sea, cand.shelving());
            deepOk = cand.river() ? PortTownSite.riverBody(h, sea, cx, cz, cand.dir(), bestT) : PortTownSite.deepAhead(h, sea, cx, cz, cand.dir(), bestT, cand.shelf());
        } catch (Budget.Exceeded e) { return Optional.empty(); }
        if (!berthOk || !deepOk) {
            if (log) PortManager.LOG.info("[ports] port town start {}: berth water {} / open water / river body ahead {} ({}), no harbor here", ctx.chunkPos(), berthOk, deepOk, cand.river() ? "river" : "sea");
            return Optional.empty();
        }
        Holder<Biome> biome = ctx.biomeSource().getNoiseBiome(QuartPos.fromBlock(cx), QuartPos.fromBlock(c0), QuartPos.fromBlock(cz), ctx.randomState().sampler());
        String pal = Palettes.styleId(null, null, biome.unwrapKey().map(k -> k.location().toString()).orElse("minecraft:plains"), Palettes.loadedMods());
        List<TownPiece> pieces = layout(c, pal, ctx.random(), cand.shelving(), cand.river() && riverStage(), log);   // the bed is dug only for the real town: Country Roads' look-ahead does not need it
        // The layout also runs inside Country Roads' oracle (its heights are the generator's, TerrainSampler.exact): the oracle must see the
        // streets and the gate (caravan-roads TownRoads) and must not announce a town that real generation drops as not viable.
        // MM-D533 (Q241): a layout that is only the dock (no market square: the land behind the shore is a fjord wall, a cliff or more water) used to be
        // kept, which left a lone wooden platform with no town (gen6: 2248,-269 and 3 more of the 8 harbors). A harbor needs its quay and a town.
        int buildings = countBuildings(pieces);
        if (!viable(buildings, berthOk, deepOk)) {
            if (log) PortManager.LOG.info("[ports] port town start {}: only {} buildings behind the shore (need {}), no harbor here", ctx.chunkPos(), buildings, MIN_BUILDINGS);
            return Optional.empty();
        }
        // MM-D601 (Q313 A): SR no longer deletes a port town near a planned river (always_generates tag), so the town itself stays off every channel SR
        // will carve: no building or street on one. Quay, dock and berths may face a river.
        List<int[]> landBoxes = new ArrayList<>(), streetCells = new ArrayList<>();
        for (TownPiece p : pieces) {
            if (p.kind == TownPiece.BUILDING) { BoundingBox b = p.getBoundingBox(); landBoxes.add(new int[]{b.minX(), b.minZ(), b.maxX(), b.maxZ()}); }
            else if (p.kind == TownPiece.STREET) streetCells.add(p.cells);
        }
        String onRiver = StreamsLink.landOnChannel(landBoxes, streetCells, StreamsLink.PAD, StreamsLink::channel);
        if (onRiver != null) {
            if (log) PortManager.LOG.info("[ports] port town start {}: Streams Reflowing will carve a river at {} under the town, no harbor here", ctx.chunkPos(), onRiver);
            return Optional.empty();
        }
        if (log) {
            BoundingBox all = null;
            for (TownPiece p : pieces) all = all == null ? p.getBoundingBox() : all.encapsulate(p.getBoundingBox());
            int chan = pierChannel(c, 0, dock);
            boolean landing = pieces.stream().anyMatch(p -> p.kind == TownPiece.STAGE);
            String kind = !cand.river() ? "" : !riverStage() ? ", dock head" : jutting(chan, dock) ? ", channel " + chan + ": jutting pier"
                    : landing ? ", channel " + chan + ": parallel quay with a landing" : ", channel " + chan + ": quay without a landing (reason above)";
            PortManager.LOG.info("[ports] port town start {}: town at {} facing {} ({}{}{}), pieces {}..{}, kept-water rule {}", ctx.chunkPos(), sq, best, cand.river() ? "river" : "sea",
                    cand.shelf() ? ", shelf rules" : "", kind, all == null ? "-" : all.minX() + "," + all.minZ(), all == null ? "-" : all.maxX() + "," + all.maxZ(), KeepLink.on() ? "on" : "off");
        }
        return Optional.of(new Plan(sq.atY(c0), pieces));
    }

    /** A harbor town needs at least this many buildings (market square included); complete layouts have 20+, dock-only ones 0. */
    static final int MIN_BUILDINGS = 8;
    /** A harbor town needs its buildings, a berth with water at least 4 deep and 6 wide, and open water ahead of it. */
    static boolean viable(int buildings, boolean berthOk, boolean deepAhead) { return buildings >= MIN_BUILDINGS && berthOk && deepAhead; }

    /** The confirmed site of a coarse cell: the fine pad, its exact shore distance. */
    record Site(PortTownSite.Cand cand, int shore) {}

    /** Fine siting with no fallback: empty when fine() or exactShore() fails or the sample budget is blown. */
    static Optional<Site> resolve(java.util.function.IntBinaryOperator h, int sea, PortTownSite.Cand coarse, int maxRange) { return resolve(h, sea, coarse, maxRange, null); }

    /**
     * With a berth (dock sx, shoreZ and the berth box x, z, w, d) every pad is judged in full before it is taken: exact shore, the berth box 4 deep, and
     * the body ahead (open sea, or the river's width and length). A pad that fails any of them is skipped for the next one (a river bank is steep enough
     * for a berth only in places).
     */
    static Optional<Site> resolve(java.util.function.IntBinaryOperator h, int sea, PortTownSite.Cand coarse, int maxRange, int[] berth) {
        return resolve(h, sea, coarse, maxRange, berth, false, 0, 0, 0);
    }

    /** {@code wide} (portTownSeaShelf, MM-D556 Q272 A; river cells too since porttown-river-wide 2026-12-18): a cell is searched over its whole 16-block grid round (cx, cz) with the shelving rules. */
    static Optional<Site> resolve(java.util.function.IntBinaryOperator h, int sea, PortTownSite.Cand coarse, int maxRange, int[] berth, boolean wide, int cx, int cz, int radius) {
        try {
            int[] shoreOut = {-1};
            java.util.function.Predicate<PortTownSite.Cand> accept = pad -> {
                int shore = exactShore(h, sea, pad);
                if (shore < 0) return false;
                if (berth != null) {
                    if (!PortTownSite.berthOnPad(h, sea, pad, shore, berth[0], berth[1], berth[2], berth[3], berth[4], berth[5])) return false;
                    if (!(pad.river() ? PortTownSite.riverBody(h, sea, pad.x(), pad.z(), pad.dir(), shore) : PortTownSite.deepAhead(h, sea, pad.x(), pad.z(), pad.dir(), shore, pad.shelf()))) return false;
                    if (dockInKept(pad, shore, berth)) return false;
                }
                shoreOut[0] = shore;
                return true;
            };
            PortTownSite.Cand fine = wide ? PortTownSite.wide(h, sea, coarse, cx, cz, radius, maxRange, accept) : PortTownSite.fine(h, sea, coarse, maxRange, accept);
            return fine == null ? Optional.empty() : Optional.of(new Site(fine, shoreOut[0]));
        } catch (Budget.Exceeded e) {
            return Optional.empty();
        }
    }

    /** MM-D556 Q273 A: the main dock head (with {@link KeepLink#MARGIN} blocks round it) would come into a kept chunk. Off without kept chunks. */
    static boolean dockInKept(PortTownSite.Cand pad, int shore, int[] berth) {
        if (!KeepLink.on()) return false;
        HarbourKit.Dock dk = HarbourKit.dock(DOCK_TIER);
        Rotation rot = TURNS[pad.dir()];
        BlockPos mid = StructureTemplate.transform(new BlockPos(berth[0] / 2, 0, berth[1]), Mirror.NONE, rot, BlockPos.ZERO);
        int ox = pad.x() + PortTownSite.DIR[pad.dir()][0] * shore - mid.getX(), oz = pad.z() + PortTownSite.DIR[pad.dir()][1] * shore - mid.getZ();
        for (int u = 0; ; u = Math.min(u + 4, dk.sx() - 1)) {
            for (int v = 0; ; v = Math.min(v + 4, dk.sz() - 1)) {
                BlockPos w = StructureTemplate.transform(new BlockPos(u, 0, v), Mirror.NONE, rot, BlockPos.ZERO);
                if (KeepLink.keptNear(ox + w.getX(), oz + w.getZ())) return true;
                if (v >= dk.sz() - 1) break;
            }
            if (u >= dk.sx() - 1) break;
        }
        return false;
    }

    /** The dock's berth box (dock-local x 2..12, z 8..15 for tier 2) sampled through the town frame. */
    static boolean berthOk(java.util.function.IntBinaryOperator h, Ctx c, int sea, boolean river) {
        var b = PortManager.sidecar("port_t" + DOCK_TIER + "_plains").getAsJsonObject("berth");
        return PortTownSite.berthDeep((lx, lz) -> { BlockPos w = c.w(lx, lz); return h.applyAsInt(w.getX(), w.getZ()); }, sea,
                b.get("x").getAsInt(), b.get("z").getAsInt(), b.get("w").getAsInt(), b.get("d").getAsInt(), river ? PortTownSite.RIVER_SHALLOW_ROWS : 0);
    }
    static int countBuildings(List<TownPiece> pieces) { int n = 0; for (TownPiece p : pieces) if (p.kind == TownPiece.BUILDING) n++; return n; }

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
        for (int t = shore + (cand.shelving() ? PortTownSite.RIVER_NEAR_FROM : 3); t <= shore + 18; t += 3)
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

    static boolean riverStage() { try { return PortsConfig.RIVER_STAGE.get(); } catch (IllegalStateException e) { return true; } }
    /** A pier may jut into a river only when it takes at most this share of the channel (water from the old shoreline to the far bank). */
    static final double JUT_MAX_SHARE = 0.20;

    /** Jutting pier (dock head, 18 rows past the shoreline) on a river this wide? At most {@link #JUT_MAX_SHARE} of it: a channel of 90 or more,
     *  leaving at least 72 clear past the pier head. Narrower rivers get the parallel quay ({@link RiverQuay}). */
    static boolean jutting(int channel, HarbourKit.Dock dock) { return dock.sz() - dock.shoreZ() <= JUT_MAX_SHARE * channel; }

    /** The channel in front of a pier at {@code ox}: its own columns and its berth's, not the whole dock head's, so a bank at the far end of the head does not decide for it (MM-572). */
    static int pierChannel(Ctx c, int ox, HarbourKit.Dock dock) { return pierChannel(c::top, c.sea, ox, dock.sx(), dock.shoreZ()); }
    static int pierChannel(java.util.function.IntBinaryOperator top, int sea, int ox, int sx, int shoreZ) {
        return RiverQuay.channel(top, sea, ox + StraightPier.X0 - StraightPier.BERTH_W, ox + Math.min(sx - 1, StraightPier.X1 + StraightPier.BERTH_W), shoreZ);
    }

    static RiverQuay.Style riverQuayStyle() {
        try { return "timber".equalsIgnoreCase(PortsConfig.RIVER_QUAY_STYLE.get()) ? RiverQuay.Style.TIMBER : RiverQuay.Style.STONE; }
        catch (IllegalStateException e) { return RiverQuay.Style.STONE; }
    }

    /** {@code river}: shelving berth rules (a river, or the sea with portTownSeaShelf); {@code stage}: a river town gets a two-level quay with a lower
     *  berth along its face ({@link RiverQuay}) instead of dock heads jutting into the channel; its upper quay stands a block higher (sea + 1). */
    static List<TownPiece> layout(Ctx c, String pal, RandomSource rnd, boolean river, boolean stage, boolean dig) {
        HarbourKit.Dock dock = HarbourKit.dock(DOCK_TIER);
        int mid = dock.sx() / 2;
        boolean riverTown = stage;
        // Conner 2026-12-17: the quay type follows the river's width in front of the town: a jutting pier only on a wide river, else the parallel quay
        if (stage && jutting(pierChannel(c, 0, dock), dock)) stage = false;
        List<TownPiece> out = new ArrayList<>(), streets = new ArrayList<>();
        Occ occ = new Occ();
        // dock head
        if (!stage) out.add(TownPiece.dock(dock, c.w(0, 0).atY(c.sea - 3), c.rot, pal));
        occ.take(-1, -1, dock.sx(), stage ? dock.shoreZ() + RiverQuay.DEPTH : dock.sz());
        Set<Long> dockBox = new HashSet<>(occ.built);   // the dock head's own box, not a building (QuayStamps.Fit)
        int qy = stage ? c.sea + 1 : c.sea;   // the upper quay (and the lane) one block higher on a river: the lower berth sits below it
        // market square at the quay head
        int sqY = squareY(median(c, mid - 5, -13, mid + 5, -3), qy);
        TownPiece square = template(c, "market_square", mid - 5, -13, 0, sqY, pal, occ, true);
        if (square == null) return out;
        out.add(square);
        // quay lane along the shore (2 wide, rows -2..-1), out from the dock both ways while the ground is dry and gentle
        List<int[]> quay = new ArrayList<>();
        for (int dir : new int[]{-1, 1}) {
            int prev = qy;
            for (int i = 0; ; i++) {
                int x = dir < 0 ? -1 - i + 0 : dock.sx() + i;
                if (i > 34) break;
                int t = Math.max(c.top(x, -1), c.top(x, -2));
                if (c.kept(x, -1) || c.kept(x, -2)) break;   // MM-D556 Q273 A: nothing in a kept chunk
                if (c.top(x, -1) < c.sea - 1 || c.top(x, -2) < c.sea - 1 || Math.abs(t - prev) > 2) break;
                int y = Math.max(prev - 1, Math.min(prev + 1, Math.max(t, qy)));
                quay.add(new int[]{x, y, -1}); quay.add(new int[]{x, y, -2});
                prev = y;
            }
        }
        for (int x = 0; x < dock.sx(); x++) { quay.add(new int[]{x, qy, -1}); quay.add(new int[]{x, qy, -2}); }
        java.util.Map<Integer, Integer> quayY = new java.util.HashMap<>();
        for (int[] q : quay) quayY.put(q[0], q[1]);
        QuayFront.fillPits(quayY);
        for (int[] q : quay) q[1] = quayY.get(q[0]);
        for (int[] q : quay) occ.cells.add(Occ.key(q[0], q[2]));
        // river port fix 2026-12-16: a second pier along the quay when the water there takes one, and a stone quay front under the whole lane
        List<int[]> docks = new ArrayList<>();
        if (!stage) docks.add(new int[]{0, dock.sx() - 1});   // a river stage town has the quay wall right across (the stage stands in front of it)
        Integer pier2 = stage ? null : secondPier(c, dock, quayY, river);
        if (pier2 != null && c.kept(pier2 - 2, -2, pier2 + dock.sx() + 1, dock.sz() + 1)) pier2 = null;
        if (pier2 != null && riverTown && !jutting(pierChannel(c, pier2, dock), dock)) pier2 = null;
        List<QuayFront.Cell> berthDig = List.of();
        if (pier2 != null) {
            var bb = PortManager.sidecar("port_t" + DOCK_TIER + "_plains").getAsJsonObject("berth");
            berthDig = pierDig(c::top, c.sea, pier2, dock.shoreZ(), dock.pilings(), new int[]{bb.get("x").getAsInt(), bb.get("z").getAsInt(), bb.get("w").getAsInt(), bb.get("d").getAsInt()}, river);
            out.add(TownPiece.dock(dock, c.w(pier2, 0).atY(c.sea - 3), c.rot, pal));
            occ.take(pier2 - 1, -1, pier2 + dock.sx(), dock.sz());
            docks.add(new int[]{pier2, pier2 + dock.sx() - 1});
        }
        java.util.Map<Long, Integer> topMemo = new java.util.HashMap<>(), exactMemo = new java.util.HashMap<>();
        java.util.function.IntBinaryOperator top = (x, z) -> topMemo.computeIfAbsent(Occ.key(x, z), k -> c.top(x, z));
        java.util.function.IntBinaryOperator topExact = (x, z) -> exactMemo.computeIfAbsent(Occ.key(x, z), k -> c.topExact(x, z));
        int[] fronting = QuayFront.fronting(quayY.keySet(), dock.shoreZ(), docks, mid, RiverQuay.MIN_LANDING, topExact, c.sea);
        java.util.Map<Integer, Integer> wallY = new java.util.HashMap<>(quayY);   // the lane columns that get a quay: those with water in front
        if (fronting != null) wallY.keySet().removeIf(x -> x < fronting[0] || x > fronting[1]);
        List<QuayFront.Cell> quayFront = new ArrayList<>(QuayFront.plan(wallY, dock.shoreZ(), docks, top, topExact, c.sea, PortsConfig.HARBOUR_WATER_EXITS.get()));
        quayFront.addAll(berthDig);
        quayFront.removeIf(q -> c.kept(q.x(), q.z()));
        if (stage) quayFront.removeIf(q -> q.kind() == QuayFront.STEP);   // the lower berth's stairs are the landings on a river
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
        if (fronting != null && wallY.size() < quayY.size()) {   // past the quay the lane only runs on to the last front that opens onto it
            int lo = fronting[0], hi = fronting[1];
            for (int x : quayY.keySet()) if (x < lo || x > hi) for (int k = 0; k <= 1; k++) if (occ.built.contains(Occ.key(x, -3 - k))) { lo = Math.min(lo, x); hi = Math.max(hi, x); }
            int from = lo, to = hi;
            org.slf4j.LoggerFactory.getLogger("ports/quay-design").info("quay at town origin {}: water in front of columns {}..{} of a lane {} long, lane kept {}..{}", c.w(0, 0), fronting[0], fronting[1], quayY.size(), from, to);
            for (int[] q : quay) if (q[0] < from || q[0] > to) occ.cells.remove(Occ.key(q[0], q[2]));
            quay.removeIf(q -> q[0] < from || q[0] > to);
            quayY.keySet().removeIf(x -> x < from || x > to);
        }
        streets.add(TownPiece.street(c, quay, pal));
        // main street inland from the square, side streets along the shore
        List<int[]> main = new ArrayList<>();
        int[] prof = mainStreet(sqY, i -> c.top(mid, -14 - i), c.sea, 38);
        int len = prof.length;
        for (int i = 0; i < len; i++) if (c.kept(mid - 1, -14 - i) || c.kept(mid + 1, -14 - i)) { len = i; break; }
        for (int i = 0; i < len; i++) for (int dx = -1; dx <= 1; dx++) main.add(new int[]{mid + dx, prof[i], -14 - i});
        for (int[] m : main) occ.cells.add(Occ.key(m[0], m[2]));
        if (!main.isEmpty()) streets.add(TownPiece.street(c, main, pal, true));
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
                    if (c.top(x, rz) < c.sea - 1 || c.kept(x, rz - 1) || c.kept(x, rz + 1)) break;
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
        // reclaimed ground: water inside the town (a gap in the waterfront row, a backwater behind a street) is built up to a bank
        java.util.Set<Long> occupied = new HashSet<>(occ.built);
        occupied.addAll(occ.cells);
        quayFront.addAll(QuayFront.reclaim(occupied, top, c.sea));
        quayFront.removeIf(q -> c.kept(q.x(), q.z()));
        List<QuayFront.Cell> baseQuay = new ArrayList<>(quayFront);   // MM-497: the stamps' situations are read on the quay as 0.7.22 plans it
        java.util.Set<Integer> baseWall = new java.util.TreeSet<>();   // the river stage's run is measured on the wall as 0.7.22 builds it (MM-497: the design's flights and apron must not move its berths or cranes)
        for (QuayFront.Cell q : quayFront) if ((q.kind() == QuayFront.WALL || q.kind() == QuayFront.POST) && q.z() == dock.shoreZ() - 1 && q.y() == qy) baseWall.add(q.x());
        int[] landing = null;   // the lower landing's columns
        if (stage) {
            int least = PortsConfig.HARBOUR_DESIGN_V1.get() ? RiverQuay.MIN_LANDING : RiverQuay.MIN_RUN, sz = dock.shoreZ();
            landing = RiverQuay.stretch(top, c.sea, baseWall, mid, least, sz, x -> c.kept(x, sz - 1, x, sz + RiverQuay.DEPTH));
            if (landing == null) org.slf4j.LoggerFactory.getLogger("ports/quay-design").info("river quay at town origin {}: no landing, nowhere {} wall columns in a row (of {}) with {} blocks of water in front", c.w(0, 0), least, baseWall.size(), 4 * RiverQuay.DEPTH);
        }
        List<int[]> ends = new ArrayList<>();
        List<QuayStamps.Placed> stamps = new ArrayList<>();
        Set<Integer> reserved = new HashSet<>();   // wall columns no stair or post of ours may use: his own cells, and the river berth's cart ramp
        if (PortsConfig.HARBOUR_DESIGN_V1.get()) {   // MM-497: his hand-built quays stamped where their situation matches; ours are paced round them
            stamps.addAll(QuayStamps.forTown(baseQuay, docks, stage, c.sea, dock.shoreZ(), mid, topExact,
                    (x, z) -> occ.built.contains(Occ.key(x, z)) && !dockBox.contains(Occ.key(x, z)) || c.kept(x, z)
                            || (z == -1 || z == -2) && quayY.containsKey(x) && !wallY.containsKey(x), quayY, ends, landing));   // where the lane runs on past the quay an end turns no steps across it
            QuayEnd.clearTaper(quayFront, ends, dock.shoreZ() - 1);
            QuayEnd.clearTaper(baseQuay, ends, dock.shoreZ() - 1);
            stamps.removeIf(p -> c.kept(p.x(), p.z()));
            for (QuayStamps.Placed p : stamps) if (p.z() == dock.shoreZ() - 1 || p.z() == dock.shoreZ() - 2) reserved.add(p.x());
            if (landing != null) for (int x = landing[1] - RiverQuay.RAMP_COLS + 1; x <= landing[1]; x++) reserved.add(x);
        }
        boolean river2 = stage;   // on a river stage no dock head stands in its box: the wall runs right across it
        if (PortsConfig.HARBOUR_DESIGN_V1.get()) {   // MM-493: added blocks only, after Conner's hand-built examples (QuayDesign)
            QuayDesign.Plan dp = QuayDesign.plan(quayFront, quayY, dock.shoreZ(), docks, topExact, c.sea, stage,
                    (x, z) -> occupied.contains(Occ.key(x, z)) && !(river2 && dockBox.contains(Occ.key(x, z))) || c.kept(x, z), QuayStamps.ways(stamps, dock.shoreZ()), reserved);
            List<QuayFront.Cell> design = new ArrayList<>(dp.cells());
            quayFront.removeIf(q -> dp.replaced().contains(Occ.key(q.x(), q.z())));   // the recessed ghats' own deck cells (MM-D635 exception), nothing else
            org.slf4j.LoggerFactory.getLogger("ports/quay-design").info("quay design v1 at town origin {}: {}", c.w(0, 0), dp.report());
            design.removeIf(q -> c.kept(q.x(), q.z()));
            quayFront.addAll(QuayDesign.openWater(design, dock.shoreZ(), c.sea));
            quayFront.addAll(design);
        }
        List<QuayFront.Cell> stampCells = new ArrayList<>();
        if (PortsConfig.HARBOUR_DESIGN_V1.get()) {   // MM-497: his hand-built quays stamped where their situation matches; the design rules stay only outside them
            Set<Long> restore = new HashSet<>();
            List<QuayFront.Cell> design = QuayStamps.clearDesign(quayFront.stream().filter(q -> QuayDesign.isDesign(q.kind())).toList(), stamps, ends, restore, dock.shoreZ());
            quayFront.removeIf(q -> QuayDesign.isDesign(q.kind()));
            for (QuayFront.Cell q : baseQuay) if (restore.contains(Occ.key(q.x(), q.z())) && !quayFront.contains(q)) quayFront.add(q);
            quayFront.addAll(design);
            for (QuayStamps.Placed p : stamps) {
                stampCells.add(new QuayFront.Cell(p.x(), p.z(), p.y(), p.kind()));
            }
            QuayStamps.cutPosts(quayFront, stamps);
            for (QuayFront.Cell q : QuayDesign.streetPosts(mid, -14, prof, len, topExact, (x, z) -> occupied.contains(Occ.key(x, z)) || c.kept(x, z))) quayFront.add(q);
            if (!docks.isEmpty()) for (QuayStamps.Placed p : StairPosts.plan(quayFront, stamps, docks, c.sea, dock.shoreZ(), (x, z) -> occ.built.contains(Occ.key(x, z)) && !QuayFront.inDock(docks, x, 1) || c.kept(x, z)))
                stampCells.add(new QuayFront.Cell(p.x(), p.z(), p.y(), p.kind()));
            org.slf4j.LoggerFactory.getLogger("ports/quay-design").info("quay stamps at town origin {}: {} cells", c.w(0, 0), stampCells.size());
        }
        TownPiece riverQuay = null;
        List<RiverQuay.Berth> berths = List.of();
        Set<Integer> riverRow = new HashSet<>();   // wall columns the river berth uses (its bollards)
        if (landing != null) {   // the lower berth stands in front of the quay wall
            int x0 = landing[0], x1 = landing[1];
            berths = RiverQuay.berths(x0, x1, PortsConfig.HARBOUR_DESIGN_V1.get(), x -> c.kept(x, dock.shoreZ(), x, dock.shoreZ() + RiverQuay.DEPTH + RiverQuay.BERTH_W) ? 0 : RiverQuay.digDepth(top, c.sea, x, dock.shoreZ()));
            List<RiverQuay.Cell> rc = new ArrayList<>(RiverQuay.plan(x0, x1, dock.shoreZ(), qy, c.sea, berths, riverQuayStyle(), PortsConfig.HARBOUR_DESIGN_V1.get()));
            if (!PortsConfig.QUAY_CRANES.get()) Cranes.strip(rc);
            java.util.Set<Long> designWall = new HashSet<>();   // MM-497: no wall bollard on an edge flight, a ghat or the apron
            for (QuayFront.Cell q : quayFront) if (QuayDesign.isDesign(q.kind()) && q.kind() != QuayDesign.BLOCK) designWall.add(Occ.key(q.x(), q.z()));
            for (QuayFront.Cell q : stampCells) designWall.add(Occ.key(q.x(), q.z()));   // MM-526: nor where he built: his own bollards are in the stamp, and over a flight he cut ours hung in the air
            RiverQuay.dropBollards(rc, designWall);
            RiverQuay.dropCranes(rc, designWall, dock.shoreZ());
            for (RiverQuay.Berth b : berths) rc.addAll(RiverQuay.dig(top, c.sea, b, dock.shoreZ()));   // MM-D582: each berth dug to depth
            rc.removeIf(q -> c.kept(q.x(), q.z()));
            for (RiverQuay.Cell q : rc) if (q.z() == dock.shoreZ() - 1) riverRow.add(q.x());
            if (!rc.isEmpty()) riverQuay = TownPiece.riverQuay(c, rc, pal, x0, x1, berths);
            for (int x = x1 - RiverQuay.RAMP_COLS + 1; x <= x1; x++) riverRow.add(x);   // the ramp's way onto the deck stays open: no rope point
            if (PortsConfig.HARBOUR_DESIGN_V1.get() && stampCells.stream().noneMatch(q -> q.x() == x1 && q.z() == dock.shoreZ() + 1))
                stampCells.add(new QuayFront.Cell(x1, dock.shoreZ() + 1, qy + 1, QuayStamps.kind("role:fence", 1)));   // a post at the head of the ramp, as his has
        }
        if (RopePoints.state() != null) ropePoints(quayFront, stampCells, riverRow, dock.shoreZ() - 1, qy, berths);
        if (dig && PortsConfig.HARBOUR_FULL_DEPTH.get()) {
            long t0 = System.nanoTime();   // MM-556: first of all pieces, so every wall, step and pile placed later stands on the dug bed
            Set<Integer> quayColumns = new HashSet<>(baseWall);
            Set<Long> cut = new HashSet<>(), soil = new HashSet<>();
            for (QuayFront.Cell q : baseQuay) {
                if ((q.kind() == QuayFront.WALL || q.kind() == QuayFront.POST) && q.z() == dock.shoreZ() - 1) quayColumns.add(q.x());
                if (q.kind() == QuayFront.DREDGE) cut.add(Occ.key(q.x(), q.z()));
            }
            for (QuayFront.Cell q : stampCells) if (q.z() >= dock.shoreZ() && QuayStamps.isSoil(QuayStamps.block(QuayStamps.spec(q.kind())))) soil.add(Occ.key(q.x(), q.z()));
            List<int[]> piers = new ArrayList<>();
            for (int[] d : docks) { for (int x = d[0]; x <= d[1]; x++) quayColumns.add(x); piers.add(new int[]{d[0] + StraightPier.X0, d[0] + StraightPier.X1, StraightPier.END_Z}); }
            QuayDredge.Plan dug = QuayDredge.plan(QuayDredge.straight(quayColumns, dock.shoreZ()), piers, dock.shoreZ(), QuayDredge.MIN_DEPTH, QuayDredge.coarse(top, c.sea), c.sea, riverTown, (x, z) -> cut.contains(Occ.key(x, z)), (x, z) -> soil.contains(Occ.key(x, z)) || c.kept(x, z));
            org.slf4j.LoggerFactory.getLogger("ports/quay-design").info("quay bed at town origin {}: dug to {} blocks of water, {} columns, planned in {} ms", c.w(0, 0), dug.depth(), dug.cells().size(), (System.nanoTime() - t0) / 1000000);
            List<QuayFront.Cell> bedCells = QuayDredge.underSteps(dug.cells(), quayFront, c.sea);
            if (!bedCells.isEmpty()) out.add(0, TownPiece.quay(c, bedCells, pal));
        }
        List<QuayFront.Cell> whole = new ArrayList<>(quayFront);
        for (QuayFront.Cell q : stampCells) if (!QuayStamps.isOpen(QuayStamps.block(QuayStamps.spec(q.kind())))) whole.add(q);
        quayFront.addAll(QuayFront.seat(whole, dock.shoreZ() - 1, topExact, (x, z) -> occupied.contains(Occ.key(x, z)) && !dockBox.contains(Occ.key(x, z)) || c.kept(x, z), c.sea));
        if (!quayFront.isEmpty()) streets.add(0, TownPiece.quay(c, quayFront, pal));
        out.addAll(streets);   // streets last: they are laid over the graded ground
        if (riverQuay != null) out.add(riverQuay);
        if (!stampCells.isEmpty()) out.add(TownPiece.quay(c, stampCells, pal));   // last: his stamped cells are the final word on their own cells
        return out;
    }

    /** One in line with each end of every berth (MM-D771), then: turns about every ninth plain wall column into one that carries a rope connector ({@link RopePoints}): never a stair or beside one, a ladder's column, a bollard or a stamped cell. */
    static void ropePoints(List<QuayFront.Cell> quay, List<QuayFront.Cell> stampCells, Set<Integer> taken, int wallZ, int qy, List<RiverQuay.Berth> berths) {
        java.util.TreeSet<Integer> wall = new java.util.TreeSet<>(), run = new java.util.TreeSet<>();
        Set<Integer> no = new HashSet<>(taken);
        for (QuayFront.Cell q : quay) {
            if (q.z() != wallZ) continue;
            run.add(q.x());
            if (q.kind() == QuayFront.WALL && q.y() == qy) wall.add(q.x());
            if (QuayDesign.isStair(q.kind())) for (int d = -1; d <= 1; d++) no.add(q.x() + d);
        }
        for (QuayFront.Cell q : stampCells) {
            if (q.z() != wallZ) continue;
            boolean stair = QuayStamps.block(QuayStamps.spec(q.kind())).equals("role:stone_stairs");
            for (int d = stair ? -1 : 0; d <= (stair ? 1 : 0); d++) no.add(q.x() + d);
        }
        List<int[]> ends = new ArrayList<>();
        for (RiverQuay.Berth b : berths) ends.add(new int[]{b.start(), b.end()});
        Set<Integer> at = new HashSet<>();
        for (int x : run) {
            if (run.contains(x - 1)) continue;
            int e = x;
            while (run.contains(e + 1)) e++;
            at.addAll(RopePoints.columns(x, e, ends, k -> wall.contains(k) && !no.contains(k) && !QuayFront.isExitColumn(k, true)));
        }
        quay.replaceAll(q -> q.z() == wallZ && q.kind() == QuayFront.WALL && at.contains(q.x()) ? new QuayFront.Cell(q.x(), q.z(), q.y(), QuayFront.ROPE) : q);
    }

    /** The market square opens straight onto the quay lane (lane at sea level in front of the dock head): at most one block above it, so you
     *  walk down from the square to the quay (walkability fix 2026-12-16: a square median-graded up to sea + 3 stood 2-3 blocks over the lane);
     *  higher ground is cut (the square is flat-cut up to {@link #SQUARE_CUT}). */
    static int squareY(int median, int sea) { return Math.max(sea, Math.min(median, sea + 1)); }

    static final int SQUARE_CUT = 6;

    /** The main street's path heights inland from the square (row i at local z -14 - i): one-block steps from {@code start}, following the
     *  ground; ends where the ground is water or more than 4 off the path. */
    static int[] mainStreet(int start, java.util.function.IntUnaryOperator top, int sea, int maxLen) {
        int[] prof = new int[maxLen];
        int prev = start, len = maxLen;
        for (int i = 0; i < maxLen; i++) {
            int g = top.applyAsInt(i), t = Math.max(g, sea);
            int y = Math.max(prev - 1, Math.min(prev + 1, t));
            if (Math.abs(t - y) > 4 || g < sea - 1) { len = i; break; }
            prof[i] = y; prev = y;
        }
        return java.util.Arrays.copyOf(prof, len);
    }

    /** Second pier head (same dock template, same frame): local x of its origin, or null. Farthest first along the quay; lane under it and one
     *  column beyond each side, every piling over water, berth as deep as the main one's rule. */
    static Integer secondPier(Ctx c, HarbourKit.Dock dock, java.util.Map<Integer, Integer> laneY, boolean river) {
        var b = PortManager.sidecar("port_t" + DOCK_TIER + "_plains").getAsJsonObject("berth");
        int bx = b.get("x").getAsInt(), bz = b.get("z").getAsInt(), bw = b.get("w").getAsInt(), bd = b.get("d").getAsInt();
        return secondPier((x, z) -> c.top(x, z), c.sea, dock.sx(), dock.pilings(), new int[]{bx, bz, bw, bd}, laneY, river);
    }

    static final int PIER_GAP_MIN = 8, PIER_GAP_MAX = 40;

    /** Pure part of {@link #secondPier(Ctx, HarbourKit.Dock, java.util.Map, boolean)}: top = town-local ground height. */
    static Integer secondPier(java.util.function.IntBinaryOperator top, int sea, int sx, List<int[]> pilings, int[] berth, java.util.Map<Integer, Integer> laneY, boolean river) {
        for (int gap = PIER_GAP_MAX; gap >= PIER_GAP_MIN; gap -= 2) {
            for (int side : new int[]{1, -1}) {
                int ox = side > 0 ? sx + gap : -gap - sx;
                boolean ok = true;
                for (int x = ox - 1; x <= ox + sx && ok; x++) ok = laneY.containsKey(x);
                for (int[] p : pilings) { if (!ok) break; ok = top.applyAsInt(ox + p[0], p[1]) < sea - 1; }
                if (!ok) continue;
                if (!pierBerth(top, sea, ox, berth, river)) continue;
                return ox;
            }
        }
        return null;
    }

    /** Every column of a second pier's berth box: outer rows 4 water blocks deep, a river's near rows 2 (no sampling gaps: a pier is only added where it is sure). */
    static boolean pierBerth(java.util.function.IntBinaryOperator top, int sea, int ox, int[] berth, boolean river) {
        int shallow = river ? PortTownSite.RIVER_SHALLOW_ROWS : 0;
        for (int lx = berth[0]; lx < berth[0] + berth[2]; lx++)
            for (int lz = berth[1]; lz < berth[1] + berth[3]; lz++) {
                int need = lz - berth[1] < shallow ? PortTownSite.RIVER_SHALLOW_DEPTH : PortTownSite.MIN_BERTH_DEPTH;
                int depth = sea - 1 - top.applyAsInt(ox + lx, lz);
                if (depth < 1 || need - depth > BerthBasin.MAX_DIG) return false;   // open water, at most MAX_DIG short: dug at placement (pierDig)
            }
        return true;
    }

    /**
     * The second pier's berth dug to depth (BerthBasin rule, natural water only): every berth column to sea - 1 - need, a 2-block ring sloping back
     * to the natural bed; never under a piling, never landward of the row after the dock head's shore row. Cells are DIG with the floor y.
     */
    static List<QuayFront.Cell> pierDig(java.util.function.IntBinaryOperator top, int sea, int ox, int shoreZ, List<int[]> pilings, int[] berth, boolean river) {
        int shallow = river ? PortTownSite.RIVER_SHALLOW_ROWS : 0;
        java.util.Set<Long> piles = new HashSet<>();
        for (int[] p : pilings) piles.add(Occ.key(ox + p[0], p[1]));
        List<QuayFront.Cell> out = new ArrayList<>();
        for (int lx = berth[0] - 2; lx < berth[0] + berth[2] + 2; lx++)
            for (int lz = Math.max(shoreZ + 1, berth[1] - 2); lz < berth[1] + berth[3] + 2; lz++) {
                int x = ox + lx;
                if (piles.contains(Occ.key(x, lz))) continue;
                int nat = top.applyAsInt(x, lz);
                if (nat >= sea - 1) continue;   // not water: never dig land
                int row = Math.max(berth[1], Math.min(berth[1] + berth[3] - 1, lz));
                int need = row - berth[1] < shallow ? PortTownSite.RIVER_SHALLOW_DEPTH : PortTownSite.MIN_BERTH_DEPTH;
                int ring = Math.max(Math.max(berth[0] - lx, lx - (berth[0] + berth[2] - 1)), Math.max(berth[1] - lz, lz - (berth[1] + berth[3] - 1)));
                int floor = BerthBasin.floorY(nat, sea - 1 - need, Math.max(0, ring));
                if (floor < nat) out.add(new QuayFront.Cell(x, lz, floor, QuayFront.DIG));
            }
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
        if (c.kept(x0, z0, x1, z1)) return null;   // MM-D556 Q273 A: the piece (+ KeepLink.MARGIN: plinth, grade rings) stays out of kept chunks
        // dry ground under the whole body, within 3 below / 2 above the floor
        for (int x = bx0; x <= bx1; x += 2) for (int z = bz0; z <= bz1; z += 2) {
            int t = c.top(x, z);
            if (t < c.sea - 1 || t > y + (flat ? SQUARE_CUT : 2) || t < y - (flat ? 3 : 4)) return null;
        }
        occ.take(bx0, bz0, bx1, bz1);
        BlockPos at = c.w(ox, oz).atY(y);
        Rotation rot = c.rot().getRotated(in);
        return TownPiece.building(p, at, rot, pal);
    }

    // ---- piece ----

    static final class TownPiece extends StructurePiece {
        static final int DOCK = 0, BUILDING = 1, STREET = 2, QUAY = 3, STAGE = 4;
        final int kind;
        final String id, pal;
        final BlockPos at;
        final Rotation rot;
        final int[] cells;   // street: x, y, z triples (world)
        final boolean spine;   // the main street inland from the square; its inland end is the town's gate for caravan roads

        private TownPiece(int kind, String id, String pal, BlockPos at, Rotation rot, int[] cells, boolean spine, BoundingBox box) {
            super(PIECE.get(), 0, box);
            this.kind = kind; this.id = id; this.pal = pal; this.at = at; this.rot = rot; this.cells = cells; this.spine = spine;
        }

        TownPiece(CompoundTag t) {
            super(PIECE.get(), t);
            kind = t.getInt("Kind"); id = t.getString("Tpl"); pal = t.getString("Pal");
            at = new BlockPos(t.getInt("X"), t.getInt("Y"), t.getInt("Z")); rot = Rotation.valueOf(t.getString("Rot"));
            cells = t.getIntArray("Cells");
            spine = t.getBoolean("Spine");
        }

        @Override
        protected void addAdditionalSaveData(StructurePieceSerializationContext ctx, CompoundTag t) {
            t.putInt("Kind", kind); t.putString("Tpl", id); t.putString("Pal", pal);
            t.putInt("X", at.getX()); t.putInt("Y", at.getY()); t.putInt("Z", at.getZ()); t.putString("Rot", rot.name());
            t.put("Cells", new IntArrayTag(cells));
            t.putBoolean("Spine", spine);
        }

        static BoundingBox box(int sx, int sy, int sz, BlockPos at, Rotation rot) {
            BlockPos a = HarbourKit.world(0, 0, 0, at, rot), b = HarbourKit.world(sx - 1, sy - 1, sz - 1, at, rot);
            return BoundingBox.fromCorners(a, b);
        }

        static TownPiece dock(HarbourKit.Dock d, BlockPos at, Rotation rot, String pal) {
            // the box reaches the berths dug beside the pier and their slopes ({@link StraightPier#BERTHS})
            int m = StraightPier.BERTH_W + BerthBasin.SLOPE;
            return new TownPiece(DOCK, d.id(), pal, at, rot, new int[0], false, box(d.sx(), d.sy(), d.sz(), at.below(16), rot).encapsulate(HarbourKit.world(d.sx() - 1, d.sy(), d.sz() - 1, at, rot))
                    .encapsulate(HarbourKit.world(StraightPier.X1 + m, -16, StraightPier.END_Z + BerthBasin.SLOPE, at, rot)).encapsulate(HarbourKit.world(StraightPier.X0 - m, 0, StraightPier.BERTH_Z0, at, rot)));
        }

        static TownPiece building(HarbourKit.Piece p, BlockPos at, Rotation rot, String pal) {
            return new TownPiece(BUILDING, p.id(), pal, at, rot, new int[0], false, box(p.sx(), p.sy(), p.sz(), at.below(4), rot).encapsulate(HarbourKit.world(p.sx() - 1, p.sy(), p.sz() - 1, at, rot)));
        }

        static TownPiece street(Ctx c, List<int[]> local, String pal) { return street(c, local, pal, false); }

        static TownPiece street(Ctx c, List<int[]> local, String pal, boolean spine) {
            int[] cells = new int[local.size() * 3];
            int x0 = Integer.MAX_VALUE, y0 = Integer.MAX_VALUE, z0 = Integer.MAX_VALUE, x1 = Integer.MIN_VALUE, y1 = Integer.MIN_VALUE, z1 = Integer.MIN_VALUE;
            for (int i = 0; i < local.size(); i++) {
                int[] l = local.get(i);
                BlockPos w = c.w(l[0], l[2]);
                cells[i * 3] = w.getX(); cells[i * 3 + 1] = l[1]; cells[i * 3 + 2] = w.getZ();
                x0 = Math.min(x0, w.getX()); x1 = Math.max(x1, w.getX()); z0 = Math.min(z0, w.getZ()); z1 = Math.max(z1, w.getZ());
                y0 = Math.min(y0, l[1]); y1 = Math.max(y1, l[1]);
            }
            // + 1 round the cells: the shoulder bank (street(), MM-D604) writes the columns beside each cell, also across a chunk edge
            return new TownPiece(STREET, "street", pal, new BlockPos(x0, y0, z0), Rotation.NONE, cells, spine, new BoundingBox(x0 - 1, y0 - 4, z0 - 1, x1 + 1, y1 + 4, z1 + 1));
        }

        /** The quay front ({@link QuayFront}): cells are world x, top y, z, kind quadruples; {@code rot} is the town's (toward land = local -z). */
        static TownPiece quay(Ctx c, List<QuayFront.Cell> local, String pal) {
            int[] cells = new int[local.size() * 4];
            int x0 = Integer.MAX_VALUE, y0 = Integer.MAX_VALUE, z0 = Integer.MAX_VALUE, x1 = Integer.MIN_VALUE, y1 = Integer.MIN_VALUE, z1 = Integer.MIN_VALUE;
            for (int i = 0; i < local.size(); i++) {
                QuayFront.Cell q = local.get(i);
                BlockPos w = c.w(q.x(), q.z());
                cells[i * 4] = w.getX(); cells[i * 4 + 1] = q.y(); cells[i * 4 + 2] = w.getZ(); cells[i * 4 + 3] = q.kind();
                x0 = Math.min(x0, w.getX()); x1 = Math.max(x1, w.getX()); z0 = Math.min(z0, w.getZ()); z1 = Math.max(z1, w.getZ());
                y0 = Math.min(y0, q.y()); y1 = Math.max(y1, q.y());
            }
            return new TownPiece(QUAY, "quay", pal, new BlockPos(x0, y0, z0), c.rot, cells, false, new BoundingBox(x0 - GRADE_END_RINGS, y0 - QuayFront.MAX_FILL - 2, z0 - GRADE_END_RINGS, x1 + GRADE_END_RINGS, y1 + 3, z1 + GRADE_END_RINGS));
        }

        /** The river quay's lower berth ({@link RiverQuay}): cells are world x, y, z, kind, dir quintuples; {@code at} is the dock frame's origin (for
         *  the berths), {@code id} = "rq:x0:x1[:berth start x length]..." in town-local x (the usable berths). */
        static TownPiece riverQuay(Ctx c, List<RiverQuay.Cell> local, String pal, int x0, int x1, List<RiverQuay.Berth> usable) {
            int[] cells = new int[local.size() * 5];
            int bx0 = Integer.MAX_VALUE, bz0 = Integer.MAX_VALUE, bx1 = Integer.MIN_VALUE, bz1 = Integer.MIN_VALUE, by1 = Integer.MIN_VALUE;
            for (int i = 0; i < local.size(); i++) {
                RiverQuay.Cell q = local.get(i);
                BlockPos w = c.w(q.x(), q.z());
                cells[i * 5] = w.getX(); cells[i * 5 + 1] = q.y(); cells[i * 5 + 2] = w.getZ(); cells[i * 5 + 3] = q.kind(); cells[i * 5 + 4] = q.dir();
                bx0 = Math.min(bx0, w.getX()); bx1 = Math.max(bx1, w.getX()); bz0 = Math.min(bz0, w.getZ()); bz1 = Math.max(bz1, w.getZ()); by1 = Math.max(by1, q.y());
            }
            StringBuilder id = new StringBuilder("rq:" + x0 + ":" + x1);
            for (RiverQuay.Berth b : usable) id.append(':').append(b.save());
            return new TownPiece(STAGE, id.toString(), pal, c.w(0, 0).atY(c.sea - 3), c.rot, cells, false,
                    new BoundingBox(bx0, c.sea - 20, bz0, bx1, by1 + 5, bz1));
        }

        @Override
        public void postProcess(WorldGenLevel level, StructureManager sm, ChunkGenerator gen, RandomSource rnd, BoundingBox chunk, ChunkPos cp, BlockPos pivot) {
            switch (kind) {
                case DOCK -> dock(level, chunk);
                case STAGE -> stage(level, chunk);
                case BUILDING -> building(level, chunk);
                case QUAY -> quay(level, chunk);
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
            straighten(level, chunk, d);
            digBerths(level, chunk);
            HarbourKit.extendPilings(level, StraightPier.pilings(d.pilings(), PortsConfig.HARBOUR_DESIGN_V1.get()), at, rot, HarbourKit.role(pal, "log"), chunk);
        }

        /** Each berth beside the pier dug to its depth ({@link StraightPier#BERTHS}): natural blocks under the water become water down to
         *  sea - 1 - depth, sloping back to the natural bed over {@link BerthBasin#SLOPE} outside the box; only columns that are water at the surface. */
        private void digBerths(WorldGenLevel level, BoundingBox chunk) {
            int surface = level.getSeaLevel() - 1;
            BlockPos.MutableBlockPos mp = new BlockPos.MutableBlockPos();
            for (StraightPier.Berth b : StraightPier.BERTHS) {
                int target = surface - b.depth();
                for (int x = b.x0() - BerthBasin.SLOPE; x <= b.x1() + BerthBasin.SLOPE; x++) {
                    if (x >= StraightPier.X0 && x <= StraightPier.X1) continue;   // never under the pier
                    for (int z = StraightPier.BERTH_Z0; z <= StraightPier.END_Z + BerthBasin.SLOPE; z++) {
                        BlockPos w = HarbourKit.world(x, 0, z, at, rot);
                        if (!chunk.isInside(w.getX(), chunk.minY(), w.getZ()) || KeepLink.kept(w.getX(), w.getZ())) continue;
                        if (!level.getFluidState(mp.set(w.getX(), surface, w.getZ())).is(FluidTags.WATER)) continue;
                        int nat = surface;
                        while (nat > surface - 16 && level.getFluidState(mp.set(w.getX(), nat, w.getZ())).is(FluidTags.WATER)) nat--;
                        int ring = Math.max(Math.max(b.x0() - x, x - b.x1()), Math.max(0, z - StraightPier.END_Z));
                        int floor = BerthBasin.floorY(nat, target, Math.max(0, ring));
                        for (int y = floor + 1; y <= nat; y++) {
                            BlockState st = level.getBlockState(mp.set(w.getX(), y, w.getZ()));
                            if (PortManager.natural(st) || st.canBeReplaced()) level.setBlock(mp, Blocks.WATER.defaultBlockState(), 2);
                        }
                    }
                }
            }
        }

        /** The placed pier made one straight line with a high and a low side ({@link StraightPier}). */
        private void straighten(WorldGenLevel level, BoundingBox chunk, HarbourKit.Dock d) {
            BlockState plank = HarbourKit.role(pal, "planks").defaultBlockState(), stairs = HarbourKit.role(pal, "stairs").defaultBlockState();
            BlockPos l = StructureTemplate.transform(new BlockPos(0, 0, -1), Mirror.NONE, rot, BlockPos.ZERO);
            net.minecraft.core.Direction toLand = net.minecraft.core.Direction.fromDelta(l.getX(), 0, l.getZ());
            BlockPos px = StructureTemplate.transform(new BlockPos(1, 0, 0), Mirror.NONE, rot, BlockPos.ZERO);
            var FACING = net.minecraft.world.level.block.state.properties.BlockStateProperties.HORIZONTAL_FACING;
            var WATERLOGGED = net.minecraft.world.level.block.state.properties.BlockStateProperties.WATERLOGGED;
            int surface = level.getSeaLevel() - 1;
            BlockPos.MutableBlockPos mp = new BlockPos.MutableBlockPos();
            for (StraightPier.Edit e : StraightPier.plan(PortsConfig.HARBOUR_DESIGN_V1.get())) {
                BlockPos w = HarbourKit.world(e.x(), e.y(), e.z(), at, rot);
                if (!chunk.isInside(w.getX(), chunk.minY(), w.getZ()) || KeepLink.kept(w.getX(), w.getZ())) continue;
                boolean wet = w.getY() <= surface;
                switch (e.kind()) {
                    case StraightPier.AIR -> level.setBlock(w, (wet ? Blocks.WATER : Blocks.AIR).defaultBlockState(), 2);
                    case StraightPier.PLANK -> level.setBlock(w, plank, 2);
                    case StraightPier.STAIR -> {
                        BlockState st = stairs.hasProperty(FACING) ? stairs.setValue(FACING, toLand) : stairs;
                        if (wet && st.hasProperty(WATERLOGGED)) st = st.setValue(WATERLOGGED, true);
                        level.setBlock(w, st, 2);
                    }
                    case StraightPier.ROPE -> RopePoints.stand(level, w.below());
                    case StraightPier.BARREL -> { if (level.getBlockState(w).isAir()) level.setBlock(w, Blocks.BARREL.defaultBlockState(), 2); }
                    case StraightPier.LEDGE_STAIR -> {   // rises from the ledge (local +x) onto the high deck (local -x)
                        BlockState st = stairs.hasProperty(FACING) ? stairs.setValue(FACING, net.minecraft.core.Direction.fromDelta(-px.getX(), 0, -px.getZ())) : stairs;
                        level.setBlock(w, st, 2);
                    }
                    case StraightPier.STONE -> level.setBlock(w, HarbourKit.role(pal, "stone").defaultBlockState(), 2);
                    case StraightPier.TIP_STAIR -> {   // rises toward the pier's end (local +z)
                        BlockState st = stairs.hasProperty(FACING) ? stairs.setValue(FACING, toLand.getOpposite()) : stairs;
                        level.setBlock(w, st, 2);
                    }
                    case StraightPier.POST -> {   // 3 fences and a lantern on the deck block, only into air
                        BlockState fence = HarbourKit.role(pal, "fence").defaultBlockState();
                        boolean free = true;
                        for (int k = 1; k <= 4; k++) if (!level.getBlockState(mp.set(w.getX(), w.getY() + k, w.getZ())).isAir()) free = false;
                        if (free && !level.getBlockState(w).isAir()) {
                            for (int k = 1; k <= 3; k++) level.setBlock(mp.set(w.getX(), w.getY() + k, w.getZ()), fence, 2);
                            level.setBlock(mp.set(w.getX(), w.getY() + 4, w.getZ()), Blocks.LANTERN.defaultBlockState(), 2);
                        }
                    }
                    case StraightPier.MOVE -> {
                        BlockPos src = w.offset(px);
                        BlockState sb = level.getBlockState(src);
                        if (!sb.isAir() && level.getBlockState(w).isAir() && chunk.isInside(src.getX(), chunk.minY(), src.getZ())) {
                            level.setBlock(w, sb, 2);
                            level.setBlock(mp.set(src), Blocks.AIR.defaultBlockState(), 2);
                        }
                    }
                    default -> { }
                }
            }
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
                if (nat == Integer.MIN_VALUE) continue;
                // river port fix 2026-12-16: shallow water next to a building is reclaimed bank (built up to the waterline at least), not left as a moat
                boolean wet = nat < sea - 1;
                if (wet && nat < sea - 1 - PadBlend.MAX_BUILD) continue;
                int target = PadBlend.target(pad - 1, nat, ring);
                if (wet) target = Math.min(pad - 1, Math.max(target, sea - 1));
                if (target == nat) continue;
                gradeColumn(level, mp, x, z, nat, target);
            }
        }

        static final int GRADE_END_RINGS = 4;

        private static void gradeColumn(WorldGenLevel level, BlockPos.MutableBlockPos mp, int x, int z, int nat, int target) {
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

        /** First natural ground block from the surface down (trees and plants skipped). */
        static int ground(WorldGenLevel level, int x, int z) {
            BlockPos.MutableBlockPos mp = new BlockPos.MutableBlockPos();
            int top = level.getHeight(Heightmap.Types.WORLD_SURFACE_WG, x, z) - 1;
            for (int y = top; y > top - 48; y--) if (PortManager.terrain(level.getBlockState(mp.set(x, y, z)))) return y;
            return Integer.MIN_VALUE;
        }


        /** Local direction (dx, dz) to the world direction of this town's rotation. */
        private net.minecraft.core.Direction worldDir(int dx, int dz) {
            BlockPos t = StructureTemplate.transform(new BlockPos(dx, 0, dz), Mirror.NONE, rot, BlockPos.ZERO);
            return net.minecraft.core.Direction.fromDelta(t.getX(), 0, t.getZ());
        }

        /** MM-493 quay-end design cells (see {@link QuayDesign}): blocks, stairs, posts, dirt and path. */
        private void placeDesign(WorldGenLevel level, BlockPos.MutableBlockPos mp, int x, int y, int z, int kind, BlockState stone, BlockState aged) {
            if (kind == QuayDesign.DIRT || kind == QuayDesign.PATH) {   // the natural grass or dirt top block near y becomes dirt / path
                for (int yy = y + 2; yy >= y - 2; yy--) {
                    BlockState cur = level.getBlockState(mp.set(x, yy, z));
                    if (cur.getFluidState().is(FluidTags.WATER)) return;
                    if (!cur.is(Blocks.GRASS_BLOCK) && !cur.is(Blocks.DIRT) && !cur.is(Blocks.COARSE_DIRT) && !cur.is(Blocks.PODZOL)) continue;
                    BlockState above = level.getBlockState(mp.set(x, yy + 1, z));
                    if (!above.isAir() && !above.canBeReplaced()) return;
                    if (!above.isAir()) level.setBlock(mp.set(x, yy + 1, z), Blocks.AIR.defaultBlockState(), 2);
                    level.setBlock(mp.set(x, yy, z), kind == QuayDesign.PATH ? Blocks.DIRT_PATH.defaultBlockState() : Blocks.DIRT.defaultBlockState(), 2);
                    return;
                }
                return;
            }
            for (int k = 1; k <= 5; k++) {
                BlockState st = level.getBlockState(mp.set(x, y + k, z));
                if (!st.isAir() && (PortManager.natural(st) || st.getFluidState().is(FluidTags.WATER) || st.is(BlockTags.LEAVES))) level.setBlock(mp, Blocks.AIR.defaultBlockState(), 2);
            }
            BlockState there = level.getBlockState(mp.set(x, y, z));
            if (!there.isAir() && !there.canBeReplaced() && !there.getFluidState().is(FluidTags.WATER) && !PortManager.natural(there) && !there.is(BlockTags.LEAVES)) return;   // a piece stands here: never overwritten
            boolean wet = level.getFluidState(mp.set(x, y, z)).is(FluidTags.WATER);
            BlockState st = Moss.at(level.getSeed(), x, z) ? aged : stone;
            if (QuayDesign.isStair(kind)) {
                int[] d = QuayDesign.dir(kind);
                st = HarbourKit.role(pal, "stone_stairs").defaultBlockState();
                st = st.setValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.HORIZONTAL_FACING, worldDir(d[0], d[1]));
                if (wet) st = st.setValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.WATERLOGGED, true);
            }
            level.setBlock(mp.set(x, y, z), st, 2);
            fillDown(level, mp, x, y - 1, z, stone);
            if (QuayDesign.isPost(kind)) {   // 2 fences and a lantern
                BlockState fence = HarbourKit.role(pal, "fence").defaultBlockState();
                for (int k = 1; k <= 3; k++) {
                    BlockState cur = level.getBlockState(mp.set(x, y + k, z));
                    if (!cur.isAir() && !cur.canBeReplaced() && !cur.is(BlockTags.LEAVES)) return;
                }
                level.setBlock(mp.set(x, y + 1, z), fence, 2);
                level.setBlock(mp.set(x, y + 2, z), fence, 2);
                level.setBlock(mp.set(x, y + 3, z), Blocks.LANTERN.defaultBlockState(), 2);
            }
        }

        /** One stamp cell (MM-497, from his hand-built quay): the spec's block (a palette role or a literal block) with its properties, facing turned from the town frame. */
        @SuppressWarnings({"unchecked", "rawtypes"})
        private void placeStamp(WorldGenLevel level, BlockPos.MutableBlockPos mp, int x, int y, int z, int kind, net.minecraft.core.Direction toLand) {
            String spec = QuayStamps.spec(kind), id = QuayStamps.block(spec);
            BlockState st = id.startsWith("role:") ? HarbourKit.role(pal, id.substring(5)).defaultBlockState()
                    : net.minecraft.core.registries.BuiltInRegistries.BLOCK.get(net.minecraft.resources.ResourceLocation.parse(id)).defaultBlockState();
            int ax = -toLand.getStepZ(), az = toLand.getStepX();   // local +x in world
            for (var e : QuayStamps.props(spec).entrySet()) {
                String k = e.getKey(), v = e.getValue();
                if (k.equals("f")) {
                    int[] f = QuayStamps.facing(spec, QuayStamps.sign(kind));
                    int wx = f[0] * ax - f[1] * toLand.getStepX(), wz = f[0] * az - f[1] * toLand.getStepZ();
                    if (st.hasProperty(net.minecraft.world.level.block.state.properties.BlockStateProperties.HORIZONTAL_FACING))
                        st = st.setValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.HORIZONTAL_FACING, net.minecraft.core.Direction.fromDelta(wx, 0, wz));
                    continue;
                }
                if (k.equals("axis") && !v.equals("y")) v = (v.equals("x")) == (ax != 0) ? "x" : "z";
                for (net.minecraft.world.level.block.state.properties.Property p : st.getProperties())
                    if (p.getName().equals(k)) { var val = p.getValue(v); if (val.isPresent()) st = st.setValue(p, (Comparable) val.get()); }
            }
            BlockState cur = level.getBlockState(mp.set(x, y, z));
            if (cur.getFluidState().is(FluidTags.WATER) && st.hasProperty(net.minecraft.world.level.block.state.properties.BlockStateProperties.WATERLOGGED))
                st = st.setValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.WATERLOGGED, true);
            boolean beach = id.equals("minecraft:sand");
            if (beach) {   // his beach was sand because his shore was: elsewhere it is what the shore there is made of (-11,-167: two blocks of sand on a grass bank)
                st = shore(level, x, y, z);
                BlockState over = level.getBlockState(mp.set(x, y + 1, z)), below = level.getBlockState(mp.set(x, y - 1, z));
                if (st.is(BlockTags.DIRT) && over.is(BlockTags.DIRT)) st = Blocks.DIRT.defaultBlockState();
                if (st.is(BlockTags.DIRT) && below.is(Blocks.GRASS_BLOCK)) level.setBlock(mp, Blocks.DIRT.defaultBlockState(), 2);
                mp.set(x, y, z);
            }
            level.setBlock(mp, st, 2);
            if (QuayStamps.filled(spec) && !QuayStamps.isSoil(id) && y >= level.getSeaLevel() - 1) {   // bank gravel that slid onto a step
                BlockState over = level.getBlockState(mp.set(x, y + 1, z));
                if (over.getBlock() instanceof net.minecraft.world.level.block.FallingBlock) level.setBlock(mp, Blocks.AIR.defaultBlockState(), 2);
            }
            if (QuayStamps.filled(spec)) {   // MM-525: his stone and soil stand on the bed here too, however deep it is
                BlockState under = QuayStamps.isSoil(id) ? Blocks.DIRT.defaultBlockState() : beach ? st.is(BlockTags.DIRT) ? Blocks.DIRT.defaultBlockState() : st : HarbourKit.role(pal, "stone").defaultBlockState();
                fillDown(level, mp, x, y - 1, z, under);
            }
        }

        private void quay(WorldGenLevel level, BoundingBox chunk) {
            BlockState stone = HarbourKit.role(pal, "stone").defaultBlockState(), aged = HarbourKit.role(pal, "stone_aged").defaultBlockState();
            BlockState post = HarbourKit.role(pal, "wall").defaultBlockState();
            BlockPos l = StructureTemplate.transform(new BlockPos(0, 0, -1), Mirror.NONE, rot, BlockPos.ZERO);
            net.minecraft.core.Direction toLand = net.minecraft.core.Direction.fromDelta(l.getX(), 0, l.getZ());
            BlockPos.MutableBlockPos mp = new BlockPos.MutableBlockPos();
            for (int i = 0; i + 3 < cells.length; i += 4) {
                int x = cells[i], y = cells[i + 1], z = cells[i + 2], kind = cells[i + 3];
                if (!chunk.isInside(x, chunk.minY(), z)) continue;
                if (QuayStamps.isStamp(kind)) { placeStamp(level, mp, x, y, z, kind, toLand); continue; }
                if (kind == QuayFront.DIG) {
                    for (int yy = y + 1; yy < level.getSeaLevel() - 1; yy++) {
                        BlockState st = level.getBlockState(mp.set(x, yy, z));
                        if (PortManager.diggable(st) || st.canBeReplaced()) level.setBlock(mp, Blocks.WATER.defaultBlockState(), 2);
                    }
                    continue;
                }
                if (kind == QuayFront.FACE_LOW) for (int yy = level.getSeaLevel() - 1; yy > level.getSeaLevel() - 1 - QuayDredge.STEP_DEPTH; yy--) {
                    BlockState st = level.getBlockState(mp.set(x, yy, z));
                    if (st.isAir() || st.canBeReplaced() || PortManager.diggable(st)) level.setBlock(mp, Blocks.WATER.defaultBlockState(), 2);
                }
                if (kind == QuayFront.FACE || kind == QuayFront.FACE_LOW) {   // the bank under the wall: stone down to the dug bed, so no dirt or sand shows (or slides out) under the quay
                    for (int yy = level.getSeaLevel() - 1 - (kind == QuayFront.FACE_LOW ? QuayDredge.STEP_DEPTH : 0); yy > y; yy--) {
                        BlockState st = level.getBlockState(mp.set(x, yy, z));
                        if (st.isAir() || st.canBeReplaced() || st.getFluidState().is(FluidTags.WATER) || PortManager.diggable(st)) level.setBlock(mp, Moss.at(level.getSeed(), x, z) ? aged : stone, 2);
                    }
                    continue;
                }
                if (kind == QuayFront.DREDGE) {
                    for (int yy = y + 16; yy > y; yy--) {   // the bank and what grows on it
                        BlockState st = level.getBlockState(mp.set(x, yy, z));
                        if (!st.isAir() && (PortManager.natural(st) || st.is(BlockTags.LEAVES) || st.is(BlockTags.LOGS) || st.canBeReplaced())) level.setBlock(mp, Blocks.AIR.defaultBlockState(), 2);
                    }
                    for (int yy = y; yy >= y - 1; yy--) {
                        BlockState st = level.getBlockState(mp.set(x, yy, z));
                        if (st.isAir() || PortManager.natural(st) || st.canBeReplaced()) level.setBlock(mp, Blocks.WATER.defaultBlockState(), 2);
                    }
                    continue;
                }
                if (kind == QuayFront.FILL || kind == QuayFront.SHORE) {
                    if (!level.getFluidState(mp.set(x, y, z)).is(FluidTags.WATER) && !level.getBlockState(mp).isAir()) continue;   // already ground
                    for (int k = 1; k <= 3; k++) {
                        BlockState st = level.getBlockState(mp.set(x, y + k, z));
                        if (st.getFluidState().is(FluidTags.WATER) || (!st.isAir() && st.canBeReplaced())) level.setBlock(mp, Blocks.AIR.defaultBlockState(), 2);
                    }
                    BlockState shore = kind == QuayFront.SHORE ? shore(level, x, y, z) : Blocks.GRASS_BLOCK.defaultBlockState();
                    level.setBlock(mp.set(x, y, z), shore, 2);
                    for (int yy = y - 1; yy > y - QuayFront.MAX_FILL - 2; yy--) {
                        BlockState st = level.getBlockState(mp.set(x, yy, z));
                        if (!(st.isAir() || st.canBeReplaced() || st.getFluidState().is(FluidTags.WATER))) break;
                        level.setBlock(mp, yy >= y - 3 ? shore.is(Blocks.GRASS_BLOCK) ? Blocks.DIRT.defaultBlockState() : shore : stone, 2);
                    }
                    continue;
                }
                if (kind == QuayDesign.TRIM) {   // stub blend: shore at beach level where the stub's outer columns were, filled down
                    BlockState shore = shore(level, x, y, z), sand = shore.is(Blocks.GRASS_BLOCK) ? Blocks.DIRT.defaultBlockState() : shore;
                    for (int k = 1; k <= 5; k++) { BlockState st = level.getBlockState(mp.set(x, y + k, z)); if (!st.isAir() && (PortManager.natural(st) || st.getFluidState().is(FluidTags.WATER) || st.is(BlockTags.LEAVES))) level.setBlock(mp, Blocks.AIR.defaultBlockState(), 2); }
                    BlockState cur = level.getBlockState(mp.set(x, y, z));
                    if (cur.isAir() || cur.canBeReplaced() || cur.getFluidState().is(FluidTags.WATER) || PortManager.natural(cur)) level.setBlock(mp, shore, 2);
                    for (int yy = y - 1; yy > y - 7; yy--) { BlockState st = level.getBlockState(mp.set(x, yy, z)); if (st.isAir() || st.canBeReplaced() || st.getFluidState().is(FluidTags.WATER)) level.setBlock(mp, sand, 2); else break; }
                    continue;
                }
                if (kind == QuayDesign.OPEN) continue;   // MM-497: a cleared STEP / rounded tip corner: nothing is built, the water stays open
                if (QuayDesign.isDesign(kind)) { placeDesign(level, mp, x, y, z, kind, stone, aged); continue; }
                if (kind == QuayFront.LADDER) {   // MM-488 water exit: a ladder up the quay wall from under the surface to the deck block, in the first water row
                    // the wall behind it is a planned cell, often in the NEIGHBOUR chunk (not generated yet at this chunk's edge: it reads as air), so it is never read here
                    BlockState lad = Blocks.LADDER.defaultBlockState().setValue(net.minecraft.world.level.block.LadderBlock.FACING, toLand.getOpposite());
                    for (int yy : QuayFront.ladderRun(y, level.getSeaLevel(), yy -> {
                        BlockState cur = level.getBlockState(mp.set(x, yy, z));
                        return cur.isAir() || cur.canBeReplaced() || cur.getFluidState().is(FluidTags.WATER);
                    })) {
                        BlockState cur = level.getBlockState(mp.set(x, yy, z));
                        level.setBlock(mp, lad.setValue(net.minecraft.world.level.block.LadderBlock.WATERLOGGED, cur.getFluidState().is(FluidTags.WATER)), 2);
                    }
                    continue;
                }
                if (kind == QuayFront.STEP) {
                    BlockState st = HarbourKit.role(pal, "stone_stairs").defaultBlockState();
                    if (st.hasProperty(net.minecraft.world.level.block.state.properties.BlockStateProperties.HORIZONTAL_FACING) && toLand != null)
                        st = st.setValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.HORIZONTAL_FACING, toLand);
                    boolean wet = level.getFluidState(mp.set(x, y, z)).is(FluidTags.WATER);
                    if (wet && st.hasProperty(net.minecraft.world.level.block.state.properties.BlockStateProperties.WATERLOGGED))
                        st = st.setValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.WATERLOGGED, true);
                    BlockState cur = level.getBlockState(mp);
                    if (!cur.isAir() && !wet && !PortManager.natural(cur)) continue;
                    level.setBlock(mp, st, 2);
                    fillDown(level, mp, x, y - 1, z, stone);
                    continue;
                }
                for (int k = 1; k <= 5; k++) {
                    BlockState st = level.getBlockState(mp.set(x, y + k, z));
                    if (!st.isAir() && (PortManager.natural(st) || st.getFluidState().is(FluidTags.WATER) || st.is(BlockTags.LEAVES))) level.setBlock(mp, Blocks.AIR.defaultBlockState(), 2);
                }
                if (kind == QuayFront.RUBBLE) {   // loose stones on the dry bank past a quay end: the natural top block becomes weathered stone, nothing built under it
                    BlockState cur = level.getBlockState(mp.set(x, y, z));
                    if (PortManager.natural(cur) && !cur.isAir() && !cur.getFluidState().is(FluidTags.WATER)) level.setBlock(mp, aged, 2);
                    continue;
                }
                boolean old = kind == QuayFront.AGED || Moss.at(level.getSeed(), x, z);
                level.setBlock(mp.set(x, y, z), old ? aged : stone, 2);
                if (kind == QuayFront.POST) level.setBlock(mp.set(x, y + 1, z), post, 2);
                if (kind == QuayFront.ROPE) RopePoints.stand(level, new BlockPos(x, y, z));
                fillDown(level, mp, x, y - 1, z, stone);
            }
            // the wall's face is stone from the deck to the waterline: fillDown stops at the first natural block, and over a low landing the bank's own dirt looked out (-138,-123)
            for (int i = 0; i + 3 < cells.length; i += 4) {
                int x = cells[i], z = cells[i + 2], kind = cells[i + 3];
                if (kind != QuayFront.WALL && kind != QuayFront.POST && kind != QuayFront.ROPE && kind != QuayDesign.EDGE && !QuayDesign.isGhat(kind) || !chunk.isInside(x, chunk.minY(), z) || KeepLink.kept(x, z)) continue;
                for (int yy = cells[i + 1] - 1; yy >= level.getSeaLevel() - 1; yy--) {
                    BlockState st = level.getBlockState(mp.set(x, yy, z));
                    if (!st.isAir() && PortManager.natural(st) && !st.getFluidState().is(FluidTags.WATER)) level.setBlock(mp, Moss.at(level.getSeed(), x, z) ? aged : stone, 2);
                }
            }
            // no moat: a spit of real shore (later features and the carve shield can leave one the plan could not see) that shuts still water
            // against the wall is cut through to the open water beyond it
            int sea = level.getSeaLevel(), front = frontRow(cells, toLand.getStepX(), toLand.getStepZ());
            for (int i = 0; i + 3 < cells.length; i += 4) {
                int kind = cells[i + 3];
                if (!frontWall(kind, -(cells[i] * toLand.getStepX() + cells[i + 2] * toLand.getStepZ()), front) || !chunk.isInside(cells[i], chunk.minY(), cells[i + 2])) continue;
                int[] col = new int[QuayFront.POCKET_ROWS + 1];   // 0 water, 1 land, 2 other (built / unknown)
                for (int k = 1; k <= QuayFront.POCKET_ROWS; k++) {
                    BlockState st = level.getBlockState(mp.set(cells[i] - toLand.getStepX() * k, sea - 1, cells[i + 2] - toLand.getStepZ() * k));
                    col[k] = st.getFluidState().is(FluidTags.WATER) ? 0 : PortManager.natural(st) && !st.isAir() ? 1 : 2;
                }
                int fill = QuayFront.moatFill(col);
                if (fill > 0) {   // a narrow strip of still water against the shore: the quay runs on into the bank (unconditional, as in 0.7.22: never fewer cells)
                    for (int k = 1; k <= fill; k++) {
                        int wx = cells[i] - toLand.getStepX() * k, wz = cells[i + 2] - toLand.getStepZ() * k, wy = cells[i + 1];
                        if (KeepLink.kept(wx, wz)) break;
                        for (int yy = wy + 1; yy <= wy + 3; yy++) {
                            BlockState st = level.getBlockState(mp.set(wx, yy, wz));
                            if (st.getFluidState().is(FluidTags.WATER) || (!st.isAir() && st.canBeReplaced())) level.setBlock(mp, Blocks.AIR.defaultBlockState(), 2);
                        }
                        level.setBlock(mp.set(wx, wy, wz), Moss.at(level.getSeed(), wx, wz) ? aged : stone, 2);
                        fillDown(level, mp, wx, wy - 1, wz, stone);
                    }
                    continue;
                }
                int[] cut = QuayFront.moatCut(col);
                if (cut == null) continue;
                for (int k = cut[0]; k < cut[1]; k++) {
                    int wx = cells[i] - toLand.getStepX() * k, wz = cells[i + 2] - toLand.getStepZ() * k;
                    if (KeepLink.kept(wx, wz)) break;
                    for (int yy = sea + 16; yy >= sea; yy--) {
                        BlockState st = level.getBlockState(mp.set(wx, yy, wz));
                        if (!st.isAir() && (PortManager.natural(st) || st.is(BlockTags.LEAVES) || st.is(BlockTags.LOGS))) level.setBlock(mp, Blocks.AIR.defaultBlockState(), 2);
                    }
                    for (int yy = sea - 1; yy >= sea - 2; yy--) {
                        BlockState st = level.getBlockState(mp.set(wx, yy, wz));
                        if (st.isAir() || PortManager.natural(st)) level.setBlock(mp, Blocks.WATER.defaultBlockState(), 2);
                    }
                }
            }
            gradeEnds(level, chunk, toLand, sea, mp);
        }

        /**
         * Along-shore coordinates of the quay's END columns only: those narrower than the full quay (the taper steps the water face inward) or weathered.
         * Full-width columns (the middle of the quay, the run-on) are never in the set, so the grade never touches ground beside them. Pure; {@code cells}
         * are x, y, z, kind quads, {@code toLand} = (stepX, stepZ); depth {@code d} grows toward the water (the landward lane row z = -1 has the lowest d).
         */
        /** Kinds that make a column part of the full-width quay: a flight, river steps or a rope point in the wall row do not make it an end. */
        private static boolean deckColumn(int k) {
            return k == QuayFront.PAVE || k == QuayFront.WALL || k == QuayFront.POST || k == QuayFront.AGED || k == QuayFront.ROPE || k == QuayDesign.EDGE || QuayDesign.isGhat(k);
        }

        /** Depth toward the water of the quay wall's row. */
        static int frontRow(int[] cells, int stepX, int stepZ) {
            int max = Integer.MIN_VALUE;
            for (int i = 0; i + 3 < cells.length; i += 4) if (cells[i + 3] == QuayFront.WALL || cells[i + 3] == QuayFront.POST) max = Math.max(max, -(cells[i] * stepX + cells[i + 2] * stepZ));
            return max;
        }

        /** A wall column the bank in front is closed up to or cut away from: also one whose bollard was taken off or that carries a post (157,42: each left a one-block slot in the quay's edge). */
        static boolean frontWall(int kind, int depth, int front) {
            return kind == QuayFront.WALL || kind == QuayFront.POST || kind == QuayFront.ROPE || depth == front && (kind == QuayDesign.BLOCK || kind == QuayDesign.GHAT_POST);
        }

        static Set<Integer> endColumns(int[] cells, int stepX, int stepZ) {
            int alongX = -stepZ, alongZ = stepX, maxD = Integer.MIN_VALUE;
            java.util.Map<Integer, Integer> colMax = new java.util.HashMap<>();
            Set<Integer> aged = new HashSet<>();
            for (int i = 0; i + 3 < cells.length; i += 4) {
                int k = cells[i + 3];
                if (!deckColumn(k)) continue;
                int d = -(cells[i] * stepX + cells[i + 2] * stepZ), al = cells[i] * alongX + cells[i + 2] * alongZ;
                colMax.merge(al, d, Math::max);
                if (k == QuayFront.AGED) aged.add(al);
                maxD = Math.max(maxD, d);
            }
            Set<Integer> out = new HashSet<>(aged);
            for (var e : colMax.entrySet()) if (e.getValue() < maxD) out.add(e.getKey());
            return out;
        }

        /** Grade dry natural ground within {@link #GRADE_END_RINGS} of quay end columns so no lip or drop remains where the end meets real terrain. */
        private void gradeEnds(WorldGenLevel level, BoundingBox chunk, net.minecraft.core.Direction toLand, int sea, BlockPos.MutableBlockPos mp) {
            int alongX = -toLand.getStepZ(), alongZ = toLand.getStepX();
            Set<Long> quayCols = new HashSet<>();
            for (int i = 0; i + 3 < cells.length; i += 4) {
                int k = cells[i + 3];
                if (k == QuayFront.PAVE || k == QuayFront.WALL || k == QuayFront.POST || k == QuayFront.AGED || k == QuayFront.ROPE || k == QuayFront.STEP || (QuayDesign.isDesign(k) && k != QuayDesign.DIRT && k != QuayDesign.PATH && k != QuayDesign.OPEN)) quayCols.add(Occ.key(cells[i], cells[i + 2]));
            }
            Set<Integer> endAlong = endColumns(cells, toLand.getStepX(), toLand.getStepZ());
            if (endAlong.isEmpty()) return;
            List<int[]> endCells = new ArrayList<>();
            int minX = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
            for (int i = 0; i + 3 < cells.length; i += 4) {
                int k = cells[i + 3];
                if (!deckColumn(k)) continue;
                int al = cells[i] * alongX + cells[i + 2] * alongZ;
                if (!endAlong.contains(al)) continue;
                endCells.add(new int[]{cells[i], cells[i + 1], cells[i + 2]});
                minX = Math.min(minX, cells[i]); maxX = Math.max(maxX, cells[i]);
                minZ = Math.min(minZ, cells[i + 2]); maxZ = Math.max(maxZ, cells[i + 2]);
            }
            if (endCells.isEmpty()) return;
            int x0 = Math.max(chunk.minX(), minX - GRADE_END_RINGS), x1 = Math.min(chunk.maxX(), maxX + GRADE_END_RINGS);
            int z0 = Math.max(chunk.minZ(), minZ - GRADE_END_RINGS), z1 = Math.min(chunk.maxZ(), maxZ + GRADE_END_RINGS);
            for (int gx = x0; gx <= x1; gx++) for (int gz = z0; gz <= z1; gz++) {
                if (quayCols.contains(Occ.key(gx, gz)) || KeepLink.kept(gx, gz)) continue;
                int bestRing = Integer.MAX_VALUE, bestD2 = Integer.MAX_VALUE, ey = 0;
                for (int[] ec : endCells) {
                    int dx = gx - ec[0], dz = gz - ec[2];
                    int ring = Math.max(Math.abs(dx), Math.abs(dz));
                    int d2 = dx * dx + dz * dz;
                    if (ring < bestRing || (ring == bestRing && d2 < bestD2)) { bestRing = ring; bestD2 = d2; ey = ec[1]; }
                }
                if (bestRing == 0 || bestRing > GRADE_END_RINGS) continue;
                int nat = ground(level, gx, gz);
                if (nat == Integer.MIN_VALUE || nat < sea - 1) continue;
                BlockState natSt = level.getBlockState(mp.set(gx, nat, gz));
                if (!PortManager.natural(natSt)) continue;
                boolean blocked = false;
                for (int yy = nat + 1; yy <= Math.max(nat, ey) + 2; yy++) {
                    BlockState st = level.getBlockState(mp.set(gx, yy, gz));
                    if (!st.isAir() && !PortManager.natural(st) && !st.getFluidState().is(FluidTags.WATER)) { blocked = true; break; }
                }
                if (blocked) continue;
                int target = PadBlend.target(ey, nat, bestRing);
                if (target < nat) target = Math.max(target, Math.min(nat, sea));   // a cut never takes dry land below sea level (cuts only land that stands above the water)
                if (target > nat) {
                    int minW = GRADE_END_RINGS + 1;
                    for (int wx = -GRADE_END_RINGS; wx <= GRADE_END_RINGS; wx++) for (int wz = -GRADE_END_RINGS; wz <= GRADE_END_RINGS; wz++) {
                        int d = Math.max(Math.abs(wx), Math.abs(wz));
                        if (d == 0 || d >= minW) continue;
                        int nx = gx + wx, nz = gz + wz;
                        if (level.hasChunk(nx >> 4, nz >> 4) && level.getFluidState(mp.set(nx, sea - 1, nz)).is(FluidTags.WATER)) minW = d;
                    }
                    target = Math.max(nat, Math.min(target, sea - 1 + minW));
                }
                if (target != nat) gradeColumn(level, mp, gx, gz, nat, target);
            }
        }

        private void stage(WorldGenLevel level, BoundingBox chunk) {
            BlockState plank = HarbourKit.role(pal, "planks").defaultBlockState(), log = HarbourKit.role(pal, "log").defaultBlockState();
            BlockState stone = HarbourKit.role(pal, "stone").defaultBlockState(), aged = HarbourKit.role(pal, "stone_aged").defaultBlockState();
            BlockState stairs = HarbourKit.role(pal, "stone_stairs").defaultBlockState(), wallB = HarbourKit.role(pal, "wall").defaultBlockState();
            Block slabB = HarbourKit.role(pal, "stone_slab");
            BlockPos l = StructureTemplate.transform(new BlockPos(0, 0, -1), Mirror.NONE, rot, BlockPos.ZERO);
            net.minecraft.core.Direction toLand = net.minecraft.core.Direction.fromDelta(l.getX(), 0, l.getZ()), toWater = toLand.getOpposite();
            BlockPos a = StructureTemplate.transform(new BlockPos(1, 0, 0), Mirror.NONE, rot, BlockPos.ZERO);
            net.minecraft.core.Direction along = net.minecraft.core.Direction.fromDelta(a.getX(), 0, a.getZ());   // town-local +x
            var FACING = net.minecraft.world.level.block.state.properties.BlockStateProperties.HORIZONTAL_FACING;
            var WATERLOGGED = net.minecraft.world.level.block.state.properties.BlockStateProperties.WATERLOGGED;
            var AXIS = net.minecraft.world.level.block.state.properties.BlockStateProperties.AXIS;
            BlockPos.MutableBlockPos mp = new BlockPos.MutableBlockPos();
            for (int i = 0; i + 4 < cells.length; i += 5) {
                int x = cells[i], y = cells[i + 1], z = cells[i + 2], k = cells[i + 3], dir = cells[i + 4];
                if (!chunk.isInside(x, chunk.minY(), z) || KeepLink.kept(x, z)) continue;
                boolean wet = level.getFluidState(mp.set(x, y, z)).is(FluidTags.WATER);
                net.minecraft.core.Direction rise = dir < 0 ? along.getOpposite() : along;
                switch (k) {
                    case RiverQuay.DECK_STONE, RiverQuay.DECK_PLANK, RiverQuay.SOLID -> {
                        clearAbove(level, mp, x, y, z, 4);
                        boolean timber = k == RiverQuay.DECK_PLANK;
                        level.setBlock(mp.set(x, y, z), timber ? plank : (Moss.at(level.getSeed(), x, z) ? aged : stone), 2);
                        if (!timber) fillDown(level, mp, x, y - 1, z, stone);
                    }
                    case RiverQuay.PIER -> fillDown(level, mp, x, y, z, stone);
                    case RiverQuay.FENDER -> {
                        for (int yy = y; yy > y - QuayFront.MAX_FILL - 2; yy--) {
                            BlockState st = level.getBlockState(mp.set(x, yy, z));
                            if (!(st.isAir() || st.canBeReplaced() || st.getFluidState().is(FluidTags.WATER))) break;
                            level.setBlock(mp, log, 2);
                        }
                    }
                    case RiverQuay.BOLLARD -> { clearAbove(level, mp, x, y - 1, z, 3); level.setBlock(mp.set(x, y, z), dir == RiverQuay.BOLLARD_TIMBER ? log : wallB, 2); }
                    case RiverQuay.CUT -> level.setBlock(mp.set(x, y, z), Blocks.AIR.defaultBlockState(), 2);   // the quay wall over a flight cut into it
                    case RiverQuay.STAIR, RiverQuay.WATER_STAIR -> {
                        clearAbove(level, mp, x, Math.max(y, level.getSeaLevel() - 1), z, 3);   // a step under the surface keeps its water above
                        BlockState st = stairs.hasProperty(FACING) ? stairs.setValue(FACING, rise) : stairs;
                        if (wet && st.hasProperty(WATERLOGGED)) st = st.setValue(WATERLOGGED, true);
                        level.setBlock(mp.set(x, y, z), st, 2);
                        fillDown(level, mp, x, y - 1, z, stone);
                    }
                    case RiverQuay.SLAB, RiverQuay.SLIP -> {
                        clearAbove(level, mp, x, Math.max(y, level.getSeaLevel() - 1), z, 3);
                        BlockState st = slabB.defaultBlockState();
                        if (wet && st.hasProperty(WATERLOGGED)) st = st.setValue(WATERLOGGED, true);
                        level.setBlock(mp.set(x, y, z), st, 2);
                        fillDown(level, mp, x, y - 1, z, stone);
                    }
                    case RiverQuay.CRANE_POST -> { for (int yy = y; yy <= y + 4; yy++) level.setBlock(mp.set(x, yy, z), log, 2); }
                    case RiverQuay.CRANE_ARM -> level.setBlock(mp.set(x, y, z), log.hasProperty(AXIS) ? log.setValue(AXIS, toWater.getAxis()) : log, 2);
                    case RiverQuay.DIG -> {   // berth dug to depth: natural blocks over the new floor become water (below the surface block)
                        for (int yy = y + 1; yy < level.getSeaLevel() - 1; yy++) {
                            BlockState st = level.getBlockState(mp.set(x, yy, z));
                            if (PortManager.natural(st) || st.canBeReplaced()) level.setBlock(mp, Blocks.WATER.defaultBlockState(), 2);
                        }
                    }
                    case RiverQuay.CRANE_HOOK -> {
                        level.setBlock(mp.set(x, y + 1, z), Blocks.CHAIN.defaultBlockState(), 2);   // up to the arm (2 above)
                        level.setBlock(mp.set(x, y, z), Blocks.BARREL.defaultBlockState(), 2);
                    }
                    default -> { }
                }
            }
        }

        /** Water, plants and natural blocks in the {@code n} blocks above y go (headroom over a deck or a stair). */
        private static void clearAbove(WorldGenLevel level, BlockPos.MutableBlockPos mp, int x, int y, int z, int n) {
            for (int yy = y + 1; yy <= y + n; yy++) {
                BlockState st = level.getBlockState(mp.set(x, yy, z));
                if (!st.isAir() && (st.getFluidState().is(FluidTags.WATER) || PortManager.natural(st) || st.canBeReplaced() || st.is(BlockTags.LEAVES)))
                    level.setBlock(mp, Blocks.AIR.defaultBlockState(), 2);
            }
        }

        /** Stone from y down to the first solid ground (air, water, plants, leaves and loose natural soil are filled). */
        /** What most of the natural ground near this spot is made of at the waterline (sand, gravel, coarse dirt), or grass. */
        private static BlockState shore(WorldGenLevel level, int x, int y, int z) {
            BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
            java.util.Map<BlockState, Integer> seen = new java.util.LinkedHashMap<>();
            int r = QuayFront.SEAT_REACH;
            for (int dx = -r; dx <= r; dx++) for (int dz = -r; dz <= r; dz++) for (int h = 1; h >= 0; h--) {
                BlockState st = level.getBlockState(p.set(x + dx, y + h, z + dz));
                if (st.is(Blocks.SAND) || st.is(Blocks.RED_SAND) || st.is(Blocks.GRAVEL) || st.is(Blocks.COARSE_DIRT) || st.is(Blocks.MUD) || st.is(Blocks.GRASS_BLOCK) || st.is(Blocks.PODZOL)) {
                    if (!level.getFluidState(p.set(x + dx, y + h + 1, z + dz)).isEmpty()) continue;   // the river bed is not the shore
                    seen.merge(st.getBlock().defaultBlockState(), 1, Integer::sum);
                }
            }
            return seen.entrySet().stream().max(java.util.Map.Entry.comparingByValue()).map(java.util.Map.Entry::getKey).orElse(Blocks.GRASS_BLOCK.defaultBlockState());
        }

        private static void fillDown(WorldGenLevel level, BlockPos.MutableBlockPos mp, int x, int y, int z, BlockState stone) {
            for (int yy = y; yy > y - QuayFront.MAX_FILL - 2; yy--) {
                BlockState st = level.getBlockState(mp.set(x, yy, z));
                if (st.isAir() || st.canBeReplaced() || st.getFluidState().is(FluidTags.WATER) || st.is(BlockTags.LEAVES)) level.setBlock(mp, stone, 2);
                else break;
            }
        }

        private void street(WorldGenLevel level, BoundingBox chunk) {
            BlockState path = HarbourKit.role(pal, "path").defaultBlockState();
            BlockState fill = Blocks.DIRT.defaultBlockState();
            BlockState stair = HarbourKit.role(pal, "stone_stairs").defaultBlockState();
            int[][] flights = spine && PortsConfig.HARBOUR_DESIGN_V1.get() && stair.hasProperty(net.minecraft.world.level.block.state.properties.BlockStateProperties.HORIZONTAL_FACING) ? QuayDesign.flightFacing(cells) : null;   // MM-497 grand staircase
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
                int[] up = flights == null ? null : flights[i / 3];
                level.setBlock(mp.set(x, y, z), up == null ? path : stair.setValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.HORIZONTAL_FACING, net.minecraft.core.Direction.fromDelta(up[0], 0, up[1])), 2);
                for (int yy = y - 1; yy > y - 10; yy--) {
                    BlockState st = level.getBlockState(mp.set(x, yy, z));
                    if (st.isAir() || st.canBeReplaced() || st.getFluidState().is(FluidTags.WATER) || st.is(BlockTags.LEAVES)) level.setBlock(mp, fill, 2);
                    else break;
                }
            }
            for (int i = 0; i + 2 < cells.length; i += 3) bankShoulders(level, chunk, cells[i], cells[i + 1], cells[i + 2], mp);
        }

        /** Deepest shallow water beside a street that is banked up (deeper water is a berth, the sea or a river: left alone). */
        static final int BANK_DEPTH = 3;

        /**
         * MM-D604: the columns beside a street cell that are shallow water just under the path are filled up to the path's level - 1 with the bed's own
         * material, so no puddle or shoreline water stands in the town. Ground that comes out 1-3 blocks lower than planned does this next to kept
         * (older-world) water, where new chunks blend down to the old shore (first kept-coast town -715,-680: 7 such columns). Kept columns and the
         * street's own cells are left alone; water deeper than {@link #BANK_DEPTH} under the path is never filled.
         */
        private void bankShoulders(WorldGenLevel level, BoundingBox chunk, int x, int y, int z, BlockPos.MutableBlockPos mp) {
            for (int dx = -1; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++) {
                if (dx == 0 && dz == 0) continue;
                int nx = x + dx, nz = z + dz;
                if (!chunk.isInside(nx, chunk.minY(), nz) || KeepLink.kept(nx, nz) || isCell(nx, nz)) continue;
                int top = y - 1;
                if (!level.getFluidState(mp.set(nx, top, nz)).is(FluidTags.WATER) && !level.getFluidState(mp.set(nx, y, nz)).is(FluidTags.WATER)) continue;
                int bed = top;
                while (bed > top - BANK_DEPTH - 1 && level.getFluidState(mp.set(nx, bed, nz)).is(FluidTags.WATER)) bed--;
                if (top - bed > BANK_DEPTH) continue;   // deep: a berth, the sea or a river channel
                BlockState under = level.getBlockState(mp.set(nx, bed, nz));
                String n = net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(under.getBlock()).getPath();
                BlockState mat = n.contains("sand") ? Blocks.SAND.defaultBlockState() : n.contains("gravel") ? Blocks.GRAVEL.defaultBlockState() : Blocks.DIRT.defaultBlockState();
                for (int yy = bed + 1; yy <= top; yy++) level.setBlock(mp.set(nx, yy, nz), yy == top && mat.is(Blocks.DIRT) ? Blocks.GRASS_BLOCK.defaultBlockState() : mat, 2);
                if (level.getFluidState(mp.set(nx, y, nz)).is(FluidTags.WATER)) level.setBlock(mp, Blocks.AIR.defaultBlockState(), 2);
            }
        }

        private boolean isCell(int x, int z) {
            for (int i = 0; i + 2 < cells.length; i += 3) if (cells[i] == x && cells[i + 2] == z) return true;
            return false;
        }
    }
}
