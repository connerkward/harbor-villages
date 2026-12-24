package io.github.connerkward.ports;

import com.mojang.logging.LogUtils;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.saveddata.SavedData;
import net.neoforged.fml.ModList;
import org.slf4j.Logger;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

/**
 * Spawn harbour: every new world starts with a sea route reachable from spawn (playtest ruling, DECISIONS 2026-12-05
 * "spawn guarantees land + sea route", Start Q1). Off unless {@code spawnHarbourRadius > 0}.
 *
 * <p>A sea route here is what the rest of the pack already uses: a VERIFIED route between two PLACED ports, which
 * {@link CaravanRoadsBridge} publishes as a WATER edge and Contracts and Crates turns into SEA contracts. This class only makes
 * the existing pipeline run near spawn, in the background, until such a route exists:
 * <ol>
 *   <li><b>Evaluate villages near spawn.</b> Generate the start chunks of the village candidates nearest spawn (the
 *       {@code /ports generate} path), so {@link PortManager} evaluates them and places ports where it can. A village
 *       evaluated later routes to every placed port within the horizon, so a second port pairs with the first.</li>
 *   <li><b>Generate route targets.</b> A placed port's route targets are village candidates; their start chunks are
 *       generated so they are evaluated too.</li>
 *   <li><b>Pair placed ports.</b> Two placed ports near spawn with no route between them get one solved directly
 *       (a port's routes are fixed when it is evaluated, so a pair can otherwise stay unjoined). {@link RouteVerifier}
 *       then checks it on real terrain like any other route.</li>
 *   <li><b>Adopt landings.</b> When everything is idle and there is still no verified pair, villages within the radius
 *       that have water nearby but got no port (berth clearance, or no real-terrain site) are adopted as berths without a
 *       building ({@link PortsApi#adoptPort}). Adoption measures the berth, writes a PLACED node and
 *       solves routes to the placed ports, so a single built port plus one landing is a pair.</li>
 *   <li><b>Flood real water.</b> Still no pair: {@link SpawnFlood} reads the generated chunks outward from the
 *       spawn-side port's berth toward the known waterside villages and joins the first one it reaches by a corridor on
 *       real water (or, failing that, a bare shore landing at least 256 blocks out), so the route passes verification.</li>
 *   <li><b>Widen.</b> Still idle with no pair and no landing left: the search radius grows by 1024 up to
 *       {@code spawnHarbourMaxRadius}, and the next nearest candidates not looked at yet are evaluated.</li>
 * </ol>
 * Once a pair exists, a Contracts and Crates contract board and Harbourmaster are placed at the spawn-side port (if tradewind_contracts is
 * loaded). The outcome is saved in {@code data/ports_spawn_harbour}; nothing runs on later boots.
 */
public final class SpawnHarbour {
    static final Logger LOG = LogUtils.getLogger();
    static final TicketType<ChunkPos> TICKET = TicketType.create("ports_spawn_harbour", Comparator.comparingLong(ChunkPos::toLong));
    static final int EVERY = 100, CANDIDATES = 24, STEP = 1024, TARGET_TIMEOUT = 2400;

    private static Run run;

    /** A village with water nearby where no port could be built (evaluation or real-terrain site search failed). */
    record Landing(long key, String structure, BlockPos village, List<BlockPos> water) {}

    /**
     * Called by {@link PortManager} when a village with water nearby gets no port. While the spawn harbour is still
     * looking, such a village is kept as a landing: if no verified pair turns up, it is adopted as a berth without a
     * building ({@link PortsApi#adoptPort}).
     */
    static void offerLanding(long key, String structure, BlockPos village, List<BlockPos> berths) {
        Run r = run;
        if (r == null || r.state.done || r.gaveUp || berths.isEmpty()) return;
        r.landings.putIfAbsent(key, new Landing(key, structure, village.immutable(), berths));
    }

    static final int BERTH_STEP = 16, BERTH_REACH = 192;

