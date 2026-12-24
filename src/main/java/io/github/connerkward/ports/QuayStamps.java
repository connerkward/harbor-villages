// Conner Ward via Opus 5.5 2026
package io.github.connerkward.ports;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiPredicate;
import java.util.function.IntBinaryOperator;

/**
 * Quay stamps (MM-497, Conner 2026-12-22 via the coordinator: "stamp them"): his hand-built quay edits (design session 2026-12-21, stops 1-3) as
 * templates, DERIVED from his build by {@code tools/quay-stamps/extract_stamps.py} into {@code data/tradewind_harbor_villages/quay_stamps.json}
 * (the human-made snapshot itself stays read-only in backups/). The farrier-stable pattern: hand edit -> template -> generator.
 * <p>
 * Each stamp is a delta in the town-local frame (x along the shore, +z toward the water), keyed to a situation: a dock head (main / second pier),
 * a stranded stub's tip, a quay end near a dock, the tip / middle / far end of a river-stage quay. Cell = {a, h, z, spec}: a = along offset from
 * the stamp's anchor column in its direction s, h = height over sea level (docks) or over the deck (ends), z = local row, spec = a block (palette
 * role or literal) with properties; a stair's facing {@code f=a,z} is in the same along/row frame. Pure (the JSON is read once).
 */
final class QuayStamps {
    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger("ports/quay-design");
    private QuayStamps() {}

    /** Quay-cell kinds at and above this are stamp cells: {@code KIND0 + 2 * index + (s < 0 ? 1 : 0)} into {@link #specs()}. */
    static final int KIND0 = 1000;

    record Cell(int a, int h, int z, String spec, int index) {}
    record Stamp(String name, boolean onSea, List<Cell> cells) {}
    /** A placed stamp cell: town-local x, y, z and its quay kind. */
    record Placed(int x, int y, int z, int kind) {}

    private static Map<String, Stamp> stamps;
    private static List<String> specs;

    static synchronized Map<String, Stamp> all() {
        if (stamps == null) {
            try (var in = QuayStamps.class.getResourceAsStream("/data/tradewind_harbor_villages/quay_stamps.json")) {
                load(JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject());
            } catch (Exception e) { throw new IllegalStateException("quay_stamps.json", e); }
        }
        return stamps;
    }

    static List<String> specs() { all(); return specs; }

    static void load(JsonObject root) {
        Map<String, Stamp> m = new HashMap<>();
        List<String> sp = new ArrayList<>();
        Map<String, Integer> idx = new HashMap<>();
        JsonObject st = root.getAsJsonObject("stamps");
        for (String name : new java.util.TreeSet<>(st.keySet())) {
            JsonObject o = st.getAsJsonObject(name);
            List<Cell> cells = new ArrayList<>();
            for (var e : o.getAsJsonArray("cells")) {
                JsonArray c = e.getAsJsonArray();
                String spec = c.get(3).getAsString();
                int i = idx.computeIfAbsent(spec, k -> { sp.add(k); return sp.size() - 1; });
                cells.add(new Cell(c.get(0).getAsInt(), c.get(1).getAsInt(), c.get(2).getAsInt(), spec, i));
            }
            m.put(name, new Stamp(name, "sea".equals(o.get("y").getAsString()), List.copyOf(cells)));
        }
        stamps = m; specs = sp;
    }

    /** The stamp's cells at anchor column {@code anchor}, direction {@code s}, base height {@code base} (sea level or the deck's top block). */
    static List<Placed> place(Stamp st, int anchor, int s, int base) { return place(st, anchor, s, base, Integer.MIN_VALUE, Integer.MAX_VALUE); }

    /** As above, only cells with {@code aMin <= a <= aMax}. */
    static List<Placed> place(Stamp st, int anchor, int s, int base, int aMin, int aMax) {
        List<Placed> out = new ArrayList<>();
        for (Cell c : st.cells()) if (c.a() >= aMin && c.a() <= aMax) out.add(new Placed(anchor + s * c.a(), base + c.h(), c.z(), KIND0 + 2 * c.index() + (s < 0 ? 1 : 0)));
        return out;
    }

    static boolean isStamp(int kind) { return kind >= KIND0; }
    static String spec(int kind) { return specs().get((kind - KIND0) / 2); }
    static int kind(String spec, int s) {
        int i = specs().indexOf(spec);
        if (i < 0) throw new IllegalArgumentException("no such stamp block: " + spec);
        return KIND0 + 2 * i + (s < 0 ? 1 : 0);
    }
    static int sign(int kind) { return ((kind - KIND0) & 1) == 1 ? -1 : 1; }

