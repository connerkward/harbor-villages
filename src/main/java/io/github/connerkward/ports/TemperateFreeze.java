package io.github.connerkward.ports;

import com.mojang.logging.LogUtils;
import it.unimi.dsi.fastutil.ints.IntIterator;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.LongIterator;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.material.Fluids;
import org.slf4j.Logger;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Temperate freeze window (DECISIONS 2026-12-06, flag {@code temperateFreezeWindowEnabled}).
 *
 * <p>Ecliptic Seasons lets biomes of temperature 0.15-0.95 freeze water in all six winter terms (42 days, ~14 h). Here those
 * biomes (Ecliptic's {@code T015} snow term, not {@code #eclipticseasons:extreme_cold}) may freeze only inside a window of
 * {@code temperateFreezeDays} Minecraft days centred on the middle of the anchor term (default Winter Solstice): Ecliptic's own
 * freeze is vetoed outside it ({@link io.github.connerkward.ports.mixin.EclipticOpenSeaMixin}), inside it this class freezes
 * shore water without needing precipitation, and after it the ice we froze thaws back to water. Cold, extreme-cold and hot
 * biomes are untouched. Ecliptic is read by reflection (no compile dependency); without it the whole feature is off.
 */
public final class TemperateFreeze {
    private static final Logger LOG = LogUtils.getLogger();
    private static final int INTERVAL = 20;          // ticks between sampler passes
    private static final int PLAYER_RADIUS = 5;      // chunks around each player that are sampled

    private TemperateFreeze() {}

    // ---- window maths (pure; unit-tested) ----

    /** Signed distance in days from {@code centre} to {@code day} on a ring of {@code yearDays}, in [-yearDays/2, yearDays/2). */
    static double ringDelta(double day, double centre, double yearDays) {
        double d = ((day - centre) % yearDays + yearDays) % yearDays;
        return d >= yearDays / 2 ? d - yearDays : d;
    }

    /** Centre of a term, in days into the year: the middle of its {@code termDays}-day span. */
    static double termCentre(int termIndex, int termDays) {
        return termIndex * (double) termDays + termDays / 2.0;
    }

    /**
     * Is {@code dayInYear} (days since the start of term 0, fractional) inside a window of {@code windowDays} days centred on
     * the middle of term {@code anchorTerm}? 24 terms of {@code termDays} days each; the year wraps. windowDays <= 0 = never.
     */
    static boolean inWindow(double dayInYear, int anchorTerm, int termDays, double windowDays) {
        if (windowDays <= 0) return false;
        double yearDays = 24.0 * termDays;
        return Math.abs(ringDelta(dayInYear, termCentre(anchorTerm, termDays), yearDays)) < windowDays / 2.0;
    }

    /** Per-pass thaw probability for an entry so that ~99% have thawed after {@code thawTicks}. */
    static double thawChance(int passTicks, int thawTicks) {
        if (thawTicks <= 0) return 1.0;
        return 1.0 - Math.exp(-passTicks * 4.6 / thawTicks);
    }

    // ---- Ecliptic reflection ----

    private static boolean looked;
    private static Method getSolarDay, getTermDays, getSnowTemp, getSnowTerm, termStart, termEnd;
    private static Object apiInstance;
    private static Class<?> solarTermClass;
    private static TagKey<Biome> extremeCold;
    private static int anchorTermCache = -1;
    private static String anchorNameCache = "";

    private static synchronized void look() {
        if (looked) return;
        looked = true;
        try {
            Class<?> util = Class.forName("com.teamtea.eclipticseasons.api.util.EclipticUtil");
            solarTermClass = Class.forName("com.teamtea.eclipticseasons.api.constant.solar.SolarTerm");
            getSolarDay = util.getMethod("getNowSolarDay", Level.class);
            apiInstance = util.getField("INSTANCE").get(null);
            getTermDays = Class.forName("com.teamtea.eclipticseasons.api.EclipticSeasonsApi").getMethod("getLastingDaysOfEachTerm", Level.class);
            getSnowTemp = util.getMethod("getSnowTempChange", Level.class);
            getSnowTerm = solarTermClass.getMethod("getSnowTerm", Biome.class, boolean.class, float.class);
            Class<?> isnow = Class.forName("com.teamtea.eclipticseasons.api.constant.climate.ISnowTerm");
            termStart = isnow.getMethod("getStart");
            termEnd = isnow.getMethod("getEnd");
            extremeCold = TagKey.create(Registries.BIOME, ResourceLocation.parse("eclipticseasons:extreme_cold"));
        } catch (ReflectiveOperationException | LinkageError e) {
            LOG.info("[ports/temperate] Ecliptic Seasons API not found ({}); temperate freeze window is off", e.toString());
            getSolarDay = null;
        }
    }

    public static boolean available() {
        look();
        return getSolarDay != null;
    }

    private static int anchorIndex() {
        String want = PortsConfig.TEMPERATE_FREEZE_ANCHOR.get().trim().toUpperCase(Locale.ROOT);
        if (want.equals(anchorNameCache)) return anchorTermCache;
        anchorNameCache = want;
        anchorTermCache = -1;
        for (Object c : solarTermClass.getEnumConstants())
            if (((Enum<?>) c).name().equals(want) && !want.equals("NONE")) anchorTermCache = ((Enum<?>) c).ordinal();
        if (anchorTermCache < 0) LOG.warn("[ports/temperate] unknown anchor term '{}' (use an Ecliptic SolarTerm name, e.g. WINTER_SOLSTICE)", want);
        return anchorTermCache;
    }

    private static int termDays(ServerLevel level) throws ReflectiveOperationException {
        return (int) getTermDays.invoke(apiInstance, level);
    }

    private static long cachedAt = -1_000_000L;
    private static boolean cachedOpen, warned;
    private static double cachedDay = Double.NaN;

    /** True while the freeze window is open on this level. Cached for one pass interval. */
    public static boolean windowOpen(ServerLevel level) {
        long now = level.getGameTime();
        if (now >= cachedAt && now - cachedAt < INTERVAL) return cachedOpen;
        cachedAt = now;
        cachedOpen = false;
        cachedDay = Double.NaN;
        if (!enabled() || level.dimension() != Level.OVERWORLD) return false;
        int anchor = anchorIndex();
        if (anchor < 0) return false;
        try {
            int td = termDays(level);
            int solarDay = (int) getSolarDay.invoke(null, level);
            double yearDays = 24.0 * td;
            cachedDay = ((solarDay % yearDays) + yearDays) % yearDays + (level.getDayTime() % 24000L) / 24000.0;
            cachedOpen = inWindow(cachedDay, anchor, td, PortsConfig.TEMPERATE_FREEZE_DAYS.get());
        } catch (ReflectiveOperationException | RuntimeException e) {
            cachedOpen = false;
            if (!warned) { warned = true; LOG.warn("[ports/temperate] cannot read Ecliptic's calendar: {}", e.toString()); }
        }
        return cachedOpen;
    }

    public static boolean enabled() {
        return PortsConfig.TEMPERATE_FREEZE_WINDOW_ENABLED.get() && PortsConfig.TEMPERATE_FREEZE_DAYS.get() > 0 && available();
    }

    /** Ecliptic's snow term for a biome, as "START..END" (e.g. BEGINNING_OF_WINTER..GREATER_COLD), or null. */
    static String snowTermSpan(ServerLevel level, Holder<Biome> biome) {
        try {
            float change = (float) getSnowTemp.invoke(null, level);
            Object term = getSnowTerm.invoke(null, biome.value(), true, change);
            return ((Enum<?>) termStart.invoke(term)).name() + ".." + ((Enum<?>) termEnd.invoke(term)).name();
        } catch (ReflectiveOperationException | RuntimeException e) {
            if (!warnedTerm) { warnedTerm = true; LOG.warn("[ports/temperate] cannot read Ecliptic's snow term: {}", e.toString()); }
            return null;
        }
    }

    private static boolean warnedTerm;

    /**
     * Temperate = Ecliptic's 0.15-0.95 snow band (snows BEGINNING_OF_WINTER..GREATER_COLD, the six winter terms; vanilla temperatures
     * 0.15 to 0.95, honouring Ecliptic's per-biome overrides), and not an extreme-cold biome.
     */
    public static boolean isTemperate(ServerLevel level, Holder<Biome> biome) {
        if (!available() || biome == null || biome.is(extremeCold)) return false;
        return "BEGINNING_OF_WINTER..GREATER_COLD".equals(snowTermSpan(level, biome));
    }

    /**
     * Ecliptic's own freeze decision, vetoed: outside the window, temperate biomes do not freeze (rivers and lakes would otherwise
     * ice for the whole winter). Inside it Ecliptic's rule (precipitation, edge) still applies on top of {@link #tick}.
     */
    public static boolean vetoEclipticFreeze(ServerLevel level, Holder<Biome> biome) {
        if (!enabled() || level.dimension() != Level.OVERWORLD) return false;
        return !windowOpen(level) && isTemperate(level, biome);
    }

    // ---- sampler: freeze inside the window, thaw outside ----

    static final BlockPos[] recent = new BlockPos[5];
    static long passes, passNanos, maxPassNanos, froze, thawed, samples;

    public static void tick(ServerLevel level) {
        if (level.getGameTime() % INTERVAL != 0 || !enabled()) return;
        long t0 = System.nanoTime();
        if (windowOpen(level)) freezePass(level); else thawPass(level);
        long dt = System.nanoTime() - t0;
        passes++;
        passNanos += dt;
        if (dt > maxPassNanos) maxPassNanos = dt;
    }

    private static Set<Long> sampledChunks(ServerLevel level) {
        Set<Long> chunks = new HashSet<>();
        for (ServerPlayer p : level.players()) {
            int cx = p.chunkPosition().x, cz = p.chunkPosition().z;
            for (int dx = -PLAYER_RADIUS; dx <= PLAYER_RADIUS; dx++)
                for (int dz = -PLAYER_RADIUS; dz <= PLAYER_RADIUS; dz++) chunks.add(ChunkPos.asLong(cx + dx, cz + dz));
        }
        LongIterator it = level.getForcedChunks().iterator();
        while (it.hasNext()) chunks.add(it.nextLong());
        return chunks;
    }

    private static boolean isWaterSource(BlockState st) {
        return st.getBlock() instanceof LiquidBlock && st.getFluidState().getType() == Fluids.WATER;
    }

    private static void freezePass(ServerLevel level) {
        int n = PortsConfig.TEMPERATE_FREEZE_SAMPLES.get();
        FrozenIceData data = FrozenIceData.get(level);
        var rnd = level.getRandom();
        for (long cl : sampledChunks(level)) {
            ChunkPos cp = new ChunkPos(cl);
            LevelChunk chunk = level.getChunkSource().getChunkNow(cp.x, cp.z);
            if (chunk == null) continue;
            for (int s = 0; s < n; s++) {
                samples++;
                int x = cp.getMinBlockX() + rnd.nextInt(16), z = cp.getMinBlockZ() + rnd.nextInt(16);
                int y = chunk.getHeight(Heightmap.Types.MOTION_BLOCKING, x & 15, z & 15);   // LevelChunk#getHeight = y of the top block
                BlockPos p = new BlockPos(x, y, z);
                if (!isWaterSource(chunk.getBlockState(p))) continue;
                // same rule as Ecliptic and vanilla: not enclosed by water on all four sides (shore, then inward from ice), and cool
                if (level.isWaterAt(p.west()) && level.isWaterAt(p.east()) && level.isWaterAt(p.north()) && level.isWaterAt(p.south())) continue;
                if (level.getBrightness(LightLayer.BLOCK, p) >= 10) continue;
                Holder<Biome> biome = level.getBiome(p);
                if (OpenSeaGuard.isOpenSea(level, biome, p) || !isTemperate(level, biome)) continue;
                level.setBlockAndUpdate(p, Blocks.ICE.defaultBlockState());
                data.add(p);
                froze++;
                recent[(int) (froze % recent.length)] = p;
            }
        }
    }

    private static void thawPass(ServerLevel level) {
        FrozenIceData data = FrozenIceData.get(level);
        if (data.isEmpty()) return;
        double chance = thawChance(INTERVAL, PortsConfig.TEMPERATE_THAW_TICKS.get());
        var rnd = level.getRandom();
        var it = data.chunks().long2ObjectEntrySet().iterator();
        while (it.hasNext()) {
            Long2ObjectMap.Entry<IntOpenHashSet> e = it.next();
            ChunkPos cp = new ChunkPos(e.getLongKey());
            LevelChunk chunk = level.getChunkSource().getChunkNow(cp.x, cp.z);
            if (chunk == null) continue;       // unloaded: thaws on schedule once it loads
            IntIterator pi = e.getValue().iterator();
            while (pi.hasNext()) {
                BlockPos p = FrozenIceData.unpack(cp, pi.nextInt());
                if (!chunk.getBlockState(p).is(Blocks.ICE)) { pi.remove(); data.setDirty(); continue; }   // gone meanwhile: forget it
                if (rnd.nextDouble() >= chance) continue;
                pi.remove();
                data.setDirty();
                if (!level.getBlockState(p.above()).getFluidState().isEmpty()) continue;   // not the top layer: leave it
                level.setBlockAndUpdate(p, Blocks.WATER.defaultBlockState());
                thawed++;
            }
            if (e.getValue().isEmpty()) it.remove();
        }
    }

    // ---- status ----

    /** Test hook: top-surface ice and water columns over a box (loaded chunks only). */
    public static String count(ServerLevel level, int x1, int z1, int x2, int z2) {
        int ice = 0, water = 0;
        java.util.Map<String, int[]> bio = new java.util.TreeMap<>();
        for (int x = Math.min(x1, x2); x <= Math.max(x1, x2); x++)
            for (int z = Math.min(z1, z2); z <= Math.max(z1, z2); z++) {
                if (!level.hasChunk(x >> 4, z >> 4)) continue;
                int y = level.getHeight(Heightmap.Types.MOTION_BLOCKING, x, z) - 1;
                BlockState st = level.getBlockState(new BlockPos(x, y, z));
                if (st.is(Blocks.ICE)) ice++;
                else if (isWaterSource(st)) {
                    water++;
                    BlockPos bp = new BlockPos(x, y, z);
                    Holder<Biome> b = level.getBiome(bp);
                    String key = b.unwrapKey().map(k -> k.location().getPath()).orElse("?") + " " + snowTermSpan(level, b) + (isTemperate(level, b) ? " TEMPERATE" : "") + (OpenSeaGuard.isOpenSea(level, b, bp) ? " OPENSEA" : "");
                    bio.computeIfAbsent(key, k -> new int[1])[0]++;
                }
            }
        return "box " + x1 + "," + z1 + " .. " + x2 + "," + z2 + ": ice " + ice + ", water " + water + " (top layer); tracked ice in world " + FrozenIceData.get(level).size()
                + "; water columns by biome: " + bio.entrySet().stream().map(e -> e.getKey() + "=" + e.getValue()[0]).collect(java.util.stream.Collectors.joining(", "));
    }


    public static List<String> report(ServerLevel level) {
        List<String> out = new ArrayList<>();
        boolean open = windowOpen(level);
        out.add("temperate freeze window: " + (enabled() ? "ON" : "OFF (flag, days=0 or Ecliptic missing)") + ", "
                + PortsConfig.TEMPERATE_FREEZE_DAYS.get() + " days around " + PortsConfig.TEMPERATE_FREEZE_ANCHOR.get());
        out.add(String.format("day in year %.2f, window %s, tracked ice %d", cachedDay, open ? "OPEN" : "closed", FrozenIceData.get(level).size()));
        out.add(String.format("passes %d, mean %.1f us, max %.1f us per pass (every %d ticks), samples %d, froze %d, thawed %d",
                passes, passes == 0 ? 0 : passNanos / 1000.0 / passes, maxPassNanos / 1000.0, INTERVAL, samples, froze, thawed));
        for (BlockPos p : recent)
            if (p != null) out.add("recent froze " + p.toShortString() + " now " + level.getBlockState(p).getBlock() + " biome "
                    + level.getBiome(p).unwrapKey().map(k -> k.location().getPath()).orElse("?"));
        return out;
    }
}
