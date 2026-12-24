package io.github.connerkward.ports;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.Util;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import net.minecraft.core.registries.BuiltInRegistries;
import net.neoforged.neoforge.event.level.ChunkEvent;
import org.slf4j.Logger;
import com.mojang.logging.LogUtils;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;

import java.io.InputStreamReader;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;

/** Chunk-load → water gate/solve (async) → placement queue (server thread). Overworld only. */
public final class PortManager {
    static final Logger LOG = LogUtils.getLogger();

    /** {@code dockEnds}: ends of the village's own dock/boardwalk pieces at sea level (Q195 A berth candidates), read from its StructureStart at chunk load. */
    record Job(long startChunk, BlockPos center, String style, String structure, int buildings, List<BlockPos> dockEnds) {
        Job(long startChunk, BlockPos center, String style, String structure, int buildings) { this(startChunk, center, style, structure, buildings, List.of()); }
        Job(long startChunk, BlockPos center, String style, String structure) { this(startChunk, center, style, structure, Integer.MAX_VALUE); }
    }
    /** A route target: its water anchor plus the target village's start-chunk key and position (GRAPH_CONTRACT.md). */
    record Target(BlockPos anchor, long villageKey, BlockPos village) {}
    /** Where/how a port goes: structure id, world origin, rotation (already berth-checked). */
    record Plan(String id, BlockPos origin, Rotation rot, String why, double score) {
        Plan(String id, BlockPos origin, Rotation rot) { this(id, origin, rot, "", -1); }
    }
    /** {@code onWater}: the village's centre is on open water (Q195 A): adopted as a harbour, no dock built beside it. */
    record Decision(Job job, int tier, BlockPos anchor, BlockPos shore, List<WaterSolver.Route> routes,
                    List<Target> targets, long ms, Plan plan, String timing, boolean onWater) {
        Decision(Job job, int tier, BlockPos anchor, BlockPos shore, List<WaterSolver.Route> routes,
                 List<Target> targets, long ms, Plan plan, String timing) { this(job, tier, anchor, shore, routes, targets, ms, plan, timing, false); }
        Decision(Job job, int tier, BlockPos anchor, BlockPos shore, List<WaterSolver.Route> routes,
                 List<Target> targets, long ms) { this(job, tier, anchor, shore, routes, targets, ms, null, "", false); }
    }

    private static final Deque<Job> jobs = new ArrayDeque<>();
    private static final Set<Long> inFlight = new HashSet<>();
    private static final ConcurrentLinkedQueue<Decision> done = new ConcurrentLinkedQueue<>();
    private static CompletableFuture<?> running;
    private static JsonObject sidecar;

    static int jobsPending() { return jobs.size() + (running != null && !running.isDone() ? 1 : 0) + done.size(); }

    // ---- 1. village detection ----
    public static void onChunkLoad(ChunkEvent.Load e) {
        if (!(e.getLevel() instanceof ServerLevel level) || level.dimension() != Level.OVERWORLD) return;
        ChunkAccess chunk = e.getChunk();
        if (chunk.getAllStarts().isEmpty()) return;
        var reg = level.registryAccess().registryOrThrow(Registries.STRUCTURE);
        PortSavedData data = PortSavedData.get(level);
        for (Map.Entry<Structure, StructureStart> en : chunk.getAllStarts().entrySet()) {
            StructureStart ss = en.getValue();
            if (!ss.isValid() || !ss.getChunkPos().equals(chunk.getPos())) continue;
            Holder<Structure> h = reg.getResourceKey(en.getKey()).flatMap(reg::getHolder).orElse(null);
            if (h == null || !WaterSolver.isPortSite(h)) continue;
            long key = chunk.getPos().toLong();
            if (data.processed.contains(key) || !inFlight.add(key)) continue;
            BoundingBox bb = ss.getBoundingBox();
            BlockPos c = bb.getCenter();
            String sid = reg.getKey(en.getKey()) == null ? "?" : reg.getKey(en.getKey()).toString();
            String style = styleOf(level, sid, ss, c) + (isRuined(ss) ? "_ruined" : "");
            if (PortTown.ID.equals(sid)) { PortTown.adopt(level, key, c, ss); data.processed.add(key); data.setDirty(); inFlight.remove(key); continue; }
            jobs.add(new Job(key, c, style, sid, WaterSolver.isMineTown(h) ? PortStyle.MINE_TOWN_BUILDINGS : PortStyle.buildings(ss), dockEnds(ss, level.getSeaLevel())));
        }
    }

    /** Q195 A: sea-level ends of the village's own dock / boardwalk / pier pieces: berth candidates (the adopter measures which reach tier-depth water). */
    static List<BlockPos> dockEnds(StructureStart ss, int sea) {
        List<BlockPos> out = new ArrayList<>();
        for (StructurePiece pc : ss.getPieces()) {
            if (!(pc instanceof PoolElementStructurePiece pe)) continue;
            if (!PortRules.WATER_WALK.matcher(pe.getElement().toString()).find()) continue;
            BoundingBox b = pc.getBoundingBox();
            for (int[] e : PortRules.boxEnds(b.minX(), b.minZ(), b.maxX(), b.maxZ())) out.add(new BlockPos(e[0], sea, e[1]));
            if (out.size() >= 24) break;
        }
        return out;
    }

    /**
     * Abandoned / ruined villages (vanilla zombie villages, Towns & Towers forest_ruins, CTOV abandoned, ...) get the
     * weathered `_ruined` port. Decided from the jigsaw pool names of the village's own pieces: >=25% must match.
     */
    static boolean isRuined(StructureStart ss) {
        if (RazedLink.razed(ss) || MineStreets.abandoned(ss)) return true;   // razed by Tradewind Lib (MM-D538) and the harbor flag is on: weathered docks
        int pool = 0, ruin = 0;
        for (StructurePiece pc : ss.getPieces()) {
            if (!(pc instanceof PoolElementStructurePiece pe)) continue;
            pool++;
            String el = pe.getElement().toString();
            if (el.contains("ruin") || el.contains("abandon") || el.contains("zombie")) ruin++;
        }
        return pool > 0 && ruin * 4 >= pool;
    }

    /** The village's shared style id ({@link Palettes}): its structure id and jigsaw pool names first, the biome at {@code at} second. */
    static String styleOf(ServerLevel level, String structureId, StructureStart ss, BlockPos at) {
        return Palettes.styleId(structureId, poolNames(ss), level.getBiome(at).unwrapKey().map(k -> k.location().toString()).orElse(null), Palettes.loadedMods());
    }

    static List<String> poolNames(StructureStart ss) {
        List<String> out = new ArrayList<>();
        for (StructurePiece pc : ss.getPieces()) if (pc instanceof PoolElementStructurePiece pe) out.add(pe.getElement().toString());
        return out;
    }

    /** The plains base template id (the only geometry shipped) behind any {@code port_t<n>_<style>[_ruined]} id; {@link PaletteSwapProcessor} restyles it at placement. */
    static String baseId(String id) {
        return id.substring(0, 8) + "plains" + (id.endsWith("_ruined") ? "_ruined" : "");
    }

    /** The style part of a port id, shared-table style id (old saved ids like swamp map through {@link Palettes#known}). */
    static String paletteOf(String id) {
        String st = id.substring(8);
        return Palettes.known(st.endsWith("_ruined") ? st.substring(0, st.length() - 7) : st);
    }

    static synchronized JsonObject sidecar(String id) {
        return sidecar().getAsJsonObject(baseId(id));
    }

    // ---- 2. per-tick pump (server thread) ----
    public static void tick(ServerLevel level) {
        PortSavedData data = PortSavedData.get(level);
        if ((running == null || running.isDone()) && !jobs.isEmpty()) {
            Job j = jobs.poll();
            List<Target> known = new ArrayList<>();
            for (PortSavedData.Node n : data.nodes) known.add(new Target(n.waterAnchor(), n.villageKey(), n.village()));
            running = CompletableFuture.runAsync(() -> {
                try {
                    done.add(evaluate(level, j, known));
                } catch (Throwable t) {
                    LOG.error("[ports] evaluation failed for village at {}", j.center(), t);
                    done.add(new Decision(j, 0, null, null, List.of(), List.of(), 0));
                }
            }, Util.backgroundExecutor());
        }
        Decision d = done.poll();
        if (d != null) apply(level, data, d);
        pumpSite(level, data);
        PortAdopter.pump(level, data);
        AdoptedDocks.pump(level, data);
        WaterVillageDressing.pump(level, data);
        RouteVerifier.pump(level, data);
        IceWatch.tick(level, data);
    }

    // ---- 3. evaluate (worker thread; no level mutation) ----

    /**
     * The one position a village's water is searched from, for its own port check AND when it is a route target: the
     * middle of its structure-start chunk. Computable without loading anything (targets are often not generated yet), so
     * both checks see the same samples and give the same answer — a village rejected as landlocked can't be a target.
     */
    static BlockPos waterOrigin(long startChunk) {
        ChunkPos cp = new ChunkPos(startChunk);
        return new BlockPos(cp.getMiddleBlockX(), 63, cp.getMiddleBlockZ());
    }

    static Decision evaluate(ServerLevel level, Job j, List<Target> knownAnchors) {
        long t0 = System.currentTimeMillis();
        WaterSolver s = new WaterSolver(level);
        int horizon = PortsConfig.HORIZON.get();
        BlockPos o = waterOrigin(j.startChunk());
        // Q4: a village next to an adopted harbour gets no port of its own (apply() logs why); skip the solve
        if (PortsApi.nearForeignHarbour(null, j.center())) return new Decision(j, 0, null, null, List.of(), List.of(), 0);
        // A village whose start chunk sits in an ocean/river biome AND >=3 deep (ocean villages from any mod) is a route destination only.
        // Q195 A: ... it is adopted as a harbour (apply), not a route destination only.
        if (PortRules.centreOnOpenWater(s.waterBiome(o.getX(), o.getZ()), s.depth(o.getX(), o.getZ()), s.probe(o.getX(), o.getZ()).tier(), s.landWater)
                || (s.waterBiome(o.getX(), o.getZ()) && s.depth(o.getX(), o.getZ()) >= 3))
            return new Decision(j, 0, null, null, List.of(), List.of(), System.currentTimeMillis() - t0, null, "", PortsConfig.ADOPT_WATER_VILLAGES.get());
        int radius = PortsConfig.ANCHOR_RADIUS.get();
        BlockPos anchor = s.findAnchor(o.getX(), o.getZ(), radius);
        if (anchor == null) return new Decision(j, 0, null, null, List.of(), List.of(), System.currentTimeMillis() - t0);

        long tA = System.currentTimeMillis();
        List<Target> targets = new ArrayList<>();
        for (Target k : knownAnchors) {
            if (k.villageKey() == j.startChunk()) continue;
            if (Math.hypot(k.anchor().getX() - anchor.getX(), k.anchor().getZ() - anchor.getZ()) <= horizon) targets.add(k);
        }
        List<Map.Entry<Long, BlockPos>> cands = new ArrayList<>(s.candidates(j.center(), horizon).entrySet());
        long tCand = System.currentTimeMillis();
        cands.sort(Comparator.comparingDouble(p -> p.getValue().distSqr(j.center())));
        int max = PortsConfig.MAX_TARGETS.get();
        // anchors for the nearest candidates, resolved in parallel (landlocked candidates drop out as null)
        List<Map.Entry<Long, BlockPos>> near = cands.subList(0, Math.min(cands.size(), max * 3));
        // same origin + same search as the target's own port check (waterOrigin); no water -> not a target
        List<BlockPos> anchors = near.parallelStream().map(c -> {
            BlockPos to = waterOrigin(c.getKey());
            return s.findAnchor(to.getX(), to.getZ(), radius);
        }).toList();
        for (int i = 0; i < anchors.size(); i++) {
            if (targets.size() >= max) break;
            BlockPos a = anchors.get(i);
            long key = near.get(i).getKey();
            if (a != null && key != j.startChunk() && targets.stream().noneMatch(t -> t.villageKey() == key || t.anchor().distSqr(a) < 64 * 64))
                targets.add(new Target(a, key, near.get(i).getValue()));
        }
        targets.sort(Comparator.comparingDouble(p -> p.anchor().distSqr(anchor)));
        if (targets.size() > max) targets = new ArrayList<>(targets.subList(0, max));
        long tB = System.currentTimeMillis();

        // one route search per target, in parallel (solver caches are concurrent)
        List<Target> tl = targets;
        List<WaterSolver.Route> rs = tl.parallelStream().map(t -> s.route(anchor, t.anchor(), horizon)).toList();
        List<WaterSolver.Route> routes = new ArrayList<>();
        List<Target> reached = new ArrayList<>();
        int tier = 0;
        for (int i = 0; i < tl.size(); i++) {
            WaterSolver.Route r = rs.get(i);
            if (r != null && r.tier() >= 1) { routes.add(r); reached.add(tl.get(i)); tier = Math.max(tier, r.tier()); }
        }
        // context style rules: the village's size caps the port (bridge_look.json ports.maxTier)
        int cap = PortStyle.maxTier(j.buildings());
        // Q201 A: no partner needed - the anchor's own T1 bars are enough; routes only raise the tier
        tier = PortRules.portTier(tier, s.probe(anchor.getX(), anchor.getZ()).tier(), Integer.MAX_VALUE, !PortsConfig.ROUTELESS_PORTS.get());
        if (tier > cap) { LOG.info("[ports] village {} ({} buildings, {}): port tier {} capped to {}", j.center().toShortString(), j.buildings(), PortStyle.sizeOf(j.buildings()), tier, cap); tier = cap; }
        long tC = System.currentTimeMillis();
        BlockPos shore = null;
        Plan plan = null;
        StringBuilder berthLog = new StringBuilder();
        if (tier > 0) {
            // march from the anchor toward the village centre while still >=2-deep water -> last water cell = shoreline
            double dx = j.center().getX() - anchor.getX(), dz = j.center().getZ() - anchor.getZ();
            double n = Math.max(1, Math.hypot(dx, dz));
            int x = anchor.getX(), z = anchor.getZ();
            for (int i = 0; i < 80; i++) {
                int nx = (int) Math.round(anchor.getX() + dx / n * (i + 1) * 2), nz = (int) Math.round(anchor.getZ() + dz / n * (i + 1) * 2);
                if (s.depth(nx, nz) < 2) break;   // 1-deep 'shallows' are land by the time surface rules/beards run (observed +-1 vs getBaseHeight)
                x = nx; z = nz;
            }
            shore = new BlockPos(x, s.sea - 1, z);
            // berth clearance: the structure's berth box must actually be deep water; downgrade tier until it fits
            for (int t = tier; t >= 1 && plan == null; t--) {
                Plan cand = plan(j, shore, t);
                double r = berthRatio(s, cand, t);
                berthLog.append(" T").append(t).append('=').append(Math.round(r * 100)).append('%');
                if (r >= 0.9) { plan = cand; tier = t; }
            }
            if (plan == null) tier = 0;
        }
        String timing = "anchor+cands " + (tA - t0) + " / cands " + (tCand - tA) + " / anchors " + (tB - tCand) + " / routes " + (tC - tB) + " / berth " +
                (System.currentTimeMillis() - tC) + " ms (clear:" + berthLog + "); floor samples " + s.floorSamples() + ", biome samples " + s.biomeSamples();
        return new Decision(j, tier, anchor, shore, routes, reached, System.currentTimeMillis() - t0, plan, timing);
    }

