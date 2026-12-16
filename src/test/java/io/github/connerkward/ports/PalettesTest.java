package io.github.connerkward.ports;

import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/** The shared style table as the ports jar ships it: every style loads, every block a style can place exists, the lookup order holds. */
class PalettesTest {
    @BeforeAll
    static void boot() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void everyStyleResolvesAndEveryPlacedBlockExists() {
        List<String> styles = Palettes.allStyles();
        assertEquals(22, styles.size(), styles.toString());
        for (String s : styles) {
            assertEquals(s, Palettes.known(s), s);
            Map<String, String> roles = Palettes.roles(s);
            for (String role : Palettes.BASE_ROLES.values()) {
                String id = roles.get(role);
                assertNotNull(id, s + " lacks role " + role);
                assertTrue(BuiltInRegistries.BLOCK.containsKey(ResourceLocation.withDefaultNamespace(id)), s + "." + role + " = " + id + " is not a block");
            }
            for (String role : List.of("stone_stairs", "wall", "stone_aged", "stone", "log", "path")) {
                assertTrue(BuiltInRegistries.BLOCK.containsKey(ResourceLocation.withDefaultNamespace(roles.get(role))), s + "." + role);
            }
            Map<Block, Block> map = Palettes.blockMap(s);
            assertEquals(Palettes.BASE_ROLES.size(), map.size());
            for (Block to : map.values()) assertNotSame(Blocks.AIR, to, s);
        }
    }

    @Test
    void indexTargetsAreRealStyles() {
        Set<String> all = Set.copyOf(Palettes.allStyles());
        for (String[] c : new String[][]{{"ctov:large/village_beach", null}, {"minecraft:village_desert", null}, {"suzhou:suzhou", null}})
            assertTrue(all.contains(Palettes.styleId(c[0], List.of(), null, Set.of())), c[0]);
    }

    @Test
    void structureThenPoolsThenBiome() {
        assertEquals("ctov_beach", Palettes.styleId("ctov:large/village_beach", List.of(), "minecraft:plains", Set.of()));
        assertEquals("ctov_swamp", Palettes.styleId("mystery:village", List.of("SinglePoolElement[Left[ctov:village/swamp/houses/x]]"), "minecraft:desert", Set.of()));
        assertEquals("desert", Palettes.styleId("minecraft:village_desert", List.of(), "minecraft:plains", Set.of()));
        assertEquals("desert", Palettes.styleId("mystery:village", List.of(), "minecraft:desert", Set.of()));
        assertEquals("ctov_desert", Palettes.styleId("mystery:village", List.of(), "minecraft:desert", Set.of("ctov")));
        assertEquals("plains", Palettes.styleId(null, null, null, Set.of()));
        assertEquals("taiga", Palettes.known("swamp"), "old saved swamp ids");
    }

    @Test
    void desertDockLosesBirchBrickAndOak() {
        Map<Block, Block> m = Palettes.blockMap("desert");
        assertEquals(Blocks.JUNGLE_FENCE, m.get(Blocks.OAK_FENCE));
        assertEquals(Blocks.SMOOTH_SANDSTONE_STAIRS, m.get(Blocks.SPRUCE_STAIRS));
        assertEquals(Blocks.SMOOTH_SANDSTONE, m.get(Blocks.SPRUCE_PLANKS), "roof block follows the roof role");
        BlockState st = PaletteSwapProcessor.swap(m, Blocks.SPRUCE_STAIRS.defaultBlockState().setValue(net.minecraft.world.level.block.StairBlock.FACING, net.minecraft.core.Direction.EAST));
        assertEquals(Blocks.SMOOTH_SANDSTONE_STAIRS, st.getBlock());
        assertEquals(net.minecraft.core.Direction.EAST, st.getValue(net.minecraft.world.level.block.StairBlock.FACING), "properties carry over");
        assertSame(Blocks.WATER, PaletteSwapProcessor.swap(m, Blocks.WATER.defaultBlockState()).getBlock());
    }
}
