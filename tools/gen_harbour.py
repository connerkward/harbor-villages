#!/usr/bin/env python3
"""Harbour quarter kit (Q72 A, DECISIONS 2026-12-09): dock heads, waterfront buildings, houses and the market square for
ports-mod's harbour quarter (a placed village port grown into a waterfront) and the dedicated port town structure.

Our own pieces, designed here: a dock head first, then quays and piers, then waterfront buildings and dressing.

Every piece is built in the plains base blocks that PaletteSwapProcessor maps to the village style's roles
(Palettes.BASE_ROLES): oak planks/log/stripped log/slab/stairs/fence/door/trapdoor, cobblestone (+ stairs, slab, wall),
mossy cobblestone, spruce stairs/slab/planks (roof), grass block (ground), dirt path (path). Never stone bricks or bricks:
those map to stone_alt / accent, which are white (calcite, diorite, snow, white terracotta) in some styles. No glass.

Writes src/main/resources/data/tradewind_harbor_villages/structure/harbour/<id>.nbt and harbour/pieces.json (size, the body box that is graded,
the door cell outside the front, rows that must be water, workstation, beds, pilings). Local axes: x along the front,
+z = front (water for waterfront pieces, the street for houses), y0 = floor on the pad.

    python3 ports-mod/tools/gen_harbour.py            # writes the templates + sidecar
    python3 ports-mod/tools/gen_harbour.py --render <client jar> <out dir>   # iso renders (needs numpy + pillow)
"""
from __future__ import annotations

import gzip
import json
import random
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
import export_nbt  # noqa: E402
import gen_ports  # noqa: E402

OUT = HERE.parent / "src/main/resources/data/tradewind_harbor_villages/structure/harbour"

PL, LOG, SLOG = "minecraft:oak_planks", "minecraft:oak_log", "minecraft:stripped_oak_log"
SL, ST, FN = "minecraft:oak_slab", "minecraft:oak_stairs", "minecraft:oak_fence"
DOOR, TD = "minecraft:oak_door", "minecraft:oak_trapdoor"
CB, MCB = "minecraft:cobblestone", "minecraft:mossy_cobblestone"
CBS, CBSL, CBW = "minecraft:cobblestone_stairs", "minecraft:cobblestone_slab", "minecraft:cobblestone_wall"
RF, RFS, RFB = "minecraft:spruce_stairs", "minecraft:spruce_slab", "minecraft:spruce_planks"
GROUND, PATH = "minecraft:grass_block", "minecraft:dirt_path"
LANTERN, BARREL, CHAIN = "minecraft:lantern", "minecraft:barrel", "minecraft:chain"
FORBIDDEN = ("glass", "white", "quartz", "calcite", "diorite", "snow", "stone_bricks", "minecraft:bricks", "bone_block")


