// Conner Ward via Opus 5.5 2026
package io.github.connerkward.ports;

import static org.junit.jupiter.api.Assertions.*;

import java.util.*;
import java.util.function.IntBinaryOperator;
import org.junit.jupiter.api.Test;

/** MM-493 quay-end design v1: plan-level checks, added cells only (MM-D635). */
class QuayDesignTest {
    static final int SEA = 63, SHORE_Z = 7, SX = 21;
    static final List<int[]> DOCKS = List.of(new int[]{0, SX - 1});

    static Map<Integer, Integer> lane(int x0, int x1, int y) { Map<Integer, Integer> m = new HashMap<>(); for (int x = x0; x <= x1; x++) m.put(x, y); return m; }
    static long key(int x, int z) { return QuayDesign.key(x, z); }
    /** The deck's last wall column at the east end (the apron's anchor). */
    static int lastWall(List<QuayFront.Cell> base) { return base.stream().filter(c -> c.z() == SHORE_Z - 1 && (c.kind() == QuayFront.WALL || c.kind() == QuayFront.POST)).mapToInt(QuayFront.Cell::x).max().getAsInt(); }
    static int firstWall(List<QuayFront.Cell> base) { return base.stream().filter(c -> c.z() == SHORE_Z - 1 && (c.kind() == QuayFront.WALL || c.kind() == QuayFront.POST)).mapToInt(QuayFront.Cell::x).min().getAsInt(); }

    /** Bank shelving into a river: water from z 7 on, 4 deep, with a beach past x 60 and before x -40. */
    static final IntBinaryOperator BED = (x, z) -> x < -40 ? SEA + (z < 4 ? 1 : 0) : z >= SHORE_Z ? SEA - 5 : SEA - 1 - z / 3;

    /** As BED, but open water everywhere past x 56 (the east end of the lane): a quay that ends in the river. */
    static final IntBinaryOperator RIVER_END = (x, z) -> x > 56 ? SEA - 6 : BED.applyAsInt(x, z);
    static List<QuayFront.Cell> baseW(int laneY) { return QuayFront.plan(lane(-34, SX + 34, laneY), SHORE_Z, DOCKS, RIVER_END, RIVER_END, SEA); }
    static List<QuayFront.Cell> base(int laneY) { return QuayFront.plan(lane(-34, SX + 34, laneY), SHORE_Z, DOCKS, BED, BED, SEA); }
    static QuayDesign.Plan design(List<QuayFront.Cell> base, int laneY) {
        return QuayDesign.plan(base, lane(-34, SX + 34, laneY), SHORE_Z, DOCKS, BED, SEA, false, (x, z) -> false, true);
    }

    @Test void apronCellsCountAndNoneInsideTheQuay() {
        for (int s : new int[]{-1, 1}) for (int drop = 2; drop <= 4; drop++) {
            var cells = QuayDesign.apronCells(55, s, SEA, 3, 8, drop);
            int expect = 0;
            for (int k = 1; k <= drop; k++) expect += 8 - 2 * QuayDesign.inset(k);
            expect += 2 * Math.max(0, drop - 3);
            assertEquals(expect, cells.size());
            Set<Long> keys = new HashSet<>();
            for (int[] c : cells) {
                assertTrue((c[0] - 55) * s >= 1, "past the last quay column, never a >= 0");
                assertTrue(keys.add(key(c[0], c[1])), "no cell twice");
            }
            for (int k = 1; k <= drop; k++) {   // each course one lower going outward
                final int kk = k;
                int top = cells.stream().filter(c -> (c[0] - 55) * s == kk).mapToInt(c -> c[2]).max().getAsInt();
                assertEquals(SEA - (k - 1), top);
            }
        }
    }

