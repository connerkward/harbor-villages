// Conner Ward via Opus 5.5 2026
package io.github.connerkward.ports;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiPredicate;
import java.util.function.IntBinaryOperator;

/**
 * Quay-end design v1 (MM-493, spec MM-483 {@code docs/design/quay-design-session/quay-end-design-v1.md}). Pure plan, town-local frame of
 * {@link QuayFront} (x along the shore, +z toward the water, wall row {@code shoreZ - 1}).
 * <p>
 * The shapes (a tip apron / "cale" with rounded flanks, fence-and-lantern posts, a landward kerb, a dirt landing, projecting ghats and waterside
 * step runs) are from Conner's hand-built examples (design session 2026-12-21, see PROVENANCE.md); the generator code here is ours, derived from
 * those examples and from his rule MM-D635, so none of it is his work.
 * <p>
 * ADDED CELLS ONLY (MM-D635): every cell returned is a new (x, z) that no base plan cell uses and no piece occupies, so a cell 0.7.21 finally
 * places is never removed, lowered, shortened or changed in kind. Posts ({@link #BLOCK_POST}) stand on cells of their own, never on a base cell or a bollard.
 *  * DREDGE cells are never touched. Stairs: {@code facing} = the direction you walk UP; it points at a neighbour whose top is at least as high.
 */
final class QuayDesign {
    private QuayDesign() {}

    /** Solid quay stone (placed with a foundation down to the bed, like PAVE). */
    static final int BLOCK = 10;
    /** Stairs by LOCAL facing: +x, -x, +z, -z. */
    static final int STAIR_PX = 11, STAIR_NX = 12, STAIR_PZ = 13, STAIR_NZ = 14;
    /** A solid block that carries a post: 2 fences (y+1, y+2) and a lantern (y+3) on top. Only ever on a cell of its own (a new x,z), never on a bollard or a base cell. */
    static final int BLOCK_POST = 15;
    /** Landing at the tip: dirt on the sides, path in the middle (the natural top block at y, replaced only if it is grass or dirt). */
    static final int DIRT = 16, PATH = 17;
    /**
     * The recessed ghat (Conner, 2026-12-21: his is cut into the deck, ours projected into the berth water and "sucks"; a deliberate EXCEPTION to MM-D635, limited
     * to the ghat's own deck cells: the wall row and the row behind it over {@code 2n+1} columns, listed in {@link Plan#replaced}). Kinds: a solid block at its
     * own y, stairs by LOCAL facing, and a solid block that carries a post.
     */
    static final int GHAT_BLOCK = 18, GHAT_STAIR_PX = 19, GHAT_STAIR_NX = 20, GHAT_STAIR_PZ = 21, GHAT_STAIR_NZ = 22, GHAT_POST = 23;
    /**
     * Stub blend (Conner's stop 1, MM-D635 exception authorised 2026-12-21): the outer columns of a stranded stub (a short run cut off by gaps) are given back to the shore: the quay cells there
     * are replaced, by (x, z) and listed in {@link Plan#replaced}, with sand at beach level (clamped to sea - 1 .. sea + 1), so the stub's end meets the beach instead of poking out of it.
     */
    static final int TRIM = 24;

    /**
     * Edge steps and the open berth strip (Conner's stops 1-2, MM-D635 exception authorised 2026-12-21, MM-497): where 0.7.21 put a stair OUT in the first water row
     * (STEP, x mod 12 == 6) he cleared it and turned the wall's own top cells into stairs instead, low side to the water, in runs of 2-5 along the edge. Ours: the
     * STEP cell becomes {@link #OPEN} (nothing is built there, the water stays open) and the wall cells at x-1..x+1 become {@link #EDGE} (a stair at the wall's
     * own y, rising toward the land). Both listed in {@link Plan#replaced}. OPEN is also the outer wall corner at a tip that gets an apron (his stop 2 rounded
     * corner: the corner cell went back to water).
     */
    static final int EDGE = 25, OPEN = 26;
    static final int EDGE_RUN = 1;   // wall cells either side of the step column

    static final int STUB_MAX = 10, STUB_GAP = 6, STUB_TRIM = 3;
    static final int APRON_MAX_COURSES = 4, APRON_MIN_COURSES = 2, GHAT_EVERY = 20, GHAT_MAX_STEPS = 3;
    static final int KERB_Z = -3, KERB_POST_EVERY = 10, LANDING_COLS = 3, MIN_RUN = 8, LANE_RAMP = 5, APRON_DOCK_REACH = 16;
    /** Base kinds an apron may be built over (our own taper and exits past the deck's last wall column; raised or covered, never lowered). */
    static final Set<Integer> OVERBUILD = Set.of(QuayFront.PAVE, QuayFront.AGED, QuayFront.RUBBLE, QuayFront.FILL, QuayFront.STEP, QuayFront.LADDER);
    /** Pacing measured on his stop 3 (2026-12-23): flights 3 wide, 9 and 20 clear columns from one way down to the next. Ours: never under FLIGHT_CLEAR. */
    static final int EDGE_W = 3, FLIGHT_CLEAR = 9;

