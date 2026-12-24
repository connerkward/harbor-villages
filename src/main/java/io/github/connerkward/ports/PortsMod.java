package io.github.connerkward.ports;

import com.mojang.brigadier.Command;
import com.mojang.logging.LogUtils;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.level.LevelEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import org.slf4j.Logger;

import java.util.ArrayList;
import java.util.List;

@Mod(PortsMod.MODID)
public class PortsMod {
    public static final String MODID = "tradewind_harbor_villages";

    /** MM-D512: saved data under its new (tradewind_harbors_*) name; a pre-rename file under the old name is adopted if the new one is absent. */
    static <T extends net.minecraft.world.level.saveddata.SavedData> T savedData(net.minecraft.server.level.ServerLevel level,
            net.minecraft.world.level.saveddata.SavedData.Factory<T> f, String name, String legacyName) {
        var st = level.getDataStorage();
        T d = st.get(f, name);
        if (d == null) {
            T o = st.get(f, legacyName);
            if (o != null) { st.set(name, o); o.setDirty(); return o; }
        }
        return d != null ? d : st.computeIfAbsent(f, name);
    }
    private static final Logger LOG = LogUtils.getLogger();

    // selftest state (-Dports.selftest=true): force-generate nearby villages, wait for the pipeline, log, halt.
    private static boolean selftest;
    private static int selftestTicks;
    private static int idleTicks;
    /** Longest ports server-thread tick handler so far (ms); reported by `ports graph` and generate. */
    static long maxTickMs;

    /** Publish ports into the Country Roads graph only when that mod is present. */
    private final boolean bridgeEnabled = ModList.get().isLoaded("tradewind_caravan_roads");

    public PortsMod(IEventBus modBus, ModContainer container) {
        container.registerConfig(ModConfig.Type.COMMON, PortsConfig.SPEC);
        modBus.addListener(Shipwright::onRegister);
        RazedLink.register();
        KeepLink.register();
        PortTown.register(modBus);   // tradewind_harbor_villages:port_town structure type + piece (generates only with portTown = true)
        io.github.connerkward.ports.fisherman.FishermanEntities.register(modBus);
        NeoForge.EVENT_BUS.register(new io.github.connerkward.ports.fisherman.FishermanEvents());
        NeoForge.EVENT_BUS.addListener(PortManager::onChunkLoad);
        NeoForge.EVENT_BUS.addListener(IceWatch::onChunkLoad);
        NeoForge.EVENT_BUS.addListener(RiverMill::onChunkLoad);
        NeoForge.EVENT_BUS.addListener(Shipwright::onTrades);
        NeoForge.EVENT_BUS.addListener(SpawnHarbourShip::onLeave);
        ArchipelagoGlue.register();
        NeoForge.EVENT_BUS.register(this);
        if (bridgeEnabled) LOG.info("caravanroads present — publishing ports into the road graph");
    }

    @SubscribeEvent
    public void onLevelUnload(LevelEvent.Unload e) {
        if (bridgeEnabled && e.getLevel() instanceof ServerLevel sl) { CaravanRoadsBridge.forget(sl); DockTownRoads.forget(sl); }
    }

    @SubscribeEvent
    public void onTick(ServerTickEvent.Post e) {
        ServerLevel ow = e.getServer().getLevel(Level.OVERWORLD);
        if (ow == null) return;
        long t = System.nanoTime();
        DockTownCommand.tick();
        PortManager.tick(ow);
        RiverMill.tick(ow);
        TemperateFreeze.tick(ow);
        pumpGenerate(ow);
        if (bridgeEnabled) { CaravanRoadsBridge.sync(ow); if (PortsConfig.DOCK_TOWN.get()) DockTownRoads.sync(ow); }
        SpawnHarbour.tick(ow);
        long ms = (System.nanoTime() - t) / 1_000_000;
        if (ms > maxTickMs) maxTickMs = ms;
        if (ms >= 50) LOG.warn("[ports] server-thread tick work took {} ms", ms);   // a full tick is 50 ms
        if (selftest) {
            selftestTicks++;
            boolean busy = gen != null || PortManager.jobsPending() > 0 || !PortSavedData.get(ow).pending.isEmpty() || RouteVerifier.busy() || PortAdopter.busy();
            idleTicks = busy ? 0 : idleTicks + 1;
            if (idleTicks > 100 || selftestTicks > 12000) {
                PortSavedData d = PortSavedData.get(ow);
                LOG.info("PORTS-SELFTEST: villages_evaluated={} ports={} routes={} pending={} ticks={}",
                        d.processed.size(), d.nodes.size(), d.routes.size(), d.pending.size(), selftestTicks);
                for (var n : d.nodes) LOG.info("PORTS-SELFTEST: node village={} quay={} tier={} style={} biome={}",
                        n.village().toShortString(), n.quay().toShortString(), n.tier(), n.style(), n.biome());
                for (var r : d.routes) LOG.info("PORTS-SELFTEST: route {} -> {} w={} d={} class={} len={}",
                        r.from().toShortString(), r.to().toShortString(), r.bottleneckWidth(), r.bottleneckDepth(),
                        r.maxVesselClass(), r.lengthBlocks());
                e.getServer().halt(false);
            }
        }
    }

