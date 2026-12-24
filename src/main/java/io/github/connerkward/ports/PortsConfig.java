package io.github.connerkward.ports;

import net.neoforged.neoforge.common.ModConfigSpec;

public final class PortsConfig {
    public static final ModConfigSpec SPEC;
    public static final ModConfigSpec.ConfigValue<String> MONEY_ITEM;
    public static final ModConfigSpec.IntValue MONEY_ITEMS_PER_UNIT;
    public static final ModConfigSpec.IntValue HORIZON;
    public static final ModConfigSpec.IntValue MAX_TARGETS;
    public static final ModConfigSpec.BooleanValue BRIDGE_GATE_ENABLED;
    public static final ModConfigSpec.EnumValue<BridgeGate.Criterion> BRIDGE_GATE_CRITERION;
    public static final ModConfigSpec.DoubleValue BRIDGE_GATE_HULL_ONLY_CHANCE;
    public static final ModConfigSpec.IntValue ADOPTED_HARBOUR_RADIUS;
    public static final ModConfigSpec.BooleanValue ADOPTED_DOCKS_ENABLED;
    public static final ModConfigSpec.BooleanValue ARCHIPELAGO_STOPS_ENABLED;
    public static final ModConfigSpec.BooleanValue PORT_GUARDS_ENABLED;
    public static final ModConfigSpec.DoubleValue PORT_PIECES_PER_GUARD;
    public static final ModConfigSpec.IntValue PORT_MIN_GUARDS;
    public static final ModConfigSpec.IntValue PORT_MAX_GUARDS;
    public static final ModConfigSpec.DoubleValue PORT_AREA_PER_PIECE;
    public static final ModConfigSpec.DoubleValue PORT_GUARD_MUSKET_CHANCE;
    public static final ModConfigSpec.BooleanValue ICE_CHECK_ENABLED;
    public static final ModConfigSpec.BooleanValue TEMPERATE_FREEZE_WINDOW_ENABLED;
    public static final ModConfigSpec.DoubleValue TEMPERATE_FREEZE_DAYS;
    public static final ModConfigSpec.ConfigValue<String> TEMPERATE_FREEZE_ANCHOR;
    public static final ModConfigSpec.IntValue TEMPERATE_FREEZE_SAMPLES;
    public static final ModConfigSpec.IntValue TEMPERATE_THAW_TICKS;
    /** Razed harbor villages (Tradewind Lib): harbor villages may generate razed; their docks then stand as weathered ruins. */
    public static final ModConfigSpec.BooleanValue RAZED_HARBOR_VILLAGES;
    public static final ModConfigSpec.BooleanValue RIVER_MILL_ENABLED;
    public static final ModConfigSpec.IntValue RIVER_MILL_VILLAGE_RADIUS;
    public static final ModConfigSpec.BooleanValue STREAM_MILL_ENABLED;
    public static final ModConfigSpec.IntValue SPAWN_HARBOUR_RADIUS;
    public static final ModConfigSpec.IntValue SPAWN_HARBOUR_MAX_RADIUS;
    public static final ModConfigSpec.BooleanValue SPAWN_HARBOUR_SHIP;
    public static final ModConfigSpec.BooleanValue FAST_CANDIDATE_SEARCH;
    public static final ModConfigSpec.IntValue SPAWN_HARBOUR_SHIP_RESPAWN_MINUTES;