    static boolean isStair(int kind) { return kind >= STAIR_PX && kind <= STAIR_NZ || isGhatStair(kind) || kind == EDGE; }
    static boolean isGhatStair(int kind) { return kind >= GHAT_STAIR_PX && kind <= GHAT_STAIR_NZ; }
    static boolean isGhat(int kind) { return kind >= GHAT_BLOCK && kind <= GHAT_POST; }
    static boolean isPost(int kind) { return kind == BLOCK_POST || kind == GHAT_POST; }
    static boolean isDesign(int kind) { return kind >= BLOCK && kind <= OPEN; }
    /** Local facing (dx, dz) of a stair kind. */
    static int[] dir(int kind) { if (kind == EDGE) return new int[]{0, -1}; if (isGhatStair(kind)) kind -= 8; return switch (kind) { case STAIR_PX -> new int[]{1, 0}; case STAIR_NX -> new int[]{-1, 0}; case STAIR_PZ -> new int[]{0, 1}; default -> new int[]{0, -1}; }; }
    static int stairKind(int dx, int dz) { return dx > 0 ? STAIR_PX : dx < 0 ? STAIR_NX : dz > 0 ? STAIR_PZ : STAIR_NZ; }

    static long key(int x, int z) { return ((long) x << 32) ^ (z & 0xffffffffL); }

    static int courses(int depth) { return Math.max(APRON_MIN_COURSES, Math.min(APRON_MAX_COURSES, depth)); }
    static int inset(int k) { return k >= 4 ? 1 : 0; }

    /**
     * The ideal apron (no ground test), as {x, z, y, prefDx, prefDz} (pref 0,0 = solid block): courses k = 1..drop at column xTip + s*k, top y = yTop - (k-1),
     * rows z0+inset(k) .. z0+width-1-inset(k) (8, 8, 6, 4 wide: the nose is rounded by the inset), the two corner cells of course 1 solid (they carry posts),
     * and at each inset step the two vacated edge cells one lower as flank stairs facing along z into the apron (W/E in world terms). Every cell is at
     * (x - xTip) * s >= 1, i.e. past the last quay column.
     */
    static List<int[]> apronCells(int xTip, int s, int yTop, int z0, int width, int drop) {
        List<int[]> out = new ArrayList<>();
        int z1 = z0 + width - 1;
        for (int k = 1; k <= drop; k++) {
            int x = xTip + s * k, y = yTop - (k - 1), a = z0 + inset(k), b = z1 - inset(k);
            for (int z = a; z <= b; z++) out.add(new int[]{x, z, y, (k == 1 && (z == z0 || z == z1)) ? 0 : -s, 0});
            if (k >= 4) {   // the vacated edge cells of this inset step: flank stairs one lower, rising toward the apron's inside
                out.add(new int[]{x, a - 1, y - 1, 0, 1});
                out.add(new int[]{x, b + 1, y - 1, 0, -1});
            }
        }
        return out;
    }

    /** What {@link #plan(List, Map, int, List, IntBinaryOperator, int, boolean, BiPredicate)} found: the added cells and the (x, z) keys of the cells that cross the berth strip. */
    record Plan(List<QuayFront.Cell> cells, Set<Long> strip, String report, Set<Long> replaced) {}

    /** The reserved 2-wide waterside strip rows: {@code shoreZ} and {@code shoreZ + 1}. */
    static boolean inStrip(int z, int shoreZ) { return z == shoreZ || z == shoreZ + 1; }

    static List<QuayFront.Cell> plan(List<QuayFront.Cell> base, Map<Integer, Integer> laneY, int shoreZ, List<int[]> docks, IntBinaryOperator taperBed, int sea,
                                     boolean stage, BiPredicate<Integer, Integer> blocked) {
        return plan(base, laneY, shoreZ, docks, taperBed, sea, stage, blocked, true).cells();
    }

    static Plan plan(List<QuayFront.Cell> base, Map<Integer, Integer> laneY, int shoreZ, List<int[]> docks, IntBinaryOperator taperBed, int sea,
                     boolean stage, BiPredicate<Integer, Integer> blocked, boolean detail) {
        return plan(base, laneY, shoreZ, docks, taperBed, sea, stage, blocked, List.of(), Set.of());
    }