class K(gen_ports.Builder):
    """Builder with offsets for overhangs, plus doors, beds, shutters and roofs."""

    def __init__(self, w, h, d, ox=1, oz=1):
        super().__init__(w + 2 * ox, h, d + 2 * oz)
        self.w, self.d, self.ox, self.oz = w, d, ox, oz
        self.dx, self.dz = ox, oz
        self.rnd = random.Random(w * 131 + d * 17 + h)
        self.meta = {}
        self.cushions = []

    def stone(self, x, y, z, aged=0.18):
        self.set(x, y, z, MCB if self.rnd.random() < aged else CB)

    def stone_fill(self, x1, y1, z1, x2, y2, z2, aged=0.18):
        for x in range(min(x1, x2), max(x1, x2) + 1):
            for y in range(min(y1, y2), max(y1, y2) + 1):
                for z in range(min(z1, z2), max(z1, z2) + 1):
                    self.stone(x, y, z, aged)

    def log(self, x, y, z, axis="y", stripped=False):
        self.set(x, y, z, SLOG if stripped else LOG, axis=axis)

    def door(self, x, y, z, facing, hinge="left"):
        self.set(x, y, z, DOOR, facing=facing, half="lower", hinge=hinge, open="false")
        self.set(x, y + 1, z, DOOR, facing=facing, half="upper", hinge=hinge, open="false")

    def shutter(self, x, y, z, facing):
        """Window without glass: an opening with an open trapdoor folded against its side."""
        self.set(x, y, z, TD, facing=facing, half="bottom", open="true")

    def bed(self, x, y, z, facing, colour="brown"):
        """Foot at (x, y, z), head one block toward `facing`."""
        dx, dz = {"north": (0, -1), "south": (0, 1), "east": (1, 0), "west": (-1, 0)}[facing]
        self.set(x, y, z, f"minecraft:{colour}_bed", facing=facing, part="foot")
        self.set(x + dx, y, z + dz, f"minecraft:{colour}_bed", facing=facing, part="head")

    def ladder(self, x, y0, y1, z, facing):
        for y in range(y0, y1 + 1):
            self.set(x, y, z, "minecraft:ladder", facing=facing)

    def lamp(self, x, y, z, hanging=True):
        self.set(x, y, z, LANTERN, hanging="true" if hanging else "false")

    def roof(self, x0, x1, z0, z1, y, along, walls=(), infill=PL):
        """Gable roof covering x0..x1, z0..z1 (overhang included), eaves at y. `along` = ridge axis. `walls` = the two gable
        wall lines (z for a ridge along x, x for a ridge along z), filled with `infill` under the slopes."""
        if along == "x":
            a0, a1 = z0, z1
        else:
            a0, a1 = x0, x1
        span = a1 - a0 + 1
        half = (span - 1) // 2 if span % 2 else span // 2 - 1
        for s in range(half + (0 if span % 2 else 1)):
            if s >= half:
                break
            lo, hi = a0 + s, a1 - s
            if along == "x":
                self.fill(x0, y + s, lo, x1, y + s, lo, RF, facing="south", half="bottom", shape="straight")
                self.fill(x0, y + s, hi, x1, y + s, hi, RF, facing="north", half="bottom", shape="straight")
            else:
                self.fill(lo, y + s, z0, lo, y + s, z1, RF, facing="east", half="bottom", shape="straight")
                self.fill(hi, y + s, z0, hi, y + s, z1, RF, facing="west", half="bottom", shape="straight")
            for wl in walls:
                if lo + 1 <= hi - 1:
                    if along == "x":
                        self.fill(wl, y + s, lo + 1, wl, y + s, hi - 1, infill)
                    else:
                        self.fill(lo + 1, y + s, wl, hi - 1, y + s, wl, infill)
        r0, r1 = a0 + half, a1 - half   # ridge cells (1 for odd span, 2 for even)
        if along == "x":
            self.fill(x0, y + half - 1, r0, x1, y + half - 1, r1, RFB) if half else None
            self.fill(x0, y + half, r0, x1, y + half, r1, RFS, type="bottom")
        else:
            self.fill(r0, y + half - 1, z0, r1, y + half - 1, z1, RFB) if half else None
            self.fill(r0, y + half, z0, r1, y + half, z1, RFS, type="bottom")
        for wl in walls:   # the gable wall under the ridge block
            if along == "x":
                self.fill(wl, y + half - 1, r0, wl, y + half - 1, r1, infill) if half else None
            else:
                self.fill(r0, y + half - 1, wl, r1, y + half - 1, wl, infill) if half else None

    def walls(self, y0, y1, mat="planks", posts=(), skip=()):
        """Perimeter walls of the body (0..w-1, 0..d-1) from y0 to y1: planks, or stone; log posts at the corners + `posts`."""
        w, d = self.w, self.d
        for y in range(y0, y1 + 1):
            for x in range(w):
                for z in range(d):
                    if 0 < x < w - 1 and 0 < z < d - 1:
                        continue
                    if (x, z) in skip:
                        continue
                    corner = (x in (0, w - 1) and z in (0, d - 1)) or (x, z) in posts
                    if corner and mat != "stone":
                        self.log(x, y, z)
                    elif mat == "stone":
                        self.stone(x, y, z)
                    else:
                        self.set(x, y, z, PL)

    def band(self, y):
        """Floor band at y: logs lying along each wall (the timber sill of an upper storey), planks inside."""
        w, d = self.w, self.d
        self.fill(1, y, 1, w - 2, y, d - 2, PL)
        for x in range(w):
            self.log(x, y, 0, "x")
            self.log(x, y, d - 1, "x")
        for z in range(1, d - 1):
            self.log(0, y, z, "z")
            self.log(w - 1, y, z, "z")

    def floor(self, mat="stone"):
        for x in range(self.w):
            for z in range(self.d):
                if mat == "stone":
                    self.stone(x, 0, z, 0.12)
                else:
                    self.set(x, 0, z, mat)

    def seat(self, x, y, z, color):
        """A half-high slab with a cushion one can sit on."""
        self.set(x, y, z, SL, type="bottom")
        self.cushions.append((x, y, z, color))

    def done(self, kind, door, front="south", **meta):
        """door = body (x, z) of the cell outside the door. Sidecar coordinates are template-local (offsets added)."""
        out = self.export()
        out["cushions"] = [dict(pos=[x + self.ox, y, z + self.oz], color=c) for x, y, z, c in self.cushions]
        out["meta"] = dict(kind=kind, body=[self.ox, self.oz, self.w, self.d],
                           door=[door[0] + self.ox, door[1] + self.oz], front=front, **meta)
        return out


# ---------------------------------------------------------------- waterfront buildings

def fish_market():
    """Open market hall, 7x7: cobbled floor, six oak posts, gable ends boarded, counters along the back, fish smoked on the
    side. Fisherman's barrels as the job site."""
    b = K(7, 10, 7)
    b.floor()
    for x, z in ((0, 0), (6, 0), (0, 6), (6, 6), (0, 3), (6, 3)):
        for y in range(1, 4):
            b.log(x, y, z)
    for x in range(7):
        b.log(x, 4, 0, "x")
        b.log(x, 4, 6, "x")
    for z in range(1, 6):
        b.log(0, 4, z, "z")
        b.log(6, 4, z, "z")
    b.roof(-1, 7, -1, 7, 4, "x", walls=(0, 6))
    # counters at the back, a smoker and a drying corner at the side
    for x, blk in ((1, BARREL), (2, SL), (3, BARREL), (4, SL), (5, BARREL)):
        if blk == SL:
            b.set(x, 1, 1, SL, type="top")
        else:
            b.set(x, 1, 1, BARREL, facing="up")
    b.set(1, 1, 5, "minecraft:smoker", facing="east", lit="false")
    b.set(5, 1, 5, "minecraft:dried_kelp_block")
    b.set(5, 2, 5, BARREL, facing="up")
    b.set(1, 1, 3, "minecraft:cauldron")
    b.lamp(3, 6, 3)
    return b.done("fish_market", door=(3, 7), job="minecraft:barrel", beds=0, villagers=1, name="Fish market")


def net_loft():
    """Net loft, 5x7, two storeys: stone store below, boarded loft above with a front hatch and a hoist beam under the
    gable. Shepherd's loom (nets)."""
    b = K(5, 12, 7)
    b.floor()
    b.walls(1, 3, "stone")
    b.door(2, 1, 6, "south")
    b.shutter(0, 2, 3, "west")
    b.shutter(4, 2, 3, "east")
    b.band(4)
    b.walls(5, 7, "planks")
    b.set(2, 5, 6, "minecraft:air")
    b.set(2, 6, 6, "minecraft:air")
    b.set(2, 5, 6, TD, facing="south", half="bottom", open="true")
    b.shutter(0, 6, 3, "west")
    b.shutter(4, 6, 3, "east")
    b.roof(-1, 5, -1, 7, 7, "z", walls=(0, 6))
    b.set(2, 8, 7, FN)
    b.set(2, 7, 7, CHAIN)
    # inside: loom, barrels, ladder to the loft; loft: a bed and a chest
    b.set(1, 1, 1, "minecraft:loom", facing="south")
    b.set(3, 1, 4, BARREL, facing="up")
    b.set(1, 1, 4, BARREL, facing="up")
    b.ladder(3, 1, 4, 1, "south")
    b.bed(1, 5, 3, "north")
    b.set(3, 5, 4, "minecraft:chest", facing="west")
    b.lamp(2, 3, 3)
    b.set(2, 4, 3, PL)
    return b.done("net_loft", door=(2, 7), job="minecraft:loom", beds=1, villagers=1, name="Net loft")


