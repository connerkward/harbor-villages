package io.github.connerkward.ports;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class MoneyMathTest {
    @Test void itemsForScalesByRatio() {
        assertEquals(10, MoneyMath.itemsFor(5, 2));
        assertEquals(5, MoneyMath.itemsFor(5, 0), "non-positive ratio is treated as 1");
    }

    @Test void slotCountClampsTo1And99() {
        assertEquals(1, MoneyMath.slotCount(0, 1));
        assertEquals(7, MoneyMath.slotCount(7, 1));
        assertEquals(10, MoneyMath.slotCount(5, 2));
        assertEquals(99, MoneyMath.slotCount(500, 1));
    }
}
