package io.github.connerkward.ports;

import com.mojang.logging.LogUtils;
import net.minecraft.Util;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;
import org.slf4j.Logger;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

/**
 * {@link PortsApi#adoptPort}: measure a foreign harbour's berths on the generated chunks, write it as a PLACED node, then
 * solve water routes from its anchor to the other placed ports ({@link RouteVerifier} verifies them like any route).
 *
 * <p>Tier = min(caller's size cap, best measured berth). A berth's measured tier uses {@link RouteVerifier}'s own
 * definitions (open sea-level water, depth from the {@code OCEAN_FLOOR} heightmap of the FULL chunk, width = contiguous
 * columns at the tier's depth bar) along 4 axes through the berth; the widest axis counts, because a moored ship can leave
 * along any open side. One job at a time, chunks loaded with our own tickets, server thread never blocks.
 */
final class PortAdopter {
    static final Logger LOG = LogUtils.getLogger();
    static final TicketType<ChunkPos> TICKET = TicketType.create("ports_adopt", Comparator.comparingLong(ChunkPos::toLong));
    static final int REACH = RouteVerifier.REACH;

    record Job(long startChunk, String structure, BlockPos centre, List<BlockPos> berths, int tierCap) {}

    private static final Deque<Job> queue = new ArrayDeque<>();
    private static final Set<Long> queued = new java.util.HashSet<>();
    private static Job active;
    private static final List<ChunkPos> inFlight = new ArrayList<>();
    private static final Deque<ChunkPos> todo = new ArrayDeque<>();
    private static final Map<Long, byte[]> cols = new HashMap<>();
    /** Same chunks with ice read as water (ice check on): a frozen harbour is adopted on its thawed berths, IceWatch gates it live. */
    private static final Map<Long, byte[]> thawed = new HashMap<>();
    private static boolean ice;

    private static void take(ServerLevel level, LevelChunk ch) {
        cols.put(ch.getPos().toLong(), RouteVerifier.columns(level, ch));
        if (ice) thawed.put(ch.getPos().toLong(), IceNavigability.thawedColumns(level, ch));
    }

    private static Map<Long, byte[]> sail() { return ice ? thawed : cols; }
    private static CompletableFuture<List<Solved>> routing;
    private static long routingKey;

    record Solved(PortManager.Target target, WaterSolver.Route route) {}

    private PortAdopter() {}

    static synchronized boolean queue(ServerLevel level, long startChunk, String structure, BlockPos centre, List<BlockPos> berths, int cap) {
        if (PortsApi.adopted(level, startChunk).isPresent() || queued.contains(startChunk)) return true;
        queued.add(startChunk);
        queue.add(new Job(startChunk, structure, centre.immutable(), List.copyOf(berths), cap));
        return true;
    }

    static synchronized boolean busy() { return active != null || !queue.isEmpty() || routing != null; }

    static synchronized void reset() {
        queue.clear();
        queued.clear();
        active = null;
        inFlight.clear();
        todo.clear();
        cols.clear();
        thawed.clear();
        routing = null;
    }