    /** Structure + origin + rotation for a port of `tier` whose waterline sits at `shore`, land->water facing the village. */
    static Plan plan(Job j, BlockPos shore, int tier) {
        String id = "port_t" + tier + "_" + j.style();
        JsonObject sc = sidecar(id);
        int sx = sc.getAsJsonArray("size").get(0).getAsInt();
        int shoreZ = sc.get("shoreZ").getAsInt();
        double dx = shore.getX() - j.center().getX(), dz = shore.getZ() - j.center().getZ();
        Rotation rot = Math.abs(dx) > Math.abs(dz) ? (dx > 0 ? Rotation.COUNTERCLOCKWISE_90 : Rotation.CLOCKWISE_90)
                : (dz > 0 ? Rotation.NONE : Rotation.CLOCKWISE_180);
        BlockPos lp = StructureTemplate.transform(new BlockPos(sx / 2, 0, shoreZ), Mirror.NONE, rot, BlockPos.ZERO);
        return new Plan(id, new BlockPos(shore.getX() - lp.getX(), shore.getY() - 2, shore.getZ() - lp.getZ()), rot);
    }

    /** >=90% of a 4-block grid over the berth box must be at least this tier's depth deep (T1 2, T2 3, T3 5). */
    static double berthRatio(WaterSolver s, Plan p, int tier) {
        JsonObject b = sidecar(p.id()).getAsJsonObject("berth");
        int bx = b.get("x").getAsInt(), bz = b.get("z").getAsInt(), w = b.get("w").getAsInt(), d = b.get("d").getAsInt();
        int need = WaterSolver.TIER[tier][1], ok = 0, total = 0;
        for (int i = 0; i <= w; i += 4) {
            for (int k = 0; k <= d; k += 4) {
                BlockPos wp = StructureTemplate.transform(new BlockPos(bx + Math.min(i, w - 1), 0, bz + Math.min(k, d - 1)),
                        Mirror.NONE, p.rot(), BlockPos.ZERO).offset(p.origin());
                total++;
                if (s.depth(wp.getX(), wp.getZ()) >= need) ok++;
            }
        }
        return total == 0 ? 0 : ok / (double) total;
    }

    // ---- 4. apply (server thread) ----
    static void apply(ServerLevel level, PortSavedData data, Decision d) {
        inFlight.remove(d.job().startChunk());
        data.processed.add(d.job().startChunk());
        data.setDirty();
        BlockPos vc = d.job().center();
        if (PortsApi.nearForeignHarbour(data, vc)) {
            LOG.info("[ports] village {} (key {}) -> no port (within {} blocks of an adopted harbour)", vc.toShortString(),
                    d.job().startChunk(), PortsConfig.ADOPTED_HARBOUR_RADIUS.get());
            return;
        }
        if (d.onWater()) { WaterVillageDressing.adopt(level, data, d.job()); return; }
        if (d.tier() < 1 || d.shore() == null || d.plan() == null) {
            if (d.anchor() != null)
                SpawnHarbour.offerLanding(d.job().startChunk(), d.job().structure(), vc,
                        SpawnHarbour.berths(d.anchor(), waterOrigin(d.job().startChunk()), d.routes().stream().map(WaterSolver.Route::line).toList()));
            LOG.info("[ports] village {} (key {}, water origin {}) -> no port ({}, {} ms)", vc.toShortString(), d.job().startChunk(),
                    waterOrigin(d.job().startChunk()).toShortString(),
                    d.anchor() == null ? "no navigable water within " + PortsConfig.ANCHOR_RADIUS.get() + " blocks"
                            : d.routes().isEmpty() ? "no water route to another village" : "berth clearance failed at every tier", d.ms());
            return;
        }
        String id = d.plan().id();
        Rotation rot = d.plan().rot();
        BlockPos origin = d.plan().origin();

        data.pending.add(new PortSavedData.Pending(origin, rot.ordinal(), id, d.shore()));
        data.nodes.add(new PortSavedData.Node(d.job().startChunk(), d.job().structure(), vc, d.shore(), d.anchor(), d.tier(),
                d.job().style(), level.getBiome(vc).unwrapKey().map(k -> k.location().toString()).orElse("?"), false));
        for (int i = 0; i < d.routes().size(); i++) {
            WaterSolver.Route r = d.routes().get(i);
            Target t = d.targets().get(i);
            data.routes.add(new PortSavedData.Route(d.job().startChunk(), t.villageKey(), t.village(), d.anchor(), t.anchor(),
                    r.width(), r.depth(), r.tier(), r.length(), r.line(), PortSavedData.Route.UNVERIFIED));
        }
        LOG.info("[ports] village {} -> PORT {} (tier {}, {} routes, bottleneck {}w x {}d, {} ms)", vc.toShortString(), id,
                d.tier(), d.routes().size(), d.routes().stream().mapToInt(WaterSolver.Route::width).max().orElse(0),
                d.routes().stream().mapToInt(WaterSolver.Route::depth).max().orElse(0), d.ms() + " [" + d.timing() + "]");
    }

    // ---- 5. place: chunk-ticket load -> snapshot (server thread) -> site search (worker) -> place (server thread) ----
    //
    // One pending port is worked at a time. Its search box is loaded asynchronously with our own chunk tickets (never a
    // synchronous getChunk), the search runs on a worker against a plain-array snapshot, and only the final terraform +
    // template placement touches the level. In-memory only: on restart the head of PortSavedData.pending simply starts over.

    /** Our chunk ticket: level 33 (FULL, not ticking), no expiry; released explicitly once the port is placed or dropped. */
    static final net.minecraft.server.level.TicketType<ChunkPos> SITE_TICKET =
            net.minecraft.server.level.TicketType.create("ports_site", Comparator.comparingLong(ChunkPos::toLong));

    /** Search result from the worker: plan (null = no site) + rejection tally (see `why` below) + worker ms. */
    record SiteResult(Plan plan, int[] why, long ms) {}

    enum Stage { LOAD_BOX, LOAD_STARTS, SEARCH }

    /** The single in-progress pending port. */
    static final class Site {
        final ServerLevel level;
        final PortSavedData.Pending p;
        final BlockPos village, anchor, mid;
        final List<BlockPos> centres;
        final int reach, cx0, cz0, cx1, cz1;
        /** Start chunk of the village this port serves (null if the pending port has no node); ticketed with the box so its pieces can be read. */
        final ChunkPos vchunk;
        final List<ChunkPos> ticketed = new ArrayList<>();
        final List<ChunkPos> waitFor = new ArrayList<>();
        int cursor;   // waitFor[0..cursor) are known loaded
        Stage stage = Stage.LOAD_BOX;
        CompletableFuture<SiteResult> search;
        final long t0 = System.currentTimeMillis();
        long tLoaded, lastProgressLog, snapMs;
        int snapCols, snapBoxes;

        Site(ServerLevel level, PortSavedData data, PortSavedData.Pending p) {
            this.level = level;
            this.p = p;
            PortSavedData.Node node = data.nodes.stream().filter(n -> n.quay().equals(p.quay())).findFirst().orElse(null);
            this.village = node != null ? node.village() : p.quay();
            this.vchunk = node != null && node.villageKey() != 0 ? new ChunkPos(node.villageKey()) : null;
            this.anchor = node != null ? node.waterAnchor() : p.quay();
            BlockPos q = p.quay();
            int maxDim = maxDim(p);
            // search around the planned quay AND the route's water anchor: a village can wall its whole near shore with
            // houses, and the free shore is then closer to the water the route actually uses
            centres = new ArrayList<>(List.of(q));
            if (anchor.distManhattan(q) > 8) centres.add(anchor);
            mid = new BlockPos((q.getX() + anchor.getX()) / 2, q.getY(), (q.getZ() + anchor.getZ()) / 2);
            reach = SEARCH + maxDim + 2 + (centres.size() > 1 ? (Math.abs(q.getX() - anchor.getX()) + Math.abs(q.getZ() - anchor.getZ())) / 2 + 1 : 0);
            cx0 = (mid.getX() - reach) >> 4; cx1 = (mid.getX() + reach) >> 4;
            cz0 = (mid.getZ() - reach) >> 4; cz1 = (mid.getZ() + reach) >> 4;
        }

        void ticket(ChunkPos cp) {
            level.getChunkSource().addRegionTicket(SITE_TICKET, cp, 0, cp);
            ticketed.add(cp);
        }

        void release() {
            for (ChunkPos cp : ticketed) level.getChunkSource().removeRegionTicket(SITE_TICKET, cp, 0, cp);
            ticketed.clear();
        }

        /** Non-blocking: true once every chunk in waitFor is FULL and available. */
        boolean loaded() {
            var cs = level.getChunkSource();
            while (cursor < waitFor.size()) {
                ChunkPos cp = waitFor.get(cursor);
                if (cs.getChunkNow(cp.x, cp.z) == null) return false;
                cursor++;
            }
            return true;
        }
    }

    private static Site site;

    /** Forget in-progress work (server stopping). Tickets die with the level; pending stays persisted and restarts. */
    static void reset() {
        WaterVillageDressing.reset();
        site = null;
        RouteVerifier.reset();
        PortAdopter.reset();
        AdoptedDocks.reset();
        IceWatch.reset();
        PortsApi.FOREIGN.clear();
    }

    static int maxDim(PortSavedData.Pending p) {
        int tier0 = p.structure().charAt(6) - '0';                // port_t3_desert
        String style = p.structure().substring(8);
        int maxDim = 0;
        for (int t = tier0; t >= 1; t--) {
            JsonArray sz = sidecar("port_t" + t + "_" + style).getAsJsonArray("size");
            maxDim = Math.max(maxDim, Math.max(sz.get(0).getAsInt(), sz.get(2).getAsInt()));
        }
        return maxDim;
    }

    static void pumpSite(ServerLevel level, PortSavedData data) {
        Site s = site;
        if (s != null && (s.level != level || data.pending.isEmpty() || !data.pending.get(0).equals(s.p))) {
            s.release();   // head of the queue changed under us (or level swapped): abandon, restart on the new head
            site = null;
            s = null;
        }
        if (s == null) {
            if (data.pending.isEmpty()) return;
            s = site = new Site(level, data, data.pending.get(0));
            for (int cx = s.cx0; cx <= s.cx1; cx++)
                for (int cz = s.cz0; cz <= s.cz1; cz++) {
                    ChunkPos cp = new ChunkPos(cx, cz);
                    s.ticket(cp);
                    s.waitFor.add(cp);
                }
            if (s.vchunk != null && (s.vchunk.x < s.cx0 || s.vchunk.x > s.cx1 || s.vchunk.z < s.cz0 || s.vchunk.z > s.cz1)) {
                s.ticket(s.vchunk);
                s.waitFor.add(s.vchunk);
            }
            s.lastProgressLog = s.t0;
            return;
        }
        long now = System.currentTimeMillis();
        switch (s.stage) {
            case LOAD_BOX, LOAD_STARTS -> {
                if (!s.loaded()) {
                    if (now - s.lastProgressLog > 60_000) {
                        s.lastProgressLog = now;
                        LOG.info("[ports] {} at quay {}: waiting for chunks ({}/{} loaded, {} s)", s.p.structure(),
                                s.p.quay().toShortString(), s.cursor, s.waitFor.size(), (now - s.t0) / 1000);
                    }
                    return;
                }
                if (s.stage == Stage.LOAD_BOX) {
                    // structure starts referenced from the box may live in chunks outside it: ticket those too, no sync load
                    List<ChunkPos> extra = new ArrayList<>();
                    for (ChunkPos cp : startChunks(level, s)) {
                        if (cp.x >= s.cx0 && cp.x <= s.cx1 && cp.z >= s.cz0 && cp.z <= s.cz1) continue;
                        s.ticket(cp);
                        extra.add(cp);
                    }
                    s.stage = Stage.LOAD_STARTS;
                    if (!extra.isEmpty()) {
                        s.waitFor.addAll(extra);
                        if (!s.loaded()) return;
                    }
                }
                s.tLoaded = now;
                long ts = System.nanoTime();
                Snap snap = snapshot(level, s);
                s.snapMs = (System.nanoTime() - ts) / 1_000_000;
                s.snapCols = snap.w * snap.d;
                s.snapBoxes = snap.blocked.size();
                Site fs = s;
                Flags flags = annexFlags(Flags.fromConfig(), s.village, s.p.quay());
                s.search = CompletableFuture.supplyAsync(() -> {
                    long t = System.currentTimeMillis();
                    int[] why = new int[WHY_N];
                    Plan plan = findSite(fs.p, fs.village, fs.anchor, fs.centres, snap, why, flags);
                    if (COMPARE) {   // test hook: the same snapshot through the older search, for an on/off comparison in one run
                        int[] oldWhy = new int[WHY_N];
                        Plan old = findSite(fs.p, fs.village, fs.anchor, fs.centres, snap, oldWhy, Flags.OFF);
                        LOG.info("[ports] COMPARE {} quay {}: NEW[{}] {} || OLD {}", fs.p.structure(), fs.p.quay().toShortString(), flags,
                                describe(plan, why), describe(old, oldWhy));
                    }
                    return new SiteResult(plan, why, System.currentTimeMillis() - t);
                }, Util.backgroundExecutor());
                s.stage = Stage.SEARCH;
            }
            case SEARCH -> {
                if (!s.search.isDone()) return;
                SiteResult r;
                try {
                    r = s.search.join();
                } catch (Throwable t) {
                    LOG.error("[ports] site search failed for {} at quay {}; dropping it from the queue", s.p.structure(),
                            s.p.quay().toShortString(), t);
                    data.pending.remove(s.p);
                    data.setDirty();
                    s.release();
                    site = null;
                    return;
                }
                long tp = System.nanoTime();
                String phases = "?";
                try {
                    phases = place(level, data, s.p, r);
                } finally {
                    s.release();
                    site = null;
                }
                long placeMs = (System.nanoTime() - tp) / 1_000_000;
                LOG.info("[ports] {} at quay {} main-thread: snapshot {} ms ({} columns, {} blocked boxes), place {} ms ({}) | off-thread: chunk wait {} ms ({} chunks), search {} ms",
                        s.p.structure(), s.p.quay().toShortString(), s.snapMs, s.snapCols, s.snapBoxes, placeMs, phases,
                        s.tLoaded - s.t0, s.waitFor.size(), r.ms());
            }
        }
    }

