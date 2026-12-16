#!/usr/bin/env python3
"""Procedural generator for Tier 1-3 vanilla-block Port structures + 3D viewer JSON.

All structural blocks are vanilla (only an optional single-block smallships:dockyard
job-site marker at T2/T3 quays for the Shipwright villager).
"""
from __future__ import annotations

import collections
import json
from pathlib import Path

OUT_JSON = Path(__file__).resolve().parent / "viewer" / "buildings.json"

# Only the plains base is generated: the village style (shared table data/tradewind/palettes) is applied at placement by
# PaletteSwapProcessor, using Palettes.BASE_ROLES to map these blocks to the style roles. Do not re-add per-style templates.
STYLES: dict[str, dict[str, str]] = {
    "plains": {
        "label": "Plains (Oak & Stone)",
        "planks": "minecraft:oak_planks",
        "log": "minecraft:oak_log",
        "slab": "minecraft:oak_slab",
        "stairs": "minecraft:oak_stairs",
        "fence": "minecraft:oak_fence",
        "wall_stone": "minecraft:cobblestone",
        "trim_stone": "minecraft:stone_bricks",
        "accent": "minecraft:light_gray_terracotta",
        "roof": "minecraft:spruce_stairs",
        "roof_slab": "minecraft:spruce_slab",
        "roof_block": "minecraft:spruce_planks",
        "shore": "minecraft:grass_block",
        "seabed": "minecraft:sand",
    },
}


class Builder:
    """Voxel builder mapping (x, y, z) -> (block_name, props)."""

    def __init__(self, sx: int, sy: int, sz: int):
        self.sx, self.sy, self.sz = sx, sy, sz
        self.cells: dict[tuple[int, int, int], tuple[str, dict[str, str]]] = {}
        self.ctx: dict[tuple[int, int, int], tuple[str, dict[str, str]]] = {}  # preview-only terrain/water
        self.pilings: list[list[int]] = []  # [x, z, top_y]; runtime extends each down to the real seabed
        self.shore_z = 0
        self.dx = 0  # section offsets applied to every set() (lets a block of code be shifted without renumbering)
        self.dz = 0

    def set(self, x: int, y: int, z: int, block: str, **props: str) -> None:
        x += self.dx
        z += self.dz
        if 0 <= x < self.sx and 0 <= y < self.sy and 0 <= z < self.sz:
            if block == "minecraft:air":
                self.cells.pop((x, y, z), None)
            else:
                self.cells[(x, y, z)] = (block, dict(props))

    def fill(self, x1: int, y1: int, z1: int, x2: int, y2: int, z2: int, block: str, **props: str) -> None:
        for x in range(min(x1, x2), max(x1, x2) + 1):
            for y in range(min(y1, y2), max(y1, y2) + 1):
                for z in range(min(z1, z2), max(z1, z2) + 1):
                    self.set(x, y, z, block, **props)

    def clear(self, x1: int, y1: int, z1: int, x2: int, y2: int, z2: int) -> None:
        self.fill(x1, y1, z1, x2, y2, z2, "minecraft:air")

    def piling(self, x: int, z: int, top_y: int, block: str) -> None:
        self.pilings.append([x + self.dx, z + self.dz, top_y])
        self.fill(x, 0, z, x, top_y, z, block)

    def lamp_post(self, x: int, z: int, base_y: int, fence: str, boom_dz: int = 0) -> None:
        self.fill(x, base_y + 1, z, x, base_y + 3, z, fence)
        if boom_dz:
            self.set(x, base_y + 3, z + boom_dz, fence)
            self.set(x, base_y + 2, z + boom_dz, "minecraft:lantern", hanging="true")
        else:
            self.set(x, base_y + 4, z, "minecraft:lantern", hanging="false")

    def cargo_cluster(self, x: int, y: int, z: int, barrels: int = 2, add_chest: bool = True) -> None:
        self.set(x, y, z, "minecraft:barrel", facing="up")
        if barrels >= 2:
            self.set(x + 1, y, z, "minecraft:barrel", facing="south")
        if barrels >= 3:
            self.set(x, y + 1, z, "minecraft:barrel", facing="east")
        if add_chest:
            self.set(x, y, z + 1, "minecraft:chest", facing="south")

    def export(self) -> dict:
        palette_idx: dict[tuple[str, tuple[tuple[str, str], ...]], int] = {}
        palette: list[dict] = []
        blocks: list[dict] = []
        for (x, y, z), (name, props) in sorted(self.cells.items()):
            key = (name, tuple(sorted(props.items())))
            idx = palette_idx.get(key)
            if idx is None:
                idx = len(palette)
                palette_idx[key] = idx
                entry: dict = {"name": name}
                if props:
                    entry["props"] = props
                palette.append(entry)
            blocks.append({"pos": [x, y, z], "state": idx})
        # Placeable subset: drop cells still identical to the preview terrain/water context.
        place = [
            {"pos": list(pos), "state": palette_idx[(n, tuple(sorted(p.items())))]}
            for pos, (n, p) in sorted(self.cells.items())
            if self.ctx.get(pos) != (n, p)
        ]
        return {"size": [self.sx, self.sy, self.sz], "palette": palette, "blocks": blocks,
                "placeBlocks": place, "pilings": self.pilings, "shoreZ": self.shore_z}


