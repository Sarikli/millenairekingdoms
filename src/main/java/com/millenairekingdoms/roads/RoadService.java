package com.millenairekingdoms.roads;

import com.millenairekingdoms.autonomy.ExpeditionPricingService;
import com.millenairekingdoms.economy.EconomyService;
import com.millenairekingdoms.economy.RoyalPaymentService;
import com.millenairekingdoms.economy.RoyalPrices;
import com.millenairekingdoms.economy.RoyalTreasurySnapshot;
import com.millenairekingdoms.economy.TreasuryService;
import com.millenairekingdoms.kingdom.KingdomSavedData;
import com.millenairekingdoms.kingdom.KingdomSavedData.Kingdom;
import com.millenairekingdoms.politics.PoliticsService;
import com.millenairekingdoms.roads.RoadPlanner.PlanResult;
import com.millenairekingdoms.roads.RoadSavedData.RoadSegment;
import com.millenairekingdoms.roads.RoadSavedData.Status;
import com.millenairekingdoms.util.KingdomException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import org.millenaire.building.BuildingInstance;
import org.millenaire.culture.ModCultures;
import org.millenaire.culture.VillageType;
import org.millenaire.village.Village;
import org.millenaire.village.VillageSavedData;

/**
 * Domain service for Royal Roads: ordering, server-side validation, stipend charging,
 * daily surplus-backed construction progress, NPC autonomy, and cancellation.
 */
public final class RoadService {
    public record PairPreview(UUID villageA, String nameA, UUID villageB, String nameB, int distanceBlocks,
            long stipendDeniers, int materialUnits, boolean blocked, String blockedReasonKey) {}

    private static final int MAX_NPC_ROUTE_PLANS_PER_KINGDOM_PER_DAY = 1;
    private static final int MAX_NPC_ROUTE_PLANS_PER_LEVEL_PER_DAY = 2;
    public static final long NPC_ROUTE_FAILURE_COOLDOWN_DAYS = 30L;
    public static final long NPC_TRANSIENT_FAILURE_COOLDOWN_DAYS = 3L;
    public static final long ARTISAN_EAGER_NET_DAILY = 4L;
    public static final long ARTISAN_NETWORK_NET_DAILY = 8L;
    public static final long ARTISAN_MIN_RESERVE = 16L;
    public static final long ARTISAN_RESUME_NET_DAILY = 2L;
    private static final long MAX_INACTIVE_TICK_GAP = 100L;

    private record VillagePair(UUID low, UUID high) {
        static VillagePair of(UUID a, UUID b) {
            return a.compareTo(b) <= 0 ? new VillagePair(a, b) : new VillagePair(b, a);
        }
    }

    private static final Map<ResourceKey<Level>, Map<VillagePair, Long>> NPC_PAIR_COOLDOWN_UNTIL_DAY =
            new ConcurrentHashMap<>();

    public static void clearRuntime() {
        NPC_PAIR_COOLDOWN_UNTIL_DAY.clear();
    }

    private RoadService() {}

    public static long upfrontStipend(int distanceBlocks, RoadConfig.Settings cfg) {
        return Math.max(0L,
                cfg.upfrontBaseDeniers() + (long) (Math.max(0, distanceBlocks) / 64) * cfg.upfrontDeniersPer64Blocks());
    }

    public static int estimatedMaterials(int totalBlocks, RoadConfig.Settings cfg) {
        return Math.max(1, (int) Math.ceil((double) Math.max(1, totalBlocks) / Math.max(1, cfg.blocksPerMaterial())));
    }

    public static boolean isArtisanKingdom(ServerLevel level, Kingdom k) {
        return level != null && k != null
                && com.millenairekingdoms.personality.KingdomPersonality.forCapital(level, k).category()
                        == com.millenairekingdoms.personality.KingdomPersonality.Category.ARTISAN;
    }

    /** Projected daily upkeep in deniers for a road segment of {@code totalBlocks} length. */
    public static long projectedRoadDailyUpkeep(int totalBlocks, RoadConfig.Settings cfg) {
        if (cfg == null || !cfg.enabled())
            return 0L;
        int excess = totalBlocks - cfg.upkeepFreeLengthBlocks();
        if (excess <= 0)
            return 0L;
        int step = Math.max(1, cfg.upkeepBlocksPerDenier());
        return (long) (excess + step - 1) / step;
    }

    /** Treasury reserve kept by an NPC kingdom before paying road stipends (halved for thriving Artisan realms). */
    public static long npcRoadReserve(ServerLevel level, KingdomSavedData data, Kingdom k) {
        long dailyIncome = EconomyService.dailyIncome(level, data, k.id());
        long base = RoyalPrices.npcReserve(dailyIncome);
        if (isArtisanKingdom(level, k) && dailyIncome >= ARTISAN_EAGER_NET_DAILY)
            return Math.max(ARTISAN_MIN_RESERVE, base / 2L);
        return base;
    }

    /** Daily upkeep in deniers for one completed road segment longer than {@code upkeepFreeLengthBlocks}. */
    public static long segmentDailyUpkeep(RoadSegment seg, RoadConfig.Settings cfg) {
        if (cfg == null || !cfg.enabled() || seg == null || !seg.isCompleted())
            return 0L;
        return projectedRoadDailyUpkeep(seg.totalBlocks(), cfg);
    }

