package io.github.connerkward.ports;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PadBlendTest {
    @Test
    void groundInsideTheBandIsLeftAlone() {
        for (int r = 1; r <= PadBlend.REACH; r++) assertEquals(64 + (r > 1 ? 1 : 0), PadBlend.target(64, 64 + (r > 1 ? 1 : 0), r));
        assertEquals(66, PadBlend.target(64, 66, 3));
    }

    @Test
    void highGroundIsCutBackOneBlockPerRing() {
        assertEquals(65, PadBlend.target(64, 80, 1));
        assertEquals(68, PadBlend.target(64, 80, 4));
    }

    @Test
    void lowGroundIsBuiltUpOneBlockPerRing() {
        assertEquals(63, PadBlend.target(64, 50, 1));
        assertEquals(60, PadBlend.target(64, 50, 4));
    }

    @Test
    void noStepBetweenRingsExceedsOneBlockOnAnyUniformSlope() {
        for (int nat = 30; nat <= 100; nat++)
            for (int r = 1; r < PadBlend.REACH; r++)
                assertTrue(Math.abs(PadBlend.target(64, nat, r + 1) - PadBlend.target(64, nat, r)) <= 1, "nat " + nat + " ring " + r);
    }

    @Test
    void fillMaterialsAreGroundNotStone() {
        assertEquals("minecraft:dirt", PadBlend.fillFor("minecraft:grass_block"));
        assertEquals("minecraft:sand", PadBlend.fillFor("minecraft:sand"));
        assertEquals("minecraft:mud", PadBlend.fillFor("minecraft:mud"));
    }
}
