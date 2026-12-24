// Conner Ward via Opus 5.5 2026
package io.github.connerkward.ports;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.InputStreamReader;
import java.util.*;
import org.junit.jupiter.api.Test;

/** MM-497: his hand-built quays stamped onto their own situations reproduce his cells (fixture: his delta in world coordinates, from extract_stamps.py). */
class QuayStampsTest {
    static final int SEA = 63;
    /** Ground like his stop 3: a low wet bank past the ends on the lane side, 5 to 7 of water in front. */
    static final java.util.function.IntBinaryOperator SHORE = (x, z) -> z <= 0 ? SEA - 3 : SEA - 7;
    /** Ground like his stop 1: a dry beach right under the stub's stone, deep water past row 3. */
    static final java.util.function.IntBinaryOperator BEACH = (x, z) -> z <= 3 ? SEA - 1 : SEA - 7;
    static final java.util.function.BiPredicate<Integer, Integer> NONE = (x, z) -> false;

    static final int[] RUN = {-2, 43};
    static List<QuayStamps.Placed> stage(java.util.function.IntBinaryOperator bed, java.util.function.BiPredicate<Integer, Integer> piece) {
        return QuayStamps.forTown(base(new int[][]{{-9, 50}}, new int[][]{RUN}, SEA + 1), List.of(), true, SEA, 7, 10, bed, piece);
    }
    static boolean solid(QuayStamps.Placed p) { return !QuayStamps.isOpen(QuayStamps.block(QuayStamps.spec(p.kind()))); }

    static List<QuayFront.Cell> base(int[][] deckRuns, int[][] wallRuns, int y) {
        List<QuayFront.Cell> out = new ArrayList<>();
        for (int[] r : deckRuns) for (int x = r[0]; x <= r[1]; x++) for (int z = 0; z <= 5; z++) out.add(new QuayFront.Cell(x, z, y, QuayFront.PAVE));
        for (int[] r : wallRuns) for (int x = r[0]; x <= r[1]; x++) out.add(new QuayFront.Cell(x, 6, y, QuayFront.WALL));
        return out;
    }

    static JsonObject fixture(String stop) {
        return JsonParser.parseReader(new InputStreamReader(QuayStampsTest.class.getResourceAsStream("/quay_stamps_his_cells.json"))).getAsJsonObject().getAsJsonObject(stop);
    }

    /** Share of his cells at a stop that the placed stamps reproduce (same world cell, same block role, same world facing). */
    static double reproduce(String stop, List<QuayStamps.Placed> placed) {
        JsonObject f = fixture(stop);
        int ox = f.getAsJsonArray("origin").get(0).getAsInt(), oz = f.getAsJsonArray("origin").get(1).getAsInt();
        int alx = f.getAsJsonArray("along").get(0).getAsInt(), alz = f.getAsJsonArray("along").get(1).getAsInt();
        int acx = f.getAsJsonArray("across").get(0).getAsInt(), acz = f.getAsJsonArray("across").get(1).getAsInt();
        Map<List<Integer>, String> ours = new HashMap<>();
        for (QuayStamps.Placed p : placed) {
            int wx = ox + p.x() * alx + p.z() * acx, wz = oz + p.x() * alz + p.z() * acz;
            String spec = QuayStamps.spec(p.kind()), face = "";
            int[] lf = QuayStamps.facing(spec, QuayStamps.sign(p.kind()));
            if (lf != null) {
                int dx = lf[0] * alx + lf[1] * acx, dz = lf[0] * alz + lf[1] * acz;
                face = dx > 0 ? "east" : dx < 0 ? "west" : dz > 0 ? "south" : "north";
            }
            ours.put(List.of(wx, p.y(), wz), QuayStamps.block(spec) + "|" + face);
        }
        int hit = 0, n = 0;
        for (var e : f.getAsJsonArray("cells")) {
            var c = e.getAsJsonArray();
            n++;
            String want = c.get(3).getAsString() + "|" + c.get(4).getAsString();
            if (want.equals(ours.get(List.of(c.get(0).getAsInt(), c.get(1).getAsInt(), c.get(2).getAsInt())))) hit++;
        }
        return hit / (double) n;
    }

