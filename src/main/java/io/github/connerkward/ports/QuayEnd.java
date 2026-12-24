// Conner Ward via Opus 5.6 2026
package io.github.connerkward.ports;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiPredicate;
import java.util.function.IntBinaryOperator;

/**
 * The end of a river quay, worked out for the place it stands in (MM-D770, Conner 2026-12-23: "My key ends should not be reusable templates. They should be
 * generative. They should be adaptable, not just puzzle pieces."). The shape is his own tip at stop 3 (46,-125), read as rules instead of copied as cells:
 * <pre>
 *   a:        0      1      2      3      4      5        D = deck, W = the water block (sea - 1), T = the lane's landing beside the end
 *   z -3    lamp   earth  earth  earth  T      T-1        the lane steps down to T beside the end, runs past it, turns into steps down to W
 *   z -2,-1 step   path   path   path   T      T-1
 *   z p0-1  deck   T      T      T      T      T-1        half-step kerb between lane and end
 *   z p0    deck   POST   D-1    D-2    T-1    W          the landward corner: each row one under the row behind it
 *     ..    deck   D      D-1    D-2    D-3               the flight: one course per column, the last one under the water
 *   z p1    deck   POST   D-1    D-2                      (p1 = the quay wall's row)
 *   z p1+1  landing       D-2    D-2                      the water-side step
 * </pre>
 * The number of courses follows from the deck and the water, the landing from the ground beside the end, the width from what stands there. An end is built whole:
 * full width, or narrower, or with the lane's two rows alone or no landward turn where a bank or a house leaves no room, or not at all (the quay's own taper stays). Every
 * candidate is checked against its surroundings ({@link #seamless}) before it is used. Pure; cells are {@link QuayStamps.Placed} so they are laid last.
 */
final class QuayEnd {
    private QuayEnd() {}

    static final int FULL = 4, NARROWEST = 2;
    /** Rows of the lane's landing beside the end (the lane's two and the kerb's), and how far landward its earth may run to meet the bank. */
    static final int LANE_Z = -3, BANK = 5, NO_TURN = Integer.MAX_VALUE;

    private static final String STAIR = "role:stone_stairs[f=%d,%d,half=bottom]", STONE = "role:stone", FENCE = "role:fence", LANTERN = "minecraft:lantern[hanging=false]",
            PATH = "role:path", EARTH = "minecraft:dirt", AIR = "minecraft:air";

    static final class Site {
        final int xc, s, deck, sea, wallZ;
        final IntBinaryOperator ground;
        final BiPredicate<Integer, Integer> taken;
        /** Top block of the lower landing that reaches this end ({@code deck} where its cart ramp comes up here, {@code sea - 1} where its floor does), or null. */
        final Integer landing;
        Site(int xc, int s, int deck, int sea, int wallZ, IntBinaryOperator ground, BiPredicate<Integer, Integer> taken, Integer landing) {
            this.xc = xc; this.s = s; this.deck = deck; this.sea = sea; this.wallZ = wallZ; this.ground = ground; this.taken = taken; this.landing = landing;
        }
        int g(int a, int z) { return ground.applyAsInt(xc + s * a, z); }
        boolean free(int a, int z) { return !taken.test(xc + s * a, z); }
    }

    /** One column of the end: its top block and what it is. */
    private record Top(int y, String spec, boolean post) {}

    /** The first shape that fits, widest first, with the landward turn before without it; empty when none does. */
    static List<QuayStamps.Placed> build(Site t) {
        if (t.deck > t.sea + 6) return List.of();   // the quay ends high against a bank
        for (int w = FULL; w >= NARROWEST; w--) for (int from : new int[]{LANE_Z, LANE_Z + 1, NO_TURN}) {
            Map<Long, Top> m = shape(t, w, from);
            if (m != null && seamless(t, m)) return cells(t, m);
        }
        return List.of();
    }

    static int courses(int deck, int sea) { return deck - sea + 3; }

