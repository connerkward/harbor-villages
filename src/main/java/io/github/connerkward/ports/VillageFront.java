package io.github.connerkward.ports;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

/**
 * Village integration of a placed port (flag {@code villageIntegrate}, DECISIONS 2026-12-09): lamp posts along the waterfront street,
 * a promenade row joining the quay wall to it, and 1 (T1) to 3 (T3) small harbour-front pieces at the land head, all in the village
 * palette's roles. Plans are pure (port-local coordinates: x along the quay, z land -> water) and unit-tested; {@link #build} places them.
 */
final class VillageFront {
    private VillageFront() {}

    /** One block of a harbour-front piece: footprint cell (u, v in 0..2), height above the ground (1 = on it), a palette role or block name, facing 'N' = toward the land. */
    record Part(int u, int y, int v, String role, char face) {}

    static final String[] KINDS = {"stall", "rack", "crates", "bench"};
    /** A lamp post every this many centre-line cells. */
    static final int LAMP_EVERY = 8;

    static int pieces(int tier) { return Math.max(1, Math.min(3, tier)); }

    /** Indices into the centre line (n cells, start at the port) that carry a lamp post: every 8th, never within 3 of either end. */
    static List<Integer> lampIndices(int n) {
        List<Integer> out = new ArrayList<>();
        for (int k = 4; k < n - 3; k += LAMP_EVERY) out.add(k);
        return out;
    }

    static List<Part> piece(String kind) {
        List<Part> o = new ArrayList<>();
        switch (kind) {
            case "stall" -> {
                for (int u : new int[]{0, 2}) for (int v : new int[]{0, 2}) { o.add(new Part(u, 1, v, "fence", (char) 0)); o.add(new Part(u, 2, v, "fence", (char) 0)); }
                for (int u = 0; u < 3; u++) for (int v = 0; v < 3; v++) o.add(new Part(u, 3, v, "roof_slab", (char) 0));
                o.add(new Part(1, 1, 0, "slab", (char) 0));
                o.add(new Part(1, 1, 1, "barrel", (char) 0));
            }
            case "rack" -> {
                for (int u : new int[]{0, 2}) { o.add(new Part(u, 1, 1, "fence", (char) 0)); o.add(new Part(u, 2, 1, "fence", (char) 0)); }
                o.add(new Part(1, 2, 1, "fence", (char) 0));
                o.add(new Part(1, 1, 1, "dried_kelp_block", (char) 0));
                o.add(new Part(1, 1, 2, "barrel", (char) 0));
            }
            case "crates" -> {
                o.add(new Part(0, 1, 0, "barrel", (char) 0)); o.add(new Part(1, 1, 0, "barrel", (char) 0)); o.add(new Part(0, 2, 0, "barrel", (char) 0));
                o.add(new Part(2, 1, 1, "barrel", (char) 0)); o.add(new Part(1, 1, 2, "barrel", (char) 0)); o.add(new Part(0, 1, 2, "barrel", (char) 0));
            }
            default -> {   // bench facing the water, with a lamp post at one end
                for (int u = 0; u < 3; u++) o.add(new Part(u, 1, 1, "stairs", 'N'));   // the tall half is the back, on the land side
                o.add(new Part(2, 1, 0, "fence", (char) 0)); o.add(new Part(2, 2, 0, "fence", (char) 0)); o.add(new Part(2, 3, 0, "light", (char) 0));
            }
        }
        return o;
    }

    /**
     * Port-local origins {x, z} of the 3x3 slots to try, nearest the land head's inland middle first: x from 12 west to 8 east of the dock,
     * z from 3 blocks inland of the dock edge (z -4..-2 is the street's side) down to the shore row (0..2). Never inside the dock footprint.
     */
    static List<int[]> slots(int sx) {
        List<int[]> out = new ArrayList<>();
        for (int x = -14; x <= sx + 10; x++)
            for (int z = -12; z <= 0; z++) {
                boolean overDock = x + 2 >= 0 && x <= sx - 1 && z + 2 >= 0;   // would stand on the dock's land head
                if (!overDock) out.add(new int[]{x, z});
            }
        double cx = sx / 2.0;
        out.sort((a, b) -> Double.compare(Math.hypot(a[0] + 1 - cx, a[1] + 1 + 3), Math.hypot(b[0] + 1 - cx, b[1] + 1 + 3)));
        return out;
    }

    /** Deterministic piece kinds for one village: {@code count} distinct kinds. */
    static List<String> kinds(long key, int count) {
        List<String> all = new ArrayList<>(List.of(KINDS));
        java.util.Collections.shuffle(all, new Random(key * 0x9E3779B97F4A7C15L + 31));
        return all.subList(0, Math.min(count, all.size()));
    }