    static List<QuayStamps.Placed> town42() {
        var base = base(new int[][]{{-42, -34}, {-12, -1}, {21, 37}}, new int[][]{{-35, -34}, {-12, -1}, {21, 30}}, SEA);
        return QuayStamps.forTown(base, List.of(new int[]{0, 20}, new int[]{-33, -13}), false, SEA, 7, 10, BEACH, NONE);
    }

    @Test void stop1Reproduced() {
        double r = reproduce("stop1", town42());
        assertTrue(r >= 0.9, "stop 1: his cells reproduced " + r);
    }

    @Test void stop2Reproduced() {
        double r = reproduce("stop2", town42());
        assertTrue(r >= 0.9, "stop 2: his cells reproduced " + r);
    }

    @Test void stop3Reproduced() {
        var base = base(new int[][]{{-9, 50}}, new int[][]{{-2, 43}}, SEA + 1);
        var placed = QuayStamps.forTown(base, List.of(), true, SEA, 7, 10, SHORE, NONE);
        double r = reproduce("stop3", placed);
        assertTrue(r >= 0.9, "stop 3: his cells reproduced " + r);
    }

    @Test void situationsOnlyWhereTheyMatch() {
        // a plain quay with one main dock and long runs: dock stamp yes, no stub, no stage stamps
        var base = base(new int[][]{{-40, -1}, {21, 60}}, new int[][]{{-40, -1}, {21, 60}}, SEA);
        var placed = QuayStamps.forTown(base, List.of(new int[]{0, 20}), false, SEA, 7, 10, SHORE, NONE);
        Set<String> used = new HashSet<>();
        for (var p : placed) used.add(QuayStamps.spec(p.kind()));
        assertFalse(placed.isEmpty());
        assertTrue(placed.stream().noneMatch(p -> p.x() < -45), "no stub stamp without a stub");
        for (String spec : QuayStamps.specs()) assertTrue(spec.startsWith("role:") || spec.startsWith("minecraft:"), spec);
    }

    /** MM-525 (87,72 and 157,42): the end away from the square runs into a hillside; his tip goes to the end that stands in the water, nothing into the hill. */
    @Test void hillsideEndGetsNoTip() {
        var placed = stage((x, z) -> x > 30 ? SEA + 3 : SHORE.applyAsInt(x, z), NONE);
        assertTrue(placed.stream().noneMatch(p -> p.x() > 34 && solid(p)), "nothing of his in the hillside");
        var tip = QuayStamps.place(QuayStamps.all().get("stage_tip"), RUN[0], -1, SEA + 1);
        long hit = tip.stream().filter(placed::contains).count();
        assertTrue(hit > 0.8 * tip.size(), "the tip stands at the wet end: " + hit + " of " + tip.size());
    }

    @Test void noStageStampWithoutWater() {
        assertTrue(stage((x, z) -> SEA + 1, NONE).isEmpty());
    }

    @Test void nothingBuried() {
        java.util.function.IntBinaryOperator bumpy = (x, z) -> x >= 46 && z <= -2 ? SEA + 2 : SHORE.applyAsInt(x, z);
        for (var p : stage(bumpy, NONE)) if (p.x() >= 46 && p.z() <= -2 && solid(p)) {
            int top = stage(bumpy, NONE).stream().filter(q -> q.x() == p.x() && q.z() == p.z() && solid(q)).mapToInt(QuayStamps.Placed::y).max().getAsInt();
            assertTrue(top >= SEA + 2, "buried at " + p);
        }
        assertTrue(stage(SHORE, NONE).stream().anyMatch(p -> p.x() >= 46 && p.z() <= -2 && solid(p) && p.y() < SEA + 2), "the case exists on low ground, so the test can fail");
    }

