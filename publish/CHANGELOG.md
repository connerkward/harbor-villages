---
made_by: "Conner Ward via Opus 5.5 2026"
---

# Changelog

## 0.7.53 (NeoForge 1.21.1)
- The harbour tavern has solid tables and cushions you can sit on (cushions need Vanilla Backport), and a free way to the bar between them.
- Waterfront benches have cushions, and face the water; they used to have their backs to it.

## 0.7.52 (NeoForge 1.21.1)
- A river mill stands on its village's own stone; it used to be cobblestone everywhere.

## 0.7.48 (NeoForge 1.21.1)
- A river port keeps its low quay just above the water, where you step out of a boat, when only part of its bank is in the way. It used to lose the whole landing.

## 0.7.47 (NeoForge 1.21.1)
- River quays have evenly spaced flights of steps along their whole length, each with a wooden fence post beside it, also in front of the market square.
- Steps in a port's main street have lamp posts beside them.
- Quays and piers have rope connectors to tie ships to, when Create Aeronautics is installed. New setting `quayRopePoints` (on).
- The quay cranes are gone for now, because they got in the way of ships. New setting `quayCranes` (off) brings them back.

## 0.7.46 (NeoForge 1.21.1)
- With a spawn harbour turned on, widening the search now looks at villages it has not tried yet. Before, every round tried the same 24, so a world could start without a sea route.
- The spawn harbour's contract board and Harbourmaster go to the end of the route that has a village, not to an empty landing on the shore.

## 0.7.45 (NeoForge 1.21.1)
- Finished harbour features are on by default: archipelago stops, the harbour quarter, integrated ports and dock towns. A world that already has a config file keeps its own settings.

## 0.7.44 (NeoForge 1.21.1)
- The water is deep right up to the quay, at port towns and at village docks, so ships no longer run aground beside it.
- Villagers that fall off a quay can swim back, also in a storm with Create: Atmospherics waves.
- No bubble columns come up beside a harbour quay.
- Bollards no longer hang in the air over quay steps.

## 0.7.34 (NeoForge 1.21.1)
- Mills, fish markets, net lofts and other harbour buildings beside fortified plains villages have that village's red brick roofs with a dark wooden rim.
- A mill that stands next to another village than its own is built in that village's style.

## 0.7.29 (NeoForge 1.21.1)
- Tradewind Lib is now required. It keeps ports clear of other towns and big structures, and handles razed harbors.
- Port towns can rise on big rivers as well as on the coast.
- Quays redesigned: a lower berth, landing steps, mooring posts and ends that blend into the shore.
- Ladders on the quay walls, so villagers and players who fall in can climb out.
- Watermills beside river villages.
- Streets by the shore no longer flood.

## 0.6.2 (NeoForge 1.21.1)
- New flag `razedHarborVillages` (default true): harbor villages take part in Tradewind Lib's razed-village feature, and the docks of any razed village are built as the weathered ruined style. With it off harbor villages are never razed and their docks stay intact. Needs Tradewind Lib (optional) 0.5.0.

## 0.6.1 (NeoForge 1.21.1)
- The ambient fisherman steps aside when Working Fisherman is installed, so villagers never fish twice.
- Built against Caravan Roads 3.1's API.

## 0.6.0 (NeoForge 1.21.1)
First public release.
- Tiered village ports, harbor quarter, port towns, maritime graph, spawn harbor, Shipwright villager, mills, ice checks.
- Optional: Caravan Roads, Create Atmospherics, Small Ships, Guard Villagers, Tradewind Lib.