    /** Block id part and the property map of a spec ({@code role:stone_stairs[f=1,0,half=bottom]}). */
    static String block(String spec) { int b = spec.indexOf('['); return b < 0 ? spec : spec.substring(0, b); }

    static Map<String, String> props(String spec) {
        Map<String, String> m = new HashMap<>();
        int b = spec.indexOf('[');
        if (b < 0) return m;
        String body = spec.substring(b + 1, spec.length() - 1);
        // f=a,z contains a comma: split on commas that start a new key=value
        for (String kv : body.split(",(?=[a-z_]+=)")) { int e = kv.indexOf('='); m.put(kv.substring(0, e), kv.substring(e + 1)); }
        return m;
    }

    /** Local facing (dx, dz) of a spec's {@code f} for a stamp placed in direction {@code s}, or null. */
    static int[] facing(String spec, int s) {
        String f = props(spec).get("f");
        if (f == null) return null;
        String[] p = f.split(",");
        return new int[]{Integer.parseInt(p[0]) * s, Integer.parseInt(p[1])};
    }

    /** His stop-3 river-stage quay: wall run length (last wall column at the tip minus the first at the far end) the middle stamp needs. */
    static final int STAGE_MID_RUN = 45, STUB_MAX_WALLS = 4, STUB_GAP = 6, END_DOCK_REACH = 16;

    /**
     * Where the stamps go in one port town (pure). {@code base}: the quay front as 0.7.22 plans it (before the design rules); {@code docks}: dock
     * heads {x0, x1} (index 0 = the main dock unless {@code stage}); {@code bed}: town-local ground top. Situations, each from one of his stops:
     * every dock head (main: his stop 2 pier, second: his stop 1 pier); a stranded stub (deck run with at most STUB_MAX_WALLS wall columns and
     * STUB_GAP of gap to the neighbouring deck runs; a dock may stand beside it) at its outer end (his stop 1); a wall end with a dock within END_DOCK_REACH inward and none outward (his
     * stop 2); a river-stage quay: both ends by rule ({@link QuayEnd}; his own two are in the file as {@code stage_tip} and {@code stage_far} only for the
     * test that compares the rule with them) and, on a run at least as long as his, his middle stretch. The other end stamps are fitted column by column ({@link Fit#fit}).
     */
    static List<Placed> forTown(List<QuayFront.Cell> base, List<int[]> docks, boolean stage, int sea, int shoreZ, int mid,
                                IntBinaryOperator bed, BiPredicate<Integer, Integer> piece) {
        return forTown(base, docks, stage, sea, shoreZ, mid, bed, piece, Map.of(), new ArrayList<>(), null);
    }

