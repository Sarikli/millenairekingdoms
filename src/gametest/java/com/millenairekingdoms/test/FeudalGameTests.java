package com.millenairekingdoms.test;

import com.millenairekingdoms.atlas.AtlasConfig;
import com.millenairekingdoms.atlas.AtlasViews;
import com.millenairekingdoms.economy.EconomyService;
import com.millenairekingdoms.feudal.AuthorityService;
import com.millenairekingdoms.feudal.FeudalConfig;
import com.millenairekingdoms.feudal.FeudalSavedData;
import com.millenairekingdoms.feudal.FeudalSavedData.CrownClaim;
import com.millenairekingdoms.feudal.FeudalSavedData.DefensivePact;
import com.millenairekingdoms.feudal.FeudalSavedData.Fief;
import com.millenairekingdoms.feudal.FeudalSavedData.VassalContract;
import com.millenairekingdoms.feudal.FeudalSavedData.VillageLoyaltyState;
import com.millenairekingdoms.feudal.FiefService;
import com.millenairekingdoms.feudal.LoyaltyService;
import com.millenairekingdoms.feudal.SecessionService;
import com.millenairekingdoms.history.ChronicleNarrator;
import com.millenairekingdoms.history.HistoryEvent;
import com.millenairekingdoms.history.HistoryFiles;
import com.millenairekingdoms.history.HistoryHooks;
import com.millenairekingdoms.history.HistoryStore;
import com.millenairekingdoms.kingdom.KingdomSavedData;
import com.millenairekingdoms.kingdom.KingdomSavedData.Pair;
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
            UUID seatId = saved.getUUID("seat");
            UUID memId = saved.getUUID("member");
            UUID fiefId = saved.getUUID("fiefId");
            long savedDay = saved.getLong("day");
            int savedLoyalty = saved.getInt("loyalty");
            long savedLocalOwed = saved.getLong("localOwed");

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
            CrownClaim restoredClaim = feudal.claim(suzerainId, kId);
            h.assertTrue(restoredClaim != null && "SECESSION".equals(restoredClaim.reason())
                            && restoredClaim.expiresDay() == savedDay + 45L,
                    "CrownClaim must reload identically");
            DefensivePact restoredPact = feudal.pact(kId, suzerainId);
            h.assertTrue(restoredPact != null && restoredPact.expiresDay() == savedDay + 30L,
                    "DefensivePact must reload identically");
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
        seedCoin(level, cap);
        seedCoin(level, suzCap);

        var k = data.create("PersistRealm " + UUID.randomUUID(), cap.getId().uuid());
        data.attach(k.id(), seat.getId().uuid());
        data.attach(k.id(), mem.getId().uuid());
        var suz = data.create("PersistSuzerain " + UUID.randomUUID(), suzCap.getId().uuid());

        long nextDay = Math.max(Math.max(0L, data.day()), Math.max(0L, feudal.lastProcessedDay())) + 1L;
        UUID fiefId = UUID.randomUUID();
        feudal.putFief(new Fief(fiefId, k.id(), seat.getId().uuid(), "Crown March",
                Set.of(mem.getId().uuid()), nextDay));
        feudal.putVillageState(new VillageLoyaltyState(seat.getId().uuid(), k.id(), 70, 5, -1L, -1L, fiefId));
        feudal.putVillageState(new VillageLoyaltyState(mem.getId().uuid(), k.id(), 62, 5, nextDay + 5L, -1L, fiefId));
        feudal.putVassalContract(new VassalContract(k.id(), suz.id(), 25, nextDay, nextDay));
        feudal.putClaim(new CrownClaim(suz.id(), k.id(), cap.getId().uuid(), nextDay, nextDay + 45L, "SECESSION"));
        feudal.putPact(new DefensivePact(Pair.of(k.id(), suz.id()), nextDay, nextDay + 30L));

        h.assertTrue(KingdomDay.run(level, data, nextDay),
                "KingdomDay.run must execute once and invoke LoyaltyService.stepDay");
        VillageLoyaltyState afterDay = feudal.villageState(mem.getId().uuid());
        long seatLocalOwed = feudal.localOwed(seat.getId().uuid());
        h.assertTrue(afterDay != null && feudal.lastProcessedDay() == nextDay && seatLocalOwed > 0L,
                "Loyalty state, lastProcessedDay, and unloaded fief seat localOwed must update during KingdomDay.run");

        CompoundTag saved = new CompoundTag();
        saved.putUUID("kingdom", k.id());
        saved.putUUID("suzerain", suz.id());
        saved.putUUID("capital", cap.getId().uuid());
        saved.putUUID("seat", seat.getId().uuid());
        saved.putUUID("member", mem.getId().uuid());
        saved.putUUID("fiefId", fiefId);
        saved.putLong("day", nextDay);
        saved.putInt("loyalty", afterDay.loyalty());
        saved.putLong("localOwed", seatLocalOwed);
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
