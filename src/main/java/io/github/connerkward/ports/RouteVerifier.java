package io.github.connerkward.ports;

import com.mojang.logging.LogUtils;
import net.minecraft.Util;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import org.slf4j.Logger;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

/**
 * Real-terrain check of a solved water route, before it may become a WATER edge (GRAPH_CONTRACT.md).
 *
 * <p>The solver rates routes from noise terrain ({@code OCEAN_FLOOR_WG} via {@code getBaseHeight}, no chunk loads), and only
 * at grid cells. That misses what generation adds afterwards (village terrain adaptation that fills a shore, features,
 * structures) and everything between cells: the 2026-12-04 traversal test found the last 4 points of a "class 2" edge on
 * land and a measured minimum depth of 2 (class 2 line) and 1 (class 1 line) where the solver said 4.
 *
 * <p>So once both ends of a route are placed ports, its chunks are generated with our own tickets (a few in flight, never a
 * synchronous load) and every block of the polyline is measured on the FULL chunks:
 * <ul>
 *   <li>depth = open sea-level water: the block at sea-1 holds water and does not block motion (a waterlogged slab or stair
 *       is an obstacle, not water); depth = (sea-1) - top of the chunk's {@code OCEAN_FLOOR} heightmap. On a generated chunk
 *       that heightmap is the final, post-feature floor (kelp and seagrass don't block motion; {@code OCEAN_FLOOR_WG} only
 *       exists during generation and is what the solver approximated).</li>
 *   <li>width at the class's depth bar = the contiguous run of columns at least that deep through the sample, perpendicular
 *       to the polyline segment (same definition as the offline traversal sampler).</li>
 * </ul>
 * The edge class is the lowest per-block class, and the reported bottleneck is the narrowest width at that class's depth
 * bar and the shallowest depth on the line, so every block of a class-N edge meets class N's width AND depth bar.
 *
 * <p>If any block is class 0 (dry, or under 4w x 2d), a block-level A* over the measured chunks looks for a real-water
 * path between the two berths ({@link #corridorPath}); that path is measured the same way. If it fails too, the failing
 * grid cells are blocked and the route is re-solved on noise terrain (new chunks, new corridor). After
 * {@link #MAX_ATTEMPTS} lines, or when the only failures are in the berths' own grid cells, the route is rejected and
 * never published.
 */
final class RouteVerifier {
    static final Logger LOG = LogUtils.getLogger();
    static final TicketType<ChunkPos> TICKET = TicketType.create("ports_verify", Comparator.comparingLong(ChunkPos::toLong));
    static final int IN_FLIGHT = 6;      // chunk tickets in flight (generation runs on the chunk workers)
    static final int REACH = 24;         // per-side perpendicular width walk; widths up to 49 (tier 3 needs 24)
    static final int MAX_ATTEMPTS = 4;   // verify -> re-solve rounds per route

    /** Per-block measurement on real terrain. cls = edge class (0 = unsailable somewhere). */
    record Result(int cls, int width, int depth, int samples, int dry, int fail, List<BlockPos> failing) {}

    private static final class Job {
        final ServerLevel level;
        final PortSavedData.Route route;
        final BlockPos from, to;   // the two placed ports' berth-centre water anchors: the edge's ends
        List<BlockPos> line;
        int attempt = 1;
        final Set<Long> blocked = new HashSet<>();
        final Map<Long, byte[]> cols = new HashMap<>();   // chunk long -> 16x16 open-water depth
        /** Same chunks with ice read as the water it would melt into (only filled when the ice check is on). */
        final Map<Long, byte[]> thawed = new HashMap<>();
        final boolean ice = PortsConfig.ICE_CHECK_ENABLED.get();

        /** The snapshot routes are measured on: thawed with the ice check on (iced routes stay in the graph; IceWatch gates them live). */
        Map<Long, byte[]> sail() { return ice ? thawed : cols; }