    /**
     * Berth candidates for a landing: the solver's anchor and water origin, plus points every {@link #BERTH_STEP} blocks
     * along the first {@link #BERTH_REACH} blocks of each of its water routes. The anchor alone is often a shallow shore
     * cell (seed 7351902468: T0 at both); the route line runs through the channel the solver found navigable.
     */
    static List<BlockPos> berths(BlockPos anchor, BlockPos origin, List<List<BlockPos>> lines) {
        List<BlockPos> out = new ArrayList<>();
        java.util.function.Consumer<BlockPos> add = b -> {
            if (b == null) return;
            for (BlockPos o : out) if (Math.abs(o.getX() - b.getX()) < 8 && Math.abs(o.getZ() - b.getZ()) < 8) return;
            out.add(b.immutable());
        };
        add.accept(anchor);
        add.accept(origin);
        for (List<BlockPos> line : lines) {
            if (line == null || line.isEmpty()) continue;
            double walked = 0;
            BlockPos prev = line.get(0);
            add.accept(prev);
            for (int i = 1; i < line.size() && walked < BERTH_REACH; i++) {
                BlockPos cur = line.get(i);
                double seg = Math.hypot(cur.getX() - prev.getX(), cur.getZ() - prev.getZ());
                for (double t = BERTH_STEP; t <= seg && walked + t <= BERTH_REACH; t += BERTH_STEP)
                    add.accept(new BlockPos((int) Math.round(prev.getX() + (cur.getX() - prev.getX()) * t / seg), prev.getY(),
                            (int) Math.round(prev.getZ() + (cur.getZ() - prev.getZ()) * t / seg)));
                walked += seg;
                prev = cur;
            }
        }
        return out;
    }

    /** The moored ship was destroyed: look again (its replacement is due after the cooldown). */
    static void wakeShip() {
        if (run != null) run.shipDone = false;
    }

    static void reset() {
        if (run != null) run.release();
        run = null;
    }

    /**
     * True if {@code a} is the better spawn-side port than {@code b}: a port with a village before a bare shore landing
     * ({@link SpawnFlood#LANDING}, nowhere to put the board or the Harbourmaster), then the one nearer spawn.
     */
    static boolean betterSpawnPort(PortSavedData.Node a, PortSavedData.Node b, BlockPos spawn) {
        boolean la = SpawnFlood.LANDING.equals(a.structure()), lb = SpawnFlood.LANDING.equals(b.structure());
        if (la != lb) return lb;
        return Math.hypot(a.village().getX() - spawn.getX(), a.village().getZ() - spawn.getZ())
                <= Math.hypot(b.village().getX() - spawn.getX(), b.village().getZ() - spawn.getZ());
    }

    static void tick(ServerLevel level) {
        int radius = PortsConfig.SPAWN_HARBOUR_RADIUS.get();
        if (radius <= 0) return;
        if (run == null) run = new Run(level, radius);
        run.step();
    }

    private static final class Run {
        final ServerLevel level;
        final BlockPos spawn;
        final State state;
        final long t0 = System.currentTimeMillis();
        int tick, radius, idle, generatedFor = -1;
        boolean gaveUp;
        final Map<Long, Integer> targets = new HashMap<>();   // target start chunk -> tick ticketed (in flight)
        final Set<Long> tried = new HashSet<>();               // targets already ticketed once
        final Set<Long> evaluated = new HashSet<>();           // village candidates earlier rounds took: each widening goes on to the next ones
        final Set<String> pairsTried = new HashSet<>();
        final Map<Long, Landing> landings = new java.util.concurrent.ConcurrentHashMap<>();
        final Set<Long> adopted = new HashSet<>();
        final Set<Long> flooded = new HashSet<>();   // sources already flooded from
        SpawnFlood flood;
        SpawnFlood.Found floodFound;
        long floodSource;
        CompletableFuture<PortSavedData.Route> pairing;
        final Set<ChunkPos> boardTickets = new HashSet<>();   // held until the board (then the ship) is placed (no ping-pong unloads)
        /** Nothing left for the ship to do this session (moored and alive, turned off, or no spot). */
        boolean shipDone;

        Run(ServerLevel level, int radius) {
            this.level = level;
            this.radius = radius;
            this.spawn = level.getSharedSpawnPos();
            this.state = State.get(level);
            if (!state.done) LOG.info("[ports] spawn harbour: looking for a sea route within {} of spawn {}", radius, spawn.toShortString());
        }

        double dist(BlockPos p) {
            return Math.hypot(p.getX() - spawn.getX(), p.getZ() - spawn.getZ());
        }

        void step() {
            if (++tick % EVERY != 0) return;
            PortSavedData data = PortSavedData.get(level);
            if (state.done && state.boardPlaced) {
                if (shipDone) return;
                PortSavedData.Node port = null;
                for (PortSavedData.Node n : data.nodes) if (n.placed() && n.villageKey() == state.spawnPort) port = n;
                SpawnHarbourShip.Step r = SpawnHarbourShip.step(level, state, port, this::ensureLoaded);
                if (r != SpawnHarbourShip.Step.LOADING) releaseBoard();
                shipDone = r == SpawnHarbourShip.Step.DONE;
                return;
            }
            Map<Long, PortSavedData.Node> placed = new HashMap<>();
            for (PortSavedData.Node n : data.nodes) if (n.placed()) placed.put(n.villageKey(), n);

            if (!state.done) {
                if (found(data, placed)) return;
                if (gaveUp) return;
                work(data, placed);
            } else if (!state.boardPlaced) {
                board(placed.get(state.spawnPort));
            }
        }

