package io.github.connerkward.ports;

import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.LongArrayTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.saveddata.SavedData;

import java.util.ArrayList;
import java.util.List;

/**
 * Size-rated maritime graph: port nodes + water routes (+ the placement queue and processed-village set).
 * Village identity is the structure-start chunk long (caravan-roads/docs/GRAPH_CONTRACT.md), the same key Country Roads
 * uses, so the shared graph needs no position matching.
 */
public class PortSavedData extends SavedData {
    public static final String NAME = "tradewind_harbors_graph";
    public static final SavedData.Factory<PortSavedData> FACTORY = new SavedData.Factory<>(PortSavedData::new, PortSavedData::load, null);

    /**
     * A port at a village. villageKey = structure-start chunk long; quay = shoreline the structure is anchored to.
     * placed = the structure is in the world (only placed ports are published as water-adjacent villages).
     */
    public record Node(long villageKey, String structure, BlockPos village, BlockPos quay, BlockPos waterAnchor, int tier,
                       String style, String biome, boolean placed) {}

    /**
     * A water route from a port's water anchor to a target village's water anchor. fromKey/toKey are the two villages'
     * structure-start chunk longs; toVillage is the target village position (placement candidate centre or port village).
     * maxVesselClass == tier of the bottleneck (1 boat, 2 Small Ship, 3 Sable hull).
     *
     * <p>verified: {@link #UNVERIFIED} = solver (noise-terrain) prediction only; {@link #VERIFIED} = re-measured on the
     * generated chunks along every block of the polyline by {@link RouteVerifier}, which then owns width/depth/class/line;
     * {@link #REJECTED} = some block of every re-route was not open water of class >= 1. Only VERIFIED routes between two
     * PLACED ports are published as WATER edges (GRAPH_CONTRACT.md).
     */
    public record Route(long fromKey, long toKey, BlockPos toVillage, BlockPos from, BlockPos to, int bottleneckWidth,
                        int bottleneckDepth, int maxVesselClass, int lengthBlocks, List<BlockPos> polyline, int verified) {
        public static final int UNVERIFIED = 0, VERIFIED = 1, REJECTED = -1;
    }

    /** Port waiting for its chunks to be placed. */
    public record Pending(BlockPos origin, int rotation, String structure, BlockPos quay) {}

    public final List<Node> nodes = new ArrayList<>();
    public final List<Route> routes = new ArrayList<>();
    public final List<Pending> pending = new ArrayList<>();
    /** Start-chunk longs of villages already evaluated (port or not) — each village is decided once. */
    public final LongOpenHashSet processed = new LongOpenHashSet();

    /** A placed river mill ({@link RiverMill}): its village, origin/rotation/style and its whole x/z/y box (also a ports no-build box). */
    public record Mill(long villageKey, BlockPos origin, int rotation, String style, BlockPos wheel, BoundingBox box) {}
    public final List<Mill> mills = new ArrayList<>();
    /** Start-chunk longs of villages already decided for a river mill (placed or not) - each village is decided once. */
    public final LongOpenHashSet millDone = new LongOpenHashSet();
    /** Start-chunk longs of adopted harbours already decided for a dock of ports' own ({@link AdoptedDocks}): queued or skipped, once each. */
    public final LongOpenHashSet adoptedDocks = new LongOpenHashSet();
    /** Q195 A: villages standing on open water that were adopted as harbours ({@link WaterVillageDressing}); {@code dressedWater} = already given posts/board/ship. */
    public final LongOpenHashSet waterVillages = new LongOpenHashSet(), dressedWater = new LongOpenHashSet();

    public static PortSavedData get(ServerLevel level) {
        return PortsMod.savedData(level, FACTORY, NAME, "ports_graph");
    }

