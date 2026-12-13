package com.millenairekingdoms.test;

import com.millenairekingdoms.economy.EconomyService;
import com.millenairekingdoms.feudal.AuthorityService;
import com.millenairekingdoms.feudal.FeudalConfig;
import com.millenairekingdoms.feudal.FeudalSavedData;
import com.millenairekingdoms.feudal.FeudalSavedData.CrownClaim;
import com.millenairekingdoms.feudal.FeudalSavedData.DefensivePact;
import com.millenairekingdoms.feudal.FeudalSavedData.Fief;
import com.millenairekingdoms.feudal.FeudalSavedData.VassalContract;
import com.millenairekingdoms.feudal.FeudalSavedData.VillageLoyaltyState;
import com.millenairekingdoms.feudal.LoyaltyService;
import com.millenairekingdoms.history.HistoryFiles;
import com.millenairekingdoms.kingdom.KingdomSavedData;
import com.millenairekingdoms.kingdom.KingdomSavedData.Pair;
import com.millenairekingdoms.politics.KingdomDay;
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
            UUID capId = saved.getUUID("capital");
            UUID memId = saved.getUUID("member");
            UUID fiefId = saved.getUUID("fiefId");
            long savedDay = saved.getLong("day");
            int savedLoyalty = saved.getInt("loyalty");

            VillageLoyaltyState restoredState = feudal.villageState(memId);
            h.assertTrue(restoredState != null && restoredState.loyalty() == savedLoyalty
                            && restoredState.ownerKingdomId().equals(kId)
                            && fiefId.equals(restoredState.governingFiefId()),
                    "VillageLoyaltyState must reload identically from millenairekingdoms_feudal.dat");
            Fief restoredFief = feudal.fief(fiefId);
            h.assertTrue(restoredFief != null && restoredFief.seatVillageId().equals(capId)
                            && restoredFief.attachedVillages().contains(memId),
                    "Fief record must reload identically");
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
        Village mem = village(level, "millenaire:byzantines", "Persist Mem", base.offset(160, 0, 0), 2, false);
        Village suzCap = village(level, "millenaire:norman", "Persist Suzerain", base.offset(700, 0, 0), 4, true);
        seedCoin(level, cap);
        seedCoin(level, suzCap);

        var k = data.create("PersistRealm " + UUID.randomUUID(), cap.getId().uuid());
        data.attach(k.id(), mem.getId().uuid());
        var suz = data.create("PersistSuzerain " + UUID.randomUUID(), suzCap.getId().uuid());

        long nextDay = Math.max(Math.max(0L, data.day()), Math.max(0L, feudal.lastProcessedDay())) + 1L;
        UUID fiefId = UUID.randomUUID();
        feudal.putFief(new Fief(fiefId, k.id(), cap.getId().uuid(), "Crown March",
                Set.of(mem.getId().uuid()), nextDay));
        feudal.putVillageState(new VillageLoyaltyState(mem.getId().uuid(), k.id(), 62, 5, nextDay + 5L, -1L, fiefId));
        feudal.putVassalContract(new VassalContract(k.id(), suz.id(), 25, nextDay, nextDay));
        feudal.putClaim(new CrownClaim(suz.id(), k.id(), cap.getId().uuid(), nextDay, nextDay + 45L, "SECESSION"));
        feudal.putPact(new DefensivePact(Pair.of(k.id(), suz.id()), nextDay, nextDay + 30L));

        h.assertTrue(KingdomDay.run(level, data, nextDay),
                "KingdomDay.run must execute once and invoke LoyaltyService.stepDay");
        VillageLoyaltyState afterDay = feudal.villageState(mem.getId().uuid());
        h.assertTrue(afterDay != null && feudal.lastProcessedDay() == nextDay,
                "Loyalty state and lastProcessedDay must update during KingdomDay.run");

        CompoundTag saved = new CompoundTag();
        saved.putUUID("kingdom", k.id());
        saved.putUUID("suzerain", suz.id());
        saved.putUUID("capital", cap.getId().uuid());
        saved.putUUID("member", mem.getId().uuid());
        saved.putUUID("fiefId", fiefId);
        saved.putLong("day", nextDay);
        saved.putInt("loyalty", afterDay.loyalty());
        HistoryFiles.write(marker, saved);

        feudal.setDirty();
        data.setDirty();
        VillageSavedData.get(level).setDirty();
        level.getServer().saveEverything(true, true, true);
        h.succeed();
    }

    // ---------------------------------------------------------------- fixtures

    private static BlockPos nextOrigin(boolean read) {
        int x = (read ? 1_800_000 : 1_600_000) + NEXT.incrementAndGet() * 4096;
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