    /** Columns past the deck an end may use. */
    static int reach(int deck, int sea) { return courses(deck, sea) + deck - sea + 1; }

    /** Where the lane lands beside the end: a block under the deck, level with it where the bank is that high; null where the bank stands higher. */
    static Integer landingLevel(Site t) {
        int bank = Integer.MIN_VALUE;
        for (int a = 1; a < courses(t.deck, t.sea); a++) for (int z = LANE_Z; z < 0; z++) bank = Math.max(bank, t.g(a, z));
        return bank > t.deck ? null : bank == t.deck ? t.deck : Integer.valueOf(t.deck - 1);
    }

    private static Map<Long, Top> shape(Site t, int width, int from) {
        boolean turn = from != NO_TURN;
        int n = courses(t.deck, t.sea), water = t.sea - 1, p1 = t.wallZ, p0 = p1 - width - 1;
        Integer land = turn ? landingLevel(t) : null;
        if (turn && land == null) return null;
        Map<Long, Top> m = new LinkedHashMap<>();
        int last = turn ? n + land - water : n;
        for (int z = turn ? from : p0; z <= p1 + 1; z++) {
            boolean met = false;
            for (int a = 1; a <= last && !met; a++) {
                Top c = turn && z < p0 ? landward(a, z, n, land, water, p0) : flight(a, z, n, t.deck, turn ? land : null, water, p0, p1);
                if (c == null) continue;
                int g = t.g(a, z);
                if (g > c.y()) {   // the ground comes up to the steps: they end on it
                    if (a == 1 && z >= p0 || g > c.y() + 1 || c.y() < water && g > water) return null;
                    met = true; continue;
                }
                if (!t.free(a, z)) return null;
                if (c.spec().equals(PATH) || c.spec().equals(EARTH)) if (c.y() - g > QuayStamps.SOIL_FILL) c = new Top(c.y(), STONE, false);   // no earth pillar in the water: a stone landing
                m.put(QuayDesign.key(a, z), c);
            }
        }
        int foot = 0;   // rows that go all the way down into water; on dry ground there is nothing to step down to
        for (int z = p0 + 1; z < p1; z++) { Top c = m.get(QuayDesign.key(n, z)); if (c != null && c.y() == water - 1 && t.g(n, z) < water) foot++; }
        if (foot < NARROWEST - (turn ? 1 : 0)) return null;
        if (from == LANE_Z && !bank(t, m, n, land)) return null;
        if (turn && land < t.deck) for (int z = -2; z < 0; z++) if (!t.free(0, z)) return null; else m.put(QuayDesign.key(0, z), new Top(t.deck, stair(-1, 0), false));   // the lane's last column steps down to the landing
        if (from == LANE_Z && t.free(0, LANE_Z) && t.g(0, LANE_Z) <= t.deck && t.g(0, LANE_Z) >= t.deck - QuayStamps.SOIL_FILL) m.put(QuayDesign.key(0, LANE_Z), new Top(t.deck, STONE, true));
        if (t.landing != null) for (int a = 0; a <= 1; a++) for (int z = p1 + 1; z <= p1 + 2; z++) {
            if (!t.free(a, z)) return null;
            if (t.g(a, z) <= t.landing) m.put(QuayDesign.key(a, z), new Top(t.landing, STONE, a == 1 && z == p1 + 2));
        }
        return m;
    }

    private static String stair(int f, int g) { return String.format(STAIR, f, g); }

    /** The lane's side: landing, kerb and the steps that turn down to the water past the flight. */
    private static Top landward(int a, int z, int n, int land, int water, int p0) {
        if (a >= n) return land - (a - n) < water ? null : new Top(land - (a - n), stair(-1, 0), false);
        if (z >= 0) return new Top(land, a > 1 && z == p0 - 1 ? stair(0, -1) : STONE, false);
        return new Top(land, z == LANE_Z ? EARTH : PATH, false);
    }

