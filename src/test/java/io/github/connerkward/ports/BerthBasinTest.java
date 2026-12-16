package io.github.connerkward.ports;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class BerthBasinTest {
    @Test
    void floorIsAtHullDepthInsideTheBerth() {
        assertEquals(58, BerthBasin.floorY(61, 58, 0));
    }

    @Test
    void floorRisesBackToNaturalOverSixBlocksWithoutPits() {
        int prev = 58;
        for (int r = 0; r <= BerthBasin.SLOPE + 1; r++) {
            int y = BerthBasin.floorY(61, 58, r);
            assertTrue(y >= prev, "never steps down going outward: r=" + r);
            assertTrue(y - prev <= 1, "never a wall more than one block: r=" + r);
            prev = y;
        }
        assertEquals(61, BerthBasin.floorY(61, 58, BerthBasin.SLOPE + 1));
        assertEquals(61, BerthBasin.floorY(61, 58, 40));
    }

    @Test
    void neverRaisesSeabedAndNeverDigsADeepColumn() {
        assertEquals(50, BerthBasin.floorY(50, 58, 0));
        assertEquals(50, BerthBasin.floorY(50, 58, 3));
        assertEquals(58, BerthBasin.floorY(58, 58, 0));
    }

    @Test
    void onlyAShallowShortfallIsDiggable() {
        assertTrue(BerthBasin.diggable(2, 5));    // 3 short
        assertFalse(BerthBasin.diggable(1, 5));   // 4 short: reject the site
        assertFalse(BerthBasin.diggable(5, 5));   // already deep enough
        assertFalse(BerthBasin.diggable(0, 3));   // dry land is never dug
    }
}
