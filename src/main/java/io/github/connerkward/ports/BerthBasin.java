package io.github.connerkward.ports;

/**
 * Sloped berth basin (pure). Where a berth is a little too shallow for its hull, the sea floor in front of the pier is dug down
 * to the hull's depth, and the dug floor rises back to the natural seabed over {@link #SLOPE} blocks outside the berth box so
 * there is no vertical pit wall. Only natural sea is dug: a column that is not sea-level water is never touched.
 */
final class BerthBasin {
    private BerthBasin() {}

    /** Blocks over which the dug floor climbs back to the natural seabed, measured outward from the berth box. */
    static final int SLOPE = 6;
    /** Deepest dig below the natural seabed that makes a berth worth digging rather than rejecting. */
    static final int MAX_DIG = 3;

    /**
     * Y of the top solid block of the floor after digging.
     *
     * @param naturalFloor Y of the natural top solid block of the column
     * @param berthFloor   Y the floor must reach inside the berth box (= sea - 1 - hull depth)
     * @param ring         Chebyshev distance from the berth box: 0 inside it, 1..SLOPE outside
     * @return {@code naturalFloor} when nothing is dug (never raised), else a floor between berthFloor and naturalFloor
     */
    static int floorY(int naturalFloor, int berthFloor, int ring) {
        if (naturalFloor <= berthFloor) return naturalFloor;
        if (ring <= 0) return berthFloor;
        if (ring > SLOPE) return naturalFloor;
        int dig = naturalFloor - berthFloor;
        int target = naturalFloor - (int) Math.round(dig * (1.0 - ring / (double) (SLOPE + 1)));
        return Math.min(naturalFloor, Math.max(berthFloor, target));
    }

    /** Columns of water this much too shallow for the hull can be dug; deeper shortfalls reject the site. */
    static boolean diggable(int waterDepth, int need) {
        return waterDepth >= 1 && waterDepth < need && need - waterDepth <= MAX_DIG;
    }
}
