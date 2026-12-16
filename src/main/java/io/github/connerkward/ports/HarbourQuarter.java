package io.github.connerkward.ports;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.entity.vehicle.Boat;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.structure.BoundingBox;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Random;
import java.util.Set;

/**
 * Harbour quarter (Q72 A, flag {@code harbourQuarter}): a placed village port grown into a waterfront. Composition, after the
 * dock head ({@code harbour/dock_tN}, placed by {@link PortManager#place} in place of the stamped port) and its quay wall:
 * <ol>
 *   <li>waterfront buildings, by tier: T1 fish market + net loft; T2 + warehouse + tavern; T3 + chandlery + harbourmaster or
 *       customs house. Each takes the nearest free slot to the dock head on natural, dry, nearly level ground (cut at most 1,
 *       built up at most 3 with a stone plinth), fronting the water, never on a village piece, road, street, the quay or another piece;</li>
 *   <li>a lane from each door to the street network (the port's street, the dock head, earlier lanes, village streets) in the
 *       village's street block, found before the building is placed: no route, no building there;</li>
 *   <li>T2+: a boathouse straddling the shore, and side jetties off the quay wall (T2 1, T3 2) where the water is open and a
 *       rowboat lane is not closed ({@link ChannelGuard}, T1/T2);</li>
 *   <li>moored rowboats (dock, boathouse, jetties).</li>
 * </ol>
 * Port-local frame as everywhere in ports: x along the quay, +z toward the water; kit templates are placed with the port's rotation,
 * so their fronts face the water. Server thread, loaded chunks only.
 */
final class HarbourQuarter {
    private HarbourQuarter() {}

    static final String[][] BUILDINGS = {
            {"fish_market", "net_loft"},
            {"fish_market", "net_loft", "warehouse", "tavern"},
            {"fish_market", "net_loft", "warehouse", "tavern", "chandlery", "@civic"}};
    /** How far either side of the dock (local x) and inland (local -z) buildings may stand. */
    static final int REACH_X = 30, REACH_IN = 26;
    static final int LANE_MAX = 40;

    /** Buildings for a tier; "@civic" resolves to harbourmaster or customs house by the village key. */
    static List<String> buildings(int tier, long key) {
        List<String> out = new ArrayList<>();
        for (String s : BUILDINGS[Math.max(1, Math.min(3, tier)) - 1])
            out.add(s.equals("@civic") ? (new Random(key ^ 0x5DEECE66DL).nextBoolean() ? "harbourmaster" : "customs_house") : s);
        return out;
    }

    static int jetties(int tier) { return tier >= 3 ? 2 : tier == 2 ? 1 : 0; }

    /** Context of one quarter build. */
    private static final class Ctx {
        final ServerLevel level;
        final BlockPos origin;
        final Rotation rot;
        final String pal;
        final List<BoundingBox> avoid, streets;
        final int sea, psx, psz, shoreZ;
        final int[] berth;
        final Set<Long> used = new HashSet<>();      // columns taken (street, quay, pieces + their ring)
        final Set<Long> network = new HashSet<>();   // walkable street columns a lane may end on
        final Map<Long, Integer> walk = new HashMap<>();
        final BlockState street;
        int boats;
        int minX = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;

        Ctx(ServerLevel level, BlockPos origin, Rotation rot, String pal, List<BoundingBox> avoid, List<BoundingBox> streets, int psx, int psz, int shoreZ, int[] berth, BlockState street) {
            this.level = level; this.origin = origin; this.rot = rot; this.pal = pal; this.avoid = avoid; this.streets = streets;
            this.sea = level.getSeaLevel(); this.psx = psx; this.psz = psz; this.shoreZ = shoreZ; this.berth = berth; this.street = street;
        }

        BlockPos w(int lx, int lz) { return HarbourKit.world(lx, 0, lz, new BlockPos(origin.getX(), 0, origin.getZ()), rot); }

        void grow(int x, int z) { minX = Math.min(minX, x); maxX = Math.max(maxX, x); minZ = Math.min(minZ, z); maxZ = Math.max(maxZ, z); }