    /** Server tick (from {@link PortManager#tick}). */
    static synchronized void pump(ServerLevel level, PortSavedData data) {
        if (routing != null) {
            if (!routing.isDone()) return;
            List<Solved> solved;
            try {
                solved = routing.join();
            } catch (Throwable t) {
                LOG.error("[ports] adopt: route solve for {} failed", routingKey, t);
                solved = List.of();
            }
            routing = null;
            PortSavedData.Node me = PortsApi.adopted(level, routingKey).orElse(null);
            int added = 0;
            if (me != null) {
                for (Solved s : solved) {
                    if (s.route() == null || s.route().tier() < 1) continue;
                    boolean dup = data.routes.stream().anyMatch(r -> RouteVerifier.pair(r).equals(
                            Math.min(me.villageKey(), s.target().villageKey()) + "|" + Math.max(me.villageKey(), s.target().villageKey())));
                    if (dup) continue;
                    WaterSolver.Route r = s.route();
                    data.routes.add(new PortSavedData.Route(me.villageKey(), s.target().villageKey(), s.target().village(), me.waterAnchor(),
                            s.target().anchor(), r.width(), r.depth(), r.tier(), r.length(), r.line(), PortSavedData.Route.UNVERIFIED));
                    added++;
                }
                data.setDirty();
            }
            LOG.info("[ports] adopt: {} -> {} water route(s) to placed ports solved, {} queued for real-terrain verification",
                    routingKey, solved.size(), added);
            return;
        }
        if (active == null) {
            Job j = queue.poll();
            if (j == null) return;
            queued.remove(j.startChunk());
            if (PortsApi.adopted(level, j.startChunk()).isPresent()) return;
            active = j;
            cols.clear();
            thawed.clear();
            ice = PortsConfig.ICE_CHECK_ENABLED.get();
            Set<ChunkPos> need = new LinkedHashSet<>();
            for (BlockPos b : j.berths())
                for (int cx = (b.getX() - REACH - 1) >> 4; cx <= (b.getX() + REACH + 1) >> 4; cx++)
                    for (int cz = (b.getZ() - REACH - 1) >> 4; cz <= (b.getZ() + REACH + 1) >> 4; cz++) need.add(new ChunkPos(cx, cz));
            todo.addAll(need);
            LOG.info("[ports] adopt: {} {} at {}: measuring {} berth(s) on {} chunks (size cap T{})", j.structure(), j.startChunk(),
                    j.centre().toShortString(), j.berths().size(), need.size(), j.tierCap());
        }
        var cs = level.getChunkSource();
        for (var it = inFlight.iterator(); it.hasNext(); ) {
            ChunkPos cp = it.next();
            LevelChunk ch = cs.getChunkNow(cp.x, cp.z);
            if (ch == null) continue;
            take(level, ch);
            cs.removeRegionTicket(TICKET, cp, 0, cp);
            it.remove();
        }
        while (inFlight.size() < RouteVerifier.IN_FLIGHT && !todo.isEmpty()) {
            ChunkPos cp = todo.poll();
            LevelChunk ch = cs.getChunkNow(cp.x, cp.z);
            if (ch != null) { take(level, ch); continue; }
            cs.addRegionTicket(TICKET, cp, 0, cp);   // level 33 = FULL
            inFlight.add(cp);
        }
        if (!inFlight.isEmpty() || !todo.isEmpty()) return;
        finishMeasure(level, data, active);
        active = null;
    }

    /** Measured tier of one berth: best tier any of 4 axes through it meets (width at that tier's depth bar). */
    static int[] berthTier(Map<Long, byte[]> cols, BlockPos b) {
        int x = b.getX(), z = b.getZ();
        int depth = RouteVerifier.depth(cols, x, z);
        int best = 0, bestW = 0;
        double[][] axes = {{1, 0}, {0, 1}, {0.7071, 0.7071}, {0.7071, -0.7071}};
        for (int t = 1; t <= 3; t++) {
            int need = WaterSolver.TIER[t][1];
            int w = 0;
            for (double[] a : axes) w = Math.max(w, RouteVerifier.width(cols, x, z, a[0], a[1], need));
            if (depth >= need && w >= WaterSolver.TIER[t][0]) { best = t; bestW = w; }
        }
        return new int[]{best, depth, bestW};
    }