    /** Drop in-memory placement work; the persisted pending queue restarts its pipeline on the next boot. */
    @SubscribeEvent
    public void onStopped(ServerStoppedEvent e) {
        PortManager.reset();
        RiverMill.reset();
        SpawnHarbour.reset();
        gen = null;   // tickets die with the level
    }

    @SubscribeEvent
    public void onStarted(ServerStartedEvent e) {
        if (!Boolean.getBoolean("ports.selftest")) return;
        ServerLevel ow = e.getServer().overworld();
        int radius = Integer.getInteger("ports.selftest.radius", 1800);
        int n = Integer.getInteger("ports.selftest.villages", 8);
        LOG.info("PORTS-SELFTEST: generating the nearest {} candidate villages within {}", n, radius);
        selftest = true;
        startGenerate(ow, null, BlockPos.ZERO.atY(63), n, radius);
    }

    // ---- /ports generate: async. Candidates are computed off-thread; chunks are generated by our own chunk tickets,
    // at most GEN_IN_FLIGHT at a time, and polled with getChunkNow. The server thread never blocks on a chunk load. ----

    static final net.minecraft.server.level.TicketType<ChunkPos> GEN_TICKET =
            net.minecraft.server.level.TicketType.create("ports_generate", java.util.Comparator.comparingLong(ChunkPos::toLong));
    static final int GEN_IN_FLIGHT = 2;

    static final int PROBE_IN_FLIGHT = 6;

    /** One candidate chunk taken to STRUCTURE_STARTS only; {@code result} completes on the chunk workers' side, is read on the server thread. */
    private record Probe(BlockPos pos, java.util.concurrent.CompletableFuture<net.minecraft.server.level.ChunkResult<ChunkAccess>> result) {}

    private static final class Gen {
        final ServerLevel level;
        final net.minecraft.commands.CommandSourceStack src;   // null for the self-test
        final BlockPos centre;
        final int count, radius;
        final boolean fast = PortsConfig.FAST_CANDIDATE_SEARCH.get();
        final java.util.concurrent.CompletableFuture<List<BlockPos>> cands;
        final java.util.ArrayDeque<BlockPos> todo = new java.util.ArrayDeque<>();       // fast: not probed yet
        final List<Probe> probing = new ArrayList<>();                                   // fast: STRUCTURE_STARTS in flight
        final java.util.ArrayDeque<BlockPos> fullTodo = new java.util.ArrayDeque<>();   // to generate to FULL
        final List<BlockPos> inFlight = new ArrayList<>();
        final java.util.Set<BlockPos> held = new java.util.HashSet<>();                  // fast: probe ticket kept until FULL starts
        final long t0 = System.currentTimeMillis();
        int total = -1, done, probed, full;
        java.util.Set<Long> tried;   // the caller's record of candidates already taken; null = none kept

        Gen(ServerLevel level, net.minecraft.commands.CommandSourceStack src, BlockPos centre, int count, int radius, java.util.Set<Long> skip) {
            this.tried = skip;
            this.level = level; this.src = src; this.centre = centre; this.count = count; this.radius = radius;
            final java.util.Set<Long> before = skip == null ? java.util.Set.of() : java.util.Set.copyOf(skip);
            this.cands = java.util.concurrent.CompletableFuture.supplyAsync(() -> {
                return nearestUntried(new WaterSolver(level).candidates(centre, radius).values(), centre, before);
            }, net.minecraft.Util.backgroundExecutor());
        }
    }

    private static Gen gen;

    /** True while a /ports generate (or spawn-harbour) candidate run is in progress. */
    static boolean generating() { return gen != null; }