    @Test void additiveOnly() {
        for (int laneY : new int[]{SEA, SEA + 1}) {
            var base = base(laneY);
            var plan = design(base, laneY);
            var extended = new ArrayList<>(base); extended.addAll(plan.cells());
            Map<Long, QuayFront.Cell> last = new HashMap<>();
            for (var c : extended) last.put(key(c.x(), c.z()), c);
            Set<Long> baseKeys = new HashSet<>();
            for (var c : base) {
                baseKeys.add(key(c.x(), c.z()));
                if (plan.replaced().contains(key(c.x(), c.z()))) continue;   // the explicit, listed ghat exception (checked below)
                assertEquals(c, last.get(key(c.x(), c.z())), "base cell " + c + " is kept identically (x,z,y,kind) incl. PAVE/WALL/POST/STEP/AGED/DREDGE");
            }
            assertFalse(plan.cells().isEmpty(), "the design adds something");
            for (var c : plan.cells()) {
                assertTrue(QuayDesign.isDesign(c.kind()));
                if (!plan.replaced().contains(key(c.x(), c.z()))) assertFalse(baseKeys.contains(key(c.x(), c.z())), "added cell on a base cell: " + c);
            }
            // the exception is only the ghats' own deck cells: wall + deck rows, WALL/POST/PAVE kinds, each replaced by a ghat kind
            for (long k : plan.replaced()) {
                var b0 = base.stream().filter(c -> key(c.x(), c.z()) == k).findFirst().orElseThrow();
                int k2 = last.get(k).kind();
                if (QuayDesign.OVERBUILD.contains(b0.kind()) && b0.kind() != QuayFront.STEP && k2 != QuayDesign.OPEN && k2 != QuayDesign.EDGE && !QuayDesign.isGhat(k2)) { assertTrue(last.get(k).y() >= b0.y() && (b0.x() > lastWall(base) || b0.x() < firstWall(base)), "the apron covers our own taper past the last wall column, never lower: " + b0); continue; }
                if (k2 == QuayDesign.BLOCK) { assertTrue(b0.kind() == QuayFront.POST && last.get(k).y() == b0.y(), "only a bollard is made plain stone, same y: " + b0); continue; }
                if (k2 == QuayDesign.EDGE) { assertTrue(b0.kind() == QuayFront.WALL && b0.z() == SHORE_Z - 1 && (last.get(k).y() == b0.y() || b0.y() > SEA && last.get(k).y() == b0.y() - 1) || b0.kind() == QuayFront.PAVE && b0.z() == SHORE_Z - 2 && b0.y() > SEA && last.get(k).y() == b0.y(), "an edge step: a WALL cell at its own y (one lower above a high deck) or the PAVE behind it: " + b0); continue; }
                if (k2 == QuayDesign.OPEN) { assertTrue(b0.kind() == QuayFront.STEP || b0.kind() == QuayFront.WALL && b0.z() == SHORE_Z - 1, "OPEN clears only a STEP or a tip's wall corner: " + b0); continue; }
                boolean trim = k2 == QuayDesign.TRIM;
                assertTrue(trim ? (b0.kind() != QuayFront.DREDGE && b0.kind() != QuayFront.RUBBLE) : (b0.kind() == QuayFront.WALL || b0.kind() == QuayFront.POST || b0.kind() == QuayFront.PAVE), "replaced " + b0);
                assertTrue(trim || b0.z() == SHORE_Z - 1 || b0.z() == SHORE_Z - 2, "a ghat replaces only the wall row and the row behind it: " + b0);
                assertTrue(trim || QuayDesign.isGhat(last.get(k).kind()), "replaced by a ghat or trim kind: " + last.get(k));
            }
            assertFalse(plan.replaced().isEmpty(), "a ghat on a long quay");
            assertTrue(plan.replaced().size() <= 2 * (2 * QuayDesign.GHAT_MAX_STEPS + 1) * (2 + 200 / 12) + 4 * (200 / 12 + 1) + 2, "bounded");
            for (var c : plan.cells()) assertFalse(QuayDesign.isGhat(c.kind()) && c.z() >= SHORE_Z, "a ghat never touches the water or the berth strip: " + c);
        }
    }

    @Test void apronFlanksRoundedAndAdded() {
        var base = baseW(SEA);
        var plan = QuayDesign.plan(base, lane(-34, SX + 34, SEA), SHORE_Z, DOCKS, RIVER_END, SEA, false, (x, z) -> false, true).cells();
        int xt = lastWall(base);
        var apron = plan.stream().filter(c -> c.x() > xt && c.z() >= 0 && QuayDesign.isStair(c.kind()) || c.x() > xt && (c.kind() == QuayDesign.BLOCK || c.kind() == QuayDesign.BLOCK_POST)).toList();
        assertFalse(apron.isEmpty(), "an apron past the east tip");
        Map<Integer, int[]> span = new TreeMap<>();
        for (var c : apron) span.merge(c.x(), new int[]{c.z(), c.z()}, (a, b) -> new int[]{Math.min(a[0], b[0]), Math.max(a[1], b[1])});
        int w1 = 0, wLast = 0, i = 0;
        for (int[] sp : span.values()) { int w = sp[1] - sp[0] + 1; if (i == 0) w1 = w; wLast = w; i++; }
        assertTrue(wLast < w1, "outline narrows outward (rounded nose)");
        assertTrue(plan.stream().anyMatch(c -> (c.kind() == QuayDesign.STAIR_PZ || c.kind() == QuayDesign.STAIR_NZ) && c.x() > xt), "flank stairs face along the shore");
    }