    /** Total daily upkeep across all active completed friendly road segments owned by {@code kingdomId}. */
    public static long kingdomRoadDailyUpkeep(ServerLevel level, KingdomSavedData data, UUID kingdomId) {
        RoadConfig.Settings cfg = RoadConfig.current();
        if (level == null || data == null || kingdomId == null || !cfg.enabled())
            return 0L;
        long total = 0L;
        RoadSavedData roadData = RoadSavedData.get(level);
        for (RoadSegment seg : roadData.segmentsForKingdom(kingdomId)) {
            if (!seg.isCompleted())
                continue;
            if (!kingdomId.equals(data.owner(seg.villageA())) || !kingdomId.equals(data.owner(seg.villageB())))
                continue;
            total += segmentDailyUpkeep(seg, cfg);
        }
        return total;
    }

    /** Pauses or resumes upkeep on a completed road segment (physical road stays in world; bonuses toggle off/on). */
    public static RoadSegment setRoadMaintenancePaused(
            ServerLevel level, KingdomSavedData data, UUID kingdomId, UUID segmentId, boolean paused) {
        if (level == null || data == null || kingdomId == null || segmentId == null)
            throw new KingdomException("millenairekingdoms.road.error.not_found", "Road segment not found.");
        RoadSavedData roadData = RoadSavedData.get(level);
        RoadSegment seg = roadData.segment(segmentId);
        KingdomException.check(seg != null && kingdomId.equals(seg.kingdomId()),
                "millenairekingdoms.road.error.not_found", "Road segment does not belong to this kingdom.");
        if (paused) {
            KingdomException.check(seg.isCompleted(),
                    "millenairekingdoms.road.error.not_completed", "Only completed roads can pause maintenance.");
            seg.setStatus(Status.PAUSED_UPKEEP);
        } else {
            KingdomException.check(seg.isPausedUpkeep(),
                    "millenairekingdoms.road.error.not_paused", "This road is not paused for maintenance.");
            seg.setStatus(Status.COMPLETED);
        }
        seg.setUpdatedGameTime(level.getGameTime());
        roadData.setDirty();
        return seg;
    }

    /** Player-ruler entry point to pause or resume maintenance on a completed Royal Road segment. */
    public static RoadSegment togglePlayerRoadMaintenance(ServerPlayer player, UUID segmentId, boolean paused) {
        ServerLevel level = player.serverLevel();
        Kingdom k = PoliticsService.ruledKingdom(player);
        KingdomSavedData data = KingdomSavedData.get(level);
        if (!data.mayDecide(k.id(), player.getUUID())
                || PoliticsService.reputation(level, k, player.getUUID()) < PoliticsService.DECISION_REPUTATION) {
            throw new KingdomException(
                    "millenairekingdoms.road.error.authority", "Current rule and reputation are required.");
        }
        return setRoadMaintenancePaused(level, data, k.id(), segmentId, paused);
    }

    /** Orders a new Royal Road for a player ruler after validating authority, distance, oceans, and treasury. */
    public static RoadSegment orderPlayerRoad(ServerPlayer player, UUID villageAId, UUID villageBId) {
        ServerLevel level = player.serverLevel();
        RoadConfig.Settings cfg = RoadConfig.current();
        if (!cfg.enabled())
            throw new KingdomException("millenairekingdoms.road.error.disabled", "Royal roads are disabled.");
        Kingdom k = PoliticsService.ruledKingdom(player);
        KingdomSavedData data = KingdomSavedData.get(level);
        if (!data.mayDecide(k.id(), player.getUUID())
                || PoliticsService.reputation(level, k, player.getUUID()) < PoliticsService.DECISION_REPUTATION) {
            throw new KingdomException(
                    "millenairekingdoms.road.error.authority", "Current rule and reputation are required.");
        }
        return createRoad(level, player, data, k, villageAId, villageBId, cfg);
    }

    /** Orders a new Royal Road for an NPC-governed kingdom if treasury reserve permits it. */
    public static RoadSegment orderNpcRoad(ServerLevel level, UUID kingdomId, UUID villageAId, UUID villageBId) {
        RoadConfig.Settings cfg = RoadConfig.current();
        if (!cfg.enabled())
            return null;
        KingdomSavedData data = KingdomSavedData.get(level);
        Kingdom k = data.kingdom(kingdomId);
        if (k == null || !k.active() || k.fallen() || !data.mayDecide(kingdomId, null))
            return null;
        return createRoad(level, null, data, k, villageAId, villageBId, cfg);
    }