    /** {@code stairsAt}: column ranges {x0, x1} where his stamped stairs and posts already stand, kept {@link #FLIGHT_CLEAR} clear; {@code reserved}: columns no flight, ghat or post of ours may use. */
    static Plan plan(List<QuayFront.Cell> base, Map<Integer, Integer> laneY, int shoreZ, List<int[]> docks, IntBinaryOperator taperBed, int sea,
                     boolean stage, BiPredicate<Integer, Integer> blocked, List<int[]> stairsAt, Set<Integer> reserved) {
        int wallZ = shoreZ - 1;
        Map<Long, QuayFront.Cell> used = new HashMap<>();   // every base cell, last wins (the placement order)
        for (QuayFront.Cell c : base) used.put(key(c.x(), c.z()), c);
        Map<Integer, Integer> colTop = new java.util.TreeMap<>();   // quay footprint columns: max top
        Map<Integer, QuayFront.Cell> wallAt = new HashMap<>();
        for (QuayFront.Cell c : base) {
            int k = c.kind();
            if (k != QuayFront.PAVE && k != QuayFront.WALL && k != QuayFront.POST && k != QuayFront.AGED) continue;
            colTop.merge(c.x(), c.y(), Math::max);
            if (c.z() == wallZ && (k == QuayFront.WALL || k == QuayFront.POST)) wallAt.put(c.x(), c);
        }
        Map<Long, int[]> own = new LinkedHashMap<>();   // key -> {x, z, y, prefDx, prefDz} (pref 0,0 = block), design cells before their kind is fixed
        Map<Long, Integer> special = new HashMap<>();   // key -> kind for DIRT / PATH
        List<int[]> posts = new ArrayList<>();          // {x, z}: own cells that carry a post
        Set<Long> strip = new HashSet<>();
        int[] kc = new int[6];   // kerb column decisions: ok, no lane/wall/dock, base cell, piece, ground above the lane, ground too far below
        Set<Long> trimKeys = new HashSet<>(), ghatKeys = new HashSet<>(), postKeys = new HashSet<>(), replaced = new HashSet<>();   // the ghat's own cells (the only base cells ever replaced)
        Set<Long> forced = new HashSet<>(), edgeKeys = new HashSet<>(), openKeys = new HashSet<>(), bareKeys = new HashSet<>();   // kerb stairs: the facing is fixed (the lane cells are not in the plan)
        // runs of footprint columns
        List<int[]> runs = new ArrayList<>();
        int rs = Integer.MIN_VALUE, rp = Integer.MIN_VALUE;
        for (int x : colTop.keySet()) {
            if (rs == Integer.MIN_VALUE) { rs = x; rp = x; continue; }
            if (x == rp + 1) { rp = x; continue; }
            runs.add(new int[]{rs, rp}); rs = x; rp = x;
        }
        if (rs != Integer.MIN_VALUE) runs.add(new int[]{rs, rp});

        for (int[] run : runs) {
            if (run[1] - run[0] + 1 < MIN_RUN) continue;
            // stranded stub (stop 1): short run cut off by gaps; its outer STUB_TRIM columns at the end away from the neighbour run are blended into the shore
            int trimSide = 0;
            int walls = 0;
            for (int x = run[0]; x <= run[1]; x++) if (wallAt.containsKey(x)) walls++;
            if (walls <= STUB_MAX) {
                int gapLo = Integer.MAX_VALUE, gapHi = Integer.MAX_VALUE;
                for (int[] o : runs) { if (o == run) continue; if (o[1] < run[0]) gapLo = Math.min(gapLo, run[0] - o[1]); else if (o[0] > run[1]) gapHi = Math.min(gapHi, o[0] - run[1]); }
                for (int[] d : docks) { if (d[1] < run[0]) gapLo = Math.min(gapLo, run[0] - d[1]); else if (d[0] > run[1]) gapHi = Math.min(gapHi, d[0] - run[1]); }
                if (gapLo >= STUB_GAP && gapHi >= STUB_GAP) trimSide = gapLo >= gapHi ? -1 : 1;   // the end facing the larger gap (open shore) is the stub's tip
            }
            if (trimSide != 0) {
                int xs = trimSide < 0 ? run[0] : run[1];
                for (int t = 0; t < STUB_TRIM; t++) {
                    int x = trimSide < 0 ? run[0] + t : run[1] - t;
                    for (QuayFront.Cell c : base) {
                        if (c.x() != x || c.kind() == QuayFront.DREDGE || c.kind() == QuayFront.RUBBLE || c.kind() == QuayFront.FILL || c.kind() == QuayFront.DIG) continue;
                        long k = key(x, c.z());
                        if (own.containsKey(k)) continue;
                        int ty = Math.max(sea - 1, Math.min(sea + 1, taperBed.applyAsInt(x, c.z())));
                        own.put(k, new int[]{x, c.z(), ty, 0, 0}); trimKeys.add(k); replaced.add(k);
                    }
                }
            }
            List<int[]> obstacles = new ArrayList<>(stairsAt);   // column ranges that are already a way down to the water
            // (1) tip aprons at both ends, after his stop 3 tip (z -2073..-2078): from the deck's LAST WALL column (not the taper's end) the deck steps down in
            // 4 courses toward the tip, 7 wide in line with the deck (rows wallZ-5 .. wallZ, + the lower berth's row on a river stage), each course one lower,
            // stairs rising back toward the deck, built over our own taper cells there (PAVE/AGED/RUBBLE/FILL/STEP/LADDER: listed in replaced; never a WALL/POST,
            // never DREDGE), on a stone foundation; course-1 corners carry posts; beside it the lane runs on down to the ground in steps (his lane ramp).
            for (int s : new int[]{-1, 1}) {
                if (trimSide == s) continue;   // the stub's tip is blended, not given an apron
                int xt = s > 0 ? run[1] : run[0];
                int xc = xt;   // the deck's last wall column at this end (the taper's last columns have none)
                while (!wallAt.containsKey(xc) && (xc - xt) * s > -QuayFront.TAPER_MAX - 2) xc -= s;
                if (!wallAt.containsKey(xc)) continue;
                int yEnd = Math.max(wallAt.get(xc).y(), sea);
                if (wallAt.get(xc).y() > sea + 6) continue;   // the quay ends high against a bank
                boolean nearDock = false;
                for (int k = 1; k <= APRON_DOCK_REACH; k++) if (QuayFront.inDock(docks, xc - s * k, 0) || QuayFront.inDock(docks, xc + s * k, 2)) nearDock = true;   // his stop 2: a dock 13 in from the end, no apron, a rounded corner
                QuayFront.Cell corner = wallAt.get(xc);
                if (nearDock) {   // no room for an apron: round the corner instead (his stop 2 end: the corner cell went back to water)
                    if (!stage && corner.kind() == QuayFront.WALL && !own.containsKey(key(xc, wallZ)) && used.get(key(xc, wallZ)) == corner) {
                        own.put(key(xc, wallZ), new int[]{xc, wallZ, corner.y(), 0, 0}); openKeys.add(key(xc, wallZ)); replaced.add(key(xc, wallZ));
                    }
                    continue;
                }
                boolean wet = false;
                for (int k = 1; k <= APRON_MAX_COURSES; k++) for (int z = wallZ - 8; z <= wallZ + 4; z++) if (taperBed.applyAsInt(xc + s * k, z) < sea - 1) wet = true;
                if (!wet) continue;   // no water past this tip: ground, not a cale
                int drop = APRON_MAX_COURSES, z1 = wallZ + (stage ? 1 : 0), z0 = wallZ - 5;
                for (int[] a : apronCells(xc, s, yEnd, z0, z1 - z0 + 1, drop)) {
                    long k = key(a[0], a[1]);
                    QuayFront.Cell b = used.get(k);
                    boolean over = b != null && OVERBUILD.contains(b.kind()) && b.y() <= a[2];
                    if (b != null && !over || own.containsKey(k) || blocked.test(a[0], a[1]) || b == null && taperBed.applyAsInt(a[0], a[1]) >= a[2]) continue;
                    own.put(k, a);
                    if (over) replaced.add(k);
                    if (a[3] == 0 && a[4] == 0) posts.add(new int[]{a[0], a[1]});   // course-1 corners carry a post
                }
                obstacles.add(s > 0 ? new int[]{xc + 1, xc + drop} : new int[]{xc - drop, xc - 1});
                // the tip's steps are marked on the water side too (his stop 3: a fence either side of the tip); on a river stage the apron's own corner lies on the berth strip
                if (stage && own.containsKey(key(xc + s, wallZ)) && postOk(xc, wallAt, own, wallZ, x -> blocked.test(x, wallZ) || reserved.contains(x))) {
                    long wk = key(xc, wallZ);
                    own.put(wk, new int[]{xc, wallZ, corner.y(), 0, 0}); ghatKeys.add(wk); postKeys.add(wk); replaced.add(wk);
                }
                // (4) the lane runs on past the deck's end down to the ground (his stop 3: path, then a stair at each drop), rows -3..0, LANE_RAMP columns
                int prevY = laneY.getOrDefault(xc, yEnd);
                for (int k = 1; k <= LANE_RAMP; k++) {
                    int x = xc + s * k;
                    int g = Integer.MIN_VALUE;
                    for (int z = -3; z <= 0; z++) g = Math.max(g, taperBed.applyAsInt(x, z));
                    if (g < sea - 1) break;   // water: the apron is the way down there
                    int y = Math.max(g, prevY - 1);
                    if (y > prevY) break;   // ground rises: nothing to step down to
                    int gNext = Integer.MIN_VALUE;
                    for (int z = -3; z <= 0; z++) gNext = Math.max(gNext, taperBed.applyAsInt(x + s, z));
                    boolean stairHere = Math.max(gNext, y - 1) < y && k < LANE_RAMP;
                    for (int z = -3; z <= 0; z++) {
                        long kk = key(x, z);
                        if (used.containsKey(kk) || own.containsKey(kk) || special.containsKey(kk) || blocked.test(x, z)) continue;
                        if (stairHere && z >= -2 && topAt(x - s, z, used, own, taperBed) >= y) { own.put(kk, new int[]{x, z, y, -s, 0}); forced.add(kk); }   // the lane's own rows and the first deck row: stairs; the kerb row stays path
                        else { special.put(kk, PATH); own.put(kk, new int[]{x, z, y, 0, 0}); }
                    }
                    prevY = y;
                }
            }
            // (5) recessed ghats, after Conner's hand-built example (stop 3): a notch cut into the deck's water edge, 5 long (2 steps): the wall row holds stairs that descend toward
            // the middle cell, whose floor is flush with the water (one lower, under the surface, where the deck is at the water plane), open to the water; the row behind the wall has
            // 4 landward stairs either side of a post block (2 fence + lantern). Nothing is built in the water or on the berth strip. One at each end of a run at least, 20 apart otherwise.
            List<Integer> ghatXs = new ArrayList<>();
            List<Integer> order = new ArrayList<>();
            for (int x0 = run[0] + 1; x0 + 4 <= run[1] - 1; x0++) order.add(x0);
            List<Integer> rev = new ArrayList<>(order); java.util.Collections.reverse(rev);
            for (int pass = 0; pass < 2; pass++) for (int x0 : pass == 0 ? order : rev) {
                int gap = pass == 0 ? GHAT_EVERY : 12;
                boolean near = false;
                for (int g : ghatXs) if (Math.abs(g - x0) < gap) near = true;
                if (near) continue;
                int deckY = flatWall(wallAt, x0, 1);
                if (deckY == Integer.MIN_VALUE) continue;
                int n = Math.max(2, Math.min(GHAT_MAX_STEPS, deckY - sea + 1)), floorY = deckY - n;
                if (deckY - sea + 1 > GHAT_MAX_STEPS) continue;
                int len = 2 * n + 1, mid = x0 + n;
                boolean crowded = !clear(obstacles, x0, x0 + len - 1);
                for (int x = x0; x < x0 + len; x++) if (reserved.contains(x)) crowded = true;
                if (crowded || x0 + len - 1 > run[1] - 1 || flatWall(wallAt, x0 - 1, len + 2) != deckY || !recessOk(x0, len, mid, wallZ, shoreZ, deckY, docks, taperBed, sea, used, own, blocked)) continue;
                for (int i = 0; i < len; i++) {
                    int x = x0 + i, side = i < n ? -1 : 1;
                    if (i == n) {   // the water-level floor; the post block behind it
                        own.put(key(x, wallZ), new int[]{x, wallZ, floorY, 0, 0}); ghatKeys.add(key(x, wallZ));
                        own.put(key(x, wallZ - 1), new int[]{x, wallZ - 1, deckY, 0, 0}); ghatKeys.add(key(x, wallZ - 1)); postKeys.add(key(x, wallZ - 1));
                    } else {
                        int step = i < n ? i : len - 1 - i;
                        own.put(key(x, wallZ), new int[]{x, wallZ, deckY - step, side, 0}); forced.add(key(x, wallZ)); ghatKeys.add(key(x, wallZ));
                        own.put(key(x, wallZ - 1), new int[]{x, wallZ - 1, deckY, 0, -1}); forced.add(key(x, wallZ - 1)); ghatKeys.add(key(x, wallZ - 1));
                    }
                    replaced.add(key(x, wallZ)); replaced.add(key(x, wallZ - 1));
                }
                ghatXs.add(x0);
                obstacles.add(new int[]{x0, x0 + len - 1});
            }
            // (6) STEPs in the first water row are cleared (OPEN: his stops 1-2 took the stairs out of the water in front of the wall), and edge flights are cut
            // into the wall top, EDGE_W wide and evenly spread, at least FLIGHT_CLEAR clear of every other way down, whole or not at all, with a fence post either
            // side; a high deck gets the two-course flight (his stop 3 z -2040)
            for (QuayFront.Cell st : base) {
                if (st.kind() != QuayFront.STEP || st.x() < run[0] || st.x() > run[1]) continue;
                long sk = key(st.x(), st.z());
                if (own.containsKey(sk) || used.get(sk) != st) continue;
                own.put(sk, new int[]{st.x(), st.z(), st.y(), 0, 0}); openKeys.add(sk); replaced.add(sk);
            }
            if (stage) for (int c : flightCentres(run, obstacles, x -> flightOk(x, wallAt, used, own, wallZ, sea, docks, x2 -> blocked.test(x2, wallZ) || blocked.test(x2, wallZ - 1) || reserved.contains(x2)),
                    x -> postOk(x, wallAt, own, wallZ, x2 -> blocked.test(x2, wallZ) || reserved.contains(x2)))) {   // river-stage towns (his stop 3); elsewhere he put his stairs at the dock heads (StraightPier)
                int deckY = wallAt.get(c).y();
                for (int x = c - 1; x <= c + 1; x++) {
                    long wk = key(x, wallZ), pk = key(x, wallZ - 1);
                    if (deckY > sea) { own.put(pk, new int[]{x, wallZ - 1, deckY, 0, -1}); edgeKeys.add(pk); replaced.add(pk); }
                    own.put(wk, new int[]{x, wallZ, deckY > sea ? deckY - 1 : deckY, 0, -1}); edgeKeys.add(wk); replaced.add(wk);
                }
                for (int x : new int[]{c - 2, c + 2}) {   // his: "wood fence means stairs", a post either side of the flight
                    if (!postOk(x, wallAt, own, wallZ, x2 -> blocked.test(x2, wallZ) || reserved.contains(x2))) continue;
                    long wk = key(x, wallZ);
                    own.put(wk, new int[]{x, wallZ, wallAt.get(x).y(), 0, 0}); ghatKeys.add(wk); postKeys.add(wk); replaced.add(wk);
                }
                obstacles.add(new int[]{c - 1, c + 1});
            }
            // (7) open waterside path (his stop 3: "open two block path along waterside dock unblocked"; he took the bollards off the wall row at stops 1-3): a bollard
            // (POST: a wall block on the wall cell) becomes plain quay stone at the same y, so the two deck rows at the water are clear to walk (MM-D635 exception, listed)
            for (int x = run[0]; x <= run[1]; x++) {
                QuayFront.Cell w = wallAt.get(x);
                long wk = key(x, wallZ);
                if (w == null || w.kind() != QuayFront.POST || own.containsKey(wk) || used.get(wk) != w) continue;
                boolean beside = false;
                for (int d = -1; d <= 1; d += 2) { long nk = key(x + d, wallZ); if (edgeKeys.contains(nk) || ghatKeys.contains(nk)) beside = true; }
                if (!stage && !beside) continue;   // his stops 1-2: he took off only the bollards beside his new stairs
                own.put(wk, new int[]{x, wallZ, w.y(), 0, 0}); bareKeys.add(wk); replaced.add(wk);
            }
            // (3) landward kerb (Conner's continuous half-step along the landward edge, from his hand-built examples): one column of stairs at z = -3, just
            // outside the lane's rows -2..-1, high side toward the lane, at the lane's top y. Where the ground there is lower than the lane the stair stands
            // on fill; where it is level with the lane (the normal case: the lane is graded to the ground) the stair replaces the ground's top block, so it
            // reads as a half-block gutter-stone kerb flush with the lawn and walkable both ways. Never on a base cell, never where a piece or street stands
            // (so it breaks at the market square and street connections), a solid post block every KERB_POST_EVERY columns.
            for (int x = run[0] + 1; x <= run[1] - 1; x++) {
                Integer ly = laneY.get(x);
                if (ly == null || QuayFront.inDock(docks, x, 1) || !wallAt.containsKey(x) || trimKeys.contains(key(x, wallZ))) { kc[1]++; continue; }
                int z = KERB_Z;
                long kk = key(x, z), ko = key(x, z - 1);
                int g = taperBed.applyAsInt(x, z), go = taperBed.applyAsInt(x, z - 1);
                if (used.containsKey(kk) || own.containsKey(kk) || used.containsKey(ko) || own.containsKey(ko)) { kc[2]++; continue; }
                if (blocked.test(x, z) || blocked.test(x, z - 1)) { kc[3]++; continue; }
                if (g > ly || go > ly) { kc[4]++; continue; }
                if (ly - g > 3 || ly - go > 3) { kc[5]++; continue; }
                kc[0]++;
                boolean post = Math.floorMod(x, KERB_POST_EVERY) == 0;
                own.put(kk, new int[]{x, z, ly, 0, 0});   // the kerb stone, flush with the lane
                own.put(ko, new int[]{x, z - 1, ly, 0, post ? 0 : 1});   // the half-step down to the ground beside it, rising toward the lane
                if (!post) forced.add(ko);
                else posts.add(new int[]{x, z - 1});
            }
        }
        // fix kinds: a stair faces a neighbour whose top is at least as high (strictly higher is preferred); a cell with none is a block
        for (int[] p : posts) postKeys.add(key(p[0], p[1]));
        List<QuayFront.Cell> out = new ArrayList<>();
        for (int[] a : own.values()) {
            long k = key(a[0], a[1]);
            Integer sp = special.get(k);
            if (trimKeys.contains(k)) { out.add(new QuayFront.Cell(a[0], a[1], a[2], TRIM)); continue; }
            if (openKeys.contains(k)) { out.add(new QuayFront.Cell(a[0], a[1], a[2], OPEN)); continue; }
            if (edgeKeys.contains(k)) { out.add(new QuayFront.Cell(a[0], a[1], a[2], EDGE)); continue; }
            if (bareKeys.contains(k)) { out.add(new QuayFront.Cell(a[0], a[1], a[2], BLOCK)); continue; }
            if (ghatKeys.contains(k)) {
                int off = 0;
                if (postKeys.contains(k)) out.add(new QuayFront.Cell(a[0], a[1], a[2], GHAT_POST));
                else if (a[3] == 0 && a[4] == 0) out.add(new QuayFront.Cell(a[0], a[1], a[2], GHAT_BLOCK));
                else out.add(new QuayFront.Cell(a[0], a[1], a[2], stairKind(a[3], a[4]) + 8));
                continue;
            }
            if (sp != null) { out.add(new QuayFront.Cell(a[0], a[1], a[2], sp)); continue; }
            boolean post = postKeys.contains(k) && !inStrip(a[1], shoreZ);   // a post is never on the berth strip
            if (a[3] == 0 && a[4] == 0 || post) { out.add(new QuayFront.Cell(a[0], a[1], a[2], post ? BLOCK_POST : BLOCK)); continue; }
            if (forced.contains(k)) { out.add(new QuayFront.Cell(a[0], a[1], a[2], stairKind(a[3], a[4]))); continue; }
            int[] f = facing(a, used, own, taperBed);
            out.add(f == null ? new QuayFront.Cell(a[0], a[1], a[2], BLOCK) : new QuayFront.Cell(a[0], a[1], a[2], stairKind(f[0], f[1])));
        }
        return new Plan(out, strip, "runs " + runs.stream().map(r -> r[0] + ".." + r[1]).toList() + " stage " + stage + " cells " + out.size() + " kerb[ok,noLaneWallDock,baseCell,piece,groundAbove,groundFarBelow] " + java.util.Arrays.toString(kc) + " replaced (ghat/trim/edge/open) " + replaced.size() + " edge " + edgeKeys.size() + " open " + openKeys.size() + " bollards cleared " + bareKeys.size(), replaced);
    }

