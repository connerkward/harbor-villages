// Conner Ward via Opus 5.5 2026
package io.github.connerkward.ports;

import net.neoforged.fml.ModList;

import java.util.List;
import java.util.function.BiPredicate;

/**
 * MM-D601 (Q313 A): port towns are in Streams Reflowing's {@code always_generates} tag (datapack streams-always-generates), so SR no longer deletes a
 * town near a planned river without a log line. In exchange the town checks the rivers SR will really carve: no building (grown by {@link #PAD}) and no
 * street cell may stand on a planned channel column. The channels come from Tradewind Lib's reader of SR's plan with the keep band applied (no channel
 * is carved within the band, so none counts there). The quay, dock and river berths are not checked: a river port faces its river on purpose.
 * Soft link: needs Tradewind Lib and SR; otherwise nothing is a channel. Lib classes are only touched inside {@link Lib}.
 */
final class StreamsLink {
    private StreamsLink() {}

    /** Blocks round a building's footprint that must also be off a channel (its plinth and grade ring). */
    static final int PAD = 2;

    private static final boolean PRESENT = present();

    private static boolean present() {
        try { return ModList.get() != null && ModList.get().isLoaded("tradewind_lib") && ModList.get().isLoaded("streamsreflowing"); } catch (Throwable t) { return false; }
    }

    /** Is a river planned to be carved at column (x, z)? False without SR or the lib, or when its plan is not known there. */
    static boolean channel(int x, int z) {
        if (!PRESENT) return false;
        try { return Lib.channel(x, z); } catch (Throwable t) { return false; }
    }

    /**
     * Pure: the first land column on a channel, as "x,z", or null. {@code buildings}: {minX, minZ, maxX, maxZ} footprints, each grown by {@code pad};
     * {@code streets}: x, y, z triples (the street pieces' cells).
     */
    static String landOnChannel(List<int[]> buildings, List<int[]> streets, int pad, BiPredicate<Integer, Integer> channel) {
        for (int[] b : buildings)
            for (int x = b[0] - pad; x <= b[2] + pad; x++)
                for (int z = b[1] - pad; z <= b[3] + pad; z++)
                    if (channel.test(x, z)) return x + "," + z;
        for (int[] s : streets)
            for (int i = 0; i + 2 < s.length; i += 3)
                if (channel.test(s[i], s[i + 2])) return s[i] + "," + s[i + 2];
        return null;
    }

    private static final class Lib {
        static boolean channel(int x, int z) { return io.github.connerkward.tradewindlib.streams.StreamsPlans.current().cell(x, z) != null; }
    }
}
