package io.github.connerkward.ports;

import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.function.IntBinaryOperator;

import static org.junit.jupiter.api.Assertions.*;

/** findSite end to end on synthetic coasts: a straight shore along z=0, land to the north (z<0), sea to the south. */
class HarbourSiteSearchTest {
    static final int SEA = 63;
    static final PortManager.Flags ON = new PortManager.Flags(true, 0.3, 4, true, true, true);
    static final PortManager.Flags OFF = PortManager.Flags.OFF;
    static final PortManager.Flags VILLAGE = new PortManager.Flags(true, 0.3, 4, true, true, true, true, 48);

    /** landTop = y of the highest land block at x,z (z < 0); the sea side (z >= 0) is {@code waterDepth} deep. */
    static PortManager.Snap coast(IntBinaryOperator landTop, int waterDepth) {
        PortManager.Snap s = new PortManager.Snap(-128, -128, 256, 256, SEA, new java.util.ArrayList<>());
        for (int x = -128; x < 128; x++) for (int z = -128; z < 128; z++) {
            int i = s.idx(x, z);
            if (z < 0) { s.ws[i] = landTop.applyAsInt(x, z) + 1; s.of[i] = s.ws[i]; }
            else { s.ws[i] = SEA; s.of[i] = SEA - waterDepth; s.water.set(i); }
        }
        return s;
    }

    static PortManager.Plan search(PortManager.Snap snap, String structure, PortManager.Flags f, int[] why) {
        BlockPos quay = new BlockPos(0, SEA - 1, 0);
        var pending = new PortSavedData.Pending(quay, 0, structure, quay);
        return PortManager.findSite(pending, new BlockPos(0, SEA + 2, -30), new BlockPos(0, SEA - 1, 60), List.of(quay), snap, why, f);
    }

    static int[] why() { return new int[PortManager.WHY_N]; }

    @Test
    void flatCoastGetsAHighScoringPort() {
        int[] why = why();
        PortManager.Plan p = search(coast((x, z) -> SEA + 1, 8), "port_t2_plains", ON, why);
        assertNotNull(p);
        assertTrue(p.score() > 0.7, "flat coast, deep water: " + p.why());
        assertTrue(why[10] > 100, "many lattice points were scored: " + why[10]);
        assertTrue(why[11] <= 4, "only the best few distinct sites are checked: " + why[11]);
    }

    @Test
    void scoringPrefersFlatGroundOverTheNearestHill() {
        // a hill (6 above sea) fills x -30..30 around the quay; flat ground lies beyond it
        IntBinaryOperator terrain = (x, z) -> Math.abs(x) <= 30 ? SEA + 6 : SEA + 1;
        PortManager.Plan scored = search(coast(terrain, 8), "port_t2_plains", ON, why());
        PortManager.Plan old = search(coast(terrain, 8), "port_t2_plains", OFF, why());
        assertNotNull(scored);
        assertNotNull(old);
        assertTrue(scored.score() > old.score() + 0.2, "scored " + scored.why() + " vs old " + old.why());
    }

    @Test
    void siteUnderTheMinimumIsRejectedOnlyWhenScoring() {
        IntBinaryOperator highRidge = (x, z) -> SEA + 8;   // every landing is 8 above the sea
        int[] why = why();
        assertNull(search(coast(highRidge, 8), "port_t2_plains", ON, why));
        assertTrue(why[7] > 0, "counted as scored under the minimum");
        assertNotNull(search(coast(highRidge, 8), "port_t2_plains", OFF, why()), "the older rule still builds there");
    }

    @Test
    void slopedBasinAcceptsAShallowBerthOnlyWhenOn() {
        PortManager.Snap shallow = coast((x, z) -> SEA + 1, 1);   // T1 needs 2 deep; 1 short is diggable
        PortManager.Plan on = search(shallow, "port_t1_plains", ON, why());
        assertNotNull(on);
        assertTrue(on.why().contains("dig"), on.why());
        assertNull(search(shallow, "port_t1_plains", OFF, why()));
    }