def warehouse():
    """Warehouse, 7x9: stone ground storey with a cart door, boarded storage loft, gable to the quay with a hoist."""
    b = K(7, 13, 9)
    b.floor()
    b.walls(1, 3, "stone")
    b.door(3, 1, 8, "south")
    for x in (1, 5):
        b.shutter(x, 2, 8, "south")
    for z in (2, 6):
        b.shutter(0, 2, z, "west")
        b.shutter(6, 2, z, "east")
    b.band(4)
    b.walls(5, 7, "planks", posts=((0, 4), (6, 4)))
    b.set(3, 5, 8, "minecraft:air")
    b.set(3, 6, 8, "minecraft:air")
    b.set(3, 5, 8, TD, facing="south", half="bottom", open="true")
    b.roof(-1, 7, -1, 9, 7, "z", walls=(0, 8))
    b.set(3, 9, 9, FN)
    b.set(3, 8, 9, CHAIN)
    # goods: barrels and chests along the walls, ladder up
    for x, z in ((1, 1), (2, 1), (1, 2), (5, 1), (5, 2), (5, 5), (5, 6), (1, 6)):
        b.set(x, 1, z, BARREL, facing="up")
    b.set(1, 2, 1, BARREL, facing="up")
    b.set(5, 2, 1, BARREL, facing="up")
    b.set(1, 1, 4, "minecraft:chest", facing="east")
    b.ladder(3, 1, 4, 1, "south")
    for x, z in ((1, 2), (5, 2), (1, 6), (5, 6), (2, 6)):
        b.set(x, 5, z, BARREL, facing="up")
    b.lamp(3, 3, 5)
    b.set(3, 4, 5, PL)
    return b.done("warehouse", door=(3, 9), job=None, beds=0, villagers=0, name="Warehouse")


def tavern():
    """Tavern, 7x9 + a jettied upper storey over the front: stone tap room with a counter, tables and a kitchen smoker;
    two rooms upstairs. Butcher's smoker."""
    b = K(7, 13, 10)
    b.d = 9   # body (graded footprint) is the ground storey; z = 9 is the jetty overhead
    b.floor()
    b.walls(1, 3, "stone")
    b.door(3, 1, 8, "south")
    for x in (1, 5):
        b.shutter(x, 2, 8, "south")
    for z in (3, 6):
        b.shutter(0, 2, z, "west")
        b.shutter(6, 2, z, "east")
    # upper storey jettied 1 block over the front on corbels
    b.d = 10
    b.fill(1, 4, 1, 5, 4, 8, PL)
    for x in range(7):
        b.log(x, 4, 0, "x")
        b.log(x, 4, 9, "x")
    for z in range(1, 9):
        b.log(0, 4, z, "z")
        b.log(6, 4, z, "z")
    b.fill(1, 4, 9, 5, 4, 9, PL)
    for x in (0, 6):
        b.set(x, 3, 9, ST, facing="north", half="top")
    b.walls(5, 7, "planks", posts=((0, 5), (6, 5), (3, 9)))
    for x in (1, 5):
        b.shutter(x, 6, 9, "south")
    for z in (3, 7):
        b.shutter(0, 6, z, "west")
        b.shutter(6, 6, z, "east")
    b.roof(-1, 7, -1, 10, 7, "z", walls=(0, 9))
    b.d = 9
    # tap room
    for x in (1, 2, 3):
        b.set(x, 1, 2, SL, type="top")
    b.set(1, 1, 1, BARREL, facing="south")
    b.set(2, 1, 1, BARREL, facing="south")
    b.set(4, 1, 1, "minecraft:smoker", facing="south", lit="false")
    b.ladder(5, 1, 4, 1, "south")
    for tx in (1, 5):   # a table at each side wall, the way to the bar free between them; no fake furniture (MM-D783)
        b.set(tx, 1, 5, SL, type="top")
        b.seat(tx, 1, 4, "red")
        b.seat(tx, 1, 6, "red")
    b.lamp(3, 3, 4)
    b.lamp(4, 3, 9)   # over the door, under the jetty
    # rooms
    b.bed(1, 5, 2, "north", "red")
    b.bed(1, 5, 6, "south", "brown")
    b.set(4, 5, 7, "minecraft:chest", facing="west")
    return b.done("tavern", door=(3, 9), job="minecraft:smoker", beds=2, villagers=2, name="Tavern")


def chandlery():
    """Chandlery (ship's supplies), 5x6: timber shop on a stone plinth, counter window to the street, eaves to the front.
    Toolsmith's smithing table."""
    b = K(5, 9, 6)
    b.floor()
    b.walls(1, 3, "planks")
    b.door(1, 1, 5, "south", hinge="right")
    b.set(3, 1, 5, SL, type="top")
    b.set(3, 2, 5, "minecraft:air")
    b.shutter(0, 2, 2, "west")
    b.shutter(4, 2, 2, "east")
    b.fill(0, 4, 0, 4, 4, 0, PL)
    b.roof(-1, 5, -1, 6, 3, "x", walls=(0, 4))
    b.set(1, 1, 1, "minecraft:smithing_table")
    b.set(3, 1, 1, BARREL, facing="up")
    b.set(2, 1, 1, BARREL, facing="up")
    b.set(3, 1, 3, "minecraft:chest", facing="west")
    b.set(3, 1, 4, SL, type="top")
    b.lamp(2, 4, 3)
    b.set(2, 5, 3, RFB)
    return b.done("chandlery", door=(1, 6), job="minecraft:smithing_table", beds=0, villagers=1, name="Chandlery")


