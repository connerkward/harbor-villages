package io.github.connerkward.ports;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Q72 approach 3 (integratedPort): water kind decides the layout, infrastructure decides the site. Synthetic channels along x, land north of z=0. */
class IntegratedPortTest {
    static final int SEA = 63;
    static final PortManager.Flags INTEGRATED = new PortManager.Flags(true, 0.3, 4, true, true, true, true, 48, true, true, true);

    /** Land for z < 0 and for z >= width; sea-level water 6 deep between. */
    static PortManager.Snap channel(int width) {
        PortManager.Snap s = new PortManager.Snap(-128, -128, 256, 256, SEA, new java.util.ArrayList<>());
        for (int x = -128; x < 128; x++) for (int z = -128; z < 128; z++) {
            int i = s.idx(x, z);
            if (z < 0 || z >= width) { s.ws[i] = SEA + 1; s.of[i] = SEA + 1; }
            else { s.ws[i] = SEA; s.of[i] = SEA - 6; s.water.set(i); }
        }
        return s;
    }

    static PortManager.Plan search(PortManager.Snap snap, String structure) {
        BlockPos quay = new BlockPos(0, SEA - 1, 0);
        var pending = new PortSavedData.Pending(quay, 0, structure, quay);
        return PortManager.findSite(pending, new BlockPos(0, SEA + 2, -30), new BlockPos(0, SEA - 1, 30), List.of(quay), snap, new int[PortManager.WHY_N], INTEGRATED);
    }

    @Test
    void riverGetsAQuayParallelToTheBankNotADockHead() {
        PortManager.Plan p = search(channel(34), "port_t3_plains");
        assertNotNull(p);
        assertTrue(p.id().startsWith("quay_t"), "a 34-wide river takes a quay: " + p.id());
        assertTrue(p.id().charAt(6) <= '2', "river quays stop at T2: " + p.id());
    }

    @Test
    void lakeAndSeaGetDockHeads() {
        PortManager.Plan lake = search(channel(80), "port_t3_plains");
        assertNotNull(lake);
        assertTrue(lake.id().startsWith("port_t") && lake.id().charAt(6) <= '2', "an 80-wide lake: dock head at most T2: " + lake.id());
        PortManager.Plan sea = search(channel(250), "port_t3_plains");
        assertNotNull(sea);
        assertTrue(sea.id().startsWith("port_t"), "open sea: dock head: " + sea.id());
    }

    @Test
    void classifyReadsTheWidthAcrossFromTheBank() {
        var sc = PortManager.sidecar("quay_t1_plains");
        BlockPos origin = new BlockPos(0, SEA - 3, -5);   // shoreZ 5 puts the waterline at z=0
        assertEquals(PortManager.WaterKind.RIVER, PortManager.classify(channel(30), sc, origin, net.minecraft.world.level.block.Rotation.NONE));
        assertEquals(PortManager.WaterKind.LAKE, PortManager.classify(channel(80), sc, origin, net.minecraft.world.level.block.Rotation.NONE));
        assertEquals(PortManager.WaterKind.SEA, PortManager.classify(channel(250), sc, origin, net.minecraft.world.level.block.Rotation.NONE));
    }

    @Test
    void noSiteWithinTenBlocksOfABridge() {
        PortManager.Snap s = channel(34);
        SiteGuard.RoadMask roads = new SiteGuard.RoadMask(s.x0, s.z0, s.w, s.d);
        for (int x = -128; x < 128; x++) if (Math.abs(x) <= 1) for (int z = -3; z < 37; z++) roads.set(x, z);   // a bridge deck across at x=0 and a road each side
        s.roads = roads.build();
        PortManager.Plan p = search(s, "port_t2_plains");
        assertNotNull(p, "the bank beside the bridge still has room");
        var sc = PortManager.sidecar(p.id());
        int sx = sc.getAsJsonArray("size").get(0).getAsInt(), sz = sc.getAsJsonArray("size").get(2).getAsInt();
        BlockPos a = p.origin(), b = net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate.transform(new BlockPos(sx - 1, 0, sz - 1),
                net.minecraft.world.level.block.Mirror.NONE, p.rot(), BlockPos.ZERO).offset(a);
        int lo = Math.min(a.getX(), b.getX()), hi = Math.max(a.getX(), b.getX());
        assertTrue(hi < -1 - PortManager.ROAD_INFRA || lo > 1 + PortManager.ROAD_INFRA, "footprint x " + lo + ".." + hi + " keeps 10 from the bridge at x -1..1: " + p.why());
    }

    @Test
    void shoreNearStreetsFindsTheBankBesideAStreetNearestFirst() {
        PortManager.Snap s = channel(34);
        s.streets = List.of(new BoundingBox(40, SEA, -12, 52, SEA + 2, -6));   // a street 6 blocks inland of the waterline
        List<BlockPos> c = PortManager.shoreNearStreets(s, 8);
        assertFalse(c.isEmpty());
        for (BlockPos b : c) assertTrue(b.getX() > 40 - PortManager.STREET_REACH - 1 && b.getX() < 52 + PortManager.STREET_REACH + 1, b.toString());
    }
}