def add_gable_roof(
    b: Builder, s: dict[str, str], x1: int, x2: int, z1: int, z2: int, base_y: int, ridge_axis: str = "x"
) -> None:
    """Build an overhanging pitched gable roof over [x1..x2, z1..z2]."""
    if ridge_axis == "x":
        span = z2 - z1 + 1
        mid_lo = z1 + (span - 1) // 2
        mid_hi = z1 + span // 2
        max_step = (span - 1) // 2
        for step in range(max_step + 1):
            y = base_y + step
            zn = z1 + step
            zs = z2 - step
            b.fill(x1 - 1, y, zn, x2 + 1, y, zn, s["roof"], facing="south")
            b.fill(x1 - 1, y, zs, x2 + 1, y, zs, s["roof"], facing="north")
            if 0 < step:
                # Gable end fill
                b.fill(x1, y, zn + 1, x1, y, zs - 1, s["planks"])
                b.fill(x2, y, zn + 1, x2, y, zs - 1, s["planks"])
        if mid_lo == mid_hi:
            b.fill(x1 - 1, base_y + max_step + 1, mid_lo, x2 + 1, base_y + max_step + 1, mid_lo, s["roof_slab"], type="bottom")
        else:
            b.fill(x1 - 1, base_y + max_step + 1, mid_lo, x2 + 1, base_y + max_step + 1, mid_hi, s["roof_block"])
    else:
        span = x2 - x1 + 1
        mid_lo = x1 + (span - 1) // 2
        mid_hi = x1 + span // 2
        max_step = (span - 1) // 2
        for step in range(max_step + 1):
            y = base_y + step
            xw = x1 + step
            xe = x2 - step
            b.fill(xw, y, z1 - 1, xw, y, z2 + 1, s["roof"], facing="east")
            b.fill(xe, y, z1 - 1, xe, y, z2 + 1, s["roof"], facing="west")
            if step > 0:
                b.fill(xw + 1, y, z1, xe - 1, y, z1, s["planks"])
                b.fill(xw + 1, y, z2, xe - 1, y, z2, s["planks"])
        if mid_lo == mid_hi:
            b.fill(mid_lo, base_y + max_step + 1, z1 - 1, mid_lo, base_y + max_step + 1, z2 + 1, s["roof_slab"], type="bottom")
        else:
            b.fill(mid_lo, base_y + max_step + 1, z1 - 1, mid_hi, base_y + max_step + 1, z2 + 1, s["roof_block"])


def paint_shore_and_water(b: Builder, s: dict[str, str], shore_z: int) -> None:
    """Preview context: shoreline terrain (z <= shore_z) and navigable water (z > shore_z)."""
    # Seabed across entire footprint
    b.fill(0, 0, 0, b.sx - 1, 0, b.sz - 1, s["seabed"])
    # Land bank sloping down at shore_z
    b.fill(0, 1, 0, b.sx - 1, 2, shore_z - 1, s["wall_stone"])
    b.fill(0, 3, 0, b.sx - 1, 3, shore_z - 1, s["shore"])
    # Shallow bank transition at shore_z
    b.fill(0, 1, shore_z, b.sx - 1, 1, shore_z, s["seabed"])
    b.fill(0, 2, shore_z, b.sx - 1, 2, b.sz - 1, "minecraft:water")
    b.ctx = dict(b.cells)
    b.shore_z = shore_z


