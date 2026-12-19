package com.millenairekingdoms.test;

import com.millenairekingdoms.atlas.AtlasConfig;
import com.millenairekingdoms.atlas.AtlasViews;
import com.millenairekingdoms.economy.EconomyService;
import com.millenairekingdoms.feudal.AuthorityService;
import com.millenairekingdoms.feudal.FeudalConfig;
import com.millenairekingdoms.feudal.FeudalSavedData;
import com.millenairekingdoms.feudal.FeudalSavedData.CrownClaim;
import com.millenairekingdoms.feudal.FeudalSavedData.DefensivePact;
import com.millenairekingdoms.feudal.FeudalDiplomacyService;
import com.millenairekingdoms.feudal.FeudalSavedData.DiplomaticProposal;
import com.millenairekingdoms.feudal.FeudalSavedData.Fief;
import com.millenairekingdoms.feudal.FeudalSavedData.PeaceProposal;
import com.millenairekingdoms.feudal.FeudalSavedData.PeaceTermKind;
import com.millenairekingdoms.feudal.FeudalSavedData.ProposalKind;
import com.millenairekingdoms.feudal.FeudalSavedData.ReparationObligation;
import com.millenairekingdoms.feudal.FeudalSavedData.TributeShipment;
import com.millenairekingdoms.feudal.FeudalSavedData.TributeStatus;
import com.millenairekingdoms.feudal.FeudalSavedData.VassalContract;
import com.millenairekingdoms.feudal.FeudalSavedData.VillageLoyaltyState;
import net.minecraft.util.RandomSource;
import com.millenairekingdoms.feudal.FiefService;
import com.millenairekingdoms.feudal.LoyaltyService;
import com.millenairekingdoms.feudal.SecessionService;
import com.millenairekingdoms.feudal.VassalService;
import com.millenairekingdoms.march.MarchRuntime;
import com.millenairekingdoms.march.MarchSavedData;
import com.millenairekingdoms.march.MarchService;
import com.millenairekingdoms.roads.RoadRouteSolver;
import java.util.ArrayList;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.animal.horse.Mule;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.phys.AABB;
import com.millenairekingdoms.history.ChronicleNarrator;
import com.millenairekingdoms.history.HistoryEvent;
import com.millenairekingdoms.history.HistoryFiles;
import com.millenairekingdoms.history.HistoryHooks;
import com.millenairekingdoms.history.HistoryStore;
import com.millenairekingdoms.kingdom.KingdomSavedData;
import com.millenairekingdoms.kingdom.KingdomSavedData.Pair;
import com.millenairekingdoms.kingdom.KingdomSavedData.War;
import com.millenairekingdoms.network.ChronicleRequestPayload;
import com.millenairekingdoms.politics.KingdomDay;
import com.millenairekingdoms.politics.PoliticsService;
import java.util.Optional;
import com.millenairekingdoms.roads.RoadSavedData;
import com.millenairekingdoms.roads.RoadSavedData.RoadSegment;
import com.millenairekingdoms.roads.RoadSavedData.Status;
import com.millenairekingdoms.roads.RoadSavedData.Waypoint;
import com.millenairekingdoms.util.KingdomException;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import org.millenaire.building.BuildingId;
import org.millenaire.building.BuildingInstance;
import org.millenaire.culture.ModCultures;
import org.millenaire.item.ModItems;
import org.millenaire.village.Village;
import org.millenaire.village.VillageId;
import org.millenaire.village.VillageSavedData;

/**
 * Paired-JVM verification suite ({@code verifyFeudal}) for 1.3.0 Phase 1: chunk-free distance/road authority,
 * tax efficiency scaling, transparent daily loyalty, cultural integration, tax relief, unrest/defeat penalties,
 * fief seat resolution, and cross-JVM persistence of {@code data/millenairekingdoms_feudal.dat}.
 */
@PrefixGameTestTemplate(false)
public final class FeudalGameTests {
    private static final String NS = "millenairekingdoms_feudal_tests";
    private static final AtomicInteger NEXT = new AtomicInteger();

    private FeudalGameTests() {}

    @GameTest(templateNamespace = NS, template = "empty", timeoutTicks = 200)
    public static void distanceAndRoadConnectivityDriveAuthorityAndTaxEfficiency(GameTestHelper h) {
        ServerLevel level = h.getLevel();
        BlockPos base = nextOrigin(false);
        Village capital = village(level, "millenaire:norman", "Feudal Capital", base, 4, true);
        Village near = village(level, "millenaire:norman", "Near Norman", base.offset(120, 0, 0), 4, false);
        Village frontier = village(level, "millenaire:norman", "Frontier Norman", base.offset(850, 0, 0), 4, false);
        RoadSegment road = null;
        try {
            KingdomSavedData data = new KingdomSavedData();
            FeudalSavedData feudal = new FeudalSavedData();
            FeudalConfig.Settings cfg = FeudalConfig.current();
            var k = data.create("Auth " + UUID.randomUUID(), capital.getId().uuid());
            data.attach(k.id(), near.getId().uuid());
            data.attach(k.id(), frontier.getId().uuid());

            double nearAuth = AuthorityService.authority(
                    level, data, feudal, k.id(), near.getId().uuid(), cfg);
            double frontierAuthNoRoad = AuthorityService.authority(
                    level, data, feudal, k.id(), frontier.getId().uuid(), cfg);
            h.assertTrue(Math.abs(nearAuth - 1.0) < 1e-9,
                    "Village within 200 blocks must hold full 1.0 authority, got " + nearAuth);
            h.assertTrue(Math.abs(frontierAuthNoRoad - cfg.minDistanceAuthority()) < 1e-9,
                    "Unlinked frontier at 850 blocks must decay to minimum authority " + cfg.minDistanceAuthority()
                            + ", got " + frontierAuthNoRoad);

            long nearIncome = EconomyService.memberDailyIncome(level, data, feudal, k.id(), near.getId().uuid());
            long frontierIncomeNoRoad = EconomyService.memberDailyIncome(
                    level, data, feudal, k.id(), frontier.getId().uuid());
            h.assertTrue(nearIncome == 20L, "Level 5 near village must yield 20 deniers, got " + nearIncome);
            h.assertTrue(frontierIncomeNoRoad == 4L,
                    "Level 5 unlinked frontier at 0.20 efficiency must yield 4 deniers, got " + frontierIncomeNoRoad);

            road = new RoadSegment(UUID.randomUUID(), k.id(), capital.getId().uuid(), frontier.getId().uuid(),
                    "millenaire:norman", "millenaire:norman_hamlet",
                    List.of(new Waypoint(base.getX(), base.getZ()), new Waypoint(base.getX() + 850, base.getZ())),
                    850, 850, Status.COMPLETED, 0L, 0L, 0L);
            RoadSavedData.get(level).addSegment(road);

            double frontierAuthRoad = AuthorityService.authority(
                    level, data, feudal, k.id(), frontier.getId().uuid(), cfg);
            long frontierIncomeRoad = EconomyService.memberDailyIncome(
                    level, data, feudal, k.id(), frontier.getId().uuid());
            h.assertTrue(frontierAuthRoad > frontierAuthNoRoad + 0.30,
                    "Completed road must substantially lift frontier authority (noRoad=" + frontierAuthNoRoad
                            + ", withRoad=" + frontierAuthRoad + ")");
            h.assertTrue(frontierIncomeRoad >= 14L && frontierIncomeRoad < 22L,
                    "Road-linked frontier tax yield must rise cleanly with road authority and bonus, got "
                            + frontierIncomeRoad);
            long capitalIncome = EconomyService.memberDailyIncome(
                    level, data, feudal, k.id(), capital.getId().uuid());
            h.assertTrue(EconomyService.dailyIncome(level, data, feudal, k.id())
                            == capitalIncome + nearIncome + frontierIncomeRoad,
                    "Kingdom dailyIncome must equal sum of capital + authority-scaled members");
            h.succeed();
        } finally {
            if (road != null)
                road.setStatus(Status.CANCELLED);
            remove(level, capital, near, frontier);
        }
    }

    @GameTest(templateNamespace = NS, template = "empty", timeoutTicks = 200)
    public static void foreignCulturePenaltyIntegratesOverPeacefulDaysAndFasterWithRoads(GameTestHelper h) {
        ServerLevel level = h.getLevel();
        BlockPos base = nextOrigin(false);
        Village capital = village(level, "millenaire:norman", "Normandy Seat", base, 4, true);
        Village sameCulture = village(level, "millenaire:norman", "Norman Hamlet", base.offset(160, 0, 0), 2, false);
        Village byzRoad = village(level, "millenaire:byzantines", "Byzantine Road", base.offset(0, 0, 160), 2, false);
        Village byzNoRoad = village(
                level, "millenaire:byzantines", "Byzantine Isolated", base.offset(-160, 0, 0), 2, false);
        RoadSegment road = null;
        try {
            seedCoin(level, capital);
            KingdomSavedData data = new KingdomSavedData();
            FeudalSavedData feudal = new FeudalSavedData();
            FeudalConfig.Settings cfg = FeudalConfig.current();
            var k = data.create("Culture " + UUID.randomUUID(), capital.getId().uuid());
            data.attach(k.id(), sameCulture.getId().uuid());
            data.attach(k.id(), byzRoad.getId().uuid());
            data.attach(k.id(), byzNoRoad.getId().uuid());

            road = new RoadSegment(UUID.randomUUID(), k.id(), capital.getId().uuid(), byzRoad.getId().uuid(),
                    "millenaire:norman", "millenaire:norman_hamlet",
                    List.of(new Waypoint(base.getX(), base.getZ()), new Waypoint(base.getX(), base.getZ() + 160)),
                    160, 160, Status.COMPLETED, 0L, 0L, 0L);
            RoadSavedData.get(level).addSegment(road);

            long day = Math.max(Math.max(0L, data.day()), Math.max(0L, feudal.lastProcessedDay()));
            var sameBd0 = LoyaltyService.breakdown(
                    level, data, feudal, k.id(), sameCulture.getId().uuid(), day + 1, cfg);
            var byzRoadBd0 = LoyaltyService.breakdown(
                    level, data, feudal, k.id(), byzRoad.getId().uuid(), day + 1, cfg);
            var byzNoRoadBd0 = LoyaltyService.breakdown(
                    level, data, feudal, k.id(), byzNoRoad.getId().uuid(), day + 1, cfg);

            h.assertTrue(sameBd0.culturePenalty() == 0 && Math.abs(sameBd0.integrationRatio() - 1.0) < 1e-9,
                    "Same-culture village has zero cultural penalty from day 0");
            h.assertTrue(byzRoadBd0.culturePenalty() == cfg.foreignCultureDailyPenalty()
                            && byzNoRoadBd0.culturePenalty() == cfg.foreignCultureDailyPenalty(),
                    "Both foreign-culture villages start with full foreign-culture penalty");

            // Advance 30 peaceful days: road-linked village gains +2 integration/day -> finishes 60/60 in 30 days.
            for (int i = 1; i <= 30; i++) {
                h.assertTrue(LoyaltyService.stepDay(level, data, feudal, day + i, cfg),
                        "Peaceful day " + i + " runs");
            }
            var byzRoad30 = LoyaltyService.breakdown(
                    level, data, feudal, k.id(), byzRoad.getId().uuid(), day + 30, cfg);
            var byzNoRoad30 = LoyaltyService.breakdown(
                    level, data, feudal, k.id(), byzNoRoad.getId().uuid(), day + 30, cfg);
            h.assertTrue(Math.abs(byzRoad30.integrationRatio() - 1.0) < 1e-9 && byzRoad30.culturePenalty() == 0,
                    "Road-linked foreign village completes 60-day cultural integration in 30 days");
            h.assertTrue(byzNoRoad30.integrationRatio() < 0.6 && byzNoRoad30.culturePenalty() > 0,
                    "Unlinked foreign village is only halfway integrated after 30 days");

            // Advance 30 more peaceful days (total 60): unlinked foreign village completes integration.
            for (int i = 31; i <= 60; i++) {
                h.assertTrue(LoyaltyService.stepDay(level, data, feudal, day + i, cfg),
                        "Peaceful day " + i + " runs");
            }
            var byzNoRoad60 = LoyaltyService.breakdown(
                    level, data, feudal, k.id(), byzNoRoad.getId().uuid(), day + 60, cfg);
            h.assertTrue(Math.abs(byzNoRoad60.integrationRatio() - 1.0) < 1e-9 && byzNoRoad60.culturePenalty() == 0,
                    "Unlinked foreign village completes integration after 60 peaceful days");
            h.succeed();
        } finally {
            if (road != null)
                road.setStatus(Status.CANCELLED);
            remove(level, capital, sameCulture, byzRoad, byzNoRoad);
        }
    }

