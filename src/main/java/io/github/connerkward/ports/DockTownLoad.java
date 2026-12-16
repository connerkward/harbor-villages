package io.github.connerkward.ports;

import java.util.Arrays;
import java.util.function.LongPredicate;

/** Pure bookkeeping for {@code /ports docktown}'s non-blocking chunk load: which chunks, in what order, how many tickets per tick, how many are ready. */
final class DockTownLoad {
    /** Chunk tickets added per server tick (hard cap on synchronous work). */
    static final int TICKETS_PER_TICK = 96;
    final int c0x, c1x, c0z, c1z;
    private final long[] order;   // packed (x, z), nearest the centre first
    private int issued;

    DockTownLoad(int x, int z, int radius) {
        int margin = radius + 100;
        c0x = (x - margin) >> 4; c1x = (x + margin) >> 4; c0z = (z - margin) >> 4; c1z = (z + margin) >> 4;
        int n = (c1x - c0x + 1) * (c1z - c0z + 1);
        long[] all = new long[n];
        int i = 0;
        for (int cx = c0x; cx <= c1x; cx++) for (int cz = c0z; cz <= c1z; cz++) all[i++] = pack(cx, cz);
        final int mx = x >> 4, mz = z >> 4;
        order = Arrays.stream(all).boxed().sorted((a, b) -> Long.compare(d2(a, mx, mz), d2(b, mx, mz))).mapToLong(Long::longValue).toArray();
    }

    static long pack(int cx, int cz) { return ((long) cx << 32) | (cz & 0xFFFFFFFFL); }
    static int cx(long p) { return (int) (p >> 32); }
    static int cz(long p) { return (int) p; }
    private static long d2(long p, int mx, int mz) { long dx = cx(p) - mx, dz = cz(p) - mz; return dx * dx + dz * dz; }

    int total() { return order.length; }
    int issued() { return issued; }
    long chunk(int i) { return order[i]; }

    /** Claims the next batch of chunks to ticket this tick: returns {@code [from, to)} indices into the order and advances. */
    int[] nextBatch() {
        int from = issued, to = Math.min(order.length, issued + TICKETS_PER_TICK);
        issued = to;
        return new int[]{from, to};
    }

    /** How many of the chunks ticketed so far are loaded. */
    int loaded(LongPredicate isLoaded) {
        int n = 0;
        for (int i = 0; i < issued; i++) if (isLoaded.test(order[i])) n++;
        return n;
    }

    boolean ready(LongPredicate isLoaded) { return issued == order.length && loaded(isLoaded) == order.length; }
}