    /** Start chunks of every structure referenced from the (loaded) box chunks. */
    static Set<ChunkPos> startChunks(ServerLevel level, Site s) {
        Set<ChunkPos> out = new java.util.LinkedHashSet<>();
        var cs = level.getChunkSource();
        for (int cx = s.cx0; cx <= s.cx1; cx++)
            for (int cz = s.cz0; cz <= s.cz1; cz++) {
                ChunkAccess ch = cs.getChunkNow(cx, cz);
                if (ch == null) continue;
                for (it.unimi.dsi.fastutil.longs.LongSet starts : ch.getAllReferences().values())
                    for (long start : starts) out.add(new ChunkPos(start));
            }
        return out;
    }

    /** Plain-array copy of what the site search reads: heightmaps, surface water, blocked boxes. Server thread only. */
    static final class Snap {
        final int x0, z0, w, d, sea;
        final int[] ws, of;              // level.getHeight(WORLD_SURFACE / OCEAN_FLOOR, x, z)
        final java.util.BitSet water;    // the WORLD_SURFACE top block is water (only evaluated at sea level)
        final List<BoundingBox> blocked;
        /** villageBound: road / causeway / bridge columns (null = not scanned), every piece of the village served, and its street pieces. */
        SiteGuard.RoadMask roads;
        List<BoundingBox> village = List.of(), streets = List.of();

        Snap(int x0, int z0, int w, int d, int sea, List<BoundingBox> blocked) {
            this.x0 = x0; this.z0 = z0; this.w = w; this.d = d; this.sea = sea; this.blocked = blocked;
            ws = new int[w * d]; of = new int[w * d]; water = new java.util.BitSet(w * d);
        }

        /** Inside the snapshot = a chunk that was loaded (FULL) when it was taken. */
        boolean in(int x, int z) { return x >= x0 && x < x0 + w && z >= z0 && z < z0 + d; }
        int idx(int x, int z) { return (z - z0) * w + (x - x0); }

        /**
         * Ice-as-water (iceCheckEnabled, DECISIONS 2026-12-05 20:55 I2): column i is capped by ice at sea level over thawed
         * depth {@code depth} (the ice block plus the open water under it, {@link IceNavigability#iceColumnDepth}). Reads as
         * that water: the surface bit is set and the floor is the real floor under the ice (OCEAN_FLOOR stops at the ice
         * itself, which blocks motion, so it would read depth 0 and the ice column as dry ground on the land side).
         */
        void markIceWater(int i, int depth) {
            water.set(i);
            of[i] = sea - depth;
        }

        /** Open sea-level water depth of a column on real terrain (0 if the surface there is not sea-level water). */
        int waterDepth(int x, int z) {
            if (!in(x, z)) return 0;
            int i = idx(x, z), surf = ws[i] - 1;
            if (surf != sea - 1 || !water.get(i)) return 0;
            return surf + 1 - of[i];
        }
    }

    static Snap snapshot(ServerLevel level, Site s) {
        var cs = level.getChunkSource();
        int sea = level.getSeaLevel(), minY = level.getMinBuildHeight();
        boolean ice = PortsConfig.ICE_CHECK_ENABLED.get();
        List<BoundingBox> blocked = buildingBoxes(level, s);
        PortSavedData.Node node = PortSavedData.get(level).nodes.stream().filter(n -> n.quay().equals(s.p.quay())).findFirst().orElse(null);
        if (node != null && PortsApi.ADOPTED.equals(node.style())) blocked.addAll(AdoptedDocks.keepClear(level, s.cx0, s.cz0, s.cx1, s.cz1));
        Snap snap = new Snap(s.cx0 << 4, s.cz0 << 4, (s.cx1 - s.cx0 + 1) << 4, (s.cz1 - s.cz0 + 1) << 4, sea, blocked);
        boolean vb = PortsConfig.HARBOUR_VILLAGE_BOUND.get();
        SiteGuard.RoadMask roads = vb ? new SiteGuard.RoadMask(snap.x0, snap.z0, snap.w, snap.d) : null;
        BlockPos.MutableBlockPos mp = new BlockPos.MutableBlockPos();
        for (int cx = s.cx0; cx <= s.cx1; cx++)
            for (int cz = s.cz0; cz <= s.cz1; cz++) {
                net.minecraft.world.level.chunk.LevelChunk ch = cs.getChunkNow(cx, cz);
                if (ch == null) continue;   // cannot happen after the load stage; leaves zeros (= no water, not dry land)
                for (int lx = 0; lx < 16; lx++)
                    for (int lz = 0; lz < 16; lz++) {
                        int x = (cx << 4) + lx, z = (cz << 4) + lz, i = snap.idx(x, z);
                        int wsH = ch.getHeight(Heightmap.Types.WORLD_SURFACE, lx, lz) + 1;
                        snap.ws[i] = wsH;
                        snap.of[i] = ch.getHeight(Heightmap.Types.OCEAN_FLOOR, lx, lz) + 1;
                        if (roads != null && isRoadBlock(ch.getBlockState(mp.set(x, wsH - 1, z)))) roads.set(x, z);
                        if (wsH - 1 != sea - 1) continue;
                        if (ch.getFluidState(mp.set(x, wsH - 1, z)).is(FluidTags.WATER)) snap.water.set(i);
                        else if (ice && IceNavigability.isIce(ch.getBlockState(mp))) {
                            int bx = x, bz = z;
                            snap.markIceWater(i, IceNavigability.iceColumnDepth(sea, minY, y -> {
                                BlockState st = ch.getBlockState(new BlockPos(bx, y, bz));
                                return st.getFluidState().is(FluidTags.WATER) && !st.blocksMotion();
                            }));
                        }
                    }
            }
        if (vb) {
            VillageInfo vi = villageInfo(level, s.vchunk, s.village);
            snap.village = vi.all();
            snap.streets = vi.streets();
            for (BoundingBox b : vi.all()) roads.clear(b);   // a village's own streets and docks are not roads to keep clear of
            snap.roads = roads.build();
        }
        return snap;
    }

    /** Pieces of the village a port serves: every piece box, and the street/road ones (what the port path joins). */
    record VillageInfo(List<BoundingBox> all, List<BoundingBox> streets) {}

    static VillageInfo villageInfo(ServerLevel level, ChunkPos vchunk, BlockPos village) {
        List<BoundingBox> all = new ArrayList<>(), streets = new ArrayList<>();
        if (vchunk == null) return new VillageInfo(all, streets);
        ChunkAccess ch = level.getChunkSource().getChunkNow(vchunk.x, vchunk.z);
        if (ch == null) return new VillageInfo(all, streets);
        var reg = level.registryAccess().registryOrThrow(Registries.STRUCTURE);
        for (Map.Entry<Structure, StructureStart> en : ch.getAllStarts().entrySet()) {
            StructureStart ss = en.getValue();
            if (!ss.isValid() || !ss.getChunkPos().equals(vchunk)) continue;
            Holder<Structure> h = reg.getResourceKey(en.getKey()).flatMap(reg::getHolder).orElse(null);
            if (h == null || !WaterSolver.isPortSite(h) || !ss.getBoundingBox().intersects(village.getX(), village.getZ(), village.getX(), village.getZ())) continue;
            for (StructurePiece pc : ss.getPieces()) {
                BoundingBox pb = pc.getBoundingBox();
                if (pb.maxY() < level.getSeaLevel() - 6 || pb.minY() > level.getSeaLevel() + 40) continue;   // not underground
                boolean street = false, vanish = false;
                if (pc instanceof PoolElementStructurePiece pe) {
                    String el = pe.getElement().toString();
                    street = el.contains("street") || el.contains("/road") || el.contains("roads");
                    vanish = el.contains("/villagers");   // spawn markers: no blocks
                } else if (WaterSolver.isMineTown(h)) {
                    streets.addAll(MineStreets.streets(pc));   // MM-D617: a mining town's slices carry their street columns
                }
                if (vanish) continue;
                all.add(pb);
                if (street) streets.add(pb);
            }
        }
        return new VillageInfo(all, streets);
    }

    /** Blocks Country Roads (and boardwalk / causeway / bridge decks, and other ports' decks) are made of: never natural ground. */
    static boolean isRoadBlock(BlockState st) {
        return st.is(Blocks.DIRT_PATH) || st.is(Blocks.PACKED_MUD) || st.is(Blocks.MUD_BRICKS) || st.is(Blocks.MUD_BRICK_SLAB)
                || st.is(Blocks.COBBLESTONE) || st.is(Blocks.MOSSY_COBBLESTONE) || st.is(Blocks.COBBLESTONE_SLAB) || st.is(Blocks.MOSSY_COBBLESTONE_SLAB)
                || st.is(Blocks.COBBLESTONE_STAIRS) || st.is(Blocks.MOSSY_COBBLESTONE_STAIRS)
                || st.is(Blocks.STONE_BRICKS) || st.is(Blocks.CRACKED_STONE_BRICKS) || st.is(Blocks.MOSSY_STONE_BRICKS)
                || st.is(Blocks.STONE_BRICK_SLAB) || st.is(Blocks.STONE_BRICK_STAIRS) || st.is(Blocks.MOSSY_STONE_BRICK_SLAB)
                || st.is(net.minecraft.tags.BlockTags.PLANKS) || st.is(net.minecraft.tags.BlockTags.WOODEN_SLABS);
    }

