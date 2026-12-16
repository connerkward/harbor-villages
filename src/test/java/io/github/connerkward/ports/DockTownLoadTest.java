package io.github.connerkward.ports;

import static org.junit.jupiter.api.Assertions.*;

import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

class DockTownLoadTest {
    @Test void coversSameRangeAsTheOldLoop() {
        DockTownLoad l = new DockTownLoad(100, -50, 160);
        int margin = 260;
        assertEquals(((100 - margin) >> 4), l.c0x);
        assertEquals((l.c1x - l.c0x + 1) * (l.c1z - l.c0z + 1), l.total());
        Set<Long> seen = new HashSet<>();
        for (int i = 0; i < l.total(); i++) seen.add(l.chunk(i));
        assertEquals(l.total(), seen.size());
        assertTrue(seen.contains(DockTownLoad.pack(l.c0x, l.c0z)));
        assertTrue(seen.contains(DockTownLoad.pack(l.c1x, l.c1z)));
    }

    @Test void nearestChunkFirstAndPackRoundTrips() {
        DockTownLoad l = new DockTownLoad(-1000, 2000, 64);
        long first = l.chunk(0);
        assertEquals(-1000 >> 4, DockTownLoad.cx(first));
        assertEquals(2000 >> 4, DockTownLoad.cz(first));
        assertEquals(-5, DockTownLoad.cx(DockTownLoad.pack(-5, -9)));
        assertEquals(-9, DockTownLoad.cz(DockTownLoad.pack(-5, -9)));
    }

    @Test void batchesAreCappedAndEventuallyReady() {
        DockTownLoad l = new DockTownLoad(0, 0, 160);
        int ticks = 0, prevTo = 0;
        while (l.issued() < l.total()) {
            int[] b = l.nextBatch();
            assertEquals(prevTo, b[0]);
            assertTrue(b[1] - b[0] <= DockTownLoad.TICKETS_PER_TICK);
            prevTo = b[1];
            ticks++;
        }
        assertEquals((l.total() + DockTownLoad.TICKETS_PER_TICK - 1) / DockTownLoad.TICKETS_PER_TICK, ticks);
        assertFalse(l.ready(p -> false));
        assertEquals(l.total(), l.loaded(p -> true));
        assertTrue(l.ready(p -> true));
    }

    @Test void notReadyUntilAllTicketed() {
        DockTownLoad l = new DockTownLoad(0, 0, 160);
        l.nextBatch();
        assertFalse(l.ready(p -> true));
    }
}
