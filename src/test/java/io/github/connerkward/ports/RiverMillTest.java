package io.github.connerkward.ports;

import net.minecraft.world.level.levelgen.structure.BoundingBox;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** RiverMill.find on a synthetic snapshot: a straight river along x (top water block y62), grass banks (top block y63), a village on the south bank. */
class RiverMillTest {
    static final BoundingBox VILLAGE = new BoundingBox(60, 55, 120, 140, 75, 170);
    static final List<BoundingBox> STREETS = List.of(new BoundingBox(60, 60, 118, 140, 64, 120));
    static final List<BoundingBox> HOUSES = List.of(new BoundingBox(70, 60, 130, 76, 70, 136));

    /** River z in [riverZ, riverZ + width), 3 deep; everything else dry grass; river biome bit only where asked. */
    static RiverMill.Snap snap(int riverZ, int width, boolean riverBiome) {
        RiverMill.Snap s = new RiverMill.Snap(0, 0, 200, 220);
        for (int z = 0; z < 220; z++)
            for (int x = 0; x < 200; x++) {
                int i = s.idx(x, z);
                boolean wet = z >= riverZ && z < riverZ + width;
                s.ws[i] = wet ? 63 : 64;          // top block y62 water / y63 grass
                s.of[i] = wet ? 60 : 64;          // river bed top block y59
                if (wet) { s.water.set(i); if (riverBiome) s.river.set(i); }
            }
        return s;
    }

    static RiverMill.Cand run(RiverMill.Snap s, int[] why) {
        RiverMill.Job j = new RiverMill.Job(1L, VILLAGE, VILLAGE.getCenter(), "plains");
        return RiverMill.find(j, s, HOUSES, STREETS, List.of(), why, new int[1], 40);
    }

    @Test
    void wideRiverBesideAVillageGetsAMillOnTheBank() {
        int[] why = new int[8];
        RiverMill.Cand c = run(snap(90, 10, true), why);
        assertNotNull(c, java.util.Arrays.toString(why));
        assertEquals(62, c.surface());
        assertEquals(62 - RiverMill.G, c.origin().getY(), "floor level = the river's top water block");
        assertFalse(c.path().isEmpty());
    }

    @Test
    void lakeOrSeaWaterIsNotARiver() {
        assertNull(run(snap(90, 10, false), new int[8]), "no river biome bits: no wheel spot");
    }

    @Test
    void aNarrowRiverStillGetsAMillBecauseTheLeatNeverEntersTheWater() {
        int[] why = new int[8];
        RiverMill.Cand c = run(snap(90, 4, true), why);
        assertNotNull(c, java.util.Arrays.toString(why));
    }

    @Test
    void aShallowRiverCannotFeedTheLeat() {
        RiverMill.Snap s = snap(90, 10, true);
        for (int i = 0; i < s.of.length; i++) if (s.water.get(i)) s.of[i] = 62;     // 1 deep
        assertNull(run(s, new int[8]));
    }

    @Test
    void riverFarFromTheVillageGetsNoMill() {
        int[] why = new int[8];
        assertNull(run(snap(10, 10, true), why), java.util.Arrays.toString(why));
        assertTrue(why[3] > 0, java.util.Arrays.toString(why));
    }

    /** River z in [z0, z0 + width), 2 deep (top block y62, bed y60), along the whole x axis; grass elsewhere. */
    static RiverMill.Snap creek(int z0, int width) {
        RiverMill.Snap s = new RiverMill.Snap(0, 0, 200, 220);
        for (int z = 0; z < 220; z++)
            for (int x = 0; x < 200; x++) {
                int i = s.idx(x, z);
                boolean wet = z >= z0 && z < z0 + width;
                s.ws[i] = wet ? 63 : 64; s.of[i] = wet ? 61 : 64;
                if (wet) { s.water.set(i); s.river.set(i); }
            }
        return s;
    }

    /** The mill with its wheel on river row wz (house south of it, rotation NONE): the house box z wz+1.. fills the river columns it covers. */
    static ChannelGuard.Verdict mill(RiverMill.Snap s, int wz) {
        return RiverMill.passability(s, net.minecraft.world.level.block.Rotation.NONE, net.minecraft.world.level.block.Mirror.NONE,
                new net.minecraft.core.BlockPos(100 - RiverMill.CX, 62 - RiverMill.G, wz - 1), 62);
    }

    /** Conner MM-D592: a river mill may fill water only while the river stays passable for the boats its size carries (T1 rowboat: 3 wide, 1 deep). */
    @Test
    void aMillThatNarrowsARowboatRiverBelowItsLaneBlocks() {
        // 4 wide river z100..103, wheel on row 101: the house fills 102 and 103, leaving 2 rows (< the 3 wide lane)
        ChannelGuard.Verdict v = mill(creek(100, 4), 101);
        assertTrue(v.blocks(), v.why());
    }

    @Test
    void aMillThatLeavesTheLaneStays() {
        // 7 wide river z100..106, wheel on row 103: the house fills 104..106, leaving 4 rows
        ChannelGuard.Verdict v = mill(creek(100, 7), 103);
        assertFalse(v.blocks(), v.why());
    }

    @Test
    void aMillStandingOnlyOnTheBankNeverBlocks() {
        assertFalse(mill(creek(100, 4), 103).blocks());
    }

    /** 1552 175 in the gen12 world: a port town 15 blocks off, the brick village 30. */
    @org.junit.jupiter.api.Test
    void aMillBetweenAPortTownAndAVillageLooksLikeTheVillage() {
        org.junit.jupiter.api.Assertions.assertTrue(RiverMill.standsOut("tradewind_harbor_villages:port_town", 15) > RiverMill.standsOut("ctov:medium/village_plains_fortified", 30));
        org.junit.jupiter.api.Assertions.assertTrue(RiverMill.standsOut("tradewind_harbor_villages:port_town", 5) < RiverMill.standsOut("minecraft:village_plains", 90));
    }
}
