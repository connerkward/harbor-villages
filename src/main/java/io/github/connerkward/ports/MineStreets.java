// Conner Ward via Sonnet 5.5 2026
package io.github.connerkward.ports;

import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.StructurePiece;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Street boxes of a mining town (MM-D617). Its pieces are chunk slices of one planned blob, not jigsaw pieces named "street", so the
 * name match in {@link PortManager#villageInfo} finds none; cliff-villages publishes the street columns of every piece through
 * {@code TownRoads.walkColumns} (the contract caravan-roads reads, no cliff type in the signature), read here by reflection so ports needs no cliff jar.
 */
final class MineStreets {
    private MineStreets() {}

    private static volatile boolean resolved;
    private static Method walk, abandoned;

    private static Method walk() {
        if (!resolved) {
            synchronized (MineStreets.class) {
                if (!resolved) {
                    try { walk = Class.forName("io.github.connerkward.cliffvillages.TownRoads").getMethod("walkColumns", StructurePiece.class); }
                    catch (ReflectiveOperationException | LinkageError e) { walk = null; }   // cliff-villages not installed (or older than 1.2.0)
                    try { abandoned = Class.forName("io.github.connerkward.cliffvillages.TownRoads").getMethod("abandoned", StructurePiece.class); }
                    catch (ReflectiveOperationException | LinkageError e) { abandoned = null; }   // older than 1.4.13: every mine reads as working
                    resolved = true;
                }
            }
        }
        return walk;
    }

    /** A played-out mining town (cliff-villages 1.4.13+): its port is the weathered one and it gets no mill. */
    static boolean abandoned(net.minecraft.world.level.levelgen.structure.StructureStart ss) {
        walk();
        if (abandoned == null) return false;
        try {
            for (StructurePiece pc : ss.getPieces()) if ((boolean) abandoned.invoke(null, pc)) return true;
        } catch (ReflectiveOperationException | RuntimeException e) { return false; }
        return false;
    }

    /** One box per run of street columns along x (same z) in this piece, at the piece's height range; empty for any other piece. */
    static List<BoundingBox> streets(StructurePiece pc) {
        Method m = walk();
        if (m == null) return List.of();
        int[] cols;
        try { cols = (int[]) m.invoke(null, pc); } catch (ReflectiveOperationException | RuntimeException e) { return List.of(); }
        return runs(cols, pc.getBoundingBox().minY(), pc.getBoundingBox().maxY());
    }

    /** {@code x, z} pairs (may repeat, any order) to boxes: maximal x-runs per z. Pure. */
    static List<BoundingBox> runs(int[] cols, int y0, int y1) {
        int n = cols.length / 2;
        long[] k = new long[n];
        for (int i = 0; i < n; i++) k[i] = ((long) cols[2 * i + 1] << 32) | ((cols[2 * i] ^ 0x80000000) & 0xffffffffL);   // z major, x minor (sign bit flipped: negative x sorts first)
        Arrays.sort(k);
        List<BoundingBox> out = new ArrayList<>();
        int i = 0;
        while (i < n) {
            int z = (int) (k[i] >> 32), x0 = (int) k[i] ^ 0x80000000, x1 = x0;
            int j = i + 1;
            while (j < n && (int) (k[j] >> 32) == z && ((int) k[j] ^ 0x80000000) <= x1 + 1) { x1 = Math.max(x1, (int) k[j] ^ 0x80000000); j++; }
            out.add(new BoundingBox(x0, y0, z, x1, y1, z));
            i = j;
        }
        return out;
    }
}
