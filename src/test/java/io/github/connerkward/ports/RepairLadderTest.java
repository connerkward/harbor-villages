package io.github.connerkward.ports;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class RepairLadderTest {
    /** A probe that fits only at the listed tier/shift pairs and records every call. */
    static RepairLadder.Probe<String> fitsAt(List<String> calls, String... ok) {
        List<String> good = List.of(ok);
        return (t, s) -> {
            calls.add(t + "/" + s);
            return good.contains(t + "/" + s) ? "fit " + t + "/" + s : null;
        };
    }

    @Test
    void shiftsInlandOneBlockAtATimeAndStopsAtTheFirstFit() {
        List<String> calls = new ArrayList<>();
        var o = RepairLadder.climb(3, 3, fitsAt(calls, "3/2", "3/3"));
        assertEquals(RepairLadder.Rung.SHIFT, o.rung());
        assertEquals(2, o.shift());
        assertEquals(3, o.tier());
        assertEquals(List.of("3/1", "3/2"), calls);
    }

    @Test
    void neverShiftsMoreThanThreeBlocks() {
        List<String> calls = new ArrayList<>();
        var o = RepairLadder.shiftInland(3, RepairLadder.MAX_SHIFT, fitsAt(calls, "3/4"));
        assertNull(o);
        assertEquals(List.of("3/1", "3/2", "3/3"), calls);
    }

    @Test
    void swapsForASmallerTierOnlyAfterEveryShiftFailed() {
        List<String> calls = new ArrayList<>();
        var o = RepairLadder.climb(3, 3, fitsAt(calls, "2/0"));
        assertEquals(RepairLadder.Rung.SWAP, o.rung());
        assertEquals(2, o.tier());
        assertEquals(0, o.shift());
        assertEquals(List.of("3/1", "3/2", "3/3", "2/0"), calls);
    }

    @Test
    void swapTriesSmallerTiersInOrderAndShiftsThem() {
        List<String> calls = new ArrayList<>();
        var o = RepairLadder.climb(3, 3, fitsAt(calls, "1/2"));
        assertEquals(RepairLadder.Rung.SWAP, o.rung());
        assertEquals(1, o.tier());
        assertEquals(2, o.shift());
        assertEquals("2/0", calls.get(3));
        assertTrue(calls.indexOf("2/3") < calls.indexOf("1/0"));
    }

    @Test
    void dropsWhenNothingFits() {
        var o = RepairLadder.climb(2, 3, (t, s) -> null);
        assertEquals(RepairLadder.Rung.DROP, o.rung());
        assertNull(o.fit());
        assertEquals(0, o.tier());
    }

    @Test
    void tierOneHasNothingSmallerToSwapTo() {
        List<String> calls = new ArrayList<>();
        var o = RepairLadder.climb(1, 3, fitsAt(calls));
        assertEquals(RepairLadder.Rung.DROP, o.rung());
        assertEquals(List.of("1/1", "1/2", "1/3"), calls);
    }
}