        /** A verified route between two placed ports, one of them within the current radius of spawn. */
        boolean found(PortSavedData data, Map<Long, PortSavedData.Node> placed) {
            PortSavedData.Node best = null, other = null;
            for (PortSavedData.Route r : data.routes) {
                if (r.verified() != PortSavedData.Route.VERIFIED) continue;
                PortSavedData.Node a = placed.get(r.fromKey()), b = placed.get(r.toKey());
                if (a == null || b == null) continue;
                PortSavedData.Node near = betterSpawnPort(a, b, spawn) ? a : b;
                if (dist(near.village()) > radius) near = near == a ? b : a;
                if (dist(near.village()) > radius) continue;
                if (best == null || betterSpawnPort(near, best, spawn)) { best = near; other = near == a ? b : a; }
            }
            if (best == null) return false;
            state.done = true;
            state.spawnPort = best.villageKey();
            state.setDirty();
            release();
            PortsMod.cancelSpawnGenerate();
            LOG.info("[ports] spawn harbour: sea route ready after {} s: port at {} ({} blocks from spawn) <-> port at {}",
                    (System.currentTimeMillis() - t0) / 1000, best.village().toShortString(), Math.round(dist(best.village())),
                    other.village().toShortString());
            return true;
        }

        void work(PortSavedData data, Map<Long, PortSavedData.Node> placed) {
            boolean busy = PortsMod.generating() || PortManager.jobsPending() > 0 || !data.pending.isEmpty()
                    || RouteVerifier.busy() || PortAdopter.busy() || (pairing != null && !pairing.isDone());

            // 1. evaluate the villages nearest spawn
            if (generatedFor != radius && !PortsMod.generating()) {
                if (PortsMod.startGenerate(level, null, spawn.atY(63), CANDIDATES, radius, evaluated)) {
                    generatedFor = radius;
                    LOG.info("[ports] spawn harbour: evaluating the next {} village candidates nearest spawn within {}", CANDIDATES, radius);
                }
                return;
            }

            // 2. generate the start chunks of route targets of placed ports near spawn
            var cs = level.getChunkSource();
            targets.entrySet().removeIf(en -> {
                ChunkPos cp = new ChunkPos(en.getKey());
                boolean over = cs.getChunkNow(cp.x, cp.z) != null || tick - en.getValue() > TARGET_TIMEOUT;
                if (over) cs.removeRegionTicket(TICKET, cp, 0, cp);
                return over;
            });
            for (PortSavedData.Route r : data.routes) {
                PortSavedData.Node from = placed.get(r.fromKey());
                if (from == null || dist(from.village()) > radius || placed.containsKey(r.toKey())) continue;
                if (data.processed.contains(r.toKey()) || !tried.add(r.toKey())) continue;
                ChunkPos cp = new ChunkPos(r.toKey());
                cs.addRegionTicket(TICKET, cp, 0, cp);
                targets.put(r.toKey(), tick);
                busy = true;
            }
            if (!targets.isEmpty()) busy = true;
            // a route target that was evaluated and got no port is a landing too: the far end of the placed port's own
            // route line is water the solver reached next to that village
            for (PortSavedData.Route r : data.routes) {
                if (!placed.containsKey(r.fromKey()) || placed.containsKey(r.toKey()) || !data.processed.contains(r.toKey())) continue;
                if (landings.containsKey(r.toKey()) || r.polyline().isEmpty()) continue;
                List<BlockPos> rev = new ArrayList<>(r.polyline());
                java.util.Collections.reverse(rev);
                landings.put(r.toKey(), new Landing(r.toKey(), "minecraft:village", r.toVillage(), berths(r.to(), null, List.of(rev))));
            }

            // 3. pair two placed ports near spawn that have no route between them
            if (pairing != null && pairing.isDone()) {
                PortSavedData.Route r = pairing.join();
                pairing = null;
                if (r != null) {
                    data.routes.add(r);
                    data.setDirty();
                    LOG.info("[ports] spawn harbour: paired ports {} -> {} by a new route (class {}, {} blocks, to be verified)",
                            r.fromKey(), r.toKey(), r.maxVesselClass(), r.lengthBlocks());
                }
            }
            if (pairing == null) {
                List<PortSavedData.Node> near = new ArrayList<>();
                for (PortSavedData.Node n : placed.values()) if (dist(n.village()) <= radius) near.add(n);
                int horizon = PortsConfig.HORIZON.get();
                outer:
                for (PortSavedData.Node a : near) {
                    for (PortSavedData.Node b : placed.values()) {
                        if (a == b) continue;
                        String key = Math.min(a.villageKey(), b.villageKey()) + "|" + Math.max(a.villageKey(), b.villageKey());
                        if (pairsTried.contains(key) || linked(data, a.villageKey(), b.villageKey())) continue;
                        if (a.waterAnchor().distManhattan(b.waterAnchor()) > 2 * horizon) continue;
                        pairsTried.add(key);
                        BlockPos from = a.waterAnchor(), to = b.waterAnchor();
                        long ak = a.villageKey(), bk = b.villageKey();
                        BlockPos toVillage = b.village();
                        pairing = CompletableFuture.supplyAsync(() -> {
                            WaterSolver.Route r = new WaterSolver(level).route(from, to, horizon);
                            if (r == null || r.tier() < 1) return null;
                            return new PortSavedData.Route(ak, bk, toVillage, from, to, r.width(), r.depth(), r.tier(), r.length(),
                                    r.line(), PortSavedData.Route.UNVERIFIED);
                        }, net.minecraft.Util.backgroundExecutor());
                        busy = true;
                        break outer;
                    }
                }
            }

            // 4. real-water flood from the spawn-side port (last resort), and the route it found
            if (flood != null) {
                busy = true;
                if (flood.step()) {
                    floodFound = flood.result;
                    flood = null;
                    if (floodFound != null && !placed.containsKey(floodFound.goal().key())) {
                        SpawnFlood.Goal g = floodFound.goal();
                        PortsApi.adoptPort(level, g.key(), g.structure(), g.centre(), List.of(floodFound.berth()), 1);
                    }
                }
            }
            if (floodFound != null) {
                busy = true;
                PortSavedData.Node to = placed.get(floodFound.goal().key());
                if (to != null) {
                    SpawnFlood.Found f = floodFound;
                    floodFound = null;
                    RouteVerifier.Result m = f.measure();
                    data.routes.add(new PortSavedData.Route(floodSource, to.villageKey(), to.village(), f.line().get(0),
                            f.line().get(f.line().size() - 1), m.width(), m.depth(), m.cls(), WaterSolver.length(f.line()),
                            List.copyOf(f.line()), PortSavedData.Route.UNVERIFIED));
                    data.setDirty();
                    LOG.info("[ports] spawn harbour: flood route {} -> {} added (class {}, to be verified)", floodSource, to.villageKey(), m.cls());
                } else if (!PortAdopter.busy()) {
                    LOG.warn("[ports] spawn harbour: flood target {} was not adopted", floodFound.goal().key());
                    floodFound = null;
                }
            }

            // 5. when idle: first adopt landings within the radius (berths without a building), then flood, then widen
            idle = busy ? 0 : idle + 1;
            if (idle < 3) return;
            idle = 0;
            int n = 0;
            List<Landing> ls = new ArrayList<>(landings.values());
            ls.sort(Comparator.comparingDouble(l -> dist(l.village())));
            for (Landing l : ls) {
                if (dist(l.village()) > radius || placed.containsKey(l.key()) || !adopted.add(l.key())) continue;
                PortsApi.adoptPort(level, l.key(), l.structure(), l.village(), l.water(), 1);
                n++;
            }
            if (n > 0) {
                LOG.info("[ports] spawn harbour: no port pair within {}; adopting {} village landing(s) as berths without a building",
                        radius, n);
                return;
            }
            PortSavedData.Node src = null;
            for (PortSavedData.Node p : placed.values())
                if (dist(p.village()) <= radius && !flooded.contains(p.villageKey()) && (src == null || dist(p.village()) < dist(src.village()))) src = p;
            if (src != null) {
                flooded.add(src.villageKey());
                floodSource = src.villageKey();
                List<SpawnFlood.Goal> goals = new ArrayList<>();
                for (Landing l : landings.values()) if (!placed.containsKey(l.key())) goals.add(new SpawnFlood.Goal(l.key(), l.structure(), l.village()));
                for (PortSavedData.Node p : placed.values()) if (p != src) goals.add(new SpawnFlood.Goal(p.villageKey(), p.structure(), p.village()));
                flood = new SpawnFlood(level, src.villageKey(), src.waterAnchor(), goals);
                return;
            }
            int max = PortsConfig.SPAWN_HARBOUR_MAX_RADIUS.get();
            if (radius >= max) {
                gaveUp = true;
                LOG.warn("[ports] spawn harbour: NO sea route within {} of spawn after {} s ({} ports placed, {} villages evaluated)",
                        max, (System.currentTimeMillis() - t0) / 1000, placed.size(), data.processed.size());
                return;
            }
            radius = Math.min(max, radius + STEP);
            LOG.info("[ports] spawn harbour: no sea route yet ({} ports placed); widening to {}", placed.size(), radius);
        }

