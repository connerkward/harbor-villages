// Conner Ward via Opus 5.6 2026
package io.github.connerkward.ports;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

/** MM-556: magma is kept off the bed we dig, and only there. */
class HarbourMagmaTest {
    @Test void onlyDugColumnsAreShielded() {
        int[] quads = {100, 52, 200, QuayFront.DIG, 90, 63, 200, QuayFront.WALL};
        int m = TownTreeShield.MAGMA_MARGIN;
        assertTrue(TownTreeShield.overDug(quads, 100, 200, m));
        assertTrue(TownTreeShield.overDug(quads, 100 + m, 200 - m, m), "the feature reaches its neighbours");
        assertFalse(TownTreeShield.overDug(quads, 100 + m + 1, 200, m), "open sea floor beside the dig stays vanilla");
        assertFalse(TownTreeShield.overDug(quads, 90, 200, m), "a wall column is not a dug bed");
    }
}