    /** Where a step in the water was taken out the column is cut to water like its neighbours: its own DREDGE went with the step, and a pillar of the old bank stood against the wall (99,4, ports 0.7.30 to 0.7.44). */
    static List<QuayFront.Cell> openWater(List<QuayFront.Cell> design, int shoreZ, int sea) {
        return design.stream().filter(q -> q.kind() == OPEN && q.z() >= shoreZ).map(q -> new QuayFront.Cell(q.x(), q.z(), sea - 1, QuayFront.DREDGE)).toList();
    }

    /** At least {@link #FLIGHT_CLEAR} columns between a..b and every range. */
    private static boolean clear(List<int[]> ranges, int a, int b) {
        for (int[] o : ranges) if (a - o[1] <= FLIGHT_CLEAR && o[0] - b <= FLIGHT_CLEAR) return false;
        return true;
    }

    /**
     * Middle columns of the edge flights of one run (pure): as many as fit into each stretch between two ways down with {@link #FLIGHT_CLEAR} clear columns round
     * each, spread evenly, each moved to the nearest column where a whole flight fits ({@code ok}); a spot with room for both posts goes before one with one, and
     * one with none is not used.
     */
    static List<Integer> flightCentres(int[] run, List<int[]> obstacles, java.util.function.IntPredicate ok, java.util.function.IntPredicate post) {
        List<int[]> obs = new ArrayList<>(obstacles);
        obs.add(new int[]{run[0] - FLIGHT_CLEAR + 1, run[0] - FLIGHT_CLEAR + 1});   // a bare end: a flight may stand 2 columns in from it
        obs.add(new int[]{run[1] + FLIGHT_CLEAR - 1, run[1] + FLIGHT_CLEAR - 1});
        obs.sort(java.util.Comparator.comparingInt(o -> o[0]));
        List<Integer> out = new ArrayList<>();
        int left = Integer.MIN_VALUE;
        for (int[] o : obs) {
            if (left != Integer.MIN_VALUE && o[0] > left) {
                int len = o[0] - left - 1, n = (len - FLIGHT_CLEAR) / (FLIGHT_CLEAR + EDGE_W);
                for (int i = 0; i < n; i++) {
                    int from = left + FLIGHT_CLEAR + 2, to = o[0] - FLIGHT_CLEAR - 2, want = Math.round(left + (len - n * EDGE_W) / (float) (n + 1) * (i + 1) + i * EDGE_W + 2);
                    int best = Integer.MIN_VALUE, score = Integer.MAX_VALUE;
                    for (int c = from; c <= to; c++) {
                        if (!ok.test(c) || !out.isEmpty() && c - out.get(out.size() - 1) < FLIGHT_CLEAR + EDGE_W) continue;
                        int posts = (post.test(c - 2) ? 1 : 0) + (post.test(c + 2) ? 1 : 0);
                        if (posts == 0) continue;
                        int s = Math.abs(c - want) + (posts == 2 ? 0 : 4);
                        if (s < score) { score = s; best = c; }
                    }
                    if (best != Integer.MIN_VALUE) out.add(best);
                }
            }
            left = Math.max(left, o[1]);
        }
        return out;
    }

