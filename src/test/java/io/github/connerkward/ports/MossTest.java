// Conner Ward via Opus 5.5 2026
package io.github.connerkward.ports;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

/** Conner 2026-12-17: "fix your weird pattern of moss blocks and make it look more random". */
class MossTest {
    @Test void patchyNotStriped() {
        long seed = 12345L;
        int n = 0, moss = 0, onOldLine = 0, oldLine = 0, nbBoth = 0, nb = 0;
        for (int x = -200; x < 200; x++) for (int z = -200; z < 200; z++) {
            boolean m = Moss.at(seed, x, z);
            n++; if (m) moss++;
            if (((x * 31 + z * 17) & 7) == 0) { oldLine++; if (m) onOldLine++; }
            if (m) { nb++; if (Moss.at(seed, x + 1, z)) nbBoth++; }
        }
        double rate = moss / (double) n;
        assertTrue(rate > 0.05 && rate < 0.2, "overall moss share " + rate);
        assertEquals(rate, onOldLine / (double) oldLine, 0.02, "no preference for the old diagonal lines");
        // no diagonal stripes: the share along each diagonal x + z = c (and x - z) stays near the mean
        for (int c = -50; c < 50; c++) {
            int d = 0, dm = 0;
            for (int x = -200; x < 200; x++) { d++; if (Moss.at(seed, x, c - x)) dm++; }
            assertTrue(Math.abs(dm / (double) d - rate) < 0.08, "diagonal " + c + " share " + dm / (double) d);
        }
        assertTrue(nbBoth / (double) nb > rate * 1.3, "clustered: a mossy block's neighbour is mossier than average");
        int diff = 0;
        for (int x = 0; x < 100; x++) if (Moss.at(1L, x, 0) != Moss.at(2L, x, 0)) diff++;
        assertTrue(diff > 0, "the world seed changes the pattern");
    }
}
