package io.github.connerkward.ports;

import com.mojang.logging.LogUtils;
import net.minecraft.Util;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BiomeTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import net.neoforged.neoforge.event.level.ChunkEvent;
import org.slf4j.Logger;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Comparator;
import java.util.HashMap;
import net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

/**
 * River mills: at most one mill house per village, on the bank of a RIVER within {@code riverMillVillageRadius} of the village, with a leat
 * running along the bank and a Create large water wheel over it (template {@code tradewind_harbor_villages:river_mill_plains}, restyled by {@link PaletteSwapProcessor}, built by
 * {@code tools/village-mill/build_river_mill.py}). Sibling of {@link PortManager}: same trigger (village structure start on chunk load),
 * same chunk-ticket load, snapshot, worker search and server-thread placement, same {@link ChannelGuard} (a T2/T3 lane and a 3-wide
 * rowboat lane stay open). A river is the river biome ({@code is_river}) with water in it; sea and lakes never count.
 *
 * <p>Why the wheel turns: river water here is still, and a Create wheel only turns on FLOWING water. The template's leat takes water from the
 * river through an intake in a low stone wall (one source), runs it along the bank through a 1-block weir under the wheel and back into the
 * river through a tailrace mouth. Water levels are laid as the fixed point of the fluid rules. The leat is symmetric along the bank, so the
 * template is placed in 4 rotations and 2 mirrors (FRONT_BACK reverses the flow); the wheel reads FlowScore of either sign.
 */
public final class RiverMill {
    private RiverMill() {}
    static final Logger LOG = LogUtils.getLogger();

    // ---- template frame (build_mill.py, river=True). x east, z south, local north (z small) is the water side ----
    static final int G = 3;                      // floor layer; world floor y = the river's top water block y (banks here are flush with it)
    static final int SX = 13, SY = 14, SZ = 12;  // template extent: x along the bank, z away from the river (river is z <= 1)
    static final int NEIGHBOUR_CHUNKS = 10;      // how far a village start is looked for round a mill
    static final int CX = 6, WZ = 3;             // wheel column on the leat row; the river cell it faces is (6,1)
    static final int SEARCH_PAD = 18;            // house reach beyond the radius
    static final int PATH_MAX = 28;

    record Job(long key, BoundingBox village, BlockPos center, String style) {}

    private static final Deque<Job> jobs = new ArrayDeque<>();
    private static final Set<Long> inFlight = new HashSet<>();
    private static Site site;

    static final net.minecraft.server.level.TicketType<ChunkPos> TICKET =
            net.minecraft.server.level.TicketType.create("ports_river_mill", Comparator.comparingLong(ChunkPos::toLong));

    static void reset() {
        if (site != null) site.release();
        site = null;
        jobs.clear();
        inFlight.clear();
    }