    @Test void postsAreOnTheirOwnCellsNeverBollardsOrTheStrip() {
        var base = base(SEA);
        var plan = design(base, SEA);
        Set<Long> bk = new HashSet<>();
        for (var c : base) bk.add(key(c.x(), c.z()));
        long posts = plan.cells().stream().filter(c -> c.kind() == QuayDesign.BLOCK_POST).count();
        assertTrue(posts >= 3, "posts at apron corners, ghat landings and the kerb: " + posts);
        for (var c : plan.cells()) {
            if (c.kind() != QuayDesign.BLOCK_POST) continue;
            assertTrue(!bk.contains(key(c.x(), c.z())) || plan.replaced().contains(key(c.x(), c.z())) && base.stream().anyMatch(b -> key(b.x(), b.z()) == key(c.x(), c.z()) && QuayDesign.OVERBUILD.contains(b.kind())), "never on a base cell except our own taper under the apron (so never on a bollard)");
            assertFalse(QuayDesign.inStrip(c.z(), SHORE_Z), "never on the berth strip");
        }
        assertTrue(plan.cells().stream().noneMatch(c -> c.kind() == 99), "kinds are the design's own");
    }

    @Test void berthStripUntouchedAndGhatIsRecessed() {
        var base = base(SEA);
        var plan = design(base, SEA);
        int xmax = base.stream().filter(c -> c.kind() == QuayFront.PAVE || c.kind() == QuayFront.WALL).mapToInt(QuayFront.Cell::x).max().getAsInt();
        int xmin = base.stream().filter(c -> c.kind() == QuayFront.PAVE || c.kind() == QuayFront.WALL).mapToInt(QuayFront.Cell::x).min().getAsInt();
        for (var c : plan.cells()) if (c.kind() != QuayDesign.OPEN && QuayDesign.inStrip(c.z(), SHORE_Z) && c.x() >= xmin && c.x() <= xmax) fail("a new cell on the berth strip beside the quay: " + c);
        // a recessed ghat: n = deckY - sea + 1 = 1 step; 3 columns: stair, water-level floor, stair; floor at sea - 1 on the wall row; post block behind it
        var floors = plan.cells().stream().filter(c -> c.kind() == QuayDesign.GHAT_BLOCK).toList();
        assertFalse(floors.isEmpty());
        for (var f : floors) {
            assertEquals(SHORE_Z - 1, f.z()); assertEquals(SEA - 2, f.y(), "deck at the water plane: the floor one block under the surface");
            var l = plan.cells().stream().filter(c -> c.z() == SHORE_Z - 1 && c.x() == f.x() - 1).findFirst().orElseThrow();
            var r = plan.cells().stream().filter(c -> c.z() == SHORE_Z - 1 && c.x() == f.x() + 1).findFirst().orElseThrow();
            assertEquals(QuayDesign.GHAT_STAIR_NX, l.kind(), "descends toward the middle from the left"); assertEquals(QuayDesign.GHAT_STAIR_PX, r.kind());
            assertEquals(SEA - 1, l.y()); assertEquals(SEA - 1, r.y());
            var l2 = plan.cells().stream().filter(c -> c.z() == SHORE_Z - 1 && c.x() == f.x() - 2).findFirst().orElseThrow();
            assertEquals(SEA, l2.y(), "two steps down: deck level, then one lower"); assertEquals(QuayDesign.GHAT_STAIR_NX, l2.kind());
            assertEquals(4, plan.cells().stream().filter(c -> c.kind() == QuayDesign.GHAT_STAIR_NZ && c.x() >= f.x() - 2 && c.x() <= f.x() + 2).count(), "4 landward stairs behind");
            assertTrue(plan.cells().stream().anyMatch(c -> c.kind() == QuayDesign.GHAT_POST && c.x() == f.x() && c.z() == SHORE_Z - 2), "post block behind the well");
        }
        // none on a river-stage town
        var st = QuayDesign.plan(base, lane(-34, SX + 34, SEA), SHORE_Z, DOCKS, BED, SEA, true, (x, z) -> false, true);
        assertTrue(st.cells().stream().anyMatch(c -> QuayDesign.isGhat(c.kind())), "a river-stage town gets its ghat too (his stop 3 is one)");
        // ghats at least GHAT_EVERY apart
        List<Integer> xs = floors.stream().map(QuayFront.Cell::x).sorted().toList();
        for (int i = 1; i < xs.size(); i++) assertTrue(xs.get(i) - xs.get(i - 1) >= 12);
    }