    /** As above; {@code ends} receives {last wall column, direction outward} of every river-stage end that was built: past it the design rules build nothing. {@code landing}: first
     *  and last column of the lower landing, or null.
     *  {@code laneY}: the quay lane's height per column (rows -2..-1), missing where the lane stops short of the deck. */
    static List<Placed> forTown(List<QuayFront.Cell> base, List<int[]> docks, boolean stage, int sea, int shoreZ, int mid,
                                IntBinaryOperator bed, BiPredicate<Integer, Integer> piece, Map<Integer, Integer> laneY, List<int[]> ends, int[] landing) {
        Fit fit = new Fit(base, sea, shoreZ, stage, bed, piece, laneY);
        Map<String, Stamp> st = all();
        List<Placed> out = new ArrayList<>();
        int wallZ = shoreZ - 1;
        if (!stage) for (int i = 0; i < docks.size(); i++) out.addAll(place(st.get(i == 0 ? "dock_main" : "dock_second"), docks.get(i)[0], 1, sea));
        java.util.TreeMap<Integer, Integer> wallY = new java.util.TreeMap<>();
        java.util.TreeSet<Integer> deckCols = new java.util.TreeSet<>();
        for (QuayFront.Cell c : base) {
            int k = c.kind();
            if (k == QuayFront.PAVE || k == QuayFront.WALL || k == QuayFront.POST || k == QuayFront.AGED) deckCols.add(c.x());
            if ((k == QuayFront.WALL || k == QuayFront.POST) && c.z() == wallZ) wallY.merge(c.x(), c.y(), Math::max);
        }
        List<int[]> deckRuns = runs(deckCols), wallRuns = runs(new java.util.TreeSet<>(wallY.keySet()));
        if (stage) {
            for (int[] r : wallRuns) {
                // the ends are worked out where they stand (MM-D770, QuayEnd); his middle stretch is measured from the end away from the town's square
                boolean[] built = new boolean[2];
                for (int e = 0; e < 2; e++) {
                    int s = e == 0 ? -1 : 1, xc = e == 0 ? r[0] : r[1], deckY = wallY.get(xc);
                    int[] lz = landing == null || deckY != sea + 1 || xc - s != landing[e] ? null : landing;   // its cart ramp comes up at the +x end, its floor runs to the other
                    QuayEnd.Site site = new QuayEnd.Site(xc, s, deckY, sea, wallZ, fit::ground, piece, lz == null ? null : Integer.valueOf(e == 1 ? deckY : sea + RiverQuay.LANDING));
                    List<Placed> lane = QuayEnd.laneOn(site, laneY, (x, z) -> fit.deck.containsKey(QuayDesign.key(x, z)));
                    boolean near = false;   // another stretch of quay right past this end
                    for (int k = 1; k <= QuayEnd.reach(deckY, sea) + 1; k++) if (wallY.containsKey(xc + s * k)) near = true;
                    List<Placed> end = near ? List.of() : QuayEnd.build(site);
                    LOG.info("river quay end at column {} ({}): {}", xc, s > 0 ? "+x" : "-x", end.isEmpty() ? near ? "another quay beside it, taper kept" : "no whole end fits, taper kept" : "built");
                    if (!end.isEmpty()) { built[e] = true; ends.add(new int[]{xc, s}); }
                    java.util.Set<Long> own = new java.util.HashSet<>();
                    for (Placed p : end) own.add(QuayDesign.key(p.x(), p.z()));
                    lane.removeIf(p -> own.contains(QuayDesign.key(p.x(), p.z())));
                    out.addAll(lane);
                    out.addAll(end);
                }
                int tip = built[0] && built[1] ? (Math.abs(r[0] - mid) > Math.abs(r[1] - mid) ? 0 : 1) : built[0] ? 0 : 1;
                if (landing != null) fit.ramp = new int[]{landing[1] - RiverQuay.RAMP_COLS + 1, landing[1]};
                if (built[tip] && r[1] - r[0] >= STAGE_MID_RUN) out.addAll(fit.fit(place(st.get("stage_mid"), r[tip], tip == 0 ? -1 : 1, wallY.get(r[tip]), Integer.MIN_VALUE, 0), false, wallY.get(r[tip])));
            }
            return out;
        }
        for (int i = 0; i < deckRuns.size(); i++) {   // stranded stubs (his stop 1)
            int[] r = deckRuns.get(i);
            int walls = 0;
            for (int x = r[0]; x <= r[1]; x++) if (wallY.containsKey(x)) walls++;
            if (walls == 0 || walls > STUB_MAX_WALLS) continue;
            int gapLo = i > 0 ? r[0] - deckRuns.get(i - 1)[1] : Integer.MAX_VALUE, gapHi = i + 1 < deckRuns.size() ? deckRuns.get(i + 1)[0] - r[1] : Integer.MAX_VALUE;
            if (gapLo < STUB_GAP || gapHi < STUB_GAP) continue;
            int s = gapLo >= gapHi ? -1 : 1, xe = s < 0 ? r[0] : r[1];
            int top = Integer.MIN_VALUE;
            for (int x = r[0]; x <= r[1]; x++) if (wallY.containsKey(x)) top = Math.max(top, wallY.get(x));
            out.addAll(fit.fit(place(st.get("end_stub"), xe, s, top)));
            for (int x = r[0]; x <= r[1]; x++) wallY.remove(x);   // a stub's ends get nothing else
        }
        for (int[] r : runs(new java.util.TreeSet<>(wallY.keySet()))) for (int e = 0; e < 2; e++) {   // ends near a dock (his stop 2)
            int s = e == 0 ? -1 : 1, xc = e == 0 ? r[0] : r[1];
            boolean inward = false, outward = false;
            for (int k = 1; k <= END_DOCK_REACH; k++) { if (QuayFront.inDock(docks, xc - s * k, 0)) inward = true; }
            for (int k = 1; k <= 3; k++) if (QuayFront.inDock(docks, xc + s * k, 0)) outward = true;
            if (inward && !outward) out.addAll(fit.fit(place(st.get("end_dock"), xc, s, wallY.get(xc))));
        }
        return out;
    }