    // [harbour] -- site and building improvements (DECISIONS 2026-12-08 Q44 A, Q20 B)
    public static final ModConfigSpec.BooleanValue HARBOUR_SITE_SCORING;
    public static final ModConfigSpec.DoubleValue HARBOUR_MIN_SCORE;
    public static final ModConfigSpec.IntValue HARBOUR_SITE_CANDIDATES;
    public static final ModConfigSpec.BooleanValue HARBOUR_REPAIR_LADDER;
    public static final ModConfigSpec.BooleanValue HARBOUR_TERRACED_PADS;
    public static final ModConfigSpec.BooleanValue HARBOUR_SLOPED_BASINS;
    public static final ModConfigSpec.BooleanValue HARBOUR_VILLAGE_BOUND;
    public static final ModConfigSpec.IntValue HARBOUR_VILLAGE_MAX_GAP;
    public static final ModConfigSpec.BooleanValue HARBOUR_VILLAGE_INTEGRATE;
    public static final ModConfigSpec.BooleanValue HARBOUR_QUAY_WALLS;
    public static final ModConfigSpec.BooleanValue HARBOUR_WATER_EXITS;
    public static final ModConfigSpec.BooleanValue VILLAGERS_SWIM_THROUGH_WAVES;
    public static final ModConfigSpec.BooleanValue HARBOUR_DESIGN_V1, HARBOUR_FULL_DEPTH, QUAY_CRANES, QUAY_ROPE_POINTS;
    public static final ModConfigSpec.DoubleValue HARBOUR_QUAY_T1, HARBOUR_QUAY_T2, HARBOUR_QUAY_T3;
    public static final ModConfigSpec.BooleanValue HARBOUR_QUARTER, INTEGRATED_PORT, PORT_TOWN, DOCK_TOWN, PORT_TOWN_SEA_SHELF, PORT_TOWN_KEPT_WATER, RIVER_STAGE;
    public static ModConfigSpec.ConfigValue<String> RIVER_QUAY_STYLE;
    // [placement] -- MM-D507 Q201 A/D/E + Q195 A: more villages get a harbour
    public static final ModConfigSpec.IntValue ANCHOR_RADIUS, ANNEX_MAX_GAP, PORT_TOWN_SCAN_RADIUS, PORT_TOWN_MAX_RANGE;
    public static final ModConfigSpec.BooleanValue ROUTELESS_PORTS, LAND_WATER_ANCHORS, ADOPT_WATER_VILLAGES;

    // [fisherman] -- Ambient Fisherman (moved here from civ-layer, 2026-12-05)
    public static final ModConfigSpec.BooleanValue FISHERMAN_ENABLED;
    public static final ModConfigSpec.IntValue FISHERMAN_MAX_CATCHES_PER_DAY;
    public static final ModConfigSpec.IntValue FISHERMAN_SEARCH_RADIUS;
    public static final ModConfigSpec.IntValue FISHERMAN_COOLDOWN_TICKS;
    public static final ModConfigSpec.IntValue FISHERMAN_FAIL_COOLDOWN_TICKS;
    public static final ModConfigSpec.IntValue FISHERMAN_MIN_WAIT_TICKS;
    public static final ModConfigSpec.IntValue FISHERMAN_MAX_WAIT_TICKS;
    public static final ModConfigSpec.IntValue FISHERMAN_BARREL_FISH_CAP;
    public static final ModConfigSpec.DoubleValue FISHERMAN_TREASURE_CHANCE;
    public static final ModConfigSpec.BooleanValue FISHERMAN_SPAWN_BOBBER_ENTITY;
    public static final ModConfigSpec.BooleanValue FISHERMAN_PREFER_PORT_JETTY;
    public static final ModConfigSpec.IntValue FISHERMAN_PORT_SEARCH_RADIUS;

