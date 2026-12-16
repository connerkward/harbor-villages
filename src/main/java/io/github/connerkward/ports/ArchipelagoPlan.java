package io.github.connerkward.ports;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.PriorityQueue;

/**
 * Archipelago stop placement, pure planner (MM-188, Conner Dec 13, 2026: "island stops/ports every ~600 blocks along sea
 * routes on the chosen Tectonic seed, feeding the settlement graph"). No Minecraft types; tested in {@code ArchipelagoPlanTest}.
 * The world glue (sampling the land mask from the chunk generator's heights, placing a stop as a ports-mod node) is a later
 * step and not in this class.
 *
 * <p>Input: a coarse land mask ({@code land[x][z]}, one cell = {@code cell} blocks) and the ports a sea route links, in
 * order. For each leg the planner finds the shortest water path (8-connected A* over water cells), walks it, and once the
 * walked length since the last stop passes {@link Params#spacing}, looks for a coast cell (land next to water) within
 * {@link Params#searchRadius} of the path point. Islands (land components of at most {@link Params#maxIslandCells}) win over
 * mainland coast at the same distance plus {@link Params#islandBonus}; a site closer than {@link Params#minGap} to a port
 * or an earlier stop is skipped. No site found: the leg records a gap at that point and the point half a spacing further on tries again. Nothing is tried within half a spacing of the leg's end (the next port is the stop).
 */
public final class ArchipelagoPlan {
    private ArchipelagoPlan() {}

    public record Params(int cell, double spacing, double searchRadius, int maxIslandCells, double islandBonus, double minGap) {
        public static Params defaults() { return new Params(16, 600, 192, 400, 96, 300); }
    }

    /** A planned stop: the coast cell to build on, the water cell beside it (berth side), and whether it is an island. */
    public record Stop(int landX, int landZ, int waterX, int waterZ, boolean island, int leg) {
        public int blockX(Params p) { return landX * p.cell() + p.cell() / 2; }
        public int blockZ(Params p) { return landZ * p.cell() + p.cell() / 2; }
    }

    /** A point on a leg where no site was found (block coordinates). */
    public record Gap(int x, int z, int leg) {}

    public record Result(List<Stop> stops, List<Gap> gaps, List<int[]> unreachableLegs) {}

