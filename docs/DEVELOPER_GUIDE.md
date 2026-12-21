# Millénaire Kingdoms Developer Guide

Welcome to the **Millénaire Kingdoms** codebase (`1.3.0`, Minecraft `1.21.1`, NeoForge `21.1.259`, Java `21`, pinned to unmodified `millenaire-9.1.1.jar`).

This guide is the fast onboarding map for contributors. Read this file first to find where any feature lives, understand the five engineering invariants that keep large worlds lag-free and crash-safe, and run the verification suite. For deep state-machine and durability details, see [ARCHITECTURE.md](ARCHITECTURE.md).

---

## 1. Layered Architecture Overview

Millénaire Kingdoms is a **server-authoritative political, logistical, and infrastructural layer** built around original Millénaire villages. Original Millénaire owns village buildings, villager AI, physical inventories, and live raids; Millénaire Kingdoms coordinates kingdoms, taxes, royal commissions, highways, caravans, marching armies, and unloaded village simulation.

```mermaid
flowchart TB
  subgraph Client["Client & Network Layer"]
    Screen["KingdomScreen + KingdomCoreTabs + KingdomRoyalTabs"]
    Atlas["HistoryScreen + PoliticalAtlasScreen"]
    Net["KingdomNetwork (Protocol 13)"]
  end

  subgraph Adapters["Server Action & View Adapters"]
    Actions["KingdomActions (Server Validation)"]
    Views["KingdomScreens / AtlasViews (NBT Snapshots)"]
    Cmd["KingdomCommands (/kingdom, /kingdoms)"]
  end

  subgraph Core["Political & Historical Domain"]
    Day["KingdomDay + AutonomyService + DiplomacyService"]
    Mil["ConquestService + RaidOrderService + StrategicBattleService"]
    Data["KingdomSavedData + HistoryStore"]
  end

  subgraph Engines["Chunk-Free & Proximity Engines"]
    Roads["roads: RoadService + RoadPlanner + RoadPlacer + RoadRuntime"]
    Marches["march: MarchService + MarchRuntime + MarchCombatHandler"]
    Virt["virtualeconomy: VirtualEconomyService + VirtualConstructionCredit"]
  end

  subgraph Finance["Durable Physical Protocols"]
    Pay["economy: RoyalPaymentService + TreasuryMaintenance"]
    Con["construction: RoyalConstructionService + Store"]
    Ship["logistics: RoyalShipmentService + Store"]
    Util["util: DurableFiles"]
  end

  Screen -->|KingdomActionPayload| Net --> Actions
  Views --> Net --> Screen
  Actions --> Core
  Actions --> Engines
  Actions --> Finance
  Cmd --> Core
  Day --> Core
  Day --> Engines
  Engines --> Finance
  Finance --> Util
```

### Package Map (`com.millenairekingdoms.*`)

| Layer | Package | Responsibility |
| --- | --- | --- |
| **Root** | *(root)* | `MillenaireKingdoms` mod entry point, NeoForge event wiring, `KingdomConfig`, `KingdomException`. |
| **Core Domain** | `kingdom` | `KingdomSavedData` (immutable `Kingdom`, `War`, `Campaign`, `Raid`, `RaidOrder` records and queries), `CapitalEthos`. |
| | `politics` | `KingdomDay` daily scheduler, `AutonomyService` (NPC decisions), `DiplomacyService`, `DynamicFounding`, `NaturalCapitals`, `IncomeService`. |
| | `military` | `RaidOrderService`, `ConquestService`, `NativeRaidRunner`, `StrategicBattleService` (`OpposedDice` unloaded resolution). |
| | `history` | `HistoryStore`, `HistoryHooks`, `ChronicleNarrator` (immutable causal event archive). |
| | `atlas` | `AtlasViews`, `AtlasColors` (political map read models and persistent realm colors). |
| **Chunk-Free Engines** | `roads` | Royal Roads planning, bridge/highway placement, village gate resolution, and proximity frontier worker. |
| | `march` | Hybrid background/physical caravans and bannered armies, roadside battles, and player banditry rules. |
| | `virtualeconomy` | Unloaded village daily production/upkeep simulation, background construction credit, and loaded Town Hall hand-off. |
| | `npc` | `RoyalStrategyService` and `RoyalNpcRuntime` (conditional NPC kingdom construction and shipping plans). |
| **Durable Finance** | `economy` | `RoyalPaymentService`, `RoyalTreasurySnapshot`, `RoyalEconomicReservations`, `RoyalPrices`. |
| | `treasury` | `TreasuryMaintenanceService` (bounded bronze/silver/gold coin consolidation). |
| | `construction` | `RoyalConstructionService`, `RoyalConstructionStore`, `NormalGrowthBridge`, `VirtualGrowthAccess`. |
| | `logistics` | `RoyalShipmentService`, `RoyalShipmentStore`, `VirtualShipmentCargo`. |
| | `util` | `DurableFiles` (cross-platform atomic file replacement and directory fsync). |
| **UI, Net & Commands** | `gui` | Server-side `KingdomScreens`, `RoyalFeudalView` (builds NBT view snapshots) and `KingdomActions` (executes validated button clicks). |
| | `client` | Client-only `KingdomScreen`, `KingdomCoreTabs`, `KingdomRoyalTabs`, `KingdomFeudalTabs`, `HistoryScreen`, `PoliticalAtlasScreen`. |
| | `network` | `KingdomNetwork` (`VERSION = "13"`), `KingdomActionPayload`, `KingdomViewPayload`, `HistoryPayload`. |
| | `feudal` | `FeudalConfig`, `FeudalSavedData`, `AuthorityService`, `LoyaltyService`, `SecessionService`, `VassalService`, `FeudalDiplomacyService`. |
| | `command` | `/kingdom` player commands and `/kingdoms` operator/diagnostic commands. |
| | `localization` | `PublicText`, `LocalizedResources` (26 Millénaire locales + localized numeral formatting). |
| **Mixins** | `mixin` | `SiteHunterMixin`, `VillageSpawnQueueMixin` (natural capital hooks), `BuildTaskCreditMixin` (virtual credit speed-up). |

