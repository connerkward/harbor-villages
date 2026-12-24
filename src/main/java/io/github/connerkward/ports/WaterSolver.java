package io.github.connerkward.ports;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BiomeTags;
import net.minecraft.tags.StructureTags;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.ChunkGeneratorStructureState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement;
import net.minecraft.world.level.levelgen.structure.placement.StructurePlacement;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;

/**
 * Water-passability solver. Reads terrain only through ChunkGenerator.getBaseHeight(OCEAN_FLOOR_WG) — no chunk loads —
 * so it is safe to run off-thread. One instance per solve (it owns a floor-height cache).
 */
final class WaterSolver {
    static final int STEP = 16;         // A* grid spacing (blocks)
    static final int NODE_CAP = 6000;   // per search (escalation searches get half)
    static final long BUDGET_MS = 25_000; // total solver time per village
    // tier thresholds: {minWidth, minDepth}
    static final int[][] TIER = {{0, 0}, {4, 2}, {12, 3}, {24, 5}};

    final ServerLevel level;
    final ChunkGenerator gen;
    final RandomState rs;
    final int sea;
    private final Map<Long, Integer> floorCache = new ConcurrentHashMap<>();
    private final long t0 = System.currentTimeMillis();

    private final AtomicInteger floorN = new AtomicInteger(), biomeN = new AtomicInteger();
    int floorSamples() { return floorN.get(); }
    int biomeSamples() { return biomeN.get(); }

    boolean expired() { return System.currentTimeMillis() - t0 > BUDGET_MS; }

    /** Grid cells (key(gx, gz)) that real-terrain verification found unsailable; the search never enters them. */
    final java.util.Set<Long> blocked;

    WaterSolver(ServerLevel level) { this(level, java.util.Set.of()); }

    WaterSolver(ServerLevel level, java.util.Set<Long> blocked) {
        this.level = level;
        this.blocked = blocked;
        this.gen = level.getChunkSource().getGenerator();
        this.rs = level.getChunkSource().randomState();
        this.sea = gen.getSeaLevel();
    }

    record Route(int tier, int width, int depth, int length, List<BlockPos> line) {}

    static int tierOf(int width, int depth) {
        for (int t = 3; t >= 1; t--) if (width >= TIER[t][0] && depth >= TIER[t][1]) return t;
        return 0;
    }

    int depth(int x, int z) {
        long k = ((long) x << 32) ^ (z & 0xffffffffL);
        Integer f = floorCache.get(k);
        if (f == null) {
            f = gen.getBaseHeight(x, z, Heightmap.Types.OCEAN_FLOOR_WG, level, rs);
            floorN.incrementAndGet();
            floorCache.put(k, f);
        }
        return sea - f;
    }

    private static final int[][] AXES = {{1, 0}, {0, 1}, {1, 1}, {1, -1}};
    /** Probe reach per side (blocks). Widths are reported up to 2*12+1 = 25; tier 3 needs 24. */
    static final int PROBE_REACH = 12;

    /**
     * Width, depth and tier of one point, all derived from ONE set of depth samples: the centre depth, plus a contiguous
     * walk of >=2-deep samples every 2 blocks along 4 axes (diagonals scaled). Width = narrowest axis chord. The tier test,
     * the reported bottleneck and the edge class all read this record, so they cannot disagree.
     */
    record Probe(int width, int depth, int tier) {}

    private final Map<Long, Probe> probeCache = new ConcurrentHashMap<>();

    Probe probe(int x, int z) {
        long k = ((long) x << 32) ^ (z & 0xffffffffL);
        Probe p = probeCache.get(k);
        if (p != null) return p;
        int d = depth(x, z);
        int w = 0;
        if (d >= 2) {
            w = Integer.MAX_VALUE;
            for (int[] a : AXES) {
                double len = (a[0] != 0 && a[1] != 0) ? 1.4142 : 1.0;
                int steps = (int) Math.ceil(PROBE_REACH / (2 * len));
                int total = 1;
                for (int s = -1; s <= 1; s += 2) {
                    int j = 0;
                    while (j < steps && depth(x + s * a[0] * (j + 1) * 2, z + s * a[1] * (j + 1) * 2) >= 2) j++;
                    total += (int) Math.round(j * 2 * len);
                }
                w = Math.min(w, total);
            }
        }
        p = new Probe(w, d, tierOf(w, d));
        probeCache.put(k, p);
        return p;
    }

