package io.github.connerkward.ports;

/**
 * Terraced building pad helpers (pure): the stepped apron around a port's land head and ground blocks matched to the biome.
 * The pad itself stands at deck level. Around it the apron steps one block per ring back toward the natural ground.
 */
final class PadGround {
    private PadGround() {}

    /** Fewest and most rings of apron (so the longest stepped slope) written around a pad. */
    static final int MIN_RINGS = 2, MAX_RINGS = 4;

    /** Rings needed to climb from deck to natural ground one block per ring, between MIN_RINGS and MAX_RINGS. */
    static int rings(int deckTop, int natTop) {
        return Math.max(MIN_RINGS, Math.min(MAX_RINGS, Math.abs(natTop - deckTop)));
    }

    /**
     * Surface Y of apron ring {@code ring} (1 = next to the pad): one block closer to {@code natTop} than the ring before it,
     * never overshooting it. Beyond the last ring the ground is left as it is.
     */
    static int apronTarget(int deckTop, int natTop, int ring) {
        int diff = natTop - deckTop;
        int step = Math.min(Math.abs(diff), Math.max(0, ring));
        return deckTop + (diff < 0 ? -step : step);
    }

    /** Surface block and filler block ids for ground built by a pad. */
    record Ground(String cap, String fill) {}

    /** Ground matched to the biome ({@code path} = biome key path), for columns that have no natural ground of their own. */
    static Ground forBiome(String path) {
        if (path.contains("badlands") || path.contains("mesa")) return new Ground("minecraft:red_sand", "minecraft:red_sandstone");
        if (path.contains("desert") || path.contains("beach")) return new Ground("minecraft:sand", "minecraft:sandstone");
        if (path.contains("snow") || path.contains("frozen") || path.contains("ice") || path.contains("grove"))
            return new Ground("minecraft:snow_block", "minecraft:dirt");
        if (path.contains("stony") || path.contains("peak") || path.contains("windswept") || path.contains("stone_shore"))
            return new Ground("minecraft:stone", "minecraft:stone");
        if (path.contains("swamp") || path.contains("mangrove")) return new Ground("minecraft:mud", "minecraft:mud");
        if (path.contains("savanna")) return new Ground("minecraft:coarse_dirt", "minecraft:dirt");
        return new Ground("minecraft:grass_block", "minecraft:dirt");
    }
}
