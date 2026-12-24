package io.github.connerkward.ports;

import com.mojang.logging.LogUtils;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.Heightmap;
import net.neoforged.fml.ModList;
import org.slf4j.Logger;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * MM-D507 Q195 A: villages standing on open water (joshie:village_ocean, mr_tidal_towns villages, anything whose centre is on deep water) are
 * ADOPTED as harbours through {@link PortsApi#adoptPort} instead of being "no port". Berths = the ends of the village's own boardwalk / dock pieces
 * ({@link PortManager#dockEnds}); {@link PortAdopter} keeps those whose water meets a tier bar, so only ends that reach tier-depth water count.
 * Once adopted, {@link #pump} dresses the berth lightly in the village's palette: two mooring posts on the deck, a harbour board (Contracts and Crates, when
 * loaded) and one moored ship (Small Ships cog, when loaded). Idempotent: {@link PortSavedData#dressedWater} records the villages done.
 */
final class WaterVillageDressing {
    static final Logger LOG = LogUtils.getLogger();
    static final TicketType<ChunkPos> TICKET = TicketType.create("ports_water_village", Comparator.comparingLong(ChunkPos::toLong));
    static final long TIMEOUT_TICKS = 20 * 60 * 10;

    private static Long active;
    private static ChunkPos activeChunk;
    private static long activeSince;

    private WaterVillageDressing() {}

    static synchronized void reset() { active = null; activeChunk = null; }

    /** Berth candidates for a water village: its dock ends, else a ring of sea-level columns around its centre (the adopter measures which are water). */
    static List<BlockPos> berths(List<BlockPos> dockEnds, BlockPos centre, int sea) {
        List<BlockPos> out = new ArrayList<>(dockEnds);
        out.add(new BlockPos(centre.getX(), sea, centre.getZ()));
        for (int r : new int[]{8, 16, 24})
            for (int[] d : new int[][]{{1, 0}, {-1, 0}, {0, 1}, {0, -1}})
                out.add(new BlockPos(centre.getX() + d[0] * r, sea, centre.getZ() + d[1] * r));
        return out;
    }

    static void adopt(ServerLevel level, PortSavedData data, PortManager.Job j) {
        int sea = level.getSeaLevel();
        BlockPos c = new BlockPos(j.center().getX(), sea, j.center().getZ());
        List<BlockPos> berths = berths(j.dockEnds(), c, sea);
        int cap = Math.max(1, PortStyle.maxTier(j.buildings()));
        data.waterVillages.add(j.startChunk());
        data.adoptedDocks.add(j.startChunk());   // dressed here; no stamped dock beside a village that already stands in the water
        data.setDirty();
        boolean ok = PortsApi.adoptPort(level, j.startChunk(), j.structure(), c, berths, cap);
        PortManager.LOG.info("[ports] village {} (key {}) stands on open water -> adoptPort {} with {} berth candidate(s) ({} from its own dock/boardwalk pieces), size cap T{}",
                j.center().toShortString(), j.startChunk(), ok ? "queued" : "REFUSED", berths.size(), j.dockEnds().size(), cap);
    }

    /** Server tick (from {@link PortManager#tick}): one adopted water village at a time. */
    static synchronized void pump(ServerLevel level, PortSavedData data) {
        if (data.waterVillages.isEmpty() || !PortsConfig.ADOPT_WATER_VILLAGES.get()) return;
        var cs = level.getChunkSource();
        if (active == null) {
            for (long k : data.waterVillages.toLongArray()) {
                if (data.dressedWater.contains(k)) continue;
                PortSavedData.Node n = PortsApi.adopted(level, k).orElse(null);
                if (n == null) {
                    if (!PortAdopter.busy()) { data.dressedWater.add(k); data.setDirty(); }   // measured and refused (no berth met T1): nothing to dress
                    continue;
                }
                active = k;
                activeSince = level.getGameTime();
                activeChunk = new ChunkPos(n.waterAnchor());
                cs.addRegionTicket(TICKET, activeChunk, 1, activeChunk);
                return;
            }
            return;
        }
        PortSavedData.Node n = PortsApi.adopted(level, active).orElse(null);
        ChunkPos ac = activeChunk;
        if (n == null) { release(level); return; }
        boolean loaded = true;
        for (int dx = -1; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++) if (cs.getChunkNow(ac.x + dx, ac.z + dz) == null) loaded = false;
        if (!loaded) {
            if (level.getGameTime() - activeSince > TIMEOUT_TICKS) { data.dressedWater.add(active); data.setDirty(); release(level); }
            return;
        }
        String log;
        try {
            log = dress(level, n);
        } catch (RuntimeException e) {
            log = "FAILED " + e;
            LOG.error("[ports] water village dressing at {} failed", n.waterAnchor().toShortString(), e);
        }
        LOG.info("[ports] water village {} dressed at berth {}: {}", n.villageKey(), n.waterAnchor().toShortString(), log);
        data.dressedWater.add(active);
        data.setDirty();
        release(level);
    }

    private static void release(ServerLevel level) {
        if (activeChunk != null) level.getChunkSource().removeRegionTicket(TICKET, activeChunk, 1, activeChunk);
        activeChunk = null;
        active = null;
    }

    /** Mooring posts, harbour board, one ship berth. */
    static String dress(ServerLevel level, PortSavedData.Node n) {
        int sea = level.getSeaLevel();
        BlockPos a = n.waterAnchor();
        String style = Palettes.known(Palettes.styleId(n.structure(), null, n.biome(), Palettes.loadedMods()));
        Block post = HarbourKit.role(style, "log");
        StringBuilder sb = new StringBuilder("style ").append(style);
        // 1. mooring posts: deck columns within 8 of the berth that touch water, closest first, at least 3 apart
        List<BlockPos> posts = new ArrayList<>();
        for (int r = 1; r <= 8 && posts.size() < 2; r++)
            for (int dx = -r; dx <= r && posts.size() < 2; dx++)
                for (int dz = -r; dz <= r && posts.size() < 2; dz++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != r) continue;
                    int x = a.getX() + dx, z = a.getZ() + dz;
                    int y = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
                    BlockPos p = new BlockPos(x, y, z), floor = p.below();
                    if (y <= sea || y > sea + 3 || !level.getFluidState(floor).isEmpty()) continue;
                    if (!level.getBlockState(floor).isFaceSturdy(level, floor, Direction.UP)) continue;
                    if (!level.getBlockState(p).isAir() || !level.getBlockState(p.above()).isAir() || !level.getBlockState(p.above(2)).isAir()) continue;
                    if (!touchesWater(level, p)) continue;
                    boolean near = false;
                    for (BlockPos q : posts) if (q.distManhattan(p) < 3) near = true;
                    if (near) continue;
                    posts.add(p);
                }
        for (BlockPos p : posts) {
            level.setBlock(p, post.defaultBlockState(), 2);
            level.setBlock(p.above(), post.defaultBlockState(), 2);
            level.setBlock(p.above(2), Blocks.LANTERN.defaultBlockState(), 2);
        }
        sb.append("; ").append(posts.size()).append(" mooring post(s)");
        // 2. harbour board (Contracts and Crates' contract board, WATER) on the nearest standable deck toward the village
        if (ModList.get().isLoaded("tradewind_contracts")) {
            Boolean b = SpawnHarbourBoard.place(level, n, pos -> level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4) != null);
            sb.append("; board ").append(b == null ? "pending" : b ? "placed" : "no spot");
        } else sb.append("; board skipped (tradewind_contracts not loaded)");
        // 3. one ship berth: a Small Ships cog on open water beside the berth
        if (ModList.get().isLoaded("smallships")) {
            BlockPos spot = null;
            search:
            for (int r = 3; r <= SpawnHarbourShip.SEARCH; r++)
                for (int dx = -r; dx <= r; dx++)
                    for (int dz = -r; dz <= r; dz++) {
                        if (Math.max(Math.abs(dx), Math.abs(dz)) != r) continue;
                        if (SpawnHarbourShip.open(level, a.getX() + dx, a.getZ() + dz, sea)) { spot = new BlockPos(a.getX() + dx, sea - 1, a.getZ() + dz); break search; }
                    }
            EntityType<?> type = EntityType.byString(SpawnHarbourShip.SHIP).orElse(null);
            Entity ship = spot == null || type == null ? null : type.create(level);
            if (ship != null) {
                double vx = a.getX() - n.village().getX(), vz = a.getZ() - n.village().getZ();
                float yaw = (vx == 0 && vz == 0) ? 0f : (float) Math.toDegrees(Math.atan2(-vx, vz));
                ship.moveTo(spot.getX() + 0.5, sea - 0.4, spot.getZ() + 0.5, yaw, 0f);
                sb.append("; ship ").append(level.addFreshEntity(ship) ? "moored at " + spot.toShortString() : "not added");
            } else sb.append("; ship: no open water within ").append(SpawnHarbourShip.SEARCH);
        } else sb.append("; ship skipped (smallships not loaded)");
        return sb.toString();
    }

    private static boolean touchesWater(ServerLevel level, BlockPos p) {
        for (Direction d : Direction.Plane.HORIZONTAL) if (level.getFluidState(p.relative(d).below()).is(FluidTags.WATER)) return true;
        return false;
    }
}