    /** A whole 3-wide flight fits round column {@code c}: wall (or a bollard, which goes) at one height, the deck behind it, no ladder column, nothing of ours or of a piece. */
    private static boolean flightOk(int c, Map<Integer, QuayFront.Cell> wallAt, Map<Long, QuayFront.Cell> used, Map<Long, int[]> own, int wallZ, int sea, List<int[]> docks, java.util.function.IntPredicate taken) {
        int y = flatWall(wallAt, c - 1, EDGE_W);
        if (y == Integer.MIN_VALUE) return false;
        for (int x = c - 1; x <= c + 1; x++) {
            if (QuayFront.isExitColumn(x, true) || QuayFront.inDock(docks, x, 1) || taken.test(x) || own.containsKey(key(x, wallZ)) || used.get(key(x, wallZ)) != wallAt.get(x)) return false;
            QuayFront.Cell p = used.get(key(x, wallZ - 1));
            if (y > sea && (p == null || p.kind() != QuayFront.PAVE || p.y() != y || own.containsKey(key(x, wallZ - 1)))) return false;
        }
        return true;
    }

    /** A flight's post may stand on wall column {@code x}. */
    private static boolean postOk(int x, Map<Integer, QuayFront.Cell> wallAt, Map<Long, int[]> own, int wallZ, java.util.function.IntPredicate taken) {
        return wallAt.containsKey(x) && !QuayFront.isExitColumn(x, true) && !own.containsKey(key(x, wallZ)) && !taken.test(x);
    }