    /** A stamp that loses more than this share of its solid columns is not placed at all: the design rules build that end instead of a torn piece of his. */
    static final double MAX_LOST = 0.4;
    /** Soil he laid beside a tip is carried on at most this much fill. */
    static final int SOIL_FILL = 4;
    /** His sand is the beach under a stub's stone cap (dry sand 1 to 2 below it), not a fill: over deeper ground it would stand in the water as a box. */
    static final int SAND_FILL = 2;

    static boolean isOpen(String block) { return block.equals("minecraft:air") || block.equals("minecraft:water"); }
    static boolean isSoil(String block) { return block.equals("minecraft:dirt") || block.equals("role:path"); }
    static boolean isFixture(String block) { return block.equals("role:fence") || block.equals("role:wall") || block.equals("minecraft:lantern"); }
    /** Whether the generator fills under this cell down to the bed: stone and soil, unless he left it open underneath. */
    static boolean filled(String spec) {
        String b = block(spec);
        return !props(spec).containsKey("open") && (b.equals("role:stone") || b.equals("role:stone_aged") || b.equals("role:stone_stairs") || isSoil(b) || b.equals("minecraft:sand"));
    }

    /** Fits a placed stamp to the ground and buildings of the town it lands in (pure). */
    static final class Fit {
        private final int sea, shoreZ;
        private final boolean stage;
        private final Map<Integer, Integer> laneY;
        private final IntBinaryOperator bed;
        private final BiPredicate<Integer, Integer> piece;
        private final Map<Long, Integer> deck = new HashMap<>();   // the quay's own columns: top y (graded by the quay, so the natural ground there does not count)

        private final Map<Long, Integer> filled = new HashMap<>();
        private int[] ramp;   // columns of the landing's cart ramp

        Fit(List<QuayFront.Cell> base, int sea, int shoreZ, boolean stage, IntBinaryOperator bed, BiPredicate<Integer, Integer> piece, Map<Integer, Integer> laneY) {
            this.laneY = laneY;
            this.sea = sea; this.shoreZ = shoreZ; this.stage = stage; this.bed = bed; this.piece = piece;
            for (QuayFront.Cell c : base) {
                int k = c.kind();
                if (k == QuayFront.FILL) filled.merge(QuayDesign.key(c.x(), c.z()), c.y(), Math::max);
                if (k == QuayFront.PAVE || k == QuayFront.WALL || k == QuayFront.POST) deck.merge(QuayDesign.key(c.x(), c.z()), c.y(), Math::max);   // not the taper: it follows the ground
            }
        }

        /** The ground as the town leaves it: the natural top, or the bank the quay front fills up there. */
        int ground(int x, int z) { return Math.max(bed.applyAsInt(x, z), filled.getOrDefault(QuayDesign.key(x, z), Integer.MIN_VALUE)); }

        /** The quay wall's front at this column is land (at or over the water plane), so a flight, bollard or post at the water's edge has no water to serve. */
        private boolean dryFront(int x) { return bed.applyAsInt(x, shoreZ) >= sea && bed.applyAsInt(x, shoreZ + 2) >= sea; }

        List<Placed> fit(List<Placed> stamp) { return fit(stamp, true, 0); }