    /** Returns a per-phase main-thread ms breakdown for the timing log. */
    static String place(ServerLevel level, PortSavedData data, PortSavedData.Pending p, SiteResult r) {
        data.pending.remove(p);
        data.setDirty();
        PortSavedData.Node node = data.nodes.stream().filter(n -> n.quay().equals(p.quay())).findFirst().orElse(null);
        // The evaluation worker only had noise-predicted terrain; the real site was chosen on the loaded chunks.
        Plan site = r.plan();
        if (site == null) {
            int[] w = r.why();
            LOG.info("[ports] {} at quay {} -> dropped: no real-terrain site within {} blocks (rejected: {} overlap buildings, {} berth<90% [best {}%], {} land<50% [best {}%], {} cut off from the route's water, {} would close a ship channel, {} scored under the minimum, {} on or beside a road/bridge/other port, {} too far from the village (orphan), {} with no dry route to a village street; {} scored, {} checked, {} near misses not repaired)",
                    p.structure(), p.quay().toShortString(), SEARCH, w[0], w[1], w[3], w[2], w[4], w[5], w[6], w[7], w[12], w[13], w[14], w[10], w[11], w[9]);
            if (w[13] > 0 || w[12] > 0) STAT_ORPHAN.incrementAndGet();
            LOG.info("[ports] HARBOUR-STATS placed={} dropped={} (road/orphan among reasons {}) paths={} meanScore={} flags[{}]", STAT_PLACED.get(), STAT_DROPPED.incrementAndGet(),
                    STAT_ORPHAN.get(), STAT_PATHS.get(), meanScore(), Flags.fromConfig());
            if (node != null && PortsApi.ADOPTED.equals(node.style())) {
                // an adopted harbour stays adopted (its routes are its berth's); only the dock is not built
                LOG.info("[ports] adopted dock: {} {} -> NOT built, no real-terrain site near the anchor berth {}", node.structure(),
                        node.villageKey(), node.waterAnchor().toShortString());
            } else if (node != null) {
                SpawnHarbour.offerLanding(node.villageKey(), node.structure(), node.village(),
                        SpawnHarbour.berths(node.waterAnchor(), p.quay(), data.routes.stream()
                                .filter(rt -> rt.fromKey() == node.villageKey()).map(PortSavedData.Route::polyline).toList()));
                data.nodes.remove(node);
                data.routes.removeIf(rt -> rt.fromKey() == node.villageKey());
            }
            return "dropped";
        }
        String id = site.id();
        Rotation rot = site.rot();
        BlockPos origin = site.origin();
        JsonObject sc = sidecar(id);
        if (node != null) {
            BlockPos q = StructureTemplate.transform(new BlockPos(sc.getAsJsonArray("size").get(0).getAsInt() / 2, 0,
                    sc.get("shoreZ").getAsInt()), Mirror.NONE, rot, BlockPos.ZERO).offset(origin.getX(), level.getSeaLevel() - 1, origin.getZ());
            // The water anchor becomes the centre of the placed berth: real, site-searched water connected to the route's
            // water (fit()/connected()). The solver's noise anchor can be land on the generated terrain, or under the
            // port's own fill; WATER edges end here (RouteVerifier) and the graph's waterAnchor points here.
            JsonObject bt = sc.getAsJsonObject("berth");
            BlockPos berth = StructureTemplate.transform(new BlockPos(bt.get("x").getAsInt() + bt.get("w").getAsInt() / 2, 0,
                    bt.get("z").getAsInt() + bt.get("d").getAsInt() / 2), Mirror.NONE, rot, BlockPos.ZERO)
                    .offset(origin.getX(), level.getSeaLevel() - 1, origin.getZ());
            if (PortsApi.ADOPTED.equals(node.style())) {
                // adopted dock: the quay moves onto the built pier; anchor + tier stay the measured ones its routes were solved from
                data.nodes.set(data.nodes.indexOf(node), new PortSavedData.Node(node.villageKey(), node.structure(), node.village(), q,
                        node.waterAnchor(), node.tier(), node.style(), node.biome(), true));
                LOG.info("[ports] adopted dock: {} {} village {} -> BUILT {} at {} rot={}, quay {}, dock berth {}, anchor berth {} kept",
                        node.structure(), node.villageKey(), node.village().toShortString(), id, origin.toShortString(), rot,
                        q.toShortString(), berth.toShortString(), node.waterAnchor().toShortString());
            } else
            data.nodes.set(data.nodes.indexOf(node), new PortSavedData.Node(node.villageKey(), node.structure(), node.village(), q,
                    berth, sc.get("tier").getAsInt(), node.style(), node.biome(), true));
        }
        // harbour quarter (Q72 A): the dock head of our harbour kit replaces the stamped port (same footprint, shoreZ and berth)
        boolean quarter = (PortsConfig.HARBOUR_QUARTER.get() || PortsConfig.INTEGRATED_PORT.get()) && PortsConfig.HARBOUR_VILLAGE_BOUND.get() && PortsConfig.HARBOUR_VILLAGE_INTEGRATE.get() && !id.endsWith("_ruined");
        HarbourKit.Dock dock = quarter ? HarbourKit.dockFor(id) : null;
        StructureTemplate t = quarter ? HarbourKit.template(level.getStructureManager(), dock.id())
                : level.getStructureManager().getOrCreate(ResourceLocation.fromNamespaceAndPath(PortsMod.MODID, baseId(id)));
        String pal = paletteOf(id);
        StructurePlaceSettings ps = new StructurePlaceSettings().setRotation(rot).setIgnoreEntities(true).addProcessor(new PaletteSwapProcessor(pal));
        Cranes.apply(ps, quarter ? dock.id() : baseId(id));
        BoundingBox bb = t.getBoundingBox(ps, origin);
        long n0 = System.nanoTime();
        Flags fl = Flags.fromConfig();
        int dug = fl.basins() ? carveBasin(level, sc, origin, rot, id.charAt(6) - '0') : 0;
        int tierD = id.charAt(6) - '0';
        if (PortsConfig.HARBOUR_FULL_DEPTH.get() && PortsConfig.HARBOUR_QUAY_WALLS.get() && !id.endsWith("_ruined") && (quarter || QuayWall.wanted(p.quay().asLong(), tierD,
                QuayWall.chance(tierD, PortsConfig.HARBOUR_QUAY_T1.get(), PortsConfig.HARBOUR_QUAY_T2.get(), PortsConfig.HARBOUR_QUAY_T3.get()))))
            dug += fullDepth(level, sc, origin, rot, pal, tierD);
        int cut = terraform(level, sc, origin, rot, true);
        long n1 = System.nanoTime();
        boolean ok = t.placeInWorld(level, origin, origin, ps, level.getRandom(), 2);
        long n2 = System.nanoTime();
        int filled = terraform(level, sc, origin, rot, false);
        List<BoundingBox> avoid = fl.village() ? buildingBoxes(level, (bb.minX() - 16) >> 4, (bb.minZ() - 16) >> 4, (bb.maxX() + 16) >> 4, (bb.maxZ() + 16) >> 4, true) : List.of();
        int graded = fl.village() ? blendPad(level, sc, origin, rot, avoid)
                : fl.pads() ? apron(level, sc, origin, rot) : skirt(level, sc, origin, rot);   // taper/step the surrounding bank to the land-head edge
        String pathLog = "";
        VillagePath.Result pathRes = VillagePath.Result.of("");
        if (fl.village() && node != null) { pathRes = VillagePath.connect(level, sc, origin, rot, node, avoid, paletteOf(id), fl.integrate(),
                PortRules.pathMaxGap(annexGap(node.village(), p.quay(), fl.maxGap()) > fl.maxGap(), VillagePath.MAX_GAP, PortsConfig.ANNEX_MAX_GAP.get())); pathLog = pathRes.log(); }
        long n3 = System.nanoTime();

        Block log = Palettes.block(Palettes.roles(pal).get("log"));
        int extended = 0;
        if (quarter) {
            extended += HarbourKit.extendPilings(level, dock.pilings(), origin, rot, log, null);
            extended += HarbourKit.extendPilings(level, dock.stonePilings(), origin, rot, HarbourKit.role(pal, "stone"), null);
        }
        if (!quarter) for (JsonElement el : sc.getAsJsonArray("pilings")) {
            JsonArray a = el.getAsJsonArray();
            BlockPos base = StructureTemplate.transform(new BlockPos(a.get(0).getAsInt(), 0, a.get(1).getAsInt()),
                    Mirror.NONE, rot, BlockPos.ZERO).offset(origin);
            for (int y = base.getY() - 1; y > base.getY() - 40; y--) {
                BlockPos bp = new BlockPos(base.getX(), y, base.getZ());
                BlockState s = level.getBlockState(bp);
                if (s.isAir() || s.getFluidState().is(FluidTags.WATER) || s.canBeReplaced()) {
                    level.setBlock(bp, log.defaultBlockState(), 2);
                    extended++;
                } else break;
            }
        }
        int quayN = 0;
        List<QuayWall.Cell> quayCells = List.of();
        int tierN = id.charAt(6) - '0';
        if (PortsConfig.HARBOUR_QUAY_WALLS.get() && !id.endsWith("_ruined") && (quarter || QuayWall.wanted(p.quay().asLong(), tierN,
                QuayWall.chance(tierN, PortsConfig.HARBOUR_QUAY_T1.get(), PortsConfig.HARBOUR_QUAY_T2.get(), PortsConfig.HARBOUR_QUAY_T3.get())))) {
            int cx0 = (origin.getX() - 40) >> 4, cx1 = (origin.getX() + 40) >> 4, cz0 = (origin.getZ() - 40) >> 4, cz1 = (origin.getZ() + 40) >> 4;
            quayCells = new ArrayList<>();
            quayN = QuayWall.buildCells(level, sc, origin, rot, pal, buildingBoxes(level, cx0, cz0, cx1, cz1, true), quayCells);
            LOG.info("[ports] quay wall at {}: {} blocks", id, quayN);
        }
        if (fl.village() && fl.integrate() && !id.endsWith("_ruined"))
            pathLog += VillageFront.build(level, sc, origin, rot, pal, avoid, tierN, p.quay().asLong(), pathRes, quayCells);
        if (quarter) {
            try {
                pathLog += HarbourQuarter.build(level, sc, origin, rot, pal, avoid, tierN, p.quay().asLong(), pathRes, quayCells, node, id.startsWith("quay_"));
            } catch (RuntimeException ex) {
                LOG.error("[ports] harbour quarter at {} failed", origin.toShortString(), ex);
                pathLog += " | quarter: FAILED " + ex;
            }
        }
        PortGuards.spawn(level, id, sc, origin, rot);
        long n4 = System.nanoTime();
        if (Boolean.getBoolean("ports.selftest")) dump(level, bb, id);
        long n5 = System.nanoTime();
        STAT_SCORE_SUM.add(Math.max(0, site.score()));
        LOG.info("[ports] placed {} at {} rot={} ok={} (+{} piling blocks to seabed, terrain cut {} / filled {} / {} {}, basin dug {}) [planned {} at {} rot={}; {}]", id,
                origin.toShortString(), rot, ok, extended, cut, filled, fl.village() ? "blend" : fl.pads() ? "apron" : "skirt", graded, dug, p.structure(), p.origin().toShortString(), Rotation.values()[p.rotation()], site.why() + pathLog);
        LOG.info("[ports] HARBOUR-STATS placed={} dropped={} (road/orphan among reasons {}) paths={} meanScore={} flags[{}]", STAT_PLACED.incrementAndGet(), STAT_DROPPED.get(), STAT_ORPHAN.get(), STAT_PATHS.get(), meanScore(), fl);
        return "cut " + (n1 - n0) / 1_000_000 + " / template " + (n2 - n1) / 1_000_000 + " / fill " + (n3 - n2) / 1_000_000
                + " / pilings " + (n4 - n3) / 1_000_000 + (n5 > n4 + 1_000_000 ? " / selftest dump " + (n5 - n4) / 1_000_000 : "") + " ms";
    }

    // ---- real-terrain site search (worker thread, snapshot only — no Level access) ----
    static final int SEARCH = 64;   // how far the quay may move from the planned one (shore-front villages: walk to their edge)
    static final int LAND_MAX = 8;   // land side may sit on ground up to sea+8 (cut down by terraform)
    static final double LAND_MIN = 0.5;   // fraction of the land side that must be dry ground in that band; the rest is filled by terraform() as a seawall
    /** A candidate whose land side is this dry is a near miss: the repair ladder may still rescue it. */
    static final double NEAR_MISS_LAND = 0.25;
    /** Most near-miss spots per tier put through the repair ladder, driest first. */
    static final int NEAR_MISS_MAX = 24;
    /** Distinct-site spacing (blocks) for the scored top-N: candidates this close to one already checked and refused are skipped. */
    static final int DISTINCT = 12;
    // per-search tally `why`: [0]=overlaps a building, [1]=berth < 90%, [2]=land < LAND_MIN; [3]/[4] = best berth/land % seen,
    // [5] = berth water not connected to the route, [6] = would close a ship channel, [7] = scored under minScore,
    // [8] = rescued by the repair ladder (shift), [9] = near misses the ladder could not rescue (dropped on that side),
    // [10] = candidates scored, [11] = candidates put through the connection/channel checks,
    // [12] = within 3 blocks of a road / causeway / bridge / other port (block scan) or 2 of a structure piece, [13] = land head too far from the village's own pieces, [14] = no dry-land route from the port to a village street
    static final int WHY_N = 15;

    /** The four harbour switches for one search, read from {@link PortsConfig} on the server thread (see the [harbour] section). */
    record Flags(boolean scoring, double minScore, int candidates, boolean ladder, boolean pads, boolean basins, boolean village, int maxGap, boolean integrate,
                 boolean cluster, boolean infra) {
        Flags(boolean scoring, double minScore, int candidates, boolean ladder, boolean pads, boolean basins) {
            this(scoring, minScore, candidates, ladder, pads, basins, false, 0, false, false, false);
        }
        Flags(boolean scoring, double minScore, int candidates, boolean ladder, boolean pads, boolean basins, boolean village, int maxGap) {
            this(scoring, minScore, candidates, ladder, pads, basins, village, maxGap, false, false, false);
        }
        Flags withMaxGap(int g) {
            return new Flags(scoring, minScore, candidates, ladder, pads, basins, village, g, integrate, cluster, infra);
        }
        static final Flags OFF = new Flags(false, 0, 4, false, false, false);
        static Flags fromConfig() {
            return new Flags(PortsConfig.HARBOUR_SITE_SCORING.get(), PortsConfig.HARBOUR_MIN_SCORE.get(),
                    PortsConfig.HARBOUR_SITE_CANDIDATES.get(), PortsConfig.HARBOUR_REPAIR_LADDER.get(),
                    PortsConfig.HARBOUR_TERRACED_PADS.get(), PortsConfig.HARBOUR_SLOPED_BASINS.get(),
                    PortsConfig.HARBOUR_VILLAGE_BOUND.get(), PortsConfig.HARBOUR_VILLAGE_MAX_GAP.get(),
                    PortsConfig.HARBOUR_VILLAGE_BOUND.get() && PortsConfig.HARBOUR_VILLAGE_INTEGRATE.get(),
                    // Q72: approach 2 (harbourQuarter) and 3 (integratedPort) both start beside the village streets; only 3 reads the water and the infrastructure
                    (PortsConfig.HARBOUR_QUARTER.get() || PortsConfig.INTEGRATED_PORT.get()) && PortsConfig.HARBOUR_VILLAGE_BOUND.get() && PortsConfig.HARBOUR_VILLAGE_INTEGRATE.get(),
                    PortsConfig.INTEGRATED_PORT.get() && PortsConfig.HARBOUR_VILLAGE_BOUND.get() && PortsConfig.HARBOUR_VILLAGE_INTEGRATE.get());
        }
        @Override public String toString() {
            return "scoring=" + scoring + " ladder=" + ladder + " pads=" + pads + " basins=" + basins + " village=" + village + (village ? "/" + maxGap : "") + (cluster ? " cluster" : "") + (infra ? " infra" : "");
        }
    }

    /** Villages' own pieces reach about this far from the centre: the quay-to-piece gap is estimated as (quay distance - this). */
    static final int VILLAGE_RADIUS_EST = 32;

    /** Q201 D: the quay stands beyond villageMaxGap of the village -> a harbour annex, with the gap limit lifted to annexMaxGap. */
    static int annexGap(BlockPos village, BlockPos quay, int villageMaxGap) {
        int shore = (int) Math.hypot(quay.getX() - village.getX(), quay.getZ() - village.getZ()) - VILLAGE_RADIUS_EST;
        return PortRules.effectiveMaxGap(shore, villageMaxGap, PortsConfig.ANNEX_MAX_GAP.get());
    }

    static Flags annexFlags(Flags f, BlockPos village, BlockPos quay) {
        if (!f.village()) return f;
        int g = annexGap(village, quay, f.maxGap());
        return g == f.maxGap() ? f : f.withMaxGap(g);
    }

    /** Packed (x, z, rotation) key for the `tried` set: origin.y is constant within one search. */
    static long triedKey(int x, int z, Rotation rot) {
        return ((long) (x & 0x3FFFFFF) << 28) | ((long) (z & 0x3FFFFFF) << 2) | rot.ordinal();
    }

    /** What {@link #fit} measured for a site that passed the hard requirements. */
    record Fit(double berth, double deep, double land, double dist, double cut, double sea, double flat, int digCells, int gap) {}

    /** Out-parameter: how dry the land side was when the only thing wrong was the land side. */
    static final class Miss { double land = -1; }

    /** A fitted site: its sort key (lower first), score, plan and berth centre for the connection check. */
    record Cand(double rank, double score, Plan plan, BlockPos berth, int tier) {}

    /**
     * Pick origin+rotation(+tier) on REAL terrain near the planned quay: berth >=90% open sea-level water at the tier's depth
     * (or, with slopedBasins, shallow enough to dig), land side >=LAND_MIN ground, footprint clear of every structure piece
     * except village streets. Tries the planned tier first, then smaller ones. With siteScoring the fitted candidates are ranked
     * by {@link SiteScoring} and only the best few distinct ones, scoring at least minScore, are put through the connection and
     * channel checks; otherwise by the older distance sum. With repairLadder a tier that found nothing retries its near misses
     * shifted up to 3 blocks inland before the next smaller tier is tried. Returns null if nothing fits.
     */
    static Plan findSite(PortSavedData.Pending p, BlockPos village, BlockPos anchor, List<BlockPos> centres, Snap snap, int[] why, Flags flags) {
        if (flags.cluster() && !snap.streets.isEmpty()) {
            // Q72 approaches 2 and 3: first look only at the shore beside the village's streets, close in; the wide search is the fallback
            List<BlockPos> tight = shoreNearStreets(snap, CLUSTER_CENTRES);
            if (!tight.isEmpty()) {
                int[] w2 = new int[WHY_N];
                Plan pl = findSiteIn(p, village, anchor, tight, TIGHT_R, snap, w2, flags.withMaxGap(Math.min(flags.maxGap(), CLUSTER_GAP)));
                if (pl != null) {
                    System.arraycopy(w2, 0, why, 0, WHY_N);
                    return new Plan(pl.id(), pl.origin(), pl.rot(), pl.why() + " [beside streets]", pl.score());
                }
            }
        }
        return findSiteIn(p, village, anchor, centres, SEARCH, snap, why, flags);
    }

    /** Q72: shore centres searched first, how many, how far around each, and the village gap allowed for them. */
    static final int CLUSTER_CENTRES = 8, TIGHT_R = 14, CLUSTER_GAP = 14, STREET_REACH = 22;
    /** Q72 approach 3 (integratedPort): sites clear of roads/bridges by this much, of other pieces (walls, mills, bridge pieces) by PIECE_INFRA. */
    static final int ROAD_INFRA = 10, PIECE_INFRA = 4;
    /** River quays go up to this tier: a T3 berth needs 5 blocks of water. */
    static final int QUAY_MAX_TIER = 2;

