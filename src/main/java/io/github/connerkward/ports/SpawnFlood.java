package io.github.connerkward.ports;

import com.mojang.logging.LogUtils;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;
import org.slf4j.Logger;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

/**
 * Spawn harbour, last resort: find the second end of the spawn sea route on <b>real</b> water.
 *
 * <p>Every other step pairs villages through {@link WaterSolver}, which predicts water from noise; on seed 7351902468 every
 * such route near spawn was REJECTED on the generated terrain (224 dry blocks on an 840-block line). Here the generated
 * chunks are read directly: starting at the spawn-side port's berth, chunks that hold open water are generated and
 * expanded best-first toward the known waterside villages (landings, placed ports). A target is reached when a flooded
 * cell at least 2 deep lies within {@link #NEAR} of it. The route is then {@link RouteVerifier#bestCorridor} on the same
 * columns, so it passes real-terrain verification by construction. If no village is reached within {@link #MAX_CHUNKS},
 * the farthest flooded shore cell at least {@link #MIN_LEN} from the source becomes a landing without a village.
 */
final class SpawnFlood {
    static final Logger LOG = LogUtils.getLogger();
    static final TicketType<ChunkPos> TICKET = TicketType.create("ports_spawn_flood", Comparator.comparingLong(ChunkPos::toLong));
    static final int MAX_CHUNKS = 1600, IN_FLIGHT = 6, NEAR = 128, MIN_LEN = 256, CHUNK_TIMEOUT = 1200;
    static final String LANDING = "tradewind_harbor_villages:landing";

    /** A place the flood may end at: village centre (or water cell for a bare landing), its graph key and berth hints. */
    record Goal(long key, String structure, BlockPos centre) {}

    /** The found pair: target goal, berth cell on real water, and the corridor polyline from the source berth. */
    record Found(Goal goal, BlockPos berth, List<BlockPos> line, RouteVerifier.Result measure) {}

    final ServerLevel level;
    final long sourceKey;
    final BlockPos source;
    final List<Goal> goals;
    final int sea;
    final Map<Long, byte[]> cols = new HashMap<>();
    final Set<Long> seen = new HashSet<>();
    final PriorityQueue<long[]> frontier = new PriorityQueue<>(Comparator.comparingLong(e -> e[1]));   // {chunk, priority}
    final Map<Long, Integer> inFlight = new HashMap<>();   // chunk -> tick ticketed
    int tick, loaded;
    CompletableFuture<Found> solve;
    boolean finished;
    Found result;

    SpawnFlood(ServerLevel level, long sourceKey, BlockPos source, List<Goal> goals) {
        this.level = level;
        this.sourceKey = sourceKey;
        this.source = source;
        this.goals = goals;
        this.sea = level.getSeaLevel();
        push(new ChunkPos(source).toLong());
        LOG.info("[ports] spawn harbour: flooding real water from {} toward {} waterside village(s) (up to {} chunks)",
                source.toShortString(), goals.size(), MAX_CHUNKS);
    }

    void push(long chunk) {
        if (!seen.add(chunk)) return;
        int cx = ChunkPos.getX(chunk), cz = ChunkPos.getZ(chunk);
        int x = (cx << 4) + 8, z = (cz << 4) + 8;
        long best = Long.MAX_VALUE;
        for (Goal g : goals) best = Math.min(best, (long) Math.hypot(g.centre().getX() - x, g.centre().getZ() - z));
        // best-first toward the nearest goal; with no goal, breadth-first from the source
        if (best == Long.MAX_VALUE) best = (long) Math.hypot(source.getX() - x, source.getZ() - z);
        frontier.add(new long[]{chunk, best});
    }

    /** Server tick. Returns true once finished ({@link #result} may be null). */
    boolean step() {
        if (finished) return true;
        tick++;
        var cs = level.getChunkSource();
        if (solve != null) {
            if (!solve.isDone()) return false;
            try { result = solve.join(); } catch (Throwable t) { LOG.error("[ports] spawn harbour: flood route failed", t); }
            return finish();
        }
        for (var it = inFlight.entrySet().iterator(); it.hasNext(); ) {
            var en = it.next();
            ChunkPos cp = new ChunkPos(en.getKey());
            LevelChunk ch = cs.getChunkNow(cp.x, cp.z);
            boolean late = tick - en.getValue() > CHUNK_TIMEOUT;
            if (ch == null && !late) continue;
            cs.removeRegionTicket(TICKET, cp, 0, cp);
            it.remove();
            if (ch != null) expand(cp, RouteVerifier.columns(level, ch));
        }
        while (inFlight.size() < IN_FLIGHT && !frontier.isEmpty() && loaded < MAX_CHUNKS) {
            long k = frontier.poll()[0];
            ChunkPos cp = new ChunkPos(k);
            loaded++;
            LevelChunk ch = cs.getChunkNow(cp.x, cp.z);
            if (ch != null) { expand(cp, RouteVerifier.columns(level, ch)); continue; }
            cs.addRegionTicket(TICKET, cp, 0, cp);
            inFlight.put(k, tick);
        }
        Goal reached = reachedGoal();
        if (reached != null || (inFlight.isEmpty() && (frontier.isEmpty() || loaded >= MAX_CHUNKS))) {
            Map<Long, byte[]> snap = Map.copyOf(cols);
            List<Goal> order = new ArrayList<>(goals);
            order.sort(Comparator.comparingDouble(g -> Math.hypot(g.centre().getX() - source.getX(), g.centre().getZ() - source.getZ())));
            if (reached != null) { order.remove(reached); order.add(0, reached); }
            LOG.info("[ports] spawn harbour: flood stopped after {} chunks ({} with water){}", loaded, cols.size(),
                    reached != null ? ", reached the village at " + reached.centre().toShortString() : ", no village reached");
            solve = CompletableFuture.supplyAsync(() -> route(snap, order), net.minecraft.Util.backgroundExecutor());
        }
        return false;
    }