    static {
        ModConfigSpec.Builder b = new ModConfigSpec.Builder();
        HORIZON = b.comment("Max sailing distance (blocks) to another eligible village for a village to get a port (~3 min).")
                .defineInRange("horizonBlocks", 2800, 200, 12000);
        MAX_TARGETS = b.comment("Nearest candidate villages path-searched per port (cost cap).")
                .defineInRange("maxTargets", 4, 1, 16);
        BRIDGE_GATE_ENABLED = b.comment("Bridge gate: when YUNG's Bridges / Abridged generate a bridge over water whose ports-mod vessel tier",
                        "(T1 boat, T2 Small Ship, T3 Sable hull; same width/depth rules as the water-route solver) cannot pass under it,",
                        "swap in a variant that passes (YUNG's broken spans) or drop the bridge. Only affects newly generated chunks.")
                .define("bridgeGateEnabled", true);
        BRIDGE_GATE_CRITERION = b.comment("AIR_DRAFT: Small Ship water needs room for the masts (~8 blocks). PHYSICAL: only the hull collision box",
                        "(ships still sail through, masts render through the deck).")
                .defineEnum("bridgeGateCriterion", BridgeGate.Criterion.AIR_DRAFT);
        BRIDGE_GATE_HULL_ONLY_CHANCE = b.comment("With AIR_DRAFT: chance that a bridge which fails the mast check but clears the vessel's hull",
                        "(PHYSICAL) is kept anyway, so a few low bridges exist where masts clip. Rolled per site from the world seed",
                        "(same seed = same bridges). 0 = never, 1 = same as PHYSICAL.")
                .defineInRange("bridgeGateHullOnlyChance", 0.10, 0.0, 1.0);

        RAZED_HARBOR_VILLAGES = b.comment("Razed villages (needs Tradewind Lib): harbor villages and the docks of a razed village stand as ruins (charred, collapsed, no villagers).",
                        "The share of razed villages is Tradewind Lib's. false = harbor villages are never razed and their docks stay intact.")
                .define("razedHarborVillages", true);
        RIVER_MILL_ENABLED = b.comment("River mills: at most one mill house per village (vanilla or another village mod) on the bank of a RIVER (river biome, not sea or lake),",
                        "with a Create water wheel standing in the river. Placed on the generated chunks like a port; never where it would close a",
                        "boat lane (3 blocks) or a ship channel. false = none are placed (already placed ones stay).")
                .define("riverMillEnabled", true);
        RIVER_MILL_VILLAGE_RADIUS = b.comment("A river mill's house must stand within this many blocks of the village's bounding box.")
                .defineInRange("riverMillVillageRadius", 40, 8, 96);
        STREAM_MILL_ENABLED = b.comment("Stream mills: a village's river mill stands in a natural stream's or river's own current when one with a straight, flowing",
                        "reach (Streams Reflowing / Tectonic rivers) is within riverMillVillageRadius: a Create wheel on the bank, nothing dug, no leat.",
                        "Otherwise (or false) it is the leat mill above. Needs Create.")
                .define("streamMillEnabled", true);
        ADOPTED_HARBOUR_RADIUS = b.comment("No ports-mod port of its own for a village within this many blocks of a harbour adopted from another mod",
                        "(PortsApi.adoptPort, e.g. a harbour town from another mod). The village keeps its road and",
                        "reaches the sea through the adopted harbour. A port already placed before the adoption is kept, but no WATER route joins the two.",
                        "0 = off.")
                .defineInRange("adoptedHarbourRadius", 384, 0, 4096);
        // ADOPTED_DOCKS_ENABLED: on (DECISIONS 2026-12-07, Conner: "Yes make that ports mod change!").
        ADOPTED_DOCKS_ENABLED = b.comment("An adopted harbour whose structure has no harbour pieces of its own (a vanilla or modded village handed over",
                        "by a bridge mod, not a harbour town) gets one of ports' own port pieces at its anchor berth, sized to its tier",
                        "(min of size cap and measured) and styled for its biome, placed like any port (site search, guards, pilings).",
                        "Already-adopted villages are checked once at the next start. false = none are built (already built ones stay).")
                .define("adoptedDocksEnabled", true);
        ARCHIPELAGO_STOPS_ENABLED = b.comment("Archipelago stops (MM-188, default on): at world start, sample the generator's surface height",
                        "on a bounded 16-block grid (no chunk loads), take the ports-mod WATER edges as the sea routes, and run the pure ArchipelagoPlan",
                        "once, storing the planned island/coast stops in the overworld's ports_archipelago saved data. Nothing is placed yet; placement",
                        "when the chunk generates is a later step. Off = nothing is sampled and no saved data is created. Flipping it on mid-world",
                        "takes effect at the next world start.")
                .define("archipelagoStopsEnabled", true);
        SPAWN_HARBOUR_RADIUS = b.comment("Spawn harbour (playtest ruling, DECISIONS 2026-12-05 Start Q1): at world creation, make sure a verified",
                        "sea route between two placed ports starts within this many blocks of spawn. Village candidates nearest spawn are",
                        "generated so they are evaluated as ports; the search widens in 1024-block steps up to spawnHarbourMaxRadius.",
                        "A contract board + Harbourmaster is placed at the spawn-side port when Contracts and Crates (tradewind_contracts) is loaded. 0 = off.")
                .defineInRange("spawnHarbourRadius", 0, 0, 8000);
        SPAWN_HARBOUR_MAX_RADIUS = b.comment("Widest village search for the spawn harbour, in blocks.")
                .defineInRange("spawnHarbourMaxRadius", 4096, 256, 12000);
        FAST_CANDIDATE_SEARCH = b.comment("Village candidate search (spawn harbour, /ports generate). true: each candidate's chunk is first taken only to",
                        "the STRUCTURE_STARTS status (one chunk, async on the chunk workers); only candidates whose start is a valid village go on to full",
                        "chunk generation (17x17 structure starts plus terrain), and the spawn harbour stops generating the rest once its sea route is found.",
                        "false (default until verified) = the old path: every candidate is generated to FULL, all of them, 2 at a time.")
                .define("fastCandidateSearch", false);
        SPAWN_HARBOUR_SHIP = b.comment("A Small Ships cog (3 seats, 6 crate slots) is moored at the spawn harbour's berth once its sea route exists",
                        "(DECISIONS 2026-12-06 M3: \"a small multiplayer ship is moored at spawn\"). Placed once and saved with the world;",
                        "needs Small Ships. false = none (one already moored stays).")
                .define("spawnHarbourShip", true);
        SPAWN_HARBOUR_SHIP_RESPAWN_MINUTES = b.comment("When the spawn harbour's ship is destroyed or sinks, a new one is moored this many minutes later.",
                        "A ship sailed away and left elsewhere is not replaced (one harbour ship at a time). 0 = never replaced.")
                .defineInRange("spawnHarbourShipRespawnMinutes", 20, 0, 10080);

        PORT_GUARDS_ENABLED = b.comment("When Guard Villagers is installed, a freshly placed (non-ruined) port spawns guards at its land head, like the mod's",
                        "own village spawn (DECISIONS 2026-12-05 Guards Q2: guards spawn in our ports). Gear comes from the mod's own guard loot table",
                        "(finalizeSpawn, same call the mod makes). Only affects ports placed after this is on.")
                .define("portGuardsEnabled", true);
        PORT_PIECES_PER_GUARD = b.comment("Guard count scales with settlement size (DECISIONS 2026-12-05 21:40; docs/specs/guard-scaling.md), same formula as",
                        "musketmod-rainmisfire's village guards: guards = clamp(round(pieces / portPiecesPerGuard), portMinGuards, portMaxGuards).",
                        "A port is an NBT template, so pieces = footprint area (size x * size z) / portAreaPerPiece.")
                .defineInRange("portPiecesPerGuard", 16.0, 1.0, 1000.0);
        PORT_MIN_GUARDS = b.defineInRange("portMinGuards", 2, 0, 64);
        PORT_MAX_GUARDS = b.defineInRange("portMaxGuards", 12, 0, 64);
        PORT_AREA_PER_PIECE = b.comment("Footprint blocks that count as one jigsaw piece for a port: tier 1 (13x17) and tier 2 (21x25) get the minimum,",
                        "tier 3 (42x73) gets about 10 guards.")
                .defineInRange("portAreaPerPiece", 20.0, 1.0, 100000.0);

        PORT_GUARD_MUSKET_CHANCE = b.comment("With Musket Mod installed: chance that a port guard carries a musket instead of its sword/crossbow.",
                        "At most count-2 of a port's guards get one, so never all of them.")
                .defineInRange("portGuardMusketChance", 0.5, 0.0, 1.0);
        // ICE_CHECK_ENABLED: on for the pack (DECISIONS 2026-12-05 20:11, frozen harbours B + E). false = the pre-ruling
        // behaviour: ice reads as dry land everywhere, so iced harbours are never adopted and iced routes are re-routed or
        // rejected once, at verification, whatever the season.
        ICE_CHECK_ENABLED = b.comment("Seasonal sea routes. Ice counts as the water it would melt into when routes and adopted harbours are",
                        "measured, so a frozen harbour still joins the sea graph; each verified route is then live-checked against the",
                        "world's real blocks and is OPEN or ICED IN (ice on the line). Melting or clearing the ice (fire, heat, mining, summer) reopens it",
                        "within ~10 s while its chunks are loaded; a refreeze closes it. Contracts and Crates posts no sea contract on an iced-in",
                        "route and its harbour board says why. false = ice is land, routes are judged once at verification.")
                .define("iceCheckEnabled", true);

        // TEMPERATE_FREEZE_WINDOW_ENABLED: on (DECISIONS 2026-12-06). false = Ecliptic's own behaviour: temperate biomes freeze in all six winter terms.
        TEMPERATE_FREEZE_WINDOW_ENABLED = b.comment("Temperate freeze window (biomes of temperature 0.15-0.95, Ecliptic Seasons' T015 snow term, not #eclipticseasons:extreme_cold):",
                        "water may freeze only inside a window of temperateFreezeDays Minecraft days centred on the middle of the anchor term, with no",
                        "precipitation needed (rivers and lakes freeze from the shore inward near players and in forceloaded chunks); outside it Ecliptic's",
                        "freezing is vetoed there, and the ice this feature froze thaws back to water. Cold and extreme-cold biomes are unchanged.",
                        "false = Ecliptic's own behaviour (six winter terms, only while precipitating).")
                .define("temperateFreezeWindowEnabled", true);
        TEMPERATE_FREEZE_DAYS = b.comment("Length of the temperate freeze window in Minecraft days (1 day = 20 min of play; default 3 = 60 min). 0 = no window, vanilla Ecliptic behaviour.")
                .defineInRange("temperateFreezeDays", 3.0, 0.0, 168.0);
        TEMPERATE_FREEZE_ANCHOR = b.comment("Ecliptic SolarTerm the window is centred on (the middle of that term's span), e.g. WINTER_SOLSTICE, GREATER_COLD, LESSER_COLD.")
                .define("temperateFreezeAnchor", "WINTER_SOLSTICE");
        TEMPERATE_FREEZE_SAMPLES = b.comment("Freeze rate: random columns sampled per loaded chunk (near a player or forceloaded) per second inside the window.",
                        "4 ices a 10-wide river in roughly 10-20 minutes of play.")
                .defineInRange("temperateFreezeSamples", 4, 1, 64);
        TEMPERATE_THAW_TICKS = b.comment("After the window, ~99% of the ice this feature froze has melted within this many ticks of loaded time (24000 = 1 Minecraft day).")
                .defineInRange("temperateThawTicks", 18000, 20, 240000);

        b.push("harbour");
        HARBOUR_SITE_SCORING = b.comment("Score-then-pick site search: every candidate spot is scored 0..1 on sea in front, a deep berth, flat land and",
                        "shore height, the best few are checked (open-sea connection, ship-channel guard) in order, and a site under harbourMinScore",
                        "is not built. false = the older rule (nearest to the planned quay, berth/land pass-fail). Worldgen-time only: it changes",
                        "where a port goes, never how anything behaves afterwards.")
                .define("siteScoring", true);
        HARBOUR_MIN_SCORE = b.comment("With siteScoring: a site scoring under this is rejected (the village keeps no port).")
                .defineInRange("minScore", 0.3, 0.0, 1.0);
        HARBOUR_SITE_CANDIDATES = b.comment("With siteScoring: how many distinct best-scoring sites are put through the connection and channel checks.")
                .defineInRange("siteCandidates", 4, 1, 32);
        HARBOUR_REPAIR_LADDER = b.comment("A port whose land side would stand on water is repaired before it is dropped: shift up to 3 blocks inland,",
                        "then swap for the next smaller tier, then drop it on that side and try another side.")
                .define("repairLadder", true);
        HARBOUR_TERRACED_PADS = b.comment("Terraced pads: the bank around the land head is stepped one block per ring back to the natural ground",
                        "(2 to 4 rings), and ground built there matches the biome (sand, red sand, stone, snow, grass) instead of cobblestone.",
                        "Writes only into chunks that are already loaded for the site.")
                .define("terracedPads", true);
        HARBOUR_SLOPED_BASINS = b.comment("Sloped basins: a berth up to 3 blocks too shallow for its hull is dug to depth in natural sea only (never dry",
                        "land); the dug floor rises back to the natural seabed over 6 blocks. false = such a berth is rejected.")
                .define("slopedBasins", true);
        HARBOUR_VILLAGE_BOUND = b.comment("Village-bound ports (DECISIONS 2026-12-08): a port site is rejected if it is within 3 blocks of a road, causeway, bridge or",
                        "another port (block scan) or of any structure piece, and if its land head is more than villageMaxGap blocks from the village's",
                        "own pieces (no orphan docks on empty beaches). A placed port is joined to the nearest village street by a path.",
                        "Also switches the natural-grade pad (a 1-block-per-ring slope in and out, village ground blocks). false = 0.3.10 behaviour.")
                .define("villageBound", true);
        HARBOUR_VILLAGE_MAX_GAP = b.comment("With villageBound: farthest the port's land head may stand from the village's nearest piece, in blocks.")
                .defineInRange("villageMaxGap", 48, 8, 256);
        HARBOUR_VILLAGE_INTEGRATE = b.comment("Village integration (DECISIONS 2026-12-09, needs villageBound): sites within ~16 blocks of the village's pieces score best (falling to 0.55x at villageMaxGap);",
                        "the link to the nearest street is a 3-wide street in the village's own path block (palette path role as fallback) with a lamp or lantern post every ~8 blocks;",
                        "a quay wall is joined to it by a promenade row; the land head gets 1 (T1) to 3 (T3) small harbour-front pieces (stall, drying rack, crates, bench) in the village palette.",
                        "false = 0.3.12 behaviour.")
                .define("villageIntegrate", true);
        HARBOUR_QUAY_WALLS = b.comment("Quay walls (DECISIONS 2026-12-08 Q59 A): a port gets a stone quay wall (capped edge, bollards, landing steps) along the natural",
                        "shoreline either side of the dock, in the village style's stone roles. Chance per tier below, rolled per village (same answer on reload).",
                        "Stops at village pieces and existing quays; never touches the berth. Ruined ports get none. false = none.")
                .define("quayWalls", true);
        VILLAGERS_SWIM_THROUGH_WAVES = b.comment("Create Atmospherics pushes everything that floats along with its waves, about as hard as a villager swims: one that fell in at a sea port hung a few",
                        "blocks off the quay and never got out (MM-528: 5 to 7 of 16 out in 8 to 10 minutes, 15 of 16 without the push). true = waves do not carry villagers and wandering traders;",
                        "players, items, boats and other mobs still drift. false = the mod's own behaviour.")
                .define("villagersSwimThroughWaves", true);
        HARBOUR_WATER_EXITS = b.comment("Water exits (MM-488): extra landing stairs along a town's quay front, one every 6 columns, so a villager that falls in the water is never",
                        "more than 3 blocks from a stair out. Only adds blocks. false = the 0.7.22 stairs only (one every 12).")
                .define("waterExits", true);
        HARBOUR_DESIGN_V1 = b.comment("Quay-end design v1 (MM-493): a stepped cale at each quay tip, fence-and-lantern posts, a landward kerb, a dirt landing, projecting river steps",
                        "(ghats) and waterside step runs, after Conner's hand-built examples. Only adds blocks to the quay. false = the 0.7.24 quay.")
                .define("designV1", true);
        QUAY_CRANES = b.comment("Cranes on quays, piers and river berths. Off for now (Conner 2026-12-23: they interfere with the ships); they come back when their arms clear a moored",
                        "ship. The deck under them is the same either way. Only ports generated from now on change.")
                .define("quayCranes", false);
        QUAY_ROPE_POINTS = b.comment("Rope connectors about every 9 blocks along quays and piers, to tie ships to. Only with Create Aeronautics installed (its rope connector block);",
                        "without it nothing is built.")
                .define("quayRopePoints", true);
        HARBOUR_FULL_DEPTH = b.comment("Port towns: the bed in front of the quay wall and round the piers is dug to the full depth of the river or sea beside it, right up to the wall,",
                        "so ships never run aground at a berth (Conner 2026-12-22). false = the natural slope with small dug berths.")
                .define("fullDepthAtQuay", true);
        HARBOUR_QUAY_T1 = b.comment("Chance of a quay wall at a T1 boat jetty.").defineInRange("quayChanceT1", 0.15, 0.0, 1.0);
        HARBOUR_QUAY_T2 = b.comment("Chance of a quay wall at a T2 wharf.").defineInRange("quayChanceT2", 0.6, 0.0, 1.0);
        HARBOUR_QUAY_T3 = b.comment("Chance of a quay wall at a T3 deep-water harbour.").defineInRange("quayChanceT3", 1.0, 0.0, 1.0);
        HARBOUR_QUARTER = b.comment("Harbour quarter (Q72 A, DECISIONS 2026-12-09; needs villageBound + villageIntegrate): the stamped dock is replaced by a dock head of",
                        "our own kit and grown into a waterfront: a quay wall always, 2 (T1) / 4 (T2) / 6 (T3) waterfront buildings (fish market, net loft,",
                        "warehouse, tavern, chandlery, harbourmaster or customs house), a boathouse and side jetties (T2+), moored rowboats, each building's door",
                        "joined to the street by a lane in the village's street block. Same site search and safety rules as 0.3.12. false = 0.3.13 behaviour.")
                .define("harbourQuarter", true);
        INTEGRATED_PORT = b.comment("Integrated port (Q72 approach 3, DECISIONS 2026-12-09; needs villageBound + villageIntegrate; overrides harbourQuarter's site rules): the harbour quarter",
                        "placed by the water it stands on and the infrastructure around it. River (the water across is under ~44 blocks): a stone quay along the bank with",
                        "a landing stage parallel to it, nothing jutting into the channel (T1/T2 only). Lake or bay (44-110): dock head, tier at most 2. Open sea (over 110,",
                        "or reaching the edge of what was read): dock head with piers, any tier. Sites keep 10 blocks clear of every road, bridge and causeway, 4 of every",
                        "other piece (walls, mills, bridge pieces), and start beside the village's streets. false = 0.4.0 behaviour (harbourQuarter's site rules).")
                .define("integratedPort", true);
        PORT_TOWN = b.comment("Port town structure (Q72 A): a village laid out around its harbour (dock head, market square at the quay head, main street up",
                        "the slope, side streets along the shore, houses behind), structure set tradewind_harbor_villages:port_towns. MM-D507 Q201 B: on by default; spacing/thinning in data/tradewind_harbor_villages/worldgen/structure_set/port_towns.json + PortTownSite. false = the structure never generates.")
                .define("portTown", true);
        DOCK_TOWN = b.comment("Dock town: a dock-first port town: one large",
                        "dock (plaza, 7-wide pier, quay landing steps), a 7-wide spine road straight inland with stair steps, a market square, cross streets, kit buildings",
                        "flush on the street line, and a reserved plot + gate at the inland end for a stable / inn that caravan roads attach to. Built only by",
                        "/ports docktown <x> <z> (op) for now; no world generation yet. false = the command refuses and nothing is registered with caravan-roads.",
                        "The town is built from this mod's own harbour kit.")
                .define("dockTown", true);
        b.pop();

        b.push("placement");
        ROUTELESS_PORTS = b.comment("MM-D507 Q201 A: a village whose water anchor meets the T1 bars (4 wide x 2 deep) gets a river/coast jetty even when no route to another",
                        "anchored village exists; routes are added to the graph when partners exist. false = the old rule (no water route to another village = no port).")
                .define("routelessPorts", true);
        ANCHOR_RADIUS = b.comment("MM-D507 Q201 D: how far from the village (blocks) the nearest navigable water is searched. Was 80, which reached a third of the land.")
                .defineInRange("anchorRadius", 200, 40, 400);
        ANNEX_MAX_GAP = b.comment("MM-D507 Q201 D: when the shore is farther than harbour.villageMaxGap from the village, the port stands as a harbour annex up to this far away,",
                        "joined to the village's street by a road laid in the village's path block (VillagePath).")
                .defineInRange("annexMaxGap", 224, 48, 400);
        LAND_WATER_ANCHORS = b.comment("MM-D507 Q201 E: water in land biomes (a lake in a forest, a perched river) counts as an anchor when it meets the tier depth/width bars;",
                        "false = only ocean/river-tagged biomes are trusted.")
                .define("landWaterAnchors", true);
        ADOPT_WATER_VILLAGES = b.comment("MM-D507 Q195 A: a village standing on open water (joshie:village_ocean, mr_tidal_towns villages, ...) is adopted as a harbour",
                        "(PortsApi.adoptPort): berths = the ends of its own dock/boardwalk pieces that reach tier-depth water; mooring posts and one ship berth are added in its palette.")
                .define("adoptWaterVillages", true);
        PORT_TOWN_SCAN_RADIUS = b.comment("MM-D507 Q201 B: port town coast pre-scan radius around its structure-start chunk (blocks). Thinning (>= 350 apart) assumes 64; a town's pieces must stay within 8 chunks of the start, so the maximum is 64.")
                .defineInRange("portTownScanRadius", 64, 16, 64);
        PORT_TOWN_MAX_RANGE = b.comment("MM-D507 Q201 B: highest height range (blocks) over a port town's 24x24 pad; the town grades the rest.")
                .defineInRange("portTownMaxRange", 6, 0, 16);
        PORT_TOWN_SEA_SHELF = b.comment("MM-D556 Q272 A: sea port sites judged like river sites: water in front probed from 8 blocks past the shoreline (a beach shelves),",
                        "the berth's first 4 rows only 2 deep (outer rows still 4), the whole 16-block grid of the cell searched (not 5 points round the biome site),",
                        "towns thinned to 350 apart among confirmed sites only (not biome-only sites that fail), height budget 4000. false = the 0.7.3 sea rules.")
                .define("portTownSeaShelf", true);
        PORT_TOWN_KEPT_WATER = b.comment("MM-D556 Q273 A: a port town may face kept (older-world) water: the site search reads kept chunks' real ground (keepmask_ground.bin),",
                        "and no piece, quay cell or fill is placed in a kept chunk (Tradewind Lib's keep veto then only refuses a town whose pieces touch one).",
                        "false = kept chunks are read as the generator's terrain and the keep buffer applies in full.",
                        "ON by default since ports 0.7.14 (MM-D604): heights beside kept chunks come from the keep-blend predictor (Tradewind Lib KeepBlend, 2-block shore",
                        "margin, MM-D585), the lib's keep veto applies the facing rule to port towns while this is on (lib 0.7.19), streets bank the shallow",
                        "shoreline water beside them. Verified on the kept-coast town at -715,-680 (gen8 clone): 0 water columns, walk test pass, 0 kept chunks written.",
                        "false = kept chunks read as the generator's terrain and the full keep buffer applies (no port town on the old coast).")
                .define("portTownKeptWater", true);
        RIVER_STAGE = b.comment("Conner 2026-12-17: a river port town gets a two-level quay instead of a dock head across the channel: the upper (street) quay",
                        "a block higher, a lower berth along its face just over the water with a vertical stone face, fender piles, bollards, stairs up to the",
                        "upper quay along the wall, a cart ramp, a slipway, and two berths (MM-D582) dug for ships, each with watermen's stairs (and a crane with quayCranes). It reaches 3 blocks into",
                        "the river and is left out where that would take more than a quarter of the channel. false = the dock head as before.")
                .define("riverLandingStage", true);
        RIVER_QUAY_STYLE = b.comment("The lower berth: \"stone\" (stone deck, timber in the middle of each berth) or \"timber\" (plank deck on stone piers).")
                .define("riverQuayStyle", "stone");
        b.pop();

        b.push("fisherman");
        FISHERMAN_ENABLED = b.comment("Enable ambient fishing for vanilla fisherman villagers during WORK hours.")
                .define("enabled", true);
        FISHERMAN_MAX_CATCHES_PER_DAY = b.comment("Maximum catches per fisherman villager per Minecraft day.")
                .defineInRange("maxCatchesPerDay", 6, 1, 64);
        FISHERMAN_SEARCH_RADIUS = b.comment("Horizontal search radius (blocks) around the fisherman's barrel for a standable shore block.")
                .defineInRange("searchRadius", 24, 4, 48);
        FISHERMAN_COOLDOWN_TICKS = b.comment("Cooldown (ticks) between ambient fishing trips.")
                .defineInRange("cooldownTicks", 400, 40, 12000);
        FISHERMAN_FAIL_COOLDOWN_TICKS = b.comment("Long cooldown (ticks) applied after shore pathing fails twice.")
                .defineInRange("failCooldownTicks", 2400, 100, 24000);
        FISHERMAN_MIN_WAIT_TICKS = b.comment("Minimum wait ticks per cast (open water samples the faster half of [min, max]).")
                .defineInRange("minWaitTicks", 120, 20, 1200);
        FISHERMAN_MAX_WAIT_TICKS = b.comment("Maximum wait ticks per cast (puddles sample the slower half of [min, max]).")
                .defineInRange("maxWaitTicks", 320, 40, 2400);
        FISHERMAN_BARREL_FISH_CAP = b.comment("Skip fishing when the fisherman's workstation barrel already holds at least this many fish items.")
                .defineInRange("barrelFishCap", 16, 1, 1728);
        FISHERMAN_TREASURE_CHANCE = b.comment("Chance (0.0..1.0) on open-water catches to roll vanilla treasure instead of regular fishing loot.")
                .defineInRange("treasureChance", 0.005D, 0.0D, 1.0D);
        FISHERMAN_SPAWN_BOBBER_ENTITY = b.comment("Spawn a lightweight visual bobber + line entity (particles still render when false).")
                .define("spawnBobberEntity", true);
        FISHERMAN_PREFER_PORT_JETTY = b.comment("When a placed port exists near the village, prefer fishing from the jetty's end (quay / water anchor).")
                .define("preferPortJetty", true);
        FISHERMAN_PORT_SEARCH_RADIUS = b.comment("Max distance (blocks) from the fisherman's barrel to walk to a placed port jetty.")
                .defineInRange("portSearchRadius", 96, 16, 192);
        b.pop();
        b.push("money");
        MONEY_ITEM = b.comment("Fallback money, used ONLY when the Tradewind Currency mod is not installed (with it, its currency.json decides).")
                .define("fallbackItem", "minecraft:emerald");
        MONEY_ITEMS_PER_UNIT = b.comment("Fallback money: items that make up 1 price unit. Default 1.")
                .defineInRange("fallbackItemsPerUnit", 1, 1, 64);
        b.pop();
        SPEC = b.build();
    }

    private PortsConfig() {}
}
