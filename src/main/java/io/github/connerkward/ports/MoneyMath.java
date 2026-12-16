package io.github.connerkward.ports;

/** Pure fallback-money arithmetic (no Minecraft classes, unit-tested). */
public final class MoneyMath {
    private MoneyMath() {}

    /** Items needed for the given units. */
    public static long itemsFor(long units, int itemsPerUnit) {
        return units * Math.max(1, itemsPerUnit);
    }

    /** Item count for one trade slot: at least 1, at most 99 (the ItemCost / stack ceiling). */
    public static int slotCount(long units, int itemsPerUnit) {
        return (int) Math.max(1, Math.min(99, itemsFor(units, itemsPerUnit)));
    }
}