    /** Street-step posts (Conner 2026-12-23: "wood fence means stairs"): one either side of each step of the main street, on the ground beside its lower row, where nothing stands. */
    static List<QuayFront.Cell> streetPosts(int mid, int z0, int[] prof, int len, IntBinaryOperator bed, BiPredicate<Integer, Integer> taken) {
        List<QuayFront.Cell> out = new ArrayList<>();
        for (int i = 0; i < len; i++) {
            boolean step = i + 1 < len && prof[i + 1] == prof[i] + 1 || i > 0 && prof[i - 1] == prof[i] + 1;   // the lower row of a rise carries the stairs (flightFacing)
            if (!step) continue;
            for (int x : new int[]{mid - 2, mid + 2}) {
                int g = bed.applyAsInt(x, z0 - i);
                if (!taken.test(x, z0 - i) && g <= prof[i] && g >= prof[i] - 2) out.add(new QuayFront.Cell(x, z0 - i, prof[i], BLOCK_POST));
            }
        }
        return out;
    }

    private static void put(Map<Long, int[]> own, Set<Long> strip, int x, int z, int y, int pdx, int pdz, int shoreZ) {
        own.put(key(x, z), new int[]{x, z, y, pdx, pdz});
        if (inStrip(z, shoreZ)) strip.add(key(x, z));
    }