    /** The flight itself, its posts, its nose and its corner toward the lane. */
    private static Top flight(int a, int z, int n, int deck, Integer land, int water, int p0, int p1) {
        int course = deck - (a - 1);
        if (z == p1 + 1) return a < 2 || a >= n ? null : new Top(Math.min(deck - 2, course), stair(0, -1), false);
        if (a == 1) return new Top(deck, z == p0 || z == p1 ? STONE : stair(-1, 0), z == p0 || z == p1);
        boolean own = a <= n && (a < n || z > p0 && z < p1);
        if (land != null && z < p1) {   // the corner: a row under the row behind it, never under the water on the row next to the lane
            int corner = land - Math.max(0, a - n) - (z - p0 + 1);
            if (z == p0) corner = Math.max(corner, water);
            if (corner >= water && (!own || corner > course)) return new Top(corner, stair(0, -1), false);
        }
        return !own ? null : new Top(course, a == 2 && z == p1 ? stair(0, -1) : stair(-1, 0), false);
    }

    /** Earth from the landing's edge to the bank behind it: level where the bank is near, else falling a block a row, so there is no ditch and no cliff. False when a house stands in it. */
    private static boolean bank(Site t, Map<Long, Top> m, int n, int land) {
        Map<Long, Integer> fill = new HashMap<>();
        for (int a = 1; a < n; a++) {
            Top edge = m.get(QuayDesign.key(a, LANE_Z));
            if (edge == null || !edge.spec().equals(EARTH)) continue;
            int near = 0;
            for (int k = 1; k <= BANK && near == 0; k++) if (t.g(a, LANE_Z - k) >= land) near = k;
            for (int k = 1; k < (near > 0 ? near : land - t.sea + 2); k++) fill.put(QuayDesign.key(a, LANE_Z - k), near > 0 ? land : land - k);
        }
        for (boolean moved = true; moved; ) {   // no side of the fill stands more than a block over what is beside it
            moved = false;
            for (var e : new ArrayList<>(fill.entrySet())) {
                int a = (int) (e.getKey() >> 32), z = (int) (long) e.getKey();
                for (int[] d : new int[][]{{1, 0}, {-1, 0}, {0, -1}}) {
                    int x = a + d[0], y = z + d[1], want = e.getValue() - 1;
                    if (x < 1 || y >= LANE_Z || want < t.sea - 1 || t.g(x, y) >= want || fill.getOrDefault(QuayDesign.key(x, y), Integer.MIN_VALUE) >= want) continue;
                    fill.put(QuayDesign.key(x, y), want); moved = true;
                }
            }
        }
        for (var e : fill.entrySet()) {
            int a = (int) (e.getKey() >> 32), z = (int) (long) e.getKey(), g = t.g(a, z);
            if (g >= e.getValue()) continue;
            if (!t.free(a, z)) return false;
            if (e.getValue() - g <= QuayStamps.SOIL_FILL) m.put(e.getKey(), new Top(e.getValue(), EARTH, false));
        }
        return true;
    }

