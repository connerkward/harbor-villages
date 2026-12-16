package io.github.connerkward.ports;

import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.neoforged.fml.ModList;

/**
 * Soft link to Tradewind Lib's razed-village feature (MM-D538). Lib is optional here: every method is a no-op without it, and the
 * Lib classes are only touched inside {@link Lib}, which is loaded only after the mod check.
 */
final class RazedLink {
    private RazedLink() {}

    static boolean present() { return ModList.get().isLoaded("tradewind_lib"); }

    /** Harbor village structures belong to this mod: razed only while {@code razedHarborVillages} is on. */
    static void register() {
        if (present()) Lib.register();
    }

    /** Is this village start razed (it holds Tradewind Lib's ruin piece) with the harbor flag on? Then its docks are built as ruins. */
    static boolean razed(StructureStart ss) {
        return present() && PortsConfigFlag.on() && Lib.razed(ss);
    }

    private static final class PortsConfigFlag {
        static boolean on() { try { return PortsConfig.RAZED_HARBOR_VILLAGES.get(); } catch (IllegalStateException e) { return true; } }
    }

    private static final class Lib {
        static void register() {
            io.github.connerkward.tradewindlib.RazedTowns.registerOwner("tradewind_harbor_villages:", PortsConfigFlag::on);
        }
        static boolean razed(StructureStart ss) { return io.github.connerkward.tradewindlib.RazedTowns.isRazedStart(ss); }
    }
}