    @Test void stairsAscendTowardAHigherOrEqualNeighbour() {
        Random r = new Random(7);
        for (int trial = 0; trial < 30; trial++) {
            int ly = SEA + r.nextInt(2);
            int off = r.nextInt(3);
            IntBinaryOperator bed = (x, z) -> BED.applyAsInt(x, z) - (x % 2 == 0 ? off : 0);
            var base = QuayFront.plan(lane(-34, SX + 34, ly), SHORE_Z, DOCKS, bed, bed, SEA);
            var plan = QuayDesign.plan(base, lane(-34, SX + 34, ly), SHORE_Z, DOCKS, bed, SEA, false, (x, z) -> false, true).cells();
            Map<Long, Integer> top = new HashMap<>();
            for (var c : base) if (c.kind() != QuayFront.DREDGE) top.put(key(c.x(), c.z()), c.y());
            for (int x = -34; x <= SX + 34; x++) { top.put(key(x, -1), ly); top.put(key(x, -2), ly); }   // the lane (street cells are not in the quay plan)
            for (var c : plan) top.put(key(c.x(), c.z()), c.y());
            for (var c : plan) {
                if (!QuayDesign.isStair(c.kind())) continue;
                int[] d = QuayDesign.dir(c.kind());
                int ahead = top.getOrDefault(key(c.x() + d[0], c.z() + d[1]), bed.applyAsInt(c.x() + d[0], c.z() + d[1]));
                int behind = top.getOrDefault(key(c.x() - d[0], c.z() - d[1]), bed.applyAsInt(c.x() - d[0], c.z() - d[1]));
                assertTrue(ahead >= c.y(), "stair " + c + " faces a lower neighbour");
                assertTrue(ahead >= behind || behind <= c.y() + 0, "stair " + c + " faces away from the higher side");
            }
        }
    }

    @Test void featuresStayClearOfBlockedCellsAndNoApronOnLand() {
        var base = base(SEA);
        var all = QuayDesign.plan(base, lane(-34, SX + 34, SEA), SHORE_Z, DOCKS, BED, SEA, false, (x, z) -> x > 56, true).cells();
        for (var c : all) assertFalse(c.x() > 56, "blocked cells are not used");
        // a quay ending on dry land (no water past the tip) gets no apron
        IntBinaryOperator dry = (x, z) -> x > 30 || x < -15 ? SEA + 2 : BED.applyAsInt(x, z);
        var b2 = QuayFront.plan(lane(-34, SX + 34, SEA), SHORE_Z, DOCKS, dry, dry, SEA);
        for (var c : QuayDesign.plan(b2, lane(-34, SX + 34, SEA), SHORE_Z, DOCKS, dry, SEA, false, (x, z) -> false, true).cells())
            assertFalse(QuayDesign.isStair(c.kind()) && c.x() > 60, "no stairs on dry ground");
    }

    @Test void aShortQuayStillGetsAGhat() {
        var lane = lane(-24, -1, SEA);
        var base = QuayFront.plan(lane, SHORE_Z, DOCKS, BED, BED, SEA);
        var plan = QuayDesign.plan(base, lane, SHORE_Z, DOCKS, BED, SEA, false, (x, z) -> false, true);
        assertEquals(1, plan.cells().stream().filter(c -> c.kind() == QuayDesign.GHAT_BLOCK).count(), "one ghat on a 24-column quay: two would stand closer than his (9 clear columns)");
        assertEquals(2 * 5, plan.cells().stream().filter(c -> QuayDesign.isGhat(c.kind())).count(), "5 columns x (wall row + deck row) each");
        assertTrue(plan.cells().stream().anyMatch(c -> c.kind() == QuayDesign.GHAT_BLOCK && c.y() == SEA - 2));
    }