    private static RoadSegment createRoad(ServerLevel level, ServerPlayer player, KingdomSavedData data, Kingdom k,
            UUID villageAId, UUID villageBId, RoadConfig.Settings cfg) {
        if (villageAId == null || villageBId == null || villageAId.equals(villageBId))
            throw new KingdomException(
                    "millenairekingdoms.road.error.same_village", "Select two different member villages.");
        if (!areEndpointsValidForRoad(level, data, k.id(), villageAId, villageBId))
            throw new KingdomException(
                    "millenairekingdoms.road.error.not_members", "Both villages must belong to this kingdom.");
        if (com.millenairekingdoms.feudal.FeudalConfig.current().enabled()) {
            long debt = com.millenairekingdoms.feudal.FeudalSavedData.get(level).treasuryDebt(k.id());
            if (debt > 0L) {
                throw new KingdomException("millenairekingdoms.economy.in_debt",
                        "Treasury is in debt (%s); clear debt before ordering new roads.",
                        EconomyService.formatSigned(-debt));
            }
        }
        RoadSavedData roadData = RoadSavedData.get(level);
        if (roadData.activeSegment(k.id()) != null)
            throw new KingdomException(
                    "millenairekingdoms.road.error.active_exists", "This kingdom already has an active road project.");
        if (roadData.hasActiveOrCompletedLink(villageAId, villageBId))
            throw new KingdomException(
                    "millenairekingdoms.road.error.already_linked", "These two villages are already linked by road.");

        Village vA = PoliticsService.village(level, villageAId);
        Village vB = PoliticsService.village(level, villageBId);
        if (vA == null || vB == null)
            throw new KingdomException(
                    "millenairekingdoms.road.error.village_missing", "Both villages must exist in world records.");
        VillageType typeA = ModCultures.getVillageType(vA.getVillageTypeId());
        VillageType typeB = ModCultures.getVillageType(vB.getVillageTypeId());
        if (typeA == null || typeB == null || typeA.loneBuilding() || typeB.loneBuilding())
            throw new KingdomException(
                    "millenairekingdoms.road.error.lone_building", "Royal roads cannot connect lone buildings.");

        boolean useEndpointTypeRadius = RoadGateResolver.shouldUseEndpointTypeRadius(vA, vB);
        GateEndpoint epA = resolveGateEndpoint(level, vA, vB.getCenter(), useEndpointTypeRadius);
        GateEndpoint epB = resolveGateEndpoint(level, vB, epA.thresholdPos(), useEndpointTypeRadius);
        int directDist = (int) Math.round(RoyalPrices.horizontalDistance(epA.thresholdPos(), epB.thresholdPos()));
        if (directDist < 4) {
            throw new KingdomException("millenairekingdoms.road.error.invalid_route", "Unable to plan this road route.");
        }
        if (directDist > cfg.maxSegmentDistance()) {
            throw new KingdomException("millenairekingdoms.road.error.too_far",
                    "Selected villages exceed the maximum road distance (%s blocks).", cfg.maxSegmentDistance());
        }

        // Verify treasury availability and minimum straight-line stipend BEFORE running expensive terrain A* planning.
        long minStipend = upfrontStipend(directDist, cfg);
        boolean anyStipendConfigured = cfg.upfrontBaseDeniers() > 0 || cfg.upfrontDeniersPer64Blocks() > 0;
        long cachedSpendable = -1L;
        long cachedNpcReserve = 0L;
        if (minStipend > 0 || anyStipendConfigured) {
            if (player == null) {
                if (!TreasuryService.loaded(level, k)) {
                    throw new KingdomException("millenairekingdoms.road.error.treasury_unloaded",
                            "Capital treasury chest is unloaded; cannot pay road stipend (%s deniers).",
                            Math.max(0L, minStipend));
                }
                cachedSpendable = ExpeditionPricingService.spendableTreasury(level, data, k.id());
                cachedNpcReserve = npcRoadReserve(level, data, k);
                if (minStipend > 0 && !RoyalPrices.npcCanAfford(cachedSpendable, minStipend, cachedNpcReserve)) {
                    throw new KingdomException("millenairekingdoms.road.error.insufficient_funds",
                            "Capital treasury cannot cover the upfront road stipend (%s deniers).", minStipend);
                }
            } else if (minStipend > 0) {
                if (!TreasuryService.loaded(level, k))
                    throw new KingdomException("millenairekingdoms.road.error.treasury_unloaded",
                            "Capital treasury chest is unloaded; cannot pay road stipend (%s deniers).", minStipend);
                try {
                    cachedSpendable = RoyalTreasurySnapshot.forPlayer(player).spendableValue();
                } catch (RuntimeException unavailable) {
                    throw new KingdomException("millenairekingdoms.road.error.payment_failed_reason",
                            "Could not pay upfront road stipend (%s deniers): %s.",
                            minStipend, unavailable.getMessage());
                }
                if (cachedSpendable < minStipend) {
                    throw new KingdomException("millenairekingdoms.road.error.insufficient_funds",
                            "Capital treasury cannot cover the upfront road stipend (%s deniers).", minStipend);
                }
            }
        }

        VillageFootprint corridor = RoadGateResolver.corridorFootprint(
                level, vA, vB, epA, epB, useEndpointTypeRadius);
        RoadPlanner.ExistingRoadQuery existingRoads = RoadPlanner.ExistingRoadIndex.fromSegments(
                roadData.allSegments(), epA.thresholdPos(), epB.thresholdPos());
        PlanResult plan = RoadPlanner.planWithFlushApproaches(level, epA.thresholdPos(), epA.approachPos(),
                epB.approachPos(), epB.thresholdPos(), cfg, corridor::contains, existingRoads);
        if (!plan.ok()) {
            if ("OVER_DISTANCE".equals(plan.failureReason())) {
                throw new KingdomException("millenairekingdoms.road.error.too_far",
                        "Selected villages exceed the maximum road distance (%s blocks).", cfg.maxSegmentDistance());
            }
            if ("WIDE_OCEAN".equals(plan.failureReason()) || "OCEAN_SEPARATED".equals(plan.failureReason())) {
                throw new KingdomException("millenairekingdoms.road.error.wide_ocean",
                        "Cannot build road: villages are separated by open ocean.");
            }
            throw new KingdomException("millenairekingdoms.road.error.invalid_route", "Unable to plan this road route.");
        }

        if (player == null && k.id().equals(data.owner(villageAId)) && k.id().equals(data.owner(villageBId))) {
            long projectedUpkeep = projectedRoadDailyUpkeep(plan.totalBlocks(), cfg);
            if (projectedUpkeep > 0L) {
                long netDaily = EconomyService.dailyBudget(level, data, k.id()).netDaily();
                if (projectedUpkeep > netDaily) {
                    throw new KingdomException("millenairekingdoms.road.error.insufficient_funds",
                            "Projected road upkeep (%s/day) exceeds daily net budget.", projectedUpkeep);
                }
            }
        }

        long stipend = upfrontStipend(plan.totalBlocks(), cfg);
        if (stipend > 0) {
            if (player == null) {
                long spendable = cachedSpendable >= 0
                        ? cachedSpendable
                        : ExpeditionPricingService.spendableTreasury(level, data, k.id());
                long reserve = cachedNpcReserve > 0
                        ? cachedNpcReserve
                        : npcRoadReserve(level, data, k);
                if (!RoyalPrices.npcCanAfford(spendable, stipend, reserve)) {
                    throw new KingdomException("millenairekingdoms.road.error.insufficient_funds",
                            "Capital treasury cannot cover the upfront road stipend (%s deniers).", stipend);
                }
            } else {
                if (!TreasuryService.loaded(level, k))
                    throw new KingdomException("millenairekingdoms.road.error.treasury_unloaded",
                            "Capital treasury chest is unloaded; cannot pay road stipend (%s deniers).", stipend);
                long spendable = cachedSpendable;
                if (spendable < 0) {
                    try {
                        spendable = RoyalTreasurySnapshot.forPlayer(player).spendableValue();
                    } catch (RuntimeException unavailable) {
                        // Not necessarily unloaded: show the real reason.
                        throw new KingdomException("millenairekingdoms.road.error.payment_failed_reason",
                                "Could not pay upfront road stipend (%s deniers): %s.",
                                stipend, unavailable.getMessage());
                    }
                }
                if (spendable < stipend) {
                    throw new KingdomException("millenairekingdoms.road.error.insufficient_funds",
                            "Capital treasury cannot cover the upfront road stipend (%s deniers).", stipend);
                }
            }
        }

        UUID roadId = UUID.randomUUID();
        if (stipend > 0) {
            var payments = new RoyalPaymentService(level);
            try {
                if (player != null) {
                    payments.payPlayer(
                            player, roadId, RoyalPaymentService.Purpose.ADMINISTRATIVE, roadId, stipend);
                    payments.commitPlayer(player, roadId);
                } else {
                    payments.payNpc(
                            k.id(), roadId, RoyalPaymentService.Purpose.ADMINISTRATIVE, roadId, stipend);
                    payments.commitNpc(k.id(), roadId);
                }
            } catch (RuntimeException failed) {
                // Show why (e.g. no room for change in the treasury chests) instead of a bare failure.
                throw new KingdomException("millenairekingdoms.road.error.payment_failed_reason",
                        "Could not pay upfront road stipend (%s deniers): %s.", stipend, failed.getMessage());
            }
        }

        String cultureId = vA.getCultureId() != null ? vA.getCultureId().toString() : "";
        String villageTypeId = vA.getVillageTypeId() != null ? vA.getVillageTypeId().toString() : "";
        RoadSegment seg = new RoadSegment(roadId, k.id(), villageAId, villageBId, cultureId, villageTypeId,
                plan.waypoints(), plan.waypoints().size(), 0, Status.BUILDING, stipend, data.day(), level.getGameTime());
        roadData.addSegment(seg);
        if (RoadPlacer.realizeAvailableSteps(level, seg) > 0) {
            roadData.setDirty();
        }
        return seg;
    }

