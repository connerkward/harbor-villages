#!/usr/bin/env python3
"""Export gen_ports structures as vanilla structure .nbt (gzip) + a ports_structures.json sidecar.

Output -> src/main/resources/data/tradewind_harbor_villages/structure/<id>.nbt and .../ports_structures.json
Only the placeable subset is written (preview terrain/water stripped); pilings and shoreZ go to
the sidecar so the runtime can extend pilings to the real seabed and align the waterline.
Dependency-free NBT writer.
"""
from __future__ import annotations

import gzip
import json
import struct
from pathlib import Path

import gen_ports

OUT = Path(__file__).resolve().parents[1] / "src/main/resources/data/tradewind_harbor_villages/structure"
DATA_VERSION = 3955  # 1.21.1 (committed .nbt files are still 3465; the game DataFixes them on load)

END, BYTE, INT, STRING, LIST, COMPOUND, DOUBLE = 0, 1, 3, 8, 9, 10, 6


def _s(v: str) -> bytes:
    b = v.encode("utf-8")
    return struct.pack(">H", len(b)) + b


def _payload(tag: int, v) -> bytes:
    if tag == INT:
        return struct.pack(">i", v)
    if tag == DOUBLE:
        return struct.pack(">d", v)
    if tag == STRING:
        return _s(v)
    if tag == LIST:
        etag, items = v
        return struct.pack(">Bi", etag, len(items)) + b"".join(_payload(etag, i) for i in items)
    if tag == COMPOUND:
        out = b""
        for k, (t, val) in v.items():
            out += struct.pack(">B", t) + _s(k) + _payload(t, val)
        return out + b"\x00"
    raise ValueError(tag)


def to_nbt(st: dict) -> bytes:
    palette = []
    for e in st["palette"]:
        c = {"Name": (STRING, e["name"])}
        if e.get("props"):
            c["Properties"] = (COMPOUND, {k: (STRING, str(v)) for k, v in e["props"].items()})
        palette.append(c)
    blocks = [
        {"pos": (LIST, (INT, b["pos"])), "state": (INT, b["state"])} for b in st["placeBlocks"]
    ]
    # cushions one can sit on (VanillaBackport's entity; nothing without that mod): {pos of the half-high block, color}
    seats = [
        {"pos": (LIST, (DOUBLE, [c["pos"][0] + 0.5, c["pos"][1] + 0.5, c["pos"][2] + 0.5])), "blockPos": (LIST, (INT, c["pos"])),
         "nbt": (COMPOUND, {"id": (STRING, "minecraft:cushion"), "color": (STRING, c["color"])})} for c in st.get("cushions", [])
    ]
    root = {
        "size": (LIST, (INT, st["size"])),
        "palette": (LIST, (COMPOUND, palette)),
        "blocks": (LIST, (COMPOUND, blocks)),
        "entities": (LIST, (COMPOUND, seats) if seats else (END, [])),
        "DataVersion": (INT, DATA_VERSION),
    }
    return struct.pack(">B", COMPOUND) + _s("") + _payload(COMPOUND, root)


def main() -> None:
    OUT.mkdir(parents=True, exist_ok=True)
    side = {}
    for sid, st in gen_ports.build_all().items():
            tier = int(sid[6]); style_id = sid[8:]; style = gen_ports.STYLES[style_id.removesuffix("_ruined")]
            (OUT / f"{sid}.nbt").write_bytes(gzip.compress(to_nbt(st), mtime=0))
            side[sid] = {
                "tier": tier, "style": style_id, "log": style["log"], "size": st["size"], "shoreZ": st["shoreZ"],
                "pilings": st["pilings"], "berth": st["meta"]["berth"],
                "dockyard": any(e["name"] == "smallships:dockyard" for e in st["palette"]),
            }
    (OUT / "ports_structures.json").write_text(json.dumps(side, indent=1), encoding="utf-8")
    print(f"Wrote {len(side)} .nbt + sidecar -> {OUT}")


if __name__ == "__main__":
    main()