    @Test void kerbAppearsOnAQuayLevelWithTheLane() {
        for (int laneY : new int[]{SEA, SEA + 1}) {
            var base = base(laneY);
            var cells = design(base, laneY).cells();
            var kerb = cells.stream().filter(c -> (c.z() == QuayDesign.KERB_Z || c.z() == QuayDesign.KERB_Z - 1) && c.kind() != QuayDesign.DIRT && c.kind() != QuayDesign.PATH).toList();
            assertTrue(kerb.stream().filter(c -> c.z() == QuayDesign.KERB_Z && c.kind() == QuayDesign.BLOCK).count() >= 20, "kerb stones flush with the lane (his stop 3 x696)");
            assertTrue(kerb.stream().filter(c -> c.kind() == QuayDesign.STAIR_PZ).count() >= 20, "a continuous run of kerb stairs facing the lane (+z): " + kerb.size());
            Set<Long> bk = new HashSet<>();
            for (var c : base) bk.add(key(c.x(), c.z()));
            for (var c : kerb) {
                assertFalse(bk.contains(key(c.x(), c.z())), "outside the quay footprint");
                assertEquals(laneY, c.y(), "at the lane's top y");
                assertFalse(QuayDesign.inStrip(c.z(), SHORE_Z));
            }
            assertTrue(kerb.stream().anyMatch(c -> c.kind() == QuayDesign.BLOCK_POST), "a post breaks the run");
        }
        // a street/piece at the kerb column breaks the run
        var base = base(SEA);
        var cut = QuayDesign.plan(base, lane(-34, SX + 34, SEA), SHORE_Z, DOCKS, BED, SEA, false, (x, z) -> z == QuayDesign.KERB_Z && x >= 30 && x <= 34, true).cells();
        assertTrue(cut.stream().noneMatch(c -> c.z() == QuayDesign.KERB_Z && c.x() >= 30 && c.x() <= 34 && c.kind() != QuayDesign.DIRT && c.kind() != QuayDesign.PATH), "no kerb where a street joins");
        // a bank higher than the lane gets no kerb
        IntBinaryOperator bank = (x, z) -> z < 0 ? SEA + 2 : BED.applyAsInt(x, z);
        var b2 = QuayFront.plan(lane(-34, SX + 34, SEA), SHORE_Z, DOCKS, bank, bank, SEA);
        assertTrue(QuayDesign.plan(b2, lane(-34, SX + 34, SEA), SHORE_Z, DOCKS, bank, SEA, false, (x, z) -> false, true).cells().stream().noneMatch(c -> c.z() == QuayDesign.KERB_Z && c.kind() != QuayDesign.DIRT && c.kind() != QuayDesign.PATH));
    }

    @Test void everyWetQuayEndGetsTheFullApron() {
        var base = baseW(SEA);
        var plan = QuayDesign.plan(base, lane(-34, SX + 34, SEA), SHORE_Z, DOCKS, RIVER_END, SEA, false, (x, z) -> false, true).cells();
        int xt = lastWall(base);
        for (int k = 1; k <= 4; k++) {
            final int kk = k;
            long n = plan.stream().filter(c -> c.x() == xt + kk && c.z() >= -2 && (QuayDesign.isStair(c.kind()) || c.kind() == QuayDesign.BLOCK || c.kind() == QuayDesign.BLOCK_POST)).count();
            assertTrue(n >= 3, "course " + k + " has cells: " + n);
        }
        assertTrue(plan.stream().filter(c -> c.x() == xt + 1 && c.z() >= SHORE_Z - 6 && c.z() <= SHORE_Z && (QuayDesign.isStair(c.kind()) || c.kind() == QuayDesign.BLOCK || c.kind() == QuayDesign.BLOCK_POST)).count() >= 5, "course 1 is 5-6 wide (wallZ-5 .. wallZ, his stop 3 tip)");
        assertTrue(plan.stream().noneMatch(c -> c.x() == xt + 5 && QuayDesign.isStair(c.kind()) && c.z() >= -2), "4 courses, not 5");
        assertTrue(plan.stream().anyMatch(c -> c.z() == QuayDesign.KERB_Z && c.kind() == QuayDesign.BLOCK), "kerb stone row");
        assertTrue(plan.stream().filter(c -> c.x() > xt && (QuayDesign.isStair(c.kind()) || c.kind() == QuayDesign.BLOCK || c.kind() == QuayDesign.BLOCK_POST)).allMatch(c -> c.z() < SHORE_Z), "the apron is in line with the deck, never on the berth strip");
    }

    @Test void aStrandedStubIsBlendedIntoTheShoreAndOnlyThere() {
        var lane = lane(-40, -37, SEA);
        var base = QuayFront.plan(lane, SHORE_Z, DOCKS, BED, BED, SEA);
        var plan = QuayDesign.plan(base, lane, SHORE_Z, DOCKS, BED, SEA, false, (x, z) -> false, true);
        var trim = plan.cells().stream().filter(c -> c.kind() == QuayDesign.TRIM).toList();
        assertFalse(trim.isEmpty(), "the stub's outer columns are trimmed");
        int tx = trim.stream().mapToInt(QuayFront.Cell::x).min().getAsInt();
        assertTrue(trim.stream().allMatch(c -> c.x() >= tx && c.x() < tx + 3), "only the outer 3 columns (Conner stop 1: tip 3 columns in)");
        for (var c : trim) { assertTrue(plan.replaced().contains(key(c.x(), c.z())), "listed"); assertTrue(c.y() >= SEA - 1 && c.y() <= SEA + 1, "beach level"); }
        assertTrue(plan.cells().stream().noneMatch(c -> QuayDesign.isStair(c.kind()) && c.x() < tx), "no apron on the blended tip");
        // a long quay is not a stub
        assertTrue(design(base(SEA), SEA).cells().stream().noneMatch(c -> c.kind() == QuayDesign.TRIM));
    }