    @GameTest(templateNamespace = NS, template = "empty", timeoutTicks = 200)
    public static void taxReliefZeroesVillageTaxBoostsDailyLoyaltyAndExpiresCleanly(GameTestHelper h) {
        ServerLevel level = h.getLevel();
        BlockPos base = nextOrigin(false);
        Village capital = village(level, "millenaire:norman", "Relief Capital", base, 4, true);
        Village member = village(level, "millenaire:byzantines", "Relief Member", base.offset(150, 0, 0), 4, false);
        try {
            seedCoin(level, capital);
            KingdomSavedData data = new KingdomSavedData();
            FeudalSavedData feudal = new FeudalSavedData();
            FeudalConfig.Settings cfg = FeudalConfig.current();
            var k = data.create("Relief " + UUID.randomUUID(), capital.getId().uuid());
            data.attach(k.id(), member.getId().uuid());

            long day = Math.max(Math.max(0L, data.day()), Math.max(0L, feudal.lastProcessedDay())) + 1L;
            data.startDay(day, java.util.Map.of());

            boolean capitalRejected = false;
            try {
                LoyaltyService.grantTaxRelief(level, data, feudal, k.id(), capital.getId().uuid(), cfg);
            } catch (KingdomException expected) {
                capitalRejected = true;
            }
            h.assertTrue(capitalRejected, "Granting tax relief to the kingdom capital must be refused");

            long normalTax = EconomyService.memberDailyIncome(level, data, feudal, k.id(), member.getId().uuid());
            h.assertTrue(normalTax == 20L, "Pre-relief member income at 150m level 5 must be 20, got " + normalTax);

            VillageLoyaltyState reliefState = LoyaltyService.grantTaxRelief(
                    level, data, feudal, k.id(), member.getId().uuid(), cfg);
            h.assertTrue(reliefState.taxReliefUntilDay() == day + cfg.taxReliefDurationDays(),
                    "Tax relief end day must match configured duration");
            h.assertTrue(EconomyService.memberDailyIncome(level, data, feudal, k.id(), member.getId().uuid()) == 0L,
                    "Village under active tax relief must pay 0 deniers");

            var bdActive = LoyaltyService.breakdown(
                    level, data, feudal, k.id(), member.getId().uuid(), day + 1, cfg);
            h.assertTrue(bdActive.taxReliefActive() && bdActive.taxReliefBonus() == cfg.taxReliefDailyLoyaltyBonus(),
                    "Breakdown must show +4 taxReliefBonus while active");

            for (int d = 1; d <= cfg.taxReliefDurationDays(); d++) {
                LoyaltyService.stepDay(level, data, feudal, day + d, cfg);
            }
            VillageLoyaltyState afterRelief = feudal.villageState(member.getId().uuid());
            h.assertTrue(afterRelief != null && afterRelief.loyalty() > cfg.defaultLoyalty(),
                    "10 days of tax relief must raise loyalty above baseline 75, got "
                            + (afterRelief == null ? -1 : afterRelief.loyalty()));

            // Advance beyond taxReliefUntilDay and verify expiration + restoration of normal taxation.
            long expiredDay = reliefState.taxReliefUntilDay() + 1L;
            data.startDay(expiredDay, java.util.Map.of());
            LoyaltyService.stepDay(level, data, feudal, expiredDay, cfg);
            VillageLoyaltyState cleared = feudal.villageState(member.getId().uuid());
            h.assertTrue(cleared != null && !cleared.isTaxReliefActive(expiredDay) && cleared.taxReliefUntilDay() == -1L,
                    "Expired tax relief marker must clear cleanly on the first post-relief day");
            h.assertTrue(EconomyService.memberDailyIncome(level, data, feudal, k.id(), member.getId().uuid()) == 20L,
                    "Member tax must restore cleanly once tax relief expires");
            h.succeed();
        } finally {
            remove(level, capital, member);
        }
    }

    @GameTest(templateNamespace = NS, template = "empty", timeoutTicks = 200)
    public static void unrestWarExhaustionRaidLossAndBankruptcyPenaltiesAreTransparent(GameTestHelper h) {
        ServerLevel level = h.getLevel();
        BlockPos base = nextOrigin(false);
        Village capital = village(level, "millenaire:norman", "Crisis Capital", base, 4, true);
        Village member = village(level, "millenaire:norman", "Crisis Member", base.offset(150, 0, 0), 4, false);
        Village rivalCap = village(level, "millenaire:byzantines", "Rival Capital", base.offset(1500, 0, 0), 4, false);
        try {
            KingdomSavedData data = new KingdomSavedData();
            FeudalSavedData feudal = new FeudalSavedData();
            FeudalConfig.Settings cfg = FeudalConfig.current();

            var k = data.create("Crisis " + UUID.randomUUID(), capital.getId().uuid());
            data.attach(k.id(), member.getId().uuid());
            var rival = data.create("Rival " + UUID.randomUUID(), rivalCap.getId().uuid());

            long startDay = Math.max(Math.max(0L, data.day()), Math.max(0L, feudal.lastProcessedDay())) + 1L;
            data.startDay(startDay, java.util.Map.of());
            // Empty loaded chest + 0 owed -> bankrupt.
            h.assertTrue(LoyaltyService.isKingdomBankrupt(level, data, k),
                    "Loaded empty capital chest with 0 owed must report bankrupt");

            // Declare an active war and advance past warExhaustionStartDays.
            data.declareWar(k.id(), rival.id(), level.getGameTime());
            long warDay = startDay + cfg.warExhaustionStartDays() + 2L;

            // Simulate conquest transfer of member -> sets conqueredInitialLoyalty=45 and lastRaidLossDay.
            LoyaltyService.onRaidDefeat(level, data, feudal, member.getId().uuid(), true);
            VillageLoyaltyState postConquest = feudal.villageState(member.getId().uuid());
            h.assertTrue(postConquest != null && postConquest.loyalty() == cfg.conqueredInitialLoyalty(),
                    "Conquered village must start at conqueredInitialLoyalty=45");

            // Trigger non-transfer raid loss at warDay so lastRaidLossDay aligns with warDay.
            data.startDay(warDay, java.util.Map.of());
            LoyaltyService.onRaidDefeat(level, data, feudal, member.getId().uuid(), false);

            var bd = LoyaltyService.breakdown(level, data, feudal, k.id(), member.getId().uuid(), warDay, cfg);
            h.assertTrue(bd.warExhaustionPenalty() >= 1
                            && bd.raidLossPenalty() == cfg.raidLossDailyPenalty()
                            && bd.bankruptPenalty() == cfg.bankruptDailyPenalty()
                            && bd.netDailyDelta() < 0,
                    "Exhaustion, raid trauma, and bankruptcy penalties must all register cleanly: " + bd);

            // Verify < 40 unrest halves tax (20 -> 10) and < 20 critical unrest drops tax to 25% (20 -> 5).
            feudal.putVillageState(new VillageLoyaltyState(
                    member.getId().uuid(), k.id(), 30, cfg.integrationRequiredDays(), -1L, -1L, null));
            h.assertTrue(EconomyService.memberDailyIncome(level, data, feudal, k.id(), member.getId().uuid()) == 10L,
                    "Loyalty < 40 unrest must halve member tax to 10 deniers");

            feudal.putVillageState(new VillageLoyaltyState(
                    member.getId().uuid(), k.id(), 10, cfg.integrationRequiredDays(), -1L, -1L, null));
            h.assertTrue(EconomyService.memberDailyIncome(level, data, feudal, k.id(), member.getId().uuid()) == 5L,
                    "Loyalty < 20 critical unrest must reduce member tax to 25% (5 deniers)");
            h.succeed();
        } finally {
            remove(level, capital, member, rivalCap);
        }
    }

    @GameTest(templateNamespace = NS, template = "empty", timeoutTicks = 200)
    public static void fiefSeatResolutionStabilizesAttachedForeignFrontierVillage(GameTestHelper h) {
        ServerLevel level = h.getLevel();
        BlockPos base = nextOrigin(false);
        Village capital = village(level, "millenaire:norman", "Imperial Seat", base, 4, true);
        Village fiefSeat = village(level, "millenaire:byzantines", "Frontier Seat", base.offset(1200, 0, 0), 4, false);
        Village attached = village(
                level, "millenaire:byzantines", "Attached Frontier", base.offset(1320, 0, 0), 4, false);
        try {
            KingdomSavedData data = new KingdomSavedData();
            FeudalSavedData feudal = new FeudalSavedData();
            FeudalConfig.Settings cfg = FeudalConfig.current();
            var k = data.create("FiefTest " + UUID.randomUUID(), capital.getId().uuid());
            data.attach(k.id(), fiefSeat.getId().uuid());
            data.attach(k.id(), attached.getId().uuid());

            UUID fiefId = UUID.randomUUID();
            Fief fief = new Fief(fiefId, k.id(), fiefSeat.getId().uuid(), "Eastern March",
                    Set.of(attached.getId().uuid()), 1L);
            feudal.putFief(fief);

            var attachedCtx = AuthorityService.resolveSeat(
                    level, data, feudal, k.id(), attached.getId().uuid());
            var attachedBd = LoyaltyService.breakdown(
                    level, data, feudal, k.id(), attached.getId().uuid(), 10L, cfg);
            h.assertTrue(attachedCtx.governedByFiefSeat()
                            && fiefSeat.getId().uuid().equals(attachedCtx.governingSeatId())
                            && attachedCtx.sameCulture()
                            && Math.abs(attachedCtx.horizontalDistance() - 120.0) < 0.01,
                    "Attached village must compute distance (120m) and culture relative to its Byzantine Fief Seat");
            h.assertTrue(Math.abs(AuthorityService.authority(attachedCtx, cfg) - 1.0) < 1e-9
                            && attachedBd.culturePenalty() == 0 && attachedBd.distancePenalty() == 0,
                    "Attached foreign village near same-culture Fief Seat gets 1.0 authority and zero penalties");

            var seatCtx = AuthorityService.resolveSeat(
                    level, data, feudal, k.id(), fiefSeat.getId().uuid());
            h.assertTrue(!seatCtx.governedByFiefSeat()
                            && capital.getId().uuid().equals(seatCtx.governingSeatId())
                            && !seatCtx.sameCulture()
                            && seatCtx.horizontalDistance() > 1100.0,
                    "The Fief Seat itself must still answer to the distant Norman capital");
            h.succeed();
        } finally {
            remove(level, capital, fiefSeat, attached);
        }
    }

