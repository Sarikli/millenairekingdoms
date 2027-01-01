# Changelog

## 1.3.1 - 2027-01-02 - Living Atlas, AI Autonomy & Annexation Writs

- **Political Atlas Terrain, Player Marker & Influence Zones (`AtlasTerrain`, `AtlasInfluence`, `AtlasScreen`, `AtlasViews`, `ChronicleViews`, `ChronicleRequestPayload`):**
  - Added chunk-free `BiomeSource.getNoiseBiome` parchment terrain (`16` blocks/cell, fixed `96x96` tile cache, 128-tile LRU cache, no fog of war), a directional player arrow with hover tooltip, and natural-border influence zones (oceans impassable, rivers and mountains costly, `480` capital / `410` member / `210` independent budget, same-kingdom additive core merging with 2-pass interior pocket closing).
- **Unloaded-Capital Expedition Treasury Pool (`KingdomSavedData`, `FeudalSavedData`, `TreasuryService`, `ExpeditionPricingService`, `RaidOrderService`):**
  - Kingdoms whose capitals are in unloaded chunks can now pay expedition fees from their persisted pending treasury pool (`owed` + `crownOwed`) using NBT-persisted reservations. Royal Roads still require a loaded capital treasury chest.
- **Rise & Fall Internal Loyalty & Vassal AI (`FeudalDiplomacyService`):**
  - NPC kingdoms actively manage low-loyalty villages (tax relief bounded by debt, daily budget, wartime, and ethos) and unstable vassals (tribute cuts, max 1 geographical village transfer per day, opportunistic tribute hikes) while still allowing overextended or bankrupt realms to fragment.
- **Independent Village Pressure, Fear-Shelter & Artisan Road Obsession (`AutonomyConfig`, `AutonomyService`, `StrategicBattleService`, `PoliticsService`, `RoadService`):**
  - Raised independent conquest pressure (`900`-block border-village reach, personality-based relation thresholds, peacetime budget brake) and lowered `MILITARY` inter-kingdom war threshold to `-50` (indebted NPCs skip war declarations).
  - Added culture-aware peaceful joining (`+40` same / `+60` foreign; `1.5x` / `0.6x` chance) and fear-shelter (`+15` same / `+30` foreign when threatened by a ready neighbor, excluding player-owned villages).
  - Prioritized `ARTISAN` kingdoms for road building with half reserve, strict upkeep guards, and extra member and vassal/suzerain trade links.
- **11th-Century Annexation Writs (`AnnexationService`, `FeudalSavedData`, `KingdomCommands`, `KingdomActions`, `KingdomScreens`, `KingdomScreen`, `KingdomFeudalTabs`):**
  - Non-ruler players with `WAR_REQUEST_REPUTATION` can request a 5-day royal annexation writ at an NPC capital (via `/kingdom annex request|deliver|cancel|status` or **Diplomacy -> Villages & Inbox**) and deliver it to an independent village for three outcomes: bloodless surrender (`SURRENDERED`), flight to a stronger friendly rival kingdom (`SHELTERED`), or defiance triggering a conquest raid (`DEFIED_RAID_ORDERED`).
- **Natural Road Worker & March Walking (`MarchRuntime`, `RoadRuntime`):**
  - Replaced jerky repath resets and positional sliding with smooth continuous `PathNavigation`, natural walking speeds, `FloatGoal` water handling, and grounded frontier builders (while preserving combat charge speed).
- **Localization & Compatibility:**
  - Added 36 annexation keys across all 26 locales (`1834` keys/locale; `en_us` and `tr_tr` native), keeping `KingdomNetwork.VERSION = "13"` and unmodified `millenaire-9.1.1.jar`.

## 1.3.0 - 2026-12-21 - Feudalism & Diplomacy

- **Multi-Front Wars & Per-Source Multi-Raid Orders (`KingdomSavedData`, `RaidOrderService`, `DiplomacyService`, `AutonomyService`):**
  - Kingdoms can now fight multiple concurrent wars across separate fronts, track active raids independently per war, and issue concurrent conquest raid orders from distinct member villages (`data.sourceBusy`).
  - Peace negotiations, raid mode switches, and cancellations can target specific wars and waiting orders directly.
- **Distance Authority & Direct Village Loyalty (`AuthorityService`, `LoyaltyService`, `FeudalSavedData`, `FeudalConfig`):**
  - Added per-dimension `data/millenairekingdoms_feudal.dat` (format `1`) kept separate from `KingdomSavedData` so existing `1.2.x` worlds upgrade cleanly without migration risk. Legacy regional fief tags (`fiefs`, `localOwed`, `lastFiefTaxDay`, `governingFiefId`) are safely ignored on load.
  - Member villages calculate horizontal administrative authority directly against their Kingdom Capital with Royal Road bonuses and zero background chunk forcing.
  - Tracked daily village loyalty (`0..100`), cultural integration progress, unrest/critical unrest tax penalties, raid defeat trauma, war exhaustion, bankruptcy penalties, and ruler-granted tax relief.