    /** Cancels the player's kingdom active road project without deleting already-placed road blocks. */
    public static RoadSegment cancelPlayerRoad(ServerPlayer player) {
        ServerLevel level = player.serverLevel();
        Kingdom k = PoliticsService.ruledKingdom(player);
        KingdomSavedData data = KingdomSavedData.get(level);
        if (!data.mayDecide(k.id(), player.getUUID())
                || PoliticsService.reputation(level, k, player.getUUID()) < PoliticsService.DECISION_REPUTATION) {
            throw new KingdomException(
                    "millenairekingdoms.road.error.authority", "Current rule and reputation are required.");
        }
        return cancelActiveRoad(level, k.id());
    }

    public static RoadSegment cancelActiveRoad(ServerLevel level, UUID kingdomId) {
        RoadSavedData roadData = RoadSavedData.get(level);
        RoadSegment active = roadData.activeSegment(kingdomId);
        if (active == null)
            throw new KingdomException(
                    "millenairekingdoms.road.error.no_active", "This kingdom has no active road project.");
        active.setStatus(Status.CANCELLED);
        active.setUpdatedGameTime(level.getGameTime());
        roadData.setDirty();
        RoadRuntime.despawnWorkerForSegment(level, active.id());
        return active;
    }

    /** Runs once per kingdom day inside {@link com.millenairekingdoms.politics.KingdomDay}. */
    public static void dailyStep(ServerLevel level, KingdomSavedData kingdomData, long day) {
        RoadConfig.Settings cfg = RoadConfig.current();
        if (!cfg.enabled())
            return;
        RoadSavedData roadData = RoadSavedData.get(level);
        if (roadData.lastProcessedDay() >= day)
            return;
        roadData.setLastProcessedDay(day);

        // 1. Advance every active road project on bounded daily quota using surplus materials.
        for (RoadSegment seg : roadData.activeSegments()) {
            advanceSegmentDaily(level, kingdomData, roadData, seg, cfg);
        }

        // 2. NPC Kingdom Autonomy: prioritize Artisan kingdoms, then higher daily income.
        int plansRemaining = MAX_NPC_ROUTE_PLANS_PER_LEVEL_PER_DAY;
        List<Kingdom> eligibleNpc = new ArrayList<>();
        for (Kingdom k : kingdomData.kingdoms()) {
            if (!k.active() || k.fallen() || !kingdomData.npcGoverned(k.id()))
                continue;
            if (roadData.activeSegment(k.id()) != null)
                continue;
            eligibleNpc.add(k);
        }
        eligibleNpc.sort(Comparator
                .comparing((Kingdom k) -> !isArtisanKingdom(level, k))
                .thenComparing(Comparator.comparingLong(
                        (Kingdom k) -> EconomyService.dailyIncome(level, kingdomData, k.id())).reversed())
                .thenComparing(k -> k.id().toString()));
        for (Kingdom k : eligibleNpc) {
            if (plansRemaining <= 0)
                break;
            plansRemaining -= tryStartNpcRoad(level, kingdomData, roadData, k, cfg, day);
        }
    }