        void take(ServerLevel level, LevelChunk ch) {
            cols.put(ch.getPos().toLong(), columns(level, ch));
            if (ice) thawed.put(ch.getPos().toLong(), IceNavigability.thawedColumns(level, ch));
        }
        final ArrayDeque<ChunkPos> todo = new ArrayDeque<>();
        final List<ChunkPos> inFlight = new ArrayList<>();
        CompletableFuture<WaterSolver.Route> resolve;
        CompletableFuture<List<BlockPos>> repair;   // real-terrain corridor A* after a failed measurement
        Result lastFail;
        String lineSource = "solver line";
        final long t0 = System.currentTimeMillis();
        long lastLog = t0;
        int chunks;

        Job(ServerLevel level, PortSavedData.Route route, BlockPos from, BlockPos to) {
            this.level = level;
            this.route = route;
            this.from = from;
            this.to = to;
            plan(route.polyline());
        }

        void plan(List<BlockPos> solved) {
            List<BlockPos> l = new ArrayList<>(solved);
            int y = level.getSeaLevel() - 1;
            l.set(0, new BlockPos(from.getX(), y, from.getZ()));
            l.set(l.size() - 1, new BlockPos(to.getX(), y, to.getZ()));
            line = l;
            Set<ChunkPos> need = new LinkedHashSet<>();
            for (int[] s : dense(l)) {
                for (int cx = (s[0] - REACH - 1) >> 4; cx <= (s[0] + REACH + 1) >> 4; cx++)
                    for (int cz = (s[1] - REACH - 1) >> 4; cz <= (s[1] + REACH + 1) >> 4; cz++) need.add(new ChunkPos(cx, cz));
            }
            for (ChunkPos cp : need) if (!cols.containsKey(cp.toLong())) todo.add(cp);
            chunks = need.size();
        }

        void release() {
            for (ChunkPos cp : inFlight) level.getChunkSource().removeRegionTicket(TICKET, cp, 0, cp);
            inFlight.clear();
        }
    }

    private static Job job;

    static void reset() {
        job = null;   // tickets die with the level; the route stays UNVERIFIED and restarts on the next boot
    }

    static boolean busy() { return job != null; }

    /** Next route whose two ends are placed ports and whose village pair has no verified route yet. */
    private static PortSavedData.Route next(PortSavedData data) {
        Set<Long> placed = new HashSet<>();
        for (PortSavedData.Node n : data.nodes) if (n.placed()) placed.add(n.villageKey());
        Set<String> done = new HashSet<>();
        for (PortSavedData.Route r : data.routes) if (r.verified() == PortSavedData.Route.VERIFIED) done.add(pair(r));
        for (PortSavedData.Route r : data.routes)
            if (r.verified() == PortSavedData.Route.UNVERIFIED && r.fromKey() != r.toKey() && placed.contains(r.fromKey())
                    && placed.contains(r.toKey()) && !done.contains(pair(r))) return r;
        return null;
    }

    static String pair(PortSavedData.Route r) {
        return Math.min(r.fromKey(), r.toKey()) + "|" + Math.max(r.fromKey(), r.toKey());
    }

