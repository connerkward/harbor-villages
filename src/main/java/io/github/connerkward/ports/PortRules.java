package io.github.connerkward.ports;

/**
 * Pure decision rules of the port evaluation (MM-D507 Q201 A, D, E and Q195 A), kept free of Minecraft types so they are unit-testable.
 * {@link PortManager#evaluate} and {@link WaterSolver} call these; nothing here reads the world.
 */
final class PortRules {
    private PortRules() {}

    /**
     * Q201 E: does a column count as water for the anchor search? An ocean/river-tagged biome always does; with
     * {@code landWater} a column in any biome does too once its floor is {@code needDepth} or more below the sea (a lake in a
     * forest, a perched river) - the tier depth/width bars are applied afterwards by the probe either way.
     */
    static boolean waterCounts(boolean waterBiome, int depth, int needDepth, boolean landWater) {
        return waterBiome || (landWater && depth >= needDepth);
    }

    /**
     * Q195 A: is the village's centre on open water (so it is adopted as a harbour instead of getting a dock built beside it)?
     * Deep enough water under the centre, and either an ocean/river biome or (land-biome water, Q201 E) a probe that meets T1.
     */
    static boolean centreOnOpenWater(boolean waterBiome, int depth, int probeTier, boolean landWater) {
        return depth >= 3 && (waterBiome || (landWater && probeTier >= 1));
    }

    /**
     * Q201 A: the tier of a village's port. Routes are optional: with {@code requireRoute} false a village whose anchor meets T1 on its
     * own (width/depth bars) still gets a jetty; a reachable partner only raises it. Capped by the village's size.
     * @param routeTier best tier of the water routes to other villages (0 = none)
     * @param anchorTier tier of the anchor's own probe (0..3)
     */
    static int portTier(int routeTier, int anchorTier, int cap, boolean requireRoute) {
        int t = requireRoute ? routeTier : Math.max(routeTier, anchorTier);
        return Math.min(t, Math.max(0, cap));
    }

    /** Q201 D: the shore is farther from the village than a port may stand (villageMaxGap), so the port becomes an annex joined by road. */
    static boolean annexNeeded(int shoreDistance, int villageMaxGap) {
        return shoreDistance > villageMaxGap;
    }

    /** Effective land-head-to-village gap for a port: villageMaxGap normally, up to {@code annexMax} for an annex (shore distance + slack). */
    static int effectiveMaxGap(int shoreDistance, int villageMaxGap, int annexMax) {
        if (!annexNeeded(shoreDistance, villageMaxGap)) return villageMaxGap;
        return Math.max(villageMaxGap, Math.min(annexMax, shoreDistance + 24));
    }

    /** Longest street-link a village path may run: 64 blocks normally, the annex limit for an annex port. */
    static int pathMaxGap(boolean annex, int normal, int annexMax) {
        return annex ? Math.max(normal, annexMax) : normal;
    }

    /** Jigsaw element names of a village's own boardwalk / dock / pier pieces (joshie:village_ocean, tidal towns, CTOV docks). */
    static final java.util.regex.Pattern WATER_WALK = java.util.regex.Pattern.compile(
            "dock|pier|boardwalk|jetty|wharf|quay|walkway|plank_bridge|bridge|causeway|platform", java.util.regex.Pattern.CASE_INSENSITIVE);

    /**
     * Q195 A: berth candidates of a boardwalk piece: the two ends of its long axis, one block beyond the box, as (x, z). The adopter keeps
     * only those whose water meets a tier bar, so an end that is on land simply measures T0.
     */
    static java.util.List<int[]> boxEnds(int minX, int minZ, int maxX, int maxZ) {
        int cx = (minX + maxX) / 2, cz = (minZ + maxZ) / 2;
        if (maxX - minX >= maxZ - minZ) return java.util.List.of(new int[]{minX - 1, cz}, new int[]{maxX + 1, cz});
        return java.util.List.of(new int[]{cx, minZ - 1}, new int[]{cx, maxZ + 1});
    }
}