    // ---- cheap water prefilter: noise biome (µs) instead of getBaseHeight (~1 ms: it builds a NoiseChunk per call) ----
    private final Map<Long, Boolean> bioCache = new ConcurrentHashMap<>();

    boolean waterBiome(int x, int z) {
        long k = ((long) (x >> 2) << 32) ^ ((z >> 2) & 0xffffffffL);
        Boolean v = bioCache.get(k);
        if (v == null) {
            Holder<Biome> b = gen.getBiomeSource().getNoiseBiome(QuartPos.fromBlock(x), QuartPos.fromBlock(sea - 8),
                    QuartPos.fromBlock(z), rs.sampler());
            biomeN.incrementAndGet();
            v = b.is(BiomeTags.IS_OCEAN) || b.is(BiomeTags.IS_RIVER) || b.is(BiomeTags.IS_DEEP_OCEAN);
            bioCache.put(k, v);
        }
        return v;
    }

    /** Verified navigability tier (0..3) at a grid cell (cached via {@link #probe}). */
    private int cellTier(int gx, int gz) {
        return probe(gx * STEP, gz * STEP).tier();
    }

    /** The probe of a grid cell if it has been verified, else null (search() must not trigger samples). */
    private Probe probed(int gx, int gz) {
        return probeCache.get(((long) (gx * STEP) << 32) ^ ((gz * STEP) & 0xffffffffL));
    }

    /** Floor samples spent on columns outside ocean/river biomes per solver (a sample is ~1 ms); beyond it only tagged biomes count. */
    static final int LAND_WATER_BUDGET = 1200;
    private final AtomicInteger landSamples = new AtomicInteger();
    /** MM-D507 Q201 E: land-biome water counts. Read once per solver (config is safe to read off-thread). */
    final boolean landWater = PortsConfig.LAND_WATER_ANCHORS.get();

    /**
     * A column that may hold navigable water: an ocean/river biome (a microsecond lookup), or - Q201 E - a column in any biome whose
     * floor is {@link #TIER}[1] deep ({@link PortRules#waterCounts}). The tier width/depth bars still apply afterwards through {@link #probe}.
     */
    boolean navigable(int x, int z) {
        if (waterBiome(x, z)) return true;
        if (!landWater) return false;
        long k = ((long) x << 32) ^ (z & 0xffffffffL);
        if (!floorCache.containsKey(k) && landSamples.incrementAndGet() > LAND_WATER_BUDGET) return false;
        return PortRules.waterCounts(false, depth(x, z), TIER[1][1], true);
    }

    /** Nearest navigable water (>=2 deep, >=4 wide) to a village centre within radius; null = landlocked. */
    BlockPos findAnchor(int cx, int cz, int radius) {
        List<int[]> cells = new ArrayList<>();
        for (int dx = -radius; dx <= radius; dx += 8)
            for (int dz = -radius; dz <= radius; dz += 8)
                if ((long) dx * dx + (long) dz * dz <= (long) radius * radius)
                    cells.add(new int[]{cx + dx, cz + dz});
        cells.sort(Comparator.comparingLong(c -> (long) (c[0] - cx) * (c[0] - cx) + (long) (c[1] - cz) * (c[1] - cz)));
        int tried = 0;
        for (int[] c : cells) {
            if (!navigable(c[0], c[1])) continue;
            if (probe(c[0], c[1]).tier() >= 1) return new BlockPos(c[0], sea - 1, c[1]);
            if (++tried >= 40) break;
        }
        return null;
    }

    private static final class N {
        final int gx, gz;
        float g, f;
        N parent;
        N(int gx, int gz) { this.gx = gx; this.gz = gz; }
    }

