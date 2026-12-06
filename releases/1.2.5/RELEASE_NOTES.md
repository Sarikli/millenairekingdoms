# Millénaire Kingdoms 1.2.5 Release Notes

Compatible with **Minecraft 1.21.1**, **NeoForge 21.1.259**, **Java 21**, and unmodified **Millénaire 9.1.1** (`SHA-256: f25350c1ba954f08258a6bd47373f37597a0c7b893e91fc8a85373ffa13df9c4`).
Save-compatible and network-compatible (`protocol 12`) with `1.2.4` worlds and servers.

## Bug Fixes & Performance Improvements

- **Fixed Daily Royal Roads Lag & Multiplayer Timeouts:**
  - NPC kingdoms now verify loaded capital treasury availability and minimum stipend affordability before scanning village endpoints or invoking A* terrain planning.
  - Added per-dimension cooldowns (`30` days for ocean/distance/blocked routes, `3` days for transient payment blocks) and bounded daily NPC route planning (`1` per kingdom, `2` per dimension per day).
  - Optimized `RoadPlanner` with `QuartPos` biome caching, dry-column `OCEAN_FLOOR_WG` short-circuiting, grid-vertex height reuse, single-pass ocean failure handling, and a `4096` A* expansion cap.
- **Straight Bridges & Strict Village Boundary Protection:**
  - Bridges are now strictly straight from bank to bank with zero curves or mid-bridge turns (both for planned rivers/lakes and unexpected local ponds in generated chunks).
  - Royal Roads never enter or cut across village boundaries: closed the gaps between border posts into a solid village territory box, enforced `VillageType.radius()` on unwalled villages, and turned village footprints into a hard routing barrier.
- **Fixed Diplomacy "Ask to join" Kingdom Selector:**
  - Selecting a kingdom in `Known kingdoms` or viewing a kingdom via `View kingdom` now automatically updates the right-hand `Join:` target instead of remaining stuck on the first kingdom in the list, and displays a full hover tooltip when long names are truncated.
- **Fixed Virtual Economy Overfilling Village Chests:**
  - Paid background construction handoffs (`handoff`) now run before general buffer draining (`drain`) when a village loads, preventing surplus goods from blocking building upgrades.
  - Added a `25%` physical chest free-slot reserve (`freeSlotReservePercent = 25`, minimum `6` slots on full chests) so villagers can deposit crafted items, players can trade, and daily tax coins can fit.
  - Added a per-item simulated production cap (`maxItemStock = 128`, raised automatically when required by a pending village building project), lowered default `maxVirtualSlots` to `54`, and moderated resident-fallback gathering rates.
- **Modular Architecture & Developer Guide:**
  - Refactored large subsystems (`RoadPlanner`, `RoadPlacer`, `RoadService`, `KingdomScreen`, `VirtualEconomyService`, and `MarchRuntime`) into focused, single-responsibility modules and added [docs/DEVELOPER_GUIDE.md](../../docs/DEVELOPER_GUIDE.md) for contributors, with zero impact on existing saves or gameplay behavior.