    @GameTest(templateNamespace = NS, template = "empty", batch = "feudal_restart", timeoutTicks = 400)
    public static void feudalSavedDataPersistsAllRecordsAcrossPairedJvmRestart(GameTestHelper h) {
        ServerLevel level = h.getLevel();
        var marker = level.getServer().getWorldPath(LevelResource.ROOT).resolve("feudal-restart.dat");
        KingdomSavedData data = KingdomSavedData.get(level);
        FeudalSavedData feudal = FeudalSavedData.get(level);
        FeudalConfig.Settings cfg = FeudalConfig.current();

        if (RoyalShipmentSupport.read()) {
            CompoundTag saved = HistoryFiles.read(marker);
            UUID kId = saved.getUUID("kingdom");
            UUID suzerainId = saved.getUUID("suzerain");
            UUID allyId = saved.getUUID("ally");
            UUID seatId = saved.getUUID("seat");
            UUID memId = saved.getUUID("member");
            UUID fiefId = saved.getUUID("fiefId");
            long savedDay = saved.getLong("day");
            int savedLoyalty = saved.getInt("loyalty");
            long savedLocalOwed = saved.getLong("localOwed");
            long savedTributeAmount = saved.getLong("tributeAmount");
            UUID savedTributeId = saved.hasUUID("tributeId") ? saved.getUUID("tributeId") : null;
            UUID savedProposalId = saved.hasUUID("proposalId") ? saved.getUUID("proposalId") : null;
            long savedRepRemaining = saved.getLong("repRemaining");

            VillageLoyaltyState restoredState = feudal.villageState(memId);
            h.assertTrue(restoredState != null && restoredState.loyalty() == savedLoyalty
                            && restoredState.ownerKingdomId().equals(kId)
                            && fiefId.equals(restoredState.governingFiefId()),
                    "VillageLoyaltyState must reload identically from millenairekingdoms_feudal.dat");
            Fief restoredFief = feudal.fief(fiefId);
            h.assertTrue(restoredFief != null && restoredFief.seatVillageId().equals(seatId)
                            && restoredFief.attachedVillages().contains(memId),
                    "Fief record must reload identically");
            h.assertTrue(feudal.localOwed(seatId) == savedLocalOwed && savedLocalOwed > 0L,
                    "Fief localOwed balance must reload identically from millenairekingdoms_feudal.dat");
            VassalContract restoredContract = feudal.vassalContract(kId);
            h.assertTrue(restoredContract != null && restoredContract.suzerainKingdomId().equals(suzerainId)
                            && restoredContract.tributePercent() == 25,
                    "VassalContract must reload identically");
            h.assertTrue(feudal.lastVassalDay() == savedDay && savedTributeId != null,
                    "lastVassalDay and dispatched tribute id must reload identically");
            TributeShipment restoredTs = feudal.tributeShipment(savedTributeId);
            h.assertTrue(restoredTs != null && restoredTs.amountDeniers() == savedTributeAmount
                            && restoredTs.vassalKingdomId().equals(kId)
                            && restoredTs.suzerainKingdomId().equals(suzerainId),
                    "TributeShipment must reload identically from millenairekingdoms_feudal.dat");
            CrownClaim restoredClaim = feudal.claim(suzerainId, kId);
            h.assertTrue(restoredClaim != null && "SECESSION".equals(restoredClaim.reason())
                            && restoredClaim.expiresDay() == savedDay + 45L,
                    "CrownClaim must reload identically");
            DefensivePact restoredPact = feudal.pact(suzerainId, allyId);
            h.assertTrue(restoredPact != null && restoredPact.expiresDay() == savedDay + 30L,
                    "DefensivePact must reload identically");
            h.assertTrue(feudal.lastDiplomacyDay() == savedDay && savedProposalId != null,
                    "lastDiplomacyDay and diplomatic proposal id must reload identically");
            DiplomaticProposal restoredProposal = feudal.proposal(savedProposalId);
            h.assertTrue(restoredProposal != null && restoredProposal.kind() == ProposalKind.DEFENSIVE_PACT
                            && restoredProposal.proposerKingdomId().equals(kId)
                            && restoredProposal.recipientKingdomId().equals(suzerainId),
                    "DiplomaticProposal must reload identically from millenairekingdoms_feudal.dat");
            ReparationObligation restoredRep = feudal.reparation(kId);
            h.assertTrue(restoredRep != null && restoredRep.remainingDeniers() == savedRepRemaining
                            && restoredRep.beneficiaryKingdomId().equals(suzerainId),
                    "ReparationObligation must reload identically from millenairekingdoms_feudal.dat");
            h.assertTrue(feudal.lastProcessedDay() == savedDay
                            && !LoyaltyService.stepDay(level, data, savedDay, cfg),
                    "Re-running stepDay on the already persisted day must be idempotent");
            h.succeed();
            return;
        }

        BlockPos base = nextOrigin(false);
        Village cap = village(level, "millenaire:norman", "Persist Cap", base, 4, true);
        Village seat = village(level, "millenaire:byzantines", "Persist Seat", base.offset(120, 0, 0), 3, false);
        Village mem = village(level, "millenaire:byzantines", "Persist Mem", base.offset(240, 0, 0), 2, false);
        Village suzCap = village(level, "millenaire:norman", "Persist Suzerain", base.offset(700, 0, 0), 4, true);
        Village allyCap = village(level, "millenaire:norman", "Persist Ally", base.offset(1100, 0, 0), 4, true);
        seedCoin(level, cap);
        seedCoin(level, suzCap);

        var k = data.create("PersistRealm " + UUID.randomUUID(), cap.getId().uuid());
        data.attach(k.id(), seat.getId().uuid());
        data.attach(k.id(), mem.getId().uuid());
        var suz = data.create("PersistSuzerain " + UUID.randomUUID(), suzCap.getId().uuid());
        var ally = data.create("PersistAlly " + UUID.randomUUID(), allyCap.getId().uuid());

        long nextDay = Math.max(Math.max(0L, data.day()), Math.max(0L, feudal.lastProcessedDay())) + 1L;
        UUID fiefId = UUID.randomUUID();
        feudal.putFief(new Fief(fiefId, k.id(), seat.getId().uuid(), "Crown March",
                Set.of(mem.getId().uuid()), nextDay));
        feudal.putVillageState(new VillageLoyaltyState(seat.getId().uuid(), k.id(), 70, 5, -1L, -1L, fiefId));
        feudal.putVillageState(new VillageLoyaltyState(mem.getId().uuid(), k.id(), 62, 5, nextDay + 5L, -1L, fiefId));
        feudal.putVassalContract(new VassalContract(k.id(), suz.id(), 25, nextDay, -1L));
        feudal.putClaim(new CrownClaim(suz.id(), k.id(), cap.getId().uuid(), nextDay, nextDay + 45L, "SECESSION"));
        feudal.putPact(new DefensivePact(Pair.of(suz.id(), ally.id()), nextDay, nextDay + 30L));
        UUID proposalId = UUID.randomUUID();
        feudal.putProposal(new DiplomaticProposal(
                proposalId, ProposalKind.DEFENSIVE_PACT, k.id(), suz.id(), 0, nextDay, nextDay + 5L));
        feudal.putReparation(new ReparationObligation(k.id(), suz.id(), 100L, nextDay));

        h.assertTrue(KingdomDay.run(level, data, nextDay),
                "KingdomDay.run must execute once and invoke LoyaltyService.stepDay");
        VillageLoyaltyState afterDay = feudal.villageState(mem.getId().uuid());
        long seatLocalOwed = feudal.localOwed(seat.getId().uuid());
        TributeShipment dispatched = feudal.activeTributeForVassal(k.id());
        ReparationObligation afterRep = feudal.reparation(k.id());
        h.assertTrue(afterDay != null && feudal.lastProcessedDay() == nextDay && seatLocalOwed > 0L
                        && feudal.lastVassalDay() == nextDay && dispatched != null && dispatched.amountDeniers() > 0L
                        && feudal.lastDiplomacyDay() == nextDay && afterRep != null && afterRep.remainingDeniers() > 0L,
                "Loyalty state, localOwed, tribute shipment, lastDiplomacyDay, and reparation must update during KingdomDay.run");

        CompoundTag saved = new CompoundTag();
        saved.putUUID("kingdom", k.id());
        saved.putUUID("suzerain", suz.id());
        saved.putUUID("ally", ally.id());
        saved.putUUID("capital", cap.getId().uuid());
        saved.putUUID("seat", seat.getId().uuid());
        saved.putUUID("member", mem.getId().uuid());
        saved.putUUID("fiefId", fiefId);
        saved.putLong("day", nextDay);
        saved.putInt("loyalty", afterDay.loyalty());
        saved.putLong("localOwed", seatLocalOwed);
        saved.putUUID("tributeId", dispatched.id());
        saved.putLong("tributeAmount", dispatched.amountDeniers());
        saved.putUUID("proposalId", proposalId);
        saved.putLong("repRemaining", afterRep.remainingDeniers());
        HistoryFiles.write(marker, saved);

        feudal.setDirty();
        data.setDirty();
        VillageSavedData.get(level).setDirty();
        level.getServer().saveEverything(true, true, true);
        h.succeed();
    }

    @GameTest(templateNamespace = NS, template = "empty", timeoutTicks = 200)
    public static void fiefLifecycleEnforcesRulesRetainsHalfTaxInSeatChestAndPenalizesRevocation(GameTestHelper h) {
        ServerLevel level = h.getLevel();
        BlockPos base = nextOrigin(false);
        Village capital = village(level, "millenaire:norman", "FiefCap", base, 4, true);
        Village lowSeat = village(level, "millenaire:byzantines", "LowSeat", base.offset(120, 0, 0), 1, false);
        Village seat = village(level, "millenaire:byzantines", "HighSeat", base.offset(150, 0, 0), 4, true);
        Village near = village(level, "millenaire:byzantines", "NearAtt", base.offset(270, 0, 0), 4, false);
        Village tooFar = village(level, "millenaire:byzantines", "FarAtt", base.offset(1000, 0, 0), 4, false);
        try {
            seedCoin(level, capital);
            KingdomSavedData data = new KingdomSavedData();
            FeudalSavedData feudal = new FeudalSavedData();
            FeudalConfig.Settings cfg = FeudalConfig.current();
            var k = data.create("FiefLife " + UUID.randomUUID(), capital.getId().uuid());
            data.attach(k.id(), lowSeat.getId().uuid());
            data.attach(k.id(), seat.getId().uuid());
            data.attach(k.id(), near.getId().uuid());
            data.attach(k.id(), tooFar.getId().uuid());
            data.startDay(5L, java.util.Map.of());

            assertRejected(h, () -> FiefService.createFief(level, data, feudal, k.id(),
                    capital.getId().uuid(), "BadCap", List.of(), cfg), "Capital cannot be a fief seat");
            assertRejected(h, () -> FiefService.createFief(level, data, feudal, k.id(),
                    lowSeat.getId().uuid(), "BadLvl", List.of(), cfg), "Seat below level 3 must be refused");
            assertRejected(h, () -> FiefService.createFief(level, data, feudal, k.id(),
                    seat.getId().uuid(), "BadDist", List.of(tooFar.getId().uuid()), cfg),
                    "Attached village over 600m away must be refused");

            Fief fief = FiefService.createFief(level, data, feudal, k.id(),
                    seat.getId().uuid(), "Byzantine March", List.of(near.getId().uuid()), cfg);

            // Both seat and attached are level 5 (20 deniers each) within 200m -> 50% crown (10) + 50% local (10).
            long seatCrown = EconomyService.memberDailyIncome(level, data, feudal, k.id(), seat.getId().uuid());
            long nearCrown = EconomyService.memberDailyIncome(level, data, feudal, k.id(), near.getId().uuid());
            h.assertTrue(seatCrown == 10L && nearCrown == 10L,
                    "Fief members must send 50% (10 deniers each) to crown, got " + seatCrown + " / " + nearCrown);

            // Deliver local share physically to loaded seat chest (20 deniers total).
            h.assertTrue(FiefService.runDay(level, data, feudal, 6L, cfg), "Fief tax day runs");
            int seatCoins = countDeniers(level, seat);
            h.assertTrue(seatCoins == 20 && feudal.localOwed(seat.getId().uuid()) == 0L,
                    "Loaded fief seat chest must receive 20 local deniers, got coins=" + seatCoins
                            + " owed=" + feudal.localOwed(seat.getId().uuid()));

            // Unloaded/unavailable local tax stays in localOwed and delivers on retry.
            feudal.addLocalOwed(seat.getId().uuid(), 12L);
            h.assertTrue(feudal.localOwed(seat.getId().uuid()) == 12L, "Local owed tracks pending deniers");
            h.assertTrue(FiefService.deliverToVillage(level, feudal, seat.getId().uuid()) == 12L
                            && countDeniers(level, seat) == 32
                            && feudal.localOwed(seat.getId().uuid()) == 0L,
                    "Pending local owed deniers must deliver cleanly once storage is available");

            var seatBd = LoyaltyService.breakdown(level, data, feudal, k.id(), seat.getId().uuid(), 6L, cfg);
            h.assertTrue(seatBd.fiefAutonomyBonus() == cfg.fiefSeatAutonomyBonus(),
                    "Fief seat must receive +2 fiefAutonomyBonus in LoyaltyBreakdown");

            int seatBefore = LoyaltyService.effectiveState(data, feudal, k.id(), seat.getId().uuid(), cfg).loyalty();
            int nearBefore = LoyaltyService.effectiveState(data, feudal, k.id(), near.getId().uuid(), cfg).loyalty();
            FiefService.revokeFief(level, data, feudal, k.id(), fief.id(), cfg);
            h.assertTrue(feudal.fief(fief.id()) == null
                            && LoyaltyService.effectiveState(data, feudal, k.id(), seat.getId().uuid(), cfg).loyalty()
                                    == seatBefore - cfg.fiefRevokeLoyaltyPenalty()
                            && LoyaltyService.effectiveState(data, feudal, k.id(), near.getId().uuid(), cfg).loyalty()
                                    == nearBefore - cfg.fiefRevokeLoyaltyPenalty() / 2,
                    "Revoking fief must apply -20 penalty to seat and -10 to attached villages");
            h.succeed();
        } finally {
            remove(level, capital, lowSeat, seat, near, tooFar);
        }
    }

