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
        assertEquals(23, styles.size(), styles.toString());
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

    @Test
    void fortifiedPlainsRoofsAreBrickInsideASpruceRim() {
        assertEquals("ctov_plains_fortified", Palettes.styleId("ctov:medium/village_plains_fortified", List.of(), null, Set.of()));
        assertEquals("ctov_plains", Palettes.styleId("ctov:medium/village_plains", List.of(), null, Set.of()));
        assertEquals(Blocks.BRICK_STAIRS, Palettes.roofField("ctov_plains_fortified"));
        assertEquals(Blocks.SPRUCE_STAIRS, Palettes.blockMap("ctov_plains_fortified").get(Blocks.SPRUCE_STAIRS), "the rim");
        for (String s : Palettes.allStyles()) if (!s.equals("ctov_plains_fortified")) assertNull(Palettes.roofField(s), s + " must not get a brick roof");
        // a gable roof 7 x 5, ridge along x at z 2
        Set<net.minecraft.core.BlockPos> stairs = new java.util.HashSet<>(), roof = new java.util.HashSet<>();
        for (int x = 0; x < 7; x++) for (int z = 0; z < 5; z++) { var p = new net.minecraft.core.BlockPos(x, 2 - Math.abs(z - 2), z); roof.add(p); if (z != 2) stairs.add(p); }
        Set<net.minecraft.core.BlockPos> in = PaletteSwapProcessor.inside(stairs, roof);
        assertEquals(10, in.size(), "5 x 3 inside the rim, less the ridge");
        for (var p : in) assertTrue(p.getX() > 0 && p.getX() < 6 && p.getZ() > 0 && p.getZ() < 4, p.toString());
    }

    /** The shipped processor over the shipped buildings: each pitched roof gets a brick field that keeps a spruce rim, and no other block changes. The harbourmaster's flat watchtower cap has no roof stairs and stays wood. */
    @Test
    void harbourBuildingsBesideFortifiedPlainsGetBrickRoofs() throws Exception {
        var out = java.nio.file.Files.createDirectories(java.nio.file.Path.of("build", "brick-roofs"));
        for (String id : List.of("fish_market", "net_loft", "warehouse", "tavern", "chandlery", "customs_house", "boathouse", "cottage", "house_tall", "house_wide")) {
            net.minecraft.nbt.CompoundTag t;
            try (var in = PalettesTest.class.getResourceAsStream("/data/tradewind_harbor_villages/structure/harbour/" + id + ".nbt")) {
                t = net.minecraft.nbt.NbtIo.readCompressed(in, net.minecraft.nbt.NbtAccounter.unlimitedHeap());
            }
            var pal = t.getList("palette", 10);
            var proc = new PaletteSwapProcessor("ctov_plains_fortified");
            List<net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate.StructureBlockInfo> in = new java.util.ArrayList<>();
            for (var b : t.getList("blocks", 10)) {
                var c = (net.minecraft.nbt.CompoundTag) b;
                var p = c.getList("pos", 3);
                BlockState st = net.minecraft.nbt.NbtUtils.readBlockState(BuiltInRegistries.BLOCK.asLookup(), pal.getCompound(c.getInt("state")));
                in.add(new net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate.StructureBlockInfo(new net.minecraft.core.BlockPos(p.getInt(0), p.getInt(1), p.getInt(2)), proc.swap(st), null));
            }
            var done = proc.finalizeProcessing(null, null, null, in, in, null);
            assertEquals(in.size(), done.size(), id);
            int brick = 0, rim = 0;
            var pals = new net.minecraft.nbt.ListTag();
            var blocks = new net.minecraft.nbt.ListTag();
            for (int i = 0; i < done.size(); i++) {
                BlockState was = in.get(i).state(), is = done.get(i).state();
                if (is.is(Blocks.BRICK_STAIRS)) { brick++; assertTrue(was.is(Blocks.SPRUCE_STAIRS), id + ": only roof stairs turn to brick"); }
                else { assertSame(was, is, id); if (is.is(Blocks.SPRUCE_STAIRS)) rim++; }
                var e = new net.minecraft.nbt.CompoundTag();
                var pos = new net.minecraft.nbt.ListTag();
                for (int v : new int[]{done.get(i).pos().getX(), done.get(i).pos().getY(), done.get(i).pos().getZ()}) pos.add(net.minecraft.nbt.IntTag.valueOf(v));
                e.put("pos", pos);
                e.putInt("state", i);
                pals.add(net.minecraft.nbt.NbtUtils.writeBlockState(is));
                blocks.add(e);
            }
            System.out.println("brick-roofs " + id + ": brick " + brick + ", spruce " + rim);
            assertTrue(brick > 0 && rim > 0, id + ": brick " + brick + ", rim " + rim);
            t.put("palette", pals);
            t.put("blocks", blocks);
            net.minecraft.nbt.NbtIo.writeCompressed(t, out.resolve(id + ".nbt"));
        }
    }
}