    static void pump(ServerLevel level, PortSavedData data) {
        Job j = job;
        if (j != null && (j.level != level || !data.routes.contains(j.route))) {
            j.release();
            job = j = null;
        }
        if (j == null) {
            PortSavedData.Route r = next(data);
            if (r == null) return;
            BlockPos from = null, to = null;
            for (PortSavedData.Node n : data.nodes) {
                if (n.villageKey() == r.fromKey()) from = n.waterAnchor();
                if (n.villageKey() == r.toKey()) to = n.waterAnchor();
            }
            job = new Job(level, r, from, to);
            LOG.info("[ports] verifying water route {} -> {} on real terrain ({} points, {} chunks, solver class {} {}w x {}d)",
                    r.fromKey(), r.toKey(), r.polyline().size(), job.chunks, r.maxVesselClass(), r.bottleneckWidth(), r.bottleneckDepth());
            return;
        }
        if (j.resolve != null) {
            if (!j.resolve.isDone()) return;
            WaterSolver.Route nr;
            try {
                nr = j.resolve.join();
            } catch (Throwable t) {
                LOG.error("[ports] re-route of {} -> {} failed", j.route.fromKey(), j.route.toKey(), t);
                nr = null;
            }
            j.resolve = null;
            if (nr == null) {
                finish(data, j, null, "no re-route around " + j.blocked.size() + " unsailable cells");
                return;
            }
            j.plan(nr.line());
            return;
        }
        var cs = level.getChunkSource();
        for (var it = j.inFlight.iterator(); it.hasNext(); ) {
            ChunkPos cp = it.next();
            LevelChunk ch = cs.getChunkNow(cp.x, cp.z);
            if (ch == null) continue;
            j.take(level, ch);
            cs.removeRegionTicket(TICKET, cp, 0, cp);
            it.remove();
        }
        while (j.inFlight.size() < IN_FLIGHT && !j.todo.isEmpty()) {
            ChunkPos cp = j.todo.poll();
            if (j.cols.containsKey(cp.toLong())) continue;
            LevelChunk ch = cs.getChunkNow(cp.x, cp.z);
            if (ch != null) { j.take(level, ch); continue; }
            cs.addRegionTicket(TICKET, cp, 0, cp);   // level 33 = FULL
            j.inFlight.add(cp);
        }
        if (!j.inFlight.isEmpty() || !j.todo.isEmpty()) {
            long now = System.currentTimeMillis();
            if (now - j.lastLog > 30_000) {
                j.lastLog = now;
                LOG.info("[ports] verifying {} -> {}: {} chunks to go ({} s)", j.route.fromKey(), j.route.toKey(),
                        j.todo.size() + j.inFlight.size(), (now - j.t0) / 1000);
            }
            return;
        }
        int sea = level.getSeaLevel();
        if (j.repair != null) {
            if (!j.repair.isDone()) return;
            List<BlockPos> path;
            try {
                path = j.repair.join();
            } catch (Throwable t) {
                LOG.error("[ports] corridor repair of {} -> {} failed", j.route.fromKey(), j.route.toKey(), t);
                path = null;
            }
            j.repair = null;
            if (path != null) {
                Result m2 = measure(path, j.sail(), sea);   // the same strict per-block check as any line
                if (m2.cls() >= 1) {
                    j.line = path;
                    j.lineSource = "real-terrain corridor path (solver line attempt " + j.attempt + " failed " + j.lastFail.fail() + " blocks)";
                    finish(data, j, m2, null);
                    return;
                }
            }
            failed(data, j, j.lastFail);
            return;
        }
        Result m = measure(j.line, j.sail(), sea);
        if (m.cls() >= 1) {
            finish(data, j, m, null);
            return;
        }
        // The solver line misses real water somewhere. First look for a real-water path between the two berths inside the
        // chunks already measured (block-level A*, off-thread); only if that fails re-solve on noise terrain.
        j.lastFail = m;
        Map<Long, byte[]> cols = j.sail();
        BlockPos f = j.from, t = j.to;
        j.repair = CompletableFuture.supplyAsync(() -> bestCorridor(cols, f, t, sea), Util.backgroundExecutor());
    }

    private static void failed(PortSavedData data, Job j, Result m) {
        if (j.attempt >= MAX_ATTEMPTS) {
            finish(data, j, m, "still unsailable after " + j.attempt + " routes");
            return;
        }
        int before = j.blocked.size();
        long startCell = cell(j.from), goalCell = cell(j.to);   // the search never blocks its own endpoints
        for (BlockPos p : m.failing()) {
            long c = cell(p);
            if (c != startCell && c != goalCell) j.blocked.add(c);
        }
        if (j.blocked.size() == before) {
            finish(data, j, m, "unsailable only in the berths' own grid cells (first at " + m.failing().get(0).toShortString()
                    + "), and no real-water corridor joins the berths");
            return;
        }
        LOG.info("[ports] water route {} -> {} attempt {}: {} of {} blocks unsailable on real terrain ({} dry, first at {}); re-solving around {} more cells",
                j.route.fromKey(), j.route.toKey(), j.attempt, m.fail(), m.samples(), m.dry(), m.failing().get(0).toShortString(),
                j.blocked.size() - before);
        j.attempt++;
        Set<Long> blocked = Set.copyOf(j.blocked);
        BlockPos from = j.from, to = j.to;
        int horizon = PortsConfig.HORIZON.get();
        ServerLevel level = j.level;
        j.resolve = CompletableFuture.supplyAsync(() -> new WaterSolver(level, blocked).route(from, to, horizon), Util.backgroundExecutor());
    }