def harbourmaster():
    """Harbourmaster's house, 5x5: stone ground floor, boarded upper room, a railed lookout on the roof with a lantern
    canopy. Cartographer's table."""
    b = K(5, 13, 5)
    b.floor()
    b.walls(1, 3, "stone")
    b.door(2, 1, 4, "south")
    b.shutter(0, 2, 2, "west")
    b.shutter(4, 2, 2, "east")
    b.band(4)
    b.walls(5, 7, "planks")
    b.shutter(2, 6, 4, "south")
    b.shutter(0, 6, 2, "west")
    b.shutter(4, 6, 2, "east")
    b.band(8)
    for x in range(5):
        for z in range(5):
            if x in (0, 4) or z in (0, 4):
                b.set(x, 9, z, FN)
    for x, z in ((0, 0), (4, 0), (0, 4), (4, 4)):
        b.set(x, 10, z, FN)
    b.fill(-1, 11, -1, 5, 11, 5, RFS, type="bottom")
    b.fill(0, 11, 0, 4, 11, 4, RFB)
    b.fill(1, 12, 1, 3, 12, 3, RFS, type="bottom")
    b.lamp(2, 10, 2)
    b.set(2, 9, 2, "minecraft:air")
    b.ladder(3, 1, 8, 1, "south")
    b.set(3, 9, 1, "minecraft:air")
    b.set(1, 1, 1, "minecraft:cartography_table")
    b.set(1, 1, 3, "minecraft:chest", facing="east")
    b.bed(1, 5, 2, "north")
    b.lamp(2, 3, 2)
    return b.done("harbourmaster", door=(2, 5), job="minecraft:cartography_table", beds=1, villagers=1, name="Harbourmaster")


def customs_house():
    """Customs house, 7x6: stone ground floor with the door in the middle, boarded upper floor, eaves to the quay.
    Librarian's lectern (the ledger)."""
    b = K(7, 12, 6)
    b.floor()
    b.walls(1, 3, "stone")
    b.door(3, 1, 5, "south")
    for x in (1, 5):
        b.shutter(x, 2, 5, "south")
    b.band(4)
    b.walls(5, 7, "planks", posts=((3, 0), (3, 5)))
    for x in (1, 5):
        b.shutter(x, 6, 5, "south")
    b.roof(-1, 7, -1, 6, 7, "x", walls=(0, 6))
    b.set(1, 1, 1, "minecraft:lectern", facing="south")
    b.set(5, 1, 1, "minecraft:chest", facing="south")
    b.set(4, 1, 1, BARREL, facing="up")
    b.ladder(5, 1, 4, 2, "west")
    b.set(1, 5, 1, BARREL, facing="up")
    b.bed(4, 5, 1, "west")
    b.lamp(3, 3, 3)
    return b.done("customs_house", door=(3, 6), job="minecraft:lectern", beds=1, villagers=1, name="Customs house")


def boathouse():
    """Boathouse, 5x10: back 3 rows on land (stone floor, door to the land), 7 rows over the water on log piles with a
    3-wide slip between two catwalks, open to the sea under the front gable."""
    b = K(5, 8, 10)
    b.d = 10
    b.stone_fill(0, 0, 0, 4, 0, 2)
    piles = []
    for z in range(3, 10):
        for x in (0, 4):
            if z in (3, 6, 9):
                b.log(x, 0, z)
                piles.append([x + b.ox, z + b.oz, 0])
            else:
                b.set(x, 0, z, PL)
    for z in range(10):
        for y in range(1, 4):
            if z in (0, 3, 6, 9):
                b.log(0, y, z)
                b.log(4, y, z)
            else:
                b.set(0, y, z, PL)
                b.set(4, y, z, PL)
    b.stone_fill(1, 1, 0, 3, 3, 0)
    b.door(2, 1, 0, "north")
    b.shutter(0, 2, 4, "west")
    b.shutter(4, 2, 7, "east")
    b.roof(-1, 5, -1, 10, 3, "z", walls=(0, 9))
    for x in (1, 2, 3):   # open front: no gable fill under the eave line
        b.set(x, 3, 9, "minecraft:air")
    b.fill(1, 3, 9, 3, 3, 9, PL)
    b.set(1, 1, 1, BARREL, facing="up")
    b.set(3, 1, 1, "minecraft:crafting_table")
    b.set(3, 1, 2, BARREL, facing="up")
    b.lamp(2, 2, 6)
    b.set(2, 3, 6, PL)
    out = b.done("boathouse", door=(2, -1), front="north", job=None, beds=0, villagers=0, name="Boathouse")
    out["meta"]["wetFrom"] = 3 + b.oz   # template rows z >= this must be open water; rows before it dry land
    out["meta"]["boat"] = [2 + b.ox, 6 + b.oz]
    out["pilings"] = piles
    return out


# ---------------------------------------------------------------- houses (port town)

def cottage():
    """One-storey cottage, 5x6, eaves to the street, one bed."""
    b = K(5, 9, 6)
    b.floor()
    b.walls(1, 3, "planks")
    b.door(2, 1, 5, "south")
    b.shutter(0, 2, 2, "west")
    b.shutter(4, 2, 2, "east")
    b.shutter(2, 2, 0, "north")
    b.fill(1, 4, 0, 3, 4, 0, PL)
    b.roof(-1, 5, -1, 6, 3, "x", walls=(0, 4))
    b.bed(3, 1, 2, "north")
    b.set(1, 1, 1, "minecraft:crafting_table")
    b.set(1, 1, 3, "minecraft:chest", facing="east")
    b.lamp(2, 4, 3)
    b.set(2, 5, 3, RFB)
    return b.done("cottage", door=(2, 6), job=None, beds=1, villagers=1, name="Cottage")


