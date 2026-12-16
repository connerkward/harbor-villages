package io.github.connerkward.ports;

import io.github.connerkward.ports.ArchipelagoPlan.Params;
import io.github.connerkward.ports.ArchipelagoPlan.Result;
import io.github.connerkward.ports.ArchipelagoPlan.Stop;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ArchipelagoPlanTest {
    static final Params P = Params.defaults(); // 16-block cells, 600 spacing

    /** open sea W x D cells with land squares {x, z, half} */
    static boolean[][] sea(int w, int d, int[]... squares) {
        boolean[][] m = new boolean[w][d];
        for (int[] s : squares)
            for (int x = s[0] - s[2]; x <= s[0] + s[2]; x++)
                for (int z = s[1] - s[2]; z <= s[1] + s[2]; z++) if (x >= 0 && z >= 0 && x < w && z < d) m[x][z] = true;
        return m;
    }

    @Test
    void stopsEverySixHundredOnIslandsAlongAStraightRoute() {
        // two mainland ports 2400 blocks apart (150 cells), islands every ~40 cells just off the route
        boolean[][] m = sea(170, 40, new int[] {5, 20, 4}, new int[] {165, 20, 4},
                new int[] {44, 26, 2}, new int[] {82, 14, 2}, new int[] {120, 26, 2});
        Result r = ArchipelagoPlan.plan(m, List.of(new int[] {5, 20}, new int[] {165, 20}), P);
        assertTrue(r.unreachableLegs().isEmpty());
        assertEquals(3, r.stops().size(), r.stops().toString());
        assertTrue(r.stops().stream().allMatch(Stop::island));
        assertTrue(r.gaps().isEmpty());
        for (Stop s : r.stops()) assertFalse(m[s.waterX()][s.waterZ()], "berth side must be water");
    }

    @Test
    void openOceanLeavesGapsNotStops() {
        boolean[][] m = sea(120, 30, new int[] {3, 15, 3}, new int[] {116, 15, 3});
        Result r = ArchipelagoPlan.plan(m, List.of(new int[] {3, 15}, new int[] {116, 15}), P);
        assertTrue(r.stops().isEmpty());
        assertFalse(r.gaps().isEmpty());
    }

    @Test
    void islandBeatsSlightlyCloserMainlandAndRespectsMinGap() {
        // mainland coast runs along z = 0..5; the route hugs it; an island sits a little further out
        boolean[][] m = sea(120, 40, new int[] {60, 0, 5}, new int[] {3, 20, 3}, new int[] {116, 20, 3}, new int[] {44, 26, 1});
        Result r = ArchipelagoPlan.plan(m, List.of(new int[] {3, 20}, new int[] {116, 20}), P);
        assertFalse(r.stops().isEmpty());
        assertTrue(r.stops().get(0).island(), r.stops().toString());
        for (int i = 0; i < r.stops().size(); i++)
            for (int j = i + 1; j < r.stops().size(); j++) {
                Stop a = r.stops().get(i), b = r.stops().get(j);
                assertTrue(Math.hypot(a.landX() - b.landX(), a.landZ() - b.landZ()) * P.cell() >= P.minGap());
            }
    }

    @Test
    void landlockedLegIsReportedUnreachable() {
        boolean[][] m = sea(60, 30, new int[] {30, 15, 30}); // a land wall across the whole map
        for (int z = 0; z < 30; z++) { m[0][z] = false; m[59][z] = false; }
        Result r = ArchipelagoPlan.plan(m, List.of(new int[] {0, 5}, new int[] {59, 5}), P);
        assertEquals(1, r.unreachableLegs().size());
    }

    @Test
    void pathAvoidsCuttingLandCorners() {
        boolean[][] m = new boolean[3][3];
        m[1][0] = true; m[0][1] = true;
        assertNull(ArchipelagoPlan.path(m, new int[] {0, 0}, new int[] {1, 1}));
    }
}