        /** {@code whole}: one shape (an end), dropped when too much of it is lost; the middle stretch is separate flights, posts and kerb pieces, each good without the others.
         *  {@code deckY}: the deck height the middle stretch was placed at: a column where the quay is graded higher or lower is not his (157,42: his cut-outs left pits in a deck a block up). */
        List<Placed> fit(List<Placed> stamp, boolean whole, int deckY) {
            Map<Long, List<Placed>> cols = new java.util.LinkedHashMap<>();
            for (Placed p : stamp) cols.computeIfAbsent(QuayDesign.key(p.x(), p.z()), k -> new ArrayList<>()).add(p);
            List<Placed> out = new ArrayList<>();
            int solid = 0, lost = 0, dry = 0, sandy = 0;
            for (List<Placed> col : cols.values()) {
                int top = col.stream().filter(p -> block(spec(p.kind())).equals("minecraft:sand")).mapToInt(Placed::y).max().orElse(Integer.MIN_VALUE);
                if (top == Integer.MIN_VALUE) continue;
                sandy++;
                if (bed.applyAsInt(col.get(0).x(), col.get(0).z()) >= top - SAND_FILL) dry++;
            }
            boolean beach = dry * 2 > sandy;   // most of his sand lies on dry ground here too
            for (var e : cols.entrySet()) {
                List<Placed> col = e.getValue();
                if (beach && deepSand(col, deck.get(e.getKey()))) continue;   // not a loss: his beach ends where the shore does here (99,4: a six-long box of sand stood in deep water)
                boolean build = col.stream().anyMatch(p -> !isOpen(block(spec(p.kind()))));
                if (build) solid++;
                boolean onRamp = ramp != null && col.get(0).x() >= ramp[0] && col.get(0).x() <= ramp[1];   // the landing's way up comes onto the deck there
                boolean level = whole || !onRamp && Integer.valueOf(deckY).equals(deck.get(QuayDesign.key(col.get(0).x(), shoreZ - 1)));
                if (level && keep(col, deck.get(e.getKey()), beach)) out.addAll(col); else if (build) lost++;
            }
            if (!whole) dropTorn(stamp, out);
            boolean drop = whole && lost > MAX_LOST * solid;
            LOG.debug("stamp fit: {} of {} solid columns kept{}", solid - lost, solid, drop ? ", dropped" : "");
            if (drop) return List.of();
            if (beach) shoreEdge(out);
            lane(out);
            return supported(out);
        }

        /** The middle stretch: a flight or ghat that lost a column goes as a whole, its posts too, so no post is left marking stairs that are not there (157,42). */
        private void dropTorn(List<Placed> stamp, List<Placed> kept) {
            java.util.Set<Long> left = new java.util.HashSet<>();
            for (Placed p : kept) left.add(QuayDesign.key(p.x(), p.z()));
            for (int[] g : ways(stamp, shoreZ)) {
                java.util.function.Predicate<Placed> in = p -> p.x() >= g[0] && p.x() <= g[1] && p.z() >= shoreZ - 3;
                if (stamp.stream().anyMatch(p -> in.test(p) && isWay(p, shoreZ) && !left.contains(QuayDesign.key(p.x(), p.z())))) kept.removeIf(in);
            }
        }

        /** A sand column off the deck whose ground lies deeper than sand may fill. */
        private boolean deepSand(List<Placed> col, Integer deckY) {
            int top = col.stream().filter(p -> block(spec(p.kind())).equals("minecraft:sand")).mapToInt(Placed::y).max().orElse(Integer.MIN_VALUE);
            return deckY == null && top != Integer.MIN_VALUE && bed.applyAsInt(col.get(0).x(), col.get(0).z()) < top - SAND_FILL;
        }

        private static int kind(String spec) { return QuayStamps.kind(spec, 1); }

