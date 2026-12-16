package io.github.connerkward.ports;

import java.util.ArrayDeque;
import java.util.List;

/**
 * Channel guard: a harbour (a port from this or another mod) must not close off a navigable
 * channel. Pure function of a water-depth sampler and the harbour's footprint, so it runs on worldgen threads (noise
 * heights) and on ports-mod's real-terrain snapshot alike, and gives the same answer on every run.
 *
 * <p><b>Corridor.</b> The same definition as the canal-city navigation validator ({@code tools/canal-city/navcheck.mjs},
 * {@code docs/experiments/2026-12-05-canal-city-layouts.md}): a vessel of tier t needs a clear strip {@link #CORRIDOR}[t]
 * blocks wide (T1 3: vanilla boat 1.375 wide; T2 8: Small Ship collision box 3.5 wide + 2.25 each side; T3 24: Sable
 * wooden hull 23 wide) over water at least {@link #DEPTH}[t] deep ({@link WaterSolver#TIER} for T2/T3; T1 is 1: a vanilla
 * boat floats in one block of water, so a rowboat lane needs only that).
 *
 * <p><b>Test.</b> On a grid of {@code step} blocks over the footprint plus {@code margin}, mask B = water deep enough for
 * tier t (the terrain without the harbour), A = B minus the footprint. A vessel centre can stand where a
 * corridor-wide square is all water (B and A eroded by the corridor). The harbour blocks tier t when two pieces of
 * eroded A that each reach the window's edge (water that goes on beyond the harbour) were one piece of eroded B: the
 * harbour cut a through route, or narrowed it below the corridor. Water that does not reach the edge on one side (a
 * dead-end cove the harbour sits in) is not a channel. Tiers below {@code minTier} are not checked.
 */
public final class ChannelGuard {
    private ChannelGuard() {}

    /** Corridor width per vessel tier (blocks); canal-city navcheck.mjs CORRIDOR, keep the two in step. */
    public static final int[] CORRIDOR = {0, 3, 8, 24};

    /**
     * Water depth per tier (blocks of water at sea level). T2/T3 = {@link WaterSolver#TIER}; T1 = 1, not WaterSolver's 2:
     * the vanilla boat (1.375 x 0.5625) floats on a single water block, and rowboat-only creeks are mostly 1-2 deep.
     */
    public static final int[] DEPTH = {0, 1, WaterSolver.TIER[2][1], WaterSolver.TIER[3][1]};

    /** Water rows at sea level at (x, z): 0 for dry land. */
    @FunctionalInterface
    public interface Depth {
        int at(int x, int z);
    }

    /** Inclusive x/z box. */
    public record Box(int x0, int z0, int x1, int z1) {}

    /** {@code tier} 0: no channel closed. Otherwise the highest tier whose through route the footprint cuts. */
    public record Verdict(int tier, int samples, String why) {
        public boolean blocks() { return tier > 0; }
    }

    public static Verdict check(Depth depth, List<Box> footprint, int step, int margin, int minTier) {
        return check(depth, footprint, step, margin, minTier, 3);
    }

