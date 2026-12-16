package io.github.connerkward.ports;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;

import java.util.List;
import java.util.Map;
import java.util.function.IntPredicate;

/**
 * Is a water route (or a berth) navigable now, or only shut by ice? (DECISIONS 2026-12-05 20:11, frozen harbours B + E.)
 *
 * <p>Two column snapshots of the same chunks, both in {@link RouteVerifier}'s units (open sea-level water depth per column,
 * 0 = not sailable at sea level):
 * <ul>
 *   <li><b>now</b> = {@link RouteVerifier#columns}: ice at sea-1 is not water, so it reads 0 (that is what a hull meets);</li>
 *   <li><b>thawed</b> = {@link #thawedColumns}: an ice block at sea-1 counts as the water it would melt into, plus the water
 *       under it.</li>
 * </ul>
 * A line block is <i>ice-blocked</i> when it fails class 1 on {@code now} but passes on {@code thawed}: ice is the only
 * reason it is unsailable. Everything is the verifier's own per-block rule (depth bar at the block, width bar across the
 * line), so "iced in" can never disagree with what verification would say about the same water.
 *
 * <p>The verdicts read real block state only, never the season: a player who melts the channel with torches reopens the
 * route in midwinter, and a refreeze (vanilla, Ecliptic Seasons, or a player) closes it again.
 */
public final class IceNavigability {
    public enum Verdict { OPEN, ICE_BLOCKED, DRY, UNKNOWN }

    /**
     * @param known        samples whose whole width neighbourhood was in the snapshot
     * @param iceSamples   samples standing on ice (depth 0 now, > 0 thawed)
     * @param blocked      samples that fail class 1 only because of ice
     * @param longestIceRun longest run of consecutive ice samples along the line
     * @param firstBlocked first ice-blocked sample (null if none)
     * @param clsNow       lowest class over known samples, as is (0..3; 3 if no sample known)
     * @param clsThawed    lowest class over known samples with the ice melted
     */
    public record Assessment(Verdict verdict, int samples, int known, int iceSamples, int blocked, int longestIceRun,
                             BlockPos firstBlocked, int clsNow, int clsThawed) {}

    /** Which samples may be judged: true when every column the per-block rule reads for (x, z) is in the snapshot. */
    @FunctionalInterface
    public interface Known { boolean test(int x, int z); }

    static final Known ALL = (x, z) -> true;

    private IceNavigability() {}

    // ---- pure logic (unit-tested) ----

    /**
     * Thawed depth of a column whose sea-1 block is ice: the ice block itself plus the contiguous open water below it.
     * {@code openWaterAt(y)} = the block at y is water and does not block motion. Capped at 127 like the verifier's bytes.
     */
    static int iceColumnDepth(int sea, int minY, IntPredicate openWaterAt) {
        int d = 1;
        for (int y = sea - 2; y >= minY && d < 127 && openWaterAt.test(y); y--) d++;
        return d;
    }

    /** Per-block class (0..3) of one line sample: the verifier's depth bar at the block and width bar across the line. */
    static int blockClass(Map<Long, byte[]> cols, int x, int z, double ux, double uz) {
        int depth = RouteVerifier.depth(cols, x, z);
        int c = 0;
        for (int t = 1; t <= 3; t++) {
            int need = WaterSolver.TIER[t][1];
            if (depth >= need && RouteVerifier.width(cols, x, z, ux, uz, need) >= WaterSolver.TIER[t][0]) c = t;
        }
        return c;
    }

    /** One sample of a line: block (x, z) and the unit perpendicular of its segment. */
    record Sample(int x, int z, double ux, double uz) {}

    /** Every block of the polyline with its perpendicular (the same walk as {@link RouteVerifier#measure}). */
    static Sample[] samples(List<BlockPos> line) {
        List<int[]> ds = RouteVerifier.dense(line);
        Sample[] out = new Sample[ds.size()];
        for (int i = 0; i < out.length; i++) {
            int[] s = ds.get(i);
            BlockPos a = line.get(s[2]), b = line.get(Math.min(s[2] + 1, line.size() - 1));
            double dx = b.getX() - a.getX(), dz = b.getZ() - a.getZ(), len = Math.max(1e-9, Math.hypot(dx, dz));
            out[i] = new Sample(s[0], s[1], -dz / len, dx / len);
        }
        return out;
    }

    /** Is one sample ice-blocked? 1 = yes, 0 = no (open, or unsailable for another reason). */
    static boolean iceBlocked(Map<Long, byte[]> now, Map<Long, byte[]> thawed, Sample s) {
        return blockClass(now, s.x(), s.z(), s.ux(), s.uz()) == 0 && blockClass(thawed, s.x(), s.z(), s.ux(), s.uz()) >= 1;
    }

