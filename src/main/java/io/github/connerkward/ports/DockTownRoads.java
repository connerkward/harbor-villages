package io.github.connerkward.ports;

import dev.connerward.caravanroads.api.CaravanCore;
import dev.connerward.caravanroads.api.EndpointApi;
import net.minecraft.server.level.ServerLevel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Publishes dock towns to the caravan-roads graph: the town is a village node (id {@code cr:<key>}) marked water-adjacent, and its gate
 * (the inland end of the spine, beside the reserved stable / inn plot) is a registered endpoint {@code dock-gate:<key>} of type
 * {@code stable_gate} with auto-connect, so a spur is routed to the nearest node and caravan roads arrive at the plot. Idempotent.
 * Only reached when caravanroads is loaded (guarded in {@link PortsMod}).
 */
public final class DockTownRoads {
    private static final Logger LOG = LoggerFactory.getLogger("ports/docktown");
    private static final Map<ServerLevel, Set<Long>> DONE = new ConcurrentHashMap<>();
    private static final Map<ServerLevel, Integer> TICK = new ConcurrentHashMap<>();

    private DockTownRoads() {}

    public static void sync(ServerLevel level) {
        if (!CaravanCore.isAvailable() || TICK.merge(level, 1, Integer::sum) % 100 != 7) return;
        EndpointApi ep = CaravanCore.endpoints(level);
        if (ep == null) return;
        Set<Long> done = DONE.computeIfAbsent(level, l -> ConcurrentHashMap.newKeySet());
        for (DockTownData.Town t : DockTownData.get(level).towns) {
            if (done.contains(t.key())) continue;
            String id = ep.registerVillage(level, t.key(), t.centre(), "tradewind_harbor_villages:dock_town", "ports");
            ep.markWaterAdjacent(level, id, t.waterAnchor());
            ep.addNodeTags(level, id, java.util.List.of("dock_town", "dock_town:inland:" + t.inland()));
            try {
                var r = ep.registerEndpoint(level, "dock-gate:" + t.key(), t.gate(), "stable_gate", true);
                LOG.info("dock town {} gate {} (inland {}) -> {}", id, t.gate().toShortString(), t.inland(), r);
            } catch (IllegalArgumentException dup) {
                LOG.debug("dock-gate:{} already registered", t.key());
            }
            done.add(t.key());
        }
    }

    public static void forget(ServerLevel level) { DONE.remove(level); TICK.remove(level); }
}