    /**
     * Promenade joining the quay wall to the waterfront street (port-local {x, z}): one block landward of every wall / post cell,
     * the link up the dock's side to the inland row z = -1, and that row across to the street's start at x = sx / 2.
     */
    static List<int[]> promenade(List<QuayWall.Cell> wall, int sx) {
        Set<Long> seen = new HashSet<>();
        List<int[]> out = new ArrayList<>();
        for (int dir : new int[]{1, -1}) {
            int edge = dir > 0 ? sx : -1, firstZ = Integer.MIN_VALUE;
            for (QuayWall.Cell c : wall) {
                if (c.kind() == QuayWall.Kind.STEP || (dir > 0 ? c.lx() < sx : c.lx() >= 0)) continue;
                add(out, seen, c.lx(), c.lz() - 1);
                if (c.lx() == edge) firstZ = c.lz() - 1;
            }
            if (firstZ == Integer.MIN_VALUE) continue;
            for (int z = -1; z < firstZ; z++) add(out, seen, edge, z);
            for (int x = Math.min(edge, sx / 2); x <= Math.max(edge, sx / 2); x++) add(out, seen, x, -1);
        }
        return out;
    }

    private static void add(List<int[]> out, Set<Long> seen, int x, int z) { if (seen.add(BlockPos.asLong(x, 0, z))) out.add(new int[]{x, z}); }

    // ---- placement (server thread) ----

    /** Returns a log fragment (" | front: ..."). */
    static String build(ServerLevel level, com.google.gson.JsonObject sc, BlockPos origin, Rotation rot, String pal, List<BoundingBox> avoid,
                        int tier, long key, VillagePath.Result path, List<QuayWall.Cell> wall) {
        int sx = sc.getAsJsonArray("size").get(0).getAsInt(), sea = level.getSeaLevel();
        Map<String, String> roles = Palettes.roles(pal);
        Set<Long> used = new HashSet<>(path.laid());   // world columns already taken (street, promenade)
        // lamps along the street
        int lamps = 0;
        List<int[]> centre = path.centre();
        BlockState light = Palettes.block(roles.get("light")).defaultBlockState(), fence = Palettes.block(roles.get("fence")).defaultBlockState();
        for (int k : lampIndices(centre.size())) {
            int[] c = centre.get(k);
            int[] side = null;
            int pref = (k / LAMP_EVERY) % 2 == 0 ? 1 : -1;
            int[][] cand = {{pref, 0}, {-pref, 0}, {0, pref}, {0, -pref}};
            for (int[] d : cand) {
                if (!path.laid().contains(BlockPos.asLong(c[0] + d[0], 0, c[2] + d[1]))) continue;
                // outer lane only: the next cell out must not also be street, or the lamp stands mid-road (3 wide: centre +-1 are the edges)
                side = d; break;
            }
            if (side == null) continue;
            BlockPos base = new BlockPos(c[0] + side[0], c[1], c[2] + side[1]);
            if (!clear(level, base, 3, avoid)) continue;
            level.setBlock(base.above(1), fence, 2);
            level.setBlock(base.above(2), fence, 2);
            level.setBlock(base.above(3), light, 2);
            lamps++;
            used.add(BlockPos.asLong(base.getX(), 0, base.getZ()));
        }
        // promenade
        int prom = 0;
        if (wall != null && !wall.isEmpty()) {
            BlockState style = path.style() != null ? path.style() : Palettes.block(roles.get("path")).defaultBlockState();
            for (int[] c : promenade(wall, sx)) {
                BlockPos w = world(c[0], c[1], origin, rot);
                if (PortManager.inAny(avoid, w.getX(), w.getZ()) || !PortManager.loaded(level, w.getX(), w.getZ())) continue;
                if (used.contains(BlockPos.asLong(w.getX(), 0, w.getZ()))) continue;
                int y = PortManager.realTop(level, w.getX(), w.getZ());
                if (y == Integer.MIN_VALUE || y < sea - 1 || y > sea + 4) continue;
                if (level.getBlockState(new BlockPos(w.getX(), y + 1, w.getZ())).getFluidState().is(FluidTags.WATER)) continue;
                if (VillagePath.lay(level, w.getX(), y, w.getZ(), style, avoid) > 0) { prom++; used.add(BlockPos.asLong(w.getX(), 0, w.getZ())); }
            }
            // wall posts and the promenade must read as one edge: promenade columns also keep the wall's own cells out of the cluster slots
            for (QuayWall.Cell c : wall) { BlockPos w = world(c.lx(), c.lz(), origin, rot); used.add(BlockPos.asLong(w.getX(), 0, w.getZ())); }
        }
        // harbour-front pieces
        List<String> built = new ArrayList<>();
        int want = pieces(tier);
        List<String> kinds = kinds(key, want + 1);   // one spare kind: a slot that fails does not cost the count
        int ki = 0;
        Map<String, Integer> refusedBy = new java.util.TreeMap<>();
        int tried = 0;
        for (int[] s : slots(sx)) {
            if (built.size() >= want || ki >= kinds.size()) break;
            String kind = kinds.get(ki);
            if (tried++ > 400) break;
            if (ringTouches(s[0], s[1], origin, rot, path.laid(), used)) continue;   // keep one block clear of the street, the wall and other pieces
            String why = placePiece(level, origin, rot, roles, s[0], s[1], kind, avoid, used, sea);
            if (why == null) { built.add(kind); ki++; } else refusedBy.merge(why.replaceAll("[-0-9()]+", "").trim(), 1, Integer::sum);
        }
        return " | front: " + lamps + " lamps, promenade " + prom + ", pieces " + built + (refusedBy.isEmpty() ? "" : " (slots refused " + refusedBy + ")");
    }

