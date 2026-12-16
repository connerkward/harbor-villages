// Conner Ward via Opus 5.5 2026
package io.github.connerkward.ports;

import net.minecraft.server.level.ServerLevel;

/** Public-build stub: the private pack grows its dock town from imported third-party pieces; here the dock town always uses our own kit. */
final class DockTownPns {
    private DockTownPns() {}

    static boolean available(ServerLevel level) { return false; }

    static DockTown.Result build(DockTown.Ctx c, StringBuilder log, long seed) { return null; }
}