        /** His stub's sand joins a beach on the land side. Where most of its rim stands in the water instead (99,4), the rim steps down to the waterline, so it reads as a spit and not as a box. */
        private void shoreEdge(List<Placed> cells) {
            Map<Long, Integer> sand = new HashMap<>();
            for (Placed p : cells) if (block(spec(p.kind())).equals("minecraft:sand")) sand.merge(QuayDesign.key(p.x(), p.z()), p.y(), Math::max);
            java.util.Set<Long> rim = new java.util.HashSet<>();
            int open = 0, all = 0;
            for (Placed p : cells) {
                long k = QuayDesign.key(p.x(), p.z());
                if (!Integer.valueOf(p.y()).equals(sand.get(k))) continue;
                for (int[] d : new int[][]{{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) {
                    int nx = p.x() + d[0], nz = p.z() + d[1];
                    if (sand.containsKey(QuayDesign.key(nx, nz)) || deck.containsKey(QuayDesign.key(nx, nz))) continue;
                    all++;
                    if (bed.applyAsInt(nx, nz) < sea - 1) { open++; rim.add(k); }
                }
            }
            if (open * 2 <= all) return;
            int air = kind("minecraft:air");
            cells.replaceAll(p -> rim.contains(QuayDesign.key(p.x(), p.z())) && p.y() > sea - 1 ? new Placed(p.x(), p.y(), p.z(), air) : p);
            for (long k : rim) {   // a rim column that only had its top block of sand still needs the one at the waterline
                int x = (int) (k >> 32), z = (int) k;
                if (cells.stream().noneMatch(p -> p.x() == x && p.z() == z && p.y() == sea - 1)) cells.add(new Placed(x, sea - 1, z, kind("minecraft:sand")));
            }
        }

        /** His kerb runs beside the lane: a kerb column at another height than the lane there goes (ours follows it), and where the lane stops short of the deck it runs on. */
        private void lane(List<Placed> cells) {
            if (laneY.isEmpty()) return;
            Map<Integer, Integer> kerb = new java.util.TreeMap<>();
            for (Placed p : cells) if (p.z() == QuayDesign.KERB_Z && block(spec(p.kind())).startsWith("role:stone")) kerb.merge(p.x(), p.y(), Math::max);
            cells.removeIf(p -> (p.z() == QuayDesign.KERB_Z || p.z() == QuayDesign.KERB_Z - 1) && kerb.containsKey(p.x()) && laneY.containsKey(p.x()) && !laneY.get(p.x()).equals(kerb.get(p.x())));
            java.util.Set<Long> taken = new java.util.HashSet<>();
            for (Placed p : cells) taken.add(QuayDesign.key(p.x(), p.z()));
            for (var e : kerb.entrySet()) {
                int x = e.getKey(), y = e.getValue();
                if (laneY.containsKey(x) || !deck.containsKey(QuayDesign.key(x, shoreZ - 1))) continue;
                for (int z = QuayDesign.KERB_Z + 1; z < 0; z++) {
                    int g = bed.applyAsInt(x, z);
                    if (!taken.contains(QuayDesign.key(x, z)) && !deck.containsKey(QuayDesign.key(x, z)) && !piece.test(x, z) && g <= y && g >= y - SOIL_FILL) cells.add(new Placed(x, y, z, kind("role:path")));
                }
            }
        }

        private boolean keep(List<Placed> col, Integer deckY, boolean beach) {
            int x = col.get(0).x(), z = col.get(0).z(), top = Integer.MIN_VALUE, soil = Integer.MIN_VALUE, sand = Integer.MIN_VALUE;
            if (piece.test(x, z)) return false;
            if (z >= shoreZ - 4 && dryFront(x)) return false;
            for (Placed p : col) {
                String b = block(spec(p.kind()));
                if (!isOpen(b)) top = Math.max(top, p.y());
                if (isSoil(b)) soil = Math.max(soil, p.y());
                if (b.equals("minecraft:sand")) sand = Math.max(sand, p.y());
            }
            int g = bed.applyAsInt(x, z);
            if (sand != Integer.MIN_VALUE && !beach) return false;
            if (deckY != null) return true;
            if (top != Integer.MIN_VALUE && g > top) return false;                       // it would lie under the ground
            return soil == Integer.MIN_VALUE || g >= soil - SOIL_FILL;                   // no earth pillar out in the water
        }

        /** Without fences, bollards and lanterns whose footing was not kept (lowest first, so a post goes as a whole). */
        private List<Placed> supported(List<Placed> cells) {
            List<Placed> sorted = new ArrayList<>(cells);
            sorted.sort(java.util.Comparator.comparingInt(Placed::y));
            java.util.Set<String> open = new java.util.HashSet<>(), solid = new java.util.HashSet<>();
            List<Placed> out = new ArrayList<>();
            for (Placed p : sorted) {
                String b = block(spec(p.kind())), at = p.x() + "," + p.y() + "," + p.z(), below = p.x() + "," + (p.y() - 1) + "," + p.z();
                if (isFixture(b)) {
                    Integer d = deck.get(QuayDesign.key(p.x(), p.z()));
                    boolean berth = stage && p.z() >= shoreZ && p.z() <= shoreZ + 1 && deck.containsKey(QuayDesign.key(p.x(), shoreZ - 1));   // the lower landing stands along the wall
                    boolean footing = solid.contains(below) || berth || !open.contains(below) && (d != null ? p.y() - 1 <= d + 3 : bed.applyAsInt(p.x(), p.z()) >= p.y() - 1);
                    if (!footing) continue;
                    if (berth && !solid.contains(below)) { out.add(new Placed(p.x(), p.y() - 1, p.z(), kind("role:stone"))); solid.add(below); }   // it stood on his landing's stone; a shorter quay has none there
                }
                (isOpen(b) ? open : solid).add(at);
                out.add(p);
            }
            return out;
        }
    }

    /** A stamped stair, or a post beside it, in the wall row or the deck rows behind it: part of a way down to the water. */
    static boolean isWay(Placed p, int shoreZ) {
        String b = block(spec(p.kind()));
        return p.z() >= shoreZ - 3 && p.z() < shoreZ && (b.equals("role:stone_stairs") || b.equals("role:fence"));
    }

    /** Column ranges {x0, x1} of the stamped ways down, posts included. */
    static List<int[]> ways(List<Placed> stamps, int shoreZ) {
        java.util.TreeSet<Integer> xs = new java.util.TreeSet<>();
        for (Placed p : stamps) if (isWay(p, shoreZ)) xs.add(p.x());
        return runs(xs);
    }

    /** The fallback design left standing beside the stamps: a ghat, edge flight or post that a stamp's stretch (its columns and {@code REACH} either side) touches goes as a
     *  whole, and {@code restore} names the base quay cells it had replaced, to be put back (MM-526: a ghat's lantern post was left alone on the deck at his stop 3). */
    static final int REACH = 4;

    static List<QuayFront.Cell> clearDesign(List<QuayFront.Cell> design, List<Placed> stamps, List<int[]> ends, java.util.Set<Long> restore, int shoreZ) {
        java.util.Set<Integer> xs = new java.util.HashSet<>();
        java.util.Set<Long> under = new java.util.HashSet<>();
        for (Placed p : stamps) under.add(QuayDesign.key(p.x(), p.z()));
        for (int[] w : ways(stamps, shoreZ)) for (int x = w[0] - REACH; x <= w[1] + REACH; x++) xs.add(x);
        Map<Long, QuayFront.Cell> cut = new HashMap<>();
        java.util.ArrayDeque<Long> queue = new java.util.ArrayDeque<>();
        for (QuayFront.Cell c : design) if (QuayDesign.isGhat(c.kind()) || c.kind() == QuayDesign.EDGE) {
            cut.put(QuayDesign.key(c.x(), c.z()), c);
            if (xs.contains(c.x()) || under.contains(QuayDesign.key(c.x(), c.z()))) queue.add(QuayDesign.key(c.x(), c.z()));
        }
        java.util.Set<Long> gone = new java.util.HashSet<>();
        while (!queue.isEmpty()) {
            long k = queue.poll();
            QuayFront.Cell c = cut.get(k);
            if (c == null || !gone.add(k)) continue;
            for (int dx = -1; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++) queue.add(QuayDesign.key(c.x() + dx, c.z() + dz));
        }
        restore.addAll(gone);
        List<QuayFront.Cell> out = new ArrayList<>();
        for (QuayFront.Cell c : design) {
            long k = QuayDesign.key(c.x(), c.z());
            if (gone.contains(k)) continue;
            // under his own cells the base quay comes back (a stamp cell is one block, not the wall below it); past an end that has his shape, nothing of ours
            if (under.contains(k) || ends.stream().anyMatch(e -> (c.x() - e[0]) * e[1] >= 1 && (c.x() - e[0]) * e[1] <= 2 * QuayDesign.LANE_RAMP)) { restore.add(k); continue; }
            out.add(c.kind() == QuayDesign.BLOCK_POST && xs.contains(c.x()) ? new QuayFront.Cell(c.x(), c.z(), c.y(), QuayDesign.BLOCK) : c);
        }
        return out;
    }

    /** A wall bollard whose own wall block a stamp takes away (a flight he cut into the wall) goes too: it hung in the air over the steps (MM-526, seen at 87,72). */
    static void cutPosts(List<QuayFront.Cell> quay, List<Placed> stamps) {
        java.util.Set<String> open = new java.util.HashSet<>();
        for (Placed p : stamps) if (isOpen(block(spec(p.kind())))) open.add(p.x() + "," + p.y() + "," + p.z());
        quay.replaceAll(q -> q.kind() == QuayFront.POST && open.contains(q.x() + "," + q.y() + "," + q.z()) ? new QuayFront.Cell(q.x(), q.z(), q.y(), QuayFront.WALL) : q);
    }

    private static List<int[]> runs(java.util.SortedSet<Integer> xs) {
        List<int[]> out = new ArrayList<>();
        for (int x : xs) { if (!out.isEmpty() && out.get(out.size() - 1)[1] == x - 1) out.get(out.size() - 1)[1] = x; else out.add(new int[]{x, x}); }
        return out;
    }
}
