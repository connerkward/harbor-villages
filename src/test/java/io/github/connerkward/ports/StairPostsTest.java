// Conner Ward via Opus 5.6 2026
package io.github.connerkward.ports;

import static org.junit.jupiter.api.Assertions.*;

import java.util.*;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import org.junit.jupiter.api.Test;

/** MM-D769 (Q349): every stair of a sea dock has a wooden fence post beside it. */
class StairPostsTest {
    static final int SEA = 63, WALL_Z = 6;

    record Town(List<QuayFront.Cell> quay, List<QuayStamps.Placed> stamps, List<int[]> docks, List<QuayStamps.Placed> posts) {}

    /** A sea town like -42,-42: his two docks, the quay between and beside them, planned as PortTown does. */
    static Town town(int second, int x0, int x1) {
        List<int[]> docks = second == Integer.MIN_VALUE ? List.of(new int[]{0, 20}) : List.of(new int[]{0, 20}, new int[]{second, second + 20});
        var lane = QuayDesignTest.lane(x0, x1, SEA);
        List<QuayFront.Cell> base = QuayFront.plan(lane, 7, docks, QuayDesignTest.RIVER_END, QuayDesignTest.RIVER_END, SEA);
        List<int[]> ends = new ArrayList<>();
        var stamps = QuayStamps.forTown(base, docks, false, SEA, 7, 10, QuayDesignTest.RIVER_END, (x, z) -> false, lane, ends, null);
        Set<Integer> reserved = new HashSet<>();
        for (var p : stamps) if (p.z() == 5 || p.z() == 6) reserved.add(p.x());
        var dp = QuayDesign.plan(base, lane, 7, docks, QuayDesignTest.RIVER_END, SEA, false, (x, z) -> false, QuayStamps.ways(stamps, 7), reserved);
        List<QuayFront.Cell> quay = new ArrayList<>(base);
        quay.removeIf(q -> dp.replaced().contains(QuayDesign.key(q.x(), q.z())));
        Set<Long> restore = new HashSet<>();
        var design = QuayStamps.clearDesign(dp.cells(), stamps, ends, restore, 7);
        for (var q : base) if (restore.contains(QuayDesign.key(q.x(), q.z())) && !quay.contains(q)) quay.add(q);
        quay.addAll(design);
        return new Town(quay, stamps, docks, StairPosts.plan(quay, stamps, docks, SEA, 7, (x, z) -> false));
    }

    /** Columns of the wall row that are a stair in the finished town (not a ghat's). */
    static TreeSet<Integer> stairs(Town t) {
        TreeSet<Integer> s = new TreeSet<>();
        for (int[] d : t.docks()) { for (int x : StairPosts.TEMPLATE_STAIRS) s.add(d[0] + x); for (int x : StraightPier.WALL_STAIRS) s.add(d[0] + x); }
        for (var p : t.stamps()) if (p.z() == WALL_Z && p.y() == SEA) { if (QuayStamps.block(QuayStamps.spec(p.kind())).equals("role:stone_stairs")) s.add(p.x()); else if (!QuayStamps.isOpen(QuayStamps.block(QuayStamps.spec(p.kind())))) s.remove(p.x()); }
        return s;
    }

    @Test void everyRunOfStepsHasItsPost() {
        for (int second : new int[]{Integer.MIN_VALUE, -33, 40}) {
            Town t = town(second, -60, 90);
            var stairs = stairs(t);
            Set<Integer> fence = new HashSet<>(), before = new HashSet<>();
            for (var p : t.stamps()) if (p.z() >= WALL_Z - 2 && p.z() <= WALL_Z && QuayStamps.block(QuayStamps.spec(p.kind())).equals("role:fence")) before.add(p.x());
            for (var q : t.quay()) if (QuayDesign.isPost(q.kind()) && q.z() >= WALL_Z - 2 && q.z() <= WALL_Z) before.add(q.x());
            fence.addAll(before);
            for (var p : t.posts()) if (p.z() == WALL_Z) fence.add(p.x());
            int runs = 0, bare = 0;
            for (int x : stairs) {
                if (stairs.contains(x - 1)) continue;
                int e = x;
                while (stairs.contains(e + 1)) e++;
                runs++;
                if (!before.contains(x - 1) && !before.contains(e + 1)) bare++;
                assertTrue(fence.contains(x - 1) || fence.contains(e + 1), "a bare flight " + x + ".." + e + ", second dock " + second);
            }
            assertTrue(runs >= 4 && bare >= 2, "the case exists: " + bare + " bare of " + runs);
        }
    }

