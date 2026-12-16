package io.github.connerkward.ports;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.function.IntBinaryOperator;

import static org.junit.jupiter.api.Assertions.*;

/** MM-D507 Q201 B: coast pre-scan and the >= 350 thinning of port towns. */
class PortTownSiteTest {
    static final int SEA = 63;

    /** Flat land at sea+2 west of x = 0, an ocean (floor 40) east of it; a gentle rise across the beach. */
    static final IntBinaryOperator COAST = (x, z) -> x < 0 ? SEA + 2 : 40;
    /** The same coast but cliffs: land climbs 1 block per 2 blocks. */
    static final IntBinaryOperator CLIFF = (x, z) -> x < 0 ? SEA + 2 + (-x) / 2 : 40;

    @Test void findsFlatCoastFacingTheWater() {
        List<PortTownSite.Cand> c = PortTownSite.scan(COAST, SEA, -60, 0, 64, 6);
        assertFalse(c.isEmpty());
        PortTownSite.Cand best = c.get(0);
        assertEquals(3, best.dir(), "water is +x");
        assertTrue(best.shore() >= PortTownSite.MIN_SHORE && best.shore() <= PortTownSite.MAX_SHORE);
        assertEquals(0, best.range());
    }

    @Test void rejectsCliffsAndLandlocked() {
        assertTrue(PortTownSite.scan(CLIFF, SEA, -60, 0, 64, 6).isEmpty());
        assertTrue(PortTownSite.scan((x, z) -> SEA + 3, SEA, 0, 0, 64, 6).isEmpty());
    }

    @Test void rejectsShallowPondsAndSmallBodies() {
        IntBinaryOperator pond = (x, z) -> x < 0 ? SEA + 2 : (x < 20 ? SEA - 3 : SEA + 2);   // 20 wide, 3 deep, then land
        assertTrue(PortTownSite.scan(pond, SEA, -60, 0, 64, 6).isEmpty());
    }

    @Test void directionIndexMatchesRotationTransform() {
        Rotation[] turns = PortTown.TURNS;
        for (int d = 0; d < 4; d++) {
            BlockPos v = StructureTemplate.transform(new BlockPos(0, 0, 1), Mirror.NONE, turns[d], BlockPos.ZERO);
            assertEquals(PortTownSite.DIR[d][0], v.getX(), "dir " + d);
            assertEquals(PortTownSite.DIR[d][1], v.getZ(), "dir " + d);
        }
    }

    @Test void startChunkIsDeterministicAndInsideItsCell() {
        for (int i = -3; i <= 3; i++) for (int j = -3; j <= 3; j++) {
            int[] a = PortTownSite.startChunk(291L, i, j), b = PortTownSite.startChunk(291L, i, j);
            assertArrayEquals(a, b);
            assertTrue(a[0] >= i * PortTownSite.SPACING && a[0] < i * PortTownSite.SPACING + PortTownSite.SPACING - PortTownSite.SEPARATION);
            assertTrue(a[1] >= j * PortTownSite.SPACING && a[1] < j * PortTownSite.SPACING + PortTownSite.SPACING - PortTownSite.SEPARATION);
        }
    }

    /** Every cell has a raw site on a coast line; no two KEPT sites are closer than MIN_APART, and a sizeable share survives. */
    @Test void thinningKeepsSitesFarApartAndKeepsMany() {
        long seed = 291L;
        int n = 14;
        java.util.Map<Long, int[]> raw = new java.util.HashMap<>();
        for (int i = -n - 4; i <= n + 4; i++) for (int j = -n - 4; j <= n + 4; j++) {
            int[] sc = PortTownSite.startChunk(seed, i, j);
            // a raw site 24 blocks off its start chunk centre in every cell (a continuous coast)
            raw.put(((long) i << 32) ^ (j & 0xffffffffL), new int[]{sc[0] * 16 + 8 + 24, sc[1] * 16 + 8});
        }
        java.util.function.BiFunction<Integer, Integer, int[]> look = (a, b) -> raw.get(((long) a << 32) ^ (b & 0xffffffffL));
        List<int[]> kept = new ArrayList<>();
        int cells = 0;
        for (int i = -n; i <= n; i++) for (int j = -n; j <= n; j++) {
            cells++;
            int[] r = look.apply(i, j);
            if (PortTownSite.kept(seed, i, j, r[0], r[1], look)) kept.add(r);
        }
        for (int a = 0; a < kept.size(); a++) for (int b = a + 1; b < kept.size(); b++)
            assertTrue(Math.hypot(kept.get(a)[0] - kept.get(b)[0], kept.get(a)[1] - kept.get(b)[1]) >= PortTownSite.MIN_APART,
                    "two kept sites closer than " + PortTownSite.MIN_APART);
        assertFalse(kept.isEmpty());
        assertTrue(kept.size() < cells / 2, "a continuous coast is thinned hard, kept " + kept.size() + " of " + cells);
        assertTrue(kept.size() > cells / 12, "but not to nothing, kept " + kept.size() + " of " + cells);
    }

