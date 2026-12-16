package io.github.connerkward.ports;

import com.mojang.logging.LogUtils;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayFIFOQueue;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.saveddata.SavedData;
import net.neoforged.neoforge.event.level.ChunkEvent;
import org.slf4j.Logger;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Live "open / iced in" state of every VERIFIED water route, read from the world's real blocks (DECISIONS 2026-12-05 20:11:
 * frozen harbours B + E; a player who melts the ice reopens the route even in winter, a refreeze closes it again).
 *
 * <p><b>How it stays current (chosen over block-change hooks).</b> Vanilla freezing ({@code ServerLevel.tickPrecipitation}),
 * ice melting ({@code IceBlock.melt}) and seasonal mods change ice through {@code setBlockAndUpdate}, which fires no NeoForge
 * event; catching it would need a Mixin on the chunk's hottest write path. Instead each route has a <i>band</i>: the chunks
 * the verifier's per-block rule reads (every line block plus {@link RouteVerifier#REACH} across). Ice can only change in a
 * loaded chunk, so:
 * <ul>
 *   <li>a band chunk is re-scanned when it loads (seasonal mods catch up on load) and every {@link #SWEEP_TICKS} while
 *       loaded;</li>
 *   <li>a re-scan reads the chunk's sea-1 layer twice (as is / thawed, {@link IceNavigability}); if neither changed, done;</li>
 *   <li>if it changed, the line blocks within two chunks of it are re-judged with the verifier's own rule;</li>
 *   <li>unloaded chunks keep their last snapshot (their ice cannot change), and the per-route result is persisted, so a
 *       reboot starts from the last known state.</li>
 * </ul>
 * All of it runs on the server thread inside a per-tick time budget ({@link #BUDGET_NS}); cost is reported by
 * {@code /ports ice}.
 */
final class IceWatch {
    static final Logger LOG = LogUtils.getLogger();
    static final int SWEEP_TICKS = 200;          // re-scan loaded band chunks every 10 s
    static final long BUDGET_NS = 1_000_000L;    // 1 ms of server-thread time per tick at most (a tick is 50 ms)
    static final int HARBOUR_REACH = 64;         // ice this close to a route end is reported as that harbour being iced in

    /** One tracked route. Samples = every line block (verifier walk); byChunk = sample chunk -> sample indices. */
    static final class Tracked {
        final String pair;
        final long fromKey, toKey;
        final BlockPos from, to;
        final IceNavigability.Sample[] samples;
        final Long2ObjectOpenHashMap<IntArrayList> byChunk = new Long2ObjectOpenHashMap<>();
        final LongOpenHashSet band = new LongOpenHashSet();

        Tracked(PortSavedData.Route r) {
            pair = RouteVerifier.pair(r);
            fromKey = r.fromKey();
            toKey = r.toKey();
            from = r.polyline().get(0);
            to = r.polyline().get(r.polyline().size() - 1);
            samples = IceNavigability.samples(r.polyline());
            int reach = RouteVerifier.REACH + 1;
            for (int i = 0; i < samples.length; i++) {
                int x = samples[i].x(), z = samples[i].z();
                byChunk.computeIfAbsent(ChunkPos.asLong(x >> 4, z >> 4), k -> new IntArrayList()).add(i);
                for (int cx = (x - reach) >> 4; cx <= (x + reach) >> 4; cx++)
                    for (int cz = (z - reach) >> 4; cz <= (z + reach) >> 4; cz++) band.add(ChunkPos.asLong(cx, cz));
            }
        }
    }

    record Eval(Tracked t, long chunk) {}

    // ---- in-memory state (server thread only) ----
    private static final Map<String, Tracked> tracked = new HashMap<>();
    private static final Long2ObjectOpenHashMap<List<Tracked>> byBand = new Long2ObjectOpenHashMap<>();
    private static int signature = Integer.MIN_VALUE;
    /** Column snapshots, both in verifier units. Kept for unloaded chunks (their ice cannot change). */
    static final Long2ObjectOpenHashMap<byte[]> now = new Long2ObjectOpenHashMap<>(), thawed = new Long2ObjectOpenHashMap<>();
    private static final LongArrayFIFOQueue scanQueue = new LongArrayFIFOQueue();
    private static final LongOpenHashSet queued = new LongOpenHashSet();
    private static final ArrayDeque<Eval> evalQueue = new ArrayDeque<>();
    private static int ticks;

    // cost stats
    static long tickCount, totalNs, maxNs, overBudget, scanned, changed, transitions;

    private IceWatch() {}

    static void reset() {
        tracked.clear();
        byBand.clear();
        signature = Integer.MIN_VALUE;
        now.clear();
        thawed.clear();
        scanQueue.clear();
        queued.clear();
        evalQueue.clear();
        pendingLog.clear();
        ticks = 0;
        tickCount = totalNs = maxNs = overBudget = scanned = changed = transitions = 0;
    }

    // ---- entry points ----

    /** Server tick (from {@link PortManager#tick}); no-op when the flag is off. */
    static void tick(ServerLevel level, PortSavedData data) {
        if (!PortsConfig.ICE_CHECK_ENABLED.get()) return;
        long t0 = System.nanoTime();
        if (ticks++ % SWEEP_TICKS == 0) {
            rebuild(data);
            var cs = level.getChunkSource();
            for (long c : byBand.keySet()) if (cs.getChunkNow(ChunkPos.getX(c), ChunkPos.getZ(c)) != null) enqueue(c);
        }
        IceSavedData state = IceSavedData.get(level);
        long deadline = t0 + BUDGET_NS;
        while (System.nanoTime() < deadline) {
            Eval e = evalQueue.poll();
            if (e != null) { evaluate(level, state, e.t(), e.chunk()); continue; }
            if (scanQueue.isEmpty()) break;
            long c = scanQueue.dequeueLong();
            queued.remove(c);
            scan(level, c);
        }
        if (evalQueue.isEmpty() && !pendingLog.isEmpty()) flushLog(level, state);
        long ns = System.nanoTime() - t0;
        tickCount++;
        totalNs += ns;
        if (ns > maxNs) maxNs = ns;
        if (ns > BUDGET_NS) overBudget++;   // the budget is checked between work items, so one item can overrun it
    }

    /** A band chunk loaded: re-scan it (seasonal mods may have changed its ice while it was unloaded). */
    static void onChunkLoad(ChunkEvent.Load e) {
        if (!(e.getLevel() instanceof ServerLevel level) || level.dimension() != Level.OVERWORLD) return;
        if (!PortsConfig.ICE_CHECK_ENABLED.get()) return;
        long c = e.getChunk().getPos().toLong();
        if (byBand.containsKey(c)) enqueue(c);
    }

    /** Snapshots taken by the verifier (all of one route's band): cache them so the new route is judged at once. */
    static void seed(Map<Long, byte[]> nowCols, Map<Long, byte[]> thawedCols) {
        for (var en : nowCols.entrySet()) {
            byte[] th = thawedCols.get(en.getKey());
            if (th == null) continue;
            now.put((long) en.getKey(), en.getValue());
            thawed.put((long) en.getKey(), th);
        }
        signature = Integer.MIN_VALUE;   // force a rebuild: the new route is tracked and judged from these snapshots
        ticks = 0;
    }

    /** Queue every loaded band chunk for a re-scan now (op command). */
    static int scanAll(ServerLevel level) {
        var cs = level.getChunkSource();
        int n = 0;
        for (long c : byBand.keySet())
            if (cs.getChunkNow(ChunkPos.getX(c), ChunkPos.getZ(c)) != null) { enqueue(c); n++; }
        return n;
    }

    // ---- internals ----

    private static void enqueue(long c) {
        if (queued.add(c)) scanQueue.enqueue(c);
    }

    /** Track exactly the VERIFIED routes; a new route's sample chunks are judged from whatever snapshots exist. */
    private static void rebuild(PortSavedData data) {
        int sig = 1;
        for (PortSavedData.Route r : data.routes)
            if (r.verified() == PortSavedData.Route.VERIFIED && r.polyline().size() >= 2) sig = 31 * sig + RouteVerifier.pair(r).hashCode();
        if (sig == signature) return;
        signature = sig;
        Map<String, Tracked> old = new HashMap<>(tracked);
        tracked.clear();
        byBand.clear();
        for (PortSavedData.Route r : data.routes) {
            if (r.verified() != PortSavedData.Route.VERIFIED || r.polyline().size() < 2) continue;
            String p = RouteVerifier.pair(r);
            if (tracked.containsKey(p)) continue;
            Tracked t = old.containsKey(p) ? old.get(p) : new Tracked(r);
            tracked.put(p, t);
            for (long c : t.band) byBand.computeIfAbsent(c, k -> new ArrayList<>()).add(t);
            if (!old.containsKey(p)) for (long c : t.byChunk.keySet()) evalQueue.add(new Eval(t, c));
        }
        LOG.info("[ports/ice] tracking {} verified water route(s), {} band chunks", tracked.size(), byBand.size());
    }

    private static void scan(ServerLevel level, long c) {
        LevelChunk ch = level.getChunkSource().getChunkNow(ChunkPos.getX(c), ChunkPos.getZ(c));
        if (ch == null) return;
        scanned++;
        byte[] n = RouteVerifier.columns(level, ch), th = IceNavigability.thawedColumns(level, ch);
        byte[] on = now.get(c), ot = thawed.get(c);
        if (on != null && ot != null && Arrays.equals(on, n) && Arrays.equals(ot, th)) return;
        changed++;
        now.put(c, n);
        thawed.put(c, th);
        List<Tracked> ts = byBand.get(c);
        if (ts == null) return;
        int cx = ChunkPos.getX(c), cz = ChunkPos.getZ(c);
        for (Tracked t : ts)
            for (int dx = -2; dx <= 2; dx++)
                for (int dz = -2; dz <= 2; dz++) {
                    long s = ChunkPos.asLong(cx + dx, cz + dz);
                    if (t.byChunk.containsKey(s)) evalQueue.add(new Eval(t, s));
                }
    }

    /** Re-judge the samples of one route in one chunk; skipped (state kept) while any of their neighbourhood is unknown. */
    private static void evaluate(ServerLevel level, IceSavedData state, Tracked t, long chunk) {
        IntArrayList idx = t.byChunk.get(chunk);
        if (idx == null) return;
        IceNavigability.Known known = IceNavigability.knownIn(now);
        int count = 0, firstIdx = -1;
        for (int k = 0; k < idx.size(); k++) {
            IceNavigability.Sample s = t.samples[idx.getInt(k)];
            if (!known.test(s.x(), s.z())) return;
            if (IceNavigability.iceBlocked(now, thawed, s)) {
                count++;
                if (firstIdx < 0 || idx.getInt(k) < firstIdx) firstIdx = idx.getInt(k);
            }
        }
        boolean wasIced = state.iced(t.pair);
        if (count > 0) {
            IceNavigability.Sample s = t.samples[firstIdx];
            state.put(t.pair, chunk, firstIdx, new BlockPos(s.x(), level.getSeaLevel() - 1, s.z()).asLong(), count);
        } else state.remove(t.pair, chunk);
        // logged once the queued re-judgements have drained, so the reason and count describe the whole line
        if (wasIced != state.iced(t.pair)) pendingLog.putIfAbsent(t.pair, wasIced);
    }

    /** Route pair -> its iced state before the current batch of changes. */
    private static final Map<String, Boolean> pendingLog = new HashMap<>();

    private static void flushLog(ServerLevel level, IceSavedData state) {
        for (var en : pendingLog.entrySet()) {
            Tracked t = tracked.get(en.getKey());
            boolean isIced = state.iced(en.getKey());
            if (t == null || isIced == en.getValue()) continue;
            transitions++;
            PortsApi.RouteIce ri = view(t, state);
            LOG.info("[ports/ice] water route {} -> {} {} at game time {}: {}", t.fromKey, t.toKey, isIced ? "ICED IN" : "OPEN again",
                    level.getGameTime(), isIced ? ri.reason() : "no ice blocks the line any more");
        }
        pendingLog.clear();
    }

    /** The state of one tracked route as the public record. */
    static PortsApi.RouteIce view(Tracked t, IceSavedData state) {
        long[] first = state.first(t.pair);
        if (first == null) return new PortsApi.RouteIce(false, 0, null, "open water");
        BlockPos p = BlockPos.of(first[1]);
        int n = (int) first[2];
        String where;
        if (Math.hypot(p.getX() - t.from.getX(), p.getZ() - t.from.getZ()) <= HARBOUR_REACH) where = "harbour iced in at " + p.getX() + ", " + p.getZ();
        else if (Math.hypot(p.getX() - t.to.getX(), p.getZ() - t.to.getZ()) <= HARBOUR_REACH) where = "destination harbour iced in at " + p.getX() + ", " + p.getZ();
        else where = "ice across the channel at " + p.getX() + ", " + p.getZ();
        return new PortsApi.RouteIce(true, n, p, where + " (" + n + " block" + (n == 1 ? "" : "s") + " of the route frozen)");
    }

    /** State of the route between two villages (either direction); empty when not tracked or the flag is off. */
    static Optional<PortsApi.RouteIce> route(ServerLevel level, long a, long b) {
        if (!PortsConfig.ICE_CHECK_ENABLED.get()) return Optional.empty();
        Tracked t = tracked.get(Math.min(a, b) + "|" + Math.max(a, b));
        if (t == null) return Optional.empty();
        return Optional.of(view(t, IceSavedData.get(level)));
    }

    static List<String> report(ServerLevel level) {
        List<String> out = new ArrayList<>();
        IceSavedData st = IceSavedData.get(level);
        int iced = 0;
        for (Tracked t : tracked.values()) if (st.iced(t.pair)) iced++;
        out.add("ports ice: " + (PortsConfig.ICE_CHECK_ENABLED.get() ? "on" : "OFF") + ", " + tracked.size() + " routes tracked, " + iced
                + " iced in; " + byBand.size() + " band chunks, " + now.size() + " cached, queue " + scanQueue.size() + "/" + evalQueue.size()
                + "; cost avg " + String.format("%.3f", tickCount == 0 ? 0 : totalNs / 1e6 / tickCount) + " ms/tick, max "
                + String.format("%.3f", maxNs / 1e6) + " ms over " + tickCount + " ticks (" + overBudget + " over the 1 ms budget); " + scanned + " chunk scans, " + changed
                + " changed, " + transitions + " transitions");
        for (Tracked t : tracked.values()) {
            PortsApi.RouteIce ri = view(t, st);
            out.add(" " + t.fromKey + " -> " + t.toKey + ": " + (ri.icedIn() ? "ICED IN, " + ri.reason() : "open"));
        }
        return out;
    }

    // ---- persisted per-route result: route pair -> (sample chunk -> {first blocked sample index, its pos, blocked count}) ----

    static final class IceSavedData extends SavedData {
        static final String NAME = "tradewind_harbors_ice";
        static final SavedData.Factory<IceSavedData> FACTORY = new SavedData.Factory<>(IceSavedData::new, IceSavedData::load, null);
        final Map<String, Long2ObjectOpenHashMap<long[]>> routes = new HashMap<>();

        static IceSavedData get(ServerLevel level) {
            return PortsMod.savedData(level, FACTORY, NAME, "ports_ice");
        }

        boolean iced(String pair) {
            var m = routes.get(pair);
            return m != null && !m.isEmpty();
        }

        void put(String pair, long chunk, int idx, long pos, int count) {
            long[] v = {idx, pos, count};
            long[] old = routes.computeIfAbsent(pair, k -> new Long2ObjectOpenHashMap<>()).put(chunk, v);
            if (old == null || !Arrays.equals(old, v)) setDirty();
        }

        void remove(String pair, long chunk) {
            var m = routes.get(pair);
            if (m != null && m.remove(chunk) != null) setDirty();
        }

        /** {first sample index, its pos, total blocked samples} over the route, or null when open. */
        long[] first(String pair) {
            var m = routes.get(pair);
            if (m == null || m.isEmpty()) return null;
            long[] best = null;
            long total = 0;
            for (long[] v : m.values()) {
                total += v[2];
                if (best == null || v[0] < best[0]) best = v;
            }
            return new long[]{best[0], best[1], total};
        }

        static IceSavedData load(CompoundTag tag, HolderLookup.Provider reg) {
            IceSavedData d = new IceSavedData();
            for (Tag t : tag.getList("routes", Tag.TAG_COMPOUND)) {
                CompoundTag c = (CompoundTag) t;
                var m = new Long2ObjectOpenHashMap<long[]>();
                long[] ch = c.getLongArray("chunks"), idx = c.getLongArray("idx"), pos = c.getLongArray("pos"), n = c.getLongArray("n");
                for (int i = 0; i < ch.length && i < idx.length && i < pos.length && i < n.length; i++) m.put(ch[i], new long[]{idx[i], pos[i], n[i]});
                if (!m.isEmpty()) d.routes.put(c.getString("pair"), m);
            }
            return d;
        }

        @Override
        public CompoundTag save(CompoundTag tag, HolderLookup.Provider reg) {
            ListTag list = new ListTag();
            for (var en : routes.entrySet()) {
                if (en.getValue().isEmpty()) continue;
                int n = en.getValue().size(), i = 0;
                long[] ch = new long[n], idx = new long[n], pos = new long[n], cnt = new long[n];
                for (var e : en.getValue().long2ObjectEntrySet()) {
                    ch[i] = e.getLongKey();
                    idx[i] = e.getValue()[0];
                    pos[i] = e.getValue()[1];
                    cnt[i] = e.getValue()[2];
                    i++;
                }
                CompoundTag c = new CompoundTag();
                c.putString("pair", en.getKey());
                c.putLongArray("chunks", ch);
                c.putLongArray("idx", idx);
                c.putLongArray("pos", pos);
                c.putLongArray("n", cnt);
                list.add(c);
            }
            tag.put("routes", list);
            return tag;
        }
    }
}