    /** MM-497 (his stops 1-3): STEPs in the berth strip are cleared; edge flights EDGE_W wide, FLIGHT_CLEAR apart, never at a dock. */
    @Test void edgeStepsReplaceTheProjectingSteps() {
        var base = baseW(SEA);
        var plan = QuayDesign.plan(base, lane(-34, SX + 34, SEA), SHORE_Z, DOCKS, RIVER_END, SEA, false, (x, z) -> false, true);
        Map<Long, QuayFront.Cell> out = new HashMap<>();
        for (var c : plan.cells()) out.put(key(c.x(), c.z()), c);
        int steps = 0;
        for (var c : base) if (c.kind() == QuayFront.STEP) { steps++; assertEquals(QuayDesign.OPEN, out.get(key(c.x(), c.z())).kind(), "STEP cleared: " + c); }
        assertTrue(steps >= 4, "the base has steps to clear");
        assertTrue(plan.cells().stream().noneMatch(c -> c.kind() == QuayDesign.EDGE), "no rhythm flights off a river stage (his stairs there are at the dock heads)");
        int edges = 0;
        for (var c : QuayDesign.plan(base, lane(-34, SX + 34, SEA), SHORE_Z, DOCKS, RIVER_END, SEA, true, (x, z) -> false, tips(base), Set.of()).cells()) {
            if (c.kind() == QuayDesign.EDGE) {
                edges++;
                assertEquals(SHORE_Z - 1, c.z(), "edge stairs only in the wall row on a deck at the water");
                assertFalse(QuayFront.inDock(DOCKS, c.x(), 1), "never at a dock head");
                assertArrayEquals(new int[]{0, -1}, QuayDesign.dir(c.kind()), "rises toward the land");
            }
            assertFalse(c.z() >= SHORE_Z && c.z() <= SHORE_Z + 1 && c.kind() != QuayDesign.OPEN && c.x() <= lastWall(base) && c.x() >= firstWall(base), "nothing built on the berth strip beside the deck: " + c);
        }
        assertTrue(edges >= 3 && edges % QuayDesign.EDGE_W == 0, "whole edge flights along the run: " + edges);
    }

    @Test void grandStaircaseFacesTheNextHigherRow() {
        // a 3-wide street climbing 1 per row toward -z from y 63, then flat
        List<Integer> l = new ArrayList<>();
        int[] ys = {63, 64, 65, 65, 66};
        for (int i = 0; i < ys.length; i++) for (int x = -1; x <= 1; x++) { l.add(x); l.add(ys[i]); l.add(-i); }
        int[] cells = l.stream().mapToInt(Integer::intValue).toArray();
        int[][] f = QuayDesign.flightFacing(cells);
        for (int i = 0; i < f.length; i++) {
            int row = -cells[i * 3 + 2];
            boolean rises = row + 1 < ys.length && ys[row + 1] == ys[row] + 1;
            if (rises) assertArrayEquals(new int[]{0, -1}, f[i], "stair up the street at row " + row);
            else assertNull(f[i], "flat or top row stays path: " + row);
        }
    }

    /** MM-497 (his stops 1-2): a bollard goes only where it stands beside a new edge flight or ghat; the rest stay. */
    @Test void waterside_path_bollards_only_cleared_beside_stairs() {
        var base = base(SEA);
        var plan = design(base, SEA);
        Map<Long, QuayFront.Cell> out = new HashMap<>();
        for (var c : plan.cells()) out.put(key(c.x(), c.z()), c);
        int cleared = 0, kept = 0;
        for (var c : base) if (c.kind() == QuayFront.POST && c.z() == SHORE_Z - 1) {
            var o = out.get(key(c.x(), c.z()));
            if (o == null) { kept++; continue; }
            if (o.kind() != QuayDesign.BLOCK) continue;
            cleared++;
            boolean beside = false;
            for (int d : new int[]{-1, 1}) { var n = out.get(key(c.x() + d, c.z())); if (n != null && (n.kind() == QuayDesign.EDGE || QuayDesign.isGhat(n.kind()))) beside = true; }
            assertTrue(beside, "a bollard cleared only beside stairs: " + c);
        }
        assertTrue(cleared >= 1 && kept >= 1, "some cleared, some kept: " + cleared + "/" + kept);
    }