    private static int level(Job j) { return j.level.getSeaLevel(); }

    private static long cell(BlockPos p) {
        return WaterSolver.key(Math.round(p.getX() / (float) WaterSolver.STEP), Math.round(p.getZ() / (float) WaterSolver.STEP));
    }

    // ---- real-terrain corridor path (worker thread; reads only the immutable-by-now column snapshot) ----
    static final int RELAX = 3;          // within this of a berth anchor only the cell itself must be >= 2 deep
    static final int CORRIDOR_CAP = 3_000_000;

    /**
     * Corridor paths with class 3, then 2, then 1 clearance (the class's depth bar over a square as wide as its width bar);
     * the first that measures class >= 1 wins. A wide-clearance path avoids a narrow gap when a wide channel exists, and if
     * it is still limited (e.g. by a small berth) no narrower path can measure higher.
     */
    static List<BlockPos> bestCorridor(Map<Long, byte[]> cols, BlockPos from, BlockPos to, int sea) {
        for (int t = 3; t >= 1; t--) {
            List<BlockPos> p = corridorPath(cols, from, to, sea - 1, WaterSolver.TIER[t][1], WaterSolver.TIER[t][0] / 2);
            if (p != null && measure(p, cols, sea).cls() >= 1) return p;
        }
        return null;
    }

    /**
     * Block-level A* from berth to berth over the measured chunks: cells whose (2*clear+1)^2 square is at least `need`
     * deep (class 1: 2 deep over 5x5, so the perpendicular width is >= 5 > 4), cost favouring deeper water. Returns a line-of-sight-simplified
     * polyline (every segment's blocks are corridor cells), or null if the berths are not joined inside the corridor.
     */
    static List<BlockPos> corridorPath(Map<Long, byte[]> cols, BlockPos from, BlockPos to, int y, int need, int clear) {
        int sx = from.getX(), sz = from.getZ(), tx = to.getX(), tz = to.getZ();
        Map<Long, Boolean> pass = new HashMap<>();
        java.util.function.LongPredicate ok = k -> pass.computeIfAbsent(k, kk -> {
            int x = (int) (kk >> 32), z = (int) (long) kk;
            if (depth(cols, x, z) < 2) return false;
            if (Math.max(Math.abs(x - sx), Math.abs(z - sz)) <= RELAX || Math.max(Math.abs(x - tx), Math.abs(z - tz)) <= RELAX) return true;
            for (int dx = -clear; dx <= clear; dx++)
                for (int dz = -clear; dz <= clear; dz++) if (depth(cols, x + dx, z + dz) < need) return false;
            return true;
        });
        long start = bk(sx, sz), goal = bk(tx, tz);
        if (!ok.test(start) || !ok.test(goal)) return null;
        Map<Long, Float> g = new HashMap<>();
        Map<Long, Long> parent = new HashMap<>();
        java.util.PriorityQueue<double[]> open = new java.util.PriorityQueue<>(Comparator.comparingDouble(e -> e[0]));
        g.put(start, 0f);
        open.add(new double[]{Math.hypot(tx - sx, tz - sz), Double.longBitsToDouble(start)});
        int expanded = 0;
        while (!open.isEmpty() && expanded++ < CORRIDOR_CAP) {
            double[] e = open.poll();
            long cur = Double.doubleToRawLongBits(e[1]);
            if (cur == goal) break;
            int cx = (int) (cur >> 32), cz = (int) cur;
            float gc = g.get(cur);
            if (e[0] - Math.hypot(tx - cx, tz - cz) > gc + 1e-3) continue;   // stale entry
            for (int dx = -1; dx <= 1; dx++)
                for (int dz = -1; dz <= 1; dz++) {
                    if (dx == 0 && dz == 0) continue;
                    int nx = cx + dx, nz = cz + dz;
                    long nk = bk(nx, nz);
                    if (!ok.test(nk)) continue;
                    int d = depth(cols, nx, nz);
                    float step = (dx != 0 && dz != 0 ? 1.4142f : 1f) + (d < 3 ? 1f : d < 5 ? 0.3f : 0f);
                    float ng = gc + step;
                    Float old = g.get(nk);
                    if (old != null && old <= ng) continue;
                    g.put(nk, ng);
                    parent.put(nk, cur);
                    open.add(new double[]{ng + Math.hypot(tx - nx, tz - nz), Double.longBitsToDouble(nk)});
                }
        }
        if (!parent.containsKey(goal)) return null;
        List<long[]> path = new ArrayList<>();
        for (long k = goal; ; k = parent.get(k)) {
            path.add(0, new long[]{(int) (k >> 32), (int) k});
            if (k == start) break;
        }
        // line-of-sight simplification: each kept segment's dense blocks are all corridor cells
        List<BlockPos> out = new ArrayList<>();

        out.add(new BlockPos(sx, y, sz));
        int i = 0, n = path.size() - 1;
        while (i < n) {
            int jx = Math.min(n, i + 48);
            while (jx > i + 1 && !clear(ok, path.get(i), path.get(jx))) jx--;
            out.add(new BlockPos((int) path.get(jx)[0], y, (int) path.get(jx)[1]));
            i = jx;
        }
        return out;
    }