def landing(b: Builder, s: dict[str, str], x: int, z: int, toward: str) -> None:
    """Landing step (DECISIONS 2026-12-09 quay steps): the deck cell (x, z) at y3 becomes a plank stair rising away from the
    water, and the water cell beyond it (toward N/S/E/W) becomes a plank block at water level (top 0.125 above the surface), so a
    boat can come alongside, a player steps boat -> block -> stair -> deck, and a swimmer can climb out. Water layer is y2."""
    dx, dz, face = {"S": (0, 1, "north"), "N": (0, -1, "south"), "E": (1, 0, "west"), "W": (-1, 0, "east")}[toward]
    b.set(x, 3, z, s["stairs"], facing=face, half="bottom", shape="straight")
    b.set(x + dx, 2, z + dz, s["planks"])
    b.clear(x + dx, 3, z + dz, x + dx, 5, z + dz)


def build_t1_jetty(s: dict[str, str]) -> dict:
    """Tier 1 — River / Creek Boat Jetty (vanilla Boat & Small Ships Rowing Boat)."""
    b = Builder(13, 9, 17)
    paint_shore_and_water(b, s, shore_z=5)

    # Cobble seawall lip + plank landing apron on shore
    b.fill(2, 1, 4, 10, 3, 5, s["wall_stone"])
    b.fill(3, 3, 2, 9, 3, 5, s["planks"])
    b.fill(4, 3, 0, 8, 3, 1, s["wall_stone"])  # Town path stub

    # Awning shelter on shore (west half)
    for x, z in [(2, 2), (2, 4), (5, 2), (5, 4)]:
        b.fill(x, 4, z, x, 6, z, s["fence"])
    b.fill(2, 7, 2, 5, 7, 4, s["slab"], type="bottom")
    b.set(3, 4, 3, "minecraft:barrel", facing="up")
    b.set(4, 4, 3, "minecraft:chest", facing="south")
    b.set(4, 4, 2, "minecraft:crafting_table")
    b.set(3, 4, 4, "minecraft:lantern", hanging="false")

    # Warm brazier / lamp on east landing
    b.set(9, 4, 4, s["wall_stone"])
    b.set(9, 5, 4, "minecraft:campfire")
    b.cargo_cluster(8, 4, 2, barrels=2, add_chest=False)

    # Plank jetty extending 8 blocks out over river water
    for px in (5, 7):
        for pz in (6, 9, 13):
            b.piling(px, pz, 3, s["log"])
    b.fill(5, 3, 6, 7, 3, 13, s["planks"])
    # Mooring bollards + pier lanterns
    b.set(4, 3, 9, s["fence"])
    b.set(4, 4, 9, s["fence"])
    b.set(8, 3, 9, s["fence"])
    b.set(8, 4, 9, s["fence"])
    b.set(5, 4, 13, s["fence"])
    b.set(7, 4, 13, s["fence"])
    b.set(7, 5, 13, "minecraft:lantern", hanging="false")
    b.set(6, 4, 12, "minecraft:barrel", facing="up")

    # Landing steps: quay edge x3 / x9, both jetty sides, jetty end
    landing(b, s, 3, 5, "S"); landing(b, s, 9, 5, "S")
    landing(b, s, 5, 11, "W"); landing(b, s, 7, 11, "E"); landing(b, s, 6, 13, "S")

    res = b.export()
    res["meta"] = {
        "name": "Tier 1 · Boat Jetty",
        "waterRequirement": "River / creek · ≥ 4w × 2d",
        "vessels": "Vanilla Boat, Boatload Large Boat, Rowing Boat",
        "dockyard": "None (vanilla Barrel + Fisherman-compatible shore)",
        "berth": {"x": 1, "y": 2, "z": 7, "w": 3, "h": 3, "d": 7},
    }
    return res


