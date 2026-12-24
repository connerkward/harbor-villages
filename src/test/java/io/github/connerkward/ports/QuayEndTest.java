// Conner Ward via Opus 5.6 2026
package io.github.connerkward.ports;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.InputStreamReader;
import java.util.*;
import java.util.function.BiPredicate;
import java.util.function.IntBinaryOperator;
import org.junit.jupiter.api.Test;

/** MM-D770: the end of a river quay is worked out from the site, whole and without a seam. */
class QuayEndTest {
    static final int SEA = 63, WALL_Z = 6;
    static final BiPredicate<Integer, Integer> NONE = (x, z) -> false;
    static final IntBinaryOperator SHORE = QuayStampsTest.SHORE;

    static QuayEnd.Site site(int s, int deck, IntBinaryOperator g, BiPredicate<Integer, Integer> taken, Integer landing) { return new QuayEnd.Site(0, s, deck, SEA, WALL_Z, (x, z) -> g.applyAsInt(x * s, z), (x, z) -> taken.test(x * s, z), landing); }
    static String block(QuayStamps.Placed p) { return QuayStamps.block(QuayStamps.spec(p.kind())); }
    static boolean walk(QuayStamps.Placed p) { return !QuayStamps.isOpen(block(p)) && !QuayStamps.isFixture(block(p)); }

    /** Top standing block per column {a, z}. */
    static Map<List<Integer>, QuayStamps.Placed> tops(List<QuayStamps.Placed> cells, int s) {
        Map<List<Integer>, QuayStamps.Placed> m = new HashMap<>();
        for (var p : cells) if (walk(p)) m.merge(List.of(p.x() * s, p.z()), p, (a, b) -> a.y() >= b.y() ? a : b);
        return m;
    }