    /** A* over water-biome cells; cells already verified below minTier are blocked. Endpoints exempt. */
    private List<int[]> search(BlockPos from, BlockPos to, int minTier, int horizon, int cap) {
        int sgx = Math.round(from.getX() / (float) STEP), sgz = Math.round(from.getZ() / (float) STEP);
        int tgx = Math.round(to.getX() / (float) STEP), tgz = Math.round(to.getZ() / (float) STEP);
        Map<Long, N> seen = new ConcurrentHashMap<>();
        PriorityQueue<N> open = new PriorityQueue<>(Comparator.comparingDouble(n -> n.f));
        N start = new N(sgx, sgz);
        start.f = h(sgx, sgz, tgx, tgz);
        seen.put(key(sgx, sgz), start);
        open.add(start);
        int expanded = 0;
        while (!open.isEmpty() && expanded++ < cap && !expired()) {
            N cur = open.poll();
            if (cur.gx == tgx && cur.gz == tgz) {
                List<int[]> path = new ArrayList<>();
                for (N n = cur; n != null; n = n.parent) path.add(0, new int[]{n.gx, n.gz});
                return path;
            }
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    if (dx == 0 && dz == 0) continue;
                    int nx = cur.gx + dx, nz = cur.gz + dz;
                    boolean goal = nx == tgx && nz == tgz;
                    if (!goal) {
                        if (blocked.contains(key(nx, nz))) continue;
                        if (!navigable(nx * STEP, nz * STEP)) continue;
                        Probe vt = probed(nx, nz);
                        if (vt != null && vt.tier() < minTier) continue;
                    }
                    float g = cur.g + ((dx != 0 && dz != 0) ? STEP * 1.4142f : STEP);
                    if (g > horizon) continue;
                    N old = seen.get(key(nx, nz));
                    if (old != null && old.g <= g) continue;
                    N n = old != null ? old : new N(nx, nz);
                    n.g = g;
                    n.f = g + 1.5f * h(nx, nz, tgx, tgz);
                    n.parent = cur;
                    seen.put(key(nx, nz), n);
                    open.add(n);
                }
            }
        }
        return null;
    }

    private static float h(int gx, int gz, int tgx, int tgz) {
        return (float) Math.hypot(gx - tgx, gz - tgz) * STEP;
    }

    static long key(int gx, int gz) { return ((long) gx << 32) ^ (gz & 0xffffffffL); }

    /**
     * Search → verify with real samples (every 2nd cell ≈ 32 blocks) → on a failing cell, block it and re-search.
     * Returns the verified path or null.
     */
    private List<int[]> verifiedPath(BlockPos from, BlockPos to, int minTier, int horizon, int cap) {
        for (int attempt = 0; attempt < 25 && !expired(); attempt++) {
            List<int[]> p = search(from, to, minTier, horizon, cap);
            if (p == null) return null;
            boolean ok = true;
            for (int i = 1; i < p.size() - 1; i += 2) {
                int[] c = p.get(i);
                if (cellTier(c[0], c[1]) < minTier) { ok = false; break; }
            }
            if (ok) return p;
        }
        return null;
    }

    /** Best-tier verified route between two water anchors within `horizon` blocks of sailing, or null if none passes tier 1. */
    Route route(BlockPos from, BlockPos to, int horizon) {
        Route best = null;
        for (int tier = 1; tier <= 3; tier++) {
            List<int[]> p = verifiedPath(from, to, tier, horizon, tier == 1 ? NODE_CAP : NODE_CAP / 2);
            if (p == null) break;
            Route r = measure(p, from, to);
            if (best == null || r.tier() > best.tier()) best = r;
            if (r.tier() < tier) break;
        }
        return best;
    }

    /**
     * Class, width and depth of a route all come from the same probe: the bottleneck is the verified cell with the lowest
     * tier (ties: narrowest, then shallowest), and the route reports that cell's own width/depth/tier. A path with no
     * verified interior cell (adjacent endpoints) is rated by its endpoints. This is the noise-terrain PREDICTION used for
     * the port's tier; a published edge's class is re-measured on real terrain along this exact line ({@link RouteVerifier}).
     *
     * <p>The line starts and ends at the two water anchors themselves, not at their 16-block grid cells: a snapped end
     * cell can sit on land (the 2026-12-04 traversal test's last 4 points did), and the edge must end at the target's water.
     */
    private Route measure(List<int[]> p, BlockPos from, BlockPos to) {
        Probe worst = null;
        List<BlockPos> line = new ArrayList<>();
        for (int i = 0; i < p.size(); i++) {
            int x = p.get(i)[0] * STEP, z = p.get(i)[1] * STEP;
            Probe pr = i > 0 && i < p.size() - 1 ? probed(p.get(i)[0], p.get(i)[1]) : null;
            if (pr != null && worse(pr, worst)) worst = pr;
            line.add(new BlockPos(x, sea - 1, z));
        }
        line.set(0, new BlockPos(from.getX(), sea - 1, from.getZ()));
        if (line.size() == 1) line.add(new BlockPos(to.getX(), sea - 1, to.getZ()));
        else line.set(line.size() - 1, new BlockPos(to.getX(), sea - 1, to.getZ()));
        if (worst == null) {
            for (BlockPos c : List.of(from, to)) {
                Probe pr = probe(c.getX(), c.getZ());
                if (worse(pr, worst)) worst = pr;
            }
        }
        return new Route(worst.tier(), worst.width(), worst.depth(), length(line), line);
    }

    static int length(List<BlockPos> line) {
        double len = 0;
        for (int i = 1; i < line.size(); i++)
            len += Math.hypot(line.get(i).getX() - line.get(i - 1).getX(), line.get(i).getZ() - line.get(i - 1).getZ());
        return (int) len;
    }

    private static boolean worse(Probe a, Probe b) {
        if (b == null) return true;
        if (a.tier() != b.tier()) return a.tier() < b.tier();
        if (a.width() != b.width()) return a.width() < b.width();
        return a.depth() < b.depth();
    }

    // ---- village candidates (no chunk loads: placement math + noise biome) ----

    /** Graph anchors: everything in #minecraft:village (vanilla + CTOV, which adds #ctov:village to it). */
    static boolean isVillage(Holder<Structure> h) {
        if (h.is(StructureTags.VILLAGE)) return true;
        // "village", "village_*", "village/*" only: a bare startsWith("village") also matched Better Archeology's
        // villager_grave, a lone grave that was treated as a port and road anchor (2026-12-05 structure audit).
        return h.unwrapKey().map(k -> isVillagePath(k.location().getPath())).orElse(false);
    }

    static boolean isVillagePath(String path) {
        return path.equals("village") || path.startsWith("village_") || path.startsWith("village/");
    }

    /** Mining towns (cliff-villages, #minecraft:village since MM-D624): a rugged layout, not a jigsaw one (street boxes, building count, abandoned flag). */
    static final String MINE_TOWN_ID = "tradewind_cliff_villages:rugged_mine";

    static boolean isMineTown(Holder<Structure> h) {
        return h.unwrapKey().map(k -> MINE_TOWN_ID.equals(k.location().toString())).orElse(false);
    }

    /** Every village is a port site candidate (Tidal Towns ocean villages are not in the 1.21.1 build). */
    static boolean isPortSite(Holder<Structure> h) {
        return isVillage(h);
    }

    /** Potential village centres within radius of centre (excluding anything within 64 blocks of centre). */
    Map<Long, BlockPos> candidates(BlockPos center, int radius) {
        Map<Long, BlockPos> out = new LinkedHashMap<>();
        var reg = level.registryAccess().registryOrThrow(Registries.STRUCTURE);
        ChunkGeneratorStructureState st = level.getChunkSource().getGeneratorState();
        for (Holder.Reference<Structure> h : reg.holders().toList()) {
            if (!isVillage(h) || isMineTown(h)) continue;   // a mine set cell is a guess until its start exists (terrain-dependent, one cell per 16 chunks): real starts only
            for (StructurePlacement p : st.getPlacementsForStructure(h)) {
                if (!(p instanceof RandomSpreadStructurePlacement rsp)) continue;
                int sp = rsp.spacing();
                int cr = (radius >> 4) + sp;
                int x0 = Math.floorDiv((center.getX() >> 4) - cr, sp) * sp, x1 = (center.getX() >> 4) + cr;
                int z0 = Math.floorDiv((center.getZ() >> 4) - cr, sp) * sp, z1 = (center.getZ() >> 4) + cr;
                for (int cx = x0; cx <= x1; cx += sp) {
                    for (int cz = z0; cz <= z1; cz += sp) {
                        ChunkPos cp = rsp.getPotentialStructureChunk(st.getLevelSeed(), cx, cz);
                        if (!p.isStructureChunk(st, cp.x, cp.z)) continue;
                        int x = cp.getMiddleBlockX(), z = cp.getMiddleBlockZ();
                        double dist = Math.hypot(x - center.getX(), z - center.getZ());
                        if (dist < 64 || dist > radius) continue;
                        int y = sea;   // surface biomes don't vary with y; a noise-column height lookup per candidate costs ~ms
                        Holder<net.minecraft.world.level.biome.Biome> b = gen.getBiomeSource().getNoiseBiome(
                                QuartPos.fromBlock(x), QuartPos.fromBlock(y), QuartPos.fromBlock(z), rs.sampler());
                        if (!h.value().biomes().contains(b)) continue;
                        out.putIfAbsent(cp.toLong(), new BlockPos(x, y, z));
                    }
                }
            }
        }
        return out;
    }
}