    @GameTest(templateNamespace = NS, template = "empty", timeoutTicks = 200)
    public static void zeroLoyaltyFiefSeatSecedesEntireFiefAsSingleBlockWithCrownClaimAndChronicle(GameTestHelper h) {
        ServerLevel level = h.getLevel();
        BlockPos base = nextOrigin(false);
        Village capital = village(level, "millenaire:norman", "SecedeParent", base, 4, true);
        Village seat = village(level, "millenaire:byzantines", "SecedeSeat", base.offset(900, 0, 0), 4, false);
        Village att1 = village(level, "millenaire:byzantines", "SecedeAtt1", base.offset(1020, 0, 0), 2, false);
        Village att2 = village(level, "millenaire:byzantines", "SecedeAtt2", base.offset(900, 0, 140), 2, false);
        try {
            seedCoin(level, capital);
            KingdomSavedData data = KingdomSavedData.get(level);
            FeudalSavedData feudal = new FeudalSavedData();
            FeudalConfig.Settings cfg = FeudalConfig.current();
            var k = data.create("ParentSecede " + UUID.randomUUID(), capital.getId().uuid());
            data.attach(k.id(), seat.getId().uuid());
            data.attach(k.id(), att1.getId().uuid());
            data.attach(k.id(), att2.getId().uuid());

            long day = Math.max(0L, data.day()) + 1L;
            Fief fief = FiefService.createFief(level, data, feudal, k.id(), seat.getId().uuid(),
                    "Rebellious March", List.of(att1.getId().uuid(), att2.getId().uuid()), cfg);
            feudal.putVillageState(new VillageLoyaltyState(seat.getId().uuid(), k.id(), 0, 0, -1L, -1L, fief.id()));
            feudal.putVillageState(new VillageLoyaltyState(att1.getId().uuid(), k.id(), 80, 0, -1L, -1L, fief.id()));
            feudal.putVillageState(new VillageLoyaltyState(att2.getId().uuid(), k.id(), 80, 0, -1L, -1L, fief.id()));

            var outcomes = SecessionService.stepDay(level, data, feudal, day, cfg);
            h.assertTrue(outcomes.size() == 1 && !outcomes.getFirst().realmShattered()
                            && outcomes.getFirst().createdKingdoms().size() == 1,
                    "Zero-loyalty fief seat must trigger exactly one block secession");
            var breakaway = outcomes.getFirst().createdKingdoms().getFirst();
            h.assertTrue(breakaway.capital().equals(seat.getId().uuid())
                            && data.members(breakaway.id()).equals(
                                    Set.of(seat.getId().uuid(), att1.getId().uuid(), att2.getId().uuid()))
                            && data.members(k.id()).equals(Set.of(capital.getId().uuid()))
                            && feudal.fief(fief.id()) == null,
                    "Entire fief (seat + both loyal attached villages) must secede together and dissolve the fief");
            CrownClaim claim = feudal.activeClaim(k.id(), breakaway.id(), day);
            h.assertTrue(claim != null && claim.expiresDay() == day + cfg.crownClaimDurationDays()
                            && "FIEF_SECESSION".equals(claim.reason()),
                    "Parent kingdom must gain a 45-day FIEF_SECESSION crown claim");

            var foundings = HistoryHooks.store(level).query(
                    new HistoryStore.Query(breakaway.id(), HistoryEvent.Kind.FOUNDING, 0, Long.MAX_VALUE, null, 4));
            h.assertTrue(!foundings.events().isEmpty(), "Secession must write a Chronicle FOUNDING event");
            HistoryEvent ev = foundings.events().getFirst();
            h.assertTrue(ev.realms().size() == 2 && "SECESSION".equals(ev.reason()) && "SECEDED".equals(ev.outcome()),
                    "Chronicle secession event must record both realms with SECESSION/SECEDED metadata");
            var en = ChronicleNarrator.render(ev, breakaway.id(), "en_us");
            var tr = ChronicleNarrator.render(ev, breakaway.id(), "tr_tr");
            h.assertTrue(!en.prose().isBlank() && !tr.prose().isBlank(),
                    "ChronicleNarrator must render secession event in en_us and tr_tr");
            h.succeed();
        } finally {
            remove(level, capital, seat, att1, att2);
        }
    }

    @GameTest(templateNamespace = NS, template = "empty", timeoutTicks = 200)
    public static void zeroLoyaltyNonFiefFrontierClusterSecedesPickingStrongestVillageAsCapital(GameTestHelper h) {
        ServerLevel level = h.getLevel();
        BlockPos base = nextOrigin(false);
        Village capital = village(level, "millenaire:norman", "ClusterParent", base, 4, true);
        Village loyal = village(level, "millenaire:norman", "LoyalInner", base.offset(120, 0, 0), 2, false);
        Village weakRebel = village(level, "millenaire:byzantines", "WeakRebel", base.offset(900, 0, 0), 0, false);
        Village strongRebel = village(
                level, "millenaire:byzantines", "StrongRebel", base.offset(1080, 0, 0), 3, false);
        try {
            seedCoin(level, capital);
            KingdomSavedData data = new KingdomSavedData();
            FeudalSavedData feudal = new FeudalSavedData();
            FeudalConfig.Settings cfg = FeudalConfig.current();
            var k = data.create("ClusterRealm " + UUID.randomUUID(), capital.getId().uuid());
            data.attach(k.id(), loyal.getId().uuid());
            data.attach(k.id(), weakRebel.getId().uuid());
            data.attach(k.id(), strongRebel.getId().uuid());

            feudal.putVillageState(new VillageLoyaltyState(loyal.getId().uuid(), k.id(), 80, 0, -1L, -1L, null));
            feudal.putVillageState(new VillageLoyaltyState(weakRebel.getId().uuid(), k.id(), 0, 0, -1L, -1L, null));
            feudal.putVillageState(new VillageLoyaltyState(strongRebel.getId().uuid(), k.id(), 0, 0, -1L, -1L, null));

            var outcomes = SecessionService.stepDay(level, data, feudal, 10L, cfg);
            h.assertTrue(outcomes.size() == 1 && outcomes.getFirst().createdKingdoms().size() == 1,
                    "Two nearby zero-loyalty villages must form one connected seceding cluster");
            var breakaway = outcomes.getFirst().createdKingdoms().getFirst();
            h.assertTrue(breakaway.capital().equals(strongRebel.getId().uuid())
                            && data.members(breakaway.id()).equals(
                                    Set.of(weakRebel.getId().uuid(), strongRebel.getId().uuid()))
                            && data.members(k.id()).equals(Set.of(capital.getId().uuid(), loyal.getId().uuid())),
                    "Cluster must pick strongest (level 4) village as capital while loyal inner village remains");
            h.succeed();
        } finally {
            remove(level, capital, loyal, weakRebel, strongRebel);
        }
    }

    @GameTest(templateNamespace = NS, template = "empty", timeoutTicks = 400)
    public static void imperialCollapseShattersBankruptDefeatedLowLoyaltyEmpireIntoTwoToFourPettyKingdoms(
            GameTestHelper h) {
        ServerLevel level = h.getLevel();
        BlockPos base = nextOrigin(false);
        Village capital = village(level, "millenaire:norman", "EmpCap", base, 4, true);
        Village inner = village(level, "millenaire:norman", "EmpInner", base.offset(120, 0, 0), 2, false);
        Village byz1 = village(level, "millenaire:byzantines", "EmpByz1", base.offset(800, 0, 0), 4, false);
        Village byz2 = village(level, "millenaire:byzantines", "EmpByz2", base.offset(900, 0, 60), 2, false);
        Village sel1 = village(level, "millenaire:seljuk", "EmpSel1", base.offset(-800, 0, 0), 4, false);
        Village sel2 = village(level, "millenaire:seljuk", "EmpSel2", base.offset(-900, 0, -60), 2, false);
        Village farNorm = village(level, "millenaire:norman", "EmpFarNorm", base.offset(0, 0, 950), 3, false);
        boolean oldPublic = AtlasConfig.PUBLIC.get();
        try {
            AtlasConfig.PUBLIC.set(true);
            KingdomSavedData data = KingdomSavedData.get(level);
            FeudalSavedData feudal = FeudalSavedData.get(level);
            FeudalConfig.Settings cfg = FeudalConfig.current();
            var emp = data.create("Empire " + UUID.randomUUID(), capital.getId().uuid());
            for (Village v : List.of(inner, byz1, byz2, sel1, sel2, farNorm))
                data.attach(emp.id(), v.getId().uuid());

            long day = Math.max(0L, data.day());
            // Capital chest is empty + 0 owed -> bankrupt. Recent raid defeats on 2 members + average loyalty <= 25.
            feudal.putVillageState(new VillageLoyaltyState(inner.getId().uuid(), emp.id(), 45, 60, -1L, -1L, null));
            feudal.putVillageState(new VillageLoyaltyState(byz1.getId().uuid(), emp.id(), 15, 0, -1L, day, null));
            feudal.putVillageState(new VillageLoyaltyState(byz2.getId().uuid(), emp.id(), 15, 0, -1L, -1L, null));
            feudal.putVillageState(new VillageLoyaltyState(sel1.getId().uuid(), emp.id(), 15, 0, -1L, day, null));
            feudal.putVillageState(new VillageLoyaltyState(sel2.getId().uuid(), emp.id(), 15, 0, -1L, -1L, null));
            feudal.putVillageState(new VillageLoyaltyState(farNorm.getId().uuid(), emp.id(), 20, 60, -1L, -1L, null));

            int loadedBefore = level.getChunkSource().getLoadedChunksCount();
            var outcomes = SecessionService.stepDay(level, data, feudal, day, cfg);
            h.assertTrue(outcomes.size() == 1 && outcomes.getFirst().realmShattered(),
                    "Bankrupt defeated empire with widespread low loyalty must shatter");
            var created = outcomes.getFirst().createdKingdoms();
            int totalRealms = 1 + created.size();
            h.assertTrue(totalRealms >= 2 && totalRealms <= 4,
                    "Realm shattering must yield 2 to 4 total petty kingdoms, got " + totalRealms);
            for (var r : created) {
                CrownClaim claim = feudal.activeClaim(emp.id(), r.id(), day);
                h.assertTrue(claim != null && "REALM_SHATTERING".equals(claim.reason())
                                && claim.expiresDay() == day + cfg.crownClaimDurationDays(),
                        "Each shattered realm must carry a 45-day REALM_SHATTERING crown claim");
            }

            var observer = new Stage5Support.TestPlayer(level, "AtlasObserver");
            var atlasReq = new ChronicleRequestPayload(UUID.randomUUID(), 1, "ATLAS", Optional.empty(), "", 0,
                    Long.MAX_VALUE, Optional.empty(), "", Optional.empty(), Optional.empty());
            var atlasView = AtlasViews.build(observer, atlasReq);
            h.assertTrue(atlasView.getList("claims", 10).size() >= created.size(),
                    "AtlasViews.build must expose active crown claims");
            var infoReq = new ChronicleRequestPayload(UUID.randomUUID(), 1, "INFO", Optional.of(emp.id()), "", 0,
                    Long.MAX_VALUE, Optional.empty(), "", Optional.empty(), Optional.empty());
            var infoView = AtlasViews.build(observer, infoReq).getCompound("info");
            h.assertTrue(infoView.getList("claims", 10).size() == created.size() && infoView.contains("fiefCount"),
                    "AtlasViews.info must expose fiefCount and crown claims for the shattered parent kingdom");
            h.assertTrue(level.getChunkSource().getLoadedChunksCount() == loadedBefore,
                    "Realm shattering and AtlasViews must not force-load any chunks");

            for (var r : created)
                feudal.removeClaim(emp.id(), r.id());
            h.succeed();
        } finally {
            AtlasConfig.PUBLIC.set(oldPublic);
            remove(level, capital, inner, byz1, byz2, sel1, sel2, farNorm);
        }
    }

    @GameTest(templateNamespace = NS, template = "empty", timeoutTicks = 200)
    public static void crownClaimEnablesNpcWarPetitionWithoutHostileRelationsAndExpiresAfterFortyFiveDays(
            GameTestHelper h) {
        ServerLevel level = h.getLevel();
        BlockPos base = nextOrigin(false);
        Village claimantCap = village(level, "millenaire:norman", "ClaimantCap", base, 4, true);
        Village target1Cap = village(level, "millenaire:byzantines", "ClaimTarget1", base.offset(700, 0, 0), 4, false);
        Village target2Cap = village(level, "millenaire:byzantines", "ClaimTarget2", base.offset(1100, 0, 0), 4, false);
        KingdomSavedData data = KingdomSavedData.get(level);
        FeudalSavedData feudal = FeudalSavedData.get(level);
        var claimant = data.create("Claimant " + UUID.randomUUID(), claimantCap.getId().uuid());
        var target1 = data.create("ClaimT1 " + UUID.randomUUID(), target1Cap.getId().uuid());
        var target2 = data.create("ClaimT2 " + UUID.randomUUID(), target2Cap.getId().uuid());
        try {
            long today = Math.max(0L, data.day());
            var petitioner = new Stage5Support.TestPlayer(level, "ClaimPetitioner");
            Stage5Support.moveTo(petitioner, claimantCap, 0);
            Stage5Support.reputation(h, claimantCap, petitioner.getUUID(), 40_000);
            Stage5Support.relation(claimantCap, target1Cap, 0);
            Stage5Support.relation(claimantCap, target2Cap, 0);

            // Expired claim on target2 must be pruned and war petition refused due to neutral (0) relation.
            feudal.putClaim(new CrownClaim(
                    claimant.id(), target2.id(), target2Cap.getId().uuid(), today - 50L, today - 1L, "SECESSION"));
            SecessionService.pruneClaims(data, feudal, today);
            h.assertTrue(feudal.claim(claimant.id(), target2.id()) == null, "Expired crown claim must be pruned");
            assertRejected(h, () -> PoliticsService.requestWar(petitioner, target2.id().toString()),
                    "Neutral target without an active crown claim must refuse NPC war petition");

            // Active 45-day claim on target1 allows NPC war petition even at neutral (0) relations.
            feudal.putClaim(new CrownClaim(
                    claimant.id(), target1.id(), target1Cap.getId().uuid(), today, today + 45L, "SECESSION"));
            var war = PoliticsService.requestWar(petitioner, target1.id().toString());
            h.assertTrue(war != null && war.attackerKingdom().equals(claimant.id())
                            && war.defenderKingdom().equals(target1.id()),
                    "Active crown claim must permit NPC war petition regardless of neutral relations");
            data.peace(war.id());
            h.succeed();
        } finally {
            feudal.removeClaim(claimant.id(), target1.id());
            feudal.removeClaim(claimant.id(), target2.id());
            remove(level, claimantCap, target1Cap, target2Cap);
        }
    }

