package io.github.connerkward.ports;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureStart;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;

/**
 * The port's share of the context style rules (data/tradewind/bridge_look.json, docs/design/2026-12-09-context-style-rules.md;
 * canal-towns StyleRules is the full reader): the village's size tier from its building count caps the port tier (a hamlet gets at
 * most a T1 landing, a village T2, towns and cities T3). The look is the village palette, as before.
 */
final class PortStyle {
    private PortStyle() {}
    private static volatile JsonObject rules;
    /** Pool elements that are not buildings: streets, decoration, mobs, terminators. */
    private static final Pattern NOT_BUILDING = Pattern.compile("street|road|terminator|decor|villager|golem|animal|/cat|lamp|path|bridge|feature|well_bottom");

    static JsonObject rules() {
        JsonObject r = rules;
        if (r == null) {
            try (InputStream in = PortStyle.class.getResourceAsStream("/data/tradewind/bridge_look.json")) {
                r = rules = in == null ? new JsonObject() : JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject();
            } catch (java.io.IOException | RuntimeException e) {
                com.mojang.logging.LogUtils.getLogger().warn("[ports] bridge_look.json unreadable, no size cap on port tiers: {}", e.toString());
                r = rules = new JsonObject();
            }
        }
        return r;
    }

    /** A mining town (chunk slices of one planned blob, no jigsaw buildings to count) takes the size of a village. */
    static final int MINE_TOWN_BUILDINGS = 20;

    static int buildings(StructureStart ss) {
        int n = 0;
        for (StructurePiece pc : ss.getPieces())
            if (pc instanceof PoolElementStructurePiece pe && !NOT_BUILDING.matcher(pe.getElement().toString()).find()) n++;
        return n;
    }

    static String sizeOf(int buildings) {
        JsonObject s = rules().getAsJsonObject("size");
        if (s == null) return "city";
        return buildings <= s.get("hamlet").getAsInt() ? "hamlet" : buildings <= s.get("village").getAsInt() ? "village"
                : buildings <= s.get("town").getAsInt() ? "town" : "city";
    }

    /** The highest port tier a village of this many buildings takes (3 when the table is missing). */
    static int maxTier(int buildings) {
        JsonObject p = rules().getAsJsonObject("ports");
        return p == null ? 3 : p.getAsJsonObject("maxTier").get(sizeOf(buildings)).getAsInt();
    }
}