def house_tall():
    """Two-storey house, 5x7, gable to the street: stone below, boarded above, two beds upstairs."""
    b = K(5, 12, 7)
    b.floor()
    b.walls(1, 3, "stone")
    b.door(2, 1, 6, "south")
    b.shutter(0, 2, 3, "west")
    b.shutter(4, 2, 3, "east")
    b.band(4)
    b.walls(5, 7, "planks")
    b.shutter(2, 6, 6, "south")
    b.shutter(0, 6, 4, "west")
    b.roof(-1, 5, -1, 7, 7, "z", walls=(0, 6))
    b.ladder(3, 1, 4, 1, "south")
    b.set(1, 1, 1, "minecraft:furnace", facing="south", lit="false")
    b.set(1, 1, 4, BARREL, facing="up")
    b.bed(1, 5, 2, "north")
    b.bed(3, 5, 5, "south", "red")
    b.lamp(2, 3, 3)
    b.set(2, 4, 3, PL)
    return b.done("house_tall", door=(2, 7), job=None, beds=2, villagers=2, name="Town house")


def house_wide():
    """Wide one-storey house, 7x6, eaves to the street, timber-framed, two beds."""
    b = K(7, 10, 6)
    b.floor()
    b.walls(1, 3, "planks", posts=((3, 0), (3, 5)))
    b.set(3, 1, 5, PL)
    b.set(3, 2, 5, PL)
    b.set(3, 3, 5, PL)
    b.log(2, 1, 5)
    b.log(2, 2, 5)
    b.log(2, 3, 5)
    b.door(3, 1, 5, "south")
    b.log(4, 1, 5)
    b.log(4, 2, 5)
    b.log(4, 3, 5)
    b.shutter(1, 2, 5, "south")
    b.shutter(5, 2, 5, "south")
    b.shutter(0, 2, 2, "west")
    b.shutter(6, 2, 2, "east")
    b.fill(0, 4, 0, 6, 4, 0, PL)
    b.fill(0, 4, 5, 6, 4, 5, PL)
    b.roof(-1, 7, -1, 6, 4, "x", walls=(0, 6))
    b.bed(1, 1, 2, "north")
    b.bed(5, 1, 2, "north", "red")
    b.set(3, 1, 1, "minecraft:crafting_table")
    b.set(4, 1, 1, BARREL, facing="up")
    b.lamp(3, 3, 3)
    return b.done("house_wide", door=(3, 6), job=None, beds=2, villagers=2, name="Long house")


def market_square():
    """Market square, 11x11, laid at the quay head: path paving framed in cobbles, a bell on a timber frame, two stalls
    and lamp posts at the corners."""
    b = K(11, 6, 11, 0, 0)
    for x in range(11):
        for z in range(11):
            edge = x in (0, 10) or z in (0, 10)
            cross = x == 5 or z == 5
            if edge or cross:
                b.stone(x, 0, z, 0.1)
            else:
                b.set(x, 0, z, PATH)
    b.log(4, 1, 5); b.log(4, 2, 5); b.log(4, 3, 5)
    b.log(6, 1, 5); b.log(6, 2, 5); b.log(6, 3, 5)
    for x in (4, 5, 6):
        b.log(x, 4, 5, "x")
    b.set(5, 3, 5, "minecraft:bell", attachment="ceiling", facing="south")
    for sx, sz in ((1, 1), (7, 7)):
        for u in (0, 2):
            for v in (0, 2):
                b.set(sx + u, 1, sz + v, FN)
                b.set(sx + u, 2, sz + v, FN)
        b.fill(sx, 3, sz, sx + 2, 3, sz + 2, RFS, type="bottom")
        b.set(sx + 1, 1, sz, SL, type="top")
        b.set(sx + 1, 1, sz + 1, BARREL, facing="up")
    for x, z in ((0, 10), (10, 0)):
        b.set(x, 1, z, FN); b.set(x, 2, z, FN); b.lamp(x, 3, z, hanging=False)
    b.set(9, 1, 1, BARREL, facing="up"); b.set(9, 1, 2, BARREL, facing="up")
    b.set(1, 1, 9, "minecraft:composter")
    return b.done("market_square", door=(5, 11), job=None, beds=0, villagers=0, name="Market square")


# ---------------------------------------------------------------- dock heads (same footprint, shoreZ and berth as port_tN)

def landing(b, x, z, toward, stone=True):
    """Landing step (DECISIONS 2026-12-09 quay steps; check: tools/rugged-villages/access.py): the deck/quay cell (x, z) at y3 becomes
    a stair rising away from the water, and the water cell beyond it (toward N/S/E/W, water layer y2) becomes a block at water level
    (top 0.125 above the surface): boat -> block -> stair -> deck, and a swimmer can climb out. Stone on stone, oak on timber."""
    dx, dz, face = {"S": (0, 1, "north"), "N": (0, -1, "south"), "E": (1, 0, "west"), "W": (-1, 0, "east")}[toward]
    b.set(x, 3, z, CBS if stone else ST, facing=face, half="bottom", shape="straight")
    b.set(x + dx, 2, z + dz, CB if stone else PL)
    b.clear(x + dx, 3, z + dz, x + dx, 5, z + dz)