    /**
     * Shore cells (dry, with sea-level water on a 4-neighbour) within {@link #STREET_REACH} blocks of a village street piece, nearest first,
     * at least 10 apart, at most {@code n}. Pure on the snapshot.
     */
    static List<BlockPos> shoreNearStreets(Snap snap, int n) {
        java.util.Map<Long, Integer> best = new java.util.HashMap<>();
        for (BoundingBox b : snap.streets) {
            for (int x = b.minX() - STREET_REACH; x <= b.maxX() + STREET_REACH; x++)
                for (int z = b.minZ() - STREET_REACH; z <= b.maxZ() + STREET_REACH; z++) {
                    if (!snap.in(x, z) || snap.waterDepth(x, z) > 0) continue;
                    boolean shore = false;
                    for (int[] d : NEIGHBOURS) if (snap.waterDepth(x + d[0], z + d[1]) >= 1) { shore = true; break; }
                    if (!shore) continue;
                    int dx = Math.max(0, Math.max(b.minX() - x, x - b.maxX())), dz = Math.max(0, Math.max(b.minZ() - z, z - b.maxZ()));
                    int dist = Math.max(dx, dz);
                    if (dist <= STREET_REACH) best.merge(BlockPos.asLong(x, 0, z), dist, Math::min);
                }
        }
        List<java.util.Map.Entry<Long, Integer>> all = new ArrayList<>(best.entrySet());
        all.sort((a, b) -> a.getValue() != b.getValue().intValue() ? Integer.compare(a.getValue(), b.getValue()) : Long.compare(a.getKey(), b.getKey()));
        List<BlockPos> out = new ArrayList<>();
        for (var e : all) {
            BlockPos c = BlockPos.of(e.getKey());
            if (out.stream().anyMatch(o -> Math.abs(o.getX() - c.getX()) < 10 && Math.abs(o.getZ() - c.getZ()) < 10)) continue;
            out.add(new BlockPos(c.getX(), snap.sea, c.getZ()));
            if (out.size() >= n) break;
        }
        return out;
    }

    /** What kind of water a port stands on (integratedPort). RIVER: under {@link #RIVER_MAX} blocks across; LAKE under {@link #LAKE_MAX}; else SEA. */
    enum WaterKind { RIVER, LAKE, SEA }
    static final int RIVER_MAX = 44, LAKE_MAX = 110, RUN_CAP = 160;

    /**
     * Water width across from the bank at the berth: from the shoreline (local z = shoreZ) out along +z over sea-level water to the first
     * land or road column, on three lines across the berth, the shortest taken. A line that leaves the snapshot counts as open sea.
     */
    static WaterKind classify(Snap snap, JsonObject sc, BlockPos origin, Rotation rot) {
        JsonObject bt = sc.getAsJsonObject("berth");
        int bx = bt.get("x").getAsInt(), bz = bt.get("z").getAsInt(), bw = bt.get("w").getAsInt(), bd = bt.get("d").getAsInt(), shoreZ = sc.get("shoreZ").getAsInt();
        int best = Integer.MAX_VALUE;
        for (int lx : new int[]{bx + bw / 2, bx + bw / 4, bx + 3 * bw / 4}) {
            int run = 0;
            boolean open = false;
            for (int k = 0; k < RUN_CAP; k++) {
                BlockPos w = StructureTemplate.transform(new BlockPos(lx, 0, bz + bd + k), Mirror.NONE, rot, BlockPos.ZERO).offset(origin);
                if (!snap.in(w.getX(), w.getZ())) { open = true; break; }
                if (snap.waterDepth(w.getX(), w.getZ()) < 1) break;
                run++;
            }
            best = Math.min(best, open ? RUN_CAP : run);
        }
        int width = (bz + bd - shoreZ) + best;
        return width < RIVER_MAX ? WaterKind.RIVER : width < LAKE_MAX ? WaterKind.LAKE : WaterKind.SEA;
    }

    static Plan findSiteIn(PortSavedData.Pending p, BlockPos village, BlockPos anchor, List<BlockPos> centres, int radius, Snap snap, int[] why, Flags flags) {
        int tier0 = p.structure().charAt(6) - '0';                // port_t3_desert
        String style = p.structure().substring(8);
        BlockPos q = p.quay();
        int sea = snap.sea;
        LongOpenHashSet wet = new LongOpenHashSet(), dry = new LongOpenHashSet();   // connectivity cache
        for (int t = tier0; t >= 1; t--)
        for (String fam : flags.infra() ? new String[]{"quay_t", "port_t"} : new String[]{"port_t"}) {
            if (fam.equals("quay_t") && t > QUAY_MAX_TIER) continue;
            final boolean quayFam = fam.equals("quay_t");
            String id = fam + t + "_" + style;
            JsonObject sc = sidecar(id);
            int sx = sc.getAsJsonArray("size").get(0).getAsInt(), shoreZ = sc.get("shoreZ").getAsInt();
            List<Cand> cands = new ArrayList<>();
            List<int[]> near = new ArrayList<>();       // {land*1000, origin x, origin z, rot} near misses for the repair ladder
            LongOpenHashSet tried = new LongOpenHashSet();
            for (BlockPos c0 : centres)
            for (Rotation rot : Rotation.values()) {
                BlockPos lp = StructureTemplate.transform(new BlockPos(sx / 2, 0, shoreZ), Mirror.NONE, rot, BlockPos.ZERO);
                for (int ox = -radius; ox <= radius; ox += 2) {
                    for (int oz = -radius; oz <= radius; oz += 2) {
                        if ((Math.abs(ox) > 28 || Math.abs(oz) > 28) && ((ox | oz) & 3) != 0) continue;   // coarser beyond 28
                        int oX = c0.getX() + ox - lp.getX(), oZ = c0.getZ() + oz - lp.getZ();
                        if (!tried.add(triedKey(oX, oZ, rot))) continue;
                        BlockPos origin = new BlockPos(oX, sea - 3, oZ);
                        Miss miss = new Miss();
                        Fit f = fit(snap, sc, origin, rot, t, village, why, flags, miss);
                        if (f == null) {
                            if (flags.ladder() && miss.land >= NEAR_MISS_LAND) near.add(new int[]{(int) Math.round(miss.land * 1000), oX, oZ, rot.ordinal()});
                            continue;
                        }
                        if (flags.infra() && !kindOk(classify(snap, sc, origin, rot), quayFam, t)) continue;
                        double moved = Math.hypot(c0.getX() + ox - q.getX(), c0.getZ() + oz - q.getZ());
                        cands.add(cand(id, sc, origin, rot, t, f, moved, Math.hypot(ox, oz), flags, why));
                    }
                }
            }
            Plan plan = firstPassing(cands, sc, snap, anchor, wet, dry, why, flags);
            if (plan == null && flags.ladder() && !near.isEmpty()) {
                near.sort((x, y) -> Integer.compare(y[0], x[0]));
                List<Cand> rescued = new ArrayList<>();
                for (int[] n : near.subList(0, Math.min(near.size(), NEAR_MISS_MAX))) {
                    Rotation rot = Rotation.values()[n[3]];
                    BlockPos inland = StructureTemplate.transform(new BlockPos(0, 0, -1), Mirror.NONE, rot, BlockPos.ZERO);
                    int[] scratch = new int[WHY_N];   // the shifted probes must not inflate the main tally
                    RepairLadder.Outcome<Cand> o = RepairLadder.shiftInland(t, RepairLadder.MAX_SHIFT, (tt, s) -> {
                        BlockPos origin = new BlockPos(n[1] + inland.getX() * s, sea - 3, n[2] + inland.getZ() * s);
                        Fit f = fit(snap, sc, origin, rot, tt, village, scratch, flags, new Miss());
                        if (f == null) return null;
                        if (flags.infra() && !kindOk(classify(snap, sc, origin, rot), quayFam, tt)) return null;
                        Cand c = cand(id, sc, origin, rot, tt, f, Math.hypot(origin.getX() - q.getX(), origin.getZ() - q.getZ()), Double.MAX_VALUE, flags, scratch);
                        return new Cand(c.rank(), c.score(), new Plan(c.plan().id(), c.plan().origin(), c.plan().rot(),
                                c.plan().why() + " repaired: shifted " + s + " inland", c.score()), c.berth(), tt);
                    });
                    if (o == null) why[9]++; else rescued.add(o.fit());
                }
                plan = firstPassing(rescued, sc, snap, anchor, wet, dry, why, flags);
                if (plan != null) why[8]++;
            }
            if (plan != null) return plan;
        }
        return null;
    }

    /** integratedPort: a river quay only on a river; elsewhere a dock head, at most T2 on a lake or bay. */
    static boolean kindOk(WaterKind k, boolean quay, int tier) {
        return quay == (k == WaterKind.RIVER) && !(k == WaterKind.LAKE && tier > 2);
    }

    /** -Dports.harbourCompare=true: also run every site search the older way and log both results (COMPARE lines). Test only. */
    static final boolean COMPARE = Boolean.getBoolean("ports.harbourCompare");

    static String describe(Plan p, int[] why) {
        if (p == null) return String.format("NONE (scored %d, checked %d, under-min %d, no-connection %d, channel %d, berth<90%% %d, land<50%% %d, overlap %d)",
                why[10], why[11], why[7], why[5], why[6], why[1], why[2], why[0]);
        return String.format("%s at %s rot=%s score=%.2f [%s]%s", p.id(), p.origin().toShortString(), p.rot(), p.score(), p.why(),
                why[8] > 0 ? " REPAIRED" : "");
    }

    /** Score and sort-key a fitted site. The legacy key is the old distance sum; the scored key is -score. */
    static Cand cand(String id, JsonObject sc, BlockPos origin, Rotation rot, int tier, Fit f, double moved, double shiftDist, Flags flags, int[] why) {
        JsonObject bt = sc.getAsJsonObject("berth");
        double movedMin = Math.min(moved, shiftDist);
        SiteScoring.Terms terms = new SiteScoring.Terms(f.land(), f.sea(), f.deep(), f.flat(), f.cut(), movedMin, SEARCH);
        double score = terms.score() * (flags.village() ? (flags.integrate() ? SiteGuard.nearCore(f.gap(), flags.maxGap()) : SiteGuard.nearVillage(f.gap(), flags.maxGap())) : 1);
        if (flags.village() && f.flat() < SiteGuard.MIN_FLAT) score = 0;   // rugged ground: the grade cannot hide it, so no port rather than a bad one
        double legacy = movedMin + 0.15 * f.dist() + 40 * (2 - f.berth() - f.land()) + 4 * f.cut();
        BlockPos bc = StructureTemplate.transform(new BlockPos(bt.get("x").getAsInt() + bt.get("w").getAsInt() / 2, 0,
                bt.get("z").getAsInt() + bt.get("d").getAsInt() / 2), Mirror.NONE, rot, BlockPos.ZERO).offset(origin);
        why[10]++;
        String text = String.format("gap %s berth %d%% land %d%% moved %d score %.2f (%s)%s", f.gap() == Integer.MAX_VALUE ? "-" : String.valueOf(f.gap()), Math.round(f.berth() * 100), Math.round(f.land() * 100),
                Math.round(moved), score, terms, f.digCells() > 0 ? " dig " + f.digCells() + " berth cells" : "");
        return new Cand(flags.scoring() ? -score : legacy, score, new Plan(id, origin, rot, text, score), bc, tier);
    }

    /**
     * Walk the candidates best first through the connection and channel checks; the first that passes wins. With siteScoring: stop
     * below minScore, check at most {@code candidates} distinct sites (a site next to one already refused is skipped).
     */
    static Plan firstPassing(List<Cand> cands, JsonObject sc, Snap snap, BlockPos anchor, LongOpenHashSet wet, LongOpenHashSet dry, int[] why, Flags flags) {
        cands.sort((x, y) -> Double.compare(x.rank(), y.rank()));
        List<BlockPos> refused = new ArrayList<>();
        int checked = 0;
        for (int i = 0; i < cands.size(); i++) {
            Cand c = cands.get(i);
            if (flags.scoring()) {
                if (c.score() < flags.minScore()) { why[7] += cands.size() - i; break; }
                final BlockPos o = c.plan().origin();
                if (refused.stream().anyMatch(r -> Math.abs(r.getX() - o.getX()) < DISTINCT && Math.abs(r.getZ() - o.getZ()) < DISTINCT)) continue;
                if (checked >= flags.candidates()) break;
            }
            checked++;
            why[11]++;
            if (!connected(snap, c.berth(), anchor, wet, dry)) { why[5]++; refused.add(c.plan().origin()); continue; }
            if (flags.village() && !snap.streets.isEmpty() && !landLinked(snap, sc, c.plan().origin(), c.plan().rot())) { why[14]++; refused.add(c.plan().origin()); continue; }
            if (CHANNEL_GUARD_ENABLED) {
                List<ChannelGuard.Box> fp = List.of(footprint(sc, c.plan().origin(), c.plan().rot()));
                ChannelGuard.Verdict v = ChannelGuard.check(snap::waterDepth, fp, CHANNEL_STEP, CHANNEL_MARGIN, 2);
                if (!v.blocks() && ROWBOAT_GUARD_ENABLED) v = ChannelGuard.check(snap::waterDepth, fp, 1, CHANNEL_MARGIN, 1, 1);
                if (v.blocks()) { why[6]++; refused.add(c.plan().origin()); continue; }
            }
            return c.plan();
        }
        return null;
    }

    /**
     * Is the berth's water the same water body the route sails on? 2D flood fill over sea-level surface water from the berth
     * centre: true if it reaches the route's water anchor, or grows past BIG_WATER columns (open sea / big lake). Stops a port
     * landing in a pond, a flooded pit or a puddle next to the village. Columns outside the snapshot count as unloaded.
     */
    /**
     * villageBound: is there dry land from the port's inland edge to a village street piece (no water or building in between)?
     * 4-neighbour flood over the snapshot's dry columns from the inland end of the land head, at most {@link #LINK_STEPS} steps of walking.
     */
    /** Longest walk (blocks) from the port to a village street that still counts as connected. */
    static final int LINK_STEPS = 90;
    static boolean landLinked(Snap snap, JsonObject sc, BlockPos origin, Rotation rot) {
        int sx = sc.getAsJsonArray("size").get(0).getAsInt();
        BlockPos e = StructureTemplate.transform(new BlockPos(sx / 2, 0, -1), Mirror.NONE, rot, BlockPos.ZERO).offset(origin.getX(), 0, origin.getZ());
        LongOpenHashSet seen = new LongOpenHashSet();
        ArrayDeque<int[]> q = new ArrayDeque<>();
        q.add(new int[]{e.getX(), e.getZ(), 0});
        seen.add(ChunkPos.asLong(e.getX(), e.getZ()));
        int cells = 0;
        while (!q.isEmpty() && cells++ < 30000) {
            int[] c = q.poll();
            for (BoundingBox st : snap.streets) if (c[0] >= st.minX() && c[0] <= st.maxX() && c[1] >= st.minZ() && c[1] <= st.maxZ()) return true;
            if (c[2] >= LINK_STEPS) continue;
            for (int[] d : NEIGHBOURS) {
                int nx = c[0] + d[0], nz = c[1] + d[1];
                if (!snap.in(nx, nz)) continue;
                if (!seen.add(ChunkPos.asLong(nx, nz))) continue;
                int i = snap.idx(nx, nz);
                if (snap.water.get(i) || snap.of[i] - 1 < snap.sea - 1) continue;      // water (or a drowned column)
                boolean wall = false;
                for (BoundingBox b : snap.blocked) if (nx >= b.minX() && nx <= b.maxX() && nz >= b.minZ() && nz <= b.maxZ()) { wall = true; break; }
                if (!wall) q.add(new int[]{nx, nz, c[2] + 1});
            }
        }
        return false;
    }

