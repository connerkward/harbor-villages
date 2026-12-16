package io.github.connerkward.ports;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureStart;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Docks for adopted bare villages (DECISIONS 2026-12-07, Conner: "Yes make that ports mod change!"). An adopted harbour
 * ({@link PortsApi#adoptPort}) gets no structure of its own, so a plain village handed over by a bridge mod was a "-port"
 * with a bare shoreline. When the adopted structure has no harbour pieces of its own (a {@code minecraft:village}, a modded
 * village without a dock), this queues one of ports' own port pieces ({@code port_t<tier>_<style>}, tier = the node's
 * tier = min(size cap, measured)) at the node's anchor berth. The queued dock goes through the same pipeline as every
 * ports port ({@link PortManager#pumpSite}: chunk tickets, real-terrain site search on a worker, building/channel guards,
 * terraform, pilings, port guards), so it never blocks the server thread.
 *
 * <p>Runs as a pass from the server tick: every adopted node not yet decided is checked once (this also covers harbours
 * adopted before this feature, e.g. Umberport, at the next restart). Decided keys are saved in {@link PortSavedData#adoptedDocks},
 * so the pass is idempotent. Harbour towns from other mods always have their own docks and are skipped without loading anything.
 */
final class AdoptedDocks {
    static final TicketType<ChunkPos> TICKET = TicketType.create("ports_adopted_dock", Comparator.comparingLong(ChunkPos::toLong));
    /** Jigsaw element names that mean the structure already has a harbour of its own. */
    static final Pattern HARBOUR_PIECE = Pattern.compile("dock|pier|harbo|wharf|jetty|quay|boathouse|marina", Pattern.CASE_INSENSITIVE);
    static final long WAIT_LOG_MS = 60_000;
    /** Built (not natural) blocks that make a quay or pier at the berth: a canal-city basin quay, a stone wharf, a plank jetty. */
    static final Pattern QUAY_BLOCK = Pattern.compile(
            "brick|polished|smooth_stone|cut_|chiseled|cobblestone|_planks|_slab|_stairs|_wall$|_fence|_log$|stripped_|concrete|quartz|terracotta");
    /** Built blocks within QUAY_RADIUS of the anchor berth, from sea level - 1 to sea level + 2, that mean "already has a quay". */
    static final int QUAY_RADIUS = 4, QUAY_MIN_BLOCKS = 6;

    enum Verdict { BUILD, SKIP_FOREIGN_HARBOUR, SKIP_HAS_HARBOUR_PIECES }

    private static Long active;
    private static ChunkPos activeChunk, anchorChunk;
    private static long activeSince, lastWaitLog;
    private static boolean announced;

    private AdoptedDocks() {}

    static synchronized void reset() {
        active = null;
        activeChunk = null;
        announced = false;
    }

    /** Structures from mods whose harbours always carry their own docks (decided from the id, nothing loaded). */
    static boolean foreignHarbourStructure(String structureId) {
        return structureId != null && (structureId.startsWith("pirates_n_ships:") || PortTown.ID.equals(structureId));   // the port town has its own dock head
    }

    static boolean hasHarbourPieces(List<String> pieceNames) {
        for (String n : pieceNames) if (HARBOUR_PIECE.matcher(n).find()) return true;
        return false;
    }

    static boolean quayBlock(String blockId) {
        return QUAY_BLOCK.matcher(blockId).find();
    }

    static Verdict decide(String structureId, List<String> pieceNames) {
        if (foreignHarbourStructure(structureId)) return Verdict.SKIP_FOREIGN_HARBOUR;
        if (structureId != null && structureId.contains("canal")) return Verdict.SKIP_HAS_HARBOUR_PIECES;
        if (hasHarbourPieces(pieceNames)) return Verdict.SKIP_HAS_HARBOUR_PIECES;
        return Verdict.BUILD;
    }

    /** Template id of the dock for a node of {@code tier} (1..3) in {@code style} (biome style, maybe {@code _ruined}). */
    static String dockId(int tier, String style) {
        return "port_t" + Math.max(1, Math.min(3, tier)) + "_" + style;
    }

    /** Adopted nodes the pass has not decided yet, in graph order. */
    static List<PortSavedData.Node> undecided(PortSavedData data) {
        List<PortSavedData.Node> out = new ArrayList<>();
        for (PortSavedData.Node n : data.nodes)
            if (PortsApi.ADOPTED.equals(n.style()) && !data.adoptedDocks.contains(n.villageKey())) out.add(n);
        return out;
    }

    /** Server tick (from {@link PortManager#tick}): one adopted node at a time, its start chunk loaded with our own ticket. */
    static synchronized void pump(ServerLevel level, PortSavedData data) {
        if (!PortsConfig.ADOPTED_DOCKS_ENABLED.get()) return;
        if (!announced) {
            announced = true;
            long adopted = data.nodes.stream().filter(n -> PortsApi.ADOPTED.equals(n.style())).count();
            PortManager.LOG.info("[ports] adopted docks pass: {} adopted harbour(s), {} already decided, {} to check",
                    adopted, adopted - undecided(data).size(), undecided(data).size());
        }
        var cs = level.getChunkSource();
        if (active == null) {
            List<PortSavedData.Node> todo = undecided(data);
            if (todo.isEmpty()) return;
            PortSavedData.Node n = todo.get(0);
            if (foreignHarbourStructure(n.structure())) {
                finish(data, n, "skipped: " + n.structure() + " has its own docks");
                return;
            }
            active = n.villageKey();
            activeChunk = new ChunkPos(n.villageKey());
            anchorChunk = new ChunkPos(n.waterAnchor());
            activeSince = lastWaitLog = System.currentTimeMillis();
            cs.addRegionTicket(TICKET, activeChunk, 0, activeChunk);   // level 33 = FULL; never a synchronous load
            cs.addRegionTicket(TICKET, anchorChunk, 1, anchorChunk);   // the berth and its neighbours (quay scan radius 4)
            return;
        }
        PortSavedData.Node n = data.nodes.stream().filter(x -> x.villageKey() == active && PortsApi.ADOPTED.equals(x.style()))
                .findFirst().orElse(null);
        if (n == null) { release(level); return; }
        LevelChunk ch = cs.getChunkNow(activeChunk.x, activeChunk.z);
        boolean berthLoaded = true;
        BlockPos w = n.waterAnchor();
        for (int dx = -QUAY_RADIUS; dx <= QUAY_RADIUS; dx += QUAY_RADIUS)
            for (int dz = -QUAY_RADIUS; dz <= QUAY_RADIUS; dz += QUAY_RADIUS)
                if (cs.getChunkNow((w.getX() + dx) >> 4, (w.getZ() + dz) >> 4) == null) berthLoaded = false;
        if (ch == null || !berthLoaded) {
            long now = System.currentTimeMillis();
            if (now - lastWaitLog > WAIT_LOG_MS) {
                lastWaitLog = now;
                PortManager.LOG.info("[ports] adopted dock: {} {} waiting for its start chunk ({} s)", n.structure(), n.villageKey(),
                        (now - activeSince) / 1000);
            }
            return;
        }
        StructureStart start = startOf(level, ch, n.structure());
        int quay = quayBlocks(level, w);
        release(level);
        if (quay >= QUAY_MIN_BLOCKS) {
            finish(data, n, "skipped: " + quay + " built quay/pier blocks within " + QUAY_RADIUS + " of the anchor berth " + w.toShortString());
            return;
        }
        if (start == null) {
            finish(data, n, "skipped: no " + n.structure() + " start in chunk " + new ChunkPos(n.villageKey()));
            return;
        }
        List<String> pieces = new ArrayList<>();
        for (StructurePiece pc : start.getPieces())
            if (pc instanceof PoolElementStructurePiece pe) pieces.add(pe.getElement().toString());
        Verdict v = decide(n.structure(), pieces);
        if (v != Verdict.BUILD) {
            finish(data, n, "skipped: " + n.structure() + " has harbour pieces of its own");
            return;
        }
        String style = PortManager.styleOf(level, n.structure(), start, n.village()) + (PortManager.isRuined(start) ? "_ruined" : "");
        String id = dockId(n.tier(), style);
        if (PortManager.sidecar(id) == null) {
            finish(data, n, "skipped: no port piece " + id);
            return;
        }
        PortManager.Plan plan = PortManager.plan(new PortManager.Job(n.villageKey(), n.village(), style, n.structure()), n.quay(), n.tier());
        data.pending.add(new PortSavedData.Pending(plan.origin(), plan.rot().ordinal(), id, n.quay()));
        finish(data, n, "QUEUED " + id + " at anchor berth " + n.waterAnchor().toShortString() + " (" + pieces.size()
                + " village pieces, none a harbour); placed by the port pipeline");
    }

    private static void finish(PortSavedData data, PortSavedData.Node n, String what) {
        data.adoptedDocks.add(n.villageKey());
        data.setDirty();
        PortManager.LOG.info("[ports] adopted dock: {} {} village {} T{} -> {}", n.structure(), n.villageKey(),
                n.village().toShortString(), n.tier(), what);
    }

    private static void release(ServerLevel level) {
        if (activeChunk != null) level.getChunkSource().removeRegionTicket(TICKET, activeChunk, 0, activeChunk);
        if (anchorChunk != null) level.getChunkSource().removeRegionTicket(TICKET, anchorChunk, 1, anchorChunk);
        active = null;
        activeChunk = null;
        anchorChunk = null;
    }

    /** Built quay/pier blocks around the anchor berth (loaded chunks only; server thread, 9 x 9 x 4 reads). */
    static int quayBlocks(ServerLevel level, BlockPos berth) {
        int sea = level.getSeaLevel(), n = 0;
        BlockPos.MutableBlockPos mp = new BlockPos.MutableBlockPos();
        for (int dx = -QUAY_RADIUS; dx <= QUAY_RADIUS; dx++)
            for (int dz = -QUAY_RADIUS; dz <= QUAY_RADIUS; dz++)
                for (int y = sea - 1; y <= sea + 2; y++) {
                    var st = level.getBlockState(mp.set(berth.getX() + dx, y, berth.getZ() + dz));
                    if (!st.isAir() && quayBlock(net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(st.getBlock()).toString())) n++;
                }
        return n;
    }

    private static StructureStart startOf(ServerLevel level, LevelChunk ch, String structureId) {
        var reg = level.registryAccess().registryOrThrow(Registries.STRUCTURE);
        StructureStart village = null;
        for (Map.Entry<Structure, StructureStart> en : ch.getAllStarts().entrySet()) {
            if (!en.getValue().isValid()) continue;
            var key = reg.getKey(en.getKey());
            if (key != null && key.toString().equals(structureId)) return en.getValue();
            // landings are recorded as the generic "minecraft:village"; the start itself is minecraft:village_plains etc.
            if (village == null && reg.getResourceKey(en.getKey()).flatMap(reg::getHolder).map(WaterSolver::isPortSite).orElse(false))
                village = en.getValue();
        }
        return village;
    }

    /**
     * Things an adopted harbour already has that a dock must not be built over: every block entity near sea level in the
     * box (the spawn harbour's contract board, chests, signs) and every non-living entity on or by the water (a moored
     * Small Ships cog, boats), each inflated by 3 blocks. Server thread; reads loaded chunks only.
     */
    static List<net.minecraft.world.level.levelgen.structure.BoundingBox> keepClear(ServerLevel level, int cx0, int cz0, int cx1, int cz1) {
        List<net.minecraft.world.level.levelgen.structure.BoundingBox> out = new ArrayList<>();
        int sea = level.getSeaLevel();
        var cs = level.getChunkSource();
        for (int cx = cx0; cx <= cx1; cx++)
            for (int cz = cz0; cz <= cz1; cz++) {
                LevelChunk ch = cs.getChunkNow(cx, cz);
                if (ch == null) continue;
                for (BlockPos p : ch.getBlockEntitiesPos())
                    if (p.getY() >= sea - 4 && p.getY() <= sea + 12)
                        out.add(new net.minecraft.world.level.levelgen.structure.BoundingBox(p).inflatedBy(3));
            }
        var area = new net.minecraft.world.phys.AABB(cx0 << 4, sea - 4, cz0 << 4, (cx1 + 1) << 4, sea + 12, (cz1 + 1) << 4);
        for (net.minecraft.world.entity.Entity e : level.getEntities((net.minecraft.world.entity.Entity) null, area,
                e -> !(e instanceof net.minecraft.world.entity.LivingEntity)))
            out.add(net.minecraft.world.level.levelgen.structure.BoundingBox.fromCorners(
                    BlockPos.containing(e.getBoundingBox().minX, e.getBoundingBox().minY, e.getBoundingBox().minZ),
                    BlockPos.containing(e.getBoundingBox().maxX, e.getBoundingBox().maxY, e.getBoundingBox().maxZ)).inflatedBy(3));
        return out;
    }

    /** Status lines for {@code /ports adopteddocks}. */
    static List<String> status(PortSavedData data) {
        List<String> out = new ArrayList<>();
        for (PortSavedData.Node n : data.nodes) {
            if (!PortsApi.ADOPTED.equals(n.style())) continue;
            boolean queued = data.pending.stream().anyMatch(p -> p.quay().equals(n.quay()));
            boolean built = !n.quay().equals(n.waterAnchor());
            String s = built ? "dock built, quay " + n.quay().toShortString()
                    : queued ? "dock queued" : data.adoptedDocks.contains(n.villageKey()) ? "decided, no dock" : "not checked yet";
            out.add(" " + n.structure() + " key " + n.villageKey() + " village " + n.village().toShortString() + " T" + n.tier()
                    + " anchor " + n.waterAnchor().toShortString() + ": " + s);
        }
        return out;
    }

    /** Re-check one adopted node (op command): forget its decision; a dock already built is not built twice. */
    static boolean recheck(PortSavedData data, long key) {
        for (PortSavedData.Node n : data.nodes)
            if (n.villageKey() == key && PortsApi.ADOPTED.equals(n.style())) {
                if (!n.quay().equals(n.waterAnchor())) return false;
                if (data.pending.stream().anyMatch(p -> p.quay().equals(n.quay()))) return false;
                data.adoptedDocks.remove(key);
                data.setDirty();
                return true;
            }
        return false;
    }

}