- **Chain Village Rebellion & Total Imperial Collapse (`SecessionService`, `KingdomSavedData`, `HistoryHooks`):**
  - When any non-capital member village reaches `0` loyalty, all non-capital member villages below `25` loyalty rebel together, grouped by matching culture and proximity or road link, granting `45`-day `REGIONAL_SECESSION` crown claims and Chronicle `FOUNDING` events.
  - A `5+` village realm suffering bankruptcy or severe defeat alongside widespread low loyalty collapses completely (`INTERNAL_COLLAPSE`): the ruler loses the throne, all vassals become independent, active wars close as `BELLIGERENT_FALLEN`, outer villages form petty kingdoms, and the former capital reverts to an independent unassigned village.
- **Unified Vassal Kingdoms & Tribute Caravans (`VassalService`, `RoadRouteSolver`, `MarchService`):**
  - Added depth-1 vassal hierarchy (`max 3` vassals per suzerain): found vassal kingdoms directly from own level `3+` non-capital villages, transfer additional member villages to existing vassals (`+15` loyalty bonus), and adjust tribute rates between `0%` (full exemption) and `50%`.
  - Daily vassal loyalty (`0..100`) responds to distance, culture match, Royal Road link, capital relation, combined-vassals vs suzerain military power balance, tribute rate, and suzerain bankruptcy/war defeat.
  - Disobedience stages: below `50` loyalty halts tribute shipments and refuses defensive call-to-arms; below `25` starts daily logarithmic rebellion risk (`100%` at `0`); any Independence War triggers a domino chain uprising pulling all other vassals of that suzerain below `50` loyalty into concurrent Independence Wars.
  - Full multi-front alliance and vassal war entry: attacking a vassal pulls its suzerain into a concurrent war (even when engaged elsewhere); attacking a suzerain pulls loyal vassals (`>= 50`) while skipping disloyal ones (`< 50`); active Defensive Pact allies enter concurrent wars against attackers even when already fighting elsewhere.
  - Active suzerain truces shield vassals from external war declarations; physical cross-border Tribute Caravans travel along completed Royal Roads with exact coin-drop ambushes.
- **Defensive Pacts, Diplomatic Vassalage & Multi-War Peace Table (`FeudalDiplomacyService`):**
  - Added sovereign Defensive Pacts (`30`-day duration, max `2` per kingdom), `OFFER_VASSALAGE`, and `REQUEST_PROTECTION` via persisted `DiplomaticProposal` inbox (`5`-day expiry) with NPC personality/power/relation checks.
  - Added 4-option Peace Terms Table supporting concurrent wars: `WHITE_PEACE`, conserving `WAR_REPARATIONS` (immediate physical transfer when loaded, durable `50%`/day income garnishment when unloaded), atomic `CEDE_TERRITORY`, and `FORCED_VASSALIZATION`.
- **UI Split, Political Atlas & Commands (`KingdomScreen`, `KingdomCoreTabs`, `KingdomFeudalTabs`, `RoyalFeudalView`, `AtlasScreen`, `KingdomCommands`, `KingdomsCommands`):**
  - Split **Rulership -> Feudal** (internal **Villages & Loyalty** + founding vassals, and **Vassals** management) from **Diplomacy** (**Realms & Pacts**, **Inbox & Villages**, and multi-war **Peace Table**) and upgraded **Military** with multi-front war switchers, per-source waiting order bars, and concurrent war declarations.
  - Added 45-degree diagonal dual-color vassal settlement markers on the Political Atlas (top-left suzerain color, bottom-right vassal color) using pure `GuiGraphics.fill` scanlines, plus vassal loyalty and tribute withholding tooltips/info rows.
  - Added `/kingdom feudal vassal create|transfer|tribute|offer|protect|release|independence`, `/kingdom feudal relief`, `/kingdom feudal pact`, and OP `/kingdoms feudal status <kingdom>`.
- **Royal Road Overlap Fix (`ExistingRoadIndex`) & 26 Locales:**
  - Fixed previously built Royal Roads overlapping newly planned roads across saves by indexing saved segments alongside physical road/bridge blocks.
  - Updated all `26` supported Millénaire locales (`1764` keys per locale; obsolete fief keys removed, new vassal/multi-war/UI/atlas keys added; `en_us` and `tr_tr` fully authored, other locales use format-safe English drafts pending native review).
- **Compatibility:**
  - Bumped `KingdomNetwork.VERSION` to `13` (matching `1.3.0` clients and servers required).
  - Remains backward-compatible with `1.2.x` saves (`data/millenairekingdoms_kingdoms.dat` format `7`, unchanged `millenaire-9.1.1.jar`) and older `1.3.0` `feudal.dat` format `1` saves.