    @GameTest(templateNamespace = NS, template = "empty", timeoutTicks = 200)
    public static void vassalHierarchyEnforcesDepthOneSplitsTwentyFivePercentTributeAndDeliversSuzerainCoins(
            GameTestHelper h) {
        ServerLevel level = h.getLevel();
        BlockPos base = nextOrigin(false);
        Village suzCap = village(level, "millenaire:norman", "SuzCap", base, 4, true);
        Village vasCap = village(level, "millenaire:byzantines", "VasCap", base.offset(300, 0, 0), 4, true);
        Village thirdCap = village(level, "millenaire:seljuk", "ThirdCap", base.offset(600, 0, 0), 4, false);
        try {
            KingdomSavedData data = new KingdomSavedData();
            FeudalSavedData feudal = new FeudalSavedData();
            FeudalConfig.Settings cfg = FeudalConfig.current();
            var suz = data.create("Suz " + UUID.randomUUID(), suzCap.getId().uuid());
            var vas = data.create("Vas " + UUID.randomUUID(), vasCap.getId().uuid());
            var third = data.create("Third " + UUID.randomUUID(), thirdCap.getId().uuid());
            data.startDay(3L, java.util.Map.of());

            VassalContract vc = VassalService.establishVassalage(level, data, feudal, vas.id(), suz.id(), 25, cfg);
            h.assertTrue(vc.tributePercent() == 25 && suz.id().equals(vc.suzerainKingdomId()),
                    "Vassal contract must bind vas -> suz at 25% tribute");
            assertRejected(h, () -> VassalService.establishVassalage(
                    level, data, feudal, third.id(), vas.id(), 25, cfg),
                    "A vassal cannot hold vassals of its own (max depth 1)");
            assertRejected(h, () -> VassalService.establishVassalage(
                    level, data, feudal, suz.id(), third.id(), 25, cfg),
                    "A suzerain holding vassals cannot become a vassal itself");
            assertRejected(h, () -> VassalService.establishVassalage(
                    level, data, feudal, vas.id(), third.id(), 25, cfg),
                    "A vassal cannot pledge to a second suzerain");

            long gross = EconomyService.grossDailyIncome(level, data, feudal, vas.id());
            long net = EconomyService.dailyIncome(level, data, feudal, vas.id());
            long expectedTribute = (gross * 25L) / 100L;
            h.assertTrue(gross == 20L && expectedTribute == 5L && net == 15L,
                    "Level 5 vassal capital must split 20 -> 15 net / 5 tribute, got gross="
                            + gross + " net=" + net);

            int loadedBefore = level.getChunkSource().getLoadedChunksCount();
            h.assertTrue(VassalService.runDay(level, data, feudal, 4L, cfg), "Vassal day runs once");
            TributeShipment ts = feudal.activeTributeForVassal(vas.id());
            h.assertTrue(ts != null && ts.amountDeniers() == 5L && ts.status() == TributeStatus.IN_TRANSIT,
                    "Day run must dispatch IN_TRANSIT tribute shipment of 5 deniers");
            h.assertTrue(level.getChunkSource().getLoadedChunksCount() == loadedBefore,
                    "Vassal daily tribute processing must never force-load chunks");

            // Complete shipment immediately without forcing chunks -> deposits into suzerain capital chest.
            feudal.putTributeShipment(new TributeShipment(ts.id(), ts.vassalKingdomId(), ts.suzerainKingdomId(),
                    ts.sourceCapitalId(), ts.destinationCapitalId(), ts.amountDeniers(), ts.dispatchedDay(),
                    ts.dispatchedTick(), level.getGameTime(), TributeStatus.IN_TRANSIT));
            VassalService.tick(level, data, feudal);
            h.assertTrue(feudal.tributeShipment(ts.id()).status() == TributeStatus.DELIVERED
                            && countDeniers(level, suzCap) == 5 && feudal.crownOwed(suz.id()) == 0L,
                    "Arrived tribute must deliver 5 physical deniers into suzerain capital chest");

            // Unloaded crownOwed queue test on thirdCap (unloaded chest) + release refund to vassal.
            feudal.addCrownOwed(third.id(), 17L);
            h.assertTrue(feudal.crownOwed(third.id()) == 17L, "Pending crownOwed queues cleanly");
            TributeShipment inFlight = new TributeShipment(UUID.randomUUID(), vas.id(), suz.id(),
                    vasCap.getId().uuid(), suzCap.getId().uuid(), 11L, 5L, level.getGameTime(),
                    level.getGameTime() + 10_000L, TributeStatus.IN_TRANSIT);
            feudal.putTributeShipment(inFlight);
            VassalService.releaseVassal(level, data, feudal, suz.id(), vas.id());
            h.assertTrue(feudal.vassalContract(vas.id()) == null
                            && feudal.tributeShipment(inFlight.id()).status() == TributeStatus.CANCELLED
                            && countDeniers(level, vasCap) == 11,
                    "Releasing vassal must cancel in-transit tribute and refund 11 deniers to vassal capital");
            h.succeed();
        } finally {
            remove(level, suzCap, vasCap, thirdCap);
        }
    }

    @GameTest(templateNamespace = NS, template = "empty", timeoutTicks = 400)
    public static void physicalTributeCaravanWalksCrossBorderRoadAndDropsExactCoinsOnAmbush(GameTestHelper h) {
        ServerLevel level = h.getLevel();
        BlockPos base = nextOrigin(false);
        Village vasCap = village(level, "millenaire:byzantines", "TribVasCap", base, 4, true);
        Village suzCap = village(level, "millenaire:norman", "TribSuzCap", base.offset(140, 0, 0), 4, true);
        KingdomSavedData data = KingdomSavedData.get(level);
        FeudalSavedData feudal = FeudalSavedData.get(level);
        FeudalConfig.Settings cfg = FeudalConfig.current();
        var vas = data.create("TribVas " + UUID.randomUUID(), vasCap.getId().uuid());
        var suz = data.create("TribSuz " + UUID.randomUUID(), suzCap.getId().uuid());
        RoadSegment road = new RoadSegment(UUID.randomUUID(), vas.id(), vasCap.getId().uuid(), suzCap.getId().uuid(),
                "millenaire:byzantines", "millenaire:byzantines_hamlet",
                List.of(new Waypoint(base.getX(), base.getZ()), new Waypoint(base.getX() + 140, base.getZ())),
                140, 140, Status.COMPLETED, 0L, 0L, 0L);
        RoadSavedData.get(level).addSegment(road);
        List<ChunkPos> forced = new ArrayList<>();
        for (int ox = -1; ox <= 2; ox++) {
            ChunkPos cp = new ChunkPos((base.getX() >> 4) + ox, base.getZ() >> 4);
            level.setChunkForced(cp.x, cp.z, true);
            forced.add(cp);
        }
        UUID shipmentId = UUID.randomUUID();
        BlockPos[] ambushPos = new BlockPos[1];
        try {
            VassalService.establishVassalage(level, data, feudal, vas.id(), suz.id(), 25, cfg);
            var route = RoadRouteSolver.tributeRoute(
                    level, vas.id(), suz.id(), vasCap.getId().uuid(), suzCap.getId().uuid());
            h.assertTrue(route != null && RoadRouteSolver.isContinuous(route.steps()),
                    "Cross-border tributeRoute must stitch completed vassal-suzerain road continuously");

            TributeShipment ts = new TributeShipment(shipmentId, vas.id(), suz.id(), vasCap.getId().uuid(),
                    suzCap.getId().uuid(), 128L, Math.max(0L, data.day()), level.getGameTime(),
                    level.getGameTime() + 12_000L, TributeStatus.IN_TRANSIT);
            feudal.putTributeShipment(ts);
            var caravan = MarchService.ensureTributeCaravan(level, ts);
            h.assertTrue(caravan != null && caravan.kind() == MarchSavedData.Kind.CARAVAN && caravan.squad() == 2,
                    "128-denier tribute caravan must spawn 2 pack mules along the cross-border road");

            var watcher = new Stage5Support.TestPlayer(level, "TribWatcher");
            watcher.setPos(base.getX() + 10.0, base.getY(), base.getZ() + 4.0);
            MarchRuntime.sync(level, List.of(watcher), Set.of(shipmentId));
            var party = MarchRuntime.entities(level, shipmentId);
            h.assertTrue(party.size() == 3 && MarchRuntime.countEntities(level, shipmentId) == 3
                            && party.get(1) instanceof Mule mule && mule.hasChest(),
                    "Materialized tribute caravan must hold 1 leader and 2 chested mules, got " + party.size());

            // Neither vassal ruler nor suzerain ruler may harm their own tribute caravan.
            var vasRuler = new Stage5Support.TestPlayer(level, "VasRuler");
            var suzRuler = new Stage5Support.TestPlayer(level, "SuzRuler");
            data.claimRule(vas.id(), vasRuler.getUUID(), "VasRuler", level.getGameTime());
            data.claimRule(suz.id(), suzRuler.getUUID(), "SuzRuler", level.getGameTime());
            Mule targetMule = (Mule) party.get(1);
            float startHp = targetMule.getHealth();
            targetMule.hurt(level.damageSources().playerAttack(vasRuler), 10.0f);
            targetMule.hurt(level.damageSources().playerAttack(suzRuler), 10.0f);
            h.assertTrue(targetMule.getHealth() == startHp,
                    "Neither vassal ruler nor suzerain ruler may damage a tribute caravan");

            // Lone bandit ambushes the tribute caravan -> AMBUSHED, exact 128 deniers dropped, Chronicle recorded.
            var bandit = new Stage5Support.TestPlayer(level, "TribBandit");
            BlockPos where = targetMule.blockPosition();
            ambushPos[0] = where;
            targetMule.hurt(level.damageSources().playerAttack(bandit), 1000.0f);

            h.assertTrue(feudal.tributeShipment(shipmentId).status() == TributeStatus.AMBUSHED
                            && MarchSavedData.get(level).march(shipmentId) == null
                            && MarchRuntime.countEntities(level, shipmentId) == 0,
                    "Ambushed tribute caravan must settle as AMBUSHED and leave the road");
            long dropped = level.getEntitiesOfClass(ItemEntity.class, new AABB(where).inflate(4))
                    .stream()
                    .mapToLong(e -> {
                        var st = e.getItem();
                        long v = st.is(ModItems.DENIER_OR.get()) ? org.millenaire.item.MoneyHelper.OR_VALUE
                                : st.is(ModItems.DENIER_ARGENT.get()) ? org.millenaire.item.MoneyHelper.ARGENT_VALUE
                                : st.is(ModItems.DENIER.get()) ? 1L : 0L;
                        return v * st.getCount();
                    })
                    .sum();
            h.assertTrue(dropped == 128L,
                    "Ambushed tribute caravan must drop exact 128 deniers, dropped " + dropped);
            var events = HistoryHooks.store(level)
                    .query(new HistoryStore.Query(vas.id(), HistoryEvent.Kind.STRATEGIC_BATTLE, 0, Long.MAX_VALUE, null, 8))
                    .events();
            h.assertTrue(events.stream().anyMatch(ev -> "TRIBUTE_CARAVAN_AMBUSH".equals(ev.facts().get("mode"))),
                    "Tribute ambush must record a TRIBUTE_CARAVAN_AMBUSH Chronicle event");
            h.succeed();
        } finally {
            if (ambushPos[0] != null)
                level.getEntitiesOfClass(ItemEntity.class, new AABB(ambushPos[0]).inflate(6)).forEach(Entity::discard);
            MarchService.removeCaravan(level, shipmentId);
            road.setStatus(Status.CANCELLED);
            forced.forEach(cp -> level.setChunkForced(cp.x, cp.z, false));
            feudal.removeVassalContract(vas.id());
            feudal.removeTributeShipment(shipmentId);
            remove(level, vasCap, suzCap);
        }
    }