    /** Every dry neighbour of the end lies within a block of it, whether the ground, the deck or the end's own next column; open water may lie at any depth. */
    private static boolean seamless(Site t, Map<Long, Top> m) {
        int water = t.sea - 1;
        for (var e : m.entrySet()) {
            int a = (int) (e.getKey() >> 32), z = (int) (long) e.getKey(), y = e.getValue().y();
            if (a < 1 || z > t.wallZ || y < water) continue;
            for (int[] d : new int[][]{{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) {
                int na = a + d[0], nz = z + d[1];
                if (nz > t.wallZ) continue;   // the water front: the landing or the river
                Top o = m.get(QuayDesign.key(na, nz));
                int ny = o != null ? o.y() : na == 0 && nz >= 0 ? t.deck : na == 0 ? y : t.taken.test(t.xc + t.s * na, nz) ? y : t.g(na, nz);   // the lane beside the deck and a house's own wall are theirs to join
                if (o == null && ny < water) continue;
                if (Math.abs(ny - y) > 1) return false;
            }
        }
        return true;
    }

    private static List<QuayStamps.Placed> cells(Site t, Map<Long, Top> m) {
        List<QuayStamps.Placed> out = new ArrayList<>();
        for (var e : m.entrySet()) {
            int a = (int) (e.getKey() >> 32), z = (int) (long) e.getKey();
            Top c = e.getValue();
            put(t, out, a, c.y(), z, c.spec());
            if (c.post() && a == 0) lamp(t, out, a, c.y(), z);
            else if (c.post()) put(t, out, a, c.y() + 1, z, FENCE);
            else if (c.y() >= t.sea - 1) for (int k = 1; k <= 2; k++) put(t, out, a, c.y() + k, z, AIR);   // plants and snow on the old ground
        }
        if (t.landing != null && t.landing == t.deck) put(t, out, -1, t.deck + 1, t.wallZ + 2, FENCE);   // the head of the cart ramp
        int lampAt = QuayFront.isExitColumn(t.xc - 2 * t.s, true) ? -3 : -2;   // never at the head of a ladder
        for (int a = lampAt + 1; a < 0; a++) put(t, out, a, t.deck + 1, t.wallZ, AIR);
        lamp(t, out, lampAt, t.deck, t.wallZ);
        return out;
    }

    private static void lamp(Site t, List<QuayStamps.Placed> out, int a, int y, int z) { put(t, out, a, y + 1, z, FENCE); put(t, out, a, y + 2, z, FENCE); put(t, out, a, y + 3, z, LANTERN); }

    private static void put(Site t, List<QuayStamps.Placed> out, int a, int y, int z, String spec) { out.add(new QuayStamps.Placed(t.xc + t.s * a, y, z, QuayStamps.kind(spec, t.s))); }

    /** The quay's own taper past an end that is built goes (it would bury the lower courses): {@code ends} = {last wall column, direction outward}. */
    static void clearTaper(List<QuayFront.Cell> quay, List<int[]> ends, int wallZ) {
        java.util.Set<Integer> wall = new java.util.HashSet<>();
        for (QuayFront.Cell q : quay) if (q.z() == wallZ && (q.kind() == QuayFront.WALL || q.kind() == QuayFront.POST)) wall.add(q.x());
        java.util.Set<Integer> gone = new java.util.HashSet<>();
        for (int[] e : ends) for (int k = 1; k <= QuayFront.TAPER_MAX + 2 && !wall.contains(e[0] + e[1] * k); k++) gone.add(e[0] + e[1] * k);
        quay.removeIf(q -> gone.contains(q.x()) && q.kind() != QuayFront.DREDGE && q.kind() != QuayFront.FILL && q.kind() != QuayFront.DIG);
    }

    /** Where the lane stops short of an end the walk goes on beside the deck (87,72: a ditch there): two rows at the deck's height, path on earth or stone over
     *  deeper ground, with the lane's kerb where the ground behind is near. Ground over the deck is left as it is. */
    static List<QuayStamps.Placed> laneOn(Site t, Map<Integer, Integer> laneY, BiPredicate<Integer, Integer> deckAt) {
        List<QuayStamps.Placed> out = new ArrayList<>();
        int from = 0;
        while (!laneY.containsKey(t.xc - t.s * from)) if (!deckAt.test(t.xc - t.s * ++from, t.wallZ)) return out;
        for (int a = 1 - from; a <= 0; a++) for (int z = QuayDesign.KERB_Z - 1; z < 0; z++) {
            int g = t.g(a, z);
            if (!t.free(a, z) || g > t.deck || deckAt.test(t.xc + t.s * a, z)) continue;
            boolean kerb = z <= QuayDesign.KERB_Z;
            if (kerb && t.deck - Math.min(t.g(a, QuayDesign.KERB_Z), t.g(a, QuayDesign.KERB_Z - 1)) > 3) continue;
            put(t, out, a, t.deck, z, z < QuayDesign.KERB_Z ? stair(0, 1) : kerb || t.deck - g > QuayStamps.SOIL_FILL ? STONE : PATH);
        }
        return out;
    }
}
