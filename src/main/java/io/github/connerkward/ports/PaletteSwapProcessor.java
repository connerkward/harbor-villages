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

    PaletteSwapProcessor(String style) { this.map = Palettes.blockMap(style); }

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