    @Test
    void tooShallowToDigIsStillRejected() {
        PortManager.Snap puddle = coast((x, z) -> SEA + 1, 1);   // T3 needs 5 deep: 4 short is over the dig limit
        PortManager.Plan p = search(puddle, "port_t3_plains", ON, why());
        assertNotNull(p, "the swap rung: a smaller tier whose berth is within the dig limit");
        assertNotEquals("port_t3_plains", p.id());
        assertNull(search(coast((x, z) -> SEA + 1, 0), "port_t1_plains", ON, why()), "no water at all: nothing to dig");
    }

    @Test
    void landlockedWaterIsNeverDug() {
        PortManager.Snap dry = coast((x, z) -> SEA + 1, 8);
        dry.water.clear();   // no sea at all
        assertNull(search(dry, "port_t2_plains", ON, why()));
    }

    @Test
    void aRoadAcrossTheShoreRejectsEverySiteOnlyWhenVillageBound() {
        PortManager.Snap snap = coast((x, z) -> SEA + 1, 8);
        snap.roads = new SiteGuard.RoadMask(-128, -128, 256, 256);
        for (int x = -128; x < 128; x++) for (int z = -6; z <= -4; z++) snap.roads.set(x, z);   // a causeway along the whole shore
        snap.roads.build();
        int[] why = why();
        assertNull(search(snap, "port_t2_plains", VILLAGE, why));
        assertTrue(why[12] > 0, "road rejections counted: " + why[12]);
        assertNotNull(search(snap, "port_t2_plains", ON, why()), "villageBound off: the road is ignored (0.3.10 behaviour)");
    }

    @Test
    void aSiteTooFarFromTheVillageIsAnOrphanAndRejected() {
        PortManager.Snap snap = coast((x, z) -> SEA + 1, 8);
        snap.village = List.of(new net.minecraft.world.level.levelgen.structure.BoundingBox(90, SEA, -120, 120, SEA + 8, -100));   // 90+ blocks east, inland
        int[] why = why();
        assertNull(search(snap, "port_t2_plains", VILLAGE, why));
        assertTrue(why[13] > 0, "orphan rejections counted: " + why[13]);
    }

    @Test
    void aSiteBesideTheVillageIsAccepted() {
        PortManager.Snap snap = coast((x, z) -> SEA + 1, 8);
        snap.village = List.of(new net.minecraft.world.level.levelgen.structure.BoundingBox(-20, SEA, -40, 20, SEA + 8, -12));
        int[] why = why();
        PortManager.Plan p = search(snap, "port_t2_plains", VILLAGE, why);
        assertNotNull(p, "village next to the shore: " + why[13] + " orphan rejections");
    }

    @Test
    void aVillageStreetAcrossTheWaterIsNotAConnectedPort() {
        PortManager.Snap snap = coast((x, z) -> SEA + 1, 8);
        var box = new net.minecraft.world.level.levelgen.structure.BoundingBox(-20, SEA, 40, 20, SEA + 1, 44);   // a street out on the sea
        snap.village = List.of(box);
        snap.streets = List.of(box);
        int[] why = why();
        assertNull(search(snap, "port_t2_plains", VILLAGE, why));
        assertTrue(why[14] > 0 || why[13] > 0, "no route / too far counted: " + why[14] + "/" + why[13]);
    }

    @Test
    void aVillageStreetOnTheShoreIsConnected() {
        PortManager.Snap snap = coast((x, z) -> SEA + 1, 8);
        var box = new net.minecraft.world.level.levelgen.structure.BoundingBox(-20, SEA, -40, 20, SEA + 1, -30);
        snap.village = List.of(box);
        snap.streets = List.of(box);
        int[] why = why();
        assertNotNull(search(snap, "port_t2_plains", VILLAGE, why), "street " + why[14] + " unreachable, " + why[13] + " too far");
    }
}