---

## 2. Quick "Where to Look" Feature Index

When fixing a bug or adding a feature, start at the exact class below:

| Gameplay Area | Entry & Orchestration | Focused Helper Modules |
| --- | --- | --- |
| **Kingdom Screen (Main Tabs)** | `client/KingdomScreen.java` (parchment frame, state, `RowList`) | `client/KingdomCoreTabs.java` (Kingdom, multi-front Military, Diplomacy with Realms/Inbox/Peace Table, Economy, Rulership) |
| **Kingdom Screen (Royal Sub-Pages)** | `client/KingdomRoyalTabs.java` (Construction, Shipments, Roads) | `gui/KingdomScreens.java` (server NBT builder), `gui/KingdomActions.java` (server handler) |
| **Royal Roads (Route Planning)** | `roads/RoadPlanner.java` (chunk-free A* terrain/river search) | `roads/RoadPathSmoother.java` (Catmull-Rom curves), `roads/RoadBridgeStraightener.java` (straight cardinal spans), `roads/RoadIndexSupport.java` (road/bridge reuse index) |
| **Royal Roads (Block Placement)** | `roads/RoadPlacer.java` (chunk realization, roadbed, milestones) | `roads/RoadBridgeBuilder.java` (arch bridges & local pond bridges), `roads/RoadTerrainScanner.java` (chunk-safe column/water/tree/farm scanning) |
| **Royal Roads (Lifecycle & Borders)** | `roads/RoadService.java` (orders, fees, daily NPC evaluation), `roads/RoadRuntime.java` | `roads/RoadGateResolver.java` (perimeter gate selection), `roads/VillageFootprint.java` (gapless solid village boundary exclusion) |
| **Caravans, Armies & Banditry** | `march/MarchService.java` (routing, background steps, ambushes), `march/MarchRuntime.java` (88/96m entity materialization) | `march/MarchCombatHandler.java` (live roadside charges, player retaliation, damage/death/loot cancellation, reputation penalties) |
| **Virtual Economy (Unloaded)** | `virtualeconomy/VirtualEconomyService.java` (daily production, upkeep, virtual chest drain), `virtualeconomy/VirtualEconomyRuntime.java` | `virtualeconomy/VirtualConstructionCredit.java` (unloaded project reservation, credit progress, loaded `PendingProject` hand-off & boosts) |
| **Taxes, Treasury & Pricing** | `politics/IncomeService.java`, `economy/RoyalPrices.java` | `economy/RoyalPaymentService.java`, `economy/RoyalEconomicReservations.java`, `treasury/TreasuryMaintenanceService.java` |
| **Feudalism & Diplomacy** | `feudal/FeudalDiplomacyService.java`, `feudal/VassalService.java`, `feudal/SecessionService.java` | `feudal/AuthorityService.java`, `feudal/LoyaltyService.java`, `gui/RoyalFeudalView.java`, `client/KingdomFeudalTabs.java` (Rulership -> Feudal + Diplomacy panes) |
| **Diplomacy, Wars & Raids** | `politics/KingdomDay.java`, `politics/DiplomacyService.java`, `politics/AutonomyService.java` | `military/RaidOrderService.java`, `military/ConquestService.java`, `military/StrategicBattleService.java` |

---

## 3. Five Golden Engineering Rules

Every pull request must preserve these five invariants (several are automatically enforced by `scripts/check-project.py`):

