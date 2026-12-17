// Conner Ward via Opus 5.5 2026
package io.github.connerkward.ports;

import io.github.connerkward.tradewindlib.CoarseExistence;

/**
 * The port town as Tradewind Lib sees it when judging rivals (major-structure spacing, MM-D556): it exists in a cell only when the full plan
 * succeeds (confirmed water, thinning, berth, layout), so a biome-only "ghost" port town no longer vetoes a real village, and Country Roads'
 * oracle, which runs the same veto, never plans roads to a harbour that will not be built. Only constructed when Tradewind Lib is loaded.
 */
final class PortTownRival extends PortTown implements CoarseExistence {
    private PortTownRival(StructureSettings settings) { super(settings); }

    static PortTown make(StructureSettings settings) { return new PortTownRival(settings); }

    @Override
    public boolean coarseExists(GenerationContext ctx) {
        return plan(ctx, false).isPresent();
    }
}