    @GameTest(templateNamespace = NS, template = "empty", timeoutTicks = 200)
    public static void vassalCannotDeclareExternalWarAndSuzerainAutoDefendsOrBreachesWhenBusy(GameTestHelper h) {
        ServerLevel level = h.getLevel();
        BlockPos base = nextOrigin(false);
        Village suzCap = village(level, "millenaire:norman", "DefSuzCap", base, 4, false);
        Village vasCap = village(level, "millenaire:byzantines", "DefVasCap", base.offset(300, 0, 0), 4, false);
        Village enemy1Cap = village(level, "millenaire:seljuk", "DefEnemy1Cap", base.offset(700, 0, 0), 4, false);
        Village enemy2Cap = village(level, "millenaire:indian", "DefEnemy2Cap", base.offset(1100, 0, 0), 4, false);
        try {
            KingdomSavedData data = new KingdomSavedData();
            FeudalSavedData feudal = new FeudalSavedData();
            FeudalConfig.Settings cfg = FeudalConfig.current();
            var suz = data.create("DefSuz " + UUID.randomUUID(), suzCap.getId().uuid());
            var vas = data.create("DefVas " + UUID.randomUUID(), vasCap.getId().uuid());
            var enemy1 = data.create("DefE1 " + UUID.randomUUID(), enemy1Cap.getId().uuid());
            var enemy2 = data.create("DefE2 " + UUID.randomUUID(), enemy2Cap.getId().uuid());
            data.startDay(2L, java.util.Map.of());

            VassalService.establishVassalage(level, data, feudal, vas.id(), suz.id(), 25, cfg);
            assertRejected(h, () -> VassalService.declareExternalWarWithFeudalRules(
                    level, data, feudal, vas.id(), enemy1.id(), level.getGameTime(), cfg),
                    "Vassal kingdom must not be allowed to declare external war");
            assertRejected(h, () -> VassalService.declareExternalWarWithFeudalRules(
                    level, data, feudal, suz.id(), vas.id(), level.getGameTime(), cfg),
                    "Suzerain must not be allowed to declare war on its own vassal");

            // Truce between enemy1 and suzerain shields vassal from enemy1 attack.
            var truceWar = data.declareWar(enemy1.id(), suz.id(), level.getGameTime());
            data.peace(truceWar.id(), KingdomSavedData.RULER_PEACE_REASON, 10);
            assertRejected(h, () -> VassalService.declareExternalWarWithFeudalRules(
                    level, data, feudal, enemy1.id(), vas.id(), level.getGameTime(), cfg),
                    "Active truce with suzerain must shield vassal from war declaration");

            // Free suzerain intercepts external declaration against vassal.
            var intercepted = VassalService.declareExternalWarWithFeudalRules(
                    level, data, feudal, enemy2.id(), vas.id(), level.getGameTime(), cfg);
            h.assertTrue(intercepted.attackerKingdom().equals(enemy2.id())
                            && intercepted.defenderKingdom().equals(suz.id())
                            && feudal.vassalContract(vas.id()) != null,
                    "Free suzerain must intercept external war against vassal while keeping vassal contract");

            // Busy suzerain cannot intervene -> breach of protection dissolves contract and targets vassal directly.
            Village enemy3Cap = village(level, "millenaire:japanese", "DefEnemy3Cap", base.offset(1500, 0, 0), 4, false);
            try {
                var enemy3 = data.create("DefE3 " + UUID.randomUUID(), enemy3Cap.getId().uuid());
                var directWar = VassalService.declareExternalWarWithFeudalRules(
                        level, data, feudal, enemy3.id(), vas.id(), level.getGameTime(), cfg);
                h.assertTrue(directWar.attackerKingdom().equals(enemy3.id())
                                && directWar.defenderKingdom().equals(vas.id())
                                && feudal.vassalContract(vas.id()) == null,
                        "Busy suzerain breach must dissolve vassal contract and place war directly on vassal");
            } finally {
                remove(level, enemy3Cap);
            }
            h.succeed();
        } finally {
            remove(level, suzCap, vasCap, enemy1Cap, enemy2Cap);
        }
    }

    @GameTest(templateNamespace = NS, template = "empty", timeoutTicks = 200)
    public static void independenceWarCancelsTributeBlocksInstantPeaceAndWinsSovereigntyAfterHoldingOut(
            GameTestHelper h) {
        ServerLevel level = h.getLevel();
        BlockPos base = nextOrigin(false);
        Village suzCap = village(level, "millenaire:norman", "IndSuzCap", base, 4, true);
        Village vasCap = village(level, "millenaire:byzantines", "IndVasCap", base.offset(400, 0, 0), 4, true);
        KingdomSavedData data = KingdomSavedData.get(level);
        FeudalSavedData feudal = FeudalSavedData.get(level);
        FeudalConfig.Settings cfg = FeudalConfig.current();
        var suz = data.create("IndSuz " + UUID.randomUUID(), suzCap.getId().uuid());
        var vas = data.create("IndVas " + UUID.randomUUID(), vasCap.getId().uuid());
        UUID tributeId = UUID.randomUUID();
        try {
            long startDay = Math.max(0L, data.day());
            var suzRuler = new Stage5Support.TestPlayer(level, "IndSuzRuler");
            var vasRuler = new Stage5Support.TestPlayer(level, "IndVasRuler");
            Stage5Support.reputation(h, suzCap, suzRuler.getUUID(), 40_000);
            Stage5Support.reputation(h, vasCap, vasRuler.getUUID(), 40_000);
            data.claimRule(suz.id(), suzRuler.getUUID(), "IndSuzRuler", level.getGameTime());
            data.claimRule(vas.id(), vasRuler.getUUID(), "IndVasRuler", level.getGameTime());

            VassalService.establishVassalage(level, data, feudal, vas.id(), suz.id(), 25, cfg);
            feudal.putTributeShipment(new TributeShipment(tributeId, vas.id(), suz.id(), vasCap.getId().uuid(),
                    suzCap.getId().uuid(), 19L, startDay, level.getGameTime(),
                    level.getGameTime() + 12_000L, TributeStatus.IN_TRANSIT));

            var war = PoliticsService.declareWar(vasRuler, suz.id().toString());
            h.assertTrue(war.attackerKingdom().equals(suz.id()) && war.defenderKingdom().equals(vas.id())
                            && feudal.isIndependenceWar(war.id()),
                    "Independence war must place suzerain as attacker and vassal as defender");
            h.assertTrue(feudal.vassalContract(vas.id()) == null
                            && feudal.tributeShipment(tributeId).status() == TributeStatus.CANCELLED
                            && countDeniers(level, vasCap) == 19,
                    "Declaring independence war must cancel and refund in-transit tribute back to vassal");
            CrownClaim claim = feudal.activeClaim(suz.id(), vas.id(), startDay);
            h.assertTrue(claim != null && "INDEPENDENCE_WAR".equals(claim.reason()),
                    "Suzerain must receive an INDEPENDENCE_WAR crown claim");

            // Defending vassal cannot exploit instant peace to end its own independence war.
            h.assertTrue(PoliticsService.peace(vasRuler) == PoliticsService.PeaceResult.OFFERED
                            && data.war(war.id()).status() == KingdomSavedData.WarStatus.ACTIVE,
                    "Defending vassal calling peace must only OFFER peace, not end the independence war instantly");

            long winDay = Math.max(startDay, data.warClock(war.id()).startDay()) + cfg.independenceHoldDays();
            VassalService.reconcileVassals(level, data, feudal, winDay, cfg);
            h.assertTrue(data.war(war.id()).status() == KingdomSavedData.WarStatus.PEACE
                            && !feudal.isIndependenceWar(war.id())
                            && feudal.claim(suz.id(), vas.id()) == null
                            && data.truceUntil(vas.id(), suz.id()) >= startDay + cfg.independenceTruceDays(),
                    "Holding out for independenceHoldDays must end war in peace, clear suzerain claim, and grant truce");
            h.succeed();
        } finally {
            feudal.removeVassalContract(vas.id());
            feudal.removeTributeShipment(tributeId);
            feudal.removeClaim(suz.id(), vas.id());
            remove(level, suzCap, vasCap);
        }
    }

    @GameTest(templateNamespace = NS, template = "empty", timeoutTicks = 200)
    public static void atlasViewsExposeVassalSuzerainLinksAndUpdateRevisionFingerprint(GameTestHelper h) {
        ServerLevel level = h.getLevel();
        BlockPos base = nextOrigin(false);
        Village suzCap = village(level, "millenaire:norman", "AtlasSuzCap", base, 4, false);
        Village vasCap = village(level, "millenaire:byzantines", "AtlasVasCap", base.offset(300, 0, 0), 4, false);
        boolean oldPublic = AtlasConfig.PUBLIC.get();
        KingdomSavedData data = KingdomSavedData.get(level);
        FeudalSavedData feudal = FeudalSavedData.get(level);
        var suz = data.create("AtlasSuz " + UUID.randomUUID(), suzCap.getId().uuid());
        var vas = data.create("AtlasVas " + UUID.randomUUID(), vasCap.getId().uuid());
        try {
            AtlasConfig.PUBLIC.set(true);
            var observer = new Stage5Support.TestPlayer(level, "VassalAtlasObs");
            var atlasReq = new ChronicleRequestPayload(UUID.randomUUID(), 1, "ATLAS", Optional.empty(), "", 0,
                    Long.MAX_VALUE, Optional.empty(), "", Optional.empty(), Optional.empty());
            String revBefore = AtlasViews.build(observer, atlasReq).getString("revision");

            int loadedBefore = level.getChunkSource().getLoadedChunksCount();
            VassalService.establishVassalage(level, data, feudal, vas.id(), suz.id(), 25, FeudalConfig.current());
            var atlasAfter = AtlasViews.build(observer, atlasReq);
            String revAfter = atlasAfter.getString("revision");
            h.assertTrue(!revBefore.equals(revAfter),
                    "Establishing vassalage must update AtlasViews revision fingerprint");
            h.assertTrue(atlasAfter.getList("vassals", 10).stream()
                            .anyMatch(t -> vas.id().equals(((CompoundTag) t).getUUID("vassal"))
                                    && suz.id().equals(((CompoundTag) t).getUUID("suzerain"))),
                    "ATLAS view must list active vassal-suzerain links");

            var vasInfo = AtlasViews.build(observer, new ChronicleRequestPayload(UUID.randomUUID(), 1, "INFO",
                    Optional.of(vas.id()), "", 0, Long.MAX_VALUE, Optional.empty(), "",
                    Optional.empty(), Optional.empty())).getCompound("info");
            var suzInfo = AtlasViews.build(observer, new ChronicleRequestPayload(UUID.randomUUID(), 1, "INFO",
                    Optional.of(suz.id()), "", 0, Long.MAX_VALUE, Optional.empty(), "",
                    Optional.empty(), Optional.empty())).getCompound("info");
            h.assertTrue(suz.id().equals(vasInfo.getUUID("suzerain")) && vasInfo.getInt("tributePercent") == 25
                            && suzInfo.getList("vassals", 10).size() == 1,
                    "INFO view must expose suzerain/tributePercent on vassal and vassals list on suzerain");
            h.assertTrue(level.getChunkSource().getLoadedChunksCount() == loadedBefore,
                    "Vassal AtlasViews must never force-load chunks");
            h.succeed();
        } finally {
            AtlasConfig.PUBLIC.set(oldPublic);
            feudal.removeVassalContract(vas.id());
            remove(level, suzCap, vasCap);
        }
    }

    @GameTest(templateNamespace = NS, template = "empty", timeoutTicks = 200)
    public static void defensivePactLifecycleBlocksPartnerWarTriggersVanguardShieldOrSubsidyAndPenalizesBreach(
            GameTestHelper h) {
        ServerLevel level = h.getLevel();
        BlockPos base = nextOrigin(false);
        Village aCap = village(level, "millenaire:norman", "PactACap", base, 4, false);
        Village vanguardCap = village(level, "millenaire:byzantines", "PactVanCap", base.offset(300, 0, 0), 4, false);
        Village peerCap = village(level, "millenaire:seljuk", "PactPeerCap", base.offset(600, 0, 0), 4, false);
        Village att1Cap = village(level, "millenaire:indian", "PactAtt1Cap", base.offset(900, 0, 0), 4, false);
        Village att2Cap = village(level, "millenaire:japanese", "PactAtt2Cap", base.offset(1200, 0, 0), 4, false);
        try {
            AutonomySupport.raider(vanguardCap);
            AutonomySupport.raider(vanguardCap);
            KingdomSavedData data = new KingdomSavedData();
            FeudalSavedData feudal = new FeudalSavedData();
            FeudalConfig.Settings cfg = FeudalConfig.current();
            var a = data.create("PactA " + UUID.randomUUID(), aCap.getId().uuid());
            var van = data.create("PactVan " + UUID.randomUUID(), vanguardCap.getId().uuid());
            var peer = data.create("PactPeer " + UUID.randomUUID(), peerCap.getId().uuid());
            var att1 = data.create("PactAtt1 " + UUID.randomUUID(), att1Cap.getId().uuid());
            var att2 = data.create("PactAtt2 " + UUID.randomUUID(), att2Cap.getId().uuid());
            data.startDay(2L, java.util.Map.of());

            Stage5Support.relation(aCap, vanguardCap, 50);
            Stage5Support.relation(aCap, peerCap, 50);
            Stage5Support.relation(peerCap, att2Cap, 20);

            var out1 = FeudalDiplomacyService.proposeDefensivePact(level, data, feudal, a.id(), van.id(), true, cfg);
            h.assertTrue(out1.resolution() == FeudalDiplomacyService.Resolution.EXECUTED
                            && FeudalDiplomacyService.hasActivePact(feudal, a.id(), van.id(), 2L),
                    "Friendly NPC kingdom must accept defensive pact");
            assertRejected(h, () -> VassalService.declareExternalWarWithFeudalRules(
                    level, data, feudal, a.id(), van.id(), level.getGameTime(), cfg),
                    "Defensive pact must block direct war declaration between allies");

            // Stronger free ally (vanguardCap has 2 raiders) intercepts external war declaration.
            var intercepted = VassalService.declareExternalWarWithFeudalRules(
                    level, data, feudal, att1.id(), a.id(), level.getGameTime(), cfg);
            h.assertTrue(intercepted.attackerKingdom().equals(att1.id())
                            && intercepted.defenderKingdom().equals(van.id()),
                    "Stronger defensive pact ally must intercept as vanguard defender");

            // Equal-strength ally (peer) does not intercept; instead condemns attacker (-30), gets claim, and pays 20% subsidy.
            var peerOut = FeudalDiplomacyService.proposeDefensivePact(level, data, feudal, a.id(), peer.id(), true, cfg);
            h.assertTrue(peerOut.resolution() == FeudalDiplomacyService.Resolution.EXECUTED,
                    "Second defensive pact within limit (2) must execute");
            data.peace(intercepted.id(), KingdomSavedData.RULER_PEACE_REASON, 10);
            feudal.removePact(a.id(), van.id());

            int relBefore = peerCap.getRelation(att2Cap.getId());
            var directWar = VassalService.declareExternalWarWithFeudalRules(
                    level, data, feudal, att2.id(), a.id(), level.getGameTime(), cfg);
            h.assertTrue(directWar.defenderKingdom().equals(a.id())
                            && peerCap.getRelation(att2Cap.getId()) == relBefore - 30
                            && feudal.activeClaim(att2.id(), peer.id(), 2L) == null
                            && feudal.activeClaim(peer.id(), att2.id(), 2L) != null,
                    "Non-vanguard pact ally must condemn attacker (-30) and gain a DEFENSIVE_PACT_ALLY claim");
            long grossPeer = EconomyService.grossDailyIncome(level, data, feudal, peer.id());
            long netPeer = EconomyService.dailyIncome(level, data, feudal, peer.id());
            h.assertTrue(grossPeer == 20L && netPeer == 16L,
                    "Peaceful ally of a defending pact partner must send 20% subsidy (20 -> 16), got " + netPeer);

            // Breaking pact imposes -25 relation and 5-day truce.
            int allyRelBeforeBreak = aCap.getRelation(peerCap.getId());
            FeudalDiplomacyService.breakDefensivePact(level, data, feudal, a.id(), peer.id());
            h.assertTrue(!FeudalDiplomacyService.hasActivePact(feudal, a.id(), peer.id(), 2L)
                            && aCap.getRelation(peerCap.getId()) == allyRelBeforeBreak - 25
                            && data.truceUntil(a.id(), peer.id()) >= 7L,
                    "Breaking defensive pact must apply -25 relation penalty and 5-day truce");
            h.succeed();
        } finally {
            remove(level, aCap, vanguardCap, peerCap, att1Cap, att2Cap);
        }
    }