        boolean linked(PortSavedData data, long a, long b) {
            for (PortSavedData.Route r : data.routes)
                if ((r.fromKey() == a && r.toKey() == b) || (r.fromKey() == b && r.toKey() == a))
                    if (r.verified() != PortSavedData.Route.REJECTED) return true;
            return false;
        }

        void board(PortSavedData.Node n) {
            if (n == null) return;
            if (!ModList.get().isLoaded("tradewind_contracts")) {
                state.boardPlaced = true;
                state.setDirty();
                return;
            }
            Boolean r = SpawnHarbourBoard.place(level, n, this::ensureLoaded);
            if (r == null) return; // chunk still loading
            state.boardPlaced = true;
            state.setDirty();
            releaseBoard();
        }

        void releaseBoard() {
            for (ChunkPos cp : boardTickets) level.getChunkSource().removeRegionTicket(TICKET, cp, 0, cp);
            boardTickets.clear();
        }

        /**
         * True if the chunk at pos is loaded; otherwise tickets it and returns false. Every chunk of the walk stays
         * ticketed until the board is placed: releasing one ticket per new chunk let the walk's first chunk unload while
         * the next loaded, forever (seed 8675309: an adopted spawn-side port in unloaded terrain, no board in 9 min).
         */
        boolean ensureLoaded(BlockPos p) {
            ChunkPos cp = new ChunkPos(p);
            if (boardTickets.add(cp)) level.getChunkSource().addRegionTicket(TICKET, cp, 0, cp);
            return level.getChunkSource().getChunkNow(cp.x, cp.z) != null;
        }

