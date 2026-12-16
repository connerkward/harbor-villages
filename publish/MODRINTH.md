---
made_by: "Conner Ward via Opus 5.5 2026"
---

# Create Atmospherics: Harbor Villages

Villages by the water get a real harbor.

**Create Atmospherics: Harbor Villages** finds villages on coasts and rivers and gives them ports sized to the water in front of them: a rowboat landing, a Small Ships berth, or a deep quay for a big hull. Around the dock grows a waterfront of fish markets, net lofts, warehouses and taverns. Whole port towns can generate on suitable coasts. Everything is built from vanilla blocks and takes on the style of the village next door.

## Features
- **Ports that work.** A port is only built where the water can really float its size: depth, width and open sea behind it. Berths are dug to hull depth in natural sea, and a ship channel is never closed off.
- **Harbor quarter.** Dock head, quay wall, fish market, net loft, warehouse, tavern, chandlery, harbormaster, customs house, boathouse, cottages and a market square, joined to the village street.
- **Port towns.** A structure set of whole waterfront towns. Find one with `/locate structure tradewind_harbor_villages:port_town`.
- **Water routes.** Ports link into a maritime graph with verified sea routes between them. With Caravan Roads installed they join its road graph.
- **Spawn harbor.** New worlds can start with a port and a sea route near spawn.
- **Shipwright villager** at the dockyard (needs Small Ships), plus river and stream mills, docks for modded villages, an ambient fisherman and winter ice checks.

## Requirements
- Minecraft 1.21.1, NeoForge 21.1+. Install on the server; clients need it too.

## Compatibility
All optional:
- **Create Atmospherics**: only water it calls open sea is kept from freezing.
- **Caravan Roads**: ports and sea routes appear in its road graph.
- **Small Ships**: enables the Shipwright and a moored ship at the spawn harbor.
- **Guard Villagers**: new ports get guards.
- **Tradewind Lib**: prices use its currency; otherwise a fallback item from the config.

## Configuration
`config/tradewind_harbor_villages-common.toml`: port search range, port town and harbor quarter switches, spawn harbor radius, ice checks, fisherman.

Source: https://github.com/connerkward/harbor-villages
