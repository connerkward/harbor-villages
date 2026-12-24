package io.github.connerkward.ports;

import com.mojang.serialization.MapCodec;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureProcessor;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureProcessorType;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;

import java.util.Map;

/** Swaps the plains base blocks of a port / river mill template for the village style's roles at placement (state properties carry over). Never serialized, so its type is not registered. */
final class PaletteSwapProcessor extends StructureProcessor {
    static final StructureProcessorType<PaletteSwapProcessor> TYPE = () -> MapCodec.unit(() -> new PaletteSwapProcessor("plains"));
    private final Map<Block, Block> map;
    /** What the inside of a roof is laid with when the style has a rim of another block (ctov plains_fortified: brick inside a spruce rim), else null. */
    private final Block field;

    PaletteSwapProcessor(String style) { this.map = Palettes.blockMap(style); this.field = Palettes.roofField(style); }

    /** The roof stairs that lie inside the roof: roof on all four sides, a step up or down included. The others are its rim. */
    static java.util.Set<BlockPos> inside(java.util.Set<BlockPos> stairs, java.util.Set<BlockPos> roof) {
        java.util.Set<BlockPos> out = new java.util.HashSet<>();
        for (BlockPos p : stairs) {
            boolean all = true;
            for (net.minecraft.core.Direction d : net.minecraft.core.Direction.Plane.HORIZONTAL) {
                BlockPos q = p.relative(d);
                if (!roof.contains(q) && !roof.contains(q.above()) && !roof.contains(q.below())) { all = false; break; }
            }
            if (all) out.add(p);
        }
        return out;
    }

    @Override
    public java.util.List<StructureTemplate.StructureBlockInfo> finalizeProcessing(net.minecraft.world.level.ServerLevelAccessor level, BlockPos offset, BlockPos pos,
            java.util.List<StructureTemplate.StructureBlockInfo> original, java.util.List<StructureTemplate.StructureBlockInfo> processed, StructurePlaceSettings settings) {
        if (field == null) return processed;
        Block st = map.get(net.minecraft.world.level.block.Blocks.SPRUCE_STAIRS), slab = map.get(net.minecraft.world.level.block.Blocks.SPRUCE_SLAB), full = map.get(net.minecraft.world.level.block.Blocks.SPRUCE_PLANKS);
        java.util.Set<BlockPos> stairs = new java.util.HashSet<>(), roof = new java.util.HashSet<>();
        for (var b : processed) {
            if (b.state().is(st)) stairs.add(b.pos());
            if (b.state().is(st) || b.state().is(slab) || b.state().is(full)) roof.add(b.pos());
        }
        java.util.Set<BlockPos> in = inside(stairs, roof);
        java.util.List<StructureTemplate.StructureBlockInfo> out = new java.util.ArrayList<>(processed.size());
        for (var b : processed) out.add(in.contains(b.pos()) ? new StructureTemplate.StructureBlockInfo(b.pos(), swap(Map.of(b.state().getBlock(), field), b.state()), b.nbt()) : b);
        return out;
    }

    static BlockState swap(Map<Block, Block> map, BlockState old) {
        Block to = map.get(old.getBlock());
        if (to == null || to == old.getBlock()) return old;
        BlockState st = to.defaultBlockState();
        for (Property<?> p : old.getProperties()) st = copy(st, old, p);
        return st;
    }

    private static <T extends Comparable<T>> BlockState copy(BlockState to, BlockState from, Property<T> p) {
        if (!to.hasProperty(p)) return to;
        T v = from.getValue(p);
        return p.getPossibleValues().contains(v) ? to.setValue(p, v) : to;
    }

    BlockState swap(BlockState old) { return swap(map, old); }

    @Override
    public StructureTemplate.StructureBlockInfo processBlock(LevelReader level, BlockPos origin, BlockPos pos,
                                                             StructureTemplate.StructureBlockInfo raw, StructureTemplate.StructureBlockInfo rel,
                                                             StructurePlaceSettings settings) {
        BlockState ns = swap(map, rel.state());
        return ns == rel.state() ? rel : new StructureTemplate.StructureBlockInfo(rel.pos(), ns, rel.nbt());
    }

    @Override
    protected StructureProcessorType<?> getType() { return TYPE; }
}