## 1.2.5 - 2026-12-03 - By Royal Decree

- **Royal Roads daily performance & timeout fix (`RoadService`, `RoadPlanner`):**
  - Fixed multi-second server freezes and multiplayer disconnects at the start of a new Minecraft day when large NPC kingdoms evaluated road links.
  - `RoadService` now verifies loaded capital treasury availability and minimum straight-line stipend affordability before scanning village endpoints or invoking A* route planning, caps daily NPC route plans (`1` per kingdom, `2` per dimension), and caches blocked (`30` days) or transiently unpayable (`3` days) village pairs instead of repeating failed searches every day.
  - Optimized `RoadPlanner` by memoizing `QuartPos` biome lookups, eliminating redundant `OCEAN_FLOOR_WG` density scans on dry columns above sea level, reusing grid-vertex heights instead of off-grid midpoints on normal terrain, skipping duplicate A* fallback passes when endpoints are separated by open ocean, and tightening `MAX_ASTAR_EXPANSIONS` to `4096`.
- **Straight bridges & strict village boundary exclusion (`RoadPlanner`, `RoadPlacer`, `RoadService`, `VillageFootprint`):**
  - Bridges no longer curve, bend, or turn sideways mid-span: water and river crossings are excluded from organic lateral bending and Catmull-Rom spline smoothing, straightened onto a constant cardinal axis (with 45-degree constant-step fallback when shores require it) across the entire span and shore abutments, and locally straightened at chunk-load time when dry-planned roads encounter unexpected ponds or streams.
  - Royal Roads no longer enter or cut across village boundaries: `VillageFootprint` now builds a solid gapless territory box per village (closing the wide spaces between border posts, enclosing all buildings and internal paths, and enforcing `VillageType.radius()` for unwalled villages), while `RoadPlanner` treats village boundaries as a strict hard barrier rather than a soft cost penalty.
- **Diplomacy join-selector sync (`KingdomScreen`, `KingdomScreens`):**
  - Fixed the Diplomacy tab's `Join:` selector staying stuck on the alphabetically first kingdom instead of tracking the kingdom selected in `Known kingdoms` or opened via `View kingdom`, and added a hover tooltip showing the full kingdom name and relation when truncated.
- **Virtual Economy chest capacity & handoff priority (`VirtualEconomyService`, `VirtualEconomyRuntime`, `VirtualEconomyConfig`):**
  - Fixed unloaded village virtual buffers overfilling physical Town Hall chests on load and blocking villager crafting, player trading, tax coin delivery, and construction handoffs.
  - `VirtualEconomyRuntime` now hands off paid construction materials (`handoff`) before draining general surplus (`drain`).
  - Added a reserved empty-slot margin (`freeSlotReservePercent = 25`, minimum `6` slots on full chests) respected by both `capacitySlots` and physical `drain` (while still merging into partial stacks), lowered default `maxVirtualSlots` to `54`, capped simulated per-item production at `maxItemStock = 128` (automatically raised for active project requirements), and moderated resident-fallback production rates.
- **Codebase modularization & developer onboarding (`docs/DEVELOPER_GUIDE.md`):**
  - Split oversized classes into focused, single-responsibility package modules with zero gameplay, save-format, or network-protocol changes: `RoadGateResolver`, `RoadIndexSupport`, `RoadPathSmoother`, `RoadBridgeStraightener`, `RoadTerrainScanner`, and `RoadBridgeBuilder` in `roads`; `KingdomCoreTabs` in `client`; `VirtualConstructionCredit` in `virtualeconomy`; and `MarchCombatHandler` in `march`.
  - Added `docs/DEVELOPER_GUIDE.md` covering layered package responsibilities, a feature-to-class lookup index, architectural invariants, and contributor recipes.
- **Compatibility:**
  - Fully save-compatible and network-compatible (`KingdomNetwork` protocol `12`) with `1.2.4` worlds.

## 1.2.4 — 2026-11-20 — By Royal Decree

- **Millénaire 9.1.1 compatibility & natural capital worldgen (`SiteHunterMixin`):**
  - Pinned to unmodified `millenaire-9.1.1.jar` (`SHA-256: f25350c1ba954f08258a6bd47373f37597a0c7b893e91fc8a85373ffa13df9c4`).
  - Added `SiteHunterMixin` alongside `VillageSpawnQueueMixin` so Millénaire 9.1.x's primary natural village spawner (`SiteHunter.attempt`) funnels through the natural-capital rule without modifying the dependency JAR.