    /** The common top of {@code w} consecutive WALL or bollard (POST) cells from {@code x0} (the bollard stands on the deck, the steps are in front of the wall), or MIN_VALUE. */
    private static int flatWall(Map<Integer, QuayFront.Cell> wallAt, int x0, int w) {
        int y = Integer.MIN_VALUE;
        for (int x = x0; x < x0 + w; x++) {
            QuayFront.Cell c = wallAt.get(x);
            if (c == null || (c.kind() != QuayFront.WALL && c.kind() != QuayFront.POST) || (y != Integer.MIN_VALUE && c.y() != y)) return Integer.MIN_VALUE;
            y = c.y();
        }
        return y;
    }

    /** A recess fits: base wall and deck cells (same top) under all {@code len} columns, none an exit column, water in front of the middle cell and nothing built there, no dock within 2, nothing of ours or a piece on the cells. */
    private static boolean recessOk(int x0, int len, int mid, int wallZ, int shoreZ, int deckY, List<int[]> docks, IntBinaryOperator bed, int sea,
                                    Map<Long, QuayFront.Cell> used, Map<Long, int[]> own, BiPredicate<Integer, Integer> blocked) {
        for (int x = x0; x < x0 + len; x++) {
            if (QuayFront.inDock(docks, x, 2) || QuayFront.isExitColumn(x, true)) return false;
            QuayFront.Cell deck = used.get(key(x, wallZ - 1));
            if (deck == null || deck.kind() != QuayFront.PAVE || deck.y() != deckY || own.containsKey(key(x, wallZ)) || own.containsKey(key(x, wallZ - 1)) || blocked.test(x, wallZ - 1)) return false;
            if (used.containsKey(key(x, shoreZ)) && x == mid) return false;
        }
        return !blocked.test(mid, shoreZ) && bed.applyAsInt(mid, shoreZ) < sea - 1;
    }