    static boolean startGenerate(ServerLevel ow, net.minecraft.commands.CommandSourceStack src, BlockPos c, int count, int radius) {
        return startGenerate(ow, src, c, count, radius, null);
    }

    /** @param tried candidate chunks ({@link ChunkPos#toLong}) earlier rounds took, skipped now; this round's are added to it. Null = no record. */
    static boolean startGenerate(ServerLevel ow, net.minecraft.commands.CommandSourceStack src, BlockPos c, int count, int radius,
                                 java.util.Set<Long> tried) {
        if (gen != null) return false;
        gen = new Gen(ow, src, c, count, radius, tried);
        return true;
    }

    /** Candidates not tried yet, nearest to {@code centre} first. */
    static List<BlockPos> nearestUntried(java.util.Collection<BlockPos> cands, BlockPos centre, java.util.Set<Long> tried) {
        List<BlockPos> cs = new ArrayList<>();
        for (BlockPos p : cands) if (!tried.contains(ChunkPos.asLong(p))) cs.add(p);
        cs.sort((a, b) -> Double.compare(a.distSqr(centre), b.distSqr(centre)));
        return cs;
    }

    /** The spawn harbour found its sea route: drop the candidates not yet started (fast search only; the old path ran all). */
    static void cancelSpawnGenerate() {
        Gen g = gen;
        if (g == null || g.src != null || selftest || !g.fast || g.total < 0) return;
        var cs = g.level.getChunkSource();
        for (Probe p : g.probing) { cs.removeRegionTicket(GEN_TICKET, new ChunkPos(p.pos()), probeDistance(), new ChunkPos(p.pos())); p.result().cancel(false); }
        for (BlockPos p : g.inFlight) cs.removeRegionTicket(GEN_TICKET, new ChunkPos(p), 0, new ChunkPos(p));
        for (BlockPos p : g.held) cs.removeRegionTicket(GEN_TICKET, new ChunkPos(p), probeDistance(), new ChunkPos(p));
        LOG.info("[ports] generate: stopped at {}/{} candidates (spawn harbour found its route; {} not started, {} in flight dropped) after {} ms",
                g.done, g.total, g.todo.size() + g.fullTodo.size(), g.probing.size() + g.inFlight.size(), System.currentTimeMillis() - g.t0);
        gen = null;
    }

    /** Ticket "distance" that holds a chunk at STRUCTURE_STARTS only (negative: a level above FULL's 33). */
    private static int probeDistance() {
        return net.minecraft.server.level.ChunkLevel.byStatus(net.minecraft.server.level.FullChunkStatus.FULL)
                - net.minecraft.server.level.ChunkLevel.byStatus(net.minecraft.world.level.chunk.status.ChunkStatus.STRUCTURE_STARTS);
    }

