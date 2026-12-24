package io.github.connerkward.ports;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.Block;
import net.neoforged.fml.ModList;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * The shared village style table (data/tradewind/palettes, bundled into this jar by build.gradle; docs/research/2026-12-08-style-compat.md).
 * {@link #styleId} resolves a style by village structure id first, jigsaw pool names second, biome third; {@link #blockMap} turns a style's
 * roles into the base-block swap the {@link PaletteSwapProcessor} applies to the plains base templates. Java twin of tools/style-compat/palette.py.
 */
final class Palettes {
    private Palettes() {}

    private static final String DIR = "/data/tradewind/palettes/";
    /** Old saved ids (port_t2_swamp ...) whose style name is not in the shared table. */
    private static final Map<String, String> LEGACY = Map.of("swamp", "taiga");

    /** Block of the plains base templates (ports + river mill) -> the shared role that replaces it. "roof_block" is derived from the roof role. */
    static final Map<String, String> BASE_ROLES = new LinkedHashMap<>();
    static {
        String[][] m = {
                {"oak_planks", "planks"}, {"oak_log", "log"}, {"stripped_oak_log", "stripped_log"}, {"oak_slab", "slab"}, {"oak_stairs", "stairs"},
                {"oak_fence", "fence"}, {"oak_door", "door"}, {"oak_trapdoor", "trapdoor"}, {"cobblestone", "stone"}, {"mossy_cobblestone", "stone_aged"},
                {"stone_bricks", "stone_alt"}, {"light_gray_terracotta", "accent"}, {"spruce_stairs", "roof"}, {"spruce_slab", "roof_slab"},
                {"spruce_planks", "roof_block"}, {"grass_block", "ground"}, {"dirt_path", "path"},
                {"cobblestone_stairs", "stone_stairs"}, {"cobblestone_slab", "stone_slab"}, {"cobblestone_wall", "wall"}};
        for (String[] e : m) BASE_ROLES.put(e[0], e[1]);
    }

    private record Rule(Pattern rx, String style) {}
    private record BiomeRule(Pattern rx, String style, Map<String, String> mods) {}
    private record Index(String dflt, java.util.List<Rule> structure, java.util.List<Rule> pool, java.util.List<BiomeRule> biome) {}

    private static Index index;
    private static final Map<String, Map<String, String>> ROLES = new ConcurrentHashMap<>();

    private static synchronized Index index() {
        if (index == null) {
            JsonObject o = read("_index");
            index = new Index(o.get("default").getAsString(), rules(o.getAsJsonArray("structure")), rules(o.getAsJsonArray("pool")), biomeRules(o.getAsJsonArray("biome")));
        }
        return index;
    }

    private static JsonObject read(String name) {
        try (var in = Palettes.class.getResourceAsStream(DIR + name + ".json")) {
            if (in == null) throw new IllegalStateException("missing palette " + name);
            return JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject();
        } catch (java.io.IOException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static java.util.List<Rule> rules(JsonArray a) {
        java.util.List<Rule> out = new java.util.ArrayList<>();
        for (JsonElement e : a) out.add(new Rule(Pattern.compile(e.getAsJsonArray().get(0).getAsString(), Pattern.CASE_INSENSITIVE), e.getAsJsonArray().get(1).getAsString()));
        return out;
    }

    private static java.util.List<BiomeRule> biomeRules(JsonArray a) {
        java.util.List<BiomeRule> out = new java.util.ArrayList<>();
        for (JsonElement e : a) {
            JsonObject r = e.getAsJsonObject();
            Map<String, String> mods = new HashMap<>();
            if (r.has("mods")) r.getAsJsonObject("mods").entrySet().forEach(x -> mods.put(x.getKey(), x.getValue().getAsString()));
            out.add(new BiomeRule(Pattern.compile(r.get("match").getAsString()), r.get("style").getAsString(), mods));
        }
        return out;
    }

    /** Style id for a village: structure id rules, then pool-name rules, then biome rules (CTOV variants when {@code mods} has it), then the default. */
    static String styleId(String structure, Collection<String> pools, String biome, Set<String> mods) {
        Index ix = index();
        if (structure != null) for (Rule r : ix.structure()) if (r.rx().matcher(structure).find()) return r.style();
        if (pools != null && !pools.isEmpty()) {
            String text = String.join(" ", pools).toLowerCase(Locale.ROOT);
            for (Rule r : ix.pool()) if (r.rx().matcher(text).find()) return r.style();
        }
        if (biome != null) {
            String path = biome.substring(biome.lastIndexOf(':') + 1);
            for (BiomeRule r : ix.biome()) if (r.rx().matcher(path).find()) {
                for (var m : r.mods().entrySet()) if (mods.contains(m.getKey())) return m.getValue();
                return r.style();
            }
        }
        return ix.dflt();
    }

    /** Mod ids that change style choice (the biome rules name "ctov"). */
    static Set<String> loadedMods() {
        try {
            return ModList.get() != null && ModList.get().isLoaded("ctov") ? Set.of("ctov") : Set.of();
        } catch (Throwable t) {
            return Set.of();
        }
    }

    /** A style id from an old save or template id: unknown names (swamp) map to their table style, else the default. */
    static String known(String style) {
        if (style == null) return index().dflt();
        if (ROLES.containsKey(style) || Palettes.class.getResource(DIR + style + ".json") != null) return style;
        return LEGACY.getOrDefault(style, index().dflt());
    }

    /** role -> bare block id for a style. */
    static Map<String, String> roles(String style) {
        return ROLES.computeIfAbsent(known(style), s -> {
            Map<String, String> out = new HashMap<>();
            read(s).getAsJsonObject("roles").entrySet().forEach(e -> out.put(e.getKey(), e.getValue().getAsString()));
            out.put("roof_block", roofBlock(out));
            return out;
        });
    }

    private static String roofBlock(Map<String, String> r) {
        String base = r.get("roof").replaceAll("_stairs$", "");
        for (String c : new String[]{base, base + "s", base + "_planks"})
            if (BuiltInRegistries.BLOCK.containsKey(ResourceLocation.withDefaultNamespace(c))) return c;
        return r.get("planks");
    }

    static Block block(String bare) {
        return BuiltInRegistries.BLOCK.get(ResourceLocation.withDefaultNamespace(bare));
    }

    /** Plains-base block -> the style's block, for the swap processor. */
    static Map<Block, Block> blockMap(String style) {
        Map<String, String> roles = roles(style);
        Map<Block, Block> out = new HashMap<>();
        for (var e : BASE_ROLES.entrySet()) out.put(block(e.getKey()), block(roles.get(e.getValue())));
        return out;
    }

    /** The block inside a roof whose rim is the "roof" role, or null: most styles roof with one block. */
    static Block roofField(String style) { String f = roles(style).get("roof_field"); return f == null ? null : block(f); }

    /** All shipped style ids (every {@code *.json} but the index). */
    static java.util.List<String> allStyles() {
        java.util.List<String> out = new java.util.ArrayList<>();
        try {
            var url = Palettes.class.getResource(DIR + "_index.json");
            java.nio.file.Path dir;
            if ("jar".equals(url.toURI().getScheme())) {
                try (var fs = java.nio.file.FileSystems.newFileSystem(url.toURI(), Map.of())) { return list(fs.getPath(DIR)); }
            }
            dir = java.nio.file.Path.of(url.toURI()).getParent();
            return list(dir);
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static java.util.List<String> list(java.nio.file.Path dir) throws java.io.IOException {
        try (var s = java.nio.file.Files.list(dir)) {
            return s.map(p -> p.getFileName().toString()).filter(n -> n.endsWith(".json") && !n.startsWith("_")).map(n -> n.substring(0, n.length() - 5)).sorted().toList();
        }
    }
}