    @Test void postsStandOnTheirOwnFreeSpot() {
        for (int second : new int[]{Integer.MIN_VALUE, -33, 40}) {
            Town t = town(second, -60, 90);
            var stairs = stairs(t);
            Set<Long> ladder = new HashSet<>(), rowBehind = new HashSet<>(), at = new HashSet<>();
            for (var q : t.quay()) { if (q.kind() == QuayFront.LADDER) ladder.add(QuayDesign.key(q.x(), WALL_Z)); if (q.kind() == QuayDesign.GHAT_POST || q.kind() == QuayDesign.BLOCK_POST) rowBehind.add(QuayDesign.key(q.x(), q.z())); }
            for (var p : t.stamps()) if (QuayStamps.isFixture(QuayStamps.block(QuayStamps.spec(p.kind())))) rowBehind.add(QuayDesign.key(p.x(), p.z()));
            for (var p : t.posts()) {
                assertEquals("role:fence", QuayStamps.block(QuayStamps.spec(p.kind())));
                assertTrue(at.add(QuayDesign.key(p.x(), p.z())), "once");
                if (p.z() != WALL_Z) continue;
                assertFalse(stairs.contains(p.x()), "on a stair: " + p);
                assertFalse(ladder.contains(QuayDesign.key(p.x(), WALL_Z)), "over a ladder: " + p);
                assertFalse(rowBehind.contains(QuayDesign.key(p.x(), WALL_Z - 1)), "shuts the two-block walk: " + p);
            }
            for (int[] d : t.docks()) for (int[] run : new int[][]{{9, 10}, {17, 20}}) assertTrue(java.util.stream.Stream.concat(t.stamps().stream().filter(p -> QuayStamps.block(QuayStamps.spec(p.kind())).equals("role:fence")), t.posts().stream())
                    .anyMatch(p -> p.x() == d[0] + StairPosts.LEDGE_X && (p.z() == run[0] - 1 || p.z() == run[0] - 2 || p.z() == run[1] + 1)), "the pier's ledge steps " + run[0] + ".." + run[1] + " at dock " + d[0]);
        }
    }

    @Test void neverWhereTheRowBehindIsTakenOrOnARopePoint() {
        List<QuayFront.Cell> quay = new ArrayList<>();
        for (int x = 0; x < 12; x++) { quay.add(new QuayFront.Cell(x, 5, SEA, QuayFront.PAVE)); quay.add(new QuayFront.Cell(x, 6, SEA, x == 4 || x == 5 ? QuayDesign.EDGE : x == 3 ? QuayFront.ROPE : QuayFront.WALL)); }
        assertEquals(List.of(6), StairPosts.plan(quay, List.of(), List.of(), SEA, 7, (x, z) -> false).stream().map(QuayStamps.Placed::x).toList());
        assertTrue(StairPosts.plan(quay, List.of(), List.of(), SEA, 7, (x, z) -> x == 6 && z == 5).isEmpty());
        quay.replaceAll(q -> q.x() == 6 && q.z() == 6 ? new QuayFront.Cell(6, 6, SEA, QuayFront.POST) : q);
        assertEquals(SEA + 2, StairPosts.plan(quay, List.of(), List.of(), SEA, 7, (x, z) -> false).get(0).y(), "on top of the bollard");
    }

    /** The template's own steps and bollards are where the plan thinks they are. */
    @Test void templateColumns() throws Exception {
        CompoundTag t = NbtIo.readCompressed(StairPostsTest.class.getResourceAsStream("/data/tradewind_harbor_villages/structure/harbour/dock_t2.nbt"), NbtAccounter.unlimitedHeap());
        var pal = t.getList("palette", 10);
        TreeSet<Integer> stairs = new TreeSet<>(), walls = new TreeSet<>();
        for (var e : t.getList("blocks", 10)) {
            var b = (CompoundTag) e;
            var p = b.getList("pos", 3);
            String n = pal.getCompound(b.getInt("state")).getString("Name");
            if (p.getInt(2) == WALL_Z && p.getInt(1) == 3 && n.endsWith("_stairs")) stairs.add(p.getInt(0));
            if (p.getInt(2) == WALL_Z && p.getInt(1) == 4 && n.endsWith("_wall")) walls.add(p.getInt(0));
        }
        assertEquals(new TreeSet<>(List.of(5, 6, 9, 10)), stairs, "5 and 6 are filled back to stone (StraightPier)");
        assertEquals(new TreeSet<>(List.of(3, 7, 11)), walls);
    }
}