    public static PortSavedData load(CompoundTag tag, HolderLookup.Provider registries) {
        PortSavedData d = new PortSavedData();
        for (long l : tag.getLongArray("processed")) d.processed.add(l);
        for (long l : tag.getLongArray("millDone")) d.millDone.add(l);
        for (long l : tag.getLongArray("adoptedDocks")) d.adoptedDocks.add(l);
        for (long l : tag.getLongArray("waterVillages")) d.waterVillages.add(l);
        for (long l : tag.getLongArray("dressedWater")) d.dressedWater.add(l);
        for (Tag t : tag.getList("mills", Tag.TAG_COMPOUND)) {
            CompoundTag c = (CompoundTag) t;
            int[] b = c.getIntArray("box");
            d.mills.add(new Mill(c.getLong("vkey"), pos(c, "origin"), c.getInt("rot"), c.getString("style"), pos(c, "wheel"),
                    new BoundingBox(b[0], b[1], b[2], b[3], b[4], b[5])));
        }
        for (Tag t : tag.getList("nodes", Tag.TAG_COMPOUND)) {
            CompoundTag c = (CompoundTag) t;
            d.nodes.add(new Node(c.getLong("vkey"), c.getString("structure"), pos(c, "village"), pos(c, "quay"), pos(c, "anchor"),
                    c.getInt("tier"), c.getString("style"), c.getString("biome"), c.getBoolean("placed")));
        }
        for (Tag t : tag.getList("routes", Tag.TAG_COMPOUND)) {
            CompoundTag c = (CompoundTag) t;
            List<BlockPos> line = new ArrayList<>();
            for (long l : c.getLongArray("line")) line.add(BlockPos.of(l));
            d.routes.add(new Route(c.getLong("fromKey"), c.getLong("toKey"), pos(c, "toVillage"), pos(c, "from"), pos(c, "to"),
                    c.getInt("width"), c.getInt("depth"), c.getInt("class"), c.getInt("length"), line, c.getInt("verified")));
        }
        for (Tag t : tag.getList("pending", Tag.TAG_COMPOUND)) {
            CompoundTag c = (CompoundTag) t;
            d.pending.add(new Pending(pos(c, "origin"), c.getInt("rot"), c.getString("structure"), pos(c, "quay")));
        }
        return d;
    }

    @Override
    public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        tag.put("processed", new LongArrayTag(processed.toLongArray()));
        tag.put("millDone", new LongArrayTag(millDone.toLongArray()));
        tag.put("adoptedDocks", new LongArrayTag(adoptedDocks.toLongArray()));
        tag.put("waterVillages", new LongArrayTag(waterVillages.toLongArray()));
        tag.put("dressedWater", new LongArrayTag(dressedWater.toLongArray()));
        ListTag ml = new ListTag();
        for (Mill m : mills) {
            CompoundTag c = new CompoundTag();
            c.putLong("vkey", m.villageKey());
            put(c, "origin", m.origin());
            c.putInt("rot", m.rotation());
            c.putString("style", m.style());
            put(c, "wheel", m.wheel());
            BoundingBox b = m.box();
            c.putIntArray("box", new int[]{b.minX(), b.minY(), b.minZ(), b.maxX(), b.maxY(), b.maxZ()});
            ml.add(c);
        }
        tag.put("mills", ml);
        ListTag n = new ListTag();
        for (Node x : nodes) {
            CompoundTag c = new CompoundTag();
            c.putLong("vkey", x.villageKey());
            c.putString("structure", x.structure());
            put(c, "village", x.village());
            put(c, "quay", x.quay());
            put(c, "anchor", x.waterAnchor());
            c.putInt("tier", x.tier());
            c.putString("style", x.style());
            c.putString("biome", x.biome());
            c.putBoolean("placed", x.placed());
            n.add(c);
        }
        tag.put("nodes", n);
        ListTag r = new ListTag();
        for (Route x : routes) {
            CompoundTag c = new CompoundTag();
            c.putLong("fromKey", x.fromKey());
            c.putLong("toKey", x.toKey());
            put(c, "toVillage", x.toVillage());
            put(c, "from", x.from());
            put(c, "to", x.to());
            c.putInt("width", x.bottleneckWidth());
            c.putInt("depth", x.bottleneckDepth());
            c.putInt("class", x.maxVesselClass());
            c.putInt("length", x.lengthBlocks());
            c.putInt("verified", x.verified());
            LongArrayList line = new LongArrayList();
            for (BlockPos p : x.polyline()) line.add(p.asLong());
            c.put("line", new LongArrayTag(line));
            r.add(c);
        }
        tag.put("routes", r);
        ListTag p = new ListTag();
        for (Pending x : pending) {
            CompoundTag c = new CompoundTag();
            put(c, "origin", x.origin());
            c.putInt("rot", x.rotation());
            c.putString("structure", x.structure());
            put(c, "quay", x.quay());
            p.add(c);
        }
        tag.put("pending", p);
        return tag;
    }

    private static void put(CompoundTag c, String k, BlockPos p) { c.putLong(k, p.asLong()); }
    private static BlockPos pos(CompoundTag c, String k) { return BlockPos.of(c.getLong(k)); }
}