- **Royal Roads (`royalRoads`, `data/millenairekingdoms_roads.dat` format 1):**
  - Rulers can plan, inspect, and cancel kingdom highways connecting member villages through **Rulership → Roads** or `/kingdom road build <villageA> <villageB>`, `/kingdom road cancel`, `/kingdom road status` (OP: `/kingdoms road status <kingdom>`).
  - Chunk-free memoized A* routing plans across terrain, rivers, and coastal gaps (`maxSegmentDistance = 1200`, `maxDeepOceanBlocks = 120`) without forcing chunks, then applies smooth Catmull-Rom organic curvature and existing-road/bridge reuse (`ExistingRoadIndex`) so highways share approaches smoothly instead of stacking parallel spans.
  - Physical realization applies cultural road styles, graded slabs, cut-and-fill causeways, non-overlapping milestones, and single/multi-arch river bridges with overlap protection around existing bridge decks and parapets while sparing farms, chests, buildings, and lantern/banner posts.
  - A live frontier builder NPC spawns only near players (`frontierWorkerRange = 64`), inactive-endpoint road orders complete automatically after `inactiveCompletionTicks = 72000`, and road-connected villages earn `+2` deniers/day while connected Royal Shipments travel `38%` faster and road-connected conquest expeditions receive a `25%` fee discount.
- **Hybrid Physical Marches & Caravans (`royalMarches`, `data/millenairekingdoms_marches.dat` format 1):**
  - Continuous road-linked Royal Shipments travel as proximity-materialized caravans (`spawnRange = 88`, `despawnRange = 96`: cultural merchant/trader leader + 1–3 chested pack mules on leads), advancing via background timer when unwatched.
  - Conquest expeditions of `128` blocks or more march as bannered squads along friendly roads and a chunk-free approach to the target perimeter before launching the native Millénaire raid; unwatched opposing marches clash deterministically via `OpposedDice`, and watched parties fight live on the road.
  - Wartime ambushes and individual player banditry against foreign or NPC caravans and armies are enabled (while own-kingdom rulers, non-player mobs, and environmental damage remain blocked): caravan leaders retaliate, killing a caravan settles the shipment as `AMBUSHED`, drops the seized cargo and coin purse, deducts reputation (`2048` per caravan kill, `5096` per attacked army by default), notifies the owning ruler naming the attacker, and records single-realm banditry events cleanly in Chronicles.
- **Chunk-Free Virtual Economy (`virtualEconomy`, `data/millenairekingdoms_virtual_economy.dat` format 1):**
  - Bounded round-robin background simulation (`intervalTicks = 100`, `maxVillagesPerStep = 8`, `maxCatchUpDays = 14`) tracks unloaded villages' daily `abstracted_production` and `requiredGoods` upkeep in a bounded virtual Town Hall buffer (`maxVirtualSlots = 1728`).
  - Unloaded projects accumulate background construction credit (`creditDays = 4`, up to `75%` per-block action speed-up via `BuildTaskCreditMixin`) and hand off one-way to native builders on load; Royal Shipments can collect from and deliver to unloaded Town Hall buffers (`shipments = true`), and Town Hall storage lookups handle missing chest blocks safely when villagers lack placed chest containers.
- **Player-Selectable Conquest Raid Mode:**
  - Added a Military tab toggle between **By Player** (default: waits at the target for live native combat) and **Automatic** (resolves via `OpposedDice` if the target is unloaded on arrival), stored backward-compatibly on `RaidOrder` (`autoResolve` in political format 7).
- **Network Protocol & Build Fixes:**
  - Bumped network protocol to **12** for the new 1.2.4 raid mode and road actions/view state (matching 1.2.4 clients and servers required).
  - Kept transaction, political format 7, and new format-1 road/march/virtual-economy stores cleanly separated.
  - **Windows filesystem durability hotfix (`DurableFiles`):** Replaced direct POSIX-only `FileChannel.open(dir, READ)` directory fsync calls across all persistent stores with `DurableFiles.syncDirectory(...)` and `DurableFiles.move(...)`, preventing `AccessDeniedException` on Windows hosts and falling back cleanly when `ATOMIC_MOVE` is unsupported.

## 1.2.3 — 2026-11-13 — By Royal Decree

- **Millénaire 9.1.0 compatibility:** Built and verified against `millenaire-9.1.0.jar`, adapting `NormalGrowthBridge`, `NativeStockBridge`, and `NaturalCapitalGrowth` to 9.1.0 APIs without modifying the dependency JAR.
- **Rulership & war request reputation (`160000` / `32796`):** Acquiring a kingdom's rule now requires `160000` combined reputation at its capital (`PoliticsService.CLAIM_REPUTATION`), and requesting war from an NPC leader requires `32796` (`PoliticsService.WAR_REQUEST_REPUTATION`). Political decisions remain at `8192`, and existing saved rulers below `160000` retain their titles.
- **Balanced economy defaults:**
  - Village income remains `sum(completed town hall level) * 4` deniers/day (including the capital).
  - Default royal construction base administration fee lowered from `64` to `32` deniers (`32 * target display level` for upgrades).
  - Royal shipping retains `4 + ceil(horizontal distance / 128) + ceil(quantity / 64)` deniers.
  - Existing worlds keep their saved `serverconfig/millenairekingdoms-server.toml` values without silent overwrites; delete or edit `constructionFeeDeniers = 32` to opt into the new defaults on an existing world.