    /** Top y of whatever stands at (x, z): a base footprint cell, a design cell, else the natural ground; MIN_VALUE for none/unknown. */
    private static int topAt(int x, int z, Map<Long, QuayFront.Cell> used, Map<Long, int[]> own, IntBinaryOperator taperBed) {
        long k = key(x, z);
        QuayFront.Cell b = used.get(k);
        if (b != null) return b.kind() == QuayFront.DREDGE ? Integer.MIN_VALUE : b.y();
        int[] o = own.get(k);
        if (o != null) return o[2];
        return taperBed.applyAsInt(x, z);
    }

    /** The facing of the stair planned at {@code a}: the preferred direction if that neighbour's top is >= its y, else any strictly higher neighbour, else null. */
    static int[] facing(int[] a, Map<Long, QuayFront.Cell> used, Map<Long, int[]> own, IntBinaryOperator taperBed) {
        int x = a[0], z = a[1], y = a[2];
        if (topAt(x + a[3], z + a[4], used, own, taperBed) >= y && (a[3] != 0 || a[4] != 0)) return new int[]{a[3], a[4]};
        int[] best = null;
        int bestTop = y;
        for (int[] d : new int[][]{{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) {
            int t = topAt(x + d[0], z + d[1], used, own, taperBed);
            if (t > bestTop) { bestTop = t; best = d; }
        }
        return best;
    }

    /**
     * Grand staircase (Conner's stop 3 note "a grand staircase leading from town center to dock"; no measurement of his exists, so this is our judgment, MM-497):
     * on the main street (x, y, z triples, world frame), a cell with exactly one 4-neighbour street cell one block higher becomes a stone stair facing it, so
     * every rise of the 3-wide street is a walkable stair flight instead of a 1-block jump. Returns per cell {dx, dz} or null.
     */
    static int[][] flightFacing(int[] cells) {
        Map<Long, Integer> y = new HashMap<>();
        for (int i = 0; i + 2 < cells.length; i += 3) y.put(key(cells[i], cells[i + 2]), cells[i + 1]);
        int[][] out = new int[cells.length / 3][];
        for (int i = 0; i + 2 < cells.length; i += 3) {
            int[] f = null; int n = 0;
            for (int[] d : new int[][]{{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) {
                Integer ny = y.get(key(cells[i] + d[0], cells[i + 2] + d[1]));
                if (ny != null && ny == cells[i + 1] + 1) { f = d; n++; }
            }
            out[i / 3] = n == 1 ? f : null;
        }
        return out;
    }
}