    /** True if the 5x5 ring around a 3x3 slot touches a column already used (street, promenade, wall, another piece). */
    private static boolean ringTouches(int lx0, int lz0, BlockPos origin, Rotation rot, Set<Long> laid, Set<Long> used) {
        for (int u = -1; u <= 3; u++) for (int v = -1; v <= 3; v++) {
            BlockPos w = world(lx0 + u, lz0 + v, origin, rot);
            long k = BlockPos.asLong(w.getX(), 0, w.getZ());
            if (laid.contains(k) || used.contains(k)) return true;
        }
        return false;
    }

    /** Air or natural clutter (plants, leaves, trunks) above the base for {@code h} blocks, base column not in a village piece. */
    private static boolean clear(ServerLevel level, BlockPos base, int h, List<BoundingBox> avoid) {
        if (PortManager.inAny(avoid, base.getX(), base.getZ())) return false;
        for (int k = 1; k <= h; k++) {
            BlockState st = level.getBlockState(base.above(k));
            if (!st.isAir() && !(PortManager.natural(st) && st.getFluidState().isEmpty())) return false;
        }
        return true;
    }

    private static BlockPos world(int lx, int lz, BlockPos origin, Rotation rot) {
        return StructureTemplate.transform(new BlockPos(lx, 0, lz), Mirror.NONE, rot, BlockPos.ZERO).offset(origin.getX(), 0, origin.getZ());
    }

    private static String placePiece(ServerLevel level, BlockPos origin, Rotation rot, Map<String, String> roles, int lx0, int lz0, String kind,
                                      List<BoundingBox> avoid, Set<Long> used, int sea) {
        int[][] top = new int[3][3];
        int min = Integer.MAX_VALUE, max = Integer.MIN_VALUE;
        for (int u = 0; u < 3; u++) for (int v = 0; v < 3; v++) {
            BlockPos w = world(lx0 + u, lz0 + v, origin, rot);
            if (!PortManager.loaded(level, w.getX(), w.getZ())) return "unloaded";
            if (PortManager.inAny(avoid, w.getX(), w.getZ())) return "village piece";
            if (used.contains(BlockPos.asLong(w.getX(), 0, w.getZ()))) return "street/promenade/wall";
            int y = PortManager.realTop(level, w.getX(), w.getZ());
            if (y == Integer.MIN_VALUE) return "no ground";
            if (y < sea - 1 || y > sea + 4) return "height " + (y - sea);   // dry, low ground only
            BlockState surf = level.getBlockState(new BlockPos(w.getX(), level.getHeight(Heightmap.Types.WORLD_SURFACE, w.getX(), w.getZ()) - 1, w.getZ()));
            if (PortManager.isRoadBlock(surf)) return "road";
            if (surf.getFluidState().is(FluidTags.WATER)) return "water";   // road, bridge deck, other port, water
            if (!clear(level, new BlockPos(w.getX(), y, w.getZ()), 4, avoid)) return "obstructed";
            top[u][v] = y; min = Math.min(min, y); max = Math.max(max, y);
        }
        if (max - min > 1) return "not flat (" + (max - min) + ")";   // flat ground only
        Direction water = rot.rotate(Direction.SOUTH);
        for (int u = 0; u < 3; u++) for (int v = 0; v < 3; v++) {
            BlockPos w = world(lx0 + u, lz0 + v, origin, rot);
            for (int y = top[u][v] + 1; y <= max; y++) level.setBlock(new BlockPos(w.getX(), y, w.getZ()), level.getBlockState(new BlockPos(w.getX(), top[u][v], w.getZ())), 2);
            for (int k = 1; k <= 4; k++) { BlockPos bp = new BlockPos(w.getX(), max + k, w.getZ()); if (!level.getBlockState(bp).isAir()) level.setBlock(bp, Blocks.AIR.defaultBlockState(), 2); }
            used.add(BlockPos.asLong(w.getX(), 0, w.getZ()));
        }
        for (Part pt : piece(kind)) {
            BlockPos w = world(lx0 + pt.u(), lz0 + pt.v(), origin, rot);
            Block b = pt.role().equals("barrel") || pt.role().equals("dried_kelp_block") ? Palettes.block(pt.role()) : Palettes.block(roles.get(pt.role()));
            BlockState st = b.defaultBlockState();
            if (pt.face() == 'N' && st.hasProperty(BlockStateProperties.HORIZONTAL_FACING)) st = st.setValue(BlockStateProperties.HORIZONTAL_FACING, water.getOpposite());
            BlockPos at = new BlockPos(w.getX(), max + pt.y(), w.getZ());
            level.setBlock(at, st, 2);
            if (pt.role().equals("stairs")) HarbourKit.cushion(level, at, "brown");
        }
        return null;
    }
}
