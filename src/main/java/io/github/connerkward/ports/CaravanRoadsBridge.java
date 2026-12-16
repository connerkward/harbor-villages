package io.github.connerkward.ports;

import dev.connerward.caravanroads.api.CaravanCore;
import dev.connerward.caravanroads.api.EndpointApi;
import dev.connerward.caravanroads.api.GraphIds;
import net.minecraft.server.level.ServerLevel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Publishes the ports maritime graph into the caravan-roads graph (caravan-roads/docs/GRAPH_CONTRACT.md):
 * each PLACED port registers its village (id {@code cr:<startChunkLong>}, the same id Country Roads capture uses) and
 * marks it water-adjacent; each water route between two PLACED ports that {@link RouteVerifier} has verified on real terrain
 * becomes a {@code water:}-prefixed WATER edge carrying the measured vessel rating. Vessel routes are port-to-port: a route
 * to a village without a placed port (no quay, no water anchor in the graph) is never published, so an edge never ends
 * at a village centre over land. Ports owns the data; caravan-roads consumes via {@link EndpointApi}.
 *
 * <p>Idempotent, throttled sweep. Queued ports (not yet placed) are skipped until placement succeeds, so a port whose site
 * search fails never marks its village.
 *
 * <p>This class references the caravanroads API, so it is only ever reached when {@code caravanroads} is loaded (guarded in
 * {@link PortsMod}).
 */
public final class CaravanRoadsBridge {

    private static final Logger LOG = LoggerFactory.getLogger("ports/caravanroads");
    private static final int SYNC_INTERVAL = 100; // ticks (~5s); cheap no-op once converged

    private static final Map<ServerLevel, Set<Long>> PUBLISHED_PORTS = new ConcurrentHashMap<>();
    private static final Map<ServerLevel, Set<String>> PUBLISHED_ROUTES = new ConcurrentHashMap<>();
    private static final Map<ServerLevel, Integer> TICK = new ConcurrentHashMap<>();
    private static final Map<ServerLevel, Set<String>> REFUSED = new ConcurrentHashMap<>();

    private CaravanRoadsBridge() {}

    /** Called from the ports server tick (guarded by caravanroads being loaded). */
    public static void sync(ServerLevel level) {
        if (!CaravanCore.isAvailable()) return;
        if (TICK.merge(level, 1, Integer::sum) % SYNC_INTERVAL != 0) return;
        EndpointApi endpoints = CaravanCore.endpoints(level);
        if (endpoints == null) return;
        PortSavedData ports = PortSavedData.get(level);

        Set<Long> donePorts = PUBLISHED_PORTS.computeIfAbsent(level, l -> ConcurrentHashMap.newKeySet());
        Set<String> doneRoutes = PUBLISHED_ROUTES.computeIfAbsent(level, l -> ConcurrentHashMap.newKeySet());

        int marked = 0, villages = 0, edges = 0;
        Map<Long, PortSavedData.Node> placed = new HashMap<>();
        for (PortSavedData.Node n : ports.nodes) {
            if (!n.placed()) continue;
            placed.put(n.villageKey(), n);
            if (donePorts.contains(n.villageKey())) continue;
            String id = endpoints.registerVillage(level, n.villageKey(), n.village(), n.structure(), "ports");
            if (endpoints.markWaterAdjacent(level, id, n.waterAnchor())) {
                donePorts.add(n.villageKey());
                marked++;
                LOG.info("port village {} ({} at {}) -> water-adjacent, anchor {}", id, n.structure(),
                        n.village().toShortString(), n.waterAnchor().toShortString());
            }
        }
        for (PortSavedData.Route r : ports.routes) {
            // port-to-port only, and only once the line has been measured on the generated chunks
            if (r.verified() != PortSavedData.Route.VERIFIED || r.fromKey() == r.toKey()) continue;
            PortSavedData.Node target = placed.get(r.toKey());
            if (!placed.containsKey(r.fromKey()) || target == null) continue;
            String a = GraphIds.village(r.fromKey()), b = GraphIds.village(r.toKey());
            String edgeId = GraphIds.waterEdge(a, b);
            if (doneRoutes.contains(edgeId)) continue;
            String dryAt = firstDryPoint(level, r);
            if (dryAt != null) {
                if (REFUSED.computeIfAbsent(level, l -> ConcurrentHashMap.newKeySet()).add(edgeId))
                    LOG.error("INVARIANT: WATER edge {} polyline point {} is not open sea-level water; not published", edgeId, dryAt);
                continue;
            }
            String structure = target.structure();
            boolean fresh = CaravanCore.graph(level) != null && CaravanCore.graph(level).node(b).isEmpty();
            endpoints.registerVillage(level, r.toKey(), r.toVillage(), structure, "ports");
            if (fresh) villages++;
            if (endpoints.createWaterEdge(level, a, b, r.polyline(), r.maxVesselClass(), r.bottleneckWidth(), r.bottleneckDepth())) {
                doneRoutes.add(edgeId);
                edges++;
                LOG.info("water edge {} class {} ({}w x {}d, {} blocks, {} points)", edgeId, r.maxVesselClass(),
                        r.bottleneckWidth(), r.bottleneckDepth(), r.lengthBlocks(), r.polyline().size());
            }
        }
        if (marked > 0 || edges > 0) {
            LOG.info("published {} port villages, {} new target villages, {} water edges to caravan-roads", marked, villages, edges);
        }
    }

    /**
     * Invariant guard: every polyline point of a WATER edge must be open sea-level water. Checks points whose chunk is
     * loaded (no chunk loads here); {@link RouteVerifier} already checked every block of the line on the generated chunks.
     * Returns the first failing point, or null.
     */
    static String firstDryPoint(ServerLevel level, PortSavedData.Route r) {
        int y = level.getSeaLevel() - 1;
        for (net.minecraft.core.BlockPos p : r.polyline()) {
            var ch = level.getChunkSource().getChunkNow(p.getX() >> 4, p.getZ() >> 4);
            if (ch == null) continue;
            var s = ch.getBlockState(new net.minecraft.core.BlockPos(p.getX(), y, p.getZ()));
            // ice check on: ice is seasonal water; IceWatch reports the route iced in instead of the edge staying unpublished
            if (PortsConfig.ICE_CHECK_ENABLED.get() && IceNavigability.isIce(s)) continue;
            if (!s.getFluidState().is(net.minecraft.tags.FluidTags.WATER) || s.blocksMotion())
                return p.getX() + "," + y + "," + p.getZ() + " (" + s.getBlock().getName().getString() + ")";
        }
        return null;
    }

    /** Drop a level's published caches on unload. */
    public static void forget(ServerLevel level) {
        PUBLISHED_PORTS.remove(level);
        PUBLISHED_ROUTES.remove(level);
        TICK.remove(level);
        REFUSED.remove(level);
    }
}