    private static void pumpGenerate(ServerLevel ow) {
        Gen g = gen;
        if (g == null || g.level != ow) return;
        if (g.total < 0) {
            if (!g.cands.isDone()) return;
            List<BlockPos> cs;
            try {
                cs = g.cands.join();
            } catch (Throwable t) {
                LOG.error("[ports] generate: candidate search failed", t);
                gen = null;
                return;
            }
            g.total = Math.min(cs.size(), g.count);
            (g.fast ? g.todo : g.fullTodo).addAll(cs.subList(0, g.total));
            if (g.tried != null) for (BlockPos p : cs.subList(0, g.total)) g.tried.add(ChunkPos.asLong(p));
            LOG.info("[ports] generate: {} candidate villages within {} of {}; generating nearest {} ({} at a time, async{})",
                    cs.size(), g.radius, g.centre.toShortString(), g.total, GEN_IN_FLIGHT, g.fast ? ", structure-start probe first" : "");
        }
        var cs = ow.getChunkSource();
        // fast path: cheap STRUCTURE_STARTS probe per candidate; only a valid village start goes on to FULL
        for (java.util.Iterator<Probe> it = g.probing.iterator(); it.hasNext(); ) {
            Probe pr = it.next();
            if (!pr.result().isDone()) continue;
            it.remove();
            BlockPos p = pr.pos();
            ChunkPos cp = new ChunkPos(p);
            ChunkAccess ch = null;
            try { ch = pr.result().join().orElse(null); } catch (Throwable t) { LOG.warn("[ports] generate: probe of {} failed: {}", cp, t.toString()); }
            boolean village = ch == null;   // unknown (unloaded / failed): fall back to the full generation, as the old path did
            int starts = 0;
            if (ch != null) {
                var reg = ow.registryAccess().registryOrThrow(net.minecraft.core.registries.Registries.STRUCTURE);
                for (var en : ch.getAllStarts().entrySet()) {
                    StructureStart ss = en.getValue();
                    if (!ss.isValid()) continue;
                    starts++;
                    if (!ss.getChunkPos().equals(cp)) continue;
                    var h = reg.getResourceKey(en.getKey()).flatMap(reg::getHolder).orElse(null);
                    if (h != null && WaterSolver.isPortSite(h)) village = true;
                }
            }
            g.probed++;
            if (village) {
                g.fullTodo.add(p);
                g.held.add(p);   // keep the probe ticket until the FULL one replaces it: the proto chunk never unloads in between
                g.full++;
            } else {
                LOG.info("[ports] generate: candidate {} chunk {} -> {} valid structure start(s), no village; skipped (structure-start probe, {}/{}, {} ms)",
                        p.toShortString(), cp, starts, ++g.done, g.total, System.currentTimeMillis() - g.t0);
            }
            if (!village) cs.removeRegionTicket(GEN_TICKET, cp, probeDistance(), cp);
        }
        while (g.fast && g.probing.size() < PROBE_IN_FLIGHT && !g.todo.isEmpty()) {
            BlockPos p = g.todo.poll();
            ChunkPos cp = new ChunkPos(p);
            cs.addRegionTicket(GEN_TICKET, cp, probeDistance(), cp);
            // getChunkFuture on the main thread would block it (managedBlock); from a worker it schedules on the server executor and returns a future
            var f = java.util.concurrent.CompletableFuture
                    .supplyAsync(() -> cs.getChunkFuture(cp.x, cp.z, net.minecraft.world.level.chunk.status.ChunkStatus.STRUCTURE_STARTS, true),
                            net.minecraft.Util.backgroundExecutor())
                    .thenCompose(x -> x);
            g.probing.add(new Probe(p, f));
        }
        for (java.util.Iterator<BlockPos> it = g.inFlight.iterator(); it.hasNext(); ) {
            BlockPos p = it.next();
            ChunkPos cp = new ChunkPos(p);
            ChunkAccess ch = cs.getChunkNow(cp.x, cp.z);
            if (ch == null) continue;
            int starts = (int) ch.getAllStarts().values().stream().filter(StructureStart::isValid).count();
            LOG.info("[ports] generate: candidate {} chunk {} -> {} valid structure start(s) ({}/{}, {} ms)", p.toShortString(), cp,
                    starts, ++g.done, g.total, System.currentTimeMillis() - g.t0);
            cs.removeRegionTicket(GEN_TICKET, cp, 0, cp);
            it.remove();
        }
        while (g.inFlight.size() < GEN_IN_FLIGHT && !g.fullTodo.isEmpty()) {
            BlockPos p = g.fullTodo.poll();
            ChunkPos cp = new ChunkPos(p);
            cs.addRegionTicket(GEN_TICKET, cp, 0, cp);   // level 33 = FULL; generated on the chunk workers
            if (g.held.remove(p)) cs.removeRegionTicket(GEN_TICKET, cp, probeDistance(), cp);
            g.inFlight.add(p);
        }
        if (g.inFlight.isEmpty() && g.todo.isEmpty() && g.probing.isEmpty() && g.fullTodo.isEmpty()) {
            long ms = System.currentTimeMillis() - g.t0;
            LOG.info("[ports] generate: done, {} village candidate chunks in {} ms ({} probed, {} generated to FULL; longest ports tick so far {} ms)",
                    g.total, ms, g.probed, g.fast ? g.full : g.total, maxTickMs);
            if (g.src != null) {
                int n = g.total;
                g.src.sendSuccess(() -> Component.literal("ports: generated " + n + " village candidate chunks in " + ms + " ms"), true);
            }
            gen = null;
        }
    }

    /**
     * /ports generate <count> <radius>: generate the start chunks of the nearest {@code count} village placement candidates
     * (biome-checked) within {@code radius} of the command source, so the normal ChunkEvent.Load pipeline evaluates them.
     * Returns immediately; progress is logged as chunks arrive.
     */
    private static int generate(net.minecraft.commands.CommandSourceStack src, int count, int radius) {
        ServerLevel ow = src.getServer().overworld();
        BlockPos c = BlockPos.containing(src.getPosition()).atY(63);
        if (!startGenerate(ow, src, c, count, radius)) {
            src.sendFailure(Component.literal("ports: a generate run is already in progress"));
            return 0;
        }
        src.sendSuccess(() -> Component.literal("ports: generating up to " + count + " village candidates within " + radius + " (async)"), true);
        return 1;
    }