    static void check(List<QuayStamps.Placed> end, int s, int deck, IntBinaryOperator g, BiPredicate<Integer, Integer> taken, String at) {
        var top = tops(end, s);
        int posts = 0;
        for (var p : end) if (p.x() * s == 1 && p.y() == deck + 1 && p.z() <= WALL_Z && block(p).equals("role:fence")) posts++;
        assertEquals(2, posts, at + ": a post either side of the flight");
        for (var e : top.entrySet()) {
            int a = e.getKey().get(0), z = e.getKey().get(1), y = e.getValue().y();
            assertFalse(taken.test(a, z), at + ": on a house at " + e.getKey());
            assertTrue(g.applyAsInt(a, z) <= y || a <= 0, at + ": buried at " + e.getKey());
            assertTrue(QuayStamps.filled(QuayStamps.spec(e.getValue().kind())), at + ": no foundation at " + e.getKey());
            if (a < 1 || y < SEA - 1 || z > WALL_Z) continue;
            for (int[] d : new int[][]{{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) {
                int na = a + d[0], nz = z + d[1];
                if (nz > WALL_Z || taken.test(na, nz) || na == 0 && nz < 0) continue;
                var o = top.get(List.of(na, nz));
                int ny = o != null ? o.y() : na == 0 ? deck : g.applyAsInt(na, nz);
                if (o == null && ny < SEA - 1) continue;
                assertTrue(Math.abs(ny - y) <= 1, at + ": a step of " + (ny - y) + " from " + e.getKey() + " to " + na + "," + nz);
            }
        }
        for (var p : end) if (QuayStamps.isFixture(block(p))) assertTrue(p.x() * s <= 0 || end.stream().anyMatch(q -> q.x() == p.x() && q.z() == p.z() && q.y() == p.y() - 1 && !QuayStamps.isOpen(block(q))), at + ": hanging " + p);
        int width = (int) top.keySet().stream().filter(k -> k.get(0) == 1 && k.get(1) >= 0 && k.get(1) < WALL_Z && block(top.get(k)).equals("role:stone_stairs")).count();
        assertTrue(width >= QuayEnd.NARROWEST, at + ": width " + width);
        boolean foot = false;   // a whole flight: from the deck a stair a column all the way to the water, or to a beach
        for (int z = 0; z < WALL_Z && !foot; z++) {
            int y = deck, a = 1;
            while (top.get(List.of(a, z)) != null && block(top.get(List.of(a, z))).equals("role:stone_stairs") && top.get(List.of(a, z)).y() == y) { a++; y--; }
            foot = y + 1 < SEA - 1;
        }
        assertTrue(foot, at + ": the flight reaches under the water");
    }

    @Test void everySiteGetsAWholeEndOrNone() {
        Random r = new Random(770);
        int built = 0, turned = 0, narrow = 0;
        for (int trial = 0; trial < 4000; trial++) {
            int deck = SEA + 1 + (trial % 5 == 0 ? r.nextInt(3) : 0), s = r.nextBoolean() ? 1 : -1, bank = SEA - 6 + r.nextInt(9), slope = 1 + r.nextInt(3), rough = r.nextInt(3), drift = r.nextInt(5) - 2, seed = r.nextInt();
            IntBinaryOperator g = (a, z) -> Math.min(SEA + 6, bank + drift * a / 4 - Math.max(0, z + 1) / slope - (z > 2 ? 3 : 0) + (rough == 0 ? 0 : Math.floorMod(Objects.hash(a / 2, z / 2, seed), rough + 1)));
            int hz = r.nextInt(14) - 8, ha = 1 + r.nextInt(8);
            BiPredicate<Integer, Integer> house = trial % 3 == 0 ? (a, z) -> a >= ha && a < ha + 6 && z <= hz : NONE;
            var end = QuayEnd.build(site(s, deck, g, house, r.nextInt(3) == 0 ? null : r.nextBoolean() ? Integer.valueOf(deck) : Integer.valueOf(SEA - 1)));
            if (end.isEmpty()) continue;
            built++;
            check(end, s, deck, g, house, "trial " + trial);
            var top = tops(end, s);
            if (top.keySet().stream().anyMatch(k -> k.get(0) > 1 && k.get(1) < 0)) turned++;
            if (!top.containsKey(List.of(1, 2)) || !block(top.get(List.of(1, 2))).equals("role:stone_stairs")) narrow++;
        }
        assertTrue(built > 800 && turned > 300 && narrow > 10, "the cases exist: built " + built + ", with the turn " + turned + ", narrower " + narrow);
    }

    @Test void coursesFollowTheDeckAndTheWater() {
        for (int deck = SEA + 1; deck <= SEA + 4; deck++) {
            var top = tops(QuayEnd.build(site(1, deck, (a, z) -> SEA - 6, NONE, null)), 1);
            int y = deck, a = 1;
            while (top.containsKey(List.of(a, WALL_Z - 1))) { assertEquals(y--, top.get(List.of(a, WALL_Z - 1)).y()); a++; }
            assertEquals(SEA - 2, y + 1, "the last course lies one under the waterline, deck " + deck);
        }
    }

    @Test void theLaneLandsOnTheGroundBesideIt() {
        for (int bank : new int[]{SEA - 3, SEA, SEA + 1}) {
            var top = tops(QuayEnd.build(site(1, SEA + 1, (a, z) -> z < 0 ? bank : SEA - 6, NONE, null)), 1);
            var step = top.get(List.of(0, -1));
            if (bank == SEA + 1) assertNull(step, "a bank level with the deck: no step"); else assertEquals("role:stone_stairs", block(step));
        }
        IntBinaryOperator high = (a, z) -> z < 0 ? SEA + 3 : SEA - 6;
        assertTrue(QuayEnd.build(site(1, SEA + 1, high, NONE, null)).stream().noneMatch(p -> p.x() > 0 && p.z() < 0), "nothing dug into a bank over the deck");
        assertTrue(QuayEnd.build(site(1, SEA + 1, (a, z) -> SEA + 1, NONE, null)).isEmpty(), "dry ground");
    }

    @Test void aHouseBesideItTakesTheTurnThenTheWidth() {
        BiPredicate<Integer, Integer> lane = (a, z) -> z < 0, wide = (a, z) -> z < 2;
        IntBinaryOperator deep = (a, z) -> SEA - 6;
        var noTurn = QuayEnd.build(site(1, SEA + 1, deep, lane, null));
        assertTrue(noTurn.stream().noneMatch(p -> p.x() > 0 && p.z() < 0));
        assertEquals(6, tops(noTurn, 1).keySet().stream().filter(k -> k.get(0) == 1).count(), "full width");
        var slim = QuayEnd.build(site(1, SEA + 1, deep, wide, null));
        check(slim, 1, SEA + 1, deep, wide, "slim");
        assertTrue(QuayEnd.build(site(1, SEA + 1, deep, (a, z) -> z < 4, null)).isEmpty(), "no room for two steps and two posts");
    }

    @Test void theTaperPastABuiltEndIsGone() {
        var ly = QuayDesignTest.lane(-34, 55, SEA + 1);
        List<QuayFront.Cell> base = new ArrayList<>(QuayFront.plan(ly, 7, List.of(), QuayDesignTest.RIVER_END, QuayDesignTest.RIVER_END, SEA));
        int xc = QuayDesignTest.lastWall(base), all = base.size();
        assertTrue(base.stream().anyMatch(q -> q.x() > xc && q.kind() == QuayFront.PAVE), "the case exists");
        QuayEnd.clearTaper(base, List.of(new int[]{xc, 1}), WALL_Z);
        assertTrue(base.stream().noneMatch(q -> q.x() > xc && q.x() < xc + 14 && q.kind() != QuayFront.DREDGE) && base.size() > all / 2);
        assertEquals(xc, QuayDesignTest.lastWall(base));
    }

    /** His own two ends (stop 3) against the rule on the same ground: per column he changed, the height of the block you stand on, and what it is. */
    static double[] match(int xc, int s, int landing) {
        JsonObject f = JsonParser.parseReader(new InputStreamReader(QuayEndTest.class.getResourceAsStream("/quay_end_ground.json"))).getAsJsonObject();
        int x0 = f.get("x0").getAsInt(), z0 = f.get("z0").getAsInt();
        var rows = f.getAsJsonArray("ground");
        Set<List<Integer>> taken = new HashSet<>();
        for (var e : f.getAsJsonArray("taken")) taken.add(List.of(e.getAsJsonArray().get(0).getAsInt(), e.getAsJsonArray().get(1).getAsInt()));
        IntBinaryOperator g = (x, z) -> rows.get(z - z0).getAsJsonArray().get(x - x0).getAsInt();
        var end = QuayEnd.build(new QuayEnd.Site(xc, s, SEA + 1, SEA, WALL_Z, g, (x, z) -> taken.contains(List.of(x, z)), landing));
        assertFalse(end.isEmpty(), "an end at his site");
        var ours = tops(end, 1);
        var his = tops(QuayStamps.place(QuayStamps.all().get(s > 0 ? "stage_tip" : "stage_far"), xc, s, SEA + 1), 1);
        his.keySet().removeIf(k -> (k.get(0) - xc) * s < 1);
        int same = 0, near = 0, extra = 0;
        StringBuilder diff = new StringBuilder();
        for (var e : his.entrySet()) {
            var o = ours.get(e.getKey());
            if (o != null && o.y() == e.getValue().y() && QuayStamps.spec(o.kind()).equals(QuayStamps.spec(e.getValue().kind()))) same++;
            else diff.append(" ").append((e.getKey().get(0) - xc) * s).append(",").append(e.getKey().get(1)).append(":").append(e.getValue().y()).append(QuayStamps.spec(e.getValue().kind())).append("/").append(o == null ? "none" : o.y() + QuayStamps.spec(o.kind()));
            if (Math.abs((o == null ? g.applyAsInt(e.getKey().get(0), e.getKey().get(1)) : o.y()) - e.getValue().y()) == 0) near++;
        }
        for (var k : ours.keySet()) if ((k.get(0) - xc) * s >= 1 && !his.containsKey(k)) extra++;
        System.out.println("quay end rule against his at " + xc + ": " + his.size() + " columns, same block " + same + ", same height " + near + ", ours only " + extra + ";" + diff);
        return new double[]{same / (double) his.size(), near / (double) his.size()};
    }

    @Test void hisOwnTip() {
        double[] m = match(43, 1, SEA + 1);
        assertTrue(m[0] >= 0.8 && m[1] >= 0.85, "his tip: same block " + m[0] + ", same height " + m[1]);
    }

    @Test void hisOwnFarEnd() { match(-2, -1, SEA - 1); }
}