    @GameTest(templateNamespace = NS, template = "empty", timeoutTicks = 200)
    public static void diplomaticVassalageOffersAndProtectionRequestsRespectPowerRelationsAndHierarchy(
            GameTestHelper h) {
        ServerLevel level = h.getLevel();
        BlockPos base = nextOrigin(false);
        Village suzCap = raidingVillage(level, "DipSuzCap", base, 4);
        Village suzSub = village(level, "millenaire:norman", "DipSuzSub", base.offset(120, 0, 0), 2, false);
        Village vasCap = village(level, "millenaire:byzantines", "DipVasCap", base.offset(300, 0, 0), 2, false);
        Village thirdCap = village(level, "millenaire:seljuk", "DipThirdCap", base.offset(600, 0, 0), 2, false);
        Village foeCap = village(level, "millenaire:indian", "DipFoeCap", base.offset(900, 0, 0), 2, false);
        try {
            AutonomySupport.raider(suzCap);
            AutonomySupport.raider(suzCap);
            AutonomySupport.raider(suzCap);
            KingdomSavedData data = new KingdomSavedData();
            FeudalSavedData feudal = new FeudalSavedData();
            FeudalConfig.Settings cfg = FeudalConfig.current();
            var suz = data.create("DipSuz " + UUID.randomUUID(), suzCap.getId().uuid());
            data.attach(suz.id(), suzSub.getId().uuid());
            var vas = data.create("DipVas " + UUID.randomUUID(), vasCap.getId().uuid());
            var third = data.create("DipThird " + UUID.randomUUID(), thirdCap.getId().uuid());
            var foe = data.create("DipFoe " + UUID.randomUUID(), foeCap.getId().uuid());
            data.startDay(2L, java.util.Map.of());

            Stage5Support.relation(suzCap, vasCap, -10);
            var refused = FeudalDiplomacyService.offerVassalage(level, data, feudal, suz.id(), vas.id(), 25, false, cfg);
            h.assertTrue(refused.resolution() == FeudalDiplomacyService.Resolution.REFUSED,
                    "Hostile NPC must refuse diplomatic vassalage offer");

            Stage5Support.relation(suzCap, vasCap, 50);
            var accepted = FeudalDiplomacyService.offerVassalage(level, data, feudal, suz.id(), vas.id(), 25, true, cfg);
            h.assertTrue(accepted.resolution() == FeudalDiplomacyService.Resolution.EXECUTED
                            && feudal.vassalContract(vas.id()) != null,
                    "Friendly weaker NPC must accept diplomatic vassalage offer from stronger kingdom");

            // Protection request rejected while at war.
            var war = data.declareWar(foe.id(), third.id(), level.getGameTime());
            Stage5Support.relation(suzCap, thirdCap, 20);
            assertRejected(h, () -> FeudalDiplomacyService.requestProtection(
                    level, data, feudal, third.id(), suz.id(), 25, true, cfg),
                    "Kingdom currently at war must be barred from requesting vassal protection");
            data.peace(war.id(), KingdomSavedData.RULER_PEACE_REASON, 1);

            int relBefore = suzCap.getRelation(thirdCap.getId());
            var prot = FeudalDiplomacyService.requestProtection(
                    level, data, feudal, third.id(), suz.id(), 25, true, cfg);
            h.assertTrue(prot.resolution() == FeudalDiplomacyService.Resolution.EXECUTED
                            && feudal.vassalContract(third.id()) != null
                            && suzCap.getRelation(thirdCap.getId()) == relBefore + 10,
                    "Peaceful kingdom's protection request must succeed with +10 goodwill");

            // Player proposal + accept/refuse round-trip.
            var suzRuler = new Stage5Support.TestPlayer(level, "DipSuzRuler");
            data.claimRule(suz.id(), suzRuler.getUUID(), "DipSuzRuler", level.getGameTime());
            var propOut = FeudalDiplomacyService.requestProtection(
                    level, data, feudal, foe.id(), suz.id(), 25, false, cfg);
            h.assertTrue(propOut.resolution() == FeudalDiplomacyService.Resolution.PROPOSED
                            && propOut.proposal() != null,
                    "Proposal to player-ruled kingdom must stay pending until answered");
            FeudalDiplomacyService.acceptProposal(level, data, feudal, suz.id(), propOut.proposal().id(), cfg);
            h.assertTrue(feudal.vassalContract(foe.id()) != null && feudal.proposal(propOut.proposal().id()) == null,
                    "Accepting protection proposal must establish vassal contract and remove proposal");
            h.succeed();
        } finally {
            remove(level, suzCap, suzSub, vasCap, thirdCap, foeCap);
        }
    }

    @GameTest(templateNamespace = NS, template = "empty", timeoutTicks = 200)
    public static void peaceTableWhitePeaceAndWarReparationsConserveCoinsLoadedAndUnloaded(GameTestHelper h) {
        ServerLevel level = h.getLevel();
        BlockPos base = nextOrigin(false);
        Village aCap = village(level, "millenaire:norman", "RepACap", base, 4, true);
        Village bCap = village(level, "millenaire:byzantines", "RepBCap", base.offset(300, 0, 0), 4, true);
        Village uCap = village(level, "millenaire:seljuk", "RepUCap", base.offset(600, 0, 0), 4, false);
        Village vCap = village(level, "millenaire:indian", "RepVCap", base.offset(900, 0, 0), 4, true);
        try {
            seedCoin(level, aCap);
            seedCoin(level, aCap); // ensure >= 64 coins -> overwrite with 128 below
            ChestBlockEntity chestA = (ChestBlockEntity) level.getBlockEntity(
                    aCap.getTownhall().getInventory().getChestPositions().getFirst());
            chestA.setItem(0, new ItemStack(ModItems.DENIER_ARGENT.get(), 2));
            chestA.setChanged();

            KingdomSavedData data = KingdomSavedData.get(level);
            FeudalSavedData feudal = new FeudalSavedData();
            FeudalConfig.Settings cfg = FeudalConfig.current();
            var a = data.create("RepA " + UUID.randomUUID(), aCap.getId().uuid());
            var b = data.create("RepB " + UUID.randomUUID(), bCap.getId().uuid());
            var u = data.create("RepU " + UUID.randomUUID(), uCap.getId().uuid());
            var v = data.create("RepV " + UUID.randomUUID(), vCap.getId().uuid());
            if (data.day() < 5L)
                data.startDay(5L, java.util.Map.of());
            long dayNow = Math.max(5L, data.day());

            // Case A: loaded NPC payer pays 80 deniers immediately -> exact conservation (128 -> 48, 0 -> 80).
            var war1 = data.declareWar(a.id(), b.id(), level.getGameTime());
            var rep1 = new PeaceProposal(war1.id(), a.id(), PeaceTermKind.WAR_REPARATIONS, b.id(), 80L, null, 0, dayNow);
            var out1 = FeudalDiplomacyService.proposePeaceTerms(level, data, feudal, a.id(), rep1, true, cfg);
            h.assertTrue(out1.resolution() == FeudalDiplomacyService.Resolution.EXECUTED
                            && countDeniers(level, aCap) == 48 && countDeniers(level, bCap) == 80
                            && feudal.reparation(a.id()) == null,
                    "Loaded war reparations must transfer exact coins (a=" + countDeniers(level, aCap)
                            + ", b=" + countDeniers(level, bCap) + ")");

            // Case B: unloaded payer creates ReparationObligation garnished daily (no invented coins).
            var war2 = data.declareWar(u.id(), v.id(), level.getGameTime());
            var rep2 = new PeaceProposal(war2.id(), u.id(), PeaceTermKind.WAR_REPARATIONS, v.id(), 80L, null, 0, dayNow);
            var out2 = FeudalDiplomacyService.proposePeaceTerms(level, data, feudal, u.id(), rep2, true, cfg);
            h.assertTrue(out2.resolution() == FeudalDiplomacyService.Resolution.EXECUTED
                            && countDeniers(level, vCap) == 0
                            && feudal.reparation(u.id()) != null
                            && feudal.reparation(u.id()).remainingDeniers() == 80L,
                    "Unloaded payer reparations must record durable debt without inventing coins");
            FeudalDiplomacyService.runDay(level, data, feudal, dayNow + 1L, cfg);
            h.assertTrue(feudal.reparation(u.id()).remainingDeniers() == 70L
                            && countDeniers(level, vCap) == 10,
                    "Daily garnishment must collect 50% (10 deniers) from level 5 payer to beneficiary");

            // Case C: White Peace by attacker executes immediately.
            var war3 = data.declareWar(a.id(), v.id(), level.getGameTime());
            var wp = new PeaceProposal(war3.id(), a.id(), PeaceTermKind.WHITE_PEACE, null, 0L, null, 0, dayNow + 1L);
            var out3 = FeudalDiplomacyService.proposePeaceTerms(level, data, feudal, a.id(), wp, true, cfg);
            h.assertTrue(out3.resolution() == FeudalDiplomacyService.Resolution.EXECUTED
                            && data.war(war3.id()).status() == KingdomSavedData.WarStatus.PEACE,
                    "White peace by attacker must execute immediately");
            h.succeed();
        } finally {
            remove(level, aCap, bCap, uCap, vCap);
        }
    }

