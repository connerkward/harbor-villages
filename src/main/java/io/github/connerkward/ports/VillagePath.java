package io.github.connerkward.ports;

import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.PriorityQueue;

/**
 * Joins a placed port to its village: a path from the port's inland edge to the nearest village street piece, over real ground,
 * made of the street's own surface block (dirt path in most villages). Never crosses water, never goes through a building, steps
 * at most one block between neighbouring columns. Runs on the server thread over chunks that are already loaded.
 */
final class VillagePath {
    private VillagePath() {}

    /** Farthest the path may run (blocks, straight-line gap from the port to the street); beyond that no path is made. */
    static final int MAX_GAP = 64;
    private static final int[][] DIRS = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};

    /** Log fragment (starts with " | path"), plus (villageIntegrate) the cells laid: world {x, y, z} of the centre line, and of every block laid. */
    record Result(String log, List<int[]> centre, java.util.Set<Long> laid, BlockState style) {
        static Result of(String log) { return new Result(log, List.of(), java.util.Set.of(), null); }
    }

    static String connect(ServerLevel level, JsonObject sc, BlockPos origin, Rotation rot, PortSavedData.Node node, List<BoundingBox> avoid) {
        return connect(level, sc, origin, rot, node, avoid, null, false, MAX_GAP).log();
    }

    /** {@code pal} = village palette id (its {@code path} role styles the road when the street's own block is unusable); {@code wide} = 3 wide (villageIntegrate), else 2. */
    static Result connect(ServerLevel level, JsonObject sc, BlockPos origin, Rotation rot, PortSavedData.Node node, List<BoundingBox> avoid, String pal, boolean wide) {
        return connect(level, sc, origin, rot, node, avoid, pal, wide, MAX_GAP);
    }

    /** {@code maxGap}: farthest straight-line gap to a street (annex ports, Q201 D, run the road up to annexMaxGap). */
    static Result connect(ServerLevel level, JsonObject sc, BlockPos origin, Rotation rot, PortSavedData.Node node, List<BoundingBox> avoid, String pal, boolean wide, int maxGap) {
        PortManager.VillageInfo vi = PortManager.villageInfo(level, node.villageKey() == 0 ? null : new ChunkPos(node.villageKey()), node.village());
        List<BoundingBox> streets = vi.streets().isEmpty() ? vi.all() : vi.streets();
        if (streets.isEmpty()) return Result.of(" | path: no village pieces read");
        int sx = sc.getAsJsonArray("size").get(0).getAsInt();
        BlockPos e = StructureTemplate.transform(new BlockPos(sx / 2, 0, -1), Mirror.NONE, rot, BlockPos.ZERO).offset(origin.getX(), 0, origin.getZ());
        int gap = SiteGuard.gap(streets, e.getX(), e.getZ(), e.getX(), e.getZ());
        if (gap == 0) return Result.of(" | path: port already touches a village street");
        if (gap > maxGap) return Result.of(" | path: nearest street " + gap + " blocks away, none made");
        List<BoundingBox> blocked = new ArrayList<>(avoid);
        blocked.removeAll(streets);
        BoundingBox nearest = null;
        int best = Integer.MAX_VALUE;
        for (BoundingBox b : streets) { int g = SiteGuard.gap(List.of(b), e.getX(), e.getZ(), e.getX(), e.getZ()); if (g < best) { best = g; nearest = b; } }
        int x0 = Math.min(e.getX(), nearest.minX()) - 48, x1 = Math.max(e.getX(), nearest.maxX()) + 48;
        int z0 = Math.min(e.getZ(), nearest.minZ()) - 48, z1 = Math.max(e.getZ(), nearest.maxZ()) + 48;
        int w = x1 - x0 + 1, d = z1 - z0 + 1;
        int[] h = new int[w * d];   // real ground top, MIN_VALUE = not walkable
        java.util.Arrays.fill(h, Integer.MIN_VALUE - 1);   // unknown
        final BoundingBox goal = nearest;
        long[] cost = new long[w * d];
        java.util.Arrays.fill(cost, Long.MAX_VALUE);
        int[] from = new int[w * d];
        java.util.Arrays.fill(from, -1);
        int si = (e.getZ() - z0) * w + (e.getX() - x0);
        PriorityQueue<long[]> pq = new PriorityQueue<>((a, b) -> Long.compare(a[0], b[0]));
        cost[si] = 0;
        pq.add(new long[]{0, si});
        int found = -1, expanded = 0;
        while (!pq.isEmpty() && expanded < 60_000) {
            long[] cur = pq.poll();
            int ci = (int) cur[1];
            if (cur[0] - heur(ci, w, x0, z0, goal) > cost[ci]) continue;
            expanded++;
            int cx = x0 + ci % w, cz = z0 + ci / w;
            if (ci != si && PortManager.inAny(streets, cx, cz)) { found = ci; break; }
            int cy = height(level, h, ci, w, x0, z0, blocked, goal);
            for (int[] dd : DIRS) {
                int nx = cx + dd[0], nz = cz + dd[1];
                if (nx < x0 || nx > x1 || nz < z0 || nz > z1) continue;
                int ni = (nz - z0) * w + (nx - x0);
                int ny = height(level, h, ni, w, x0, z0, blocked, goal);
                if (ny == Integer.MIN_VALUE || Math.abs(ny - cy) > 1) continue;
                long nc = cost[ci] + 10 + 6L * Math.abs(ny - cy);
                if (nc < cost[ni]) { cost[ni] = nc; from[ni] = ci; pq.add(new long[]{nc + heur(ni, w, x0, z0, goal), ni}); }
            }
        }
        if (found < 0) return Result.of(" | path: no walkable route to the street within " + expanded + " columns, none made");
        // the street's own surface block
        int gi = found, gx = x0 + gi % w, gz = z0 + gi / w;
        BlockState style = level.getBlockState(new BlockPos(gx, level.getHeight(Heightmap.Types.WORLD_SURFACE, gx, gz) - 1, gz));
        BlockState fallback = pal == null ? Blocks.DIRT_PATH.defaultBlockState() : Palettes.block(Palettes.roles(pal).get("path")).defaultBlockState();
        if (!(PortManager.isRoadBlock(style) && !style.is(net.minecraft.tags.BlockTags.PLANKS) && !style.is(net.minecraft.tags.BlockTags.WOODEN_SLABS)
                && style.getBlock().defaultBlockState().isCollisionShapeFullBlock(level, BlockPos.ZERO)) && !style.is(Blocks.DIRT_PATH)) style = fallback;
        if (style.is(Blocks.COBBLESTONE_SLAB) || style.is(Blocks.MUD_BRICK_SLAB)) style = fallback;
        int placed = 0;
        List<Integer> chain = new ArrayList<>();
        for (int i = from[found]; i != -1 && i != si; i = from[i]) chain.add(i);
        chain.add(si);
        for (int i : chain) placed += lay(level, x0 + i % w, h[i], z0 + i / w, style, blocked);
        // side lanes (streets are wider than a trail): 3 wide = a lane each side of the centre line, 2 wide = one lane; only where level and free
        java.util.Set<Long> laid = new java.util.HashSet<>();
        List<int[]> centre = new ArrayList<>();
        for (int i : chain) { laid.add(BlockPos.asLong(x0 + i % w, 0, z0 + i / w)); centre.add(new int[]{x0 + i % w, h[i], z0 + i / w}); }
        java.util.Set<Integer> inChain = new java.util.HashSet<>(chain);
        for (int k = 0; k < chain.size(); k++) {
            int i = chain.get(k);
            int cx = x0 + i % w, cz = z0 + i / w;
            boolean alongX = false, alongZ = false;
            for (int nb : new int[]{k > 0 ? chain.get(k - 1) : i, k + 1 < chain.size() ? chain.get(k + 1) : i}) {
                if (nb == i) continue;
                if (x0 + nb % w != cx) alongX = true; else alongZ = true;
            }
            if (!alongX && !alongZ) alongX = true;
            List<int[]> sides = new ArrayList<>();
            if (alongX) { sides.add(new int[]{0, 1}); if (wide) sides.add(new int[]{0, -1}); }
            if (alongZ) { sides.add(new int[]{1, 0}); if (wide) sides.add(new int[]{-1, 0}); }
            for (int[] dd : sides) {
                int nx = cx + dd[0], nz = cz + dd[1];
                if (nx < x0 || nx > x1 || nz < z0 || nz > z1) continue;
                int ni = (nz - z0) * w + (nx - x0);
                if (inChain.contains(ni)) continue;
                int ny = height(level, h, ni, w, x0, z0, blocked, goal);
                if (ny == h[i] && ny != Integer.MIN_VALUE) {
                    int n = lay(level, nx, ny, nz, style, blocked);
                    if (n > 0) { placed += n; laid.add(BlockPos.asLong(nx, 0, nz)); }
                }
            }
        }
        PortManager.STAT_PATHS.incrementAndGet();
        return new Result(" | path: " + placed + " blocks of " + net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(style.getBlock()).getPath()
                + " from " + e.toShortString() + " to the street at " + gx + "," + gz, centre, laid, style);
    }

    private static boolean inBox(BoundingBox b, int x, int z) { return x >= b.minX() && x <= b.maxX() && z >= b.minZ() && z <= b.maxZ(); }

    private static int heur(int i, int w, int x0, int z0, BoundingBox g) {
        int x = x0 + i % w, z = z0 + i / w;
        int dx = Math.max(0, Math.max(g.minX() - x, x - g.maxX())), dz = Math.max(0, Math.max(g.minZ() - z, z - g.maxZ()));
        return 10 * (dx + dz);
    }

    /** Real ground top of a column if it can be walked (loaded, dry, outside every non-street piece), else MIN_VALUE. Cached in h. */
    private static int height(ServerLevel level, int[] h, int i, int w, int x0, int z0, List<BoundingBox> blocked, BoundingBox goal) {
        if (h[i] != Integer.MIN_VALUE - 1) return h[i];
        int x = x0 + i % w, z = z0 + i / w, r = Integer.MIN_VALUE;
        if (PortManager.loaded(level, x, z) && !PortManager.inAny(blocked, x, z)) {
            int y = PortManager.realTop(level, x, z);
            if (y != Integer.MIN_VALUE) {
                BlockState above = level.getBlockState(new BlockPos(x, y + 1, z));
                boolean wet = above.getFluidState().is(FluidTags.WATER) || level.getBlockState(new BlockPos(x, y, z)).getFluidState().is(FluidTags.WATER);
                if (!wet && y >= level.getSeaLevel() - 1) r = y;
            }
        }
        h[i] = r;
        return r;
    }

    /** One path cell: surface block at the ground top, trees / plants above it cleared to head height. */
    static int lay(ServerLevel level, int x, int y, int z, BlockState style, List<BoundingBox> blocked) {
        if (y == Integer.MIN_VALUE || PortManager.inAny(blocked, x, z)) return 0;
        BlockPos.MutableBlockPos mp = new BlockPos.MutableBlockPos();
        BlockState cur = level.getBlockState(mp.set(x, y, z));
        if (!PortManager.terrain(cur)) return 0;
        for (int k = 1; k <= 3; k++) {
            BlockState st = level.getBlockState(mp.set(x, y + k, z));
            if (!st.isAir() && PortManager.natural(st)) level.setBlock(mp, Blocks.AIR.defaultBlockState(), 2);
        }
        level.setBlock(mp.set(x, y, z), style, 2);
        return 1;
    }
}