    private static final int[][] DIRS = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}, {1, 1}, {1, -1}, {-1, 1}, {-1, -1}};

    /** ports: cell coordinates {x, z} of each port, in route order; a port cell may be land (the planner starts from the nearest water). */
    public static Result plan(boolean[][] land, List<int[]> ports, Params p) {
        int W = land.length, D = land[0].length;
        int[][] comp = components(land);
        int[] compSize = sizes(comp);
        List<Stop> stops = new ArrayList<>();
        List<Gap> gaps = new ArrayList<>();
        List<int[]> unreachable = new ArrayList<>();
        List<int[]> placed = new ArrayList<>();
        for (int[] port : ports) placed.add(port);
        for (int leg = 0; leg + 1 < ports.size(); leg++) {
            int[] a = nearestWater(land, ports.get(leg)), b = nearestWater(land, ports.get(leg + 1));
            List<int[]> path = a == null || b == null ? null : path(land, a, b);
            if (path == null) { unreachable.add(new int[] {leg}); continue; }
            double[] left = new double[path.size()]; // path length still to go from each point
            for (int i = path.size() - 2; i >= 0; i--) {
                int[] q = path.get(i), r = path.get(i + 1);
                left[i] = left[i + 1] + Math.hypot(r[0] - q[0], r[1] - q[1]) * p.cell();
            }
            double since = 0;
            for (int i = 1; i < path.size(); i++) {
                int[] q = path.get(i - 1), r = path.get(i);
                since += Math.hypot(r[0] - q[0], r[1] - q[1]) * p.cell();
                if (since < p.spacing() || left[i] < p.spacing() / 2) continue; // the next port is the stop
                Stop s = site(land, comp, compSize, r, placed, p, leg);
                if (s == null) { gaps.add(new Gap(r[0] * p.cell(), r[1] * p.cell(), leg)); since = p.spacing() / 2; continue; }
                stops.add(s);
                placed.add(new int[] {s.landX(), s.landZ()});
                since = 0;
            }
        }
        return new Result(stops, gaps, unreachable);
    }

    static Stop site(boolean[][] land, int[][] comp, int[] compSize, int[] at, List<int[]> placed, Params p, int leg) {
        int rad = (int) Math.ceil(p.searchRadius() / p.cell());
        double best = Double.MAX_VALUE;
        Stop pick = null;
        for (int x = at[0] - rad; x <= at[0] + rad; x++)
            for (int z = at[1] - rad; z <= at[1] + rad; z++) {
                if (!in(land, x, z) || !land[x][z]) continue;
                double d = Math.hypot(x - at[0], z - at[1]) * p.cell();
                if (d > p.searchRadius()) continue;
                int[] w = waterNeighbour(land, x, z);
                if (w == null) continue;
                if (tooClose(placed, x, z, p)) continue;
                boolean island = compSize[comp[x][z]] <= p.maxIslandCells();
                double score = d - (island ? p.islandBonus() : 0);
                if (score < best) { best = score; pick = new Stop(x, z, w[0], w[1], island, leg); }
            }
        return pick;
    }

    static boolean tooClose(List<int[]> placed, int x, int z, Params p) {
        for (int[] q : placed) if (Math.hypot(q[0] - x, q[1] - z) * p.cell() < p.minGap()) return true;
        return false;
    }

    static int[] waterNeighbour(boolean[][] land, int x, int z) {
        for (int k = 0; k < 4; k++) {
            int nx = x + DIRS[k][0], nz = z + DIRS[k][1];
            if (in(land, nx, nz) && !land[nx][nz]) return new int[] {nx, nz};
        }
        return null;
    }

    static int[] nearestWater(boolean[][] land, int[] c) {
        if (in(land, c[0], c[1]) && !land[c[0]][c[1]]) return c;
        for (int r = 1; r < 64; r++)
            for (int x = c[0] - r; x <= c[0] + r; x++)
                for (int z = c[1] - r; z <= c[1] + r; z++)
                    if ((Math.abs(x - c[0]) == r || Math.abs(z - c[1]) == r) && in(land, x, z) && !land[x][z]) return new int[] {x, z};
        return null;
    }

    /** 8-connected A* over water cells; diagonal moves may not cut a land corner. */
    static List<int[]> path(boolean[][] land, int[] a, int[] b) {
        int W = land.length, D = land[0].length;
        double[] g = new double[W * D];
        int[] from = new int[W * D];
        Arrays.fill(g, Double.MAX_VALUE);
        Arrays.fill(from, -1);
        PriorityQueue<double[]> open = new PriorityQueue<>((u, v) -> Double.compare(u[0], v[0]));
        int start = a[0] * D + a[1], goal = b[0] * D + b[1];
        g[start] = 0;
        open.add(new double[] {Math.hypot(a[0] - b[0], a[1] - b[1]), start});
        while (!open.isEmpty()) {
            double[] cur = open.poll();
            int i = (int) cur[1];
            if (i == goal) break;
            int x = i / D, z = i % D;
            if (cur[0] - Math.hypot(x - b[0], z - b[1]) > g[i] + 1e-9) continue;
            for (int[] d : DIRS) {
                int nx = x + d[0], nz = z + d[1];
                if (!in(land, nx, nz) || land[nx][nz]) continue;
                if (d[0] != 0 && d[1] != 0 && (land[x + d[0]][z] || land[x][z + d[1]])) continue;
                int j = nx * D + nz;
                double ng = g[i] + Math.hypot(d[0], d[1]);
                if (ng < g[j]) { g[j] = ng; from[j] = i; open.add(new double[] {ng + Math.hypot(nx - b[0], nz - b[1]), j}); }
            }
        }
        if (g[goal] == Double.MAX_VALUE) return null;
        List<int[]> out = new ArrayList<>();
        for (int i = goal; i != -1; i = from[i]) out.add(0, new int[] {i / D, i % D});
        return out;
    }

    /** 4-connected land components, numbered from 1; water cells stay 0. */
    static int[][] components(boolean[][] land) {
        int W = land.length, D = land[0].length, next = 1;
        int[][] c = new int[W][D];
        ArrayDeque<int[]> q = new ArrayDeque<>();
        for (int x = 0; x < W; x++)
            for (int z = 0; z < D; z++) {
                if (!land[x][z] || c[x][z] != 0) continue;
                c[x][z] = next;
                q.add(new int[] {x, z});
                while (!q.isEmpty()) {
                    int[] u = q.poll();
                    for (int k = 0; k < 4; k++) {
                        int nx = u[0] + DIRS[k][0], nz = u[1] + DIRS[k][1];
                        if (in(land, nx, nz) && land[nx][nz] && c[nx][nz] == 0) { c[nx][nz] = next; q.add(new int[] {nx, nz}); }
                    }
                }
                next++;
            }
        return c;
    }

    static int[] sizes(int[][] comp) {
        int max = 0;
        for (int[] row : comp) for (int v : row) max = Math.max(max, v);
        int[] s = new int[max + 1];
        for (int[] row : comp) for (int v : row) s[v]++;
        return s;
    }

    static boolean in(boolean[][] land, int x, int z) { return x >= 0 && z >= 0 && x < land.length && z < land[0].length; }
}
