package io.github.connerkward.ports;

/**
 * Natural-grade pad (pure). Around the pad at deck height the ground may differ from the pad by at most one block per ring of
 * distance: the target surface of a column {@code ring} blocks from the pad is its natural top clamped to
 * [deck - ring, deck + ring]. Higher ground is cut back along that slope, lower ground built up along it, ground already inside the
 * band is left alone, so no step between neighbouring rings is ever more than one block and no wall the grade made stands taller.
 */
final class PadBlend {
    private PadBlend() {}

    /** Rings graded around the pad (the slope is 1 block per ring, so this is also the largest deck-to-ground difference it can ease). */
    static final int REACH = 10;
    /** Water columns whose floor is this far below the pad's sea level are left alone (the grade would be a mound in deep water). */
    static final int MAX_BUILD = 8;

    /** Target surface Y of a column {@code ring} (1 = next to the pad) from the pad, given its natural top {@code nat}. */
    static int target(int deckTop, int nat, int ring) {
        int hi = deckTop + ring, lo = deckTop - ring;
        return nat > hi ? hi : Math.max(nat, lo);
    }

    /** Filler block id under a surface block id. */
    static String fillFor(String cap) {
        return switch (cap) {
            case "minecraft:sand" -> "minecraft:sand";
            case "minecraft:red_sand" -> "minecraft:red_sand";
            case "minecraft:mud" -> "minecraft:mud";
            case "minecraft:stone" -> "minecraft:stone";
            case "minecraft:gravel" -> "minecraft:gravel";
            default -> "minecraft:dirt";
        };
    }
}