    @Test void buildingsAreLeftAlone() {
        java.util.function.BiPredicate<Integer, Integer> house = (x, z) -> x >= 40 && x <= 43 && z <= 1;
        assertTrue(stage(SHORE, NONE).stream().anyMatch(p -> house.test(p.x(), p.z())), "his tip reaches there otherwise");
        assertTrue(stage(SHORE, house).stream().noneMatch(p -> house.test(p.x(), p.z())));
    }

    @Test void aMostlyBlockedStampIsDropped() {
        java.util.function.BiPredicate<Integer, Integer> town = (x, z) -> x > 38 && z < 6;
        assertTrue(stage(SHORE, town).stream().noneMatch(p -> p.x() > 43), "no torn half of his tip");
    }

    @Test void postsKeepTheirFooting() {
        for (var bed : List.of(SHORE, (java.util.function.IntBinaryOperator) (x, z) -> SEA - 9)) {
            var placed = stage(bed, NONE);
            Set<List<Integer>> solids = new HashSet<>();
            for (var p : placed) if (solid(p)) solids.add(List.of(p.x(), p.y(), p.z()));
            for (var p : placed) if (QuayStamps.isFixture(QuayStamps.block(QuayStamps.spec(p.kind()))))
                assertTrue(solids.contains(List.of(p.x(), p.y() - 1, p.z())) || p.x() >= -9 && p.x() <= 50 && p.z() >= 0 && p.z() <= 8, "hanging " + p);
        }
    }

    /** MM-526: a ghat the stamps touch goes whole (its post too) and its base quay comes back; one out of reach stays. */
    @Test void touchedGhatGoesWhole() {
        List<QuayFront.Cell> design = new ArrayList<>();
        for (int x0 : new int[]{8, 60}) for (int x = x0; x < x0 + 5; x++) { design.add(new QuayFront.Cell(x, 6, SEA, QuayDesign.GHAT_BLOCK)); design.add(new QuayFront.Cell(x, 5, SEA, x == x0 + 2 ? QuayDesign.GHAT_POST : QuayDesign.GHAT_BLOCK)); }
        Set<Long> restore = new HashSet<>();
        int stair = QuayStamps.place(QuayStamps.all().get("stage_mid"), 80, 1, 64, Integer.MIN_VALUE, 0).stream().filter(p -> QuayStamps.block(QuayStamps.spec(p.kind())).equals("role:stone_stairs")).findFirst().orElseThrow().kind();
        var left = QuayStamps.clearDesign(design, List.of(new QuayStamps.Placed(4, SEA, 6, stair)), List.of(), restore, 7);
        assertEquals(10, left.size());
        assertTrue(left.stream().allMatch(c -> c.x() >= 60));
        assertEquals(10, restore.size());
    }

    /** Every literal block of the stamps is a real 1.21.1 block (0.7.33 stamped minecraft:crate_hub, which does not exist). */
    @Test void literalBlocksExist() {
        Set<String> known = Set.of("minecraft:air", "minecraft:water", "minecraft:sand", "minecraft:dirt", "minecraft:lantern");
        for (String s : QuayStamps.specs()) { String b = QuayStamps.block(s); assertTrue(b.startsWith("role:") || known.contains(b), b); }
    }

    /** 99,4: his beach is not built as a box of sand out in the water. */
    @Test void noSandBoxInDeepWater() {
        var base = base(new int[][]{{-42, -34}, {21, 60}}, new int[][]{{-35, -34}, {21, 60}}, SEA);
        java.util.function.Predicate<QuayStamps.Placed> sand = p -> QuayStamps.block(QuayStamps.spec(p.kind())).equals("minecraft:sand");
        assertTrue(QuayStamps.forTown(base, List.of(new int[]{0, 20}), false, SEA, 7, 10, BEACH, NONE).stream().anyMatch(sand), "on a beach it is");
        assertTrue(QuayStamps.forTown(base, List.of(new int[]{0, 20}), false, SEA, 7, 10, (x, z) -> SEA - 5, NONE).stream().noneMatch(sand));
    }

