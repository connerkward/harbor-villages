// Conner Ward via Opus 5.5 2026
package io.github.connerkward.ports;

import net.minecraft.server.level.ServerLevel;

import java.util.function.Predicate;

/** Public-build stub: the spawn-side contract board needs a mod this build does not include, so nothing is placed. */
final class SpawnHarbourBoard {
    private SpawnHarbourBoard() {}

    static Boolean place(ServerLevel level, PortSavedData.Node n, Predicate<net.minecraft.core.BlockPos> loaded) { return false; }
}
