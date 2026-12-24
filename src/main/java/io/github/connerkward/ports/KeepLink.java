// Conner Ward via Opus 5.5 2026
package io.github.connerkward.ports;

import com.mojang.logging.LogUtils;
import net.neoforged.fml.ModList;

/**
 * Soft link to Tradewind Lib's kept-chunk table (MM-D556 Q273 A: port towns may face kept old-world water). Lib is optional here: without it
 * nothing is kept. Lib classes are only touched inside {@link Lib}, loaded after the mod check.
 */
final class KeepLink {
    private KeepLink() {}

    private static final boolean PRESENT = present();

    private static boolean present() {
        try { return ModList.get() != null && ModList.get().isLoaded("tradewind_lib"); } catch (Throwable t) { return false; }
    }

    /** Tells Tradewind Lib's keep veto that port towns may face kept water while portTownKeptWater is on. Without this the veto applies its 4-chunk
     *  keep buffer to every port town, so none beside kept water is ever kept (2026-12-17: start [143,-140] planned, then silently dropped). */
    static void register() {
        if (!PRESENT) return;
        try { Lib.registerFacing(); } catch (Throwable t) { LogUtils.getLogger().warn("[ports] Tradewind Lib has no keep-facing hook; port towns keep the full keep buffer: {}", t.toString()); }
    }

    static boolean on() {
        if (!PRESENT) return false;
        try { return PortsConfig.PORT_TOWN_KEPT_WATER.get() && Lib.any(); } catch (IllegalStateException e) { return false; }
    }

    /** Is block column (x, z) in a kept chunk? */
    static boolean kept(int x, int z) { return on() && Lib.kept(x, z); }

    /** Blocks round a town piece that must stay out of kept chunks (= Tradewind Lib's KeepBuffer.FACING_MARGIN). The lib's keep veto trusts the
     *  town for this (it only refuses a town centred in a kept chunk), so every piece and write is checked here. */
    static final int MARGIN = 3;

    /** Is any column within {@link #MARGIN} (Chebyshev) of (x, z) in a kept chunk? (The 7 x 7 square is smaller than a chunk: its corners decide.) */
    static boolean keptNear(int x, int z) {
        if (!on()) return false;
        return Lib.kept(x - MARGIN, z - MARGIN) || Lib.kept(x + MARGIN, z - MARGIN) || Lib.kept(x - MARGIN, z + MARGIN) || Lib.kept(x + MARGIN, z + MARGIN) || Lib.kept(x, z);
    }

    /** Ground top (y of the topmost non-fluid solid) of a kept column, or Integer.MIN_VALUE when (x, z) is not kept. */
    static int floorTop(int x, int z) { return on() ? Lib.floorTop(x, z) : Integer.MIN_VALUE; }

    /** MM-D561: ground top a column really gets: a kept column's own ground, a new column within 7 chunks of kept chunks the keep-blend
     *  prediction (Tradewind Lib KeepBlend, vanilla Blender's height blending), else {@code generator}. */
    static int ground(int x, int z, int generator) { return on() ? Lib.ground(x, z, generator, true) : generator; }

    /** Exact keep-blend prediction without the {@code withMargin} shoreline wall inflation (for quay end tapering). */
    static int groundExact(int x, int z, int generator) { return on() ? Lib.ground(x, z, generator, false) : generator; }

    /** Water at a kept column (true / false), or null when (x, z) is not kept. */
    static Boolean wet(int x, int z) { return on() ? Lib.wet(x, z) : null; }

    private static final class Lib {
        static void registerFacing() { io.github.connerkward.tradewindlib.TradewindLib.setKeepFacing(io.github.connerkward.tradewindlib.KeepBuffer.PORT_TOWNS, () -> PortsConfig.PORT_TOWN_KEPT_WATER.get()); }
        static boolean any() { var g = io.github.connerkward.tradewindlib.KeepGround.current(); return g != null && g.size() > 0; }
        static boolean kept(int x, int z) { var g = io.github.connerkward.tradewindlib.KeepGround.current(); return g != null && g.isKeptBlock(x, z); }
        static int floorTop(int x, int z) {
            var g = io.github.connerkward.tradewindlib.KeepGround.current();
            if (g == null || !g.isKeptBlock(x, z)) return Integer.MIN_VALUE;
            return g.floor(x, z) - 1;
        }
        private static volatile long noiseSeed;
        private static volatile net.minecraft.world.level.levelgen.synth.NormalNoise noise;
        /** Tectonic's blend-alpha noise for the running world's seed (null without Tectonic or a server): the blend weight is noisy, not Blender's smoothstep alone. */
        static net.minecraft.world.level.levelgen.synth.NormalNoise noise() {
            try {
                if (!ModList.get().isLoaded("tectonic")) return null;
                var srv = net.neoforged.neoforge.server.ServerLifecycleHooks.getCurrentServer();
                if (srv == null) return null;
                long seed = srv.overworld().getSeed();
                var n = noise;
                if (n == null || noiseSeed != seed) { n = io.github.connerkward.tradewindlib.KeepBlend.noise(seed); noise = n; noiseSeed = seed; }
                return n;
            } catch (Throwable t) { return null; }
        }
        static int ground(int x, int z, int generator, boolean margin) {
            var g = io.github.connerkward.tradewindlib.KeepGround.current();
            double p = io.github.connerkward.tradewindlib.KeepBlend.ground(g, noise(), x, z, generator);
            int h = (int) Math.floor(p);
            if (!margin || p == generator) return h;
            // MM-D585: a blended column the prediction puts within 2 blocks of the shoreline is unsure: the planner reads it as a wall
            return io.github.connerkward.tradewindlib.KeepBlend.withMargin(h, 63);
        }
        static Boolean wet(int x, int z) {
            var g = io.github.connerkward.tradewindlib.KeepGround.current();
            if (g == null || !g.isKeptBlock(x, z)) return null;
            return g.wet(x, z);
        }
    }
}