    /** 0.7.33 dug one-block pits into the lane and the lawn behind it (worn grass read as air). */
    @Test void nothingDugOnTheLandSide() {
        for (var st : QuayStamps.all().values()) for (var c : st.cells())
            assertFalse(c.z() < 0 && c.h() < 0 && QuayStamps.isOpen(QuayStamps.block(c.spec())), st.name() + " digs at " + c);
    }

    /** Under a stamp cell the base wall comes back (a cleared bollard left a hole in the wall at his stop 3); past an end with his shape our ramp is not built. */
    @Test void wallUnderAStampAndNothingPastHisEnd() {
        var design = List.of(new QuayFront.Cell(20, 6, SEA, QuayDesign.BLOCK), new QuayFront.Cell(44, 5, SEA, QuayDesign.BLOCK), new QuayFront.Cell(30, -3, SEA, QuayDesign.BLOCK));
        Set<Long> restore = new HashSet<>();
        var left = QuayStamps.clearDesign(design, List.of(new QuayStamps.Placed(20, SEA, 6, QuayStamps.KIND0)), List.of(new int[]{43, 1}), restore, 7);
        assertEquals(List.of(design.get(2)), left);
        assertEquals(Set.of(QuayDesign.key(20, 6), QuayDesign.key(44, 5)), restore);
    }

    /** 87,72: his kerb stood beside a ditch where the lane stops short of the deck; the lane runs on to it. */
    @Test void laneRunsOnBesideHisKerb() {
        Map<Integer, Integer> lane = new HashMap<>();
        for (int x = -9; x <= 30; x++) lane.put(x, SEA + 1);
        var placed = QuayStamps.forTown(base(new int[][]{{-9, 50}}, new int[][]{RUN}, SEA + 1), List.of(), true, SEA, 7, 10, SHORE, NONE, lane, new ArrayList<>());
        int kerbs = 0;
        for (var p : placed) if (p.z() == -3 && p.x() > 30 && p.x() <= 43 && QuayStamps.block(QuayStamps.spec(p.kind())).startsWith("role:stone")) {
            kerbs++;
            for (int z : new int[]{-2, -1}) { int zz = z; assertTrue(placed.stream().anyMatch(q -> q.x() == p.x() && q.z() == zz && q.y() == p.y()), "ditch at " + p.x() + "," + z); }
        }
        assertTrue(kerbs > 4, "kerb columns past the lane: " + kerbs);
    }

    /** 99,4: a stub with water on most sides steps down to the waterline at its rim; his own, on a beach, keeps his shape. */
    @Test void sandSpitStepsDownToTheWater() {
        var base = base(new int[][]{{-42, -34}, {21, 60}}, new int[][]{{-35, -34}, {21, 60}}, SEA);
        java.util.function.IntBinaryOperator spit = (x, z) -> x >= -42 && x <= -34 && z >= -1 && z <= 4 ? SEA - 2 : SEA - 4;
        java.util.function.ToLongFunction<List<QuayStamps.Placed>> high = l -> l.stream().filter(p -> p.y() >= SEA && QuayStamps.block(QuayStamps.spec(p.kind())).equals("minecraft:sand")).count();
        long his = high.applyAsLong(QuayStamps.forTown(base, List.of(new int[]{0, 20}), false, SEA, 7, 10, BEACH, NONE)), spitTop = high.applyAsLong(QuayStamps.forTown(base, List.of(new int[]{0, 20}), false, SEA, 7, 10, spit, NONE));
        assertTrue(spitTop < his && spitTop > 0, his + " -> " + spitTop);
    }

