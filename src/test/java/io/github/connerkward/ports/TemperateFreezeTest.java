package io.github.connerkward.ports;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** The temperate freeze window maths (24 terms, 7 days each, Winter Solstice = term 21). */
class TemperateFreezeTest {
    static final int WS = 21, TD = 7;   // SolarTerm.WINTER_SOLSTICE ordinal, lastingDaysOfEachTerm

    @Test void centreIsMiddleOfTerm() {
        assertEquals(21 * 7 + 3.5, TemperateFreeze.termCentre(WS, TD), 1e-9);   // day 150.5 of the 168-day year
    }

    @Test void threeDayWindowIsCentredOnTheTerm() {
        double c = 150.5;
        assertTrue(TemperateFreeze.inWindow(c, WS, TD, 3));
        assertTrue(TemperateFreeze.inWindow(c - 1.49, WS, TD, 3));
        assertTrue(TemperateFreeze.inWindow(c + 1.49, WS, TD, 3));
        assertFalse(TemperateFreeze.inWindow(c - 1.5, WS, TD, 3));   // half-open: |d| < 1.5
        assertFalse(TemperateFreeze.inWindow(c + 1.5, WS, TD, 3));
        // 3 days = 72000 ticks width = 60 minutes at 20 tps
        assertEquals(3 * 24000 / 20 / 60, 60);
    }

    @Test void windowStaysInsideTheSolsticeTerm() {
        // 3 of the term's 7 days: days 2..5 of the term (147..150 .. 153), not touching the neighbours
        assertFalse(TemperateFreeze.inWindow(21 * 7 + 1.99, WS, TD, 3));
        assertTrue(TemperateFreeze.inWindow(21 * 7 + 2.01, WS, TD, 3));
        assertTrue(TemperateFreeze.inWindow(21 * 7 + 4.99, WS, TD, 3));
        assertFalse(TemperateFreeze.inWindow(21 * 7 + 5.01, WS, TD, 3));
    }

    @Test void outsideTheWindowAllYear() {
        int open = 0;
        for (int i = 0; i < 168 * 100; i++) if (TemperateFreeze.inWindow(i / 100.0, WS, TD, 3)) open++;
        assertEquals(300, open, 2);   // 3 days of 168, sampled at 0.01 day
    }

    @Test void wrapsAroundTheYear() {
        // anchor on term 23 (centre 164.5), window 10 days: reaches past day 168 into the next year's day 0..
        assertTrue(TemperateFreeze.inWindow(167.9, 23, TD, 10));
        assertTrue(TemperateFreeze.inWindow(0.5, 23, TD, 10));
        assertTrue(TemperateFreeze.inWindow(1.0, 23, TD, 10));
        assertFalse(TemperateFreeze.inWindow(1.6, 23, TD, 10));
        assertFalse(TemperateFreeze.inWindow(80, 23, TD, 10));
        assertEquals(-3.5, TemperateFreeze.ringDelta(1.0, 4.5, 168), 1e-9);
        assertEquals(3.5, TemperateFreeze.ringDelta(167.0, 163.5, 168), 1e-9);
        assertEquals(-4.0, TemperateFreeze.ringDelta(0.5, 4.5, 168), 1e-9);
    }

    @Test void zeroDaysIsVanillaEcliptic() {
        assertFalse(TemperateFreeze.inWindow(150.5, WS, TD, 0));
        assertFalse(TemperateFreeze.inWindow(150.5, WS, TD, -1));
    }

    @Test void otherTermLengthsScale() {
        // 5-day terms: year 120, solstice centre 21*5+2.5 = 107.5
        assertTrue(TemperateFreeze.inWindow(107.5, WS, 5, 3));
        assertFalse(TemperateFreeze.inWindow(109.1, WS, 5, 3));
    }

    @Test void thawChanceReaches99PercentInThawTicks() {
        int passes = 18000 / 20;
        double c = TemperateFreeze.thawChance(20, 18000);
        assertEquals(0.99, 1 - Math.pow(1 - c, passes), 0.005);
        assertEquals(1.0, TemperateFreeze.thawChance(20, 0), 0);
    }
}