    /** Test hook: tickPrecipitation over every column of a box, forced raining (rain level 1) for the call. Returns ice blocks in the box after. */
    private static int precip(net.minecraft.commands.CommandSourceStack src, int x1, int z1, int x2, int z2, int passes) {
        ServerLevel level = src.getLevel();
        var data = (net.minecraft.world.level.storage.ServerLevelData) level.getLevelData();
        boolean wasRaining = data.isRaining();
        float wasLevel = level.getRainLevel(1.0F);
        data.setRaining(true);
        level.setRainLevel(1.0F);   // Level#isRaining reads the smoothed rain level, which ramps 0.01 per tick
        int sea = level.getSeaLevel();
        try {
            for (int p = 0; p < passes; p++)
                for (int x = Math.min(x1, x2); x <= Math.max(x1, x2); x++)
                    for (int z = Math.min(z1, z2); z <= Math.max(z1, z2); z++) {
                        if (!level.hasChunkAt(new BlockPos(x, sea, z))) continue;
                        level.tickPrecipitation(new BlockPos(x, sea, z));
                    }
        } finally {
            data.setRaining(wasRaining);
            level.setRainLevel(wasLevel);
        }
        // diagnostics for the first few water edge columns: why Ecliptic would or would not freeze them
        try {
            level.setRainLevel(1.0F);
            Class<?> h = Class.forName("com.teamtea.eclipticseasons.common.handler.CustomRandomTickHandler");
            var m = h.getMethod("checkExtraFreezeCondition", ServerLevel.class, net.minecraft.core.Holder.class, BlockPos.class);
            Class<?> wm = Class.forName("com.teamtea.eclipticseasons.common.core.biome.WeatherManager");
            var ss = wm.getMethod("getSnowStatus", ServerLevel.class, net.minecraft.core.Holder.class, BlockPos.class);
            var hn = wm.getMethod("hasNonePrecipitation", net.minecraft.world.level.biome.Biome.class);
            LOG.info("[ports/ice] diag level {} rainLevel(1) {} rainLevel(0) {} data.isRaining {} skylight {} ceiling {}", level.getClass().getName(),
                    level.getRainLevel(1.0F), level.getRainLevel(0.0F), data.isRaining(), level.dimensionType().hasSkyLight(), level.dimensionType().hasCeiling());
            java.util.Map<String, int[]> agg = new java.util.TreeMap<>();
            for (int x = Math.min(x1, x2); x <= Math.max(x1, x2); x++)
                for (int z = Math.min(z1, z2); z <= Math.max(z1, z2); z++) {
                    BlockPos top = level.getHeightmapPos(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING, new BlockPos(x, sea, z));
                    BlockPos wp = top.below();
                    if (!level.hasChunkAt(wp) || !level.getFluidState(wp).is(net.minecraft.tags.FluidTags.WATER)) continue;
                    var bio = level.getBiome(wp);
                    int[] a = agg.computeIfAbsent(bio.unwrapKey().map(k -> k.location().toString()).orElse("?"), k -> new int[2]);
                    a[0]++;
                    if ((Boolean) m.invoke(null, level, bio, wp)) a[1]++;
                }
            Class<?> eu = Class.forName("com.teamtea.eclipticseasons.api.util.EclipticUtil");
            var ro = eu.getMethod("getRainOrSnow", net.minecraft.world.level.Level.class, net.minecraft.world.level.biome.Biome.class, BlockPos.class);
            int shown = 0;
            int[] edgeCols = new int[2];
            for (int x = Math.min(x1, x2); x <= Math.max(x1, x2); x++)
                for (int z = Math.min(z1, z2); z <= Math.max(z1, z2); z++) {
                    BlockPos wp = level.getHeightmapPos(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING, new BlockPos(x, sea, z)).below();
                    var bio = level.getBiome(wp);
                    if (!level.getFluidState(wp).is(net.minecraft.tags.FluidTags.WATER)) continue;
                    edgeCols[0]++;
                    boolean edge = !(level.isWaterAt(wp.west()) && level.isWaterAt(wp.east()) && level.isWaterAt(wp.north()) && level.isWaterAt(wp.south()));
                    if (!edge) continue;
                    edgeCols[1]++;
                    if (shown >= 5) continue;
                    LOG.info("[ports/ice] diag river edge {} state {} block {} fluid {} blockLight {} rainOrSnow {} snowStatus4 {}", wp.toShortString(),
                            level.getBlockState(wp), level.getBlockState(wp).getBlock().getClass().getName(), level.getFluidState(wp).getType(),
                            level.getBrightness(net.minecraft.world.level.LightLayer.BLOCK, wp), ro.invoke(null, level, bio.value(), wp),
                            ss.invoke(null, level, bio, wp));
                    shown++;
                }
            LOG.info("[ports/ice] diag water columns {} of which edge (a 4-neighbour is not water) {}", edgeCols[0], edgeCols[1]);
            agg.forEach((k, a) -> LOG.info("[ports/ice] diag freezeCheck water columns {}: {} total, {} would freeze (guard {})", k, a[0], a[1], OpenSeaGuard.enabled));
        } catch (Throwable t) { LOG.info("[ports/ice] diag unavailable: {}", t.toString()); } finally { level.setRainLevel(wasLevel); }
        int ice = 0, water = 0;
        for (int x = Math.min(x1, x2); x <= Math.max(x1, x2); x++)
            for (int z = Math.min(z1, z2); z <= Math.max(z1, z2); z++) {
                if (!level.hasChunkAt(new BlockPos(x, sea, z))) continue;
                var st = level.getBlockState(level.getHeightmapPos(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING, new BlockPos(x, sea, z)).below());
                if (IceNavigability.isIce(st)) ice++;
                else if (st.getFluidState().is(net.minecraft.tags.FluidTags.WATER)) water++;
            }
        final int fi = ice, fw = water;
        src.sendSuccess(() -> Component.literal("ports: precip x" + passes + " over " + x1 + "," + z1 + " .. " + x2 + "," + z2
                + ": ice " + fi + ", water " + fw + " (surface layer)"), true);
        LOG.info("[ports/ice] precip x{} over {},{} .. {},{}: ice {}, water {}, guard {}", passes, x1, z1, x2, z2, fi, fw, OpenSeaGuard.enabled);
        return fi;
    }

