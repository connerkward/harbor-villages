package io.github.connerkward.ports;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SiteScoringTest {
    static SiteScoring.Terms terms(double land, double sea, double berth, double flat, double excess, double moved) {
        return new SiteScoring.Terms(land, sea, berth, flat, excess, moved, 64);
    }

    @Test
    void perfectSiteScoresOne() {
        assertEquals(1.0, terms(1, 1, 1, 1, 0, 0).score(), 1e-9);
    }

    @Test
    void weightsAre45Sea20Berth35Flat() {
        assertEquals(0.45, terms(1, 1, 0, 0, 0, 0).score(), 1e-9);
        assertEquals(0.20, terms(1, 0, 1, 0, 0, 0).score(), 1e-9);
        assertEquals(0.35, terms(1, 0, 0, 1, 0, 0).score(), 1e-9);
    }

    @Test
    void landScalesEverything() {
        assertEquals(0.5, terms(0.5, 1, 1, 1, 0, 0).score(), 1e-9);
        assertEquals(0.0, terms(0, 1, 1, 1, 0, 0).score(), 1e-9);
    }

    @Test
    void highShoreIsPenalised() {
        double low = terms(1, 1, 1, 1, 0, 0).score(), mid = terms(1, 1, 1, 1, 2, 0).score(), high = terms(1, 1, 1, 1, 6, 0).score();
        assertTrue(low > mid && mid > high, low + " " + mid + " " + high);
        assertEquals(SiteScoring.HEIGHT_FLOOR, high, 1e-9);   // capped, not negative
    }

    @Test
    void distanceFromQuayIsAMildPreference() {
        assertEquals(0.75, terms(1, 1, 1, 1, 0, 64).score(), 1e-9);
        assertEquals(0.75, terms(1, 1, 1, 1, 0, 500).score(), 1e-9);
        assertEquals(1.0, terms(1, 1, 1, 1, 0, 0).score(), 1e-9);
    }

    @Test
    void flatnessSeparatesLevelFromSlopedFromRough() {
        int[] level = new int[12];
        java.util.Arrays.fill(level, 64);
        int[] slope = new int[12];   // 4 wide x 3 deep, 1 block per column
        for (int k = 0; k < 3; k++) for (int i = 0; i < 4; i++) slope[k * 4 + i] = 64 + i;
        int[] rough = {64, 70, 64, 70, 70, 64, 70, 64, 64, 70, 64, 70};
        assertEquals(1.0, SiteScoring.flatness(level, 4, 3), 1e-9);
        double s = SiteScoring.flatness(slope, 4, 3), r = SiteScoring.flatness(rough, 4, 3);
        assertTrue(s < 1.0 && s > r, s + " " + r);
        assertTrue(r < 0.1, "checkerboard 6-block cliffs are not flat: " + r);
    }
}