    static final int BIG_WATER = 6000;
    private static final int[][] NEIGHBOURS = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
    static boolean connected(Snap snap, BlockPos from, BlockPos anchor, LongOpenHashSet wet, LongOpenHashSet dry) {
        long k0 = ChunkPos.asLong(from.getX(), from.getZ());
        if (wet.contains(k0)) return true;
        if (dry.contains(k0) || snap.waterDepth(from.getX(), from.getZ()) < 1) return false;
        LongOpenHashSet seen = new LongOpenHashSet();
        ArrayDeque<long[]> q = new ArrayDeque<>();
        q.add(new long[]{from.getX(), from.getZ()}); seen.add(k0);
        boolean ok = false;
        while (!q.isEmpty()) {
            long[] c = q.poll();
            if (Math.abs(c[0] - anchor.getX()) <= 3 && Math.abs(c[1] - anchor.getZ()) <= 3 || seen.size() > BIG_WATER) { ok = true; break; }
            for (int[] d : NEIGHBOURS) {
                long nx = c[0] + d[0], nz = c[1] + d[1], k = ChunkPos.asLong((int) nx, (int) nz);
                if (wet.contains(k)) { ok = true; break; }
                if (seen.contains(k) || Math.abs(nx - from.getX()) > 192 || Math.abs(nz - from.getZ()) > 192) continue;
                if (!snap.in((int) nx, (int) nz)) continue;
                if (snap.waterDepth((int) nx, (int) nz) < 1) continue;
                seen.add(k); q.add(new long[]{nx, nz});
            }
            if (ok) break;
        }
        (ok ? wet : dry).addAll(seen);
        return ok;
    }

    /**
     * CHANNEL_GUARD_ENABLED (flag, default ON): a port whose template would close off a ship channel (T2/T3 corridor, and T1 below,
     * {@link ChannelGuard}) is not placed there; the next candidate is tried. Real-terrain snapshot, 2-block grid; water
     * outside the snapshot reads as land, so the guard can only miss a channel there, never invent one.
     */
    static final boolean CHANNEL_GUARD_ENABLED = Boolean.parseBoolean(System.getProperty("ports.channelGuard", "true"));
    static final int CHANNEL_STEP = 2, CHANNEL_MARGIN = 48;

    /**
     * ROWBOAT_GUARD_ENABLED (flag, default ON, Conner H3 B 2026-12-05): also keep T1 (rowboat) lanes open, 3 wide x 1
     * deep, checked on a 1-block grid (a 3-block lane is below the 2-block grid). {@code -Dports.rowboatGuard=false}.
     */
    static final boolean ROWBOAT_GUARD_ENABLED = Boolean.parseBoolean(System.getProperty("ports.rowboatGuard", "true"));

    /** The template's whole x/z box at origin + rotation (pier, quay and berth: conservative). */
    static ChannelGuard.Box footprint(JsonObject sc, BlockPos origin, Rotation rot) {
        JsonArray size = sc.getAsJsonArray("size");
        BlockPos a = StructureTemplate.transform(BlockPos.ZERO, Mirror.NONE, rot, BlockPos.ZERO).offset(origin);
        BlockPos b = StructureTemplate.transform(new BlockPos(size.get(0).getAsInt() - 1, 0, size.get(2).getAsInt() - 1), Mirror.NONE, rot,
                BlockPos.ZERO).offset(origin);
        return new ChannelGuard.Box(Math.min(a.getX(), b.getX()), Math.min(a.getZ(), b.getZ()), Math.max(a.getX(), b.getX()),
                Math.max(a.getZ(), b.getZ()));
    }

    /**
     * Measure a site on the snapshot, or null if it fails a hard requirement (overlap, berth under 90%, land under LAND_MIN).
     * Besides the old ratios it measures what the site score needs: water in front of the berth, how level the land side is.
     * With slopedBasins a berth cell that is natural sea only up to 3 blocks too shallow counts as good (it will be dug).
     * {@code miss.land} is set when the land side alone was short, for the repair ladder.
     */
    static Fit fit(Snap snap, JsonObject sc, BlockPos origin, Rotation rot, int tier, BlockPos village, int[] why, Flags flags, Miss miss) {
        int sea = snap.sea;
        JsonArray size = sc.getAsJsonArray("size");
        int sx = size.get(0).getAsInt(), sz = size.get(2).getAsInt(), shoreZ = sc.get("shoreZ").getAsInt();
        BlockPos a = StructureTemplate.transform(BlockPos.ZERO, Mirror.NONE, rot, BlockPos.ZERO).offset(origin);
        BlockPos b = StructureTemplate.transform(new BlockPos(sx - 1, 0, sz - 1), Mirror.NONE, rot, BlockPos.ZERO).offset(origin);
        int x0 = Math.min(a.getX(), b.getX()) - 1, x1 = Math.max(a.getX(), b.getX()) + 1;
        int z0 = Math.min(a.getZ(), b.getZ()) - 1, z1 = Math.max(a.getZ(), b.getZ()) + 1;
        int pm = flags.infra() ? PIECE_INFRA : flags.village() ? SiteGuard.PIECE_MARGIN : 1;
        for (BoundingBox bb : snap.blocked) if (bb.intersects(x0 - pm + 1, z0 - pm + 1, x1 + pm - 1, z1 + pm - 1)) { why[0]++; return null; }
        int gap = Integer.MAX_VALUE;
        if (flags.village()) {
            int rm = flags.infra() ? ROAD_INFRA : SiteGuard.ROAD_MARGIN;
            if (snap.roads != null && snap.roads.in(x0 - rm, z0 - rm, x1 + rm, z1 + rm) > 0) { why[12]++; return null; }
            if (!snap.village.isEmpty()) {
                // the land head's own rectangle, not the whole template (the pier runs out over the water)
                BlockPos la = StructureTemplate.transform(BlockPos.ZERO, Mirror.NONE, rot, BlockPos.ZERO).offset(origin);
                BlockPos lb = StructureTemplate.transform(new BlockPos(sx - 1, 0, shoreZ - 1), Mirror.NONE, rot, BlockPos.ZERO).offset(origin);
                gap = SiteGuard.gap(snap.village, Math.min(la.getX(), lb.getX()), Math.min(la.getZ(), lb.getZ()),
                        Math.max(la.getX(), lb.getX()), Math.max(la.getZ(), lb.getZ()));
                if (gap > flags.maxGap()) { why[13]++; return null; }
            }
        }
        JsonObject bt = sc.getAsJsonObject("berth");
        int bx = bt.get("x").getAsInt(), bz = bt.get("z").getAsInt(), bw = bt.get("w").getAsInt(), bd = bt.get("d").getAsInt();
        int need = WaterSolver.TIER[tier][1], bOk = 0, bDeep = 0, bN = 0, dig = 0, wetN = 0, frontN = 0;
        for (int i = 0; i < bw; i += 3) for (int k = 0; k < bd; k += 3) {
            BlockPos w = StructureTemplate.transform(new BlockPos(bx + i, 0, bz + k), Mirror.NONE, rot, BlockPos.ZERO).offset(origin);
            int depth = snap.waterDepth(w.getX(), w.getZ());
            bN++;
            if (depth >= 1) wetN++;
            if (depth >= need) { bOk++; bDeep++; }
            else if (flags.basins() && BerthBasin.diggable(depth, need)) { bOk++; dig++; }
        }
        // the water in front of the berth: a lane as wide as the berth, 12 blocks out to sea
        for (int i = 0; i < bw; i += 3) for (int k = bd; k < bd + 12; k += 3) {
            BlockPos w = StructureTemplate.transform(new BlockPos(bx + i, 0, bz + k), Mirror.NONE, rot, BlockPos.ZERO).offset(origin);
            frontN++;
            if (snap.waterDepth(w.getX(), w.getZ()) >= 1) wetN++;
        }
        double berth = bN == 0 ? 0 : bOk / (double) bN;
        double deep = bN == 0 ? 0 : bDeep / (double) bN;
        double seaFront = bN + frontN == 0 ? 0 : wetN / (double) (bN + frontN);
        why[3] = Math.max(why[3], (int) Math.round(berth * 100));
        if (berth < 0.9) { why[1]++; return null; }
        int lOk = 0, lN = 0, gw = (sx + 2) / 3, gd = (shoreZ + 1) / 2;
        int[] heights = new int[gw * gd];
        double cx = 0, cz = 0, excess = 0;
        for (int i = 0; i < sx; i += 3) for (int k = 0; k < shoreZ; k += 2) {
            BlockPos w = StructureTemplate.transform(new BlockPos(i, 0, k), Mirror.NONE, rot, BlockPos.ZERO).offset(origin);
            lN++; cx += w.getX(); cz += w.getZ();
            int hi = (k / 2) * gw + i / 3;
            heights[hi] = sea - 1;
            if (!snap.in(w.getX(), w.getZ())) continue;   // never happens: the box covers every footprint
            int idx = snap.idx(w.getX(), w.getZ());
            int top = snap.of[idx] - 1;
            boolean dry = snap.ws[idx] - 1 == top;
            if (dry) heights[hi] = top;
            // real shores rise (dunes, banks): accept ground up to LAND_MAX above sea, terraform() cuts it down to deck level
            if (dry && top >= sea - 3 && top <= sea + LAND_MAX) { lOk++; excess += Math.max(0, top - sea); }
        }
        double land = lN == 0 ? 1 : lOk / (double) lN;
        why[4] = Math.max(why[4], (int) Math.round(land * 100));
        if (land < LAND_MIN) { why[2]++; miss.land = land; return null; }
        double dist = lN == 0 ? 0 : Math.hypot(cx / lN - village.getX(), cz / lN - village.getZ());
        return new Fit(berth, deep, land, dist, lOk == 0 ? 0 : excess / lOk, seaFront, SiteScoring.flatness(heights, gw, gd), dig, gap);
    }

    // run totals for the on/off comparison (log lines HARBOUR-STATS); not saved
    static final java.util.concurrent.atomic.AtomicInteger STAT_PLACED = new java.util.concurrent.atomic.AtomicInteger(),
            STAT_DROPPED = new java.util.concurrent.atomic.AtomicInteger();
    /** Drops where a road/bridge overlap or no waterfront near the village was among the reasons (villageBound). */
    static final java.util.concurrent.atomic.AtomicInteger STAT_ORPHAN = new java.util.concurrent.atomic.AtomicInteger(), STAT_PATHS = new java.util.concurrent.atomic.AtomicInteger();
    static final java.util.concurrent.atomic.DoubleAdder STAT_SCORE_SUM = new java.util.concurrent.atomic.DoubleAdder();
    static String meanScore() {
        int n = STAT_PLACED.get();
        return n == 0 ? "-" : String.format("%.3f", STAT_SCORE_SUM.sum() / n);
    }

    static final int DECK = 4;   // template deck layer (origin.y + 4 = sea + 1)

    /**
     * Land side of the footprint (local z < shoreZ). before=true: cut natural terrain above the deck so rooms are not
     * buried. before=false: fill anything hollow under the land side down to the ground with the template's own bottom
     * block, so nothing floats. Returns blocks changed.
     */
    static int terraform(ServerLevel level, JsonObject sc, BlockPos origin, Rotation rot, boolean before) {
        JsonArray size = sc.getAsJsonArray("size");
        int sx = size.get(0).getAsInt(), sy = size.get(1).getAsInt(), shoreZ = sc.get("shoreZ").getAsInt(), n = 0;
        for (int i = 0; i < sx; i++) for (int k = 0; k < shoreZ; k++) {
            BlockPos c = StructureTemplate.transform(new BlockPos(i, 0, k), Mirror.NONE, rot, BlockPos.ZERO).offset(origin);
            if (before) {
                for (int y = origin.getY() + DECK + 1; y <= origin.getY() + sy + 8; y++) {
                    BlockPos bp = new BlockPos(c.getX(), y, c.getZ());
                    BlockState st = level.getBlockState(bp);
                    if (!st.isAir() && natural(st)) { level.setBlock(bp, Blocks.AIR.defaultBlockState(), 2); n++; }
                }
            } else {
                BlockState base = level.getBlockState(c);
                if (base.isAir() || !base.isCollisionShapeFullBlock(level, c)) base = Blocks.COBBLESTONE.defaultBlockState();
                for (int y = origin.getY() - 1; y > origin.getY() - 16; y--) {
                    BlockPos bp = new BlockPos(c.getX(), y, c.getZ());
                    BlockState st = level.getBlockState(bp);
                    if (st.isAir() || st.getFluidState().is(FluidTags.WATER) || st.canBeReplaced()) { level.setBlock(bp, base, 2); n++; }
                    else break;
                }
            }
        }
        return n;
    }

    static final int SKIRT = 3;   // blocks of graded bank tapered around the land-head footprint (2..4 reads as natural grading)

    /** Top of the natural ground column (ignores water + foliage), i.e. the highest motion-blocking block. */
    static int groundTop(ServerLevel level, int x, int z) {
        return level.getHeight(Heightmap.Types.OCEAN_FLOOR, x, z) - 1;
    }

    /** The block at (x,y,z) if it is a full, non-fluid, natural solid we may copy as fill material; else null. */
    static BlockState solidNatural(ServerLevel level, int x, int y, int z) {
        BlockPos p = new BlockPos(x, y, z);
        BlockState st = level.getBlockState(p);
        if (!st.isAir() && st.getFluidState().isEmpty() && natural(st) && st.isCollisionShapeFullBlock(level, p)) return st;
        return null;
    }

