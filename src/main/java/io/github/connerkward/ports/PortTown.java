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
        int top(int lx, int lz) {
            BlockPos p = w(lx, lz);
            int k = KeepLink.floorTop(p.getX(), p.getZ());   // kept (older-world) chunk: its real ground (MM-D556 Q273 A)
            if (k != Integer.MIN_VALUE) return k;
            int g = gen.getBaseHeight(p.getX(), p.getZ(), Heightmap.Types.OCEAN_FLOOR_WG, ha, rs) - 1;
            return KeepLink.ground(p.getX(), p.getZ(), g);   // MM-D561: blended toward kept chunks within 7 chunks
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
            List<Integer> usable = new ArrayList<>();
            for (int i = 3; i < q.length; i++) usable.add(Integer.parseInt(q[i]));
            for (int[] p : RiverQuay.berths(Integer.parseInt(q[1]), Integer.parseInt(q[2]), d.shoreZ(), usable)) sb.add(HarbourKit.world(p[0], 0, p[1], dock.at, dock.rot).atY(level.getSeaLevel()));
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
        List<TownPiece> pieces = layout(c, pal, ctx.random(), cand.shelving(), cand.river() && riverStage());
        // The layout also runs inside Country Roads' oracle (its heights are the generator's, TerrainSampler.exact): the oracle must see the
        // streets and the gate (caravan-roads TownRoads) and must not announce a town that real generation drops as not viable.
        // MM-D533 (Q241): a layout that is only the dock (no market square: the land behind the shore is a fjord wall, a cliff or more water) used to be
        // kept, which left a lone wooden platform with no town (gen6: 2248,-269 and 3 more of the 8 harbors). A harbor needs its quay and a town.
        int buildings = countBuildings(pieces);
        if (!viable(buildings, berthOk, deepOk)) {
            if (log) PortManager.LOG.info("[ports] port town start {}: only {} buildings behind the shore (need {}), no harbor here", ctx.chunkPos(), buildings, MIN_BUILDINGS);
            return Optional.empty();
        }
        if (log) {
            BoundingBox all = null;
            for (TownPiece p : pieces) all = all == null ? p.getBoundingBox() : all.encapsulate(p.getBoundingBox());
            PortManager.LOG.info("[ports] port town start {}: town at {} facing {} ({}{}), pieces {}..{}, kept-water rule {}", ctx.chunkPos(), sq, best, cand.river() ? "river" : "sea",
                    cand.shelf() ? ", shelf rules" : "", all == null ? "-" : all.minX() + "," + all.minZ(), all == null ? "-" : all.maxX() + "," + all.maxZ(), KeepLink.on() ? "on" : "off");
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

    /** {@code wide} (portTownSeaShelf, MM-D556 Q272 A): a sea cell is searched over its whole 16-block grid round (cx, cz) with the shelving rules. */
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
            PortTownSite.Cand fine = wide && !coarse.river() ? PortTownSite.wide(h, sea, coarse, cx, cz, radius, maxRange, accept) : PortTownSite.fine(h, sea, coarse, maxRange, accept);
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
    static RiverQuay.Style riverQuayStyle() {
        try { return "timber".equalsIgnoreCase(PortsConfig.RIVER_QUAY_STYLE.get()) ? RiverQuay.Style.TIMBER : RiverQuay.Style.STONE; }
        catch (IllegalStateException e) { return RiverQuay.Style.STONE; }
    }

    /** {@code river}: shelving berth rules (a river, or the sea with portTownSeaShelf); {@code stage}: a river town gets a two-level quay with a lower
     *  berth along its face ({@link RiverQuay}) instead of dock heads jutting into the channel; its upper quay stands a block higher (sea + 1). */
    static List<TownPiece> layout(Ctx c, String pal, RandomSource rnd, boolean river, boolean stage) {
        HarbourKit.Dock dock = HarbourKit.dock(DOCK_TIER);
        int mid = dock.sx() / 2;
        List<TownPiece> out = new ArrayList<>(), streets = new ArrayList<>();
        Occ occ = new Occ();
        // dock head
        if (!stage) out.add(TownPiece.dock(dock, c.w(0, 0).atY(c.sea - 3), c.rot, pal));
        occ.take(-1, -1, dock.sx(), stage ? dock.shoreZ() + RiverQuay.DEPTH : dock.sz());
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
        for (int[] q : quay) occ.cells.add(Occ.key(q[0], q[2]));
        streets.add(TownPiece.street(c, quay, pal));
        java.util.Map<Integer, Integer> quayY = new java.util.HashMap<>();
        for (int[] q : quay) quayY.put(q[0], q[1]);
        // river port fix 2026-12-16: a second pier along the quay when the water there takes one, and a stone quay front under the whole lane
        List<int[]> docks = new ArrayList<>();
        if (!stage) docks.add(new int[]{0, dock.sx() - 1});   // a river stage town has the quay wall right across (the stage stands in front of it)
        Integer pier2 = stage ? null : secondPier(c, dock, quayY, river);
        if (pier2 != null && c.kept(pier2 - 2, -2, pier2 + dock.sx() + 1, dock.sz() + 1)) pier2 = null;
        List<QuayFront.Cell> berthDig = List.of();
        if (pier2 != null) {
            var bb = PortManager.sidecar("port_t" + DOCK_TIER + "_plains").getAsJsonObject("berth");
            berthDig = pierDig(c::top, c.sea, pier2, dock.shoreZ(), dock.pilings(), new int[]{bb.get("x").getAsInt(), bb.get("z").getAsInt(), bb.get("w").getAsInt(), bb.get("d").getAsInt()}, river);
            out.add(TownPiece.dock(dock, c.w(pier2, 0).atY(c.sea - 3), c.rot, pal));
            occ.take(pier2 - 1, -1, pier2 + dock.sx(), dock.sz());
            docks.add(new int[]{pier2, pier2 + dock.sx() - 1});
        }
        java.util.Map<Long, Integer> topMemo = new java.util.HashMap<>();
        java.util.function.IntBinaryOperator top = (x, z) -> topMemo.computeIfAbsent(Occ.key(x, z), k -> c.top(x, z));
        List<QuayFront.Cell> quayFront = new ArrayList<>(QuayFront.plan(quayY, dock.shoreZ(), docks, top, c.sea));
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
        TownPiece riverQuay = null;
        if (stage) {   // the lower berth stands in front of the quay wall, along the straight run that holds the town front
            java.util.Set<Integer> wall = new java.util.TreeSet<>();
            for (QuayFront.Cell q : quayFront) if ((q.kind() == QuayFront.WALL || q.kind() == QuayFront.POST) && q.z() == dock.shoreZ() - 1 && q.y() == qy) wall.add(q.x());
            int x0 = mid, x1 = mid;
            if (wall.contains(mid)) {
                while (wall.contains(x0 - 1)) x0--;
                while (wall.contains(x1 + 1)) x1++;
                x0 += 1; x1 -= 1;   // a column off each end: the rounded quay ends stay as they are
                if (RiverQuay.fits(RiverQuay.channel(top, c.sea, x0, x1, dock.shoreZ()))) {
                    List<Integer> berths = RiverQuay.berthStarts(x0, x1), usable = new ArrayList<>();
                    List<RiverQuay.Cell> rc = new ArrayList<>(RiverQuay.plan(x0, x1, dock.shoreZ(), qy, c.sea, berths, riverQuayStyle()));
                    for (int b : berths) {   // MM-D582: each berth dug to depth where the river there takes it
                        if (!RiverQuay.berthOk(top, c.sea, b, dock.shoreZ()) || c.kept(b - 1, dock.shoreZ(), b + RiverQuay.BERTH_LEN, dock.shoreZ() + RiverQuay.DEPTH + RiverQuay.BERTH_W)) continue;
                        usable.add(b);
                        rc.addAll(RiverQuay.dig(top, c.sea, b, dock.shoreZ()));
                    }
                    rc.removeIf(q -> c.kept(q.x(), q.z()));
                    if (!rc.isEmpty()) riverQuay = TownPiece.riverQuay(c, rc, pal, x0, x1, usable);
                }
            }
        }
        if (!quayFront.isEmpty()) streets.add(0, TownPiece.quay(c, quayFront, pal));
        out.addAll(streets);   // streets last: they are laid over the graded ground
        if (riverQuay != null) out.add(riverQuay);
        return out;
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
            return new TownPiece(DOCK, d.id(), pal, at, rot, new int[0], false, box(d.sx(), d.sy(), d.sz(), at.below(16), rot).encapsulate(HarbourKit.world(d.sx() - 1, d.sy(), d.sz() - 1, at, rot)));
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
            return new TownPiece(STREET, "street", pal, new BlockPos(x0, y0, z0), Rotation.NONE, cells, spine, new BoundingBox(x0, y0 - 4, z0, x1, y1 + 4, z1));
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
            return new TownPiece(QUAY, "quay", pal, new BlockPos(x0, y0, z0), c.rot, cells, false, new BoundingBox(x0, y0 - QuayFront.MAX_FILL - 2, z0, x1, y1 + 3, z1));
        }

        /** The river quay's lower berth ({@link RiverQuay}): cells are world x, y, z, kind, dir quintuples; {@code at} is the dock frame's origin (for
         *  the berths), {@code id} = "rq:x0:x1[:berth start]..." in town-local x (the usable berths). */
        static TownPiece riverQuay(Ctx c, List<RiverQuay.Cell> local, String pal, int x0, int x1, List<Integer> usable) {
            int[] cells = new int[local.size() * 5];
            int bx0 = Integer.MAX_VALUE, bz0 = Integer.MAX_VALUE, bx1 = Integer.MIN_VALUE, bz1 = Integer.MIN_VALUE, by1 = Integer.MIN_VALUE;
            for (int i = 0; i < local.size(); i++) {
                RiverQuay.Cell q = local.get(i);
                BlockPos w = c.w(q.x(), q.z());
                cells[i * 5] = w.getX(); cells[i * 5 + 1] = q.y(); cells[i * 5 + 2] = w.getZ(); cells[i * 5 + 3] = q.kind(); cells[i * 5 + 4] = q.dir();
                bx0 = Math.min(bx0, w.getX()); bx1 = Math.max(bx1, w.getX()); bz0 = Math.min(bz0, w.getZ()); bz1 = Math.max(bz1, w.getZ()); by1 = Math.max(by1, q.y());
            }
            StringBuilder id = new StringBuilder("rq:" + x0 + ":" + x1);
            for (int b : usable) id.append(':').append(b);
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
                if (nat == Integer.MIN_VALUE) continue;
                // river port fix 2026-12-16: shallow water next to a building is reclaimed bank (built up to the waterline at least), not left as a moat
                boolean wet = nat < sea - 1;
                if (wet && nat < sea - 1 - PadBlend.MAX_BUILD) continue;
                int target = PadBlend.target(pad - 1, nat, ring);
                if (wet) target = Math.min(pad - 1, Math.max(target, sea - 1));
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

        private void quay(WorldGenLevel level, BoundingBox chunk) {
            BlockState stone = HarbourKit.role(pal, "stone").defaultBlockState(), aged = HarbourKit.role(pal, "stone_aged").defaultBlockState();
            BlockState post = HarbourKit.role(pal, "wall").defaultBlockState();
            BlockPos l = StructureTemplate.transform(new BlockPos(0, 0, -1), Mirror.NONE, rot, BlockPos.ZERO);
            net.minecraft.core.Direction toLand = net.minecraft.core.Direction.fromDelta(l.getX(), 0, l.getZ());
            BlockPos.MutableBlockPos mp = new BlockPos.MutableBlockPos();
            for (int i = 0; i + 3 < cells.length; i += 4) {
                int x = cells[i], y = cells[i + 1], z = cells[i + 2], kind = cells[i + 3];
                if (!chunk.isInside(x, chunk.minY(), z)) continue;
                if (kind == QuayFront.DIG) {
                    for (int yy = y + 1; yy < level.getSeaLevel() - 1; yy++) {
                        BlockState st = level.getBlockState(mp.set(x, yy, z));
                        if (PortManager.natural(st) || st.canBeReplaced()) level.setBlock(mp, Blocks.WATER.defaultBlockState(), 2);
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
                if (kind == QuayFront.FILL) {
                    if (!level.getFluidState(mp.set(x, y, z)).is(FluidTags.WATER) && !level.getBlockState(mp).isAir()) continue;   // already ground
                    for (int k = 1; k <= 3; k++) {
                        BlockState st = level.getBlockState(mp.set(x, y + k, z));
                        if (st.getFluidState().is(FluidTags.WATER) || (!st.isAir() && st.canBeReplaced())) level.setBlock(mp, Blocks.AIR.defaultBlockState(), 2);
                    }
                    level.setBlock(mp.set(x, y, z), Blocks.GRASS_BLOCK.defaultBlockState(), 2);
                    for (int yy = y - 1; yy > y - QuayFront.MAX_FILL - 2; yy--) {
                        BlockState st = level.getBlockState(mp.set(x, yy, z));
                        if (!(st.isAir() || st.canBeReplaced() || st.getFluidState().is(FluidTags.WATER))) break;
                        level.setBlock(mp, yy >= y - 3 ? Blocks.DIRT.defaultBlockState() : stone, 2);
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
                boolean old = ((x * 31 + z * 17) & 7) == 0;
                level.setBlock(mp.set(x, y, z), old ? aged : stone, 2);
                if (kind == QuayFront.POST) level.setBlock(mp.set(x, y + 1, z), post, 2);
                fillDown(level, mp, x, y - 1, z, stone);
            }
            // no moat: a spit of real shore (later features and the carve shield can leave one the plan could not see) that shuts still water
            // against the wall is cut through to the open water beyond it
            int sea = level.getSeaLevel();
            for (int i = 0; i + 3 < cells.length; i += 4) {
                int kind = cells[i + 3];
                if ((kind != QuayFront.WALL && kind != QuayFront.POST) || !chunk.isInside(cells[i], chunk.minY(), cells[i + 2])) continue;
                int[] col = new int[QuayFront.POCKET_ROWS + 1];   // 0 water, 1 land, 2 other (built / unknown)
                for (int k = 1; k <= QuayFront.POCKET_ROWS; k++) {
                    BlockState st = level.getBlockState(mp.set(cells[i] - toLand.getStepX() * k, sea - 1, cells[i + 2] - toLand.getStepZ() * k));
                    col[k] = st.getFluidState().is(FluidTags.WATER) ? 0 : PortManager.natural(st) && !st.isAir() ? 1 : 2;
                }
                int fill = QuayFront.moatFill(col);
                if (fill > 0) {   // a narrow strip of still water against the shore: the quay runs on into the bank
                    for (int k = 1; k <= fill; k++) {
                        int wx = cells[i] - toLand.getStepX() * k, wz = cells[i + 2] - toLand.getStepZ() * k, wy = cells[i + 1];
                        if (KeepLink.kept(wx, wz)) break;
                        for (int yy = wy + 1; yy <= wy + 3; yy++) {
                            BlockState st = level.getBlockState(mp.set(wx, yy, wz));
                            if (st.getFluidState().is(FluidTags.WATER) || (!st.isAir() && st.canBeReplaced())) level.setBlock(mp, Blocks.AIR.defaultBlockState(), 2);
                        }
                        level.setBlock(mp.set(wx, wy, wz), ((wx * 31 + wz * 17) & 7) == 0 ? aged : stone, 2);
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
                        level.setBlock(mp.set(x, y, z), timber ? plank : (((x * 31 + z * 17) & 7) == 0 ? aged : stone), 2);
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
                    case RiverQuay.BOLLARD -> { clearAbove(level, mp, x, y - 1, z, 3); level.setBlock(mp.set(x, y, z), wallB, 2); }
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
