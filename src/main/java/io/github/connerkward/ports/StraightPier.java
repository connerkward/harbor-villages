// Conner Ward via Opus 5.5 2026
package io.github.connerkward.ports;

import java.util.ArrayList;
import java.util.List;

/**
 * The port town's jutting pier (dock_t2 template, frame: x along the shore, +z out over the water, deck y 3 = sea level) made one straight
 * line with a high and a low side (Conner 2026-12-17: "get rid of the wooden blocks at water level ... make the docks just one straight line like
 * they used to be ... one side of the jutting pier has a low side for vanilla boats / small boats and a high side for Sable boats"; MM-D591).
 * Edits over the placed template, template-local cells:
 * <ul>
 * <li>everything outside the 5-wide deck (x {@link #X0}..{@link #X1}) from the shore row out goes: the T-head's wings and the bracing logs at water
 *     level beside the pier; the edge stair blocks on the deck become planks;</li>
 * <li>high side x {@link #X0} (facing the berth): deck at sea level for Sable ships; watermen's stairs cut into it, down into the water;</li>
 * <li>low side x {@link #X1}: a ledge one block lower, at the water surface, for boats and small ships, with stairs down into the water;
 *     its posts and lantern move one column in onto the high deck.</li>
 * </ul>
 * Pure plan; {@code PortTown.TownPiece.dock} applies it.
 */
final class StraightPier {
    private StraightPier() {}

    static final int X0 = 14, X1 = 18, DECK = 3,
            /** Top block of the low side's boat ledge (template y; DECK = sea level): the sea's counterpart of {@link RiverQuay#LANDING}. */
            LEDGE = DECK - 1, SHORE_Z = 7, END_Z = 23;
    /** Edit kinds: AIR (air above water, water at or below the surface), PLANK, STAIR (dir: rises toward the shore, -z), MOVE (copy the block
     *  from (x + 1, y, z) here when it holds something and this cell is empty, then clear the source). */
    static final int AIR = 0, PLANK = 1, STAIR = 2, MOVE = 3, BARREL = 4,
            /** Design v1 (Conner's stops 1-2, 2026-12-21): a deck-edge stair rising from the low ledge onto the high deck (faces local -x), and a post (3 fences + lantern). */
            LEDGE_STAIR = 5, POST = 6,
            /** Design v1: on the ledge, a stair rising toward the pier's end (+z) onto the ledge's deck-level head. */
            TIP_STAIR = 7,
            /** Design v1: plain quay stone (the template's landing step pair at x 5-6 filled back in, his stops 1-2). */
            STONE = 8,
            /** A rope connector standing here, on the deck block below, where this cell is free ({@link RopePoints}). */
            ROPE = 9;
    /** Rows of the high side (the berth for Sable ships) that carry a rope point. */
    static final int[] ROPE_ROWS = {10, 19};
    /** Design v1: the z rows where the high deck's edge column ({@code X1 - 1}) is a stair down to the ledge (his stop 1: 2 near the root, 3 out along the pier; stop 2: 1). */
    static final int[] LEDGE_STAIRS = {9, 10, 18, 19, 20};
    /** Design v1: template x of the land head's wall-top stairs (his stops 1-2, both piers: z -723/-722 | -690/-689, -705 | -672, -703..-700 | -669..-665). */
    static final int[] WALL_STAIRS = {0, 1, 18, 20, 21, 22, 23, 24};
    static boolean ledgeStair(int z) { for (int s : LEDGE_STAIRS) if (s == z) return true; return false; }
    /** Watermen's stairs: high side z {@link #HIGH_STAIR}.. (deck y 3 down to y 0), low side z {@link #LOW_STAIR}.. (y 2 down to y 1). */
    static final int HIGH_STAIR = 16, LOW_STAIR = 21;

    record Edit(int x, int y, int z, int kind) {}

    /** Berths alongside (template x0..x1, z {@link #BERTH_Z0}..{@link #END_Z}) and the water depth each is dug to (natural water only, sloping back
     *  to the bed): the high side for Sable ships and Small Ships' galleon, the low side for boats and small ships. */
    static final int BERTH_Z0 = 8, BERTH_W = 6;
    record Berth(int x0, int x1, int depth) {}
    static final List<Berth> BERTHS = List.of(new Berth(X0 - BERTH_W, X0 - 1, 3), new Berth(X1 + 1, X1 + BERTH_W, 2));

    /** The pilings to extend below the template (the T-head wings' and the one under the high-side stairs dropped). */
    static List<int[]> pilings(List<int[]> all) { return pilings(all, false); }

    /** As above; with {@code design} the high side keeps its piling (no watermen's stairs cut there). */
    static List<int[]> pilings(List<int[]> all, boolean design) {
        List<int[]> out = new ArrayList<>();
        for (int[] p : all) if (p[0] >= X0 && p[0] <= X1 && (design || !(p[0] == X0 && p[1] >= HIGH_STAIR && p[1] <= HIGH_STAIR + 3))) out.add(p);
        return out;
    }