def build_t2_wharf(s: dict[str, str]) -> dict:
    """Tier 2 — Small Ships Wharf (Navigable River / Strait)."""
    b = Builder(21, 13, 25)
    paint_shore_and_water(b, s, shore_z=7)

    # Reinforced seawall & timber wharf apron
    b.fill(1, 1, 6, 19, 3, 7, s["trim_stone"])
    b.fill(2, 3, 2, 18, 3, 7, s["planks"])
    b.fill(10, 3, 0, 12, 3, 1, s["wall_stone"])  # Approach road

    # Dockmaster Chandlery Shed (x=2..8, z=1..6)
    b.fill(2, 3, 1, 8, 3, 6, s["trim_stone"])
    for cx in (2, 8):
        for cz in (1, 6):
            b.fill(cx, 4, cz, cx, 7, cz, s["log"])
    b.fill(3, 4, 1, 7, 6, 1, s["planks"])
    b.fill(2, 4, 2, 2, 6, 5, s["planks"])
    b.fill(8, 4, 2, 8, 6, 5, s["planks"])
    b.fill(3, 4, 6, 7, 4, 6, s["planks"])
    b.fill(3, 6, 6, 7, 6, 6, s["planks"])
    # Open counter window + door facing quay
    b.set(3, 5, 6, s["fence"])
    b.set(4, 5, 6, s["slab"], type="top")
    b.set(5, 5, 6, "minecraft:oak_trapdoor", facing="south", open="true", half="bottom")
    b.set(7, 4, 6, "minecraft:oak_door", facing="south")
    b.set(7, 5, 6, "minecraft:oak_door", facing="south")
    b.set(2, 5, 3, "minecraft:oak_trapdoor", facing="south", open="true", half="bottom")
    b.set(2, 5, 4, "minecraft:oak_trapdoor", facing="south", open="true", half="bottom")
    add_gable_roof(b, s, 2, 8, 1, 6, base_y=7, ridge_axis="x")
    # Interior details
    b.set(3, 4, 2, "minecraft:barrel", facing="up")
    b.set(4, 4, 2, "minecraft:chest", facing="south")
    b.set(6, 4, 2, "minecraft:crafting_table")
    b.set(7, 4, 3, "minecraft:lantern", hanging="false")

    # Small Ships Dockyard job site right beside quay edge (claims Shipwright villager!)
    b.set(11, 4, 7, "smallships:dockyard", facing="south")
    b.cargo_cluster(13, 4, 5, barrels=3, add_chest=True)
    b.fill(16, 4, 3, 18, 5, 4, "minecraft:hay_block")

    # L-Shaped Small Ships Pier extending 13 blocks over 3-deep water
    for px in (14, 18):
        for pz in (8, 12, 16, 20):
            b.piling(px, pz, 3, s["log"])
    b.fill(14, 3, 8, 18, 3, 21, s["planks"])
    # L-arm projecting west
    for px in (6, 10):
        for pz in (17, 20):
            b.piling(px, pz, 3, s["log"])
    b.fill(6, 3, 17, 13, 3, 21, s["planks"])

    # Crane near pier elbow (x=16, z=14)
    b.fill(16, 4, 14, 16, 8, 14, s["log"])
    b.set(15, 8, 14, s["slab"], type="top")
    b.fill(13, 9, 14, 17, 9, 14, s["slab"], type="bottom")
    b.set(13, 8, 14, "minecraft:chain")
    b.set(13, 7, 14, "minecraft:barrel", facing="up")

    # Pier lanterns & bollards
    b.lamp_post(18, 9, 3, s["fence"], boom_dz=0)
    b.lamp_post(18, 19, 3, s["fence"], boom_dz=0)
    b.lamp_post(7, 20, 3, s["fence"], boom_dz=0)
    b.set(14, 4, 11, s["fence"])
    b.set(14, 4, 15, s["fence"])
    b.set(10, 4, 17, s["fence"])

    # Landing steps: quay edge pairs, both sides of the pier and its end, the L-arm's sides and end
    for x in (3, 4, 9, 10): landing(b, s, x, 7, "S")
    for z in (9, 13): landing(b, s, 14, z, "W")
    for z in (12, 16): landing(b, s, 18, z, "E")
    landing(b, s, 16, 21, "S")
    landing(b, s, 8, 17, "N"); landing(b, s, 8, 21, "S"); landing(b, s, 6, 19, "W")

    res = b.export()
    res["meta"] = {
        "name": "Tier 2 · Small Ships Wharf",
        "waterRequirement": "Navigable river / strait · ≥ 12w × 3d",
        "vessels": "Small Ships (Cog, Brigg, Galley, Drakkar, Caravel)",
        "dockyard": "1× smallships:dockyard (Shipwright workstation) + crane",
        "berth": {"x": 2, "y": 2, "z": 8, "w": 11, "h": 6, "d": 8},
    }
    return res


