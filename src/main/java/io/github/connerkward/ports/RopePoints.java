// Conner Ward via Opus 5.6 2026
package io.github.connerkward.ports;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.IntPredicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;

/**
 * Rope connectors along a quay for tying up ships (Conner 2026-12-23: "yes the quay should ahve rope points"; "should only be in if" Create Aeronautics is
 * installed). The block belongs to the mod {@code simulated}, bundled in Create Aeronautics; looked up by id, so without it nothing is built and nothing is logged.
 * Two ropes to connectors standing on the quay held every hull in all 32 runs of docs/experiments/2026-12-22-mm545-ships-at-the-quay.md.
 */
final class RopePoints {
    private RopePoints() {}

    static final ResourceLocation ID = ResourceLocation.fromNamespaceAndPath("simulated", "rope_connector");
    /** Columns from one rope point to the next, and how far one may move along to find a free spot. */
    static final int EVERY = 9, SHIFT = 4, MIN_APART = 7,
            /** How far from a berth's end its own rope point may stand. */
            END_SHIFT = 6;

    /** The connector standing on a block, or null when the mod is not installed or the setting is off. */
    static BlockState state() {
        if (!PortsConfig.QUAY_ROPE_POINTS.get()) return null;
        Optional<Block> b = BuiltInRegistries.BLOCK.getOptional(ID);
        if (b.isEmpty()) return null;
        BlockState st = b.get().defaultBlockState();
        return st.hasProperty(BlockStateProperties.FACING) ? st.setValue(BlockStateProperties.FACING, Direction.UP) : st;
    }

    /** As {@link #columns(int, int, IntPredicate)}, but first one in line with each end of every berth {first, last column} (MM-D771), on the free column nearest to it, inside the berth
     *  before outside; the rest is spread between those. */
    static List<Integer> columns(int x0, int x1, List<int[]> berths, IntPredicate free) {
        java.util.TreeSet<Integer> fixed = new java.util.TreeSet<>();
        for (int[] b : berths) for (int in : new int[]{1, -1}) {
            int end = in > 0 ? b[0] : b[1];
            for (int d = 0; d <= END_SHIFT; d++) {
                int x = end + in * d, o = end - in * d;
                Integer at = x >= x0 && x <= x1 && free.test(x) ? Integer.valueOf(x) : o >= x0 && o <= x1 && free.test(o) ? Integer.valueOf(o) : null;
                if (at != null) { fixed.add(at); break; }
            }
        }
        List<Integer> out = new ArrayList<>(fixed);
        int from = x0;
        for (int f : fixed) { out.addAll(columns(from, f - MIN_APART, free)); from = f + MIN_APART; }
        out.addAll(columns(from, x1, free));
        java.util.Collections.sort(out);
        return out;
    }

    /** Columns x0..x1 that carry a rope point (pure): one about every {@link #EVERY}, each on a {@code free} column within {@link #SHIFT} of its place. */
    static List<Integer> columns(int x0, int x1, IntPredicate free) {
        List<Integer> out = new ArrayList<>();
        for (int t = x0 + 2; t <= x1 + SHIFT; ) {
            Integer at = null;
            for (int d = 0; d <= SHIFT && at == null; d++) for (int x : new int[]{t - d, t + d})
                if (x >= x0 && x <= x1 && (out.isEmpty() || x - out.get(out.size() - 1) >= MIN_APART) && free.test(x)) { at = x; break; }
            if (at != null) out.add(at);
            t = (at != null ? at : t) + EVERY;
        }
        return out;
    }

    /** Stands a connector on the block at {@code deck} when the space over it is empty. */
    static boolean stand(LevelAccessor level, BlockPos deck) {
        BlockState st = state();
        if (st == null || !level.getBlockState(deck.above()).isAir() || !level.getBlockState(deck).isFaceSturdy(level, deck, Direction.UP)) return false;
        return level.setBlock(deck.above(), st, 2);
    }
}