        void release() {
            if (flood != null) { flood.release(); flood = null; }
            var cs = level.getChunkSource();
            for (long k : targets.keySet()) { ChunkPos cp = new ChunkPos(k); cs.removeRegionTicket(TICKET, cp, 0, cp); }
            targets.clear();
            releaseBoard();
        }
    }

    /**
     * World data: whether the spawn sea route exists, its spawn-side port, whether its board is placed, and its moored
     * ship ({@link SpawnHarbourShip}: uuid, where it was moored, when it was destroyed (-1 = not), how many were moored).
     */
    static final class State extends SavedData {
        static final String NAME = "tradewind_harbors_spawn_harbour";
        static final SavedData.Factory<State> FACTORY = new SavedData.Factory<>(State::new, State::load, null);
        boolean done, boardPlaced, shipGaveUp;
        long spawnPort;
        java.util.UUID ship;
        BlockPos shipAt;
        long shipGoneAt = -1;
        int shipsMoored;

        static State get(ServerLevel level) { return PortsMod.savedData(level, FACTORY, NAME, "ports_spawn_harbour"); }

        static State load(CompoundTag t, HolderLookup.Provider p) {
            State s = new State();
            s.done = t.getBoolean("done");
            s.boardPlaced = t.getBoolean("boardPlaced");
            s.spawnPort = t.getLong("spawnPort");
            if (t.hasUUID("ship")) s.ship = t.getUUID("ship");
            if (t.contains("shipAt")) s.shipAt = BlockPos.of(t.getLong("shipAt"));
            s.shipGoneAt = t.contains("shipGoneAt") ? t.getLong("shipGoneAt") : -1;
            s.shipsMoored = t.getInt("shipsMoored");
            s.shipGaveUp = t.getBoolean("shipGaveUp");
            return s;
        }

        @Override
        public CompoundTag save(CompoundTag t, HolderLookup.Provider p) {
            t.putBoolean("done", done);
            t.putBoolean("boardPlaced", boardPlaced);
            t.putLong("spawnPort", spawnPort);
            if (ship != null) t.putUUID("ship", ship);
            if (shipAt != null) t.putLong("shipAt", shipAt.asLong());
            t.putLong("shipGoneAt", shipGoneAt);
            t.putInt("shipsMoored", shipsMoored);
            t.putBoolean("shipGaveUp", shipGaveUp);
            return t;
        }
    }

    private SpawnHarbour() {}
}
