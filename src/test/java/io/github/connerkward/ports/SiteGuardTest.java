package io.github.connerkward.ports;

import net.minecraft.world.level.levelgen.structure.BoundingBox;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SiteGuardTest {
    @Test
    void roadMaskCountsColumnsInARectangle() {
        SiteGuard.RoadMask m = new SiteGuard.RoadMask(100, 200, 50, 50);
        for (int x = 100; x < 150; x++) m.set(x, 220);   // an east-west road
        m.build();
        assertEquals(50, m.count());
        assertEquals(0, m.in(100, 200, 149, 219));
        assertEquals(1, m.in(110, 220, 110, 220));
        assertEquals(11, m.in(110, 215, 120, 225));
        assertEquals(50, m.in(0, 0, 1000, 1000), "clipped to the mask");
        assertEquals(0, m.in(0, 0, 50, 50), "outside the mask");
    }

    @Test
    void clearRemovesAVillagePiecesColumns() {
        SiteGuard.RoadMask m = new SiteGuard.RoadMask(0, 0, 40, 40);
        for (int x = 0; x < 40; x++) m.set(x, 10);
        m.clear(new BoundingBox(10, 60, 5, 19, 70, 15));
        m.build();
        assertEquals(30, m.count());
        assertEquals(0, m.in(10, 10, 19, 10));
    }

    @Test
    void gapIsChebyshevBetweenRectAndBoxes() {
        List<BoundingBox> v = List.of(new BoundingBox(100, 60, 100, 120, 70, 120));
        assertEquals(0, SiteGuard.gap(v, 110, 110, 112, 112));
        assertEquals(0, SiteGuard.gap(v, 121, 100, 125, 100) - 1);
        assertEquals(30, SiteGuard.gap(v, 150, 90, 160, 95));
        assertEquals(Integer.MAX_VALUE, SiteGuard.gap(List.of(), 0, 0, 1, 1));
    }

    @Test
    void nearVillageFactorFallsFromOneToSeventyPercent() {
        assertEquals(1.0, SiteGuard.nearVillage(0, 48), 1e-9);
        assertEquals(0.7, SiteGuard.nearVillage(48, 48), 1e-9);
        assertEquals(0.7, SiteGuard.nearVillage(500, 48), 1e-9);
        assertEquals(1.0, SiteGuard.nearVillage(Integer.MAX_VALUE, 48), 1e-9, "no village pieces known: no preference");
    }

    @Test
    void nearCoreFactorIsFlatWithinSixteenThenFallsToHalfAndABit() {
        assertEquals(1.0, SiteGuard.nearCore(0, 48), 1e-9);
        assertEquals(1.0, SiteGuard.nearCore(16, 48), 1e-9);
        assertEquals(0.775, SiteGuard.nearCore(32, 48), 1e-9);
        assertEquals(SiteGuard.INTEGRATE_FLOOR, SiteGuard.nearCore(48, 48), 1e-9);
        assertEquals(SiteGuard.INTEGRATE_FLOOR, SiteGuard.nearCore(500, 48), 1e-9);
        assertEquals(1.0, SiteGuard.nearCore(Integer.MAX_VALUE, 48), 1e-9);
        assertTrue(SiteGuard.nearCore(20, 48) > SiteGuard.nearCore(40, 48), "closer scores higher");
    }
}
