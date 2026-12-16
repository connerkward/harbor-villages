package io.github.connerkward.ports;

import org.junit.jupiter.api.Test;

import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** MM-133: the sparse span probe gives the same allow/grade decision as sampling every point. */
class BridgeGateSpanTest {

    @Test
    void sparseProbeMatchesFullGrade() {
        Random r = new Random(133);
        for (int trial = 0; trial < 20000; trial++) {
            int n = 1 + r.nextInt(120), step = 1 + r.nextInt(3), passes = r.nextInt(4);
            int[] truth = new int[n];
            double wet = r.nextDouble();
            for (int i = 0; i < n; i++) truth[i] = r.nextDouble() < wet ? r.nextInt(8) : 0;
            // runs of deep water now and then
            if (r.nextBoolean()) { int a = r.nextInt(n), len = r.nextInt(30), dep = r.nextInt(9); for (int i = a; i < Math.min(n, a + len); i++) truth[i] = dep; }
            AtomicInteger calls = new AtomicInteger();
            BridgeGate.Span s = BridgeGate.span(i -> { calls.incrementAndGet(); return truth[i]; }, n, step, passes);
            int full = BridgeGate.tier(truth, step);
            assertEquals(calls.get(), s.sampled());
            assertTrue(s.sampled() <= n, "each index sampled at most once");
            if (s.sparse()) {
                assertTrue(full <= passes, "sparse allow must mean the full grade passes");
            } else {
                assertArrayEquals(truth, s.depth());
                assertEquals(full, BridgeGate.tier(s.depth(), step));
            }
        }
    }

    @Test
    void dryCanyonTakesOnlyStrideSamples() {
        int[] dry = new int[80];
        BridgeGate.Span s = BridgeGate.span(i -> dry[i], 80, 2, 2);   // T3 needs 24 blocks = 12 samples at step 2
        assertTrue(s.sparse());
        assertEquals(80 / 12, s.sampled());
        assertEquals(0, BridgeGate.span(i -> 9, 80, 2, 3).sampled());
    }
}