    /** Tiers {@code minTier..maxTier} only (callers run T1 on a finer grid than T2/T3). */
    public static Verdict check(Depth depth, List<Box> footprint, int step, int margin, int minTier, int maxTier) {
        if (footprint.isEmpty()) return new Verdict(0, 0, "no footprint");
        int fx0 = Integer.MAX_VALUE, fz0 = Integer.MAX_VALUE, fx1 = Integer.MIN_VALUE, fz1 = Integer.MIN_VALUE;
        for (Box b : footprint) {
            fx0 = Math.min(fx0, b.x0()); fz0 = Math.min(fz0, b.z0()); fx1 = Math.max(fx1, b.x1()); fz1 = Math.max(fz1, b.z1());
        }
        int x0 = Math.floorDiv(fx0 - margin, step) * step, z0 = Math.floorDiv(fz0 - margin, step) * step;
        int nx = (fx1 + margin - x0) / step + 1, nz = (fz1 + margin - z0) / step + 1;
        int[] d = new int[nx * nz];
        boolean[] foot = new boolean[nx * nz];
        for (int i = 0; i < nx; i++) for (int j = 0; j < nz; j++) {
            int x = x0 + i * step, z = z0 + j * step;
            for (Box b : footprint) {   // the cell [x, x+step) x [z, z+step) overlaps the box
                if (x + step - 1 >= b.x0() && x <= b.x1() && z + step - 1 >= b.z0() && z <= b.z1()) { foot[i * nz + j] = true; break; }
            }
        }
        int samples = nx * nz;
        // Dry footprint first (MM-133, pure perf, same verdict): a tier is only tested when some footprint cell holds water
        // DEPTH[t] deep ("wetFoot" below), and DEPTH rises with t, so when no footprint cell reaches the lowest checked tier's
        // depth every tier is skipped and the answer is "clear" without sampling the rest of the window.
        int lo = Math.max(1, minTier), hi = Math.min(3, maxTier);
        if (lo > hi) return new Verdict(0, samples, "clear");
        boolean anyWet = false;
        for (int c = 0; c < d.length; c++) {
            if (!foot[c]) continue;
            d[c] = depth.at(x0 + (c / nz) * step, z0 + (c % nz) * step);
            anyWet |= d[c] >= DEPTH[lo];
        }
        if (!anyWet) return new Verdict(0, samples, "clear");
        for (int c = 0; c < d.length; c++) if (!foot[c]) d[c] = depth.at(x0 + (c / nz) * step, z0 + (c % nz) * step);
        for (int t = Math.min(3, maxTier); t >= Math.max(1, minTier); t--) {
            int need = DEPTH[t];
            int k = Math.max(1, (CORRIDOR[t] + step - 1) / step);
            if (k >= nx || k >= nz) continue;
            boolean[] b = new boolean[nx * nz], a = new boolean[nx * nz];
            boolean wetFoot = false;
            for (int c = 0; c < b.length; c++) {
                b[c] = d[c] >= need;
                a[c] = b[c] && !foot[c];
                wetFoot |= b[c] && foot[c];
            }
            if (!wetFoot) continue;   // the harbour stands on nothing this tier sails
            int mx = nx - k + 1, mz = nz - k + 1;
            boolean[] eb = erode(b, nx, nz, k), ea = erode(a, nx, nz, k);
            int[] lb = label(eb, mx, mz), la = label(ea, mx, mz);
            // EA pieces that reach the window edge, by the EB piece they lie in
            java.util.Map<Integer, Integer> seen = new java.util.HashMap<>();
            for (int i = 0; i < mx; i++) for (int j = 0; j < mz; j++) {
                if (i != 0 && j != 0 && i != mx - 1 && j != mz - 1) continue;
                int c = i * mz + j;
                if (la[c] == 0) continue;
                Integer prev = seen.putIfAbsent(lb[c], la[c]);
                if (prev != null && prev != la[c]) {
                    return new Verdict(t, samples, "cuts a T" + t + " through route (corridor " + CORRIDOR[t] + ", depth " + need
                            + ") at step " + step + " over " + (nx * step) + "x" + (nz * step) + " blocks from " + x0 + "," + z0);
                }
            }
        }
        return new Verdict(0, samples, "clear");
    }

    /** Anchor cells (i, j) whose k x k square [i, i+k) x [j, j+k) is all set; (nx-k+1) x (nz-k+1), row-major by i. */
    static boolean[] erode(boolean[] m, int nx, int nz, int k) {
        int[] s = new int[(nx + 1) * (nz + 1)];   // summed-area table
        for (int i = 0; i < nx; i++) for (int j = 0; j < nz; j++)
            s[(i + 1) * (nz + 1) + j + 1] = (m[i * nz + j] ? 1 : 0) + s[i * (nz + 1) + j + 1] + s[(i + 1) * (nz + 1) + j] - s[i * (nz + 1) + j];
        int mx = nx - k + 1, mz = nz - k + 1;
        boolean[] out = new boolean[mx * mz];
        for (int i = 0; i < mx; i++) for (int j = 0; j < mz; j++) {
            int sum = s[(i + k) * (nz + 1) + j + k] - s[i * (nz + 1) + j + k] - s[(i + k) * (nz + 1) + j] + s[i * (nz + 1) + j];
            out[i * mz + j] = sum == k * k;
        }
        return out;
    }

    /** 4-connected component labels (0 = unset). */
    static int[] label(boolean[] m, int mx, int mz) {
        int[] lab = new int[m.length];
        int next = 0;
        ArrayDeque<Integer> q = new ArrayDeque<>();
        for (int c0 = 0; c0 < m.length; c0++) {
            if (!m[c0] || lab[c0] != 0) continue;
            lab[c0] = ++next;
            q.add(c0);
            while (!q.isEmpty()) {
                int c = q.poll(), i = c / mz, j = c % mz;
                if (i > 0 && m[c - mz] && lab[c - mz] == 0) { lab[c - mz] = next; q.add(c - mz); }
                if (i < mx - 1 && m[c + mz] && lab[c + mz] == 0) { lab[c + mz] = next; q.add(c + mz); }
                if (j > 0 && m[c - 1] && lab[c - 1] == 0) { lab[c - 1] = next; q.add(c - 1); }
                if (j < mz - 1 && m[c + 1] && lab[c + 1] == 0) { lab[c + 1] = next; q.add(c + 1); }
            }
        }
        return lab;
    }
}