    private static int testRoute(net.minecraft.commands.CommandSourceStack src, long fromKey, int x, int z) {
        ServerLevel level = src.getLevel();
        PortSavedData d = PortSavedData.get(level);
        PortSavedData.Node from = d.nodes.stream().filter(n -> n.villageKey() == fromKey && n.placed()).findFirst().orElse(null);
        if (from == null) {
            src.sendFailure(Component.literal("ports: no placed port with key " + fromKey));
            return 0;
        }
        BlockPos a = new BlockPos(x, level.getSeaLevel() - 1, z);
        long key = new ChunkPos(a).toLong();
        if (d.nodes.stream().noneMatch(n -> n.villageKey() == key))
            d.nodes.add(new PortSavedData.Node(key, "tradewind_harbor_villages:ice_test_anchor", a, a, a, 1, "test", "?", true));
        d.routes.add(new PortSavedData.Route(fromKey, key, a, from.waterAnchor(), a, 0, 0, 1,
                WaterSolver.length(List.of(from.waterAnchor(), a)), List.of(from.waterAnchor(), a), PortSavedData.Route.UNVERIFIED));
        d.setDirty();
        src.sendSuccess(() -> Component.literal("ports: test route " + fromKey + " -> " + key + " queued for verification"), true);
        LOG.info("[ports/ice] TEST route {} -> {} ({} -> {}) queued for verification", fromKey, key, from.waterAnchor().toShortString(), a.toShortString());
        return Command.SINGLE_SUCCESS;
    }