    private static void advanceSegmentDaily(ServerLevel level, KingdomSavedData kingdomData, RoadSavedData roadData,
            RoadSegment seg, RoadConfig.Settings cfg) {
        Kingdom k = kingdomData.kingdom(seg.kingdomId());
        if (k == null || !k.active() || k.fallen()
                || !areEndpointsValidForRoad(level, kingdomData, seg.kingdomId(), seg.villageA(), seg.villageB())) {
            seg.setStatus(Status.CANCELLED);
            seg.setUpdatedGameTime(level.getGameTime());
            roadData.setDirty();
            RoadRuntime.despawnWorkerForSegment(level, seg.id());
            return;
        }
        if (seg.isAllStepsConstructed()) {
            seg.setCompletedBlocks(seg.totalBlocks());
            seg.setStatus(Status.COMPLETED);
            seg.setUpdatedGameTime(level.getGameTime());
            roadData.setDirty();
            RoadPlacer.realizeAvailableSteps(level, seg);
            RoadRuntime.onSegmentCompletedOrPaused(level, seg);
            return;
        }

        // While a player watches the live worker, the day's quota/materials become the worker's step budget
        // instead of an instant jump, so watching never builds faster or cheaper than the background path.
        boolean workerWatched = RoadRuntime.shouldSuspendBackgroundProgress(level, seg, cfg);

        int blocksPerMat = Math.max(1, cfg.blocksPerMaterial());
        int dailyQuota = Math.max(1, cfg.dailyProgressBlocks());
        int remaining = Math.max(1, seg.totalBlocks() - seg.completedBlocks());
        int desired = Math.min(dailyQuota, remaining);
        int neededUnits = Math.max(1, (int) Math.ceil((double) desired / blocksPerMat));

        boolean bothEndpointsLoaded = RoadMaterialStock.areBothEndpointsLoaded(level, seg.villageA(), seg.villageB());
        int stepBlocks;
        if (!bothEndpointsLoaded) {
            // When one or both endpoint villages are inactive/unloaded, progress advances automatically on schedule.
            stepBlocks = desired;
        } else {
            int consumed = RoadMaterialStock.consumeSurplus(level, seg.villageA(), seg.villageB(), neededUnits);
            if (consumed <= 0) {
                if (workerWatched)
                    return; // The worker keeps spending what is left of its budget; nothing new today.
                if (seg.status() != Status.PAUSED_MATERIALS) {
                    seg.setStatus(Status.PAUSED_MATERIALS);
                    seg.setUpdatedGameTime(level.getGameTime());
                    roadData.setDirty();
                    RoadRuntime.onSegmentCompletedOrPaused(level, seg);
                }
                return;
            }
            stepBlocks = Math.min(desired, consumed * blocksPerMat);
        }

        if (workerWatched) {
            int remainingSteps = Math.max(0, seg.steps().size() - 1 - seg.constructedStepIndex());
            seg.setWorkerCredit(Math.min(remainingSteps, seg.workerCredit() + stepBlocks));
            seg.setUpdatedGameTime(level.getGameTime());
            roadData.setDirty();
            return;
        }
        // A worker budget left over from a watched period is already paid for: build it now in the background.
        stepBlocks += seg.workerCredit();
        seg.setWorkerCredit(0);

        int oldCompleted = seg.completedBlocks();
        int newCompleted = Math.min(seg.totalBlocks(), oldCompleted + stepBlocks);
        seg.setCompletedBlocks(newCompleted);
        seg.setUpdatedGameTime(level.getGameTime());
        if (seg.isAllStepsConstructed()) {
            seg.setStatus(Status.COMPLETED);
            RoadRuntime.onSegmentCompletedOrPaused(level, seg);
        } else {
            seg.setStatus(Status.BUILDING);
        }
        roadData.setDirty();
        RoadPlacer.realizeAvailableSteps(level, seg);
    }