    /**
     * Blend/taper a {@link #SKIRT}-wide ring of natural terrain around the land-head footprint so the dock reads as cut
     * INTO the bank, not a vertical scar. For each ring column the target surface is interpolated between the deck level
     * (at the footprint edge) and the untouched natural height (at the ring's outer edge): terrain ABOVE the taper is
     * carved to air, terrain BELOW it is filled with that column's OWN natural material (subsurface body + surface cap)
     * so a high shore steps down to the deck and a low/beach shore fills up to it. Land side only (local z < shoreZ);
     * the ring never extends over the berth water, so pilings/deck over water are untouched. General across all tiers:
     * it works off the structure's own footprint (sx x shoreZ) + SKIRT, so T1 pier, T2 dockyard and T3 harbour all grade
     * the SAME small ring (e.g. T3 is a 42x8 land head -> a ~48x11 graded ring, NOT the 42x73 whole structure). Returns
     * blocks changed.
     */
    static int skirt(ServerLevel level, JsonObject sc, BlockPos origin, Rotation rot) {
        int sx = sc.getAsJsonArray("size").get(0).getAsInt();
        int shoreZ = sc.get("shoreZ").getAsInt();
        int deckTop = origin.getY() + DECK;   // walkable land-head surface the bank must meet (= sea + 1)
        int n = 0;
        for (int i = -SKIRT; i < sx + SKIRT; i++) {
            for (int k = -SKIRT; k < shoreZ; k++) {
                boolean core = i >= 0 && i < sx && k >= 0;   // the footprint itself is handled by terraform()
                if (core) continue;
                int di = i < 0 ? -i : (i >= sx ? i - (sx - 1) : 0);
                int dk = k < 0 ? -k : 0;                      // k in [0,shoreZ) alongside the port is dk=0 (full taper)
                int r = Math.max(di, dk);                     // Chebyshev distance to the core rectangle (1..SKIRT)
                if (r < 1 || r > SKIRT) continue;
                BlockPos c = StructureTemplate.transform(new BlockPos(i, 0, k), Mirror.NONE, rot, BlockPos.ZERO)
                        .offset(origin.getX(), 0, origin.getZ());
                int gx = c.getX(), gz = c.getZ();
                int natTop = groundTop(level, gx, gz);
                // sample the column's own material BEFORE touching it
                BlockState cap = solidNatural(level, gx, natTop, gz);
                BlockState sub = solidNatural(level, gx, natTop - 1, gz);
                BlockState fill = sub != null ? sub : (cap != null ? cap : Blocks.COBBLESTONE.defaultBlockState());
                if (cap == null) cap = fill;
                // target surface: edge -> deckTop, outer ring -> natural; nearer the port is nearer the deck
                int target = deckTop + (int) Math.round((natTop - deckTop) * (r / (double) (SKIRT + 1)));
                if (target < deckTop) target = deckTop;
                // carve natural terrain standing above the taper
                for (int y = natTop; y > target; y--) {
                    BlockPos bp = new BlockPos(gx, y, gz);
                    BlockState st = level.getBlockState(bp);
                    if (!st.isAir() && natural(st)) { level.setBlock(bp, Blocks.AIR.defaultBlockState(), 2); n++; }
                }
                // fill up to the taper (surface cap on the very top) where the bank sits below it
                for (int y = natTop + 1; y <= target; y++) {
                    BlockPos bp = new BlockPos(gx, y, gz);
                    BlockState st = level.getBlockState(bp);
                    if (st.isAir() || st.getFluidState().is(FluidTags.WATER) || st.canBeReplaced()) {
                        level.setBlock(bp, y == target ? cap : fill, 2);
                        n++;
                    }
                }
            }
        }
        return n;
    }

    /** A chunk that is already loaded and full: new harbour writes never touch (or load) any other. */
    static boolean loaded(ServerLevel level, int x, int z) {
        return level.getChunkSource().getChunkNow(x >> 4, z >> 4) != null;
    }

    /**
     * Terraced apron (terracedPads): replaces {@link #skirt}. Rings 1..n around the land head step ONE block per ring from deck
     * level toward the natural ground ({@link PadGround#apronTarget}, 2 to 4 rings). Terrain above a ring's surface is cut, a
     * bank below it is built up with that column's own natural material, or, where it has none (water, beach), ground matched to
     * the biome ({@link PadGround#forBiome}) rather than cobblestone. Deep water (floor 5+ below deck) is left alone. Writes
     * only into chunks already loaded for the site. Returns blocks changed.
     */
    static int apron(ServerLevel level, JsonObject sc, BlockPos origin, Rotation rot) {
        int sx = sc.getAsJsonArray("size").get(0).getAsInt();
        int shoreZ = sc.get("shoreZ").getAsInt();
        int deckTop = origin.getY() + DECK;
        int reach = PadGround.MAX_RINGS, n = 0;
        for (int i = -reach; i < sx + reach; i++) {
            for (int k = -reach; k < shoreZ; k++) {
                if (i >= 0 && i < sx && k >= 0) continue;   // the footprint itself is handled by terraform()
                int di = i < 0 ? -i : (i >= sx ? i - (sx - 1) : 0);
                int dk = k < 0 ? -k : 0;
                int r = Math.max(di, dk);
                if (r < 1 || r > reach) continue;
                BlockPos c = StructureTemplate.transform(new BlockPos(i, 0, k), Mirror.NONE, rot, BlockPos.ZERO)
                        .offset(origin.getX(), 0, origin.getZ());
                int gx = c.getX(), gz = c.getZ();
                if (!loaded(level, gx, gz)) continue;
                int natTop = groundTop(level, gx, gz);
                if (natTop < deckTop - 5 || r > PadGround.rings(deckTop, natTop)) continue;
                BlockState cap = solidNatural(level, gx, natTop, gz);
                BlockState sub = solidNatural(level, gx, natTop - 1, gz);
                if (cap == null && sub == null) {
                    String path = level.getBiome(new BlockPos(gx, natTop, gz)).unwrapKey().map(kk -> kk.location().getPath()).orElse("plains");
                    PadGround.Ground g = PadGround.forBiome(path);
                    cap = BuiltInRegistries.BLOCK.get(ResourceLocation.parse(g.cap())).defaultBlockState();
                    sub = BuiltInRegistries.BLOCK.get(ResourceLocation.parse(g.fill())).defaultBlockState();
                }
                BlockState fill = sub != null ? sub : cap;
                if (cap == null) cap = fill;
                int target = Math.max(PadGround.apronTarget(deckTop, natTop, r), sea(level) - 1);
                for (int y = natTop; y > target; y--) {
                    BlockPos bp = new BlockPos(gx, y, gz);
                    BlockState st = level.getBlockState(bp);
                    if (!st.isAir() && natural(st)) { level.setBlock(bp, Blocks.AIR.defaultBlockState(), 2); n++; }
                }
                for (int y = natTop + 1; y <= target; y++) {
                    BlockPos bp = new BlockPos(gx, y, gz);
                    BlockState st = level.getBlockState(bp);
                    if (st.isAir() || st.getFluidState().is(FluidTags.WATER) || st.canBeReplaced()) {
                        level.setBlock(bp, y == target ? cap : fill, 2);
                        n++;
                    }
                }
            }
        }
        return n;
    }

    private static int sea(ServerLevel level) { return level.getSeaLevel(); }

    /** Natural ground (what the grade copies and builds with): never plants, leaves, logs, snow cover or anything a village built. */
    static boolean terrain(BlockState st) {
        return st.is(net.minecraft.tags.BlockTags.DIRT) || st.is(net.minecraft.tags.BlockTags.SAND)
                || st.is(net.minecraft.tags.BlockTags.BASE_STONE_OVERWORLD) || st.is(net.minecraft.tags.BlockTags.TERRACOTTA)
                || st.is(Blocks.SANDSTONE) || st.is(Blocks.RED_SANDSTONE) || st.is(Blocks.GRAVEL) || st.is(Blocks.CLAY)
                || st.is(Blocks.SNOW_BLOCK) || st.is(Blocks.PACKED_ICE) || st.is(Blocks.ICE) || st.is(Blocks.PACKED_MUD);
    }