    /** MM-526: at his stop 3 (46,-125) our river-quay bollards hung in the air over the flights he cut into the wall. */
    @Test void noRiverBollardOverAFlightHeCut() {
        int shoreZ = 7, sea = 63, upper = 64, x0 = 0, x1 = 80;
        List<QuayStamps.Placed> mid = QuayStamps.place(QuayStamps.all().get("stage_mid"), x1, 1, upper, Integer.MIN_VALUE, 0);
        java.util.Set<Long> his = new java.util.HashSet<>(), open = new java.util.HashSet<>();
        for (QuayStamps.Placed p : mid) {
            his.add(QuayDesign.key(p.x(), p.z()));
            if (p.y() == upper && QuayStamps.isOpen(QuayStamps.block(QuayStamps.spec(p.kind())))) open.add(QuayDesign.key(p.x(), p.z()));
        }
        List<RiverQuay.Cell> rc = new ArrayList<>(RiverQuay.plan(x0, x1, shoreZ, upper, sea, RiverQuay.berthStarts(x0, x1), RiverQuay.Style.STONE, true));
        java.util.function.Predicate<RiverQuay.Cell> hangs = q -> q.kind() == RiverQuay.BOLLARD && open.contains(QuayDesign.key(q.x(), q.z()));
        assertTrue(rc.stream().anyMatch(hangs), "the case exists: a bollard over a cell he opened");
        long before = rc.stream().filter(q -> q.kind() == RiverQuay.BOLLARD).count();
        RiverQuay.dropBollards(rc, his);
        assertTrue(rc.stream().noneMatch(hangs), "no bollard over a flight he cut");
        long left = rc.stream().filter(q -> q.kind() == RiverQuay.BOLLARD).count();
        assertTrue(left > 0 && left < before, "bollards elsewhere stay: " + left + " of " + before);
    }

    @Test void aWallBollardGoesWithTheWallBlockHeCut() {
        List<QuayStamps.Placed> mid = QuayStamps.place(QuayStamps.all().get("stage_mid"), 80, 1, 64, Integer.MIN_VALUE, 0);
        QuayStamps.Placed cut = mid.stream().filter(p -> p.y() == 64 && p.z() == 6 && QuayStamps.isOpen(QuayStamps.block(QuayStamps.spec(p.kind())))).findFirst().orElseThrow();
        List<QuayFront.Cell> quay = new ArrayList<>(List.of(new QuayFront.Cell(cut.x(), 6, 64, QuayFront.POST), new QuayFront.Cell(500, 6, 64, QuayFront.POST)));
        QuayStamps.cutPosts(quay, mid);
        assertEquals(QuayFront.WALL, quay.get(0).kind(), "its wall block is cut: no bollard");
        assertEquals(QuayFront.POST, quay.get(1).kind(), "a bollard elsewhere stays");
    }

    /** 157,42: a flight of his that lost one column went, its two posts stayed and marked nothing. Now a torn way down goes whole. */
    @Test void aTornFlightTakesItsPostsWithIt() {
        List<int[]> ways = QuayStamps.ways(QuayStamps.place(QuayStamps.all().get("stage_mid"), 43, 1, SEA + 1, Integer.MIN_VALUE, 0), 7);
        assertEquals(List.of(List.of(7, 11), List.of(20, 24)), ways.stream().map(w -> List.of(w[0], w[1])).toList(), "his flight with its posts, his ghat");
        var base = base(new int[][]{{-9, 50}}, new int[][]{RUN}, SEA + 1);
        var whole = QuayStamps.forTown(base, List.of(), true, SEA, 7, 10, SHORE, NONE);
        var torn = QuayStamps.forTown(base, List.of(), true, SEA, 7, 10, SHORE, (x, z) -> x == 9 && z >= 4);
        java.util.function.ToLongFunction<List<QuayStamps.Placed>> flight = l -> l.stream().filter(p -> p.x() >= 7 && p.x() <= 11 && p.z() >= 4).count();
        assertTrue(flight.applyAsLong(whole) > 8);
        assertEquals(0, flight.applyAsLong(torn), "nothing of the torn flight is left");
        assertTrue(torn.stream().anyMatch(p -> p.x() == 22 && p.z() == 6), "the ghat next to it stays");
    }
}