    /**
     * Advances active road orders on an automatic completion timer whenever one or both endpoint villages are
     * inactive/unloaded, completing the road once the configured duration elapses.
     */
    public static void tickInactiveSegments(ServerLevel level) {
        RoadConfig.Settings cfg = RoadConfig.current();
        if (!cfg.enabled())
            return;
        RoadSavedData roadData = RoadSavedData.get(level);
        List<RoadSegment> active = roadData.activeSegments();
        if (active.isEmpty())
            return;
        KingdomSavedData kingdomData = KingdomSavedData.get(level);
        long now = level.getGameTime();
        long duration = Math.max(1L, cfg.inactiveCompletionTicks());
        for (RoadSegment seg : active) {
            Kingdom k = kingdomData.kingdom(seg.kingdomId());
            if (k == null || !k.active() || k.fallen()
                    || !areEndpointsValidForRoad(level, kingdomData, seg.kingdomId(), seg.villageA(), seg.villageB())) {
                seg.setStatus(Status.CANCELLED);
                seg.setUpdatedGameTime(now);
                roadData.setDirty();
                RoadRuntime.despawnWorkerForSegment(level, seg.id());
                continue;
            }
            if (RoadRuntime.shouldSuspendBackgroundProgress(level, seg, cfg)) {
                seg.setUpdatedGameTime(now);
                continue;
            }
            if (RoadMaterialStock.areBothEndpointsLoaded(level, seg.villageA(), seg.villageB())) {
                // Restart the inactive timer from now; otherwise a road that stayed loaded for days would
                // complete in one jump the moment its villages unload.
                seg.setUpdatedGameTime(now);
                continue;
            }
            // This runs every 20 ticks, so a larger gap only means a stale timestamp (e.g. read back from the save
            // after a restart). Never turn such a gap into an instant completion.
            long elapsed = Math.min(MAX_INACTIVE_TICK_GAP, Math.max(0L, now - seg.updatedGameTime()));
            if (elapsed <= 0L)
                continue;
            int addBlocks = elapsed >= duration
                    ? seg.totalBlocks()
                    : (int) Math.max(1L, (elapsed * seg.totalBlocks()) / duration);
            int oldCompleted = seg.completedBlocks();
            int newCompleted = Math.min(seg.totalBlocks(), oldCompleted + addBlocks);
            Status nextStatus = newCompleted >= seg.totalBlocks() ? Status.COMPLETED : Status.BUILDING;
            if (newCompleted != oldCompleted || seg.status() != nextStatus) {
                seg.setCompletedBlocks(newCompleted);
                seg.setStatus(nextStatus);
                seg.setUpdatedGameTime(now);
                roadData.setDirty();
                if (nextStatus == Status.COMPLETED) {
                    RoadRuntime.onSegmentCompletedOrPaused(level, seg);
                }
                if (newCompleted > oldCompleted) {
                    RoadPlacer.realizeAvailableSteps(level, seg);
                }
            }
        }
    }

    private static boolean areEndpointsValidForRoad(ServerLevel level, KingdomSavedData data, UUID builderKingdomId,
            UUID villageA, UUID villageB) {
        UUID ownerA = data.owner(villageA);
        UUID ownerB = data.owner(villageB);
        if (ownerA == null || ownerB == null)
            return false;
        if (builderKingdomId.equals(ownerA) && builderKingdomId.equals(ownerB))
            return true;
        if (!builderKingdomId.equals(ownerA) && !builderKingdomId.equals(ownerB))
            return false;
        if (!com.millenairekingdoms.feudal.FeudalConfig.current().enabled())
            return false;
        UUID other = builderKingdomId.equals(ownerA) ? ownerB : ownerA;
        return com.millenairekingdoms.feudal.VassalService.areFeudallyLinked(
                data, com.millenairekingdoms.feudal.FeudalSavedData.get(level), builderKingdomId, other);
    }