def dock_t1():
    """T1 dock head, 13x17 (port_t1 footprint): cobbled quay with a landing step, a plank jetty on log piles, bollards,
    a lamp at the jetty end. Deck at y3 (sea level)."""
    b = gen_ports.Builder(13, 9, 17)
    b.shore_z = 5
    for x in range(13):
        for z in range(5):
            for y in range(0, 3):
                b.set(x, y, z, CB)
            b.set(x, 3, z, GROUND)
    for x in range(1, 12):
        for z in (3, 4):
            b.set(x, 3, z, MCB if (x * 7 + z) % 5 == 0 else CB)
    for z in range(0, 3):
        for x in (5, 6, 7):
            b.set(x, 3, z, PATH)
    for x in (2, 10):
        b.set(x, 4, 4, CBW)
    b.set(10, 2, 5, CBS, facing="north", half="bottom", waterlogged="true")
    for px in (5, 7):
        for pz in (6, 9, 13):
            b.piling(px, pz, 3, LOG)
    b.fill(5, 3, 5, 7, 3, 13, PL)
    for z in (8, 12):
        b.set(5, 4, z, FN)
        b.set(7, 4, z, FN)
    b.fill(7, 4, 13, 7, 5, 13, FN)
    b.set(7, 6, 13, LANTERN, hanging="false")
    b.set(8, 4, 3, BARREL, facing="up")
    b.set(9, 4, 3, BARREL, facing="up")
    b.set(3, 4, 3, "minecraft:dried_kelp_block")
    for x in (3, 4, 8, 9): landing(b, x, 4, "S")                      # quay edge pairs
    landing(b, 5, 10, "W", False); landing(b, 7, 10, "E", False); landing(b, 6, 13, "S", False)   # jetty sides and end
    res = b.export()
    res["meta"] = {"name": "Harbour T1 dock head", "berth": {"x": 1, "y": 2, "z": 7, "w": 3, "h": 3, "d": 7}}
    return res


def dock_t2():
    """T2 dock head, 21x25 (port_t2 footprint): stone quay wall across the front with bollards and a landing stair, a
    cobbled apron, the road head, and a 5-wide timber pier with a crane, widening into a pier head. Berth kept clear."""
    b = gen_ports.Builder(21, 13, 25)
    b.shore_z = 7
    rnd = random.Random(2)
    for x in range(21):
        for z in range(7):
            for y in range(0, 3):
                b.set(x, y, z, CB)
            b.set(x, 3, z, GROUND)
    for x in range(21):
        for z in (4, 5, 6):
            b.set(x, 3, z, MCB if rnd.random() < 0.15 else CB)
    for z in range(0, 4):
        for x in (9, 10, 11):
            b.set(x, 3, z, PATH)
    for x in (3, 7, 11):
        b.set(x, 4, 6, CBW)
    b.set(0, 2, 7, CBS, facing="north", half="bottom", waterlogged="true")
    b.set(0, 1, 8, CBS, facing="north", half="bottom", waterlogged="true")
    for px in (14, 18):
        for pz in (8, 11, 14, 17, 20, 23):
            b.piling(px, pz, 3, LOG)
    for px, pz in ((13, 21), (19, 21)):
        b.piling(px, pz, 3, LOG)
    b.fill(14, 3, 7, 18, 3, 23, PL)
    b.fill(13, 3, 20, 19, 3, 23, PL)
    for z in (10, 16):
        b.set(14, 4, z, FN)
        b.set(18, 4, z, FN)
    b.set(13, 4, 22, FN)
    b.set(19, 4, 22, FN)
    for x, z in ((18, 9), (14, 22)):
        b.fill(x, 4, z, x, 6, z, FN)
        b.set(x, 7, z, LANTERN, hanging="false")
    # crane: mast, jib out over the berth edge, chain and a load
    b.fill(17, 4, 13, 17, 9, 13, LOG, axis="y")
    b.fill(13, 10, 13, 17, 10, 13, LOG, axis="x")
    b.set(16, 9, 13, ST, facing="east", half="top")
    b.fill(13, 7, 13, 13, 9, 13, CHAIN)
    b.set(13, 6, 13, BARREL, facing="up")
    b.set(10, 4, 5, "smallships:dockyard", facing="south")
    b.cargo_cluster(15, 4, 4, barrels=3, add_chest=False)
    b.set(5, 4, 4, BARREL, facing="up")
    b.set(4, 4, 4, "minecraft:dried_kelp_block")
    for x in (5, 6, 9, 10): landing(b, x, 6, "S")                     # quay edge pairs
    for z in (9, 12, 18): landing(b, 14, z, "W", False)                # pier sides and end
    for z in (12, 18): landing(b, 18, z, "E", False)
    landing(b, 16, 23, "S", False)
    res = b.export()
    res["meta"] = {"name": "Harbour T2 dock head", "berth": {"x": 2, "y": 2, "z": 8, "w": 11, "h": 6, "d": 8}}
    return res


