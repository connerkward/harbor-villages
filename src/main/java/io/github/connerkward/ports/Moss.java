// Conner Ward via Opus 5.5 2026
package io.github.connerkward.ports;

/**
 * Where weathered (mossy) stone goes on quay paving (Conner 2026-12-17: "fix your weird pattern of moss blocks and make it look more random"; the
 * old rule {@code (x * 31 + z * 17) & 7 == 0} drew diagonal stripes). Patchy: a smooth value noise over ~6-block cells sets the local chance
 * (bare in most places, up to about a third in a damp patch), and a per-block hash of the world position and seed picks the blocks. Pure.
 */
final class Moss {
    private Moss() {}

    static final double CELL = 6.0, BASE = 0.03, PATCH = 0.34;

    /** Is the stone at world (x, z) [and y] mossy, for this world seed? */
    static boolean at(long seed, int x, int y, int z) {
        double n = noise(seed, x / CELL, z / CELL);
        double p = BASE + PATCH * Math.max(0, (n - 0.5) / 0.5);
        return unit(hash(seed ^ 0x5DEECE66DL, x, y, z)) < p;
    }

    static boolean at(long seed, int x, int z) { return at(seed, x, 0, z); }

    /** Smooth value noise in [0, 1): hashed lattice values, smoothstep-blended. */
    static double noise(long seed, double fx, double fz) {
        int x0 = (int) Math.floor(fx), z0 = (int) Math.floor(fz);
        double tx = fx - x0, tz = fz - z0;
        tx = tx * tx * (3 - 2 * tx); tz = tz * tz * (3 - 2 * tz);
        double a = unit(hash(seed, x0, 0, z0)), b = unit(hash(seed, x0 + 1, 0, z0));
        double c = unit(hash(seed, x0, 0, z0 + 1)), d = unit(hash(seed, x0 + 1, 0, z0 + 1));
        return (a + (b - a) * tx) * (1 - tz) + (c + (d - c) * tx) * tz;
    }

    static long hash(long seed, int x, int y, int z) {
        long h = seed ^ (x * 0x9E3779B97F4A7C15L) ^ (z * 0xC2B2AE3D27D4EB4FL) ^ (y * 0x165667B19E3779F9L);
        h ^= h >>> 33; h *= 0xFF51AFD7ED558CCDL; h ^= h >>> 33; h *= 0xC4CEB9FE1A85EC53L; h ^= h >>> 33;
        return h;
    }

    static double unit(long h) { return (h >>> 11) * 0x1.0p-53; }
}