- **Upfront expedition pricing & durable payment:**
  - Conquest expeditions now charge an upfront fee in base deniers: `ceil(S * (1000 + L) / 10000)`, where `S` is the source village's available raiding strength (`getVillageRaidingStrength()`) and `L` is horizontal source-to-target distance in blocks. Coefficients (`expeditionDistanceOffsetBlocks = 1000`, `expeditionStrengthDivisor = 10000`) are configurable in `royalEconomy`.
  - Quotes are validated without loading chunks; player orders require reconfirmation if the quoted price changes before acceptance; payments commit once on raid departure (no refund on defeat or after departure) and refund on cancellation, expiration, or retirement before departure; legacy unpaid `RaidOrder`s (`quotedCost = 0`) remain compatible.
- **NPC reserve & source/target selection:**
  - NPC kingdoms enforce an economic reserve `R = max(32, 2 * dailyIncome)` and only order expeditions when spendable treasury `H >= C + R`.
  - NPC source selection filters ready member villages with `S / D >= 1.30` (or `S > 0` when `D == 0`; unknown defence excluded), keeps candidates within `C <= 1.25 * Cmin`, maximizes quality `Q = min(S / (1.60 * D), 1)`, and tie-breaks deterministically by lower cost, shorter distance, and source UUID; equal-priority targets tie-break by `remaining_wins * C`.

## 1.2.2 — 2026-11-02 — By Royal Decree

- NPC kingdoms keep persistent unpaid building plans that wait behind native village work and claim the next free native construction slot through the pre-growth handoff.
- Planned projects can request partial supply shipments; construction and logistics use independent order IDs and the existing physical payment/cargo protocols without starving ready construction.
- Bounded temporary economic activation lets previously generated villages work without nearby players (max 1024 tickets, no new terrain, military priority, released before shutdown), and renews the empty-dimension grace timer while a valid lease is active.
- Keep assigned construction materials out of native shop deliveries while an NPC builder is carrying project resources.
- Bound construction save readback to the selected native village instead of decoding the entire world village file, preventing 64 MiB NBT allocation failures in large worlds while preserving existing quarantined order recovery without a second fee.
- Fix locale-sensitive sub-building path lowercasing in `NaturalCapitals` (`Locale.ROOT`) so Turkish system locales do not produce invalid `ResourceLocation` characters.
- New-world NPC budget defaults: 64 deniers retained and 50% maximum first fee (existing world configurations remain unchanged). Read-only OP command: `/kingdoms economy explain <kingdom>`.

## 1.2.1 — 2026-10-27 — By Royal Decree

- Resolve eligible unloaded independent-village conquest orders through persistent strategic conflicts, using actual native military records, current hostility and the existing one-victory rule. Loaded participants keep original native combat; balance probabilities and cooldowns are unchanged.
- Persist independent operations as strict format 2 with no invented defending kingdom; preserve actual format 1 war operations, committed dice, political receipts and truthful localized Chronicles across restart/interruption. Require network protocol 11 on matching clients/servers.
- Retain the real blocker when an order expires instead of reporting an unrelated inspection-budget wait.
- Refactor the small treasury maintenance scheduler, quietly defer expected cold-capital new work, and preserve separate recovery and every financial durability barrier. Package the unchanged MIT notice.
- Add source/package checks, bounded fail-fast focused and process-cut runners, contributor templates, current architecture and read-only CI. Preserve all earlier release artifacts and evidence.
- Publish the [baseline audit, measured limitations and deferred financial/architectural work](docs/1.2.1_ENGINEERING_REVIEW.md); see [exact validation](docs/1.2.1_PROGRESS.md).

## 1.2.0 — 2026-10-27 — By Royal Decree

- Finalize the verified RC.10 gameplay and language payload as stable 1.2.0; only JAR version metadata changes.
- Include paid royal construction, persistent queues, non-centre upgrades, icon-based shipment selection, level-scaled capital income and Ethos-aware NPC investment.
- Include native/strategic warfare, conserving treasury maintenance, village-only political atlas, fully developed generated capitals and a 50-unit shipment protection ceiling.
- Include concise revised EN/TR chronicles with occasional word-level Ethos cues and no repeated preambles or closing mottos; retain all 26 locales and saved event facts.
- Preserve previous artifacts and image-specific test evidence. Final-JAR lifecycle and packed-resource results are in the [final report](docs/1.2.0_FINAL_RELEASE.md); graphical/authenticated-client and linguistic limits remain explicit.