    @Test void highDeckGetsATwoCourseEdgeFlight() {
        var base = base(SEA + 1);
        var plan = QuayDesign.plan(base, lane(-34, SX + 34, SEA + 1), SHORE_Z, DOCKS, BED, SEA, true, (x, z) -> false, tips(base), Set.of());
        Map<Long, QuayFront.Cell> out = new HashMap<>();
        for (var c : plan.cells()) out.put(key(c.x(), c.z()), c);
        int n = 0;
        for (var w : plan.cells()) if (w.kind() == QuayDesign.EDGE && w.z() == SHORE_Z - 1) {
            n++;
            var d = out.get(key(w.x(), SHORE_Z - 2));
            assertEquals(SEA, w.y(), "wall-row stair one under the deck"); assertEquals(QuayDesign.EDGE, d.kind()); assertEquals(SEA + 1, d.y());
        }
        assertTrue(n >= 3 && n % 3 == 0, "two-course flights: " + n);
    }

    /** The two built ends of a river quay (QuayEnd), as the ways down that the flights are paced from. */
    static List<int[]> tips(List<QuayFront.Cell> base) { return List.of(new int[]{firstWall(base) - 4, firstWall(base) - 1}, new int[]{lastWall(base) + 1, lastWall(base) + 4}); }

    /** Column ranges of the ways down in a plan: edge flights, ghats and tip aprons, in order. */
    static List<int[]> ways(QuayDesign.Plan plan, int lo, int hi) {
        TreeSet<Integer> xs = new TreeSet<>();
        for (var c : plan.cells()) if (c.z() == SHORE_Z - 1 && (c.kind() == QuayDesign.EDGE || QuayDesign.isGhatStair(c.kind()) || c.kind() == QuayDesign.GHAT_BLOCK) || c.z() == SHORE_Z - 1 && (c.x() < lo || c.x() > hi) && c.kind() != QuayDesign.OPEN) xs.add(c.x());
        List<int[]> out = new ArrayList<>();
        for (int x : xs) { if (!out.isEmpty() && out.get(out.size() - 1)[1] == x - 1) out.get(out.size() - 1)[1] = x; else out.add(new int[]{x, x}); }
        return out;
    }

    /** Conner 2026-12-23: "your quay doenst have stairs paced correctly. not enough 'wood fence means stairs' affordances." His stop 3: 3 wide, 9 and 20 clear, every flight posted. */
    @Test void flightsArePacedLikeHisAndEveryOneHasItsFence() {
        for (int laneY : new int[]{SEA, SEA + 1}) for (int shift = 0; shift < 30; shift++) {
            var ly = lane(-34 - shift, SX + 34, laneY);
            var base = QuayFront.plan(ly, SHORE_Z, List.of(), RIVER_END, RIVER_END, SEA);   // a river stage: no dock head, the wall runs right across
            var plan = QuayDesign.plan(base, ly, SHORE_Z, List.of(), RIVER_END, SEA, true, (x, z) -> false, tips(base), Set.of());
            Map<Long, QuayFront.Cell> out = new HashMap<>();
            for (var c : plan.cells()) out.put(key(c.x(), c.z()), c);
            var ways = ways(plan, firstWall(base), lastWall(base));
            assertTrue(ways.size() >= 4, "several ways down on a long quay: " + ways.size());
            boolean inDockBox = false;
            for (int i = 0; i < ways.size(); i++) {
                int[] w = ways.get(i);
                if (i > 0) {
                    int gap = w[0] - ways.get(i - 1)[1] - 1;
                    assertTrue(gap >= QuayDesign.FLIGHT_CLEAR && gap <= 24, "clear columns between two ways down: " + gap + " before " + w[0] + " shift " + shift);
                }
                if (w[1] >= 0 && w[0] <= SX - 1) inDockBox = true;
                var first = out.get(key(w[0], SHORE_Z - 1));
                if (first.kind() != QuayDesign.EDGE) continue;
                assertEquals(QuayDesign.EDGE_W, w[1] - w[0] + 1, "a whole flight or none");
                int posts = 0;
                for (int x : new int[]{w[0] - 1, w[1] + 1}) { var p = out.get(key(x, SHORE_Z - 1)); if (p != null && p.kind() == QuayDesign.GHAT_POST) posts++; }
                assertTrue(posts >= 1, "a fence beside the flight at " + w[0]);
                for (int x = w[0]; x <= w[1]; x++) assertFalse(QuayFront.isExitColumn(x, true), "never on a ladder's column");
            }
            assertTrue(inDockBox, "the stretch in front of the square has its way down too, shift " + shift + " " + ways.stream().map(java.util.Arrays::toString).toList());
        }
    }