def dock_t3():
    """T3 dock head, 42x73 (port_t3 footprint): stone quay across the front, a stone breakwater mole on the west side
    ending in a lighthouse (no glass: an open lamp room under a stone cap), a timber cargo pier with two cranes on the
    east side. The mole is solid to the seabed (stone pilings)."""
    W, D, SHORE = 42, 73, 8
    b = gen_ports.Builder(W, 22, D)
    b.shore_z = SHORE
    rnd = random.Random(3)
    stone_piles = []
    for x in range(W):
        for z in range(SHORE):
            for y in range(0, 3):
                b.set(x, y, z, CB)
            b.set(x, 3, z, GROUND)
        for z in range(4, SHORE):
            b.set(x, 3, z, MCB if rnd.random() < 0.15 else CB)
    for z in range(0, 4):
        for x in range(19, 24):
            b.set(x, 3, z, PATH)
    for x in range(10, 36, 5):
        b.set(x, 4, 7, CBW)
    # breakwater mole x1..6, z8..64, parapet on the sea side
    for x in range(1, 7):
        for z in range(SHORE, 65):
            for y in range(0, 4):
                b.set(x, y, z, MCB if rnd.random() < 0.2 else CB)
            stone_piles.append([x, z, 0])
    for z in range(SHORE, 65):
        b.set(1, 4, z, CBW)
    for z in range(12, 64, 8):
        b.set(6, 4, z, CBW)
    # mole head with the lighthouse
    for x in range(0, 8):
        for z in range(65, 72):
            for y in range(0, 4):
                b.set(x, y, z, CB)
            stone_piles.append([x, z, 0])
    for y in range(4, 14):
        for x in range(1, 6):
            for z in range(66, 71):
                if x in (1, 5) or z in (66, 70):
                    b.set(x, y, z, MCB if rnd.random() < 0.15 else CB)
    b.set(3, 4, 66, DOOR, facing="north", half="lower", hinge="left", open="false")
    b.set(3, 5, 66, DOOR, facing="north", half="upper", hinge="left", open="false")
    for y in range(4, 14):
        b.set(3, y, 69, "minecraft:ladder", facing="north")
    b.fill(1, 14, 66, 5, 14, 70, CB)
    b.set(3, 14, 69, "minecraft:ladder", facing="north")
    for x, z in ((1, 66), (5, 66), (1, 70), (5, 70)):
        b.fill(x, 15, z, x, 16, z, CBW)
    b.set(3, 15, 68, "minecraft:glowstone")
    for x, z in ((2, 67), (4, 69)):
        b.set(x, 16, z, LANTERN, hanging="true")
    b.fill(0, 17, 65, 6, 17, 71, CBSL, type="bottom")
    b.fill(1, 17, 66, 5, 17, 70, CB)
    b.fill(2, 18, 67, 4, 18, 69, CBSL, type="bottom")
    for x in range(0, 8):
        b.set(x, 4, 71, CBW)
    # east cargo pier x36..40, z8..68
    for px in (36, 40):
        for pz in range(9, 69, 4):
            b.piling(px, pz, 3, LOG)
    b.fill(36, 3, SHORE, 40, 3, 68, PL)
    for lz in (16, 32, 48, 64):
        b.fill(36, 4, lz, 36, 6, lz, FN)
        b.set(36, 7, lz, LANTERN, hanging="false")
    for cz in (20, 48):
        b.fill(39, 4, cz, 39, 11, cz, LOG, axis="y")
        b.fill(34, 12, cz, 39, 12, cz, LOG, axis="x")
        b.set(38, 11, cz, ST, facing="east", half="top")
        b.fill(34, 8, cz, 34, 11, cz, CHAIN)
        b.set(34, 7, cz, BARREL, facing="up")
    b.cargo_cluster(38, 4, 30, barrels=3, add_chest=False)
    b.set(21, 4, 6, "smallships:dockyard", facing="south")
    b.cargo_cluster(25, 4, 5, barrels=3, add_chest=False)
    for x in (12, 13, 17, 18, 28, 29, 33, 34): landing(b, x, 7, "S")  # quay edge pairs
    for z in (16, 32, 48): landing(b, 6, z, "E")                       # breakwater mole, basin side
    landing(b, 7, 68, "E")                                             # mole head
    for z in (24, 40, 56):                                             # cargo pier sides and end
        landing(b, 36, z, "W", False); landing(b, 40, z, "E", False)
    landing(b, 38, 68, "S", False)
    res = b.export()
    res["meta"] = {"name": "Harbour T3 dock head", "berth": {"x": 8, "y": 2, "z": 9, "w": 28, "h": 10, "d": 60}}
    res["stonePilings"] = stone_piles
    return res


def quay(tier, W):
    """River quay (Q72 approach 3, flag integratedPort): a stone quay wall along the bank with a landing stage parallel to it.
    Nothing juts into the channel: the wall is flush with the bank, the stage is 2 wide beside it, ships lie alongside.
    Local axes as the dock heads: x along the bank, +z toward the water. Land rows 0..SHORE-1, wall at z=SHORE, stage SHORE+1..SHORE+2,
    berth lane SHORE+3..SHORE+6. Deck and wall top at y3 (sea level)."""
    SHORE, D = 5, 12
    b = gen_ports.Builder(W, 14 if tier >= 2 else 9, D)
    b.shore_z = SHORE
    rnd = random.Random(40 + tier)
    for x in range(W):
        for z in range(SHORE):
            for y in range(0, 3):
                b.set(x, y, z, CB)
            b.set(x, 3, z, GROUND)
        for z in (SHORE - 2, SHORE - 1):
            b.set(x, 3, z, MCB if rnd.random() < 0.15 else CB)
        for y in range(0, 3):
            b.set(x, y, SHORE, CB)
        b.set(x, 3, SHORE, MCB if rnd.random() < 0.15 else CB)
    mid = W // 2
    for z in range(0, SHORE - 2):
        for x in range(mid - 1, mid + 2):
            b.set(x, 3, z, PATH)
    stone_piles = [[x, SHORE, 3] for x in range(W)]
    # landing stage on log piles, two wide, flush with the wall top; steps down into the water at its ends
    x0, x1 = (3, W - 4) if tier == 1 else (2, W - 3)
    for x in range(x0, x1 + 1):
        for z in (SHORE + 1, SHORE + 2):
            b.set(x, 3, z, PL)
    for x in range(x0, x1 + 1, 4):
        b.piling(x, SHORE + 2, 3, LOG)
    for x in range(x0 + 2, x1, 5):
        b.set(x, 4, SHORE + 2, FN)
    # bollards along the wall edge, lamp posts on the apron
    for x in range(4, W - 3, 6):
        b.set(x, 4, SHORE - 1, CBW)
    for x in range(2, W - 1, 8):
        b.lamp_post(x, SHORE - 3, 3, FN)
    b.cargo_cluster(W - 3, 4, SHORE - 3, barrels=2, add_chest=False)
    b.set(2, 4, SHORE - 2, "minecraft:dried_kelp_block")
    if tier >= 2:  # a crane at the stage head: mast on the apron, jib over the stage
        cx = x1 - 1
        b.fill(cx, 4, SHORE - 1, cx, 10, SHORE - 1, LOG, axis="y")
        b.fill(cx, 11, SHORE - 1, cx, 11, SHORE + 2, LOG, axis="z")
        b.set(cx, 10, SHORE, ST, facing="south", half="top")
        b.fill(cx, 8, SHORE + 2, cx, 10, SHORE + 2, CHAIN)
        b.set(cx, 7, SHORE + 2, BARREL, facing="up")
    if tier >= 3:
        cx = x0 + 3
        b.fill(cx, 4, SHORE - 1, cx, 10, SHORE - 1, LOG, axis="y")
        b.fill(cx, 11, SHORE - 1, cx, 11, SHORE + 2, LOG, axis="z")
        b.set(cx, 10, SHORE, ST, facing="south", half="top")
        b.fill(cx, 8, SHORE + 2, cx, 10, SHORE + 2, CHAIN)
        b.set(cx, 7, SHORE + 2, BARREL, facing="up")
    for x in (x0 + 4, x0 + 5, x1 - 4, x1 - 3): landing(b, x, SHORE + 2, "S", False)   # stage outside edge
    landing(b, x0, SHORE + 1, "W", False); landing(b, x1, SHORE + 1, "E", False)    # both stage ends
    res = b.export()
    res["meta"] = {"name": f"River quay T{tier}", "berth": {"x": 1, "y": 2, "z": SHORE + 3, "w": W - 2, "h": 3 + 2 * (tier - 1), "d": 4}}
    res["stonePilings"] = stone_piles
    return res