    private static boolean clear(java.util.function.LongPredicate ok, long[] a, long[] b) {
        int ax = (int) a[0], az = (int) a[1], bx = (int) b[0], bz = (int) b[1];
        int n = Math.max(Math.abs(bx - ax), Math.abs(bz - az));
        for (int k = 0; k <= n; k++)
            if (!ok.test(bk(ax + Math.floorDiv((bx - ax) * k, n), az + Math.floorDiv((bz - az) * k, n)))) return false;
        return true;
    }

    private static long bk(int x, int z) { return ((long) x << 32) ^ (z & 0xffffffffL); }

    private static void finish(PortSavedData data, Job j, Result m, String rejectWhy) {
        j.release();
        job = null;
        PortSavedData.Route r = j.route;
        int i = data.routes.indexOf(r);
        if (i < 0) return;
        long ms = System.currentTimeMillis() - j.t0;
        if (rejectWhy == null) {
            data.routes.set(i, new PortSavedData.Route(r.fromKey(), r.toKey(), r.toVillage(), j.from, j.to, m.width(), m.depth(),
                    m.cls(), WaterSolver.length(j.line), List.copyOf(j.line), PortSavedData.Route.VERIFIED));
            LOG.info("[ports] water route {} -> {} VERIFIED on real terrain: class {} ({}w x {}d) [solver said class {} {}w x {}d], {} blocks all open water, {} points from the {}, {} chunks, {} ms",
                    r.fromKey(), r.toKey(), m.cls(), m.width(), m.depth(), r.maxVesselClass(), r.bottleneckWidth(), r.bottleneckDepth(),
                    m.samples(), j.line.size(), j.lineSource, j.cols.size(), ms);
            if (j.ice) {
                IceNavigability.Assessment a = IceNavigability.assess(j.line, j.cols, j.thawed, IceNavigability.ALL, level(j));
                if (a.verdict() != IceNavigability.Verdict.OPEN)
                    LOG.info("[ports/ice] water route {} -> {} verified as thawed water; ice now: {} ({} ice blocks on the line, longest run {}, first blocked at {})",
                            r.fromKey(), r.toKey(), a.verdict(), a.iceSamples(), a.longestIceRun(),
                            a.firstBlocked() == null ? "-" : a.firstBlocked().toShortString());
                IceWatch.seed(j.cols, j.thawed);
            }
        } else {
            data.routes.set(i, new PortSavedData.Route(r.fromKey(), r.toKey(), r.toVillage(), r.from(), r.to(), r.bottleneckWidth(),
                    r.bottleneckDepth(), r.maxVesselClass(), WaterSolver.length(j.line), List.copyOf(j.line), PortSavedData.Route.REJECTED));
            LOG.info("[ports] water route {} -> {} REJECTED on real terrain ({}): {}, attempt {}, {} ms", r.fromKey(), r.toKey(), rejectWhy,
                    m == null ? "-" : m.fail() + " of " + m.samples() + " blocks below class 1 (" + m.dry() + " dry)", j.attempt, ms);
        }
        data.setDirty();
    }