        /** Walkable top of a column: first solid, non-plant, non-leaf, non-log block from the surface down; MIN_VALUE if water or nothing. */
        int walkTop(int x, int z) {
            long k = BlockPos.asLong(x, 0, z);
            Integer c = walk.get(k);
            if (c != null) return c;
            int r = Integer.MIN_VALUE;
            if (PortManager.loaded(level, x, z)) {
                BlockPos.MutableBlockPos mp = new BlockPos.MutableBlockPos();
                int top = level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z) - 1;
                for (int y = top; y > top - 40; y--) {
                    BlockState st = level.getBlockState(mp.set(x, y, z));
                    if (st.getFluidState().is(FluidTags.WATER)) break;
                    if (st.isAir() || st.is(BlockTags.LEAVES) || st.is(BlockTags.LOGS) && !PortManager.terrain(st) && natTree(level, mp) || st.canBeReplaced()) continue;
                    if (st.blocksMotion()) { r = y; break; }
                }
            }
            walk.put(k, r);
            return r;
        }

        void forget(int x, int z) { walk.remove(BlockPos.asLong(x, 0, z)); }
    }

    /** A log that is part of a tree (leaves within 2 blocks above or beside), not a building post. */
    private static boolean natTree(ServerLevel level, BlockPos p) {
        for (int dy = 0; dy <= 3; dy++) for (int[] d : new int[][]{{0, 0}, {1, 0}, {-1, 0}, {0, 1}, {0, -1}})
            if (level.getBlockState(p.offset(d[0], dy, d[1])).is(BlockTags.LEAVES)) return true;
        return false;
    }

    /** Builds the quarter after the dock head, port street, quay wall and front. Returns a log fragment. */
    static String build(ServerLevel level, com.google.gson.JsonObject sc, BlockPos origin, Rotation rot, String pal, List<BoundingBox> avoid,
                        int tier, long key, VillagePath.Result path, List<QuayWall.Cell> wall, PortSavedData.Node node, boolean river) {
        int psx = sc.getAsJsonArray("size").get(0).getAsInt(), psz = sc.getAsJsonArray("size").get(2).getAsInt(), shoreZ = sc.get("shoreZ").getAsInt();
        var bt = sc.getAsJsonObject("berth");
        int[] berth = {bt.get("x").getAsInt(), bt.get("z").getAsInt(), bt.get("w").getAsInt(), bt.get("d").getAsInt()};
        List<BoundingBox> streets = node == null ? List.of() : PortManager.villageInfo(level, node.villageKey() == 0 ? null : new net.minecraft.world.level.ChunkPos(node.villageKey()), node.village()).streets();
        BlockState street = path.style() != null ? path.style() : HarbourKit.role(pal, "path").defaultBlockState();
        Ctx c = new Ctx(level, origin, rot, pal, avoid, streets, psx, psz, shoreZ, berth, street);
        // what is already there: the dock footprint, the port street, the quay wall
        for (int i = -1; i <= psx; i++) for (int k = -1; k <= psz; k++) { BlockPos p = c.w(i, k); c.used.add(BlockPos.asLong(p.getX(), 0, p.getZ())); c.grow(p.getX(), p.getZ()); }
        for (int i = 0; i < psx; i++) for (int k = 0; k < shoreZ; k++) { BlockPos p = c.w(i, k); c.network.add(BlockPos.asLong(p.getX(), 0, p.getZ())); }
        c.used.addAll(path.laid());
        c.network.addAll(path.laid());
        for (QuayWall.Cell q : wall) { BlockPos p = c.w(q.lx(), q.lz()); c.used.add(BlockPos.asLong(p.getX(), 0, p.getZ())); }
        // promenade row behind the wall (VillageFront laid it): walkable network
        for (int[] pr : VillageFront.promenade(wall, psx)) { BlockPos p = c.w(pr[0], pr[1]); c.network.add(BlockPos.asLong(p.getX(), 0, p.getZ())); c.used.add(BlockPos.asLong(p.getX(), 0, p.getZ())); }

        List<String> built = new ArrayList<>(), refused = new ArrayList<>();
        int lanes = 0;
        for (String id : buildings(tier, key)) {
            int[] r = placeBuilding(c, id);
            if (r == null) refused.add(id); else { built.add(id + "@" + r[0] + "," + r[1]); lanes += r[2]; }
        }
        String boathouse = "";
        if (tier >= 2 && !river) {
            int[] r = placeBoathouse(c);
            boathouse = r == null ? ", boathouse refused" : ", boathouse@" + r[0] + "," + r[1];
            if (r != null) lanes += r[2];
        }
        int jet = 0;
        for (int j = 0; j < (river ? 0 : jetties(tier)); j++) if (placeJetty(c, wall)) jet++;
        int boats = 0;
        // a rowboat at the dock: the berth's inland corner (open water by construction)
        BlockPos bb = c.w(berth[0] + 1, berth[1] + 1);
        if (moor(level, bb.getX(), bb.getZ())) boats++;
        boats += c.boats;
        return " | quarter: " + (river ? "quay_t" : "dock_t") + tier + ", buildings " + built + (refused.isEmpty() ? "" : " refused " + refused) + boathouse
                + ", jetties " + jet + ", boats " + boats + ", lanes " + lanes + " blocks, box " + c.minX + "," + c.minZ + "," + c.maxX + "," + c.maxZ;
    }

    // ---- buildings ----

    /** Returns {worldX, worldZ, lane blocks} of the placed building's door, or null. */
    private static int[] placeBuilding(Ctx c, String id) {
        HarbourKit.Piece p = HarbourKit.piece(id);
        if (p == null) return null;
        List<int[]> cands = new ArrayList<>();
        for (int lx0 = -REACH_X - p.sx(); lx0 <= c.psx + REACH_X; lx0++)
            for (int lz0 = -REACH_IN; lz0 <= c.shoreZ; lz0++) {
                int fx = lx0 + p.bx() + p.bw() / 2, fz = lz0 + p.bz() + p.bd();
                double d = Math.hypot(fx - c.psx / 2.0, (fz - c.shoreZ) * 1.6);
                cands.add(new int[]{lx0, lz0, (int) (d * 10)});
            }
        cands.sort((a, b) -> Integer.compare(a[2], b[2]));
        int routed = 0;
        for (int[] cd : cands) {
            Slot s = slot(c, p, cd[0], cd[1]);
            if (s == null) continue;
            BlockPos door = c.w(cd[0] + p.doorX(), cd[1] + p.doorZ());
            List<long[]> lane = lane(c, door.getX(), door.getZ(), s.cols);
            if (lane == null) { if (++routed > 8) return null; continue; }
            build(c, p, cd[0], cd[1], s);
            int laid = lay(c, lane);
            return new int[]{door.getX(), door.getZ(), laid};
        }
        return null;
    }

    private record Slot(int pad, Set<Long> cols, Map<Long, Integer> tops) {}

    /** Checks a slot; null if refused. Body columns: dry natural ground, nearly level; whole template: nothing built in the way. */
    private static Slot slot(Ctx c, HarbourKit.Piece p, int lx0, int lz0) {
        Set<Long> cols = new HashSet<>();
        Map<Long, Integer> tops = new HashMap<>();
        List<Integer> hs = new ArrayList<>();
        boolean wetPiece = p.wetFrom() >= 0;
        for (int u = -1; u <= p.sx(); u++) for (int v = -1; v <= p.sz(); v++) {
            int lx = lx0 + u, lz = lz0 + v;
            if (lx >= -1 && lx <= c.psx && lz >= -1 && lz <= c.psz) return null;   // dock footprint and its margin
            BlockPos w = c.w(lx, lz);
            long k = BlockPos.asLong(w.getX(), 0, w.getZ());
            if (c.used.contains(k)) return null;
            if (!PortManager.loaded(c.level, w.getX(), w.getZ())) return null;
            if (PortManager.inAny(c.avoid, w.getX(), w.getZ())) return null;
            boolean body = u >= p.bx() && u < p.bx() + p.bw() && v >= p.bz() && v < p.bz() + p.bd();
            if (u < 0 || v < 0 || u >= p.sx() || v >= p.sz()) continue;   // ring: only kept clear
            cols.add(k);
            BlockState surf = c.level.getBlockState(new BlockPos(w.getX(), c.level.getHeight(Heightmap.Types.WORLD_SURFACE, w.getX(), w.getZ()) - 1, w.getZ()));
            if (PortManager.isRoadBlock(surf) && !surf.is(BlockTags.PLANKS)) return null;
            if (wetPiece && v >= p.wetFrom()) {
                if (!body) continue;
                if (!surf.getFluidState().is(FluidTags.WATER) || c.level.getHeight(Heightmap.Types.WORLD_SURFACE, w.getX(), w.getZ()) != c.sea) return null;
                int floor = c.level.getHeight(Heightmap.Types.OCEAN_FLOOR, w.getX(), w.getZ());
                if (c.sea - floor < 2) return null;
                if (QuayWall.inBerth(c.berth, lx, lz)) return null;
                continue;
            }
            int y = PortManager.realTop(c.level, w.getX(), w.getZ());
            if (y == Integer.MIN_VALUE) return null;
            if (body) {
                if (surf.getFluidState().is(FluidTags.WATER) || c.level.getBlockState(new BlockPos(w.getX(), y + 1, w.getZ())).getFluidState().is(FluidTags.WATER)) return null;
                if (y < c.sea - 1 || y > c.sea + 10) return null;
                tops.put(k, y);
                hs.add(y);
            }
            // nothing built standing in the template's volume (trees and plants are cleared)
            for (int dy = 1; dy <= Math.min(p.sy(), 12); dy++) {
                BlockState st = c.level.getBlockState(new BlockPos(w.getX(), y + dy, w.getZ()));
                if (!st.isAir() && !PortManager.natural(st) && !st.getFluidState().is(FluidTags.WATER)) return null;
            }
        }
        if (hs.isEmpty()) return null;
        hs.sort(Integer::compare);
        int pad = wetPiece ? c.sea : hs.get(hs.size() / 2);
        if (!wetPiece && pad < c.sea) pad = c.sea;
        if (hs.get(hs.size() - 1) - pad > 1 || pad - hs.get(0) > 3) return null;
        // the door cell: walkable ground level with the floor
        BlockPos d = c.w(lx0 + p.doorX(), lz0 + p.doorZ());
        long dk = BlockPos.asLong(d.getX(), 0, d.getZ());
        if (PortManager.inAny(c.avoid, d.getX(), d.getZ()) && !PortManager.inAny(c.streets, d.getX(), d.getZ())) return null;
        int dy = c.walkTop(d.getX(), d.getZ());
        if (dy == Integer.MIN_VALUE || Math.abs(dy - pad) > 1) return null;
        cols.remove(dk);
        return new Slot(pad, cols, tops);
    }

    /** Cuts / builds the pad, places the template (palette roles), extends its piles, grades a 2-ring margin, marks the columns used. */
    private static void build(Ctx c, HarbourKit.Piece p, int lx0, int lz0, Slot s) {
        ServerLevel level = c.level;
        Block plinth = HarbourKit.role(c.pal, "stone");
        BlockPos.MutableBlockPos mp = new BlockPos.MutableBlockPos();
        for (int u = 0; u < p.sx(); u++) for (int v = 0; v < p.sz(); v++) {
            BlockPos w = c.w(lx0 + u, lz0 + v);
            boolean body = u >= p.bx() && u < p.bx() + p.bw() && v >= p.bz() && v < p.bz() + p.bd();
            boolean wet = p.wetFrom() >= 0 && v >= p.wetFrom();
            int x = w.getX(), z = w.getZ();
            // clear trees, plants and ground above the floor
            int top = level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z) - 1;
            for (int y = top; y > s.pad(); y--) {
                BlockState st = level.getBlockState(mp.set(x, y, z));
                if (!st.isAir() && PortManager.natural(st) && !st.getFluidState().is(FluidTags.WATER)) level.setBlock(mp, Blocks.AIR.defaultBlockState(), 2);
            }
            if (body && !wet) {
                Integer t = s.tops().get(BlockPos.asLong(x, 0, z));
                if (t != null) for (int y = t + 1; y < s.pad(); y++) level.setBlock(mp.set(x, y, z), plinth.defaultBlockState(), 2);
            }
            c.forget(x, z);
        }
        BlockPos at = c.w(lx0, lz0).atY(s.pad());
        HarbourKit.place(level, level.getStructureManager(), p.id(), at, c.rot, c.pal, null);
        if (!p.pilings().isEmpty()) HarbourKit.extendPilings(level, p.pilings(), at, c.rot, HarbourKit.role(c.pal, "log"), null);
        if (p.boat() != null) { BlockPos b = HarbourKit.world(p.boat()[0], 0, p.boat()[1], at, c.rot); if (moor(level, b.getX(), b.getZ())) c.boats++; }
        grade(c, p, lx0, lz0, s.pad());
        for (int u = -1; u <= p.sx(); u++) for (int v = -1; v <= p.sz(); v++) {
            BlockPos w = c.w(lx0 + u, lz0 + v);
            c.used.add(BlockPos.asLong(w.getX(), 0, w.getZ()));
            c.grow(w.getX(), w.getZ());
            c.forget(w.getX(), w.getZ());
        }
    }

    /** Two rings around the body: ground more than {@code ring} above / below the floor is cut / built up to it (natural blocks only, dry land only). */
    private static void grade(Ctx c, HarbourKit.Piece p, int lx0, int lz0, int pad) {
        ServerLevel level = c.level;
        BlockPos.MutableBlockPos mp = new BlockPos.MutableBlockPos();
        for (int u = p.bx() - 2; u < p.bx() + p.bw() + 2; u++) for (int v = p.bz() - 2; v < p.bz() + p.bd() + 2; v++) {
            int di = u < p.bx() ? p.bx() - u : u >= p.bx() + p.bw() ? u - (p.bx() + p.bw() - 1) : 0;
            int dk = v < p.bz() ? p.bz() - v : v >= p.bz() + p.bd() ? v - (p.bz() + p.bd() - 1) : 0;
            int ring = Math.max(di, dk);
            if (ring == 0) continue;
            int lx = lx0 + u, lz = lz0 + v;
            if (lx >= -1 && lx <= c.psx && lz >= -1 && lz <= c.psz) continue;
            BlockPos w = c.w(lx, lz);
            int x = w.getX(), z = w.getZ();
            long k = BlockPos.asLong(x, 0, z);
            if (c.used.contains(k) || PortManager.inAny(c.avoid, x, z) || !PortManager.loaded(level, x, z)) continue;
            int nat = PortManager.realTop(level, x, z);
            if (nat == Integer.MIN_VALUE || nat < c.sea - 1) continue;
            if (level.getBlockState(mp.set(x, nat + 1, z)).getFluidState().is(FluidTags.WATER)) continue;
            int target = PadBlend.target(pad, nat, ring);
            if (target == nat) continue;
            BlockState cap = level.getBlockState(mp.set(x, nat, z));
            if (PortManager.ownCap(cap) == null) cap = Blocks.GRASS_BLOCK.defaultBlockState();
            if (target < nat) {
                int top = level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z) - 1;
                for (int y = top; y > target; y--) {
                    BlockState st = level.getBlockState(mp.set(x, y, z));
                    if (!st.isAir() && PortManager.natural(st)) level.setBlock(mp, Blocks.AIR.defaultBlockState(), 2);
                }
                if (PortManager.terrain(level.getBlockState(mp.set(x, target, z)))) level.setBlock(mp, cap, 2);
            } else {
                BlockState fill = PortManager.fillUnder(cap);
                for (int y = nat + 1; y <= target; y++) {
                    BlockState st = level.getBlockState(mp.set(x, y, z));
                    if (st.isAir() || st.canBeReplaced() || PortManager.natural(st) && !PortManager.terrain(st)) level.setBlock(mp, y == target ? cap : fill, 2);
                }
                level.setBlock(mp.set(x, nat, z), fill, 2);
            }
            c.forget(x, z);
        }
    }

    // ---- lanes ----

    private static final int[][] DIRS = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};

    /** Shortest walk (Dijkstra) from the door over walkable columns (steps of at most one block, never through {@code blocked} or a non-street piece) to the street network. */
    private static List<long[]> lane(Ctx c, int sx, int sz, Set<Long> blocked) {
        int y0 = c.walkTop(sx, sz);
        if (y0 == Integer.MIN_VALUE) return null;
        long start = BlockPos.asLong(sx, 0, sz);
        if (c.network.contains(start) || PortManager.inAny(c.streets, sx, sz)) return List.of(new long[]{sx, y0, sz});
        Map<Long, Long> from = new HashMap<>();
        Map<Long, Integer> cost = new HashMap<>();
        PriorityQueue<long[]> pq = new PriorityQueue<>((a, b) -> Long.compare(a[0], b[0]));
        cost.put(start, 0);
        pq.add(new long[]{0, start});
        long found = Long.MIN_VALUE;
        int expanded = 0;
        while (!pq.isEmpty() && expanded < 12_000) {
            long[] cur = pq.poll();
            long ck = cur[1];
            int cc = cost.get(ck);
            if (cur[0] > cc) continue;
            expanded++;
            int cx = BlockPos.getX(ck), cz = BlockPos.getZ(ck), cy = c.walkTop(cx, cz);
            if (ck != start && (c.network.contains(ck) || PortManager.inAny(c.streets, cx, cz))) { found = ck; break; }
            for (int[] d : DIRS) {
                int nx = cx + d[0], nz = cz + d[1];
                if (Math.abs(nx - sx) > LANE_MAX || Math.abs(nz - sz) > LANE_MAX) continue;
                long nk = BlockPos.asLong(nx, 0, nz);
                if (blocked.contains(nk)) continue;
                boolean net = c.network.contains(nk) || PortManager.inAny(c.streets, nx, nz);
                if (!net && (c.used.contains(nk) || PortManager.inAny(c.avoid, nx, nz))) continue;
                int ny = c.walkTop(nx, nz);
                if (ny == Integer.MIN_VALUE || Math.abs(ny - cy) > 1) continue;
                int nc = cc + 10 + 6 * Math.abs(ny - cy);
                Integer old = cost.get(nk);
                if (old == null || nc < old) { cost.put(nk, nc); from.put(nk, ck); pq.add(new long[]{nc, nk}); }
            }
        }
        if (found == Long.MIN_VALUE) return null;
        List<long[]> out = new ArrayList<>();
        for (long k = from.getOrDefault(found, start); ; k = from.get(k)) {
            out.add(new long[]{BlockPos.getX(k), c.walkTop(BlockPos.getX(k), BlockPos.getZ(k)), BlockPos.getZ(k)});
            if (k == start) break;
        }
        return out;
    }

    /** Lays the lane in the street block (only over natural ground; existing street / quay / deck blocks are kept). */
    private static int lay(Ctx c, List<long[]> lane) {
        int n = 0;
        for (long[] cell : lane) {
            int x = (int) cell[0], y = (int) cell[1], z = (int) cell[2];
            long k = BlockPos.asLong(x, 0, z);
            if (!c.network.contains(k)) n += VillagePath.lay(c.level, x, y, z, c.street, List.of());
            c.network.add(k);
            c.used.add(k);
            c.grow(x, z);
        }
        return n;
    }

    // ---- boathouse, jetties, boats ----

    private static int[] placeBoathouse(Ctx c) {
        HarbourKit.Piece p = HarbourKit.piece("boathouse");
        List<int[]> cands = new ArrayList<>();
        for (int lx0 = -REACH_X - p.sx(); lx0 <= c.psx + REACH_X; lx0++)
            for (int lz0 = -p.sz(); lz0 <= c.shoreZ + 4; lz0++)
                cands.add(new int[]{lx0, lz0, (int) (Math.hypot(lx0 + p.sx() / 2.0 - c.psx / 2.0, (lz0 + p.wetFrom() - c.shoreZ) * 2) * 10)});
        cands.sort((a, b) -> Integer.compare(a[2], b[2]));
        int routed = 0;
        for (int[] cd : cands) {
            Slot s = slot(c, p, cd[0], cd[1]);
            if (s == null) continue;
            BlockPos door = c.w(cd[0] + p.doorX(), cd[1] + p.doorZ());
            List<long[]> lane = lane(c, door.getX(), door.getZ(), s.cols());
            if (lane == null) { if (++routed > 8) return null; continue; }
            build(c, p, cd[0], cd[1], s);
            return new int[]{door.getX(), door.getZ(), lay(c, lane)};
        }
        return null;
    }

    private static boolean water(Ctx c, int x, int z, int minDepth) {
        if (!PortManager.loaded(c.level, x, z)) return false;
        if (c.level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z) != c.sea) return false;
        if (!c.level.getFluidState(new BlockPos(x, c.sea - 1, z)).is(FluidTags.WATER)) return false;
        return c.sea - c.level.getHeight(Heightmap.Types.OCEAN_FLOOR, x, z) >= minDepth;
    }

    /** A 2-wide, 6-long plank jetty off the quay wall on log piles, a bollard pair and a lamp at its end, a rowboat beside it. */
    private static boolean placeJetty(Ctx c, List<QuayWall.Cell> wall) {
        List<QuayWall.Cell> cells = new ArrayList<>(wall);
        cells.removeIf(q -> q.kind() == QuayWall.Kind.STEP || (q.lx() >= -5 && q.lx() <= c.psx + 4));
        cells.sort((a, b) -> Integer.compare(Math.abs(a.lx() - c.psx / 2), Math.abs(b.lx() - c.psx / 2)));
        Set<Integer> wallZ = new HashSet<>();
        for (QuayWall.Cell q : cells) {
            int lx = q.lx(), lz = q.lz();
            boolean ok = true;
            List<BlockPos> deck = new ArrayList<>();
            for (int u = 0; u < 2 && ok; u++) for (int v = 1; v <= 6 && ok; v++) {
                BlockPos w = c.w(lx + u, lz + v);
                if (c.used.contains(BlockPos.asLong(w.getX(), 0, w.getZ())) && v > 1) ok = false;
                else if (!water(c, w.getX(), w.getZ(), v <= 2 ? 1 : 2)) ok = false;
                else deck.add(w);
            }
            if (!ok) continue;
            // the jetty must not close a rowboat lane or a ship channel
            int x0 = Integer.MAX_VALUE, z0 = Integer.MAX_VALUE, x1 = Integer.MIN_VALUE, z1 = Integer.MIN_VALUE;
            for (BlockPos w : deck) { x0 = Math.min(x0, w.getX()); x1 = Math.max(x1, w.getX()); z0 = Math.min(z0, w.getZ()); z1 = Math.max(z1, w.getZ()); }
            ChannelGuard.Depth depth = (x, z) -> {
                if (!PortManager.loaded(c.level, x, z) || !c.level.getFluidState(new BlockPos(x, c.sea - 1, z)).is(FluidTags.WATER)) return 0;
                return Math.min(12, c.sea - c.level.getHeight(Heightmap.Types.OCEAN_FLOOR, x, z));
            };
            if (ChannelGuard.check(depth, List.of(new ChannelGuard.Box(x0, z0, x1, z1)), 1, 10, 1, 2).blocks()) continue;
            BlockState plank = HarbourKit.role(c.pal, "planks").defaultBlockState(), fence = HarbourKit.role(c.pal, "fence").defaultBlockState();
            Block log = HarbourKit.role(c.pal, "log");
            for (BlockPos w : deck) c.level.setBlock(new BlockPos(w.getX(), c.sea, w.getZ()), plank, 2);
            List<int[]> piles = new ArrayList<>();
            for (int u = 0; u < 2; u++) for (int v : new int[]{3, 6}) {
                BlockPos w = c.w(lx + u, lz + v);
                c.level.setBlock(new BlockPos(w.getX(), c.sea, w.getZ()), log.defaultBlockState(), 2);
                piles.add(new int[]{w.getX(), w.getZ()});
            }
            for (int[] pl : piles)
                for (int y = c.sea - 1; y > c.sea - 30; y--) {
                    BlockPos bp = new BlockPos(pl[0], y, pl[1]);
                    BlockState s = c.level.getBlockState(bp);
                    if (s.isAir() || s.getFluidState().is(FluidTags.WATER) || s.canBeReplaced()) c.level.setBlock(bp, log.defaultBlockState(), 2); else break;
                }
            BlockPos end = c.w(lx, lz + 6), end2 = c.w(lx + 1, lz + 6);
            c.level.setBlock(new BlockPos(end.getX(), c.sea + 1, end.getZ()), fence, 2);
            c.level.setBlock(new BlockPos(end.getX(), c.sea + 2, end.getZ()), fence, 2);
            c.level.setBlock(new BlockPos(end.getX(), c.sea + 3, end.getZ()), Blocks.LANTERN.defaultBlockState(), 2);
            c.level.setBlock(new BlockPos(end2.getX(), c.sea + 1, end2.getZ()), fence, 2);
            for (int u = -1; u <= 2; u++) for (int v = 0; v <= 7; v++) { BlockPos w = c.w(lx + u, lz + v); c.used.add(BlockPos.asLong(w.getX(), 0, w.getZ())); c.grow(w.getX(), w.getZ()); }
            for (BlockPos w : deck) c.network.add(BlockPos.asLong(w.getX(), 0, w.getZ()));
            BlockPos side = c.w(lx + 2, lz + 4);
            if (water(c, side.getX(), side.getZ(), 1) && moor(c.level, side.getX(), side.getZ())) c.boats++;
            return true;
        }
        return false;
    }

    /** An oak rowboat floating at the column (open sea-level water). */
    static boolean moor(ServerLevel level, int x, int z) {
        int sea = level.getSeaLevel();
        if (!level.getFluidState(new BlockPos(x, sea - 1, z)).is(FluidTags.WATER) || !level.getBlockState(new BlockPos(x, sea, z)).isAir()) return false;
        Boat boat = new Boat(level, x + 0.5, sea - 0.45, z + 0.5);
        boat.setVariant(Boat.Type.OAK);
        return level.addFreshEntity(boat);
    }
}
