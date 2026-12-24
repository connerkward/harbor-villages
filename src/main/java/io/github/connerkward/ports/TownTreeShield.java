// Conner Ward via Opus 5.5 2026
package io.github.connerkward.ports;

import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureStart;

/**
 * No tree grows over a port town's streets (walkability fix 2026-12-16): trees are placed at the vegetal-decoration step, after the town's streets
 * were laid, and a fancy oak beside the main street hung its leaves at head height over it, cutting 27 street cells and 2 houses off the quay
 * (river-port2, 1431..1434,1111..1113; the sea port had oak leaves inside a house). A tree whose trunk stands within {@link #MARGIN} blocks of a street
 * cell or a building's box of a port town is not placed.
 */
public final class TownTreeShield {
    private TownTreeShield() {}

    /** Fancy oak branches reach about 4 from the trunk; leaves one more. */
    static final int MARGIN = 5;

    /** Pure: is (x, z) within margin (Chebyshev) of any street cell (world x, y, z triples)? */
    static boolean near(int[] cells, int x, int z, int margin) {
        for (int i = 0; i + 2 < cells.length; i += 3)
            if (Math.abs(cells[i] - x) <= margin && Math.abs(cells[i + 2] - z) <= margin) return true;
        return false;
    }

    /** True when a tree at (x, z) must not be placed. Never throws. */
    public static boolean blocks(net.minecraft.world.level.WorldGenLevel level, int x, int z) {
        return anyPiece(level, x, z, MARGIN, tp -> tp.kind == PortTown.TownPiece.BUILDING || tp.kind == PortTown.TownPiece.STREET && near(tp.cells, x, z, MARGIN));   // a building: anywhere near its box
    }

    /** The magma feature turns floor blocks within 1 of its origin. */
    static final int MAGMA_MARGIN = 2;

    /** Pure: is (x, z) within margin of a column dug for ships (world x, y, z, kind quads of a quay piece)? */
    static boolean overDug(int[] quads, int x, int z, int margin) {
        for (int i = 0; i + 3 < quads.length; i += 4)
            if (quads[i + 3] == QuayFront.DIG && Math.abs(quads[i] - x) <= margin && Math.abs(quads[i + 2] - z) <= margin) return true;
        return false;
    }

    /** True over a harbour bed dug to full depth (MM-556): vanilla scatters magma on sea floors after the structures are built, and on our dug bed its bubble columns came up
     *  along the quay and pull swimmers and boats down (seen at -42,-42). Never throws. */
    public static boolean dugBed(net.minecraft.world.level.WorldGenLevel level, int x, int z) {
        return anyPiece(level, x, z, MAGMA_MARGIN, tp -> tp.kind == PortTown.TownPiece.QUAY && overDug(tp.cells, x, z, MAGMA_MARGIN));
    }

    /** Is there a port town piece whose box, grown by {@code margin}, holds (x, z) and that passes {@code test}? */
    private static boolean anyPiece(net.minecraft.world.level.WorldGenLevel level, int x, int z, int margin, java.util.function.Predicate<PortTown.TownPiece> test) {
        if (!(level instanceof WorldGenRegion region)) return false;
        try {
            ChunkPos centre = region.getCenter();
            java.util.Set<StructureStart> seen = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
            for (int dx = -1; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++) {
                int cx = (x >> 4) + dx, cz = (z >> 4) + dz;
                if (Math.max(Math.abs(cx - centre.x), Math.abs(cz - centre.z)) > 1) continue;
                ChunkAccess ref = region.getChunk(cx, cz, ChunkStatus.STRUCTURE_REFERENCES, false);
                if (ref == null) continue;
                for (var en : ref.getAllReferences().entrySet()) {
                    if (!(en.getKey() instanceof PortTown)) continue;
                    for (long l : en.getValue()) {
                        int sx = ChunkPos.getX(l), sz = ChunkPos.getZ(l);
                        if (Math.max(Math.abs(sx - centre.x), Math.abs(sz - centre.z)) > 8) continue;
                        ChunkAccess sc = region.getChunk(sx, sz, ChunkStatus.STRUCTURE_STARTS, false);
                        StructureStart ss = sc == null ? null : sc.getStartForStructure(en.getKey());
                        if (ss == null || !ss.isValid() || !seen.add(ss)) continue;
                        for (StructurePiece p : ss.getPieces()) {
                            if (!(p instanceof PortTown.TownPiece tp)) continue;
                            var b = p.getBoundingBox();
                            if (x < b.minX() - margin || x > b.maxX() + margin || z < b.minZ() - margin || z > b.maxZ() + margin) continue;
                            if (test.test(tp)) return true;
                        }
                    }
                }
            }
        } catch (RuntimeException e) {
            return false;
        }
        return false;
    }
}