1. **Server-Only Authority:**
   `KingdomScreen` never mutates game state or computes authoritative permissions. Every button sends a `KingdomActionPayload` to `KingdomActions`, which re-validates permissions, treasury coins, cooldowns, and readiness on the server thread before sending back a fresh `KingdomViewPayload` snapshot.
2. **Zero Production Chunk Forcing:**
   Background ticks (`KingdomDay`, `RoadPlanner`, `RoadRuntime`, `MarchService`, `VirtualEconomyRuntime`) **must never call `level.getChunk(x, z)`** on unloaded coordinates. Always check `level.hasChunk(...)` / `level.isLoaded(...)`, or use chunk-free noise heightmaps (`ChunkGenerator.getBaseHeight`) for distant planning.
3. **Cross-Platform Durable File I/O (`DurableFiles`):**
   Direct calls to `Files.move(...)` or `FileChannel.open(dir, READ)` are **forbidden** by `check-project.py` (they throw `AccessDeniedException` on Windows directories). Always use `DurableFiles.move(tmp, target)` and `DurableFiles.syncDirectory(dir)` when writing custom journals or stores.
4. **Backward-Compatible Persistence:**
   World saves (`KingdomSavedData`, `RoadSavedData`, `MarchSavedData`, `VirtualEconomySavedData`, `FeudalSavedData`) must remain readable across minor updates. When adding a field to NBT or codecs, provide a safe default when reading older saves, and never change `KingdomNetwork.VERSION` (`"13"`) unless intentionally breaking wire compatibility.
5. **Unmodified Millénaire Dependency:**
   Never modify or repack classes from `millenaire-9.1.1.jar`. All hooks live in `com.millenairekingdoms.mixin` (`SiteHunterMixin`, `VillageSpawnQueueMixin`, `BuildTaskCreditMixin`) or use Millénaire's public classes.

---

## 4. Common Step-by-Step Recipes

### Recipe A: Adding a GUI Button or Action
1. **Server Snapshot (`gui/KingdomScreens.java`):** Write any needed state/enablement flags and disabled-reason translation keys into the `CompoundTag` snapshot.
2. **Client Tab (`client/KingdomCoreTabs.java` or `client/KingdomRoyalTabs.java`):** Render the button with `screen.button(...)`, passing the server's active flag and disabled tooltip, and send `KingdomActionPayload.of("YOUR_ACTION", ...)` on click.
3. **Server Handler (`gui/KingdomActions.java`):** Add a `case "YOUR_ACTION"` branch, validate ruler/village/treasury preconditions on the server thread, invoke the domain service, and return the localized result message.
4. **Localization (`src/main/resources/assets/millenairekingdoms/lang/*.json`):** Add the new `millenairekingdoms.gui.*` key to `en_us.json` and all 25 other locale files, then run `python3 scripts/check-localization.py`.

### Recipe B: Adding a Field to `SavedData`
1. Add the field with a sensible default to the record/state class in `*SavedData.java`.
2. In `load(...)`, guard reads with `tag.contains("yourField")` so existing `1.2.4` / `1.2.5` worlds load cleanly without migration errors.
3. In `save(...)`, write the field and ensure mutations call `setDirty()`.
4. Add a paired-JVM persistence assertion in the relevant `*GameTests.java` suite (`phase=write` writes the state, `phase=reload` verifies it survived a full server restart).

---

## 5. Build, Static Checks, and Verification

Run these commands from the repository root:

```bash
# 1. Compile production + GameTest classes and build the release JAR
./gradlew --no-daemon build compileGametestJava

# 2. Verify all 26 language files have matching keys and placeholders
python3 scripts/check-localization.py --jar build/libs/millenairekingdoms-1.2.5.jar

# 3. Verify package declarations, Java 21 class version, mixin wiring, and DurableFiles rules
python3 scripts/check-project.py --jar build/libs/millenairekingdoms-1.2.5.jar

# 4. Run isolated paired-JVM GameTests (verifies both live behavior and save/reload durability)
python3 scripts/verify-regression.py \
  --suites verifyGui,verifyRoads,verifyMarches,verifyVirtualEconomy \
  -- bash ./gradlew --no-daemon
```

Available verification suites in `scripts/verify-regression.py`:
- `verifyGui`: Kingdom screen snapshots, Diplomacy join-selector sync, royal commissions, shipments, and road UI.
- `verifyRoads`: Chunk-free A* planning, straight bridges, strict village boundary exclusion, cultural placement, and daily NPC road budgets.
- `verifyMarches`: Proximity caravan/army materialization, roadside battles, player banditry, and save/reload continuity.
- `verifyVirtualEconomy`: Unloaded daily production/upkeep, reserved empty chest slots, construction credit hand-off, and unloaded shipments.
- `verifyDomain`, `verifyDurability`, `verifyNative`, `verifyNpc`, `verifyHistory`: Core politics, crash-cut treasury journals, natural capitals, NPC autonomy, and Chronicles.
