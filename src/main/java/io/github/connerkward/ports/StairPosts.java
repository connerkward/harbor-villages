// Conner Ward via Opus 5.6 2026
package io.github.connerkward.ports;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiPredicate;

/**
 * A wooden fence post at every stair of a sea dock (MM-D769, Conner 2026-12-23, Q349: "docks should get a post at every stair"), the ones in his own stamped
 * docks included: he posted 2 of the 8 at -42,-42. Planned from everything that will stand there (the dock template, {@link StraightPier}, his stamps, the design
 * rules) and only added: one either side of each run of steps where that spot is free. A spot is not free on a stair, on a ladder's column, on a rope point, or
 * where the row behind it is taken too, which would shut the two-block walk along the water. On a stone bollard the fence stands on top of it. Pure.
 */
final class StairPosts {
    private StairPosts() {}

    /** Steps in the dock template's wall row that no later rule takes out, and its bollards there (template x; dock_t2.nbt, checked by the test). */
    static final int[] TEMPLATE_STAIRS = {9, 10}, TEMPLATE_BOLLARDS = {3, 7, 11};
    static final int LEDGE_X = StraightPier.X1 - 1;

    /** {@code quay}: the finished quay plan; {@code stamps}: his cells; {@code docks}: {x0, x1}; {@code blocked}: a building or the like stands on (x, z). */
    static List<QuayStamps.Placed> plan(List<QuayFront.Cell> quay, List<QuayStamps.Placed> stamps, List<int[]> docks, int sea, int shoreZ, BiPredicate<Integer, Integer> blocked) {
        int wallZ = shoreZ - 1;
        Map<Long, Integer> floor = new HashMap<>();   // top y of what one can stand a post on
        Set<Long> stairs = new HashSet<>(), posts = new HashSet<>(), taken = new HashSet<>(), bollards = new HashSet<>();
        for (int[] d : docks) {
            for (int x = d[0]; x <= d[1]; x++) for (int z = wallZ - 1; z <= wallZ; z++) floor.put(QuayDesign.key(x, z), sea);
            for (int z = shoreZ; z <= StraightPier.END_Z; z++) floor.put(QuayDesign.key(d[0] + LEDGE_X, z), sea);
            for (int x : TEMPLATE_STAIRS) stairs.add(QuayDesign.key(d[0] + x, wallZ));
            for (int x : StraightPier.WALL_STAIRS) stairs.add(QuayDesign.key(d[0] + x, wallZ));
            for (int z : StraightPier.LEDGE_STAIRS) stairs.add(QuayDesign.key(d[0] + LEDGE_X, z));
            for (int x : TEMPLATE_BOLLARDS) bollards.add(QuayDesign.key(d[0] + x, wallZ));
        }
        for (QuayFront.Cell q : quay) {
            long k = QuayDesign.key(q.x(), q.z());
            int kind = q.kind();
            if (kind == QuayFront.DREDGE || kind == QuayFront.DIG || kind == QuayFront.FILL || kind == QuayFront.RUBBLE || QuayFront.inDock(docks, q.x(), 0)) continue;
            if (kind == QuayFront.LADDER) { taken.add(QuayDesign.key(q.x(), wallZ)); continue; }
            if (kind == QuayDesign.OPEN || QuayDesign.isGhat(kind) && kind != QuayDesign.GHAT_POST) { taken.add(k); continue; }   // a ghat has its own lantern post
            floor.put(k, q.y());
            if (QuayDesign.isStair(kind) && q.z() == wallZ) stairs.add(k);
            if (QuayDesign.isPost(kind)) posts.add(k);
            if (kind == QuayFront.POST) bollards.add(k);
            if (kind == QuayFront.ROPE) taken.add(k);
        }
        Set<Long> stampStairs = new HashSet<>();
        List<QuayStamps.Placed> order = new ArrayList<>(stamps);
        order.sort(java.util.Comparator.comparingInt(QuayStamps.Placed::y));
        for (QuayStamps.Placed p : order) {   // his cells have the last word on their own blocks
            long k = QuayDesign.key(p.x(), p.z());
            String b = QuayStamps.block(QuayStamps.spec(p.kind()));
            int top = floor.getOrDefault(k, Integer.MIN_VALUE);
            if (QuayStamps.isFixture(b)) { if (b.equals("role:wall")) bollards.add(k); else posts.add(k); }
            else if (QuayStamps.isOpen(b)) { if (p.y() == top) taken.add(k); if (p.y() == top + 1) bollards.remove(k); }
            else if (p.y() >= top) {
                floor.put(k, p.y());
                if (b.endsWith("stairs")) { stairs.add(k); stampStairs.add(k); } else stairs.remove(k);
            }
        }
        Set<Long> seen = new HashSet<>();
        List<QuayStamps.Placed> out = new ArrayList<>();
        for (long k : new java.util.TreeSet<>(stairs)) {
            int x = (int) (k >> 32), z = (int) k;
            boolean wall = z == wallZ, pier = docks.stream().anyMatch(d -> x == d[0] + LEDGE_X) && z >= shoreZ;
            if (seen.contains(k) || !wall && !pier && !(stampStairs.contains(k) && z >= 0 && z < wallZ - 1)) continue;   // the last: the steps past a quay end near a dock (his stop 2)
            int dx = wall ? 1 : 0, dz = 1 - dx, a = 0, b = 0;
            while (stairs.contains(QuayDesign.key(x - dx * (a + 1), z - dz * (a + 1)))) a++;
            while (stairs.contains(QuayDesign.key(x + dx * (b + 1), z + dz * (b + 1)))) b++;
            for (int i = -a; i <= b; i++) seen.add(QuayDesign.key(x + dx * i, z + dz * i));
            for (int i : new int[]{-a - 1, b + 1}) {
                int px = x + dx * i, pz = z + dz * i;
                long pk = QuayDesign.key(px, pz), behind = QuayDesign.key(px, pz - 1);
                Integer y = floor.get(pk);
                if (y == null || Math.abs(y - floor.get(k)) > 1 || posts.contains(pk) || taken.contains(pk) || stairs.contains(pk) || blocked.test(px, pz)) continue;
                if (wall && (posts.contains(behind) || !floor.containsKey(behind) || blocked.test(px, pz - 1))) continue;
                posts.add(pk);
                out.add(new QuayStamps.Placed(px, y + (bollards.contains(pk) ? 2 : 1), pz, QuayStamps.kind("role:fence", 1)));
            }
        }
        return out;
    }
}