    private static int tryStartNpcRoad(ServerLevel level, KingdomSavedData kingdomData, RoadSavedData roadData,
            Kingdom k, RoadConfig.Settings cfg, long day) {
        Set<UUID> members = kingdomData.members(k.id());
        boolean artisan = isArtisanKingdom(level, k);
        boolean feudalOn = com.millenairekingdoms.feudal.FeudalConfig.current().enabled();
        var feudalData = feudalOn ? com.millenairekingdoms.feudal.FeudalSavedData.get(level) : null;
        boolean hasFeudalPartner = false;
        if (artisan && feudalData != null) {
            hasFeudalPartner = !feudalData.vassalsOf(k.id()).isEmpty()
                    || com.millenairekingdoms.feudal.VassalService.activeContract(kingdomData, feudalData, k.id()) != null;
        }
        if (members.size() < 2 && !hasFeudalPartner)
            return 0;
        long netDaily;
        if (feudalData != null) {
            if (feudalData.treasuryDebt(k.id()) > 0L)
                return 0;
            netDaily = EconomyService.dailyBudget(level, kingdomData, feudalData, k.id()).netDaily();
            if (netDaily < 0L)
                return 0;
        } else {
            netDaily = EconomyService.dailyIncome(level, kingdomData, k.id());
        }

        // Check loaded capital treasury and reserve BEFORE scanning village gates or invoking A* route planning.
        boolean stipendEnabled = cfg.upfrontBaseDeniers() > 0 || cfg.upfrontDeniersPer64Blocks() > 0;
        long spendable = Long.MAX_VALUE;
        long reserve = 0L;
        if (stipendEnabled) {
            if (!TreasuryService.loaded(level, k))
                return 0;
            spendable = ExpeditionPricingService.spendableTreasury(level, kingdomData, k.id());
            if (spendable < 0)
                return 0;
            reserve = npcRoadReserve(level, kingdomData, k);
            long minPossible = upfrontStipend(4, cfg);
            if (minPossible > 0 && !RoyalPrices.npcCanAfford(spendable, minPossible, reserve))
                return 0;
        }

        Map<VillagePair, Long> cooldowns =
                NPC_PAIR_COOLDOWN_UNTIL_DAY.computeIfAbsent(level.dimension(), d -> new ConcurrentHashMap<>());
        cooldowns.entrySet().removeIf(e -> e.getValue() <= day);

        Set<UUID> connected = roadData.connectedToCapital(kingdomData, k.id());
        Set<UUID> anchors = connected.isEmpty() ? Set.of(k.capital()) : connected;

        record Candidate(UUID anchor, UUID unconnected, int dist) {}
        List<Candidate> candidates = new ArrayList<>();
        for (UUID m : members) {
            if (anchors.contains(m))
                continue;
            Village mv = PoliticsService.village(level, m);
            if (mv == null)
                continue;
            VillageType mType = ModCultures.getVillageType(mv.getVillageTypeId());
            if (mType == null || mType.loneBuilding())
                continue;
            for (UUID a : anchors) {
                if (roadData.hasActiveOrCompletedLink(a, m))
                    continue;
                if (cooldowns.getOrDefault(VillagePair.of(a, m), -1L) > day)
                    continue;
                Village av = PoliticsService.village(level, a);
                if (av == null)
                    continue;
                VillageType aType = ModCultures.getVillageType(av.getVillageTypeId());
                if (aType == null || aType.loneBuilding())
                    continue;
                BlockPos start = borderPostOrCenter(av, mv.getCenter());
                BlockPos end = borderPostOrCenter(mv, start);
                int dist = (int) Math.round(RoyalPrices.horizontalDistance(start, end));
                if (dist > cfg.maxSegmentDistance() || dist < 4)
                    continue;
                long estUpkeep = projectedRoadDailyUpkeep(dist, cfg);
                if (estUpkeep > 0L && estUpkeep > netDaily)
                    continue;
                long minStipend = upfrontStipend(dist, cfg);
                if (stipendEnabled && minStipend > 0 && !RoyalPrices.npcCanAfford(spendable, minStipend, reserve))
                    continue;
                candidates.add(new Candidate(a, m, dist));
            }
        }
        // Artisan road obsession: once all members connect to capital, wealthy realms build extra trade & feudal links.
        if (candidates.isEmpty() && artisan && netDaily >= ARTISAN_NETWORK_NET_DAILY) {
            long sameRealmLinks = roadData.segmentsForKingdom(k.id()).stream()
                    .filter(seg -> (seg.isActive() || seg.isCompleted() || seg.isPausedUpkeep())
                            && k.id().equals(kingdomData.owner(seg.villageA()))
                            && k.id().equals(kingdomData.owner(seg.villageB())))
                    .count();
            int maxLinks = Math.max(0, members.size() * 2 - 2);
            if (members.size() >= 2 && sameRealmLinks < maxLinks) {
                List<UUID> memberList = new ArrayList<>(members);
                memberList.sort(Comparator.naturalOrder());
                for (int i = 0; i < memberList.size(); i++) {
                    UUID v1Id = memberList.get(i);
                    Village v1 = PoliticsService.village(level, v1Id);
                    if (v1 == null)
                        continue;
                    VillageType t1 = ModCultures.getVillageType(v1.getVillageTypeId());
                    if (t1 == null || t1.loneBuilding())
                        continue;
                    for (int j = i + 1; j < memberList.size(); j++) {
                        UUID v2Id = memberList.get(j);
                        if (roadData.hasActiveOrCompletedLink(v1Id, v2Id))
                            continue;
                        if (cooldowns.getOrDefault(VillagePair.of(v1Id, v2Id), -1L) > day)
                            continue;
                        Village v2 = PoliticsService.village(level, v2Id);
                        if (v2 == null)
                            continue;
                        VillageType t2 = ModCultures.getVillageType(v2.getVillageTypeId());
                        if (t2 == null || t2.loneBuilding())
                            continue;
                        BlockPos start = borderPostOrCenter(v1, v2.getCenter());
                        BlockPos end = borderPostOrCenter(v2, start);
                        int dist = (int) Math.round(RoyalPrices.horizontalDistance(start, end));
                        if (dist > cfg.maxSegmentDistance() || dist < 4)
                            continue;
                        long estUpkeep = projectedRoadDailyUpkeep(dist, cfg);
                        if (estUpkeep > 0L && estUpkeep > netDaily)
                            continue;
                        long minStipend = upfrontStipend(dist, cfg);
                        if (stipendEnabled && minStipend > 0
                                && !RoyalPrices.npcCanAfford(spendable, minStipend, reserve))
                            continue;
                        candidates.add(new Candidate(v1Id, v2Id, dist));
                    }
                }
            }
            if (feudalData != null) {
                List<UUID> partnerCaps = new ArrayList<>();
                for (var vc : feudalData.vassalsOf(k.id())) {
                    Kingdom vassal = kingdomData.kingdom(vc.vassalKingdomId());
                    if (vassal != null && vassal.active() && !vassal.fallen())
                        partnerCaps.add(vassal.capital());
                }
                var myContract = com.millenairekingdoms.feudal.VassalService.activeContract(
                        kingdomData, feudalData, k.id());
                if (myContract != null) {
                    Kingdom suz = kingdomData.kingdom(myContract.suzerainKingdomId());
                    if (suz != null && suz.active() && !suz.fallen())
                        partnerCaps.add(suz.capital());
                }
                for (UUID partnerCapId : partnerCaps) {
                    Village pv = PoliticsService.village(level, partnerCapId);
                    if (pv == null)
                        continue;
                    VillageType pType = ModCultures.getVillageType(pv.getVillageTypeId());
                    if (pType == null || pType.loneBuilding())
                        continue;
                    for (UUID mId : members) {
                        if (!areEndpointsValidForRoad(level, kingdomData, k.id(), mId, partnerCapId))
                            continue;
                        if (roadData.hasActiveOrCompletedLink(mId, partnerCapId))
                            continue;
                        if (cooldowns.getOrDefault(VillagePair.of(mId, partnerCapId), -1L) > day)
                            continue;
                        Village mv = PoliticsService.village(level, mId);
                        if (mv == null)
                            continue;
                        VillageType mType = ModCultures.getVillageType(mv.getVillageTypeId());
                        if (mType == null || mType.loneBuilding())
                            continue;
                        BlockPos start = borderPostOrCenter(mv, pv.getCenter());
                        BlockPos end = borderPostOrCenter(pv, start);
                        int dist = (int) Math.round(RoyalPrices.horizontalDistance(start, end));
                        if (dist > cfg.maxSegmentDistance() || dist < 4)
                            continue;
                        long minStipend = upfrontStipend(dist, cfg);
                        if (stipendEnabled && minStipend > 0
                                && !RoyalPrices.npcCanAfford(spendable, minStipend, reserve))
                            continue;
                        candidates.add(new Candidate(mId, partnerCapId, dist));
                    }
                }
            }
        }
        if (candidates.isEmpty())
            return 0;
        candidates.sort(Comparator.comparingInt(Candidate::dist)
                                .thenComparing(Candidate::unconnected)
                                .thenComparing(Candidate::anchor));

        // Route planning runs on the server thread; bound actual A* plans per kingdom per day and cache failures.
        int planned = 0;
        for (Candidate c : candidates) {
            if (planned >= MAX_NPC_ROUTE_PLANS_PER_KINGDOM_PER_DAY)
                break;
            planned++;
            try {
                if (orderNpcRoad(level, k.id(), c.anchor(), c.unconnected()) != null)
                    return planned;
            } catch (KingdomException refused) {
                String key = refused.key();
                boolean routeBlocked = key != null
                        && (key.endsWith(".wide_ocean") || key.endsWith(".too_far")
                                || key.endsWith(".invalid_route") || key.endsWith(".lone_building"));
                long pauseDays = routeBlocked ? NPC_ROUTE_FAILURE_COOLDOWN_DAYS : NPC_TRANSIENT_FAILURE_COOLDOWN_DAYS;
                cooldowns.put(VillagePair.of(c.anchor(), c.unconnected()), day + pauseDays);
            } catch (RuntimeException ignored) {
                cooldowns.put(VillagePair.of(c.anchor(), c.unconnected()), day + NPC_TRANSIENT_FAILURE_COOLDOWN_DAYS);
            }
        }
        return planned;
    }