    /** Open sea-level water depth of each column of a FULL chunk (0 = not open water at sea level). Server thread. */
    static byte[] columns(ServerLevel level, LevelChunk ch) {
        int sea = level.getSeaLevel();
        byte[] out = new byte[256];
        BlockPos.MutableBlockPos mp = new BlockPos.MutableBlockPos();
        int bx = ch.getPos().getMinBlockX(), bz = ch.getPos().getMinBlockZ();
        for (int lx = 0; lx < 16; lx++)
            for (int lz = 0; lz < 16; lz++) {
                BlockState s = ch.getBlockState(mp.set(bx + lx, sea - 1, bz + lz));
                if (!s.getFluidState().is(FluidTags.WATER) || s.blocksMotion()) continue;
                int floorTop = ch.getHeight(Heightmap.Types.OCEAN_FLOOR, lx, lz);
                out[lz * 16 + lx] = (byte) Math.max(0, Math.min(127, (sea - 1) - floorTop));
            }
        return out;
    }

    /** Every block along the polyline (integer steps, same walk as the offline sampler), as {x, z, segment}. */
    static List<int[]> dense(List<BlockPos> l) {
        List<int[]> out = new ArrayList<>();
        for (int i = 0; i + 1 < l.size(); i++) {
            BlockPos a = l.get(i), b = l.get(i + 1);
            int n = Math.max(Math.abs(b.getX() - a.getX()), Math.abs(b.getZ() - a.getZ()));
            for (int k = 0; k < n; k++)
                out.add(new int[]{a.getX() + Math.floorDiv((b.getX() - a.getX()) * k, n), a.getZ() + Math.floorDiv((b.getZ() - a.getZ()) * k, n), i});
        }
        BlockPos e = l.get(l.size() - 1);
        out.add(new int[]{e.getX(), e.getZ(), Math.max(0, l.size() - 2)});
        return out;
    }

    static Result measure(List<BlockPos> line, Map<Long, byte[]> cols, int sea) {
        List<int[]> ds = dense(line);
        int n = ds.size();
        int[] depth = new int[n];
        int[][] width = new int[n][4];
        int cls = 3, dry = 0, fail = 0;
        List<BlockPos> failing = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            int x = ds.get(i)[0], z = ds.get(i)[1], seg = ds.get(i)[2];
            BlockPos a = line.get(seg), b = line.get(Math.min(seg + 1, line.size() - 1));
            double dx = b.getX() - a.getX(), dz = b.getZ() - a.getZ(), len = Math.max(1e-9, Math.hypot(dx, dz));
            double ux = -dz / len, uz = dx / len;
            depth[i] = depth(cols, x, z);
            int c = 0;
            for (int t = 1; t <= 3; t++) {
                int need = WaterSolver.TIER[t][1];
                width[i][t] = width(cols, x, z, ux, uz, need);
                if (depth[i] >= need && width[i][t] >= WaterSolver.TIER[t][0]) c = t;
            }
            if (depth[i] == 0) dry++;
            if (c == 0) { fail++; failing.add(new BlockPos(x, sea - 1, z)); }
            cls = Math.min(cls, c);
        }
        int minW = Integer.MAX_VALUE, minD = Integer.MAX_VALUE;
        for (int i = 0; i < n; i++) {
            minD = Math.min(minD, depth[i]);
            if (cls >= 1) minW = Math.min(minW, width[i][cls]);
        }
        return new Result(cls, cls >= 1 ? minW : 0, minD, n, dry, fail, failing);
    }

    static int depth(Map<Long, byte[]> cols, int x, int z) {
        byte[] c = cols.get(ChunkPos.asLong(x >> 4, z >> 4));
        return c == null ? 0 : c[(z & 15) * 16 + (x & 15)];
    }

    /** Contiguous columns >= need deep through (x, z) along the perpendicular (ux, uz); 0 if (x, z) itself is shallower. */
    static int width(Map<Long, byte[]> cols, int x, int z, double ux, double uz, int need) {
        if (depth(cols, x, z) < need) return 0;
        int w = 1;
        for (int s = -1; s <= 1; s += 2)
            for (int k = 1; k <= REACH; k++) {
                if (depth(cols, (int) Math.round(x + s * ux * k), (int) Math.round(z + s * uz * k)) < need) break;
                w++;
            }
        return w;
    }
}