## 1.2.0-rc.10 — Chronicle prose

- Remove repeated chronicler introductions and Ethos closing sentences.
- Rewrite all EN/TR event bodies/headings with three concise variants and occasional word-level tone.
- Preserve factual direction, literal names, accepted/completed distinctions and old saved events.
- Retain all26 locales and all previous catalog values; other languages reuse their localized bodies without the old global boilerplate.

## 1.2.0 — release preparation

- Exclude native lone structures and ruins from political atlas pages, member lists and current-structure history pins.
- Develop every generated natural-capital building to its final native level using original rush upgrades.
- Cap combined shipment protection at50 ordinary units per product, including older larger configured floors.
- Remove individual save reports and conversational attribution from documentation.

## 1.2.0-rc.9 — 2026-10-26 (final stabilization review candidate)

- Replace experimental ocean/territory rendering with authorized settlement markers, persistent shared kingdom colors and same-color capital crowns. Remove geography/geometry workers; preserve old caches and discovery/history. Bound exact color allocation and support8192 identities without the old size/performance failure.
- Continue conditional NPC investment planning when native villages are unloaded; revalidate actual funds/materials/builders through existing paid services when available. Safely reconsider only proven unperformed interrupted intentions after cooldown, under new IDs.
- Resolve legitimate unattended NPC wars using canonical native military records and persisted opposed dice. Keep active native physical raids, original conquest constraints and exactly-once political/Chronicle receipts.
- Consolidate original64bronze/64silver denominations within one verified physical chest with exact conservation, saved read-back, native-interference proofs and financial/cargo guards. Keep bounded periodic maintenance; disclose synchronous disk-barrier latency.
- Exact candidate JAR passed40 paired packages/80JVMs and4 normal new/legacy production lifecycle JVMs.26-locale coverage and34 prior artifact checksums preserved. All raw source/image evidence, actual process cuts, retained failed/interrupted attempts and manual/latency/old-stock limits are in [the final report](docs/1.2.0_RC9_REPORT.md). Same Draft PR3; no stable release/tag/main merge.

## 1.2.0-rc8-alpha —2026-10-25 (Chronicles & Political Atlas, experimental)

- Fold the chronicles/atlas expansion into1.2.0: bottom-left History/Tarihçe, paginated kingdom/world chronicles and fallen archives, deterministic EN/TR medieval perspectives/culture/ethos, direct known-place/history links and independent full-screen political atlas with cached clipped regions, native icons, capitals/war/info and server discovery/privacy. Turkish heading becomes Töre; five ethos names/weights preserved.
- Add separate strict event/archive1, political pending2 and domain candidate1 storage. Political maximum7 adds one causal nonce with lazy legacy1–6 compatibility; payment1/order5/audit2/shipment1/native formats remain. Record only verified actual accepted/completed/delivered transitions, no backfill/duplicate/fake incidents or gameplay replay. Correct reproduced intermediate-founding publication and atlas double-chest chunk-load issues; separate footer replies from History.
- Thirty current/focused fresh package pairs retain exact per-JVM All-lines/hashes. Actual native automatic commission/completion/default-timer delivery,30-resident accelerated political-history comparison,400 controlled model days/four All1 epochs and three actual history cuts are separately scoped. Final production JAR startup/save/stop/reopen passed without the test mod. [Full report/raw evidence/limits](docs/1.2.0_RC8_ALPHA_REPORT.md).
- Final JAR 760562 bytes, SHA256 `d6a6975c5c4abe7d2090298ce0492bae20d14b3196d7f546014ce352a5e07df9`; [artifact/checksum](releases/1.2.0-rc8-alpha/). Graphics/input/scaling/authenticated login manual/unverified. Same Draft PR3; no stable tag/Release/merge/main/setup/start changes.


## 1.2.0-rc.8 — 2026-10-25 (upgrades, product picker, capital production)

- Add player royal upgrades for original eligible completed non-centre buildings, binding exact UUID/next level/quote. Charge construction base × target display level:128/192/256 with64 base, material costs separate. Retain unpaid queue, one village slot, authority/fee/recovery safeguards and original NPC work. Order5 lazily reads1–4, audit2 reads1; network4 prevents old clients misreading the new upgrade offers.
- Replace shipment product cycling with a searchable icon/name list and Back/Esc return; retain server stock/authorization/transport rules.
- Add capital production4 deniers per completed centre level/day through the existing daily ledger/native coins, including capitals without members; preserve once-per-day/restart/unavailable-storage behavior and existing member rates.
- Nine related paired packages logged their exact All28/3/26/7/55/16/10/18/9 lines per JVM, with real original building→two upgrades for64+128+192,100% final physical match and actual capital coin/day restart. Two publication process cuts and ordinary production-JAR save/reopen also verified. Initial plan-only fixture selection failure is retained; corrected only the test, kept the successful unchanged-binary GUI pair. [Exact evidence/scope](verification/1.2.0/rc.8-upgrades/README.md). Graphics/auth remain unverified; no unrelated full matrix/400-day repeat.

