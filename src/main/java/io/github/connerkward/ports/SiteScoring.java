package io.github.connerkward.ports;

/**
 * Harbour site scoring (pure, no Minecraft types). A candidate (origin + side + tier) gets four 0..1 terms and one score:
 * <pre>
 *   score = land * (0.45 sea + 0.20 berth + 0.35 flat) * shoreHeightFactor * nearness
 * </pre>
 * sea = share of the water in front of the berth that is water; berth = share of the berth box already deep enough for the
 * hull (digging does not count); flat = how level the land side is (height spread and step between neighbours);
 * shoreHeightFactor falls as the land side stands higher above sea level; nearness is a mild preference (0.75..1) for staying
 * close to the planned quay. A site under the configured minimum score is not built.
 */
final class SiteScoring {
    private SiteScoring() {}

    static final double W_SEA = 0.45, W_BERTH = 0.20, W_FLAT = 0.35;
    /** Mean land height above sea at which the shore-height factor bottoms out at {@link #HEIGHT_FLOOR}. */
    static final double HEIGHT_FULL_PENALTY_AT = 4.0, HEIGHT_FLOOR = 0.25;

    record Terms(double land, double sea, double berth, double flat, double shoreExcess, double moved, double searchRadius) {
        double score() { return SiteScoring.score(this); }
        @Override public String toString() {
            return String.format("land %.2f sea %.2f berth %.2f flat %.2f shore+%.1f moved %.0f", land, sea, berth, flat, shoreExcess, moved);
        }
    }

    static double score(Terms t) {
        double core = W_SEA * clamp01(t.sea) + W_BERTH * clamp01(t.berth) + W_FLAT * clamp01(t.flat);
        return clamp01(t.land) * core * shoreHeightFactor(t.shoreExcess) * nearness(t.moved, t.searchRadius);
    }

    /** 1 for a shore at sea level, down to {@link #HEIGHT_FLOOR} at a mean {@link #HEIGHT_FULL_PENALTY_AT} blocks above it. */
    static double shoreHeightFactor(double meanExcess) {
        return 1 - (1 - HEIGHT_FLOOR) * Math.min(1, Math.max(0, meanExcess) / HEIGHT_FULL_PENALTY_AT);
    }

    /** 1 at the planned quay, 0.75 at {@code radius} blocks away. */
    static double nearness(double moved, double radius) {
        if (radius <= 0) return 1;
        return 1 - 0.25 * Math.min(1, Math.max(0, moved) / radius);
    }

    /**
     * Flatness of a w x d grid of ground heights (row-major, {@code h[k * w + i]}), 0..1: (1 - sigma/8) * (1 - meanStep), where
     * sigma is the standard deviation of the heights and meanStep the mean absolute height difference between grid neighbours.
     * A perfectly level grid is 1; a 1-block-per-cell slope loses about 0.5.
     */
    static double flatness(int[] h, int w, int d) {
        int n = w * d;
        if (n == 0) return 1;
        double mean = 0;
        for (int i = 0; i < n; i++) mean += h[i];
        mean /= n;
        double var = 0;
        for (int i = 0; i < n; i++) var += (h[i] - mean) * (h[i] - mean);
        double sigma = Math.sqrt(var / n);
        double step = 0;
        int steps = 0;
        for (int k = 0; k < d; k++) for (int i = 0; i < w; i++) {
            if (i + 1 < w) { step += Math.abs(h[k * w + i] - h[k * w + i + 1]); steps++; }
            if (k + 1 < d) { step += Math.abs(h[k * w + i] - h[(k + 1) * w + i]); steps++; }
        }
        double meanStep = steps == 0 ? 0 : step / steps;
        return clamp01(1 - sigma / 8.0) * clamp01(1 - meanStep);
    }

    static double clamp01(double v) { return v < 0 ? 0 : Math.min(v, 1); }
}