    // ---- 1. village detection (same as PortManager.onChunkLoad) ----
    public static void onChunkLoad(ChunkEvent.Load e) {
        if (!(e.getLevel() instanceof ServerLevel level) || level.dimension() != Level.OVERWORLD) return;
        if (!PortsConfig.RIVER_MILL_ENABLED.get()) return;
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
            if (data.millDone.contains(key) || !inFlight.add(key)) continue;
            BoundingBox bb = ss.getBoundingBox();
            if (PortManager.isRuined(ss)) { inFlight.remove(key); data.millDone.add(key); data.setDirty(); continue; }
            String sid = reg.getKey(en.getKey()) == null ? "?" : reg.getKey(en.getKey()).toString();
            String style = PortManager.styleOf(level, sid, ss, bb.getCenter());
            LOG.info("[ports] river mill: village {} ({}) style {}", bb.getCenter().toShortString(), sid, style);
            jobs.add(new Job(key, bb, bb.getCenter(), style));
        }
    }

    // ---- 2. per-tick pump (server thread) ----
    enum Stage { LOAD, SEARCH }

    static final class Site {
        final ServerLevel level;
        final Job job;
        final int cx0, cz0, cx1, cz1;
        final List<ChunkPos> ticketed = new ArrayList<>(), waitFor = new ArrayList<>();
        int cursor;
        Stage stage = Stage.LOAD;
        CompletableFuture<Result> search;
        Snap snap;
        final long t0 = System.currentTimeMillis();
        long tLoaded;

        Site(ServerLevel level, Job job) {
            this.level = level;
            this.job = job;
            int reach = PortsConfig.RIVER_MILL_VILLAGE_RADIUS.get() + SEARCH_PAD;
            cx0 = (job.village().minX() - reach) >> 4; cx1 = (job.village().maxX() + reach) >> 4;
            cz0 = (job.village().minZ() - reach) >> 4; cz1 = (job.village().maxZ() + reach) >> 4;
        }

        void ticket(ChunkPos cp) {
            level.getChunkSource().addRegionTicket(TICKET, cp, 0, cp);
            ticketed.add(cp);
        }

        void release() {
            for (ChunkPos cp : ticketed) level.getChunkSource().removeRegionTicket(TICKET, cp, 0, cp);
            ticketed.clear();
        }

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

    record Cand(double score, Rotation rot, Mirror mir, BlockPos origin, int surface, List<BlockPos> path, String why) {}
    record Result(Cand cand, int[] why, int wheelSpots, long ms) {}

    public static void tick(ServerLevel level) {
        if (!PortsConfig.RIVER_MILL_ENABLED.get()) return;
        PortSavedData data = PortSavedData.get(level);
        Site s = site;
        if (s == null) {
            Job j = jobs.poll();
            if (j == null) return;
            if (data.millDone.contains(j.key())) { inFlight.remove(j.key()); return; }
            if (!riverBiomeNear(level, j)) { finish(data, j, "no river biome within reach"); return; }
            s = site = new Site(level, j);
            for (int cx = s.cx0; cx <= s.cx1; cx++)
                for (int cz = s.cz0; cz <= s.cz1; cz++) {
                    ChunkPos cp = new ChunkPos(cx, cz);
                    s.ticket(cp);
                    s.waitFor.add(cp);
                }
            return;
        }
        if (s.level != level) return;
        switch (s.stage) {
            case LOAD -> {
                if (!s.loaded()) return;
                s.tLoaded = System.currentTimeMillis();
                Snap snap = snapshot(level, s);
                List<BoundingBox> all = PortManager.buildingBoxes(level, s.cx0, s.cz0, s.cx1, s.cz1, true);
                List<BoundingBox> blocked = PortManager.buildingBoxes(level, s.cx0, s.cz0, s.cx1, s.cz1, false);
                List<BoundingBox> streets = new ArrayList<>();
                for (BoundingBox b : all) if (!blocked.contains(b)) streets.add(b);
                List<BlockPos> quays = new ArrayList<>();
                for (PortSavedData.Node n : data.nodes) quays.add(n.quay());
                Site fs = s;
                int radius = PortsConfig.RIVER_MILL_VILLAGE_RADIUS.get();
                if (PortsConfig.STREAM_MILL_ENABLED.get() && StreamMill.createLoaded() && placeStream(level, data, s, snap, blocked, streets, quays, radius)) {
                    s.release();
                    site = null;
                    return;
                }
                s.search = CompletableFuture.supplyAsync(() -> {
                    long t = System.currentTimeMillis();
                    int[] why = new int[8];
                    int[] spots = new int[1];
                    Cand c = find(fs.job, snap, blocked, streets, quays, why, spots, radius);
                    return new Result(c, why, spots[0], System.currentTimeMillis() - t);
                }, Util.backgroundExecutor());
                s.stage = Stage.SEARCH;
            }
            case SEARCH -> {
                if (!s.search.isDone()) return;
                Result r;
                try {
                    r = s.search.join();
                } catch (Throwable t) {
                    LOG.error("[ports] river mill search failed for village {}", s.job.center().toShortString(), t);
                    s.release();
                    site = null;
                    finish(data, s.job, "search error");
                    return;
                }
                try {
                    if (r.cand() == null) {
                        int[] w = r.why();
                        finish(data, s.job, String.format("no site (river wheel spots %d; rejected: %d wheel water, %d bank, %d porch, %d too far, %d overlaps village or port, %d no street path, %d would block a boat lane / channel) [chunks %d, load %d ms, search %d ms]",
                                r.wheelSpots(), w[0], w[1], w[2], w[3], w[4], w[5], w[6], s.waitFor.size(), s.tLoaded - s.t0, r.ms()));
                    } else {
                        place(level, data, s.job, r.cand());
                        data.millDone.add(s.job.key());
                        data.setDirty();
                        inFlight.remove(s.job.key());
                    }
                } finally {
                    s.release();
                    site = null;
                }
            }
        }
    }

    static void finish(PortSavedData data, Job j, String why) {
        data.millDone.add(j.key());
        data.setDirty();
        inFlight.remove(j.key());
        LOG.info("[ports] river mill: village {} (key {}, {}) -> none: {}", j.center().toShortString(), j.key(), j.style(), why);
    }

    /** Cheap prefilter on the noise biome source (no chunks): any is_river biome within reach of the village? */
    static boolean riverBiomeNear(ServerLevel level, Job j) {
        int reach = PortsConfig.RIVER_MILL_VILLAGE_RADIUS.get() + SEARCH_PAD;
        var cs = level.getChunkSource();
        var src = cs.getGenerator().getBiomeSource();
        var sampler = cs.randomState().sampler();
        int y = level.getSeaLevel() - 8;
        BoundingBox v = j.village();
        for (int x = v.minX() - reach; x <= v.maxX() + reach; x += 8)
            for (int z = v.minZ() - reach; z <= v.maxZ() + reach; z += 8) {
                Holder<Biome> b = src.getNoiseBiome(QuartPos.fromBlock(x), QuartPos.fromBlock(y), QuartPos.fromBlock(z), sampler);
                if (b.is(BiomeTags.IS_RIVER)) return true;
            }
        return false;
    }

    // ---- 3. snapshot ----
    static final class Snap {
        final int x0, z0, w, d;
        final int[] ws, of;          // first free y above the WORLD_SURFACE / OCEAN_FLOOR top block
        final BitSet water, river;   // top surface block is water / and in a river biome
        Snap(int x0, int z0, int w, int d) {
            this.x0 = x0; this.z0 = z0; this.w = w; this.d = d;
            ws = new int[w * d]; of = new int[w * d]; water = new BitSet(w * d); river = new BitSet(w * d);
        }
        boolean in(int x, int z) { return x >= x0 && x < x0 + w && z >= z0 && z < z0 + d; }
        int idx(int x, int z) { return (z - z0) * w + (x - x0); }
        boolean isWater(int x, int z) { return in(x, z) && water.get(idx(x, z)); }
        boolean isRiver(int x, int z) { return in(x, z) && river.get(idx(x, z)); }
        int top(int x, int z) { return ws[idx(x, z)] - 1; }                       // top block y of the surface
        int waterDepth(int x, int z) { return isWater(x, z) ? ws[idx(x, z)] - of[idx(x, z)] : 0; }
        int ground(int x, int z) { return of[idx(x, z)] - 1; }                    // top solid block y (trees and snow cover ignored)
        boolean land(int x, int z) { return in(x, z) && !water.get(idx(x, z)); }
        boolean dry(int x, int z) { return in(x, z) && !water.get(idx(x, z)) && ws[idx(x, z)] == of[idx(x, z)]; }
    }

    static Snap snapshot(ServerLevel level, Site s) {
        var cs = level.getChunkSource();
        Snap snap = new Snap(s.cx0 << 4, s.cz0 << 4, (s.cx1 - s.cx0 + 1) << 4, (s.cz1 - s.cz0 + 1) << 4);
        BlockPos.MutableBlockPos mp = new BlockPos.MutableBlockPos();
        for (int cx = s.cx0; cx <= s.cx1; cx++)
            for (int cz = s.cz0; cz <= s.cz1; cz++) {
                LevelChunk ch = cs.getChunkNow(cx, cz);
                if (ch == null) continue;
                for (int lx = 0; lx < 16; lx++)
                    for (int lz = 0; lz < 16; lz++) {
                        int x = (cx << 4) + lx, z = (cz << 4) + lz, i = snap.idx(x, z);
                        int wsH = ch.getHeight(Heightmap.Types.WORLD_SURFACE, lx, lz) + 1;
                        snap.ws[i] = wsH;
                        snap.of[i] = ch.getHeight(Heightmap.Types.OCEAN_FLOOR, lx, lz) + 1;
                        if (ch.getFluidState(mp.set(x, wsH - 1, z)).is(FluidTags.WATER)) {
                            snap.water.set(i);
                            if (level.getBiome(mp).is(BiomeTags.IS_RIVER)) snap.river.set(i);
                        }
                    }
            }
        return snap;
    }

    // ---- 4. site search (worker thread, snapshot only) ----
    static BlockPos at(Rotation rot, Mirror mir, BlockPos origin, int lx, int lz) {
        BlockPos p = StructureTemplate.transform(new BlockPos(lx, 0, lz), mir, rot, BlockPos.ZERO);
        return new BlockPos(origin.getX() + p.getX(), 0, origin.getZ() + p.getZ());
    }

    static BoundingBox box(Rotation rot, Mirror mir, BlockPos origin, int x0, int z0, int x1, int z1) {
        BlockPos a = at(rot, mir, origin, x0, z0), b = at(rot, mir, origin, x1, z1);
        return new BoundingBox(Math.min(a.getX(), b.getX()), origin.getY(), Math.min(a.getZ(), b.getZ()),
                Math.max(a.getX(), b.getX()), origin.getY() + SY - 1, Math.max(a.getZ(), b.getZ()));
    }

    static double rectDist(BoundingBox b, int x, int z) {
        int dx = Math.max(Math.max(b.minX() - x, x - b.maxX()), 0), dz = Math.max(Math.max(b.minZ() - z, z - b.maxZ()), 0);
        return Math.hypot(dx, dz);
    }

    /**
     * why[0] no flush dry shore cell beside the river water, [1] bank not dry/level, [2] porch, [3] house too far from the village,
     * [4] overlaps a village piece, street or port, [5] no street path, [6] channel guard.
     */
    static Cand find(Job j, Snap snap, List<BoundingBox> blocked, List<BoundingBox> streets, List<BlockPos> quays, int[] why, int[] spots, int radius) {
        List<Cand> cands = new ArrayList<>();
        Mirror[] mirrors = {Mirror.NONE, Mirror.FRONT_BACK};       // FRONT_BACK mirrors x: the flow along the bank reverses, the river stays on the same side
        for (int wz = snap.z0; wz < snap.z0 + snap.d; wz++)
            for (int wx = snap.x0; wx < snap.x0 + snap.w; wx++) {
                if (!snap.isRiver(wx, wz) || snap.waterDepth(wx, wz) < 2) continue;
                spots[0]++;
                int surface = snap.top(wx, wz);        // top water block y = S
                for (Rotation rot : Rotation.values())
                    for (Mirror mir : mirrors) {
                        BlockPos lp = StructureTemplate.transform(new BlockPos(CX, 0, 1), mir, rot, BlockPos.ZERO);
                        BlockPos origin = new BlockPos(wx - lp.getX(), surface - G, wz - lp.getZ());
                        // 1. the river runs along the whole leat: local row z=1 is river water of the same surface (intake x=2 needs depth 2, the tail mouth
                        //    x=11 needs depth 3)
                        int wet = 0;
                        for (int lx = 0; lx <= 12; lx++) {
                            BlockPos r = at(rot, mir, origin, lx, 1);
                            if (snap.isWater(r.getX(), r.getZ()) && snap.top(r.getX(), r.getZ()) == surface) wet++;
                        }
                        BlockPos in = at(rot, mir, origin, 2, 1), tail = at(rot, mir, origin, 11, 1);
                        if (wet < 9 || !snap.isRiver(in.getX(), in.getZ()) || snap.waterDepth(in.getX(), in.getZ()) < 2
                                || !snap.isRiver(tail.getX(), tail.getZ()) || snap.waterDepth(tail.getX(), tail.getZ()) < 2) { why[0]++; continue; }
                        // 2. leat and house x0..12, z2..10: dry bank with natural top within S-4..S+6, or shallow river margin (filled), on 75% of the
                        //    columns. How much water the house may take is not a ratio: step 6 below requires the river to stay passable for the
                        //    boats its own size carries (0.7.10; 0.7.7 only looked at the wall row).
                        int ok = 0, n = 0;
                        double cut = 0;
                        for (int lx = 0; lx <= 12; lx++)
                            for (int lz = 2; lz <= 10; lz++) {
                                BlockPos c = at(rot, mir, origin, lx, lz);
                                boolean land = snap.land(c.getX(), c.getZ()) && snap.ground(c.getX(), c.getZ()) >= surface - 4 && snap.ground(c.getX(), c.getZ()) <= surface + 6;
                                boolean shallow = snap.isWater(c.getX(), c.getZ()) && snap.waterDepth(c.getX(), c.getZ()) <= 3 && snap.top(c.getX(), c.getZ()) == surface;
                                n++; if (land || shallow) { ok++; if (land) cut += Math.max(0, snap.ground(c.getX(), c.getZ()) - surface); }
                            }
                        if (ok < 0.75 * n) { why[1]++; continue; }
                        int pok = 0, pn = 0;
                        for (int lx = 5; lx <= 7; lx++)
                            for (int lz = 11; lz <= 12; lz++) {
                                BlockPos c = at(rot, mir, origin, lx, lz);
                                pn++;
                                if (snap.land(c.getX(), c.getZ()) && snap.ground(c.getX(), c.getZ()) >= surface - 3 && snap.ground(c.getX(), c.getZ()) <= surface + 4) pok++;
                            }
                        // the porch and the door path must be dry land: nothing is built out into the shallows
                        if (pok < pn) { why[2]++; continue; }
                        // 3. near the village
                        BlockPos hc = at(rot, mir, origin, 6, 7);
                        double dv = rectDist(j.village(), hc.getX(), hc.getZ());
                        if (dv > radius) { why[3]++; continue; }
                        // 4. overlap: the land part of the box, village pieces + streets + mills, and 40 blocks from a placed port quay
                        BoundingBox fb = box(rot, mir, origin, 0, 2, 12, 12);
                        boolean hit = false;
                        for (BoundingBox b : blocked) if (b.intersects(fb.minX() - 1, fb.minZ() - 1, fb.maxX() + 1, fb.maxZ() + 1)) { hit = true; break; }
                        if (!hit) for (BoundingBox b : streets) if (b.intersects(fb.minX() - 1, fb.minZ() - 1, fb.maxX() + 1, fb.maxZ() + 1)) { hit = true; break; }
                        if (!hit) for (BlockPos q : quays) if (Math.hypot(q.getX() - hc.getX(), q.getZ() - hc.getZ()) < 40) { hit = true; break; }
                        if (hit) { why[4]++; continue; }
                        // 5. a short path from the porch to the nearest village street
                        List<BlockPos> path = path(snap, rot, mir, origin, surface, streets, blocked);
                        if (path == null) { why[5]++; continue; }
                        double score = dv + 0.7 * path.size() + cut / 8.0;
                        cands.add(new Cand(score, rot, mir, origin, surface, path,
                                String.format("S=%d village %.0f path %d cut %.0f", surface, dv, path.size(), cut)));
                    }
            }
        cands.sort(Comparator.comparingDouble(Cand::score));
        int tried = 0;
        for (Cand c : cands) {
            if (tried++ > 60) break;
            ChannelGuard.Verdict v = passability(snap, c.rot(), c.mir(), c.origin(), c.surface());
            if (v.blocks()) { why[6]++; continue; }
            return c;
        }
        return null;
    }

    /**
     * The river must stay passable for the boats its own size carries (Conner MM-D592: "it should not block the passability of a river by
     * Tradewind boats intended for that sized water body"). Boat sizes are the pack's: {@link WaterSolver#TIER} says which tier a water body
     * of a given width and depth carries (T1 rowboat 4 x 2, T2 Small Ship 12 x 3, T3 Sable hull 24 x 5), {@link ChannelGuard#CORRIDOR} and
     * {@link ChannelGuard#DEPTH} the clear strip that tier needs (3 x 1, 8 x 3, 24 x 5: beam plus clearance, draft). The water the house
     * fills is every water column of its whole box (all of x 0..12, z 2..11, not the wall row alone); the check runs on the real snapshot
     * over a 48 block margin and fails when the fill cuts the river's through route or narrows it below that corridor. The river's own
     * tier is read from the cross-section at the wheel (water cells away from the bank from local row 1 outward, deepest column).
     */
    static ChannelGuard.Verdict passability(Snap snap, Rotation rot, Mirror mir, BlockPos origin, int surface) {
        int width = 0, depth = 0;
        for (int lz = 1; lz >= -80; lz--) {
            BlockPos c = at(rot, mir, origin, CX, lz);
            if (!snap.isWater(c.getX(), c.getZ())) break;
            width++; depth = Math.max(depth, snap.waterDepth(c.getX(), c.getZ()));
        }
        int tier = Math.max(1, WaterSolver.tierOf(width, depth));
        BoundingBox fb = box(rot, mir, origin, 0, 2, 12, 11);
        List<ChannelGuard.Box> fp = List.of(new ChannelGuard.Box(fb.minX(), fb.minZ(), fb.maxX(), fb.maxZ()));
        ChannelGuard.Verdict v = new ChannelGuard.Verdict(0, 0, "clear");
        if (tier >= 2) v = ChannelGuard.check(snap::waterDepth, fp, PortManager.CHANNEL_STEP, PortManager.CHANNEL_MARGIN, tier, tier);
        if (!v.blocks()) v = ChannelGuard.check(snap::waterDepth, fp, 1, PortManager.CHANNEL_MARGIN, 1, 1);
        return v;
    }

    /**
     * Manhattan path (x first, else z first) from the cell outside the porch to the nearest street box: every cell dry land, within 1 block of
     * the previous cell's height and within 3 of the floor, not inside a village piece. null if none is short enough.
     */
    static List<BlockPos> path(Snap snap, Rotation rot, Mirror mir, BlockPos origin, int surface, List<BoundingBox> streets, List<BoundingBox> blocked) {
        return pathFrom(snap, at(rot, mir, origin, 6, 12), surface, streets, blocked);
    }

    static List<BlockPos> pathFrom(Snap snap, BlockPos p0, int surface, List<BoundingBox> streets, List<BoundingBox> blocked) {
        BoundingBox best = null;
        double bd = 1e9;
        for (BoundingBox b : streets) {
            double d = rectDist(b, p0.getX(), p0.getZ());
            if (d < bd) { bd = d; best = b; }
        }
        if (best == null || bd > PATH_MAX) return null;
        int tx = Math.max(best.minX(), Math.min(best.maxX(), p0.getX())), tz = Math.max(best.minZ(), Math.min(best.maxZ(), p0.getZ()));
        for (int order = 0; order < 2; order++) {
            List<BlockPos> out = new ArrayList<>();
            int x = p0.getX(), z = p0.getZ();
            int prev = surface;
            boolean ok = true;
            for (int guard = 0; guard < PATH_MAX + 4 && ok; guard++) {
                boolean inStreet = best.isInside(x, best.minY(), z) || (x >= best.minX() && x <= best.maxX() && z >= best.minZ() && z <= best.maxZ());
                if (inStreet) break;
                if (!snap.land(x, z)) { ok = false; break; }
                int top = snap.ground(x, z);                       // trees and snow cover do not stop a path
                if (Math.abs(top - prev) > 2 || Math.abs(top - surface) > 5) { ok = false; break; }
                for (BoundingBox b : blocked) if (b.isInside(x, top, z) || (x >= b.minX() && x <= b.maxX() && z >= b.minZ() && z <= b.maxZ())) { ok = false; break; }
                if (!ok) break;
                out.add(new BlockPos(x, top, z));
                prev = top;
                boolean xFirst = order == 0 ? x != tx : z == tz;
                if (xFirst && x != tx) x += Integer.signum(tx - x);
                else if (z != tz) z += Integer.signum(tz - z);
                else if (x != tx) x += Integer.signum(tx - x);
            }
            if (ok && out.size() <= PATH_MAX) return out;
        }
        return null;
    }

    /** Columns within 5 blocks of the house (land side) whose natural top is above floor+d get cut down to floor+d and re-topped. */
    static int gradeCut(ServerLevel level, Rotation rot, Mirror mir, BlockPos origin, int floorY) {
        int changed = 0;
        for (int lx = -5; lx <= 17; lx++)
            for (int lz = 2; lz <= 17; lz++) {
                int dx = lx < 0 ? -lx : Math.max(0, lx - 12), dz = Math.max(0, lz - 11);
                int d = Math.max(dx, dz);
                if (d < 1 || d > 5) continue;
                BlockPos col = at(rot, mir, origin, lx, lz);
                int x = col.getX(), z = col.getZ();
                int top = level.getHeight(Heightmap.Types.OCEAN_FLOOR, x, z) - 1;
                int limit = floorY - 1 + d;
                if (top <= limit) continue;
                BlockState topSt = level.getBlockState(new BlockPos(x, top, z));
                BlockState cap = topSt.is(Blocks.SAND) || topSt.is(Blocks.RED_SAND) || topSt.is(Blocks.SANDSTONE) ? Blocks.SAND.defaultBlockState()
                        : topSt.is(Blocks.SNOW_BLOCK) ? topSt : Blocks.GRASS_BLOCK.defaultBlockState();
                if (!PortManager.natural(topSt) && !topSt.is(Blocks.GRASS_BLOCK) && !topSt.is(Blocks.SNOW_BLOCK)) continue;   // never eat a village piece
                for (int y = top; y > limit; y--) {
                    BlockPos bp = new BlockPos(x, y, z);
                    BlockState st = level.getBlockState(bp);
                    if (!(PortManager.natural(st) || st.is(Blocks.GRASS_BLOCK) || st.is(Blocks.SNOW_BLOCK))) break;
                    level.setBlock(bp, Blocks.AIR.defaultBlockState(), 2);
                    changed++;
                }
                BlockPos lp = new BlockPos(x, limit, z);
                if (level.getBlockState(lp).getFluidState().isEmpty() && !level.getBlockState(lp).isAir()) level.setBlock(lp, cap, 2);
            }
        return changed;
    }

    // ---- 4b. stream mill (DECISIONS 2026-12-09): a wheel in a natural current instead of the leat; server thread, loaded chunks ----
    /**
     * Looks for a stream site around the village (StreamMill.find: straight reach with a current, dry bank, house footprint) within the village
     * radius, clear of village pieces, streets and port quays, with a short path to a street; places it and returns true. false = use the leat mill.
     */
    static boolean placeStream(ServerLevel level, PortSavedData data, Site s, Snap snap, List<BoundingBox> blocked, List<BoundingBox> streets, List<BlockPos> quays, int radius) {
        Job j = s.job;
        BoundingBox v = j.village();
        BlockPos centre = new BlockPos(v.getCenter().getX(), level.getSeaLevel(), v.getCenter().getZ());
        int reach = Math.max(v.getXSpan(), v.getZSpan()) / 2 + radius;
        int[] why = new int[8];
        long t0 = System.currentTimeMillis();
        StreamMill.Spot best = null;
        List<BlockPos> bestPath = null;
        for (int tries = 0; tries < 6; tries++) {
            final java.util.List<BoundingBox> rej = new ArrayList<>();
            StreamMill.Spot sp = StreamMill.find(level, centre, reach, bb -> {
                BoundingBox fb = new BoundingBox(bb.minX() - 1, bb.minY(), bb.minZ() - 1, bb.maxX() + 1, bb.maxY(), bb.maxZ() + 1);
                if (rectDist(v, sp0(bb).getX(), sp0(bb).getZ()) > radius) return true;
                for (BoundingBox b : blocked) if (b.intersects(fb.minX(), fb.minZ(), fb.maxX(), fb.maxZ())) return true;
                for (BoundingBox b : streets) if (b.intersects(fb.minX(), fb.minZ(), fb.maxX(), fb.maxZ())) return true;
                for (BlockPos q : quays) if (Math.hypot(q.getX() - sp0(bb).getX(), q.getZ() - sp0(bb).getZ()) < 40) return true;
                for (BoundingBox b : rej) if (b.intersects(fb)) return true;
                return false;
            }, why);
            if (sp == null) break;
            BlockPos door = sp.at(0, StreamMill.DEPTH + 3, sp.floorY());
            List<BlockPos> path = snap.in(door.getX(), door.getZ()) && snap.land(door.getX(), door.getZ())
                    ? pathFrom(snap, door, sp.floorY() - 1, streets, blocked) : null;
            if (path == null) { rej.add(sp.box()); why[4]++; continue; }
            best = sp; bestPath = path;
            break;
        }
        if (best == null) {
            LOG.info("[ports] stream mill: village {} -> none ({} ms; no current/axis {}, not straight {}, no bank {}, footprint {}, blocked or no street path {}, wheel cells {}, zero score {})",
                    j.center().toShortString(), System.currentTimeMillis() - t0, why[0], why[1], why[2], why[3], why[4], why[5], why[6]);
            return false;
        }
        String pal = Palettes.known(styleAt(level, j, best.box()));
        BlockPos wheel = StreamMill.build(level, best, pal);
        BlockState pathBlock = Palettes.block(Palettes.roles(pal).get("path")).defaultBlockState();
        int laid = 0;
        for (BlockPos p : bestPath) {
            BlockPos top = new BlockPos(p.getX(), level.getHeight(Heightmap.Types.OCEAN_FLOOR, p.getX(), p.getZ()) - 1, p.getZ());
            BlockState st = level.getBlockState(top);
            if (st.is(Blocks.GRASS_BLOCK) || st.is(Blocks.DIRT) || st.is(Blocks.PODZOL) || st.is(Blocks.COARSE_DIRT) || st.is(Blocks.SAND)
                    || st.is(Blocks.SNOW_BLOCK) || st.is(Blocks.SANDSTONE) || st.is(Blocks.MYCELIUM)) {
                level.setBlock(top, pathBlock, 2);
                BlockPos above = top.above();
                if (!level.getBlockState(above).isAir() && level.getBlockState(above).canBeReplaced()) level.setBlock(above, Blocks.AIR.defaultBlockState(), 2);
                laid++;
            }
        }
        data.mills.add(new PortSavedData.Mill(j.key(), best.wheel(), 0, j.style(), wheel == null ? best.wheel() : wheel, best.box()));
        data.millDone.add(j.key());
        data.setDirty();
        inFlight.remove(j.key());
        LOG.info("[ports] STREAM MILL for village {}: {} wheel {} (flow {}, bank {}, water y {}, predicted score {}), {} ms, path {} laid; {}",
                j.center().toShortString(), best.large() ? "large" : "small", wheel == null ? "none" : wheel.toShortString(), best.flow(), best.bank(), best.waterY(),
                best.predicted(), System.currentTimeMillis() - t0, laid, best.why());
        return true;
    }

    /** Our own port towns are small wooden outposts of a village: the village itself, up to this much farther off, is what a mill is seen with. */
    static final double PORT_TOWN_YIELDS = 48;

    static double standsOut(String structure, double distance) { return structure.startsWith(PortsMod.MODID + ":") ? distance + PORT_TOWN_YIELDS : distance; }

    /** The style of the village the mill stands beside. A mill may lie far out from its own village, right next to another one: then it wears that one's look. */
    static String styleAt(ServerLevel level, Job j, BoundingBox mill) {
        String style = j.style();
        double near = Double.MAX_VALUE;
        var reg = level.registryAccess().registryOrThrow(Registries.STRUCTURE);
        int mx = mill.getCenter().getX(), mz = mill.getCenter().getZ();
        for (int cx = (mx >> 4) - NEIGHBOUR_CHUNKS; cx <= (mx >> 4) + NEIGHBOUR_CHUNKS; cx++) for (int cz = (mz >> 4) - NEIGHBOUR_CHUNKS; cz <= (mz >> 4) + NEIGHBOUR_CHUNKS; cz++) {
            ChunkAccess ch = level.getChunk(cx, cz, net.minecraft.world.level.chunk.status.ChunkStatus.STRUCTURE_STARTS, false);
            if (ch == null) continue;
            for (var en : ch.getAllStarts().entrySet()) {
                StructureStart ss = en.getValue();
                if (!ss.isValid() || !ss.getChunkPos().equals(ch.getPos()) || PortManager.isRuined(ss)) continue;
                Holder<Structure> h = reg.getResourceKey(en.getKey()).flatMap(reg::getHolder).orElse(null);
                if (h == null || !WaterSolver.isPortSite(h)) continue;
                double d = Double.MAX_VALUE;
                for (StructurePiece pc : ss.getPieces()) d = Math.min(d, rectDist(pc.getBoundingBox(), mx, mz));
                d = standsOut(String.valueOf(reg.getKey(en.getKey())), d);
                if (d < near) { near = d; style = PortManager.styleOf(level, String.valueOf(reg.getKey(en.getKey())), ss, ss.getBoundingBox().getCenter()); }
            }
        }
        if (!style.equals(j.style())) LOG.info("[ports] mill of village {} stands beside another village: built in its style {}, not {}", j.center().toShortString(), style, j.style());
        return style;
    }

    private static BlockPos sp0(BoundingBox bb) { return bb.getCenter(); }

    // ---- 5. place (server thread) ----
    static void place(ServerLevel level, PortSavedData data, Job j, Cand c) {
        String id = "river_mill_plains";   // the one base template; the village's style swaps its materials (PaletteSwapProcessor), roof included
        StructureTemplate t = level.getStructureManager().getOrCreate(ResourceLocation.fromNamespaceAndPath(PortsMod.MODID, id));
        String pal = Palettes.known(styleAt(level, j, box(c.rot(), c.mir(), c.origin(), 0, 0, SX - 1, SZ - 1)));
        StructurePlaceSettings ps = new StructurePlaceSettings().setRotation(c.rot()).setMirror(c.mir()).setIgnoreEntities(true).addProcessor(new PaletteSwapProcessor(pal));
        BlockPos origin = c.origin();
        int floorY = origin.getY() + G;
        BoundingBox bb = t.getBoundingBox(ps, origin);
        // no road keep-out in 0.3.2.x (caravan-roads 2.3.0 has no KeepOutApi)
        // 1. cut natural terrain / trees above the floor over the house, porch and roof
        int cut = 0;
        for (int lx = 0; lx < SX; lx++)
            for (int lz = 2; lz < SZ; lz++) {
                BlockPos col = at(c.rot(), c.mir(), origin, lx, lz);
                for (int y = floorY + 1; y <= floorY + 14; y++) {
                    BlockPos bp = new BlockPos(col.getX(), y, col.getZ());
                    BlockState st = level.getBlockState(bp);
                    if (!st.isAir() && PortManager.natural(st)) { level.setBlock(bp, Blocks.AIR.defaultBlockState(), 2); cut++; }
                }
            }
        boolean ok = t.placeInWorld(level, origin, origin, ps, level.getRandom(), 2);
        // 2. fill hollows under the house and porch, and run the pier piles down to the river bed
        int filled = 0;
        for (int lx = 0; lx <= 12; lx++)
            for (int lz = 2; lz <= 11; lz++) {
                boolean porch = lz == 11;
                if (porch && (lx < 5 || lx > 7)) continue;
                BlockPos col = at(c.rot(), c.mir(), origin, lx, lz);
                BlockState base = porch ? Blocks.DIRT.defaultBlockState() : HarbourKit.role(pal, "stone").defaultBlockState();   // the walls' own stone
                for (int y = origin.getY() - 1; y > origin.getY() - 40; y--) {
                    BlockPos bp = new BlockPos(col.getX(), y, col.getZ());
                    BlockState st = level.getBlockState(bp);
                    if (st.isAir() || st.getFluidState().is(FluidTags.WATER) || st.canBeReplaced()) { level.setBlock(bp, base, 2); filled++; }
                    else break;
                }
            }
        // 2a. let the leat settle: the template lays the fixed point of the fluid rules, a scheduled tick on every leat cell makes the server confirm it
        for (int lx = 0; lx <= 12; lx++)
            for (int lz = 2; lz <= 3; lz++)
                for (int dy = -2; dy <= -1; dy++) {
                    BlockPos wp = at(c.rot(), c.mir(), origin, lx, lz).atY(floorY + dy);
                    if (level.getFluidState(wp).is(FluidTags.WATER)) level.scheduleTick(wp, level.getFluidState(wp).getType(), 4);
                }
        // 2b. grade the cut: terrain that stands higher than the floor around the house (not on the river side) is sloped
        //     down to it at 1:1 over 5 blocks, so no sheer cut face is left behind the house
        int graded = gradeCut(level, c.rot(), c.mir(), origin, floorY);
        // 3. the path to the street
        BlockState pathBlock = Palettes.block(Palettes.roles(pal).get("path")).defaultBlockState();
        int laid = 0;
        for (BlockPos p : c.path()) {
            BlockPos top = new BlockPos(p.getX(), level.getHeight(Heightmap.Types.OCEAN_FLOOR, p.getX(), p.getZ()) - 1, p.getZ());
            BlockState st = level.getBlockState(top);
            if (st.is(Blocks.GRASS_BLOCK) || st.is(Blocks.DIRT) || st.is(Blocks.PODZOL) || st.is(Blocks.COARSE_DIRT) || st.is(Blocks.SAND)
                    || st.is(Blocks.SNOW_BLOCK) || st.is(Blocks.SANDSTONE) || st.is(Blocks.MYCELIUM)) {
                level.setBlock(top, pathBlock, 2);
                BlockPos above = top.above();
                if (!level.getBlockState(above).isAir() && level.getBlockState(above).canBeReplaced()) level.setBlock(above, Blocks.AIR.defaultBlockState(), 2);
                laid++;
            }
        }
        BlockPos wheel = at(c.rot(), c.mir(), origin, CX, WZ).atY(floorY);
        data.mills.add(new PortSavedData.Mill(j.key(), origin, c.rot().ordinal(), j.style(), wheel, bb));
        data.setDirty();
        LOG.info("[ports] RIVER MILL {} for village {} at {} rot={}/{} ok={} wheel {} river surface y={} ({}; cut {}, filled {}, graded {}, path {} laid)",
                id, j.center().toShortString(), origin.toShortString(), c.rot(), c.mir(), ok, wheel.toShortString(), c.surface(), c.why(), cut, filled, graded, laid);
    }
}