    /** Keep a chunk's columns if it holds water; enqueue neighbours across edges that have water at 2+ deep. */
    void expand(ChunkPos cp, byte[] c) {
        boolean any = false;
        boolean n = false, s = false, w = false, e = false;
        for (int i = 0; i < 16; i++) {
            if (c[i] >= 2) n = true;                    // z = 0
            if (c[15 * 16 + i] >= 2) s = true;          // z = 15
            if (c[i * 16] >= 2) w = true;               // x = 0
            if (c[i * 16 + 15] >= 2) e = true;          // x = 15
        }
        for (byte b : c) if (b >= 2) { any = true; break; }
        if (!any) return;
        cols.put(cp.toLong(), c);
        if (n) push(ChunkPos.asLong(cp.x, cp.z - 1));
        if (s) push(ChunkPos.asLong(cp.x, cp.z + 1));
        if (w) push(ChunkPos.asLong(cp.x - 1, cp.z));
        if (e) push(ChunkPos.asLong(cp.x + 1, cp.z));
    }

    Goal reachedGoal() {
        for (Goal g : goals) if (nearestWater(cols, g.centre(), NEAR) != null) return g;
        return null;
    }

    /** The cell at least 2 deep nearest to p within r (chunk granularity search over the flooded columns), or null. */
    static BlockPos nearestWater(Map<Long, byte[]> cols, BlockPos p, int r) {
        BlockPos best = null;
        long bd = Long.MAX_VALUE;
        for (int cx = (p.getX() - r) >> 4; cx <= (p.getX() + r) >> 4; cx++)
            for (int cz = (p.getZ() - r) >> 4; cz <= (p.getZ() + r) >> 4; cz++) {
                byte[] c = cols.get(ChunkPos.asLong(cx, cz));
                if (c == null) continue;
                for (int i = 0; i < 256; i++) {
                    if (c[i] < 2) continue;
                    int x = (cx << 4) + (i & 15), z = (cz << 4) + (i >> 4);
                    long d = (long) (x - p.getX()) * (x - p.getX()) + (long) (z - p.getZ()) * (z - p.getZ());
                    if (d <= (long) r * r && d < bd) { bd = d; best = new BlockPos(x, 0, z); }
                }
            }
        return best;
    }

    /** Worker thread: corridor to the first reachable goal, else to the farthest flooded shore cell as a bare landing. */
    Found route(Map<Long, byte[]> snap, List<Goal> order) {
        for (Goal g : order) {
            BlockPos w = nearestWater(snap, g.centre(), NEAR);
            if (w == null) continue;
            Found f = corridor(snap, g, w.atY(sea - 1));
            if (f != null) return f;
        }
        // bare landing: farthest flooded cell (at least 2 deep, next to land) from the source, tried far to near
        List<BlockPos> shore = new ArrayList<>();
        for (var en : snap.entrySet()) {
            int cx = ChunkPos.getX(en.getKey()), cz = ChunkPos.getZ(en.getKey());
            byte[] c = en.getValue();
            for (int i = 0; i < 256; i += 3) {
                if (c[i] < 2) continue;
                int x = (cx << 4) + (i & 15), z = (cz << 4) + (i >> 4);
                if (Math.hypot(x - source.getX(), z - source.getZ()) < MIN_LEN) continue;
                boolean coast = false;
                for (int[] d : new int[][]{{6, 0}, {-6, 0}, {0, 6}, {0, -6}})
                    if (RouteVerifier.depth(snap, x + d[0], z + d[1]) == 0) { coast = true; break; }
                if (coast) shore.add(new BlockPos(x, sea - 1, z));
            }
        }
        shore.sort(Comparator.comparingDouble(b -> -Math.hypot(b.getX() - source.getX(), b.getZ() - source.getZ())));
        for (int i = 0; i < Math.min(8, shore.size()); i++) {
            BlockPos b = shore.get(i * Math.max(1, shore.size() / 8));
            Found f = corridor(snap, new Goal(new ChunkPos(b).toLong(), LANDING, b), b);
            if (f != null) return f;
        }
        return null;
    }

    Found corridor(Map<Long, byte[]> snap, Goal g, BlockPos berth) {
        List<BlockPos> line = RouteVerifier.bestCorridor(snap, source.atY(sea - 1), berth, sea);
        if (line == null) return null;
        RouteVerifier.Result m = RouteVerifier.measure(line, snap, sea);
        return m.cls() >= 1 ? new Found(g, berth, line, m) : null;
    }

    boolean finish() {
        finished = true;
        release();
        if (result == null) LOG.warn("[ports] spawn harbour: flood found no reachable water target from {}", source.toShortString());
        else LOG.info("[ports] spawn harbour: flood route {} -> {} ({}), class {}, {} blocks, berth {}", sourceKey, result.goal().key(),
                result.goal().structure(), result.measure().cls(), WaterSolver.length(result.line()), result.berth().toShortString());
        return true;
    }

    void release() {
        var cs = level.getChunkSource();
        for (long k : inFlight.keySet()) { ChunkPos cp = new ChunkPos(k); cs.removeRegionTicket(TICKET, cp, 0, cp); }
        inFlight.clear();
    }
}