    /** Assess a whole line. Unknown samples are skipped; if none is known the verdict is UNKNOWN. */
    public static Assessment assess(List<BlockPos> line, Map<Long, byte[]> now, Map<Long, byte[]> thawed, Known known, int sea) {
        Sample[] ss = samples(line);
        int k = 0, ice = 0, blocked = 0, run = 0, longest = 0, clsNow = 3, clsThawed = 3;
        BlockPos first = null;
        for (Sample s : ss) {
            if (!known.test(s.x(), s.z())) { run = 0; continue; }
            k++;
            int cn = blockClass(now, s.x(), s.z(), s.ux(), s.uz());
            int ct = blockClass(thawed, s.x(), s.z(), s.ux(), s.uz());
            clsNow = Math.min(clsNow, cn);
            clsThawed = Math.min(clsThawed, ct);
            boolean onIce = RouteVerifier.depth(now, s.x(), s.z()) == 0 && RouteVerifier.depth(thawed, s.x(), s.z()) > 0;
            if (onIce) { ice++; run++; longest = Math.max(longest, run); } else run = 0;
            if (cn == 0 && ct >= 1) {
                blocked++;
                if (first == null) first = new BlockPos(s.x(), sea - 1, s.z());
            }
        }
        Verdict v = k == 0 ? Verdict.UNKNOWN : clsNow >= 1 ? Verdict.OPEN : clsThawed >= 1 ? Verdict.ICE_BLOCKED : Verdict.DRY;
        return new Assessment(v, ss.length, k, ice, blocked, longest, first, clsNow, clsThawed);
    }

    /** A berth: OPEN if it meets T1 now, ICE_BLOCKED if it meets T1 only once thawed, else DRY. */
    public static Verdict berth(Map<Long, byte[]> now, Map<Long, byte[]> thawed, BlockPos b) {
        if (PortAdopter.berthTier(now, b)[0] >= 1) return Verdict.OPEN;
        return PortAdopter.berthTier(thawed, b)[0] >= 1 ? Verdict.ICE_BLOCKED : Verdict.DRY;
    }

    /** Known-predicate for a snapshot: all chunks the per-block rule reads around (x, z) are present. */
    static Known knownIn(Map<Long, byte[]> cols) {
        int r = RouteVerifier.REACH + 1;
        return (x, z) -> {
            for (int cx = (x - r) >> 4; cx <= (x + r) >> 4; cx++)
                for (int cz = (z - r) >> 4; cz <= (z + r) >> 4; cz++) if (!cols.containsKey(ChunkPos.asLong(cx, cz))) return false;
            return true;
        };
    }

    // ---- world reads (server thread) ----

    /**
     * Vanilla #minecraft:ice (ice, packed ice, blue ice, frosted ice) plus any IceBlock subclass, which covers Immersive
     * Weathering's thin ice (it grows over open water in icy biomes at night).
     */
    static boolean isIce(BlockState s) {
        return s.is(BlockTags.ICE) || s.getBlock() instanceof net.minecraft.world.level.block.IceBlock;
    }

    /** {@link RouteVerifier#columns} with every ice-capped column read as the water it would melt into. Server thread. */
    static byte[] thawedColumns(ServerLevel level, LevelChunk ch) {
        int sea = level.getSeaLevel(), minY = level.getMinBuildHeight();
        byte[] out = RouteVerifier.columns(level, ch);
        BlockPos.MutableBlockPos mp = new BlockPos.MutableBlockPos();
        int bx = ch.getPos().getMinBlockX(), bz = ch.getPos().getMinBlockZ();
        for (int lx = 0; lx < 16; lx++)
            for (int lz = 0; lz < 16; lz++) {
                if (out[lz * 16 + lx] != 0) continue;
                int x = bx + lx, z = bz + lz;
                if (!isIce(ch.getBlockState(mp.set(x, sea - 1, z)))) continue;
                out[lz * 16 + lx] = (byte) iceColumnDepth(sea, minY, y -> {
                    BlockState s = ch.getBlockState(mp.set(x, y, z));
                    return s.getFluidState().is(FluidTags.WATER) && !s.blocksMotion();
                });
            }
        return out;
    }

    /** Is the sea-1 block of one column ice? Server thread, chunk must be loaded. */
    static boolean iceAt(ServerLevel level, LevelChunk ch, int x, int z) {
        return isIce(ch.getBlockState(new BlockPos(x, level.getSeaLevel() - 1, z)));
    }
}
