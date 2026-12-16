package io.github.connerkward.ports;

import net.minecraft.world.level.levelgen.structure.BoundingBox;

import java.util.List;

/**
 * Village-bound site rules (pure): where roads are on the snapshot, and how far a site is from the village it serves.
 * A {@link RoadMask} answers "is any road column inside this rectangle" in O(1) from a summed-area table.
 */
final class SiteGuard {
    private SiteGuard() {}

    /** Blocks of clearance a port keeps from any road / causeway / bridge column. */
    static final int ROAD_MARGIN = 3;
    /** Blocks of clearance a port keeps from any structure piece (village streets excepted). */
    static final int PIECE_MARGIN = 2;
    /** Land-head flatness (SiteScoring.flatness) below which a village-bound site is refused: the grade cannot hide ground that rugged. */
    static final double MIN_FLAT = 0.15;

    /** Road columns of a snapshot rectangle. {@code set} marks columns, {@code build} freezes it. */
    static final class RoadMask {
        final int x0, z0, w, d;
        private final java.util.BitSet bits;
        private int[] sat;

        RoadMask(int x0, int z0, int w, int d) { this.x0 = x0; this.z0 = z0; this.w = w; this.d = d; bits = new java.util.BitSet(w * d); }

        void set(int x, int z) { if (x >= x0 && x < x0 + w && z >= z0 && z < z0 + d) bits.set((z - z0) * w + (x - x0)); }

        /** Clear every column inside the box (village pieces own their own roads). */
        void clear(BoundingBox b) {
            for (int z = Math.max(z0, b.minZ()); z <= Math.min(z0 + d - 1, b.maxZ()); z++)
                for (int x = Math.max(x0, b.minX()); x <= Math.min(x0 + w - 1, b.maxX()); x++) bits.clear((z - z0) * w + (x - x0));
        }

        RoadMask build() {
            sat = new int[(w + 1) * (d + 1)];
            for (int z = 0; z < d; z++) {
                int row = 0;
                for (int x = 0; x < w; x++) {
                    row += bits.get(z * w + x) ? 1 : 0;
                    sat[(z + 1) * (w + 1) + x + 1] = sat[z * (w + 1) + x + 1] + row;
                }
            }
            return this;
        }

        int count() { return bits.cardinality(); }

        /** Number of road columns with xa <= x <= xb, za <= z <= zb (clipped to the mask). */
        int in(int xa, int za, int xb, int zb) {
            int ax = Math.max(0, xa - x0), bx = Math.min(w - 1, xb - x0), az = Math.max(0, za - z0), bz = Math.min(d - 1, zb - z0);
            if (ax > bx || az > bz) return 0;
            return sat[(bz + 1) * (w + 1) + bx + 1] - sat[az * (w + 1) + bx + 1] - sat[(bz + 1) * (w + 1) + ax] + sat[az * (w + 1) + ax];
        }
    }

    /** Smallest gap in blocks (Chebyshev, 0 = touching or overlapping) between a rectangle and any of the boxes; MAX_VALUE if none. */
    static int gap(List<BoundingBox> boxes, int xa, int za, int xb, int zb) {
        int best = Integer.MAX_VALUE;
        for (BoundingBox b : boxes) {
            int dx = Math.max(0, Math.max(b.minX() - xb, xa - b.maxX()));
            int dz = Math.max(0, Math.max(b.minZ() - zb, za - b.maxZ()));
            best = Math.min(best, Math.max(dx, dz));
        }
        return best;
    }

    /** villageIntegrate: blocks from the village's nearest piece up to which a site is not penalised; the multiplier then falls to {@link #INTEGRATE_FLOOR} at maxGap. */
    static final int NEAR_FULL = 16;
    static final double INTEGRATE_FLOOR = 0.55;

    /** Score multiplier (villageIntegrate): 1 within {@link #NEAR_FULL} blocks of the village, falling linearly to {@link #INTEGRATE_FLOOR} at maxGap. */
    static double nearCore(int gap, int maxGap) {
        if (maxGap <= NEAR_FULL || gap == Integer.MAX_VALUE) return 1;
        double t = Math.min(1.0, Math.max(0, gap - NEAR_FULL) / (double) (maxGap - NEAR_FULL));
        return 1 - (1 - INTEGRATE_FLOOR) * t;
    }

    /** Score multiplier for how near the village a site stands: 1 touching the village, 0.7 at the maximum gap. */
    static double nearVillage(int gap, int maxGap) {
        if (maxGap <= 0 || gap == Integer.MAX_VALUE) return 1;
        return 1 - 0.3 * Math.min(1.0, Math.max(0, gap) / (double) maxGap);
    }
}