def quay_t1(): return quay(1, 14)
def quay_t2(): return quay(2, 22)
def quay_t3(): return quay(3, 34)


PIECES = [fish_market, net_loft, warehouse, tavern, chandlery, harbourmaster, customs_house, boathouse,
          cottage, house_tall, house_wide, market_square]
DOCKS = {"dock_t1": dock_t1, "dock_t2": dock_t2, "dock_t3": dock_t3, "quay_t1": quay_t1, "quay_t2": quay_t2, "quay_t3": quay_t3}


def check(pid, st):
    bad = [e["name"] for e in st["palette"] if any(f in e["name"] for f in FORBIDDEN)]
    if bad:
        raise SystemExit(f"{pid}: forbidden blocks {sorted(set(bad))}")


def build():
    out = {}
    for fn in PIECES:
        st = fn()
        out[st["meta"]["kind"]] = st
    for pid, fn in DOCKS.items():
        out[pid] = fn()
    for pid, st in out.items():
        check(pid, st)
    return out


def main():
    OUT.mkdir(parents=True, exist_ok=True)
    side = {"pieces": {}, "docks": {}}
    for pid, st in build().items():
        (OUT / f"{pid}.nbt").write_bytes(gzip.compress(export_nbt.to_nbt(st), mtime=0))
        if pid.startswith(("dock_", "quay_")):
            side["docks"][pid] = {"size": st["size"], "shoreZ": st["shoreZ"], "pilings": st["pilings"],
                                  "stonePilings": st.get("stonePilings", []), "berth": st["meta"]["berth"]}
        else:
            m = st["meta"]
            side["pieces"][pid] = {"size": st["size"], **m, "pilings": st.get("pilings", [])}
    (OUT / "pieces.json").write_text(json.dumps(side, indent=1), encoding="utf-8")
    # river quays are port footprints too: the site search reads them from ports_structures.json as quay_t<N>_plains
    sp = OUT.parent / "ports_structures.json"
    ps = json.loads(sp.read_text(encoding="utf-8"))
    for pid, d in side["docks"].items():
        if pid.startswith("quay_"):
            ps[pid + "_plains"] = {"tier": int(pid[6]), "style": "plains", "log": LOG, "size": d["size"], "shoreZ": d["shoreZ"],
                                   "pilings": d["pilings"], "berth": d["berth"], "dockyard": False}
    sp.write_text(json.dumps(ps, indent=1), encoding="utf-8")
    print(f"wrote {len(side['pieces'])} pieces + {len(side['docks'])} dock heads -> {OUT}")


def render(client_jar, out_dir):
    """Iso render of every piece on a grass pad (docks on water), real block textures (tools/bridge-designs/render.py)."""
    import numpy as np
    sys.path.insert(0, str(HERE.parents[1] / "tools/bridge-designs"))
    sys.path.insert(0, str(HERE.parents[1] / "tools/spawn-catalogue"))
    import render as R
    import render_world as rw
    out = Path(out_dir); out.mkdir(parents=True, exist_ok=True)
    cols = rw.Colours(rw.Jars([client_jar]))
    for pid, st in build().items():
        sx, sy, sz = st["size"]
        pad = 3
        dock = pid.startswith("dock_")
        lift = 3 if not dock else 0
        H = sy + lift + 2
        names = ["minecraft:air", "minecraft:grass_block", "minecraft:water", "minecraft:sand"]
        idx = {n: i for i, n in enumerate(names)}
        vol = np.zeros((H, sz + 2 * pad, sx + 2 * pad), dtype=np.int64)
        wet = st["meta"].get("wetFrom")
        if dock:
            vol[0, :, :] = idx["minecraft:sand"]
            vol[1:3, :, :] = idx["minecraft:water"]
            vol[1:4, : st["shoreZ"] + pad, :] = idx["minecraft:grass_block"]
        else:
            vol[0:lift, :, :] = idx["minecraft:grass_block"]
            if wet is not None:
                vol[1:lift, wet + pad:, :] = idx["minecraft:water"]
        for blk in st["placeBlocks"]:
            e = st["palette"][blk["state"]]
            n = e["name"] + ("[" + ",".join(f"{k}={v}" for k, v in sorted(e.get("props", {}).items())) + "]" if e.get("props") else "")
            if n not in idx:
                idx[n] = len(names); names.append(n)
            x, y, z = blk["pos"]
            vol[y + lift, z + pad, x + pad] = idx[n]
        R.iso(names, vol, cols, str(out / f"{pid}.png"), iso_width=900 if not dock else 1400, sky=(178, 206, 236, 255))
        print(out / f"{pid}.png")


if __name__ == "__main__":
    if len(sys.argv) > 1 and sys.argv[1] == "--render":
        render(sys.argv[2], sys.argv[3])
    else:
        main()