    private static void finishMeasure(ServerLevel level, PortSavedData data, Job j) {
        BlockPos anchor = null;
        int tier = 0, depth = 0, width = 0;
        StringBuilder per = new StringBuilder();
        for (BlockPos b : j.berths()) {
            int[] m = berthTier(sail(), b);
            per.append(' ').append(b.toShortString()).append("=T").append(m[0]).append('(').append(m[1]).append("d ").append(m[2]).append("w)");
            if (ice && IceNavigability.berth(cols, thawed, b) == IceNavigability.Verdict.ICE_BLOCKED) per.append("[iced now]");
            boolean better = m[0] > tier || (m[0] == tier && anchor != null && PortsApi.dist2(b, j.centre()) < PortsApi.dist2(anchor, j.centre()));
            if (anchor == null || better) { anchor = b; tier = m[0]; depth = m[1]; width = m[2]; }
        }
        int measured = tier;
        tier = Math.min(tier, j.tierCap());
        if (tier < 1) {
            // a harbour whose berths are not even boat water: keep it out of the maritime graph, roads still reach it
            LOG.info("[ports] adopt: {} {} at {} -> NOT adopted, no berth meets T1 (4w x 2d):{}", j.structure(), j.startChunk(),
                    j.centre().toShortString(), per);
            cols.clear();
            return;
        }
        BlockPos a = new BlockPos(anchor.getX(), level.getSeaLevel() - 1, anchor.getZ());
        data.nodes.add(new PortSavedData.Node(j.startChunk(), j.structure(), j.centre(), a, a, tier, PortsApi.ADOPTED,
                level.getBiome(j.centre()).unwrapKey().map(k -> k.location().toString()).orElse("?"), true));
        data.processed.add(j.startChunk());
        // Q4: a ports port still queued within the radius is dropped; a placed one is kept (no route between the two)
        int r = PortsConfig.ADOPTED_HARBOUR_RADIUS.get();
        long r2 = (long) r * r;
        List<PortSavedData.Node> dropped = new ArrayList<>();
        List<PortSavedData.Node> keptNear = new ArrayList<>();
        for (PortSavedData.Node n : data.nodes) {
            if (n.villageKey() == j.startChunk() || PortsApi.ADOPTED.equals(n.style()) || r <= 0) continue;
            if (PortsApi.dist2(n.village(), j.centre()) > r2) continue;
            if (n.placed()) keptNear.add(n); else dropped.add(n);
        }
        for (PortSavedData.Node n : dropped) {
            data.nodes.remove(n);
            data.pending.removeIf(p -> p.quay().equals(n.quay()));
            data.routes.removeIf(rt -> rt.fromKey() == n.villageKey());
        }
        data.setDirty();
        LOG.info("[ports] adopt: {} {} at {} -> ADOPTED T{} (size cap T{}, measured T{}; anchor berth {} {}d x {}w); berths:{}; "
                        + "queued ports dropped within {}: {}; placed ports kept within {} (no route): {}",
                j.structure(), j.startChunk(), j.centre().toShortString(), tier, j.tierCap(), measured, a.toShortString(), depth, width,
                per, r, dropped.size(), r, keptNear.size());
        cols.clear();

        // routes to every other placed port within the horizon, except the ones inside the radius
        int horizon = PortsConfig.HORIZON.get();
        List<PortManager.Target> targets = new ArrayList<>();
        for (PortSavedData.Node n : data.nodes) {
            if (!n.placed() || n.villageKey() == j.startChunk()) continue;
            if (r > 0 && PortsApi.dist2(n.village(), j.centre()) <= r2) continue;
            if (Math.hypot(n.waterAnchor().getX() - a.getX(), n.waterAnchor().getZ() - a.getZ()) > horizon) continue;
            targets.add(new PortManager.Target(n.waterAnchor(), n.villageKey(), n.village()));
        }
        targets.sort(Comparator.comparingDouble(t -> t.anchor().distSqr(a)));
        int max = PortsConfig.MAX_TARGETS.get();
        List<PortManager.Target> tl = targets.size() > max ? new ArrayList<>(targets.subList(0, max)) : targets;
        routingKey = j.startChunk();
        routing = CompletableFuture.supplyAsync(() -> {
            WaterSolver s = new WaterSolver(level);
            return tl.parallelStream().map(t -> new Solved(t, s.route(a, t.anchor(), horizon))).toList();
        }, Util.backgroundExecutor());
    }
}
