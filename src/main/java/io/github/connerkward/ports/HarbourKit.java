package io.github.connerkward.ports;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.DoubleTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.world.entity.EntityType;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.ServerLevelAccessor;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager;
import net.minecraft.tags.FluidTags;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The harbour kit (Q72 A): templates written by tools/gen_harbour.py under data/tradewind_harbor_villages/structure/harbour/ and their sidecar
 * harbour/pieces.json. All templates are in plains base blocks; {@link PaletteSwapProcessor} restyles them per village.
 * Shared by {@link HarbourQuarter} (a village's waterfront) and {@link PortTown} (the port town structure).
 */
final class HarbourKit {
    private HarbourKit() {}

    /** A building / square: template size, body box (graded footprint) and the cell outside its door, all template-local. */
    record Piece(String id, int sx, int sy, int sz, int bx, int bz, int bw, int bd, int doorX, int doorZ, int wetFrom,
                 int[] boat, int beds, int villagers, String job, List<int[]> pilings) {}

    /** A dock head: same footprint / shoreZ / berth as the port template of its tier. */
    record Dock(String id, int sx, int sy, int sz, int shoreZ, List<int[]> pilings, List<int[]> stonePilings) {}

    private static Map<String, Piece> pieces;
    private static Map<String, Dock> docks;

    private static synchronized void load() {
        if (pieces != null) return;
        try (var in = HarbourKit.class.getResourceAsStream("/data/tradewind_harbor_villages/structure/harbour/pieces.json")) {
            JsonObject o = JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject();
            Map<String, Piece> p = new HashMap<>();
            for (var e : o.getAsJsonObject("pieces").entrySet()) {
                JsonObject m = e.getValue().getAsJsonObject();
                JsonArray size = m.getAsJsonArray("size"), body = m.getAsJsonArray("body"), door = m.getAsJsonArray("door");
                int[] boat = m.has("boat") ? new int[]{m.getAsJsonArray("boat").get(0).getAsInt(), m.getAsJsonArray("boat").get(1).getAsInt()} : null;
                p.put(e.getKey(), new Piece(e.getKey(), size.get(0).getAsInt(), size.get(1).getAsInt(), size.get(2).getAsInt(),
                        body.get(0).getAsInt(), body.get(1).getAsInt(), body.get(2).getAsInt(), body.get(3).getAsInt(),
                        door.get(0).getAsInt(), door.get(1).getAsInt(), m.has("wetFrom") ? m.get("wetFrom").getAsInt() : -1, boat,
                        m.get("beds").getAsInt(), m.get("villagers").getAsInt(), m.get("job").isJsonNull() ? null : m.get("job").getAsString(), ints(m.getAsJsonArray("pilings"))));
            }
            Map<String, Dock> d = new HashMap<>();
            for (var e : o.getAsJsonObject("docks").entrySet()) {
                JsonObject m = e.getValue().getAsJsonObject();
                JsonArray size = m.getAsJsonArray("size");
                d.put(e.getKey(), new Dock(e.getKey(), size.get(0).getAsInt(), size.get(1).getAsInt(), size.get(2).getAsInt(), m.get("shoreZ").getAsInt(),
                        ints(m.getAsJsonArray("pilings")), ints(m.getAsJsonArray("stonePilings"))));
            }
            docks = d;
            pieces = p;
        } catch (Exception ex) {
            throw new IllegalStateException("harbour kit sidecar", ex);
        }
    }

    private static List<int[]> ints(JsonArray a) {
        List<int[]> out = new ArrayList<>();
        if (a == null) return out;
        for (JsonElement el : a) {
            JsonArray r = el.getAsJsonArray();
            int[] v = new int[r.size()];
            for (int i = 0; i < v.length; i++) v[i] = r.get(i).getAsInt();
            out.add(v);
        }
        return out;
    }

    static Piece piece(String id) { load(); return pieces.get(id); }

    static Dock dock(int tier) { load(); return docks.get("dock_t" + Math.max(1, Math.min(3, tier))); }

    /** The dock head or river quay of a plan id ({@code port_t2_plains} -> dock_t2, {@code quay_t2_plains} -> quay_t2). */
    static Dock dockFor(String planId) {
        load();
        return docks.get((planId.startsWith("quay_") ? "quay_t" : "dock_t") + Math.max(1, Math.min(3, planId.charAt(6) - '0')));
    }

    static StructureTemplate template(StructureTemplateManager m, String id) {
        return m.getOrCreate(ResourceLocation.fromNamespaceAndPath(PortsMod.MODID, "harbour/" + id));
    }

    /** World position of a template-local (x, z) for a template placed at {@code at} with {@code rot}. */
    static BlockPos world(int lx, int ly, int lz, BlockPos at, Rotation rot) {
        return StructureTemplate.transform(new BlockPos(lx, ly, lz), Mirror.NONE, rot, BlockPos.ZERO).offset(at);
    }

    /** Places a kit template with the village palette; {@code clip} limits it to one chunk (worldgen) or null. */
    static boolean place(ServerLevelAccessor level, StructureTemplateManager m, String id, BlockPos at, Rotation rot, String palette, BoundingBox clip) {
        StructurePlaceSettings ps = new StructurePlaceSettings().setRotation(rot).addProcessor(new PaletteSwapProcessor(palette));   // its only entities are the tavern's cushions
        Cranes.apply(ps, id);
        if (clip != null) ps.setBoundingBox(clip);
        return template(m, id).placeInWorld(level, at, at, ps, level.getRandom(), 2);
    }

    /** Extends piling columns (template-local {x, z, topY}) down to the seabed with {@code block}; only inside {@code clip} when set. */
    static int extendPilings(ServerLevelAccessor level, List<int[]> piles, BlockPos at, Rotation rot, Block block, BoundingBox clip) {
        int n = 0;
        for (int[] a : piles) {
            BlockPos base = world(a[0], 0, a[1], at, rot);   // piles start under the template floor (y0)
            if (clip != null && !clip.isInside(base.getX(), clip.minY(), base.getZ())) continue;
            for (int y = base.getY() - 1; y > base.getY() - 40 && y > level.getMinBuildHeight(); y--) {
                BlockPos bp = new BlockPos(base.getX(), y, base.getZ());
                BlockState s = level.getBlockState(bp);
                if (s.isAir() || s.getFluidState().is(FluidTags.WATER) || s.canBeReplaced()) { level.setBlock(bp, block.defaultBlockState(), 2); n++; }
                else break;
            }
        }
        return n;
    }

    /** A cushion one can sit on (MM-D783), on the step of the stair or slab at {@code pos}: VanillaBackport's entity, nothing without that mod. */
    static void cushion(ServerLevelAccessor level, BlockPos pos, String color) {
        CompoundTag tag = new CompoundTag();
        tag.putString("id", "minecraft:cushion");
        tag.putString("color", color);
        ListTag at = new ListTag();
        for (double d : new double[]{pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5}) at.add(DoubleTag.valueOf(d));
        tag.put("Pos", at);
        tag.putInt("TileX", pos.getX()); tag.putInt("TileY", pos.getY()); tag.putInt("TileZ", pos.getZ());
        if (BuiltInRegistries.ENTITY_TYPE.containsKey(ResourceLocation.withDefaultNamespace("cushion"))) EntityType.create(tag, level.getLevel()).ifPresent(level::addFreshEntity);
    }

    static Block role(String palette, String role) {
        String b = Palettes.roles(palette).get(role);
        return b == null ? Blocks.COBBLESTONE : Palettes.block(b);
    }
}