## 1.2.0-rc.7 — 2026-10-25 (construction waiting queue)

- Let players queue one unpaid royal mandate behind ongoing ordinary native construction/upgrade. Preserve the current native project/task; revalidate current online ruler, original loaded target/treasury, eligibility and real funds before automatic single payment at the saved quote. Persist waiting across restart, cancel without fees/native deletion, retain one active royal slot per village.
- Fix the observed native20-tick/royal100-tick handoff race with a pinned noncancelling per-village pre-growth hook. Extend the native-building observation baseline atomically only before first publication so preceding natural work cannot fulfill the royal order. Format4 lazily reads1–3 and preserves all earlier liabilities/recovery identities. Earlier candidates cannot read4; downgrade requires a matching whole-world backup.
- Final paired JVMs each logged `All 2 required tests passed` (live), `All 20 required tests passed` (GUI), `All 55 required tests passed` (construction), `All 16 required tests passed` (recovery) and `All 10 required tests passed` (sites). Actual original villagers finish the prior1048-step upgrade then a distinct royal building at100% physical match, one64 fee. Two relevant abrupt publication cuts retain conservative recovery; normal production-JAR save/stop/reopen and packed EN/TR320-key checks passed. [Raw evidence/failed attempts/scope](verification/1.2.0/rc.7-construction-queue/README.md). Graphical/online checks remain unverified; unrelated successful suites/simulation were not repeated.

## 1.2.0-rc.6 — 2026-10-25 (Ethos / Karakter heading)

- Rename the kingdom screen heading to **Ethos** in English and **Karakter** in Turkish. Keep all five temperament names and the existing translation key/format argument.
- Build and packed translation checks passed; all200 production classes match RC.5. Only the two heading values and version metadata differ. No GameTest package was repeated for this text change; graphical label fit remains unverified. RC.5 timing defaults/configuration and previous evidence remain intact.

## 1.2.0-rc.5 — 2026-10-24 (natural capitals and decision timing)

- Set new natural-capital chance to10% and both natural/development-founded capital spacing defaults to1000 blocks. Joining/shared political evaluations now default to1 day. Halve other decision waits with rounding down: founding7→3, raid cooldown3→1, truce10→5, peace age12→6/idle6→3/long-war36→18 days.
- Halve NPC raid preparation6000→3000 ticks, order lifetime48000→24000 and queued-order checks100→50. NPC economic checks1200→600 ticks and attempt/project/village/route waits3/6/12/6→1/3/6/3 days. Retain all other probabilities, relation/level/reputation thresholds, personality weights, real payments/stock protections and actual cargo travel.
- Existing active TOML values and already persisted due dates/truces/order lifetimes are retained. A [partial gameplay settings list](releases/1.2.0-rc.5/serverconfig-changes.toml) supports updating existing installations without replacing unrelated configuration. Full [timing table and compatibility details](docs/1.2.0_RC5_TIMINGS.md).

- Focused paired GameTests logged exact All5/22/12/12/1/1 in each write/separate-JVM reopen, plus normal build and actual production-JAR save/stop/reopen. Generated normal config changed exactly the12 preset keys. An obsolete3-day assertion failed once, was corrected only in the fixture and passed in a fresh world; failure retained. [Exact evidence/scope](verification/1.2.0/rc.5-timings/README.md). Graphics/online remain unverified; unrelated successful suites were not repeated.

## 1.2.0-rc.4 — 2026-10-24 (narrative personality names)

- Name the kingdom's temperament in English and Turkish: Military → Warlike/Savaşçı, Religious → Traditionalist/Gelenekçi, Agricultural → Peaceful/Barışçıl, Artisan → Industrious/Üretken, Palace/General → Pragmatic/Pragmatik.
- Keep the existing capital-origin identities, policy weights and persisted data. The five displayed names in each language and version metadata are the only changed production payloads; all200 Java classes match RC.3. English/Turkish retain314 matching keys and equivalent indexed/implicit format arguments. Build passed; no new or repeated GameTest result is claimed for this text change.
- Rulership navigation and stock diagnostics remain available.

## 1.2.0-rc.3 — 2026-10-24 (rulership navigation)

- Reduce the top navigation to five main tabs. Open Construction and Shipping with two buttons inside Rulership; the Rulership tab or Esc returns from either page. Reopening starts at the parent page.
- Keep the royal forms intact, make rulership information scrollable, and retain the fixed claim/abdication controls and existing confirmation/authority checks. Add the English/Turkish return hint; retain RC.2 stock diagnostics.
- Gradle build passed. The focused existing GUI suite logged **All 7 required tests passed** in both write and separate-JVM reopen; the actual RC.3 production JAR also completed ordinary startup/save/stop/reopen without a test mod. Server/view/payment/cargo/domain payloads are byte-identical to RC.2. No unrelated successful suite was repeated.
- Graphical layout and online authentication remain unverified.