def build_t3_harbour(s: dict[str, str]) -> dict:
    """Tier 3 — Sable Deep-Water Harbour.

    Geometry kept from the 1.20.1 VS2 design (open berth 28 wide x 60 long between two piers, open at the sea end).
    For 1.21.1 it is the design envelope for player-built Sable / Create Aeronautics hulls (no premade hulls exist);
    measured drafts and the clearance rationale are in docs/TIER3_SABLE.md.
    """
    W, D, SHORE = 42, 73, 8
    BX0, BX1 = 8, 35          # basin x (28 wide)
    BZ0, BZ1 = 9, 68          # berth z (60 long)
    b = Builder(W, 22, D)
    paint_shore_and_water(b, s, shore_z=SHORE)

    # Stone-brick seawall quay & grand promenade across the full width
    b.fill(1, 1, 7, W - 2, 3, 8, s["trim_stone"])
    b.fill(1, 3, 2, W - 2, 3, 8, s["planks"])
    b.fill(19, 3, 0, 23, 3, 2, s["trim_stone"])  # Main town promenade approach

    # Two-storey Harbour Warehouse & Customs Hall, centred on the basin (shifted +6 in x)
    b.dx = 6
    b.fill(9, 3, 1, 21, 3, 6, s["trim_stone"])
    for bx in (9, 13, 17, 21):
        for bz in (1, 6):
            b.fill(bx, 4, bz, bx, 10, bz, s["log"])
    b.fill(10, 4, 1, 20, 6, 1, s["wall_stone"])
    b.fill(9, 4, 2, 9, 6, 5, s["wall_stone"])
    b.fill(21, 4, 2, 21, 6, 5, s["wall_stone"])
    b.fill(10, 7, 6, 20, 7, 6, s["log"])
    b.fill(10, 6, 6, 12, 6, 6, s["stairs"], facing="north")
    b.fill(18, 6, 6, 20, 6, 6, s["stairs"], facing="north")
    b.set(15, 4, 6, "minecraft:oak_door", facing="south")
    b.set(15, 5, 6, "minecraft:oak_door", facing="south")
    b.fill(10, 7, 2, 20, 7, 5, s["planks"])
    for wy in (8, 9, 10):
        b.fill(10, wy, 1, 20, wy, 1, s["planks"])
        b.fill(10, wy, 6, 20, wy, 6, s["planks"])
        b.fill(9, wy, 2, 9, wy, 5, s["planks"])
        b.fill(21, wy, 2, 21, wy, 5, s["planks"])
    for wx in (11, 12, 15, 18, 19):
        b.set(wx, 9, 6, "minecraft:oak_trapdoor", facing="south", open="true", half="bottom")
        b.set(wx, 9, 1, "minecraft:oak_trapdoor", facing="south", open="true", half="bottom")
    add_gable_roof(b, s, 9, 21, 1, 6, base_y=11, ridge_axis="x")
    b.fill(19, 4, 2, 19, 14, 2, s["accent"])
    b.set(19, 15, 2, "minecraft:campfire")
    b.cargo_cluster(10, 4, 3, barrels=3, add_chest=True)
    b.cargo_cluster(18, 4, 4, barrels=2, add_chest=True)
    b.set(14, 4, 8, "smallships:dockyard", facing="south")
    b.set(16, 4, 8, "minecraft:lantern", hanging="false")  # NOT a lectern: it is the Librarian job site and out-competes the dockyard
    b.cargo_cluster(23, 4, 5, barrels=3, add_chest=True)
    b.fill(25, 4, 3, 28, 5, 4, "minecraft:hay_block")
    b.dx = 0

    # West pier x=2..6 (z=9..65) ending in the Lighthouse headland (z=66..72)
    for px in (2, 6):
        for pz in range(BZ0, 66, 4):
            b.piling(px, pz, 3, s["log"])
    b.fill(2, 3, BZ0, 6, 3, 65, s["planks"])
    HZ = 66
    for px in (1, 7):
        for pz in (HZ, HZ + 6):
            b.piling(px, pz, 3, s["trim_stone"])
    b.fill(1, 2, HZ, 7, 3, HZ + 6, s["trim_stone"])
    b.fill(2, 3, HZ + 1, 6, 3, HZ + 5, s["wall_stone"])

    # Lighthouse tower (built at the old coordinates, shifted +42 in z onto the headland)
    b.dz = HZ - 24
    for ly in range(4, 15):
        band = s["accent"] if (ly // 3) % 2 == 1 else s["white_stone" if "white_stone" in s else "trim_stone"]
        if ly >= 11:
            b.fill(3, ly, 26, 5, ly, 28, band)
            b.set(4, ly, 27, "minecraft:air")
        else:
            b.fill(2, ly, 25, 6, ly, 29, band)
            b.clear(3, ly, 26, 5, ly, 28)
    b.set(4, 4, 25, "minecraft:oak_door", facing="north")
    b.set(4, 5, 25, "minecraft:oak_door", facing="north")
    b.fill(4, 4, 27, 4, 14, 27, "minecraft:ladder", facing="south")
    b.fill(2, 15, 25, 6, 15, 29, s["trim_stone"])
    for fx in range(2, 7):
        b.set(fx, 16, 25, s["fence"])
        b.set(fx, 16, 29, s["fence"])
    for fz in range(25, 30):
        b.set(2, 16, fz, s["fence"])
        b.set(6, 16, fz, s["fence"])
    b.fill(3, 16, 26, 5, 17, 28, "minecraft:oak_trapdoor", facing="south", open="true", half="bottom")
    b.clear(4, 16, 27, 4, 17, 27)
    b.set(4, 16, 27, "minecraft:sea_lantern")
    b.set(4, 17, 27, "minecraft:campfire")
    b.fill(2, 18, 25, 6, 18, 29, s["roof_slab"], type="bottom")
    b.fill(3, 19, 26, 5, 19, 28, s["roof_block"])
    b.set(4, 20, 27, s["fence"])
    b.dz = 0

    # East cargo pier x=36..40 (z=9..68), two derrick cranes reaching over the berth
    for px in (36, 40):
        for pz in range(BZ0, BZ1 + 1, 4):
            b.piling(px, pz, 3, s["log"])
    b.fill(36, 3, BZ0, 40, 3, BZ1, s["planks"])
    for lz in (13, 28, 43, 58):
        b.lamp_post(6, lz, 3, s["fence"], boom_dz=0)
        b.lamp_post(36, lz, 3, s["fence"], boom_dz=0)
    b.cargo_cluster(38, 4, 23, barrels=3, add_chest=True)
    b.cargo_cluster(38, 4, 53, barrels=3, add_chest=True)
    b.dx = 12
    for cz in (18, 48):
        b.fill(26 - 0, 4, cz, 26, 11, cz, s["log"])
        b.set(27, 4, cz, s["wall_stone"])
        b.set(27, 5, cz, s["wall_stone"])
        b.fill(22, 12, cz, 27, 12, cz, s["log"])
        b.fill(24, 10, cz, 25, 11, cz, s["fence"])
        b.fill(22, 8, cz, 22, 11, cz, "minecraft:chain")
        b.set(22, 7, cz, "minecraft:barrel", facing="up")
    b.dx = 0

    # Landing steps: promenade edge pairs, both sides of both piers (basin side and outer side), the cargo pier's end
    for x in (10, 11, 15, 16, 25, 26, 31, 32): landing(b, s, x, 8, "S")
    for z in (20, 36, 52):
        landing(b, s, 6, z, "E"); landing(b, s, 2, z, "W")
    for z in (20, 36, 50):
        landing(b, s, 36, z, "W"); landing(b, s, 40, z, "E")
    landing(b, s, 38, 68, "S")
    landing(b, s, 1, HZ + 3, "W"); landing(b, s, 7, HZ + 3, "E")   # lighthouse headland

    res = b.export()
    res["meta"] = {
        "name": "Tier 3 · Sable Deep-Water Harbour",
        "waterRequirement": "Open ocean / wide basin · ≥ 24w × 5d channel, 28w × 60l × 5d berth",
        "vessels": "Sable / Create Aeronautics hulls up to 26 beam x 58 long & Small Ships Galleons",
        "dockyard": "1× smallships:dockyard + Warehouse + 2 Derrick Cranes + Lighthouse",
        "berth": {"x": BX0, "y": 2, "z": BZ0, "w": BX1 - BX0 + 1, "h": 10, "d": BZ1 - BZ0 + 1},
    }
    return res


# ---- ruined variants (for abandoned / ruined villages) ----
RUIN_LIGHTS = ("lantern", "sea_lantern", "campfire", "torch", "soul_lantern")
RUIN_LOOSE = ("glass_pane", "door", "chest", "barrel", "crafting_table", "lectern", "trapdoor", "chain", "ladder", "hay_block",
              "bed", "banner", "carpet", "flower_pot", "bell", "composter", "smoker", "furnace", "anvil", "cauldron")
RUIN_WOOD = ("planks", "_slab", "_stairs", "_fence", "_log", "_wood", "hay_block")
RUIN_STONE = {"minecraft:stone_bricks": [("minecraft:mossy_stone_bricks", 0.35), ("minecraft:cracked_stone_bricks", 0.25)],
              "minecraft:cobblestone": [("minecraft:mossy_cobblestone", 0.5)],
              "minecraft:cobblestone_slab": [("minecraft:mossy_cobblestone_slab", 0.5)],
              "minecraft:cobblestone_stairs": [("minecraft:mossy_cobblestone_stairs", 0.5)],
              "minecraft:stone_brick_slab": [("minecraft:mossy_stone_brick_slab", 0.4)],
              "minecraft:stone_brick_stairs": [("minecraft:mossy_stone_brick_stairs", 0.4)]}
DECK_Y = 4   # deck level in every template; below it are pilings / seawall footings


def _roll(pos: list[int], salt: int) -> float:
    """Deterministic 0..1 per position (same result for the preview and the placed list)."""
    x, y, z = pos
    h = (x * 73856093) ^ (y * 19349663) ^ (z * 83492791) ^ (salt * 2654435761)
    h = (h ^ (h >> 13)) * 1274126177 & 0xFFFFFFFF
    return (h & 0xFFFF) / 65536.0


def ruin(st: dict, tier: int) -> dict:
    """Burnt-out port, styled like a ruined village: everything above the deck is gone except a one-block stone
    foundation course and a few charred post stumps; the deck survives with burn holes and charred planks; pilings stay.
    A final connectivity pass keeps only blocks attached (6-neighbour) to the ground (land side at/below deck, pilings,
    template floor), so nothing floats. Removed cells are not placed: real terrain / sea fills them."""
    pal = st["palette"]
    shore = st["shoreZ"]
    piles = {(x, z) for x, z, _ in st["pilings"]}
    placed = {tuple(b["pos"]): pal[b["state"]] for b in st["placeBlocks"]}
    stone_kw = ("stone", "cobble", "brick", "sandstone", "terracotta", "mud", "deepslate", "andesite", "granite", "diorite")

    def is_stone(n):
        return any(k in n for k in stone_kw) and "slab" not in n and "stairs" not in n and "wall" not in n

    def is_wood(n):
        return any(k in n for k in RUIN_WOOD)

    # deck = the most common timber layer on the water side (T1/T2 sit at y4, the T3 quay at y3)
    layers = collections.Counter(p[1] for p, e in placed.items() if p[2] >= shore and is_wood(e["name"].split(":")[1]))
    deck = layers.most_common(1)[0][0] if layers else DECK_Y
    keep: dict[tuple, dict] = {}
    for pos, e in placed.items():
        x, y, z = pos
        short = e["name"].split(":")[1]
        if e["name"] == "smallships:dockyard" or short in RUIN_LIGHTS or any(k in short for k in RUIN_LOOSE):
            continue
        r = _roll(list(pos), tier)
        if y > deck + 1:
            continue                                            # walls, roofs, cranes, masts: burnt away
        if y == deck + 1:                                      # foundation course
            if is_stone(short) and r < 0.75:
                keep[pos] = e
            elif short.endswith("_log") and r < 0.4:
                keep[pos] = e                                  # charred corner-post stump
            continue
        if y == deck and is_wood(short) and (x, z) not in piles and r < 0.22:
            continue                                            # burn hole in the deck
        keep[pos] = e

    # nothing floats: flood-fill from grounded cells, drop everything not reached
    def grounded(pos):
        x, y, z = pos
        return y == 0 or ((x, z) in piles and y <= deck) or (z < shore and y <= deck)
    seen = {q for q in keep if grounded(q)}
    stack = list(seen)
    while stack:
        x, y, z = stack.pop()
        for d in ((1, 0, 0), (-1, 0, 0), (0, 1, 0), (0, -1, 0), (0, 0, 1), (0, 0, -1)):
            q = (x + d[0], y + d[1], z + d[2])
            if q in keep and q not in seen:
                seen.add(q); stack.append(q)
    keep = {q: e for q, e in keep.items() if q in seen}

    new_pal: list[dict] = []
    idx: dict[str, int] = {}

    def pid(entry: dict) -> int:
        k = json.dumps(entry, sort_keys=True)
        if k not in idx:
            idx[k] = len(new_pal); new_pal.append(entry)
        return idx[k]

    def weather(pos, e):
        name = e["name"]; short = name.split(":")[1]; r = _roll(list(pos), tier + 3)
        ne = dict(e)
        if name in RUIN_STONE:
            acc = 0.0
            for repl, pr in RUIN_STONE[name]:
                acc += pr
                if r < acc:
                    ne["name"] = repl; break
        elif is_wood(short) and r < 0.45 and pos[1] >= deck:   # charred timber
            for kind in ("planks", "slab", "stairs", "fence", "log"):
                if short.endswith(kind):
                    ne["name"] = "minecraft:" + ("stripped_dark_oak_log" if kind == "log" else "dark_oak_" + kind)
                    break
        return ne

    place = [{"pos": list(q), "state": pid(weather(q, e))} for q, e in sorted(keep.items())]
    blocks = [{"pos": b["pos"], "state": pid(pal[b["state"]])} for b in st["blocks"] if tuple(b["pos"]) not in placed]
    blocks += place
    meta = dict(st["meta"])
    meta["name"] = meta["name"] + " (ruined)"
    meta["dockyard"] = "None - burnt-out ruin (ruined villages have no shipwright)"
    out = dict(st)
    out.update(palette=new_pal, blocks=blocks, placeBlocks=place, meta=meta)
    return out


def build_all() -> dict:
    """Every tier × style, plus a `_ruined` variant of each."""
    out = {}
    for style_id, style in STYLES.items():
        for tier, fn in ((1, build_t1_jetty), (2, build_t2_wharf), (3, build_t3_harbour)):
            st = fn(style)
            out[f"port_t{tier}_{style_id}"] = st
            out[f"port_t{tier}_{style_id}_ruined"] = ruin(st, tier)
    return out


def main() -> None:
    structures = build_all()

    payload = {
        "styles": {k: v["label"] for k, v in STYLES.items()},
        "structures": structures,
    }
    OUT_JSON.parent.mkdir(parents=True, exist_ok=True)
    OUT_JSON.write_text(json.dumps(payload), encoding="utf-8")
    print(f"Wrote {len(structures)} port structures -> {OUT_JSON} ({OUT_JSON.stat().st_size} bytes)")


if __name__ == "__main__":
    main()