    @SubscribeEvent
    public void onCommands(RegisterCommandsEvent e) {
        e.getDispatcher().register(Commands.literal("ports").requires(s -> s.hasPermission(2))
                .then(DockTownCommand.node())
                .then(Commands.literal("generate")
                        .then(Commands.argument("count", com.mojang.brigadier.arguments.IntegerArgumentType.integer(1, 64))
                                .then(Commands.argument("radius", com.mojang.brigadier.arguments.IntegerArgumentType.integer(64, 8000))
                                        .executes(c -> generate(c.getSource(),
                                                com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(c, "count"),
                                                com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(c, "radius"))))))
                .then(Commands.literal("reverify").executes(c -> {
                    // re-run real-terrain verification of rejected routes (e.g. after a RouteVerifier change)
                    PortSavedData d = PortSavedData.get(c.getSource().getLevel());
                    int n = 0;
                    for (int i = 0; i < d.routes.size(); i++) {
                        var r = d.routes.get(i);
                        if (r.verified() != PortSavedData.Route.REJECTED) continue;
                        d.routes.set(i, new PortSavedData.Route(r.fromKey(), r.toKey(), r.toVillage(), r.from(), r.to(), r.bottleneckWidth(),
                                r.bottleneckDepth(), r.maxVesselClass(), r.lengthBlocks(), r.polyline(), PortSavedData.Route.UNVERIFIED));
                        n++;
                    }
                    d.setDirty();
                    int fn = n;
                    c.getSource().sendSuccess(() -> Component.literal("ports: " + fn + " rejected routes queued for re-verification"), true);
                    return Command.SINGLE_SUCCESS;
                }))
                .then(Commands.literal("ice")
                        // temperate freeze window: status (op) and a surface count of ice / water over a box (test hook)
                        .then(Commands.literal("temperate").executes(c -> {
                            for (String line : TemperateFreeze.report(c.getSource().getLevel())) {
                                c.getSource().sendSuccess(() -> Component.literal(line), false);
                                LOG.info("[ports/temperate] {}", line);
                            }
                            return Command.SINGLE_SUCCESS;
                        }))
                        .then(Commands.literal("count")
                                .then(Commands.argument("x1", com.mojang.brigadier.arguments.IntegerArgumentType.integer())
                                        .then(Commands.argument("z1", com.mojang.brigadier.arguments.IntegerArgumentType.integer())
                                                .then(Commands.argument("x2", com.mojang.brigadier.arguments.IntegerArgumentType.integer())
                                                        .then(Commands.argument("z2", com.mojang.brigadier.arguments.IntegerArgumentType.integer())
                                                                .executes(c -> {
                                                                    String line = TemperateFreeze.count(c.getSource().getLevel(),
                                                                            com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(c, "x1"),
                                                                            com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(c, "z1"),
                                                                            com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(c, "x2"),
                                                                            com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(c, "z2"));
                                                                    c.getSource().sendSuccess(() -> Component.literal(line), false);
                                                                    LOG.info("[ports/temperate] {}", line);
                                                                    return Command.SINGLE_SUCCESS;
                                                                })))))) 
                        .executes(c -> {
                            for (String line : IceWatch.report(c.getSource().getLevel())) {
                                c.getSource().sendSuccess(() -> Component.literal(line), false);
                                LOG.info("[ports/ice] {}", line);
                            }
                            return Command.SINGLE_SUCCESS;
                        })
                        // TEST HOOK (op): a placed test anchor at x z plus an UNVERIFIED route to it from a placed port, so the
                        // real verifier + IceWatch path can be driven inside a small window (TESTING.md generation budget)
                        // without a second harbour within the horizon. The node is style "test", structure "tradewind_harbor_villages:ice_test_anchor".
                        .then(Commands.literal("testroute")
                                .then(Commands.argument("fromKey", com.mojang.brigadier.arguments.LongArgumentType.longArg())
                                        .then(Commands.argument("x", com.mojang.brigadier.arguments.IntegerArgumentType.integer())
                                                .then(Commands.argument("z", com.mojang.brigadier.arguments.IntegerArgumentType.integer())
                                                        .executes(c -> testRoute(c.getSource(),
                                                                com.mojang.brigadier.arguments.LongArgumentType.getLong(c, "fromKey"),
                                                                com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(c, "x"),
                                                                com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(c, "z")))))))
                        // TEST HOOKS (op), for the Ecliptic open-sea guard (docs/experiments/2026-12-05-ice-and-sea-routes.md, I4):
                        // seaguard on|off toggles the veto; precip runs the real ServerLevel#tickPrecipitation (Ecliptic's freeze and
                        // melt wrappers, vanilla ice) over a box with the level forced raining (rain level 1) for the call, `passes` times.
                        .then(Commands.literal("seaguard")
                                .then(Commands.argument("on", com.mojang.brigadier.arguments.BoolArgumentType.bool()).executes(c -> {
                                    OpenSeaGuard.enabled = com.mojang.brigadier.arguments.BoolArgumentType.getBool(c, "on");
                                    c.getSource().sendSuccess(() -> Component.literal("ports: open-sea guard " + (OpenSeaGuard.enabled ? "ON" : "OFF")), true);
                                    return Command.SINGLE_SUCCESS;
                                })))
                        .then(Commands.literal("precip")
                                .then(Commands.argument("x1", com.mojang.brigadier.arguments.IntegerArgumentType.integer())
                                        .then(Commands.argument("z1", com.mojang.brigadier.arguments.IntegerArgumentType.integer())
                                                .then(Commands.argument("x2", com.mojang.brigadier.arguments.IntegerArgumentType.integer())
                                                        .then(Commands.argument("z2", com.mojang.brigadier.arguments.IntegerArgumentType.integer())
                                                                .then(Commands.argument("passes", com.mojang.brigadier.arguments.IntegerArgumentType.integer(1, 400))
                                                                        .executes(c -> precip(c.getSource(),
                                                                                com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(c, "x1"),
                                                                                com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(c, "z1"),
                                                                                com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(c, "x2"),
                                                                                com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(c, "z2"),
                                                                                com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(c, "passes")))))))))
                        .then(Commands.literal("scan").executes(c -> {
                            int n = IceWatch.scanAll(c.getSource().getLevel());
                            c.getSource().sendSuccess(() -> Component.literal("ports ice: " + n + " loaded band chunks queued for re-scan"), true);
                            return Command.SINGLE_SUCCESS;
                        })))
                .then(Commands.literal("adopteddocks").executes(c -> {
                    PortSavedData d = PortSavedData.get(c.getSource().getLevel());
                    List<String> lines = AdoptedDocks.status(d);
                    c.getSource().sendSuccess(() -> Component.literal("ports: adopted docks " + (PortsConfig.ADOPTED_DOCKS_ENABLED.get() ? "ON" : "OFF")
                            + ", " + lines.size() + " adopted harbour(s)"), false);
                    for (String line : lines) {
                        c.getSource().sendSuccess(() -> Component.literal(line), false);
                        LOG.info("[ports] adopted docks:{}", line);
                    }
                    return Command.SINGLE_SUCCESS;
                })
                        .then(Commands.literal("recheck")
                                .then(Commands.argument("key", com.mojang.brigadier.arguments.LongArgumentType.longArg()).executes(c -> {
                                    long key = com.mojang.brigadier.arguments.LongArgumentType.getLong(c, "key");
                                    boolean ok = AdoptedDocks.recheck(PortSavedData.get(c.getSource().getLevel()), key);
                                    c.getSource().sendSuccess(() -> Component.literal(ok ? "ports: adopted harbour " + key + " will be re-checked for a dock"
                                            : "ports: " + key + " is not an adopted harbour without a dock"), true);
                                    return Command.SINGLE_SUCCESS;
                                }))))
                .then(Commands.literal("graph").executes(c -> {
                    PortSavedData d = PortSavedData.get(c.getSource().getLevel());
                    c.getSource().sendSuccess(() -> Component.literal("ports: " + d.nodes.size() + " nodes, " + d.routes.size()
                            + " routes, " + d.processed.size() + " villages evaluated, " + d.pending.size() + " pending; longest ports tick "
                            + maxTickMs + " ms"), false);
                    for (var n : d.nodes) {
                        String line = " T" + n.tier() + " " + n.style() + (n.placed() ? " placed" : " queued") + " " + n.structure()
                                + " key " + n.villageKey() + " village " + n.village().toShortString() + " quay " + n.quay().toShortString();
                        c.getSource().sendSuccess(() -> Component.literal(line), false);
                        LOG.info("[ports] graph node:{}", line);
                    }
                    for (var r : d.routes) {
                        String line = " route " + r.fromKey() + " -> " + r.toKey() + " class " + r.maxVesselClass() + " "
                                + r.bottleneckWidth() + "w x " + r.bottleneckDepth() + "d, " + r.lengthBlocks() + " blocks, "
                                + (r.verified() == PortSavedData.Route.VERIFIED ? "verified on real terrain"
                                : r.verified() == PortSavedData.Route.REJECTED ? "REJECTED on real terrain" : "solver estimate (unverified)");
                        c.getSource().sendSuccess(() -> Component.literal(line), false);
                        LOG.info("[ports] graph route:{}", line);
                    }
                    return Command.SINGLE_SUCCESS;
                })));
    }
}
