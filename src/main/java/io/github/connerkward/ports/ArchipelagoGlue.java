package io.github.connerkward.ports;

import com.mojang.logging.LogUtils;
import net.minecraft.Util;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.RandomState;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import org.slf4j.Logger;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Glue for {@link ArchipelagoPlan} (MM-188), behind {@link PortsConfig#ARCHIPELAGO_STOPS_ENABLED} (default off).
 * This is the planning half only: no blocks are placed and no trade nodes are registered yet.
 *
 * <ul>
 *   <li><b>Land mask:</b> one {@code ChunkGenerator.getBaseHeight(..., OCEAN_FLOOR_WG, level, randomState)} sample per
 *       16x16 cell (the {@code ArchipelagoPlan.Params} cell), never a chunk load or generation.</li>
 *   <li><b>Routes:</b> the ports-mod WATER edges in {@link PortSavedData} (VERIFIED routes between two PLACED ports), in
 *       order per route.</li>
 *   <li><b>Once per route:</b> at each server start, the WATER routes not yet in
 *       {@link ArchipelagoSavedData#plannedRoutes} are planned and their stops appended; a one-line summary is logged.
 *       Ports and their routes appear as the world generates, so a fresh world has none at its first start and gains
 *       them at later starts. Routes skipped at the sample cap stay unplanned and are tried again next start.</li>
 * </ul>
 *
 * With the flag off every entry point returns before reading or writing anything.
 */
public final class ArchipelagoGlue {
    private static final Logger LOG = LogUtils.getLogger();

    /**
     * Hard sampling cap per world start: 4,096 cells (a 64x64 cell square, or an equivalent long corridor).
     * {@code getBaseHeight} builds a NoiseChunk per call and costs roughly 1 ms (see {@link WaterSolver}), so this bounds
     * the work (on a background thread since MM-321) even if the WATER edges span the whole world; routes whose endpoint/polyline
     * box does not fit in what is left of the budget are skipped (and logged) rather than sampled.
     */
    static final int MAX_SAMPLES = 4096;

    private ArchipelagoGlue() {}

    public static void register() {
        NeoForge.EVENT_BUS.addListener(ArchipelagoGlue::onServerStarted);
    }

    static boolean enabled() {
        return PortsConfig.ARCHIPELAGO_STOPS_ENABLED.get();
    }

    private static void onServerStarted(ServerStartedEvent e) {
        if (!enabled()) return;
        ensurePlanned(e.getServer());
    }

    /** One plan at a time; set on the server thread, cleared when its result has been applied (or it failed). */
    private static final AtomicBoolean RUNNING = new AtomicBoolean();

    /**
     * Plan the WATER routes this world has not planned yet (none on a fresh world's first start). The route snapshot is
     * taken here on the server thread; sampling ({@code getBaseHeight} up to {@link #MAX_SAMPLES} times, ~18.7 s measured
     * on the gen7 world, MM-321) and planning run on {@code Util.backgroundExecutor()} like {@link PortManager}'s
     * evaluation, and the result is applied back on the server thread. Nothing reads the stops before placement exists
     * (MM-188), so a plan that lands a few seconds after start changes nothing else.
     */
    public static void ensurePlanned(MinecraftServer server) {
        if (!enabled()) return;
        if (!RUNNING.compareAndSet(false, true)) return;
        ServerLevel level = server.overworld();
        ArchipelagoSavedData data = ArchipelagoSavedData.get(level);
        List<PortSavedData.Route> all = waterRoutes(PortSavedData.get(level));
        if (data.legacyPlanned) {
            // A pre-MM-240 plan with stops: its routes are the ones present now; record them instead of resampling.
            for (PortSavedData.Route r : all) data.plannedRoutes.add(ArchipelagoSavedData.routeId(r));
            data.legacyPlanned = false;
            data.setDirty();
        }
        List<PortSavedData.Route> todo = new ArrayList<>();
        for (PortSavedData.Route r : all)
            if (!data.plannedRoutes.contains(ArchipelagoSavedData.routeId(r))) todo.add(r);
        if (todo.isEmpty()) {
            RUNNING.set(false);
            return;
        }

        int legBase = data.plannedRoutes.size();
        long t0 = System.currentTimeMillis();
        CompletableFuture.supplyAsync(() -> plan(level, todo, legBase), Util.backgroundExecutor())
                .whenComplete((summary, err) -> server.execute(() -> {
                    try {
                        if (err != null) {
                            LOG.error("[ports] archipelago plan failed; routes stay unplanned until next start", err);
                            return;
                        }
                        apply(level, summary, all.size(), System.currentTimeMillis() - t0);
                    } finally {
                        RUNNING.set(false);
                    }
                }));
    }

    /** Server thread: append the stops and mark the planned routes ({@link #RUNNING} keeps plans from overlapping). */
    private static void apply(ServerLevel level, Summary summary, int routeCount, long ms) {
        ArchipelagoSavedData data = ArchipelagoSavedData.get(level);
        data.stops.addAll(summary.stops());
        for (PortSavedData.Route r : summary.planned()) data.plannedRoutes.add(ArchipelagoSavedData.routeId(r));
        if (!summary.planned().isEmpty()) data.setDirty();
        LOG.info("[ports] archipelago plan: {} new of {} routes, {} new stops, {} stops in all ({} samples, {} routes "
                        + "skipped at the {}-sample cap, {} unreachable legs, {} gaps, {} ms off the server thread)",
                summary.planned().size(), routeCount, summary.stops().size(), data.stops.size(), summary.samples(),
                summary.skipped(), MAX_SAMPLES, summary.unreachable(), summary.gaps(), ms);
    }

    private record Summary(List<ArchipelagoPlan.Stop> stops, List<PortSavedData.Route> planned, int skipped,
                           int unreachable, int gaps, int samples) {}

    /**
     * Sample and plan every WATER edge independently: each route gets a land mask around its own polyline, so a separate
     * pair of ports anywhere in the world cannot inflate one rectangle. Stops are returned in absolute cell coordinates.
     */
    static Summary plan(ServerLevel level, List<PortSavedData.Route> routes, int legBase) {
        ChunkGenerator gen = level.getChunkSource().getGenerator();
        RandomState rs = level.getChunkSource().randomState();
        int sea = gen.getSeaLevel();
        ArchipelagoPlan.Params params = ArchipelagoPlan.Params.defaults();
        int cell = params.cell();
        // The planner looks this far (in blocks) from a path point for a coast cell; pad the mask by that many cells.
        int margin = (int) Math.ceil(params.searchRadius() / cell) + 2;

        List<ArchipelagoPlan.Stop> stops = new ArrayList<>();
        List<PortSavedData.Route> planned = new ArrayList<>();
        int budget = MAX_SAMPLES, samples = 0, skipped = 0, unreachable = 0, gaps = 0;
        for (int route = 0; route < routes.size(); route++) {
            PortSavedData.Route r = routes.get(route);
            int[] box = cellBox(r, cell);
            int needW = box[2] - box[0] + 1, needD = box[3] - box[1] + 1;
            if ((long) needW * needD > budget) { skipped++; continue; }
            int pad = margin;
            while (pad > 0 && (long) (needW + 2 * pad) * (needD + 2 * pad) > budget) pad--;
            int w = needW + 2 * pad, d = needD + 2 * pad;
            int originX = box[0] - pad, originZ = box[1] - pad;

            boolean[][] land = new boolean[w][d];
            for (int x = 0; x < w; x++)
                for (int z = 0; z < d; z++) {
                    int bx = (originX + x) * cell + cell / 2;
                    int bz = (originZ + z) * cell + cell / 2;
                    land[x][z] = gen.getBaseHeight(bx, bz, Heightmap.Types.OCEAN_FLOOR_WG, level, rs) > sea;
                }
            budget -= w * d;
            samples += w * d;

            List<int[]> routePorts = List.of(
                    new int[] {Math.floorDiv(r.from().getX(), cell) - originX, Math.floorDiv(r.from().getZ(), cell) - originZ},
                    new int[] {Math.floorDiv(r.to().getX(), cell) - originX, Math.floorDiv(r.to().getZ(), cell) - originZ});
            ArchipelagoPlan.Result result = ArchipelagoPlan.plan(land, routePorts, params);
            unreachable += result.unreachableLegs().size();
            gaps += result.gaps().size();
            int leg = legBase + planned.size();
            for (ArchipelagoPlan.Stop s : result.stops())
                stops.add(new ArchipelagoPlan.Stop(s.landX() + originX, s.landZ() + originZ,
                        s.waterX() + originX, s.waterZ() + originZ, s.island(), leg));
            planned.add(r);
        }
        return new Summary(stops, planned, skipped, unreachable, gaps, samples);
    }

    /** The ports-mod WATER edges: VERIFIED routes whose both endpoints are PLACED ports (GRAPH_CONTRACT.md). */
    static List<PortSavedData.Route> waterRoutes(PortSavedData d) {
        List<PortSavedData.Route> out = new ArrayList<>();
        for (PortSavedData.Route r : d.routes)
            if (r.verified() == PortSavedData.Route.VERIFIED && placed(d, r.fromKey()) && placed(d, r.toKey()))
                out.add(r);
        return out;
    }

    private static boolean placed(PortSavedData d, long villageKey) {
        for (PortSavedData.Node n : d.nodes) if (n.villageKey() == villageKey && n.placed()) return true;
        return false;
    }

    /** Cell-coordinate bounding box {minX, minZ, maxX, maxZ} over the route's polyline and both endpoints. */
    static int[] cellBox(PortSavedData.Route r, int cell) {
        int minX = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
        List<BlockPos> pts = r.polyline();
        if (pts != null)
            for (BlockPos p : pts) {
                int cx = Math.floorDiv(p.getX(), cell), cz = Math.floorDiv(p.getZ(), cell);
                minX = Math.min(minX, cx); maxX = Math.max(maxX, cx);
                minZ = Math.min(minZ, cz); maxZ = Math.max(maxZ, cz);
            }
        for (BlockPos p : List.of(r.from(), r.to())) {
            int cx = Math.floorDiv(p.getX(), cell), cz = Math.floorDiv(p.getZ(), cell);
            minX = Math.min(minX, cx); maxX = Math.max(maxX, cx);
            minZ = Math.min(minZ, cz); maxZ = Math.max(maxZ, cz);
        }
        return new int[] {minX, minZ, maxX, maxZ};
    }
}
