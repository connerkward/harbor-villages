package io.github.connerkward.ports;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.tags.BiomeTags;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.biome.Biome;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;

/**
 * "Is this water open sea?" for the Ecliptic freeze veto. Uses Atmospherics' biome-level {@code SeaBiomes.ocean(Holder<Biome>)}
 * when that mod is loaded (reflection: no compile dependency), so the veto matches its sea definition (ocean tags plus name
 * heuristics); otherwise any ocean biome. NOT {@code SeaBiomes.openSea(level,pos)}: its CoastField branch flags any
 * sea-level water in non-ocean biomes as sea (live: a river and a dark_forest lake both vetoed), which would stop rivers and
 * lakes freezing.
 */
public final class OpenSeaGuard {
    private static final MethodHandle ATMOSPHERICS = lookup();

    /** Test hook ({@code /ports ice seaguard on|off}): false = the veto is bypassed, to show it is what keeps the sea open. */
    public static volatile boolean enabled = true;

    private OpenSeaGuard() {}

    private static MethodHandle lookup() {
        try {
            Class<?> c = Class.forName("com.enzonic.aeronauticswinds.ocean.waves.SeaBiomes");
            return MethodHandles.publicLookup().findStatic(c, "ocean", MethodType.methodType(boolean.class, Holder.class));
        } catch (ReflectiveOperationException | LinkageError e) {
            return null;
        }
    }

    public static boolean isOpenSea(LevelReader level, Holder<Biome> biome, BlockPos water) {
        if (!enabled) return false;
        if (biome != null && (biome.is(BiomeTags.IS_OCEAN) || biome.is(BiomeTags.IS_DEEP_OCEAN))) return true;
        if (ATMOSPHERICS == null || biome == null) return false;
        try {
            return (boolean) ATMOSPHERICS.invokeExact(biome);
        } catch (Throwable t) {
            return false;
        }
    }
}