    @Test void flightsKeepClearOfHisStampsAndReservedColumns() {
        var ly = lane(-34, SX + 34, SEA + 1);
        var base = QuayFront.plan(ly, SHORE_Z, List.of(), RIVER_END, RIVER_END, SEA);
        List<int[]> his = List.of(new int[]{7, 11}, new int[]{20, 24});
        Set<Integer> reserved = Set.of(-20, -19, -18, -17);
        for (var c : QuayDesign.plan(base, ly, SHORE_Z, List.of(), RIVER_END, SEA, true, (x, z) -> false, his, reserved).cells()) {
            if (c.kind() != QuayDesign.EDGE && !QuayDesign.isGhat(c.kind())) continue;
            assertFalse(reserved.contains(c.x()), "reserved column used: " + c);
            if (c.kind() == QuayDesign.GHAT_POST) continue;
            for (int[] h : his) assertTrue(c.x() < h[0] - QuayDesign.FLIGHT_CLEAR || c.x() > h[1] + QuayDesign.FLIGHT_CLEAR, "crowds his stairs: " + c);
        }
    }

    @Test void everyStreetStepHasAPostEachSideWhereThereIsRoom() {
        int[] prof = {64, 64, 65, 65, 66, 65};
        var p = QuayDesign.streetPosts(10, -14, prof, prof.length, (x, z) -> 64, (x, z) -> x == 12 && z == -17);
        assertEquals(List.of(List.of(8, -15), List.of(12, -15), List.of(8, -17), List.of(8, -19), List.of(12, -19)), p.stream().map(c -> List.of(c.x(), c.z())).toList());
        assertTrue(p.stream().allMatch(c -> c.kind() == QuayDesign.BLOCK_POST));
    }

    /** 157,42 and 198,-66 in the first 0.7.45 world: a flight beside a wall one lower had no post (the river tip's own posts: QuayEndTest). */
    @Test void aPostStandsOnALowerWall() {
        var ly = lane(-34, SX + 34, SEA + 1);
        var base = new ArrayList<>(QuayFront.plan(ly, SHORE_Z, List.of(), RIVER_END, RIVER_END, SEA));
        var flat = QuayDesign.plan(base, ly, SHORE_Z, List.of(), RIVER_END, SEA, true, (x, z) -> false, List.of(), Set.of()).cells();
        int c0 = flat.stream().filter(c -> c.kind() == QuayDesign.EDGE && c.z() == SHORE_Z - 1).mapToInt(QuayFront.Cell::x).min().getAsInt();
        int beside = flat.stream().anyMatch(c -> c.x() == c0 - 1 && c.kind() == QuayDesign.GHAT_POST) ? c0 - 1 : c0 + 3;
        base.replaceAll(c -> c.x() == beside && c.z() == SHORE_Z - 1 && (c.kind() == QuayFront.WALL || c.kind() == QuayFront.POST) ? new QuayFront.Cell(c.x(), c.z(), c.y() - 1, c.kind()) : c);
        var low = QuayDesign.plan(base, ly, SHORE_Z, List.of(), RIVER_END, SEA, true, (x, z) -> false, List.of(), Set.of()).cells();
        assertTrue(low.stream().anyMatch(c -> c.x() == beside && c.kind() == QuayDesign.GHAT_POST && c.y() == SEA), "the post stands on the lower wall beside the flight");
    }

    /** 99,4: a pillar of the old bank stood in the berth where a water step had been taken out. */
    @Test void aClearedStepIsCutToWater() {
        var base = baseW(SEA);
        var plan = QuayDesign.plan(base, lane(-34, SX + 34, SEA), SHORE_Z, DOCKS, RIVER_END, SEA, false, (x, z) -> false, true).cells();
        var water = QuayDesign.openWater(plan, SHORE_Z, SEA);
        long steps = base.stream().filter(c -> c.kind() == QuayFront.STEP).count();
        assertTrue(steps >= 4); assertEquals(steps, water.size());
        for (var c : water) assertEquals(new QuayFront.Cell(c.x(), SHORE_Z, SEA - 1, QuayFront.DREDGE), c);
    }

    @Test void aRopePointOrFlightIsNoQuayEnd() {
        List<Integer> l = new ArrayList<>();
        for (int x = 0; x < 20; x++) for (int z = 0; z < 7; z++) { l.add(x); l.add(64); l.add(z); l.add(z < 6 ? QuayFront.PAVE : x == 5 ? QuayFront.ROPE : x == 9 ? QuayDesign.EDGE : x == 14 ? QuayDesign.GHAT_BLOCK : QuayFront.WALL); }
        assertTrue(PortTown.TownPiece.endColumns(l.stream().mapToInt(Integer::intValue).toArray(), 0, -1).isEmpty());
    }
}