    @Test void loneSiteIsAlwaysKept() {
        assertTrue(PortTownSite.kept(1L, 0, 0, 100, 100, (a, b) -> null));
    }

    /** Worst realistic scans (coast, wavy coast with many passing points, flat inland) stay under the analytic worst case 81 points x 94 samples = 7.6k (old: 289 x ~120 = ~35k). */
    @Test void sampleCountBound() {
        IntBinaryOperator wavy = (x, z) -> x < 20 * Math.sin(z / 9.0) ? SEA + 2 + (Math.floorMod(x + z, 3) == 0 ? 1 : 0) : 40;
        for (IntBinaryOperator t : List.<IntBinaryOperator>of(COAST, wavy, CLIFF, (x, z) -> SEA + 3)) {
            int[] n = {0};
            PortTownSite.scan((x, z) -> { n[0]++; return t.applyAsInt(x, z); }, SEA, -60, 0, 64, 6);
            assertTrue(n[0] <= 81 * 94, "scan sampled " + n[0] + " columns");
        }
    }

    @Test void budgetThrowsPastCap() {
        PortTown.Budget b = new PortTown.Budget();
        assertThrows(PortTown.Budget.Exceeded.class, () -> { for (int i = 0; i <= PortTown.MAX_SAMPLES; i++) b.spend(); });
    }

    @Test void cellDistanceIsALowerBound() {
        for (int i = -3; i <= 3; i++) for (int j = -3; j <= 3; j++) {
            double lb = PortTownSite.cellDistance(10, 20, i, j);
            for (int r = 0; r < 5; r++) {
                int[] sc = PortTownSite.startChunk(7L + r, i, j);
                for (int dx : new int[]{-64, 64}) for (int dz : new int[]{-64, 64})
                    assertTrue(lb <= Math.hypot(sc[0] * 16 + 8 + dx - 10, sc[1] * 16 + 8 + dz - 20) + 1e-9);
            }
        }
    }

    @Test void coldAndWarmCacheAgree() {
        IntBinaryOperator wavy = (x, z) -> x < 20 * Math.sin(z / 9.0) ? SEA + 2 : 40;
        java.util.Map<Long, Integer> cache = new java.util.concurrent.ConcurrentHashMap<>();
        PortTown.Budget cold = new PortTown.Budget(), warm = new PortTown.Budget();
        PortTownSite.Cand c = new PortTownSite.Cand(-60, 0, 3, 16, 0, 0);
        var a = PortTownSite.fine(PortTown.cachedHeights(cache, 0, wavy, cold), SEA, c, 6);
        var b = PortTownSite.fine(PortTown.cachedHeights(cache, 0, wavy, warm), SEA, c, 6);
        assertEquals(a, b);
        assertEquals(cold.used, warm.used, "budget use must not depend on cache warmth");
    }

    @Test void fineSitingSampleBound() {
        // worst case: nothing passes until the last point; the bound is 5 x 31 = 155 plus exactShore, all under the 300 cap
        PortTownSite.Cand c = new PortTownSite.Cand(-60, 0, 3, 16, 0, 0);
        for (IntBinaryOperator t : List.<IntBinaryOperator>of(COAST, CLIFF, (x, z) -> SEA + 3, (x, z) -> x < 0 ? SEA + 2 : 40)) {
            PortTown.Budget b = new PortTown.Budget();
            IntBinaryOperator counted = PortTown.cachedHeights(new java.util.HashMap<>(), 0, t, b);
            PortTownSite.Cand f = PortTownSite.fine(counted, SEA, c, 6);
            if (f != null) PortTown.exactShore(counted, SEA, f);
            assertTrue(b.used <= 5 * 31 + 40, "samples " + b.used);
            assertTrue(b.used <= PortTown.MAX_SAMPLES);
        }
    }

    @Test void coarseSiteUsesNoHeightsAndIsDeterministic() {
        PortTownSite.Water w = (x, z) -> x > 100;
        int[] n = {0};
        PortTownSite.Water counted = (x, z) -> { n[0]++; return w.at(x, z); };
        var a = PortTownSite.coarse(counted, 40, 0, 64);
        assertNotNull(a);
        assertEquals(a, PortTownSite.coarse(w, 40, 0, 64));
        assertTrue(n[0] <= 25 * 21);
        assertNull(PortTownSite.coarse((x, z) -> false, 0, 0, 64));
    }
}
