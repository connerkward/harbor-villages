package io.github.connerkward.ports;

import net.minecraft.world.level.levelgen.structure.StructurePiece;

import java.util.List;

/**
 * Read-only road hooks for caravan-roads (it reads them by reflection; the signatures are the contract, same as canal-towns'
 * {@code TownRoads}): the port town's streets and its gate. Both take any {@link StructurePiece}, return empty for pieces that are not
 * a port town street, and read only the piece's saved data (safe on a planner thread).
 */
public final class TownRoads {
    private TownRoads() {}

    /** Every street column of a port town street piece as {@code {x0, z0, x1, z1, ...}} (quay lane, main street, side streets). */
    public static int[] walkColumns(StructurePiece p) {
        if (!(p instanceof PortTown.TownPiece t) || t.kind != PortTown.TownPiece.STREET) return new int[0];
        return columns(t.cells);
    }

    /**
     * The gate of a port town: the inland end of its main street (the spine), {@code {x, z, outX, outZ, halfWidth, floorY}}: (x, z) the
     * middle cell of the end row, (outX, outZ) the unit step inland, 1 half width (the street is 3 wide), floorY the path block's y.
     * Empty for any other piece.
     */
    public static List<int[]> gates(StructurePiece p) {
        if (!(p instanceof PortTown.TownPiece t) || t.kind != PortTown.TownPiece.STREET || !t.spine) return List.of();
        int[] g = spineGate(t.cells);
        return g == null ? List.of() : List.of(g);
    }

    static int[] columns(int[] cells) {
        int[] out = new int[cells.length / 3 * 2];
        for (int i = 0; i + 2 < cells.length; i += 3) { out[i / 3 * 2] = cells[i]; out[i / 3 * 2 + 1] = cells[i + 2]; }
        return out;
    }

    /** Rows of 3 cells (x - 1, x, x + 1 across the street), first row at the square, last at the inland end. */
    static int[] spineGate(int[] cells) {
        int rows = cells.length / 9;
        if (rows < 2) return null;
        int a = 1 * 3, b = ((rows - 1) * 3 + 1) * 3;   // centre cell of the first and last row
        int dx = cells[b] - cells[a], dz = cells[b + 2] - cells[a + 2];
        int ox = Math.abs(dx) >= Math.abs(dz) ? Integer.signum(dx) : 0, oz = ox == 0 ? Integer.signum(dz) : 0;
        if (ox == 0 && oz == 0) return null;
        return new int[]{cells[b], cells[b + 2], ox, oz, 1, cells[b + 1]};
    }
}
