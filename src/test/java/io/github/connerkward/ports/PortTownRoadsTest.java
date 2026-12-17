package io.github.connerkward.ports;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** The port town's road hooks read by caravan-roads: the spine's inland end is the gate, every street cell a walk column. */
class PortTownRoadsTest {
    /** A spine running -z from the square (world), 3 wide, rows at z = 100, 99, ... 100 - n + 1, centre x = 40. */
    static int[] spine(int rows, boolean alongX) {
        int[] c = new int[rows * 9];
        int k = 0;
        for (int i = 0; i < rows; i++) for (int dx = -1; dx <= 1; dx++) {
            c[k++] = alongX ? 100 + i : 40 + dx;
            c[k++] = 64 + i / 4;
            c[k++] = alongX ? 40 + dx : 100 - i;
        }
        return c;
    }

    @Test void gateIsTheInlandEndOfTheSpine() {
        int[] g = PortTownRoads_spineGate(spine(20, false));
        assertArrayEquals(new int[]{40, 81, 0, -1, 1, 64 + 19 / 4}, g);
        g = PortTownRoads_spineGate(spine(20, true));
        assertArrayEquals(new int[]{119, 40, 1, 0, 1, 64 + 19 / 4}, g);
    }

    @Test void tooShortASpineHasNoGate() {
        assertNull(PortTownRoads_spineGate(spine(1, false)));
        assertNull(PortTownRoads_spineGate(new int[0]));
    }

    @Test void walkColumnsAreXZPairs() {
        int[] w = TownRoads.columns(spine(2, false));
        assertEquals(12, w.length);
        assertArrayEquals(new int[]{39, 100, 40, 100, 41, 100, 39, 99, 40, 99, 41, 99}, w);
    }

    private static int[] PortTownRoads_spineGate(int[] c) { return TownRoads.spineGate(c); }
}