## 1.2.0-rc.2 — 2026-10-24 (stock diagnostic follow-up)

- Show actual and kept shipment stock, plus a product-hover breakdown of native target, construction, residents, configured minimum and Millénaire protection. Insufficient-stock messages show requested/sendable/kept amounts in English and Turkish.
- Add an original Norman storage regression with real stock, collection, separate-JVM reopen and exact cancellation/refund. Controlled floor diagnostics remain archived with the historical artifact.
- Focused shipment GUI passed18+18, existing GUI7+7/build; actual RC2 normal production-JAR startup/save/stop/reopen passed. Stock/payment/cargo/domain bytecode is unchanged; no reserve is bypassed or world format changed.
Graphical tooltip layout and online authentication remain unverified. See [investigation](docs/1.2.0_RC2_STOCK_DIAGNOSTICS.md).


## 1.2.0-rc.1 — 2026-10-24 (release candidate)

- Target the verified original Millénaire 9.0.3 with Minecraft 1.21.1, NeoForge 21.1.259 and Java 21; keep the dependency separate.
- Spend real capital coins through durable, bound native-container receipts. Preserve denomination change, tax debts, refunds and later legitimate inventory activity; quarantine uncertain/future evidence.
- Commission culturally eligible autonomous village construction. The original engine selects sites and its genuine NPC builders consume real materials; loaded physical block/entity persistence precedes completion acknowledgement. Add explicit cancellation and audited OP recovery.
- Ship protected real surplus between member villages for a distance/quantity fee and server-tick travel time. Preserve native project/household stocks, exact held cargo, full/unloaded destinations and governance retirement without restricting ordinary trade.
- Add Construction and Shipping to the existing kingdom screen with server-owned offers, replay protection, saved history/status and English/Turkish translations (seven tabs, protocol3).
- Derive five personalities from exact native capital village types. Add bounded, need-based NPC investments/logistics through shared paid services, actual reserves/share limits, persistent cooldowns, war-time military preference and existing eligible campaign weighting. Player rule excludes new NPC economic decisions.
- Preserve political format6 and original1.1.0/representative original1.1.1 serializer fields across restart; document strict new stores and unsupported full downgrade.
- Retain actual failed/passing process-crash evidence, original builder/material/block gates and400-day/four-JVM conservation/performance measurements. The final [technical report](docs/1.2.0_RELEASE_REPORT.md) records exact regression results and RC checksum.
- Graphical client layout and authenticated online login remain separately unverified in the manual checklist. This is a review candidate; no stable release, tag or merge is performed.

Türkçe: Gerçek para ile özerk inşaat siparişi ve korunan stoktan süreli sevkiyat, iki dilli arayüz ve başkent türüne bağlı NPC ekonomi kararları eklendi. Vergi modeli ve normal Millénaire ticareti korundu. Gerçek envanter, makbuz, yeniden açma ve özgün NPC inşaat kanıtları raporda bulunur; görsel/çevrimiçi kontroller ayrı ve henüz doğrulanmamıştır.

## 1.1.1 — 2026-10-22 (local maintenance build)

### Fixed

- Reject expired or withdrawn military orders before any Millénaire raid can start.
- Apply conquest raid tension using the original war parties even when the victory already transferred the village.
- Retire waiting military orders atomically when rulership changes, including immediate abdication/reclaim by the same player. Active battles continue normally.
- Release unresolved applications when a kingdom returns to NPC rule. Legacy orphan applications are released on the next daily step, rather than discarded during save loading.
- Resolve village targets and operator kingdom targets consistently by exact name or UUID. Ambiguous village names require a UUID; authority checks remain server-side.
- Build the JAR with the repository's MIT license metadata.

### Verification and maintenance

- Keep all 113 existing GameTests and add 12 maintenance tests covering authority transitions, stale orders, diplomacy, command permissions and old-save integrity.
- Fix the natural-capital test's assumption that the persistent income calendar always starts at day zero.
- Pass all seven suites: 125 tests in the write pass and 125 in separate-JVM restart passes, using the final 1.1.1 JAR.
- Keep save format 6, existing migrations, original UUIDs, real Millénaire integration and existing gameplay rules.
- Document confirmed findings, remaining risks and test limitations in [the maintenance report](TEST_RAPORU_1_1_1.md).

No stable version tag or GitHub Release has been published by this maintenance task.

## 1.1.0

The existing development-based NPC kingdom founding release is preserved. See [its original report](TEST_REPORT_1_1_0.md).
