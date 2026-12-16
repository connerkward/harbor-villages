package io.github.connerkward.ports;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.ChunkPos;

/** {@code /ports docktown <x> <z> [radius]}: builds a dock town at the best site near the point (flag {@code dockTown}). Op only. */
final class DockTownCommand {
    private DockTownCommand() {}

    static LiteralArgumentBuilder<CommandSourceStack> node() {
        return Commands.literal("docktown")
                .then(Commands.argument("x", IntegerArgumentType.integer()).then(Commands.argument("z", IntegerArgumentType.integer())
                        .executes(c -> run(c.getSource(), IntegerArgumentType.getInteger(c, "x"), IntegerArgumentType.getInteger(c, "z"), 64))
                        .then(Commands.argument("radius", IntegerArgumentType.integer(16, 160))
                                .executes(c -> run(c.getSource(), IntegerArgumentType.getInteger(c, "x"), IntegerArgumentType.getInteger(c, "z"), IntegerArgumentType.getInteger(c, "radius"))))));
    }

    /** Ticket type for the search area: level 33 = FULL, added at most {@link DockTownLoad#TICKETS_PER_TICK} per tick, never a synchronous getChunk. */
    static final TicketType<ChunkPos> TICKET = TicketType.create("ports_docktown", Comparator.comparingLong(ChunkPos::toLong));
    private static final int TIMEOUT_TICKS = 20 * 60 * 5, PROGRESS_TICKS = 20 * 5;
    private static final List<Job> JOBS = new ArrayList<>();

    private static final class Job {
        final CommandSourceStack src; final ServerLevel level; final int x, z, radius; final DockTownLoad load; final long t0 = System.currentTimeMillis();
        int ticks;
        Job(CommandSourceStack src, ServerLevel level, int x, int z, int radius) { this.src = src; this.level = level; this.x = x; this.z = z; this.radius = radius; this.load = new DockTownLoad(x, z, radius); }
        boolean loaded(long p) { return level.getChunkSource().getChunkNow(DockTownLoad.cx(p), DockTownLoad.cz(p)) != null; }
        void release() {
            var cs = level.getChunkSource();
            for (int i = 0; i < load.issued(); i++) { ChunkPos cp = new ChunkPos(DockTownLoad.cx(load.chunk(i)), DockTownLoad.cz(load.chunk(i))); cs.removeRegionTicket(TICKET, cp, 0, cp); }
        }
    }

    static int run(CommandSourceStack src, int x, int z, int radius) {
        if (!PortsConfig.DOCK_TOWN.get()) { src.sendFailure(Component.literal("ports: dockTown is off in the config")); return 0; }
        Job j = new Job(src, src.getLevel(), x, z, radius);
        JOBS.add(j);
        src.sendSuccess(() -> Component.literal("ports: dock town: loading " + j.load.total() + " chunks around " + x + "," + z + " in the background (no server stall); the town is built when they are ready"), true);
        return 1;
    }

    /** Called every server tick: ticket the next batch, report progress, and build once the area is loaded. */
    static void tick() {
        if (JOBS.isEmpty()) return;
        for (Iterator<Job> it = JOBS.iterator(); it.hasNext(); ) {
            Job j = it.next();
            try {
                j.ticks++;
                int[] b = j.load.nextBatch();
                for (int i = b[0]; i < b[1]; i++) { ChunkPos cp = new ChunkPos(DockTownLoad.cx(j.load.chunk(i)), DockTownLoad.cz(j.load.chunk(i))); j.level.getChunkSource().addRegionTicket(TICKET, cp, 0, cp); }
                if (j.load.ready(j::loaded)) {
                    it.remove();
                    try { build(j); } finally { j.release(); }
                } else if (j.ticks > TIMEOUT_TICKS) {
                    it.remove(); j.release();
                    j.src.sendFailure(Component.literal("ports: dock town: gave up, only " + j.load.loaded(j::loaded) + "/" + j.load.total() + " chunks loaded after 5 minutes"));
                } else if (j.ticks % PROGRESS_TICKS == 0) {
                    int n = j.load.loaded(j::loaded), t = j.load.total();
                    j.src.sendSuccess(() -> Component.literal("ports: dock town: loaded " + n + "/" + t + " chunks..."), false);
                }
            } catch (RuntimeException e) {
                it.remove(); j.release();
                org.slf4j.LoggerFactory.getLogger("ports/docktown").error("dock town job failed", e);
                j.src.sendFailure(Component.literal("ports: dock town failed: " + e));
            }
        }
    }

    private static void build(Job j) {
        CommandSourceStack src = j.src; ServerLevel level = j.level; int x = j.x, z = j.z, radius = j.radius;
        long t0 = j.t0;
        {
            DockTown.Result r = DockTown.build(level, x, z, radius, level.getSeed() ^ ((long) x * 31 + z));
            if (!r.ok()) { src.sendFailure(Component.literal("ports: dock town: " + r.log())); return; }
            long key = new net.minecraft.world.level.ChunkPos(r.centre()).toLong();
            DockTownData d = DockTownData.get(level);
            d.towns.add(new DockTownData.Town(key, r.centre(), r.gate(), r.inland(), r.plot(), r.water(), r.kind(), false));
            d.setDirty();
            String msg = "ports: dock town (" + r.kind() + ") centre " + r.centre().toShortString() + ", gate " + r.gate().toShortString() + ", plot " + r.plot().minX() + "," + r.plot().minZ() + ".."
                    + r.plot().maxX() + "," + r.plot().maxZ() + " in " + (System.currentTimeMillis() - t0) + " ms | " + r.log();
            org.slf4j.LoggerFactory.getLogger("ports/docktown").info(msg);
            src.sendSuccess(() -> Component.literal(msg), true);
        }
    }
}
