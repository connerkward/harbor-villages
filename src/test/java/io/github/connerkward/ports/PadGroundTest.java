package io.github.connerkward.ports;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PadGroundTest {
    @Test
    void apronStepsOneBlockPerRingUp() {
        assertEquals(65, PadGround.apronTarget(64, 68, 1));
        assertEquals(66, PadGround.apronTarget(64, 68, 2));
        assertEquals(67, PadGround.apronTarget(64, 68, 3));
        assertEquals(68, PadGround.apronTarget(64, 68, 4));
    }

    @Test
    void apronStepsDownAndNeverOvershoots() {
        assertEquals(63, PadGround.apronTarget(64, 62, 1));
        assertEquals(62, PadGround.apronTarget(64, 62, 2));
        assertEquals(62, PadGround.apronTarget(64, 62, 3));
        assertEquals(64, PadGround.apronTarget(64, 64, 2));
    }

    @Test
    void ringCountIsTwoToFour() {
        assertEquals(2, PadGround.rings(64, 64));
        assertEquals(3, PadGround.rings(64, 67));
        assertEquals(4, PadGround.rings(64, 80));
        assertEquals(4, PadGround.rings(64, 40));
    }

    @Test
    void groundMatchesTheBiome() {
        assertEquals("minecraft:sand", PadGround.forBiome("desert").cap());
        assertEquals("minecraft:sand", PadGround.forBiome("beach").cap());
        assertEquals("minecraft:red_sand", PadGround.forBiome("badlands").cap());
        assertEquals("minecraft:snow_block", PadGround.forBiome("snowy_plains").cap());
        assertEquals("minecraft:stone", PadGround.forBiome("stony_shore").cap());
        assertEquals("minecraft:grass_block", PadGround.forBiome("plains").cap());
        assertEquals("minecraft:dirt", PadGround.forBiome("plains").fill());
    }
}