    static List<Edit> plan() { return plan(false); }

    /**
     * {@code design} (quay design v1, after Conner's hand-built docks at stops 1-2, 2026-12-21: "updated plank docks with lower area for vanilla boats"):
     * the high side stays a flush plank deck to the end (he filled our watermen's stairs back in), the deck's edge column over the ledge is a stair at
     * {@link #LEDGE_STAIRS} so you walk down onto the boat ledge and back up without jumping (the low side's post there goes: he removed it), no barrel
     * on the deck, and a fence-and-lantern post either side of the pier's root (his stop 2).
     */
    static List<Edit> plan(boolean design) {
        List<Edit> out = new ArrayList<>();
        for (int z = SHORE_Z; z <= END_Z + 1; z++) {
            // beside the deck: no wood at water level (braces, the T-head's wings and their posts); the crane's hook above the berth stays
            for (int x : new int[]{X0 - 1, X1 + 1}) for (int y = 0; y <= (z >= 20 ? 8 : DECK); y++) out.add(new Edit(x, y, z, AIR));
            if (z > END_Z) { for (int x = X0; x <= X1; x++) for (int y = 0; y <= 8; y++) out.add(new Edit(x, y, z, AIR)); continue; }
            // deck: edge stair blocks become planks (the low side is rebuilt below)
            for (int x = X0; x < X1; x++) out.add(new Edit(x, DECK, z, PLANK));
            // low side: posts and lantern move in a column, the deck drops to a ledge at the water surface
            if (design && ledgeStair(z)) {   // the ledge stair: the low side's post / rail on this row goes, nothing is moved onto the stair
                for (int y = DECK + 1; y <= DECK + 5; y++) { out.add(new Edit(X1, y, z, AIR)); out.add(new Edit(X1 - 1, y, z, AIR)); }
                out.add(new Edit(X1 - 1, DECK, z, LEDGE_STAIR));
            } else for (int y = DECK + 1; y <= DECK + 5; y++) out.add(new Edit(X1 - 1, y, z, MOVE));
            boolean lowStair = !design && z >= LOW_STAIR && z < LOW_STAIR + 2;
            // design v1 (his stops 1-2, x -743..-746): the ledge ends in a deck-level head (z >= LOW_STAIR) reached by a stair from the ledge, no stairs into the water
            out.add(new Edit(X1, DECK, z, design && z >= LOW_STAIR ? PLANK : design && z == LOW_STAIR - 1 ? TIP_STAIR : AIR));
            if (!lowStair) out.add(new Edit(X1, LEDGE, z, PLANK));
        }
        // high side watermen's stairs: deck y 3 at HIGH_STAIR down to y 0, cut into the deck edge, rising toward the shore (not in design v1)
        for (int i = 0; i < (design ? 0 : 4); i++) {
            int z = HIGH_STAIR + i;
            for (int y = DECK - i + 1; y <= DECK; y++) out.add(new Edit(X0, y, z, AIR));
            for (int y = 0; y < DECK - i; y++) out.add(new Edit(X0, y, z, AIR));   // the piling there is gone: open water under the steps
            out.add(new Edit(X0, DECK - i, z, STAIR));
        }
        // the template crane's hook (barrel and chains at x 13, z 13, y 6..8) hung one block over the water at the berth's edge, in the way of a
        // moored hull: it goes, the barrel stands on the deck under the arm
        for (int y = DECK + 3; y <= DECK + 5; y++) out.add(new Edit(X0 - 1, y, 13, AIR));
        if (!design) out.add(new Edit(X0 + 1, DECK + 1, 13, BARREL));
        else { out.add(new Edit(X0, DECK, SHORE_Z, POST)); out.add(new Edit(X1 - 1, DECK, SHORE_Z, POST)); }
        if (design) {   // the land head's quay wall (row SHORE_Z - 1), his stops 1-2: stairs in the wall top at x 0-1, 18 and 20-24 (low side to the water), the template's
            // landing pair at x 5-6 filled back to stone and its block in the water in front taken out (both stops)
            for (int x : WALL_STAIRS) out.add(new Edit(x, DECK, SHORE_Z - 1, STAIR));
            for (int x = 5; x <= 6; x++) { out.add(new Edit(x, DECK, SHORE_Z - 1, STONE)); out.add(new Edit(x, DECK - 1, SHORE_Z, AIR)); }
        }
        // low side stairs: from the ledge (y 2) down to y 1 (not in design v1: the ledge's head is raised instead)
        if (!design) { out.add(new Edit(X1, DECK - 1, LOW_STAIR, STAIR)); out.add(new Edit(X1, DECK - 2, LOW_STAIR + 1, STAIR)); }
        for (int z : ROPE_ROWS) out.add(new Edit(X0, DECK + 1, z, ROPE));
        return out;
    }
}
