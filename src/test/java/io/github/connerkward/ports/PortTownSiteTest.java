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

    /** MM-D533 (Q241): a dock-only layout (0 buildings) or a handful of houses is not a harbor town. */
    @Test void dockOnlyIsNotATown() {
        org.junit.jupiter.api.Assertions.assertFalse(PortTown.viable(0, true, true));
        org.junit.jupiter.api.Assertions.assertFalse(PortTown.viable(PortTown.MIN_BUILDINGS - 1, true, true));
        org.junit.jupiter.api.Assertions.assertTrue(PortTown.viable(PortTown.MIN_BUILDINGS, true, true));
        org.junit.jupiter.api.Assertions.assertEquals(0, PortTown.countBuildings(java.util.List.of()));
    }

    // ---- hard water rule (porttown-fix 2026-12-16) ----

    /** Flat land, 100 blocks of it, no water anywhere near: the coarse site (a beach/ocean biome) is real but the heights say dry. */
    @Test void dryHeightsGiveNoTownEvenWithACoarseSite() {
        PortTownSite.Cand coarse = new PortTownSite.Cand(-60, 0, 3, 16, 0, 0);
        for (IntBinaryOperator land : List.<IntBinaryOperator>of((x, z) -> SEA + 2, (x, z) -> SEA + 1, (x, z) -> x < 300 ? SEA + 2 : 40)) {
            PortTown.Budget b = new PortTown.Budget();
            assertTrue(PortTown.resolve(PortTown.cachedHeights(new java.util.HashMap<>(), 0, land, b), SEA, coarse, 6).isEmpty());
        }
    }

    @Test void blownBudgetGivesNoTown() {
        PortTownSite.Cand coarse = new PortTownSite.Cand(-60, 0, 3, 16, 0, 0);
        PortTown.Budget b = new PortTown.Budget();
        b.used = PortTown.MAX_SAMPLES;   // the next lookup throws Exceeded
        assertTrue(PortTown.resolve(PortTown.cachedHeights(new java.util.HashMap<>(), 0, COAST, b), SEA, coarse, 6).isEmpty());
    }

    @Test void realCoastResolvesToItsShore() {
        PortTownSite.Cand coarse = new PortTownSite.Cand(-20, 0, 3, 20, 0, 0);
        PortTown.Budget b = new PortTown.Budget();
        var s = PortTown.resolve(PortTown.cachedHeights(new java.util.HashMap<>(), 0, COAST, b), SEA, coarse, 6);
        assertTrue(s.isPresent());
        assertTrue(s.get().shore() >= PortTownSite.MIN_SHORE);
        assertTrue(b.used <= PortTown.MAX_SAMPLES);
    }

    @Test void beachBiomeOnlyNeverCountsAsWater() {
        // a coarse pass whose only "water" is a beach strip: with beach no longer water, no coarse site exists
        PortTownSite.Water ocean = (x, z) -> false;
        assertNull(PortTownSite.coarse(ocean, 0, 0, 64));
    }

    @Test void berthNeedsFourDeepAndSixWide() {
        // dock-local frame: z >= 8 is the berth; floor 40 = deep, SEA - 3 = shallow (3 deep)
        assertTrue(PortTownSite.berthDeep((x, z) -> 40, SEA, 2, 8, 11, 8));
        assertFalse(PortTownSite.berthDeep((x, z) -> SEA - 3, SEA, 2, 8, 11, 8), "3 deep is not enough");
        assertTrue(PortTownSite.berthDeep((x, z) -> SEA - 4, SEA, 2, 8, 11, 8), "exactly 4 deep passes");
        assertFalse(PortTownSite.berthDeep((x, z) -> 40, SEA, 2, 8, 5, 8), "5 wide is not enough");
        assertFalse(PortTownSite.berthDeep((x, z) -> x == 12 && z == 15 ? SEA + 1 : 40, SEA, 2, 8, 11, 8), "a dry far corner fails it");
        assertFalse(PortTownSite.berthDeep((x, z) -> z == 10 ? SEA : 40, SEA, 2, 8, 11, 8), "a shoal across the berth fails it");
    }

    @Test void viableNeedsBerthAndOpenWater() {
        assertFalse(PortTown.viable(PortTown.MIN_BUILDINGS, false, true));
        assertFalse(PortTown.viable(PortTown.MIN_BUILDINGS, true, false));
        assertTrue(PortTown.viable(PortTown.MIN_BUILDINGS, true, true));
    }

    @Test void pondIsNotAnOpenBody() {
        // 30-wide 6-deep pond: berth deep, but no large body 30..60 blocks past the shore
        IntBinaryOperator pond = (x, z) -> x < 0 ? SEA + 2 : (x < 30 ? SEA - 6 : SEA + 2);
        assertFalse(PortTownSite.deepAhead(pond, SEA, -10, 0, 3, 10));
    }

    // ---- river sites (MM-D547 Q258 A) ----

    /** A river flowing along z, west bank at x = 0: bed {@code bed} for 0 <= x < width, land (SEA + 2) elsewhere, for |z| <= half-length; beyond that, land. */
    static IntBinaryOperator river(int width, int bed, int halfLength) {
        return (x, z) -> (x >= 0 && x < width && Math.abs(z) <= halfLength) ? bed : SEA + 2;
    }
    /** Same, but the river bends: its centre line shifts diagonally (1 block in x per block in z), keeping its perpendicular width ~ width/sqrt(2). */
    static boolean riverOk(IntBinaryOperator t) { return PortTownSite.riverBody(t, SEA, -10, 0, 3, 10); }

    @Test void wideLongRiverPasses() {
        assertTrue(riverOk(river(60, SEA - 12, 400)));
        assertTrue(riverOk(river(30 + PortTownSite.RIVER_SCAN_STEP, SEA - 8, 400)), "just over 30 wide");
    }

    @Test void narrowRiverFails() {
        assertFalse(riverOk(river(18, SEA - 12, 400)));
        assertFalse(riverOk(river(24, SEA - 12, 400)));
    }

    @Test void shortWidePondFails() {
        assertFalse(riverOk(river(60, SEA - 12, 20)), "a 60-wide pond only 40 long");
        assertFalse(riverOk(river(60, SEA - 12, 40)), "80 long is still short of 96");
    }

    @Test void shallowRiverFails() {
        assertFalse(riverOk(river(60, SEA - 3, 400)));
    }

    @Test void riverThatNarrowsDownstreamFails() {
        IntBinaryOperator t = (x, z) -> (x >= 0 && x < (z > 30 ? 12 : 60)) ? SEA - 12 : SEA + 2;
        assertFalse(riverOk(t));
    }

    @Test void meanderingWideRiverPasses() {
        // centre line wanders 12 blocks over 100 along z, 60 wide: still wide and long
        IntBinaryOperator t = (x, z) -> { int c = 30 + (int) (6 * Math.sin(z / 16.0)); return Math.abs(x - c) < 30 && Math.abs(z) <= 300 ? SEA - 12 : SEA + 2; };
        assertTrue(riverOk(t));
    }

    @Test void diagonalNarrowRiverIsNotMistakenForWide() {
        // 24-wide perpendicular channel running at 45 degrees: along-axis span 34, but 24 across
        IntBinaryOperator t = (x, z) -> Math.abs((x - z) - 30) < 17 ? SEA - 12 : SEA + 2;
        assertFalse(riverOk(t));
    }

    @Test void riverSampleCountBounded() {
        int[] n = {0};
        riverOk((x, z) -> { n[0]++; return river(60, SEA - 12, 400).applyAsInt(x, z); });
        assertTrue(n[0] <= 7 * 24, "river body sampled " + n[0] + " columns");
    }

    @Test void coarseTakesRiversButPrefersTheSea() {
        PortTownSite.Water none = (x, z) -> false, rv = (x, z) -> x > 100, sea = (x, z) -> x > 160;
        PortTownSite.Cand r = PortTownSite.coarse(none, rv, 40, 0, 64);
        assertNotNull(r);
        assertTrue(r.river());
        assertNull(PortTownSite.coarse(none, none, 40, 0, 64));
        PortTownSite.Cand both = PortTownSite.coarse(sea, rv, 40, 0, 64);
        assertNotNull(both);
        assertFalse(both.river(), "a sea site in the cell wins over a nearer river");
    }

    @Test void fineRiverSiteNeedsOnlyWaterNearAndKeepsTheFlag() {
        IntBinaryOperator t = river(60, SEA - 12, 400);
        PortTownSite.Cand c = new PortTownSite.Cand(-30, 0, 3, 24, 0, 0, true);
        PortTownSite.Cand f = PortTownSite.fine(t, SEA, c, 6);
        assertNotNull(f);
        assertTrue(f.river());
    }

    @Test void riverResolveStaysWithinBudget() {
        IntBinaryOperator t = river(60, SEA - 12, 400);
        PortTownSite.Cand c = new PortTownSite.Cand(-30, 0, 3, 24, 0, 0, true);
        PortTown.Budget b = new PortTown.Budget();
        var s = PortTown.resolve(PortTown.cachedHeights(new java.util.HashMap<>(), 0, t, b), SEA, c, 6);
        assertTrue(s.isPresent());
        int sh = s.get().shore();
        assertTrue(PortTownSite.riverBody(PortTown.cachedHeights(new java.util.HashMap<>(), 0, t, b), SEA, s.get().cand().x(), s.get().cand().z(), s.get().cand().dir(), sh));
        assertTrue(b.used <= PortTown.MAX_SAMPLES, "used " + b.used);
    }

    /** Dock tier 2: sx 21, shoreZ 7, berth box x 2 z 8 w 11 d 8. */
    static final int[] BERTH = {21, 7, 2, 8, 11, 8};

    /** A 60-wide river along z; the west bank drops 1 block per {@code run} blocks (a wall where {@code steep} holds), the bed is 12 deep. */
    static IntBinaryOperator bank(int run, java.util.function.IntPredicate steep) {
        return (x, z) -> {
            if (x < 0 || x >= 60) return SEA + 2;
            if (steep.test(z)) return SEA - 12;   // a cut bank: the bed is 12 deep right at the shoreline
            return Math.max(SEA - 12, SEA + 1 - x / run);
        };
    }

    private static java.util.Optional<PortTown.Site> riverSite(IntBinaryOperator t) {
        PortTownSite.Cand c = new PortTownSite.Cand(-30, 0, 3, 24, 0, 0, true);
        return PortTown.resolve(PortTown.cachedHeights(new java.util.HashMap<>(), 0, t, new PortTown.Budget()), SEA, c, 6, BERTH);
    }

    @Test void riverWithSteepBankGetsATown() {
        assertTrue(riverSite(bank(3, z -> true)).isPresent());
    }

    @Test void gentleRiverBankFailsTheBerth() {
        assertTrue(riverSite(bank(3, z -> false)).isEmpty(), "a bank that drops 1 per 3 blocks leaves the berth shallow");
    }

    @Test void padSlidesAlongTheBankToASteepStretch() {
        var s = riverSite(bank(3, z -> z >= 10 && z <= 70));
        assertTrue(s.isPresent());
        assertTrue(s.get().cand().z() >= 10, "slid along the bank to z " + s.get().cand().z());
    }

    @Test void riverSiteStillNeedsABodyEvenOnASteepBank() {
        IntBinaryOperator pondBank = (x, z) -> Math.abs(z) > 30 ? SEA + 2 : bank(3, q -> true).applyAsInt(x, z);
        assertTrue(riverSite(pondBank).isEmpty());
    }

    @Test void resolveWithBerthStaysWithinBudget() {
        PortTownSite.Cand c = new PortTownSite.Cand(-30, 0, 3, 24, 0, 0, true);
        for (IntBinaryOperator t : List.<IntBinaryOperator>of(bank(3, z -> true), bank(3, z -> false), bank(3, z -> z >= 10 && z <= 70))) {
            PortTown.Budget b = new PortTown.Budget();
            PortTown.resolve(PortTown.cachedHeights(new java.util.HashMap<>(), 0, t, b), SEA, c, 6, BERTH);
            assertTrue(b.used <= PortTown.MAX_SAMPLES, "used " + b.used);
        }
    }

    /** gen11 1557,194 (porttown-river-wide 2026-12-18): the biome-only coarse site of a river cell lay in the water by heights and faced along the channel, so
     *  the one-direction fine search slid along water and found no pad. The wide search takes any land pad of the cell facing the river from any side. */
    @Test void riverCellWithAWetParallelCoarseSiteStillFindsABank() {
        IntBinaryOperator t = bank(3, z -> true);
        PortTownSite.Cand coarse = new PortTownSite.Cand(20, 0, 0, 16, 0, 0, true);   // x 20 is river water; dir 0 (+z) runs along the channel
        var fine = PortTown.resolve(PortTown.cachedHeights(new java.util.HashMap<>(), 0, t, new PortTown.Budget(PortTown.MAX_SAMPLES_WIDE)), SEA, coarse, 6, BERTH);
        assertTrue(fine.isEmpty(), "the one-direction search has nothing to slide along");
        var wide = PortTown.resolve(PortTown.cachedHeights(new java.util.HashMap<>(), 0, t, new PortTown.Budget(PortTown.MAX_SAMPLES_WIDE)), SEA, coarse, 6, BERTH, true, 20, 0, 64);
        assertTrue(wide.isPresent());
        assertTrue(wide.get().cand().river(), "keeps the river flag, so riverBody and the quay rules apply");
        assertFalse(wide.get().cand().shelf());
        int x = wide.get().cand().x(), d = wide.get().cand().dir();
        assertTrue((x < 0 && d == 3) || (x >= 60 && d == 1), "a bank pad facing across the channel, got x " + x + " dir " + d);
    }

    @Test void wideRiverSearchStillNeedsABody() {
        IntBinaryOperator pondBank = (x, z) -> Math.abs(z) > 30 ? SEA + 2 : bank(3, q -> true).applyAsInt(x, z);
        PortTownSite.Cand coarse = new PortTownSite.Cand(20, 0, 0, 16, 0, 0, true);
        assertTrue(PortTown.resolve(PortTown.cachedHeights(new java.util.HashMap<>(), 0, pondBank, new PortTown.Budget(PortTown.MAX_SAMPLES_WIDE)), SEA, coarse, 6, BERTH, true, 20, 0, 64).isEmpty());
    }

    @Test void riverBerthMayShelveNextToTheQuay() {
        // rows 8..11 (next to the quay) 2 deep, rows 12..15 4 deep: passes for a river, fails for the sea
        IntBinaryOperator shelf = (x, z) -> z < 12 ? SEA - 2 : SEA - 4;
        assertTrue(PortTownSite.berthDeep(shelf, SEA, 2, 8, 11, 8, PortTownSite.RIVER_SHALLOW_ROWS));
        assertFalse(PortTownSite.berthDeep(shelf, SEA, 2, 8, 11, 8));
        assertFalse(PortTownSite.berthDeep((x, z) -> z < 12 ? SEA - 1 : SEA - 4, SEA, 2, 8, 11, 8, PortTownSite.RIVER_SHALLOW_ROWS), "1 deep is not water enough");
        assertFalse(PortTownSite.berthDeep((x, z) -> SEA - 3, SEA, 2, 8, 11, 8, PortTownSite.RIVER_SHALLOW_ROWS), "the far rows still need 4");
    }

    /** MM-D556 Q272 A: a natural beach that shelves (1 block per 2 out from a 1-deep edge) down to a deep sea. */
    static final IntBinaryOperator BEACH = (x, z) -> x < 0 ? SEA + 2 : Math.max(40, SEA - 2 - x / 2);

    @Test void shelvingBeachFailsTheOldSeaRulesButPassesTheShelfRules() {
        PortTownSite.Cand coarse = new PortTownSite.Cand(-24, 0, 3, 24, 0, 0);
        PortTown.Budget b = new PortTown.Budget();
        assertTrue(PortTown.resolve(PortTown.cachedHeights(new java.util.HashMap<>(), 0, BEACH, b), SEA, coarse, 6, BERTH).isEmpty(),
                "0.7.3: water 4 deep 3 past the shoreline");
        PortTown.Budget w = new PortTown.Budget(PortTown.MAX_SAMPLES_WIDE);
        var s = PortTown.resolve(PortTown.cachedHeights(new java.util.HashMap<>(), 0, BEACH, w), SEA, coarse, 6, BERTH, true, -40, 0, 64);
        assertTrue(s.isPresent(), "shelf rules: probed from 8 past the shoreline, first 4 berth rows 2 deep");
        assertTrue(s.get().cand().shelf());
        assertEquals(3, s.get().cand().dir(), "faces the sea (+x)");
        assertTrue(w.used <= PortTown.MAX_SAMPLES_WIDE, "used " + w.used);
    }

    @Test void wideSearchFindsTheCoastAwayFromTheCoarsePoint() {
        // the coarse (biome) point is 60 blocks inland on a hill; the cell's grid still holds a coast point
        IntBinaryOperator t = (x, z) -> x < -50 ? SEA + 30 : BEACH.applyAsInt(x, z);
        PortTownSite.Cand coarse = new PortTownSite.Cand(-60, 0, 3, 60, 0, 0);
        assertNull(PortTownSite.fine(t, SEA, new PortTownSite.Cand(-60, 0, 3, 60, 0, 0, false, true), 6), "the 5 points round the coarse site are all hill");
        var s = PortTown.resolve(PortTown.cachedHeights(new java.util.HashMap<>(), 0, t, new PortTown.Budget(PortTown.MAX_SAMPLES_WIDE)), SEA, coarse, 6, BERTH, true, -40, 0, 64);
        assertTrue(s.isPresent());
        assertTrue(s.get().cand().x() > -50);
    }

    @Test void shelfStillNeedsTheOpenSeaBehind() {
        IntBinaryOperator lagoon = (x, z) -> x >= 40 ? SEA + 2 : BEACH.applyAsInt(x, z);   // a 40-wide lagoon, land beyond
        var s = PortTown.resolve(PortTown.cachedHeights(new java.util.HashMap<>(), 0, lagoon, new PortTown.Budget(PortTown.MAX_SAMPLES_WIDE)), SEA,
                new PortTownSite.Cand(-24, 0, 3, 24, 0, 0), 6, BERTH, true, -40, 0, 64);
        assertTrue(s.isEmpty());
    }

    @Test void noTreeWithinFiveOfAStreetCell() {
        int[] cells = {100, 64, 200, 101, 64, 200};
        assertTrue(TownTreeShield.near(cells, 105, 204, 5));
        assertTrue(TownTreeShield.near(cells, 96, 195, 5));
        assertFalse(TownTreeShield.near(cells, 107, 200, 5));
        assertFalse(TownTreeShield.near(cells, 100, 206, 5));
    }
}
