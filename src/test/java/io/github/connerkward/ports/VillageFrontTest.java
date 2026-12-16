package io.github.connerkward.ports;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class VillageFrontTest {
    static final int SX = 13;

    @Test
    void lampsEveryEightNeverNearEnds() {
        assertEquals(List.of(), VillageFront.lampIndices(7));
        assertEquals(List.of(4), VillageFront.lampIndices(12));
        assertEquals(List.of(4, 12, 20, 28, 36), VillageFront.lampIndices(40));
        for (int k : VillageFront.lampIndices(61)) assertTrue(k >= 4 && k < 61 - 3);
    }

    @Test
    void piecesFitThreeByThreeAndStandOnTheGround() {
        for (String kind : VillageFront.KINDS) {
            List<VillageFront.Part> ps = VillageFront.piece(kind);
            assertFalse(ps.isEmpty(), kind);
            Set<String> seen = new java.util.HashSet<>();
            for (VillageFront.Part p : ps) {
                assertTrue(p.u() >= 0 && p.u() < 3 && p.v() >= 0 && p.v() < 3, kind + " footprint");
                assertTrue(p.y() >= 1 && p.y() <= 3, kind + " height");
                assertTrue(seen.add(p.u() + "," + p.y() + "," + p.v()), kind + " two blocks in one cell");
            }
            assertTrue(ps.stream().anyMatch(p -> p.y() == 1), kind + " has a block on the ground");
        }
    }

    @Test
    void everyRoleResolvesInEveryPalette() {
        for (String style : Palettes.allStyles()) {
            Map<String, String> roles = Palettes.roles(style);
            for (String kind : VillageFront.KINDS) for (VillageFront.Part p : VillageFront.piece(kind)) {
                String name = p.role().equals("barrel") || p.role().equals("dried_kelp_block") ? p.role() : roles.get(p.role());
                assertNotNull(name, style + " role " + p.role());
                assertNotEquals(net.minecraft.world.level.block.Blocks.AIR, Palettes.block(name), style + " " + name + " is not a block");
                assertFalse(name.contains("white") || name.contains("quartz") || name.contains("snow") || name.contains("calcite"), style + " " + name + " is white");
            }
        }
    }

    @Test
    void pieceCountByTier() {
        assertEquals(1, VillageFront.pieces(1));
        assertEquals(2, VillageFront.pieces(2));
        assertEquals(3, VillageFront.pieces(3));
        assertEquals(VillageFront.kinds(7L, 3), VillageFront.kinds(7L, 3), "same village, same pieces");
        assertEquals(3, new java.util.HashSet<>(VillageFront.kinds(9L, 3)).size(), "distinct kinds");
        Set<String> first = new java.util.HashSet<>();
        for (long k = 0; k < 200; k++) first.add(VillageFront.kinds(k, 1).get(0));
        assertEquals(4, first.size(), "every kind comes up");
    }

    @Test
    void slotsNeverStandOnTheDockAndComeNearestFirst() {
        List<int[]> sl = VillageFront.slots(SX);
        assertFalse(sl.isEmpty());
        for (int[] s : sl) assertFalse(s[0] + 2 >= 0 && s[0] <= SX - 1 && s[1] + 2 >= 0, "slot on the dock's land head: " + s[0] + "," + s[1]);
        double d0 = Math.hypot(sl.get(0)[0] + 1 - SX / 2.0, sl.get(0)[1] + 4), dn = Math.hypot(sl.get(sl.size() - 1)[0] + 1 - SX / 2.0, sl.get(sl.size() - 1)[1] + 4);
        assertTrue(d0 <= dn);
    }

    @Test
    void promenadeRunsOneBlockLandwardOfTheWallAndJoinsTheStreetRow() {
        List<QuayWall.Cell> wall = new ArrayList<>();
        for (int i = 0; i < 6; i++) wall.add(new QuayWall.Cell(SX + i, 4, i == 2 ? QuayWall.Kind.POST : QuayWall.Kind.WALL));
        wall.add(new QuayWall.Cell(SX + 4, 5, QuayWall.Kind.STEP));
        List<int[]> pr = VillageFront.promenade(wall, SX);
        Set<String> s = new java.util.HashSet<>();
        for (int[] c : pr) assertTrue(s.add(c[0] + "," + c[1]), "no duplicate cells");
        for (int i = 0; i < 6; i++) assertTrue(s.contains((SX + i) + ",3"), "row behind wall cell " + i);
        assertFalse(s.contains((SX + 4) + ",4"), "landing step gets no promenade of its own");
        for (int z = -1; z <= 3; z++) assertTrue(s.contains(SX + "," + z), "link column up the dock side z=" + z);
        for (int x = SX / 2; x <= SX; x++) assertTrue(s.contains(x + ",-1"), "inland row to the street start x=" + x);
        assertTrue(pr.stream().noneMatch(c -> c[0] < 0), "no west promenade without a west wall");
    }

    @Test
    void noWallNoPromenade() {
        assertTrue(VillageFront.promenade(List.of(), SX).isEmpty());
    }

    @Test
    void westWallLinksThroughColumnMinusOne() {
        List<QuayWall.Cell> wall = new ArrayList<>();
        for (int i = 0; i < 4; i++) wall.add(new QuayWall.Cell(-1 - i, 4, QuayWall.Kind.WALL));
        List<int[]> pr = VillageFront.promenade(wall, SX);
        Set<String> s = new java.util.HashSet<>();
        for (int[] c : pr) s.add(c[0] + "," + c[1]);
        assertTrue(s.contains("-1,3") && s.contains("-4,3"));
        for (int z = -1; z <= 3; z++) assertTrue(s.contains("-1," + z));
        for (int x = -1; x <= SX / 2; x++) assertTrue(s.contains(x + ",-1"));
    }
}
