// Conner Ward via Opus 5.5 2026
package io.github.connerkward.ports;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.IntBinaryOperator;

/** Verbatim copy of the 0.7.22 (HEAD) quay-end algorithm, the reference the MM-406 never-shorten, never-lower test compares against. Do not "fix" it. */
final class OldQuay {
    private OldQuay() {}

    static List<QuayFront.Cell> ends(List<QuayFront.Cell> q, Map<Integer, Integer> laneY, int wallZ, List<int[]> docks, IntBinaryOperator bed, int sea) {
        java.util.Map<Integer, Integer> walled = new java.util.TreeMap<>();
        for (QuayFront.Cell c : q) if (c.kind() == QuayFront.WALL || c.kind() == QuayFront.POST) walled.put(c.x(), c.y());
        int r = wallZ + 1, zc = -1;
        List<QuayFront.Cell> out = new ArrayList<>();
        for (var e : walled.entrySet()) {
            for (int s : new int[]{-1, 1}) {
                int x0 = e.getKey(), y = e.getValue();
                if (walled.containsKey(x0 + s) || QuayFront.inDock(docks, x0 + s, 0)) continue;   // not an end, or the quay meets a dock head
                // run on along the shore until the bank behind the next column is dry (top >= sea - 1 on the lane row), where the taper starts
                int ext = 0;
                if (sea != Integer.MIN_VALUE)
                    for (int k = 0; k <= QuayFront.MAX_EXTEND; k++) { if (bed.applyAsInt(x0 + s * (k + 1), zc) >= sea - 1) { ext = k; break; } }
                List<QuayFront.Cell> end = new ArrayList<>();
                boolean ok = true;
                for (int k = 1; k <= ext && ok; k++) {
                    int x = x0 + s * k;
                    if (QuayFront.inDock(docks, x, 1) || walled.containsKey(x) || y - lowest(bed, x, zc, wallZ) > QuayFront.MAX_FILL) { ok = false; break; }
                    for (int z = zc; z < wallZ; z++) end.add(new QuayFront.Cell(x, z, y, QuayFront.PAVE));
                    end.add(new QuayFront.Cell(x, wallZ, y, QuayFront.WALL));
                    if (sea != Integer.MIN_VALUE) end.addAll(QuayFront.dredge(x, wallZ + 1, bed, sea));
                }
                if (!ok) { out.addAll(end); continue; }
                end.addAll(taper(x0 + s * ext, s, y, wallZ, zc, docks, walled.keySet(), bed, sea));
                out.addAll(end);
            }
        }
        return out;
    }

    static List<QuayFront.Cell> taper(int xc, int s, int y, int wallZ, int zc, List<int[]> docks, java.util.Set<Integer> walled, IntBinaryOperator bed, int sea) {
        List<QuayFront.Cell> out = new ArrayList<>();
        int h = y, wr = wallZ, last = 0, lastWr = wallZ;
        List<QuayFront.Cell> col = new ArrayList<>();
        for (int k = 1; k <= 10; k++) {
            int x = xc + s * k;
            if (QuayFront.inDock(docks, x, 1) || walled.contains(x)) break;
            int shore = wallZ;   // last dry row before the first water row
            for (int z = zc; z <= wallZ; z++) if (bed.applyAsInt(x, z) < sea - 1) { shore = z - 1; break; }
            if (shore < zc) break;   // water right up to the lane row: the quay stops short of it
            wr = Math.max(zc, Math.min(wr, Math.min(shore, wallZ - k / 2)));
            if (y - lowest(bed, x, zc, wr) > QuayFront.MAX_FILL) break;   // foundation only down to the face row: a deep channel beyond it does not stop the taper
            int nat = Math.max(sea - 1, bed.applyAsInt(x, wr));
            if (nat > h) h++; else if (nat < h && k % 2 == 0) h--;   // down every second column
            boolean met = h == nat && k >= 4 || k == 10;
            col.clear();
            for (int z = zc; z <= wr; z++) col.add(new QuayFront.Cell(x, z, h, met ? QuayFront.AGED : QuayFront.PAVE));
            if (bed.applyAsInt(x, wr + 1) < sea - 1) col.set(col.size() - 1, new QuayFront.Cell(x, wr, h, QuayFront.WALL));
            out.addAll(col);
            last = k; lastWr = wr;
            if (met) break;
        }
        if (last == 0) return out;
        // the last 2 columns weather
        for (int i = 0; i < out.size(); i++) {
            QuayFront.Cell c = out.get(i);
            if (Math.abs(c.x() - xc) > last - 2 && c.kind() == QuayFront.PAVE) out.set(i, new QuayFront.Cell(c.x(), c.z(), c.y(), QuayFront.AGED));
        }
        // loose stones on the dry bank past the end
        for (int j = 1; j <= 2; j++) for (int dz = 0; dz <= 1; dz++) {
            int x = xc + s * (last + j), z = lastWr + dz;
            if (z < zc || QuayFront.inDock(docks, x, 1) || walled.contains(x) || Math.floorMod(x * 31 + z * 17, 3) != 0) continue;
            int b = bed.applyAsInt(x, z);
            if (b >= sea - 1) out.add(new QuayFront.Cell(x, z, b, QuayFront.RUBBLE));
        }
        return out;
    }

    private static int lowest(IntBinaryOperator bed, int x, int z0, int z1) {
        int lo = Integer.MAX_VALUE;
        for (int z = z0; z <= z1; z++) lo = Math.min(lo, bed.applyAsInt(x, z));
        return lo;
    }
}