    /** Returns eligible / visible village pairs for the kingdom screen without loading unloaded chunks. */
    public static List<PairPreview> previewPairs(ServerLevel level, KingdomSavedData kingdomData, UUID kingdomId) {
        RoadConfig.Settings cfg = RoadConfig.current();
        RoadSavedData roadData = RoadSavedData.get(level);
        List<UUID> members = List.copyOf(kingdomData.members(kingdomId));
        List<PairPreview> out = new ArrayList<>();
        for (int i = 0; i < members.size(); i++) {
            UUID idA = members.get(i);
            Village vA = PoliticsService.village(level, idA);
            if (vA == null)
                continue;
            for (int j = i + 1; j < members.size(); j++) {
                UUID idB = members.get(j);
                Village vB = PoliticsService.village(level, idB);
                if (vB == null)
                    continue;
                if (roadData.hasActiveOrCompletedLink(idA, idB))
                    continue;
                BlockPos start = borderPostOrCenter(vA, vB.getCenter());
                BlockPos end = borderPostOrCenter(vB, start);
                int dist = (int) Math.round(RoyalPrices.horizontalDistance(start, end));
                long stipend = upfrontStipend(dist, cfg);
                int materials = estimatedMaterials(dist, cfg);
                boolean blocked = false;
                String reason = "";
                if (dist > cfg.maxSegmentDistance()) {
                    blocked = true;
                    reason = "millenairekingdoms.gui.roads.reason.too_far";
                }
                out.add(new PairPreview(idA, PoliticsService.name(vA), idB, PoliticsService.name(vB), dist, stipend,
                        materials, blocked, reason));
            }
        }
        out.sort(Comparator.comparingInt(PairPreview::distanceBlocks)
                         .thenComparing(PairPreview::nameA)
                         .thenComparing(PairPreview::nameB));
        return out;
    }

    public record GateEndpoint(BlockPos thresholdPos, BlockPos approachPos) {}

    public static BlockPos borderPostOrCenter(Village village, BlockPos toward) {
        return resolveGateEndpoint(village, toward).thresholdPos();
    }

    public static GateEndpoint resolveGateEndpoint(Village village, BlockPos toward) {
        return resolveGateEndpoint(null, village, toward);
    }

    public static GateEndpoint resolveGateEndpoint(ServerLevel level, Village village, BlockPos toward) {
        return resolveGateEndpoint(level, village, toward, RoadGateResolver.shouldUseSingleTypeRadius(village, toward));
    }

    public static GateEndpoint resolveGateEndpoint(
            ServerLevel level, Village village, BlockPos toward, boolean includeTypeRadius) {
        return RoadGateResolver.resolveGateEndpoint(level, village, toward, includeTypeRadius);
    }

    public static boolean isGateOrBorderPost(BuildingInstance b) {
        return RoadGateResolver.isGateOrBorderPost(b);
    }

    public static ResourceLocation parseOrNull(String raw) {
        return raw == null || raw.isBlank() ? null : ResourceLocation.tryParse(raw);
    }
}