    @GameTest(templateNamespace = NS, template = "empty", timeoutTicks = 200)
    public static void peaceTableTerritoryCessionAtomicallyTransfersBorderVillageUpdatesLoyaltyAndChronicle(
            GameTestHelper h) {
        ServerLevel level = h.getLevel();
        BlockPos base = nextOrigin(false);
        Village winCap = village(level, "millenaire:norman", "CedeWinCap", base, 4, true);
        Village loseCap = village(level, "millenaire:byzantines", "CedeLoseCap", base.offset(500, 0, 0), 4, false);
        Village border = village(level, "millenaire:byzantines", "CedeBorder", base.offset(300, 0, 0), 2, false);
        KingdomSavedData data = KingdomSavedData.get(level);
        FeudalSavedData feudal = FeudalSavedData.get(level);
        FeudalConfig.Settings cfg = FeudalConfig.current();
        try {
            AutonomySupport.raider(winCap);
            AutonomySupport.raider(winCap);
            var win = data.create("CedeWin " + UUID.randomUUID(), winCap.getId().uuid());
            var lose = data.create("CedeLose " + UUID.randomUUID(), loseCap.getId().uuid());
            data.attach(lose.id(), border.getId().uuid());
            var winRuler = new Stage5Support.TestPlayer(level, "CedeWinRuler");
            Stage5Support.reputation(h, winCap, winRuler.getUUID(), 40_000);
            data.claimRule(win.id(), winRuler.getUUID(), "CedeWinRuler", level.getGameTime());

            long day = Math.max(4L, data.day());
            var war = data.declareWar(win.id(), lose.id(), level.getGameTime());
            feudal.putPeaceProposal(new PeaceProposal(war.id(), lose.id(), PeaceTermKind.CEDE_TERRITORY,
                    win.id(), 0L, border.getId().uuid(), 0, day));
            War ended = FeudalDiplomacyService.acceptPeaceTerms(level, data, feudal, win.id(), war.id(), cfg);
            h.assertTrue(ended.status() == KingdomSavedData.WarStatus.PEACE
                            && win.id().equals(data.owner(border.getId().uuid()))
                            && feudal.villageState(border.getId().uuid()).loyalty() == cfg.conqueredInitialLoyalty()
                            && feudal.activeClaim(lose.id(), win.id(), Math.max(0L, data.day())) != null
                            && "CEDED_TERRITORY".equals(
                                    feudal.activeClaim(lose.id(), win.id(), Math.max(0L, data.day())).reason()),
                    "Territory cession must transfer village atomically, set conqueredInitialLoyalty, and grant CEDED_TERRITORY claim");
            var inc = HistoryHooks.store(level)
                    .query(new HistoryStore.Query(win.id(), HistoryEvent.Kind.INCORPORATION, 0, Long.MAX_VALUE, null, 8))
                    .events();
            h.assertTrue(inc.stream().anyMatch(ev -> "PEACE_CESSION".equals(ev.reason())
                            && "CEDED".equals(ev.outcome()) && ev.realms().size() == 2),
                    "Chronicle must record PEACE_CESSION / CEDED with both realms");
            h.succeed();
        } finally {
            remove(level, winCap, loseCap, border);
        }
    }

    @GameTest(templateNamespace = NS, template = "empty", timeoutTicks = 200)
    public static void peaceTableForcedVassalizationSubjugatesDefeatedRealmReleasesSubVassalsAndGrantsTruce(
            GameTestHelper h) {
        ServerLevel level = h.getLevel();
        BlockPos base = nextOrigin(false);
        Village winCap = village(level, "millenaire:norman", "SubWinCap", base, 4, false);
        Village loseCap = village(level, "millenaire:byzantines", "SubLoseCap", base.offset(400, 0, 0), 4, false);
        Village subCap = village(level, "millenaire:seljuk", "SubSubCap", base.offset(800, 0, 0), 2, false);
        Village allyCap = village(level, "millenaire:indian", "SubAllyCap", base.offset(1200, 0, 0), 2, false);
        try {
            KingdomSavedData data = new KingdomSavedData();
            FeudalSavedData feudal = new FeudalSavedData();
            FeudalConfig.Settings cfg = FeudalConfig.current();
            var win = data.create("SubWin " + UUID.randomUUID(), winCap.getId().uuid());
            var lose = data.create("SubLose " + UUID.randomUUID(), loseCap.getId().uuid());
            var sub = data.create("SubSub " + UUID.randomUUID(), subCap.getId().uuid());
            var ally = data.create("SubAlly " + UUID.randomUUID(), allyCap.getId().uuid());
            data.startDay(5L, java.util.Map.of());

            VassalService.establishVassalage(level, data, feudal, sub.id(), lose.id(), 25, cfg);
            feudal.putPact(new DefensivePact(Pair.of(lose.id(), ally.id()), 5L, 35L));

            var winRuler = new Stage5Support.TestPlayer(level, "SubWinRuler");
            var loseRuler = new Stage5Support.TestPlayer(level, "SubLoseRuler");
            data.claimRule(win.id(), winRuler.getUUID(), "SubWinRuler", level.getGameTime());
            data.claimRule(lose.id(), loseRuler.getUUID(), "SubLoseRuler", level.getGameTime());

            var war = data.declareWar(win.id(), lose.id(), level.getGameTime());
            var prop = new PeaceProposal(war.id(), win.id(), PeaceTermKind.FORCED_VASSALIZATION,
                    win.id(), 0L, null, 25, 5L);
            var out = FeudalDiplomacyService.proposePeaceTerms(level, data, feudal, win.id(), prop, true, cfg);
            h.assertTrue(out.resolution() == FeudalDiplomacyService.Resolution.PROPOSED,
                    "Proposal to ruled loser waits for acceptance");
            FeudalDiplomacyService.acceptPeaceTerms(level, data, feudal, lose.id(), war.id(), cfg);

            h.assertTrue(data.war(war.id()).status() == KingdomSavedData.WarStatus.PEACE
                            && feudal.vassalContract(lose.id()) != null
                            && feudal.vassalContract(lose.id()).suzerainKingdomId().equals(win.id())
                            && feudal.vassalContract(sub.id()) == null
                            && feudal.pact(lose.id(), ally.id()) == null
                            && data.truceUntil(win.id(), lose.id()) >= 5L + cfg.independenceTruceDays(),
                    "Forced vassalization must subjugate loser, release sub-vassal, dissolve pacts, and grant truce");
            h.succeed();
        } finally {
            remove(level, winCap, loseCap, subCap, allyCap);
        }
    }

    @GameTest(templateNamespace = NS, template = "empty", timeoutTicks = 200)
    public static void npcDiplomacyAutonomyFormsPactsSeeksProtectionAndExposesPactsInAtlasViews(GameTestHelper h) {
        ServerLevel level = h.getLevel();
        BlockPos base = nextOrigin(false);
        Village aCap = village(level, "millenaire:norman", "AutoACap", base, 4, false);
        Village bCap = village(level, "millenaire:byzantines", "AutoBCap", base.offset(300, 0, 0), 4, false);
        boolean oldPublic = AtlasConfig.PUBLIC.get();
        KingdomSavedData data = KingdomSavedData.get(level);
        FeudalSavedData feudal = FeudalSavedData.get(level);
        FeudalConfig.Settings cfg = FeudalConfig.current();
        var a = data.create("AutoA " + UUID.randomUUID(), aCap.getId().uuid());
        var b = data.create("AutoB " + UUID.randomUUID(), bCap.getId().uuid());
        try {
            AtlasConfig.PUBLIC.set(true);
            long day = Math.max(0L, data.day());
            Stage5Support.relation(aCap, bCap, 50);

            var observer = new Stage5Support.TestPlayer(level, "PactAtlasObs");
            var atlasReq = new ChronicleRequestPayload(UUID.randomUUID(), 1, "ATLAS", Optional.empty(), "", 0,
                    Long.MAX_VALUE, Optional.empty(), "", Optional.empty(), Optional.empty());
            String revBefore = AtlasViews.build(observer, atlasReq).getString("revision");

            int loadedBefore = level.getChunkSource().getLoadedChunksCount();
            for (int seed = 0; seed < 60 && !FeudalDiplomacyService.hasActivePact(feudal, a.id(), b.id(), day); seed++) {
                FeudalDiplomacyService.evaluateNpcAutonomy(
                        level, data, feudal, day, RandomSource.create(seed),
                        com.millenairekingdoms.autonomy.AutonomyConfig.current(), cfg);
            }
            h.assertTrue(FeudalDiplomacyService.hasActivePact(feudal, a.id(), b.id(), day),
                    "evaluateNpcAutonomy must deterministically form a defensive pact between friendly NPC kingdoms");
            var atlasAfter = AtlasViews.build(observer, atlasReq);
            String revAfter = atlasAfter.getString("revision");
            h.assertTrue(!revBefore.equals(revAfter),
                    "Active defensive pact must update AtlasViews revision fingerprint");
            h.assertTrue(atlasAfter.getList("pacts", 10).stream()
                            .anyMatch(t -> {
                                CompoundTag ct = (CompoundTag) t;
                                UUID ka = ct.getUUID("kingdomA");
                                UUID kb = ct.getUUID("kingdomB");
                                return (ka.equals(a.id()) && kb.equals(b.id()))
                                        || (ka.equals(b.id()) && kb.equals(a.id()));
                            }),
                    "ATLAS view must list active defensive pact");
            var infoA = AtlasViews.build(observer, new ChronicleRequestPayload(UUID.randomUUID(), 1, "INFO",
                    Optional.of(a.id()), "", 0, Long.MAX_VALUE, Optional.empty(), "",
                    Optional.empty(), Optional.empty())).getCompound("info");
            h.assertTrue(infoA.getList("pacts", 10).size() == 1,
                    "INFO view must expose active defensive pact for member kingdom");
            h.assertTrue(level.getChunkSource().getLoadedChunksCount() == loadedBefore,
                    "NPC diplomacy autonomy and AtlasViews must never force-load chunks");
            h.succeed();
        } finally {
            AtlasConfig.PUBLIC.set(oldPublic);
            feudal.removePact(a.id(), b.id());
            remove(level, aCap, bCap);
        }
    }

    private static int countDeniers(ServerLevel level, Village village) {
        int total = 0;
        for (BlockPos cp : village.getTownhall().getInventory().getChestPositions()) {
            ChestBlockEntity chest = (ChestBlockEntity) level.getBlockEntity(cp);
            if (chest == null)
                continue;
            for (int slot = 0; slot < chest.getContainerSize(); slot++) {
                ItemStack stack = chest.getItem(slot);
                if (stack.is(ModItems.DENIER.get()))
                    total += stack.getCount();
                else if (stack.is(ModItems.DENIER_ARGENT.get()))
                    total += stack.getCount() * 64;
                else if (stack.is(ModItems.DENIER_OR.get()))
                    total += stack.getCount() * 4096;
            }
        }
        return total;
    }

    private static void assertRejected(GameTestHelper h, Runnable action, String message) {
        boolean rejected = false;
        try {
            action.run();
        } catch (KingdomException expected) {
            rejected = true;
        }
        h.assertTrue(rejected, message);
    }

    // ---------------------------------------------------------------- fixtures

    private static BlockPos nextOrigin(boolean read) {
        int x = ((read || RoyalShipmentSupport.read()) ? 1_800_000 : 1_600_000) + NEXT.incrementAndGet() * 4096;
        return new BlockPos(x, -50, 80_000);
    }

    private static Village raidingVillage(ServerLevel level, String name, BlockPos origin, int townHallPlanLevel) {
        var plan = ModCultures.getAllBuildingPlans().values().stream()
                .filter(p -> p.id().toString().equals("millenaire:byzantines/archives_a_0"))
                .findFirst()
                .orElseThrow();
        var type = AutonomySupport.raidingType();
        Village v = new Village(VillageId.random(), type.culture(), type.id(), origin);
        v.setVillageName(name);
        BuildingInstance hall = new BuildingInstance(BuildingId.random(), plan.id(), origin, Rotation.NONE,
                BuildingInstance.Status.COMPLETE, null, "a", townHallPlanLevel);
        hall.resolveSpecialPoints(plan);
        hall.initInventory();
        v.addBuilding(hall);
        v.setActive(false);
        VillageSavedData.get(level).getVillageManager().addVillage(v);
        return v;
    }

    private static Village village(ServerLevel level, String cultureId, String name, BlockPos origin,
            int townHallPlanLevel, boolean loadChests) {
        var plan = ModCultures.getAllBuildingPlans().values().stream()
                .filter(p -> p.id().toString().equals("millenaire:byzantines/archives_a_0"))
                .findFirst()
                .orElseThrow();
        var culture = ResourceLocation.parse(cultureId);
        var type = ModCultures.getAllVillageTypes().values().stream()
                .filter(t -> t.culture().equals(culture) && !t.loneBuilding() && !t.playerControlled())
                .findFirst()
                .orElseThrow();
        Village v = new Village(VillageId.random(), type.culture(), type.id(), origin);
        v.setVillageName(name);
        BuildingInstance hall = new BuildingInstance(BuildingId.random(), plan.id(), origin, Rotation.NONE,
                BuildingInstance.Status.COMPLETE, null, "a", townHallPlanLevel);
        hall.resolveSpecialPoints(plan);
        hall.initInventory();
        v.addBuilding(hall);
        if (loadChests) {
            level.getChunkAt(origin);
            for (BlockPos cp : hall.getInventory().getChestPositions()) {
                level.getChunkAt(cp);
                level.setBlock(cp, Blocks.CHEST.defaultBlockState(), 2);
            }
            v.setNoProjectsLeftUntil(Long.MAX_VALUE);
            v.setActive(true);
            hall.getInventory().loadChunks(level);
        } else {
            v.setActive(false);
        }
        VillageSavedData.get(level).getVillageManager().addVillage(v);
        return v;
    }

    private static void seedCoin(ServerLevel level, Village capital) {
        BlockPos chestPos = capital.getTownhall().getInventory().getChestPositions().getFirst();
        ChestBlockEntity chest = (ChestBlockEntity) level.getBlockEntity(chestPos);
        if (chest != null) {
            chest.setItem(0, new ItemStack(ModItems.DENIER_ARGENT.get(), 1));
            chest.setChanged();
        }
    }

    private static void remove(ServerLevel level, Village... villages) {
        var manager = VillageSavedData.get(level).getVillageManager();
        for (Village v : villages) {
            if (v != null)
                manager.removeVillage(v.getId());
        }
    }
}
