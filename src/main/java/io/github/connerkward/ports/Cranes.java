// Conner Ward via Opus 5.6 2026
package io.github.connerkward.ports;

import com.mojang.serialization.MapCodec;
import java.util.List;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureProcessor;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureProcessorType;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;

/**
 * The quay cranes, off by default ({@link PortsConfig#QUAY_CRANES}; Conner 2026-12-23: "for now lets remove the cranes, they interfere with the ships").
 * The templates keep them: while the flag is off this processor leaves their cells out at placement, and {@link #strip} takes them from a river quay's plan.
 */
final class Cranes extends StructureProcessor {
    /** Template-local box, both ends included: mast, jib, bracket, chain and load of one crane; nothing else stands in it. */
    record Box(int x0, int y0, int z0, int x1, int y1, int z1) {
        boolean has(BlockPos p) { return p.getX() >= x0 && p.getX() <= x1 && p.getY() >= y0 && p.getY() <= y1 && p.getZ() >= z0 && p.getZ() <= z1; }
    }

    /** Keyed by the template's file name; read off the shipped .nbt files (CranesTest checks both ways). */
    static final Map<String, List<Box>> BOXES = Map.of(
            "dock_t2", List.of(new Box(13, 4, 13, 17, 10, 13)),
            "dock_t3", List.of(new Box(34, 4, 20, 39, 12, 20), new Box(34, 4, 48, 39, 12, 48)),
            "quay_t2", List.of(new Box(18, 4, 4, 18, 11, 7)),
            "quay_t3", List.of(new Box(5, 4, 4, 5, 11, 7), new Box(30, 4, 4, 30, 11, 7)),
            "port_t2_plains", List.of(new Box(13, 4, 14, 17, 9, 14)),
            "port_t3_plains", List.of(new Box(34, 4, 18, 39, 12, 18), new Box(34, 4, 48, 39, 12, 48)));

    static final StructureProcessorType<Cranes> TYPE = () -> MapCodec.unit(() -> new Cranes(List.of()));
    private final List<Box> boxes;

    private Cranes(List<Box> boxes) { this.boxes = boxes; }

    /** Adds the processor when the flag is off and this template has a crane. */
    static StructurePlaceSettings apply(StructurePlaceSettings ps, String template) {
        List<Box> b = BOXES.get(template);
        return b == null || PortsConfig.QUAY_CRANES.get() ? ps : ps.addProcessor(new Cranes(b));
    }

    static boolean isCrane(String template, BlockPos local) { return BOXES.getOrDefault(template, List.of()).stream().anyMatch(b -> b.has(local)); }

    static void strip(List<RiverQuay.Cell> cells) {
        cells.removeIf(q -> q.kind() == RiverQuay.CRANE_POST || q.kind() == RiverQuay.CRANE_ARM || q.kind() == RiverQuay.CRANE_HOOK);
    }

    @Override
    public StructureTemplate.StructureBlockInfo processBlock(LevelReader level, BlockPos origin, BlockPos pos, StructureTemplate.StructureBlockInfo raw,
                                                             StructureTemplate.StructureBlockInfo rel, StructurePlaceSettings settings) {
        for (Box b : boxes) if (b.has(raw.pos())) return null;
        return rel;
    }

    @Override
    protected StructureProcessorType<?> getType() { return TYPE; }
}