    /**
     * Top of the real ground in a column: the first {@link #terrain} block going down from the world surface, so tree canopies,
     * vines and plants (which the OCEAN_FLOOR heightmap counts as ground) are skipped. Water columns give the seabed. Returns
     * Integer.MIN_VALUE if nothing is found within 96 blocks.
     */
    static int realTop(ServerLevel level, int x, int z) {
        BlockPos.MutableBlockPos mp = new BlockPos.MutableBlockPos();
        int top = level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z) - 1, min = Math.max(level.getMinBuildHeight(), top - 96);
        for (int y = top; y >= min; y--) if (terrain(level.getBlockState(mp.set(x, y, z)))) return y;
        return Integer.MIN_VALUE;
    }

    /** The surface block a column wears on dry ground: its own grass / sand / red sand / podzol / mud / snow / coarse dirt, else null. */
    static BlockState ownCap(BlockState st) {
        if (st.is(Blocks.GRASS_BLOCK) || st.is(Blocks.SAND) || st.is(Blocks.RED_SAND) || st.is(Blocks.PODZOL) || st.is(Blocks.MUD)
                || st.is(Blocks.SNOW_BLOCK) || st.is(Blocks.COARSE_DIRT) || st.is(Blocks.MYCELIUM)) return st;
        return null;
    }

    /** The ground the village around the pad stands on: its most common dry surface block within the grade's reach. Biome fallback. */
    static BlockState landCap(ServerLevel level, JsonObject sc, BlockPos origin, Rotation rot) {
        int sx = sc.getAsJsonArray("size").get(0).getAsInt(), shoreZ = sc.get("shoreZ").getAsInt(), sea = level.getSeaLevel();
        Map<BlockState, Integer> count = new java.util.HashMap<>();
        int R = PadBlend.REACH + 2;
        for (int i = -R; i < sx + R; i += 2) for (int k = -R; k < shoreZ + R; k += 2) {
            BlockPos c = StructureTemplate.transform(new BlockPos(i, 0, k), Mirror.NONE, rot, BlockPos.ZERO).offset(origin.getX(), 0, origin.getZ());
            if (!loaded(level, c.getX(), c.getZ())) continue;
            int y = realTop(level, c.getX(), c.getZ());
            if (y == Integer.MIN_VALUE || y < sea - 1) continue;
            BlockState cap = ownCap(level.getBlockState(new BlockPos(c.getX(), y, c.getZ())));
            if (cap != null) count.merge(cap, 1, Integer::sum);
        }
        BlockState best = count.entrySet().stream().max(Map.Entry.comparingByValue()).map(Map.Entry::getKey).orElse(null);
        if (best != null) return best;
        BlockPos mid = StructureTemplate.transform(new BlockPos(sx / 2, 0, -2), Mirror.NONE, rot, BlockPos.ZERO).offset(origin.getX(), sea, origin.getZ());
        String path = level.getBiome(mid).unwrapKey().map(kk -> kk.location().getPath()).orElse("plains");
        return BuiltInRegistries.BLOCK.get(ResourceLocation.parse(PadGround.forBiome(path).cap())).defaultBlockState();
    }

    static BlockState fillUnder(BlockState cap) {
        return BuiltInRegistries.BLOCK.get(ResourceLocation.parse(PadBlend.fillFor(BuiltInRegistries.BLOCK.getKey(cap.getBlock()).toString()))).defaultBlockState();
    }

    /**
     * Natural-grade pad (villageBound, replaces {@link #apron}). Every column within {@link PadBlend#REACH} rings of the land head
     * (sides and inland end; not the pier) is set to its natural ground clamped to one block per ring from the deck
     * ({@link PadBlend#target}): higher ground is cut back along the slope, lower ground built up along it, so no step is taller than
     * a block. Ground is the real ground (trees and plants skipped), built with the column's own grass / sand / mud on top over the
     * village's filler (dirt, sand), never cobblestone or stone, and never over a structure piece ({@code avoid}) or an unloaded
     * chunk. Deep water (floor {@link PadBlend#MAX_BUILD}+ below the sea) is not built into. Returns blocks changed.
     */
    static int blendPad(ServerLevel level, JsonObject sc, BlockPos origin, Rotation rot, List<BoundingBox> avoid) {
        int sx = sc.getAsJsonArray("size").get(0).getAsInt();
        int shoreZ = sc.get("shoreZ").getAsInt();
        int deckTop = origin.getY() + DECK, sea = sea(level), R = PadBlend.REACH, n = 0;
        BlockState land = landCap(level, sc, origin, rot);
        BlockState air = Blocks.AIR.defaultBlockState();
        BlockPos.MutableBlockPos mp = new BlockPos.MutableBlockPos();
        for (int i = -R; i < sx + R; i++) {
            for (int k = -R; k < shoreZ + R; k++) {
                if (i >= 0 && i < sx && k >= 0) continue;   // land head (terraform) and the pier over the water
                int di = i < 0 ? -i : (i >= sx ? i - (sx - 1) : 0);
                int dk = k < 0 ? -k : (k >= shoreZ ? k - (shoreZ - 1) : 0);
                int r = Math.max(di, dk);
                if (r < 1 || r > R) continue;
                BlockPos c = StructureTemplate.transform(new BlockPos(i, 0, k), Mirror.NONE, rot, BlockPos.ZERO).offset(origin.getX(), 0, origin.getZ());
                int gx = c.getX(), gz = c.getZ();
                if (!loaded(level, gx, gz) || inAny(avoid, gx, gz)) continue;
                int nat = realTop(level, gx, gz);
                if (nat == Integer.MIN_VALUE) continue;
                int target = PadBlend.target(deckTop, nat, r);
                if (target == nat) continue;
                BlockState old = level.getBlockState(mp.set(gx, nat, gz));
                if (target < nat) {
                    // cut back: everything natural above the slope goes (trees and plants too), the slope surface wears the village ground
                    int top = level.getHeight(Heightmap.Types.WORLD_SURFACE, gx, gz) - 1;
                    for (int y = top; y > target; y--) {
                        BlockState st = level.getBlockState(mp.set(gx, y, gz));
                        if (!st.isAir() && natural(st)) { level.setBlock(mp, y <= sea - 1 ? Blocks.WATER.defaultBlockState() : air, 2); n++; }
                    }
                    if (terrain(level.getBlockState(mp.set(gx, target, gz)))) {
                        boolean dry = target >= sea - 1;
                        BlockState cap = dry ? (ownCap(old) != null ? old : land) : (old.is(Blocks.SAND) || old.is(Blocks.GRAVEL) ? old : Blocks.SAND.defaultBlockState());
                        level.setBlock(mp, cap, 2);
                        n++;
                        if (dry && level.getBlockState(mp.set(gx, target - 1, gz)).is(net.minecraft.tags.BlockTags.BASE_STONE_OVERWORLD)) level.setBlock(mp, fillUnder(cap), 2);
                    }
                } else {
                    // build up along the slope
                    if (nat < sea - PadBlend.MAX_BUILD) continue;
                    BlockState cap = target >= sea - 1 ? (ownCap(old) != null ? old : land)
                            : (old.is(Blocks.SAND) || old.is(Blocks.GRAVEL) || old.is(Blocks.CLAY) ? old : Blocks.SAND.defaultBlockState());
                    BlockState fill = target >= sea - 1 ? fillUnder(cap) : (cap.is(Blocks.CLAY) ? Blocks.SAND.defaultBlockState() : cap);
                    for (int y = nat + 1; y <= target; y++) {
                        BlockState st = level.getBlockState(mp.set(gx, y, gz));
                        if (st.isAir() || st.getFluidState().is(FluidTags.WATER) || st.canBeReplaced() || natural(st) && !terrain(st)) {
                            level.setBlock(mp, y == target ? cap : fill, 2);
                            n++;
                        }
                    }
                }
            }
        }
        return n;
    }

    /** MM-556: a village quay's bed dug to the full depth of the water beside it, right up to the wall ({@link QuayDredge}); before the dock and the wall are placed, so
     *  their piles and stone stand on the new bed. Loaded chunks and natural blocks only. Returns columns dug. */
    static int fullDepth(ServerLevel level, JsonObject sc, BlockPos origin, Rotation rot, String pal, int tier) {
        int sea = level.getSeaLevel(), sx = sc.getAsJsonArray("size").get(0).getAsInt(), sz = sc.getAsJsonArray("size").get(2).getAsInt(), shoreZ = sc.get("shoreZ").getAsInt();
        JsonObject bt = sc.getAsJsonObject("berth");
        int[] berth = {bt.get("x").getAsInt(), bt.get("z").getAsInt(), bt.get("w").getAsInt(), bt.get("d").getAsInt()};
        List<BoundingBox> pieces = buildingBoxes(level, (origin.getX() - 40) >> 4, (origin.getZ() - 40) >> 4, (origin.getX() + 40) >> 4, (origin.getZ() + 40) >> 4, true);
        java.util.Map<Integer, Integer> edge = new java.util.HashMap<>();
        for (int x = 0; x < sx; x++) edge.put(x, shoreZ);
        for (QuayWall.Cell c : QuayWall.plan(sx, shoreZ, berth, QuayWall.terrain(level, origin, rot, pieces))) if (c.kind() != QuayWall.Kind.STEP) edge.put(c.lx(), c.lz() + 1);
        java.util.function.BiFunction<Integer, Integer, BlockPos> w = (x, z) -> StructureTemplate.transform(new BlockPos(x, 0, z), Mirror.NONE, rot, BlockPos.ZERO).offset(origin.getX(), 0, origin.getZ());
        java.util.Map<BlockPos, Integer> memo = new java.util.HashMap<>();
        java.util.function.IntBinaryOperator top = (x, z) -> memo.computeIfAbsent(w.apply(x, z), q -> !loaded(level, q.getX(), q.getZ()) ? sea + 1 : level.getHeight(Heightmap.Types.OCEAN_FLOOR, q.getX(), q.getZ()) - 1);
        boolean river = false;
        for (int k = QuayFront.POCKET_ROWS; k < 64 && !river; k++) { BlockPos q = w.apply(sx / 2, shoreZ + k); river = loaded(level, q.getX(), q.getZ()) && top.applyAsInt(sx / 2, shoreZ + k) >= sea - 1; }
        // ground no higher than one block over the water, between the dock or wall face and the water: a ship would run aground on it, so it goes (seen at a plains village, 2026-12-23)
        java.util.function.BiPredicate<Integer, Integer> strip = (x, z) -> QuayDredge.strip(edge.get(x), z, top.applyAsInt(x, z), sea);
        QuayDredge.Plan plan = QuayDredge.plan(edge, List.of(), shoreZ, tier >= 3 ? QuayDredge.MIN_DEPTH : WaterSolver.TIER[Math.max(1, tier)][1], top, sea, river, (x, z) -> strip.test(x, z),
                (x, z) -> { BlockPos q = w.apply(x, z); return !loaded(level, q.getX(), q.getZ()) || inAny(pieces, q.getX(), q.getZ()) || KeepLink.kept(q.getX(), q.getZ()); });
        BlockState water = Blocks.WATER.defaultBlockState(), stone = HarbourKit.role(pal, "stone").defaultBlockState();
        int n = 0;
        for (QuayFront.Cell c : plan.cells()) {
            BlockPos q = w.apply(c.x(), c.z());
            boolean face = c.kind() == QuayFront.FACE;
            boolean wet = level.getFluidState(new BlockPos(q.getX(), sea - 1, q.getZ())).is(FluidTags.WATER);
            if (!face && !wet) {   // open water, and the strip of low ground in front of the face; nothing else
                if (!strip.test(c.x(), c.z()) || !diggable(level.getBlockState(new BlockPos(q.getX(), sea - 1, q.getZ())))) continue;
                for (int y = sea + 1; y >= sea; y--) { BlockPos bp = new BlockPos(q.getX(), y, q.getZ()); BlockState st = level.getBlockState(bp); if (!st.isAir() && (diggable(st) || st.canBeReplaced())) level.setBlock(bp, Blocks.AIR.defaultBlockState(), 2); }
                level.setBlock(new BlockPos(q.getX(), sea - 1, q.getZ()), water, 2);
            }
            for (int y = c.y() + 1; y < sea - 1; y++) {
                BlockPos bp = new BlockPos(q.getX(), y, q.getZ());
                BlockState st = level.getBlockState(bp);
                if (diggable(st) || st.canBeReplaced()) level.setBlock(bp, face ? stone : water, 2);
            }
            n++;
        }
        LOG.info("[ports] quay bed at {}: dug to {} blocks of water, {} columns", origin.toShortString(), plan.depth(), n);
        return n;
    }

    static boolean inAny(List<BoundingBox> boxes, int x, int z) {
        for (BoundingBox b : boxes) if (x >= b.minX() && x <= b.maxX() && z >= b.minZ() && z <= b.maxZ()) return true;
        return false;
    }


    /**
     * Sloped berth basin (slopedBasins): in the berth box and {@link BerthBasin#SLOPE} blocks around it, dig the sea floor down
     * to the tier's hull depth, rising back to the natural seabed over the slope ({@link BerthBasin#floorY}). Natural sea only:
     * a column is touched only if its top at sea level is water and only natural blocks are removed, so dry land and the
     * village are never dug. Kelp and seagrass over a dug column go with it; the new floor keeps the column's own sand or
     * gravel. Writes only into loaded chunks. Returns blocks changed.
     */
    static int carveBasin(ServerLevel level, JsonObject sc, BlockPos origin, Rotation rot, int tier) {
        JsonObject bt = sc.getAsJsonObject("berth");
        int bx = bt.get("x").getAsInt(), bz = bt.get("z").getAsInt(), bw = bt.get("w").getAsInt(), bd = bt.get("d").getAsInt();
        BlockPos a = StructureTemplate.transform(new BlockPos(bx, 0, bz), Mirror.NONE, rot, BlockPos.ZERO).offset(origin);
        BlockPos b = StructureTemplate.transform(new BlockPos(bx + bw - 1, 0, bz + bd - 1), Mirror.NONE, rot, BlockPos.ZERO).offset(origin);
        int minX = Math.min(a.getX(), b.getX()), maxX = Math.max(a.getX(), b.getX());
        int minZ = Math.min(a.getZ(), b.getZ()), maxZ = Math.max(a.getZ(), b.getZ());
        int sea = level.getSeaLevel(), berthFloor = sea - 1 - WaterSolver.TIER[tier][1], n = 0;
        BlockState water = Blocks.WATER.defaultBlockState();
        for (int x = minX - BerthBasin.SLOPE; x <= maxX + BerthBasin.SLOPE; x++) {
            for (int z = minZ - BerthBasin.SLOPE; z <= maxZ + BerthBasin.SLOPE; z++) {
                if (!loaded(level, x, z)) continue;
                int ring = Math.max(Math.max(minX - x, x - maxX), Math.max(Math.max(minZ - z, z - maxZ), 0));
                if (!level.getFluidState(new BlockPos(x, sea - 1, z)).is(FluidTags.WATER)) continue;   // natural sea only
                int nat = level.getHeight(Heightmap.Types.OCEAN_FLOOR, x, z) - 1;
                int target = BerthBasin.floorY(nat, berthFloor, ring);
                if (target >= nat) continue;
                BlockState floor = level.getBlockState(new BlockPos(x, nat, z));
                if (!natural(floor) || floor.getFluidState().is(FluidTags.WATER)) continue;
                for (int y = nat + 1; y < sea - 1; y++) {   // kelp/seagrass standing on the old floor
                    BlockPos bp = new BlockPos(x, y, z);
                    BlockState st = level.getBlockState(bp);
                    if (st.is(Blocks.KELP) || st.is(Blocks.KELP_PLANT) || st.is(Blocks.SEAGRASS) || st.is(Blocks.TALL_SEAGRASS)) level.setBlock(bp, water, 2);
                }
                for (int y = nat; y > target; y--) {
                    BlockPos bp = new BlockPos(x, y, z);
                    BlockState st = level.getBlockState(bp);
                    if (natural(st) && !st.getFluidState().is(FluidTags.WATER)) { level.setBlock(bp, water, 2); n++; }
                }
                boolean loose = floor.is(net.minecraft.tags.BlockTags.SAND) || floor.is(Blocks.GRAVEL) || floor.is(Blocks.CLAY);
                level.setBlock(new BlockPos(x, target, z), loose ? floor : Blocks.SAND.defaultBlockState(), 2);
            }
        }
        return n;
    }

    /** Natural terrain / plants that terraform may remove (never village or other placed blocks). */
    /** What a harbour bed may be dug through: natural ground plus the rocks that are in no base-stone tag (calcite stood in the dug beds as ledges up to 4 high) and ores. */
    static boolean diggable(BlockState st) {
        return natural(st) || st.is(Blocks.CALCITE) || st.is(Blocks.DRIPSTONE_BLOCK) || st.is(Blocks.MAGMA_BLOCK) || st.is(net.neoforged.neoforge.common.Tags.Blocks.ORES);
    }

    static boolean natural(BlockState st) {
        return st.is(net.minecraft.tags.BlockTags.DIRT) || st.is(net.minecraft.tags.BlockTags.SAND)
                || st.is(net.minecraft.tags.BlockTags.BASE_STONE_OVERWORLD) || st.is(net.minecraft.tags.BlockTags.TERRACOTTA)
                || st.is(net.minecraft.tags.BlockTags.SNOW) || st.is(net.minecraft.tags.BlockTags.LEAVES)
                || st.is(net.minecraft.tags.BlockTags.LOGS)   // trees only: footprint is already clear of village pieces
                || st.is(Blocks.SANDSTONE) || st.is(Blocks.RED_SANDSTONE) || st.is(Blocks.GRAVEL) || st.is(Blocks.CLAY)
                || st.canBeReplaced() && st.getFluidState().isEmpty();
    }

    /**
     * Bounding boxes of every structure piece in the site box that a port must not overlap (village streets are allowed).
     * Reads only already-loaded chunks (box + ticketed start chunks); never loads.
     */
    static List<BoundingBox> buildingBoxes(ServerLevel level, Site s) {
        return buildingBoxes(level, s.cx0, s.cz0, s.cx1, s.cz1, false);
    }

    /** As above over any loaded chunk range; includeStreets keeps village street/road pieces in the list (RiverMill needs them). */
    static List<BoundingBox> buildingBoxes(ServerLevel level, int bx0, int bz0, int bx1, int bz1, boolean includeStreets) {
        var cs = level.getChunkSource();
        List<BoundingBox> out = new ArrayList<>();
        Set<List<Object>> seen = new HashSet<>();
        for (int cx = bx0; cx <= bx1; cx++) {
            for (int cz = bz0; cz <= bz1; cz++) {
                ChunkAccess ch = cs.getChunkNow(cx, cz);
                if (ch == null) continue;
                for (Map.Entry<Structure, it.unimi.dsi.fastutil.longs.LongSet> e : ch.getAllReferences().entrySet()) {
                    for (long start : e.getValue()) {
                        if (!seen.add(List.of(e.getKey(), start))) continue;
                        ChunkAccess sch = cs.getChunkNow(ChunkPos.getX(start), ChunkPos.getZ(start));
                        if (sch == null) {
                            LOG.warn("[ports] structure start chunk {} not loaded while snapshotting; its pieces are not avoided",
                                    new ChunkPos(start));
                            continue;
                        }
                        StructureStart st = sch.getStartForStructure(e.getKey());
                        if (st == null || !st.isValid()) continue;
                        for (StructurePiece pc : st.getPieces()) {
                            BoundingBox pb = pc.getBoundingBox();
                            // only what can touch a port: underground pieces (mineshafts, strongholds, ...) don't count
                            if (pb.maxY() < level.getSeaLevel() - 4 || pb.minY() > level.getSeaLevel() + 30) continue;
                            if (pc instanceof PoolElementStructurePiece pe) {
                                String el = pe.getElement().toString();
                                // streets/roads may be built over; villager spawn markers place no blocks; deco = lamp posts, hay, carts (overwritten)
                                boolean street = el.contains("street") || el.contains("/road") || el.contains("roads");
                                if (street ? !includeStreets : (el.contains("/villagers") || el.contains("/deco") || el.contains("decor"))) continue;
                            }
                            out.add(pc.getBoundingBox());
                        }
                    }
                }
            }
        }
        for (PortSavedData.Mill m : PortSavedData.get(level).mills) out.add(m.box());   // river mills are not structure pieces
        return out;
    }

    /** Dev aid: top-down ASCII of the placed area (~ water, = wood, # stone, . ground, * light, o other) + deck height. */
    static void dump(ServerLevel level, BoundingBox bb, String id) {
        StringBuilder sb = new StringBuilder("\n[ports] top-down " + id + " x " + (bb.minX() - 3) + ".." + (bb.maxX() + 3)
                + " z " + (bb.minZ() - 3) + ".." + (bb.maxZ() + 3) + "\n");
        for (int z = bb.minZ() - 3; z <= bb.maxZ() + 3; z++) {
            for (int x = bb.minX() - 3; x <= bb.maxX() + 3; x++) {
                int y = level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.WORLD_SURFACE, x, z) - 1;
                BlockState s = level.getBlockState(new BlockPos(x, y, z));
                String n = BuiltInRegistries.BLOCK.getKey(s.getBlock()).getPath();
                char c = s.getFluidState().is(FluidTags.WATER) ? '~'
                        : n.contains("lantern") || n.contains("campfire") ? '*'
                        : n.contains("plank") || n.contains("slab") || n.contains("fence") || n.contains("log") || n.contains("stairs") || n.contains("barrel") || n.contains("chest") ? '='
                        : n.contains("stone") || n.contains("brick") || n.contains("cobble") ? '#'
                        : n.contains("grass") || n.contains("sand") || n.contains("dirt") || n.contains("gravel") || n.contains("terracotta") ? '.' : 'o';
                sb.append(c);
            }
            sb.append('\n');
        }
        WaterSolver ws = new WaterSolver(level);
        sb.append("[ports] solver-predicted depth (digit; . = land) vs actual top surface y (last digit)\n");
        for (int z = bb.minZ() - 3; z <= bb.maxZ() + 3; z++) {
            StringBuilder a = new StringBuilder(), b = new StringBuilder();
            for (int x = bb.minX() - 3; x <= bb.maxX() + 3; x++) {
                int d = ws.depth(x, z);
                a.append(d <= 0 ? '.' : (char) ('0' + Math.min(9, d)));
                b.append((level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.OCEAN_FLOOR, x, z) - 1) % 10);
            }
            sb.append(a).append("   ").append(b).append('\n');
        }
        LOG.info(sb.toString());
    }

    static synchronized JsonObject sidecar() {
        if (sidecar == null) {
            try (var in = new InputStreamReader(PortManager.class.getResourceAsStream("/data/tradewind_harbor_villages/structure/ports_structures.json"))) {
                sidecar = JsonParser.parseReader(in).getAsJsonObject();
            } catch (Exception ex) {
                throw new IllegalStateException("ports_structures.json missing", ex);
            }
        }
        return sidecar;
    }
}
