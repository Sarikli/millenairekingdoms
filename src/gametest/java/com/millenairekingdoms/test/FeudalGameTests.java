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
import com.millenairekingdoms.feudal.FeudalSavedData.PeaceProposal;
import com.millenairekingdoms.feudal.FeudalSavedData.PeaceTermKind;
import com.millenairekingdoms.feudal.FeudalSavedData.ProposalKind;
import com.millenairekingdoms.feudal.FeudalSavedData.ReparationObligation;
import com.millenairekingdoms.feudal.FeudalSavedData.TributeShipment;
import com.millenairekingdoms.feudal.FeudalSavedData.TributeStatus;
import com.millenairekingdoms.feudal.FeudalSavedData.VassalContract;
import com.millenairekingdoms.feudal.FeudalSavedData.VillageLoyaltyState;
import net.minecraft.util.RandomSource;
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
import net.minecraft.nbt.ListTag;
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
 * Paired-JVM verification suite ({@code verifyFeudal}) for 1.3.0 Feudalism and Diplomacy: chunk-free distance/road
 * authority, tax efficiency scaling, transparent daily loyalty, cultural integration, tax relief, unrest/defeat
 * penalties, unified vassal kingdoms, chain rebellions, total imperial collapse, multi-front alliance/vassal war entry,
 * and cross-JVM persistence of {@code data/millenairekingdoms_feudal.dat}.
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
            h.assertTrue(EconomyService.grossDailyIncome(level, data, feudal, k.id())
                            == capitalIncome + nearIncome + frontierIncomeRoad,
                    "Kingdom grossDailyIncome must equal sum of capital + authority-scaled members");
            var budget = EconomyService.dailyBudget(level, data, feudal, k.id());
            h.assertTrue(budget.villageUpkeep() > 0L
                            && budget.netDaily() == budget.grossIncome() - budget.villageUpkeep() - budget.roadUpkeep(),
                    "Kingdom dailyBudget must subtract village and road upkeep from gross income");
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
            long postReliefIncome = EconomyService.memberDailyIncome(level, data, feudal, k.id(), member.getId().uuid());
            long expectedPostRelief = Math.round(20L * cleared.prosperityTier().taxMultiplier());
            h.assertTrue(postReliefIncome == expectedPostRelief,
                    "Member tax must restore cleanly once tax relief expires (expected " + expectedPostRelief
                            + " for tier " + cleared.prosperityTier() + ", got " + postReliefIncome + ")");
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
                    member.getId().uuid(), k.id(), 30, cfg.integrationRequiredDays(), -1L, -1L));
            h.assertTrue(EconomyService.memberDailyIncome(level, data, feudal, k.id(), member.getId().uuid()) == 10L,
                    "Loyalty < 40 unrest must halve member tax to 10 deniers");

            feudal.putVillageState(new VillageLoyaltyState(
                    member.getId().uuid(), k.id(), 10, cfg.integrationRequiredDays(), -1L, -1L));
            h.assertTrue(EconomyService.memberDailyIncome(level, data, feudal, k.id(), member.getId().uuid()) == 5L,
                    "Loyalty < 20 critical unrest must reduce member tax to 25% (5 deniers)");
            h.succeed();
        } finally {
            remove(level, capital, member, rivalCap);
        }
    }

    @GameTest(templateNamespace = NS, template = "empty", timeoutTicks = 200)
    public static void createVassalFromVillageTransferVillageAndAdjustZeroToFiftyTribute(GameTestHelper h) {
        ServerLevel level = h.getLevel();
        BlockPos base = nextOrigin(false);
        Village capital = village(level, "millenaire:norman", "VassalSuzCap", base, 4, true);
        Village lowVillage = village(level, "millenaire:norman", "LowVill", base.offset(120, 0, 0), 1, false);
        Village devVillage = village(level, "millenaire:byzantines", "DevVill", base.offset(300, 0, 0), 3, false);
        Village extraVillage = village(level, "millenaire:byzantines", "ExtraVill", base.offset(420, 0, 0), 2, false);
        try {
            KingdomSavedData data = new KingdomSavedData();
            FeudalSavedData feudal = new FeudalSavedData();
            FeudalConfig.Settings cfg = FeudalConfig.current();
            var k = data.create("SuzCreate " + UUID.randomUUID(), capital.getId().uuid());
            data.attach(k.id(), lowVillage.getId().uuid());
            data.attach(k.id(), devVillage.getId().uuid());
            data.attach(k.id(), extraVillage.getId().uuid());

            assertRejected(h, () -> VassalService.createVassalFromVillage(level, data, feudal, k.id(),
                    capital.getId().uuid(), "BadCap", 25, cfg), "Capital cannot become a vassal capital");
            assertRejected(h, () -> VassalService.createVassalFromVillage(level, data, feudal, k.id(),
                    lowVillage.getId().uuid(), "BadLvl", 25, cfg), "Village below level 3 cannot become a vassal capital");

            var vassal = VassalService.createVassalFromVillage(level, data, feudal, k.id(),
                    devVillage.getId().uuid(), "Byzantine March", 25, cfg);
            VassalContract vc = feudal.vassalContract(vassal.id());
            h.assertTrue(vassal.capital().equals(devVillage.getId().uuid())
                            && vc != null && k.id().equals(vc.suzerainKingdomId())
                            && vc.tributePercent() == 25
                            && vc.loyalty() == cfg.vassalDefaultLoyalty()
                            && !vc.tributeWithheld(),
                    "Created vassal kingdom must bind to suzerain with 25% tribute and default loyalty 75");

            feudal.putVassalContract(new VassalContract(vc.vassalKingdomId(), vc.suzerainKingdomId(),
                    vc.tributePercent(), vc.startDay(), vc.lastTributeDay(), 60, false));
            VassalContract afterTransfer = VassalService.transferVillageToVassal(level, data, feudal, k.id(),
                    vassal.id(), extraVillage.getId().uuid(), cfg);
            h.assertTrue(vassal.id().equals(data.owner(extraVillage.getId().uuid()))
                            && afterTransfer.loyalty() == 60 + cfg.vassalTransferLoyaltyBonus(),
                    "Transferring a village to vassal must move ownership and add +15 loyalty");

            VassalContract exempt = VassalService.setTributeRate(level, data, feudal, k.id(), vassal.id(), 0, cfg);
            h.assertTrue(exempt.tributePercent() == 0
                            && VassalService.dailyTributeWithheld(data, feudal, vassal.id(), 20L) == 0L,
                    "0% tribute exemption must hold zero tribute");
            VassalContract maxRate = VassalService.setTributeRate(level, data, feudal, k.id(), vassal.id(), 50, cfg);
            h.assertTrue(maxRate.tributePercent() == 50, "50% tribute rate must be accepted");
            assertRejected(h, () -> VassalService.setTributeRate(level, data, feudal, k.id(), vassal.id(), -1, cfg),
                    "Negative tribute rate must be rejected");
            assertRejected(h, () -> VassalService.setTributeRate(level, data, feudal, k.id(), vassal.id(), 51, cfg),
                    "Tribute rate above 50% must be rejected");
            h.succeed();
        } finally {
            remove(level, capital, lowVillage, devVillage, extraVillage);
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
            UUID memId = saved.getUUID("member");
            long savedDay = saved.getLong("day");
            int savedLoyalty = saved.getInt("loyalty");
            int savedVassalLoyalty = saved.getInt("vassalLoyalty");
            boolean savedVassalWithheld = saved.getBoolean("vassalTributeWithheld");
            long savedTributeAmount = saved.getLong("tributeAmount");
            UUID savedTributeId = saved.hasUUID("tributeId") ? saved.getUUID("tributeId") : null;
            UUID savedProposalId = saved.hasUUID("proposalId") ? saved.getUUID("proposalId") : null;
            long savedRepRemaining = saved.getLong("repRemaining");

            VillageLoyaltyState restoredState = feudal.villageState(memId);
            h.assertTrue(restoredState != null && restoredState.loyalty() == savedLoyalty
                            && restoredState.ownerKingdomId().equals(kId),
                    "VillageLoyaltyState must reload identically from millenairekingdoms_feudal.dat");
            VassalContract restoredContract = feudal.vassalContract(kId);
            h.assertTrue(restoredContract != null && restoredContract.suzerainKingdomId().equals(suzerainId)
                            && restoredContract.tributePercent() == 25
                            && restoredContract.loyalty() == savedVassalLoyalty
                            && restoredContract.tributeWithheld() == savedVassalWithheld,
                    "VassalContract including loyalty and tributeWithheld must reload identically");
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
            UUID rtOrderId = UUID.randomUUID();
            FeudalSavedData rtOut = new FeudalSavedData();
            rtOut.putPendingExpeditionPayment(rtOrderId, kId, 37L);
            FeudalSavedData rtIn = FeudalSavedData.load(
                    rtOut.save(new CompoundTag(), level.registryAccess()), level.registryAccess());
            var restoredPending = rtIn.pendingExpeditionPayment(rtOrderId);
            h.assertTrue(restoredPending != null && restoredPending.kingdomId().equals(kId)
                            && restoredPending.amountDeniers() == 37L,
                    "PendingPoolReservation must round-trip identically through FeudalSavedData NBT");
            h.assertTrue(feudal.lastProcessedDay() == savedDay
                            && !LoyaltyService.stepDay(level, data, savedDay, cfg),
                    "Re-running stepDay on the already persisted day must be idempotent");

            // Legacy FORMAT=1 compatibility: fief tags ignored and missing vassal loyalty defaults to 75.
            UUID legVillageId = UUID.randomUUID();
            UUID legOwnerId = UUID.randomUUID();
            UUID legVasId = UUID.randomUUID();
            UUID legSuzId = UUID.randomUUID();
            CompoundTag legacy = new CompoundTag();
            legacy.putInt("format", 1);
            legacy.putLong("lastFiefTaxDay", 3L);
            ListTag legFiefs = new ListTag();
            CompoundTag legFief = new CompoundTag();
            legFief.putUUID("id", UUID.randomUUID());
            legFiefs.add(legFief);
            legacy.put("fiefs", legFiefs);
            legacy.put("localOwed", new ListTag());
            ListTag legVillages = new ListTag();
            CompoundTag legVt = new CompoundTag();
            legVt.putUUID("villageId", legVillageId);
            legVt.putUUID("ownerKingdomId", legOwnerId);
            legVt.putInt("loyalty", 61);
            legVt.putInt("integrationDays", 12);
            legVt.putUUID("governingFiefId", UUID.randomUUID());
            legVillages.add(legVt);
            legacy.put("villages", legVillages);
            ListTag legVassals = new ListTag();
            CompoundTag legVc = new CompoundTag();
            legVc.putUUID("vassalKingdomId", legVasId);
            legVc.putUUID("suzerainKingdomId", legSuzId);
            legVc.putInt("tributePercent", 20);
            legVc.putLong("startDay", 1L);
            legVassals.add(legVc);
            legacy.put("vassals", legVassals);
            FeudalSavedData loadedLegacy = FeudalSavedData.load(legacy, level.registryAccess());
            VillageLoyaltyState legState = loadedLegacy.villageState(legVillageId);
            VassalContract legContract = loadedLegacy.vassalContract(legVasId);
            h.assertTrue(legState != null && legState.loyalty() == 61
                            && legContract != null && legContract.loyalty() == 75
                            && !legContract.tributeWithheld(),
                    "Legacy FORMAT=1 save with fief tags and missing vassal loyalty must load cleanly");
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
        feudal.putVillageState(new VillageLoyaltyState(seat.getId().uuid(), k.id(), 70, 5, -1L, -1L));
        feudal.putVillageState(new VillageLoyaltyState(mem.getId().uuid(), k.id(), 62, 5, nextDay + 5L, -1L));
        feudal.putVassalContract(new VassalContract(k.id(), suz.id(), 25, nextDay, -1L, 78, false));
        feudal.putClaim(new CrownClaim(suz.id(), k.id(), cap.getId().uuid(), nextDay, nextDay + 45L, "SECESSION"));
        feudal.putPact(new DefensivePact(Pair.of(suz.id(), ally.id()), nextDay, nextDay + 30L));
        UUID proposalId = UUID.randomUUID();
        feudal.putProposal(new DiplomaticProposal(
                proposalId, ProposalKind.DEFENSIVE_PACT, k.id(), suz.id(), 0, nextDay, nextDay + 5L));
        feudal.putReparation(new ReparationObligation(k.id(), suz.id(), 100L, nextDay));

        h.assertTrue(KingdomDay.run(level, data, nextDay),
                "KingdomDay.run must execute once and invoke LoyaltyService.stepDay");
        VillageLoyaltyState afterDay = feudal.villageState(mem.getId().uuid());
        VassalContract afterVc = feudal.vassalContract(k.id());
        TributeShipment dispatched = feudal.activeTributeForVassal(k.id());
        ReparationObligation afterRep = feudal.reparation(k.id());
        h.assertTrue(afterDay != null && feudal.lastProcessedDay() == nextDay && afterVc != null
                        && feudal.lastVassalDay() == nextDay && dispatched != null && dispatched.amountDeniers() > 0L
                        && feudal.lastDiplomacyDay() == nextDay && afterRep != null && afterRep.remainingDeniers() > 0L,
                "Loyalty state, vassal contract, tribute shipment, lastDiplomacyDay, and reparation must update during KingdomDay.run");

        CompoundTag saved = new CompoundTag();
        saved.putUUID("kingdom", k.id());
        saved.putUUID("suzerain", suz.id());
        saved.putUUID("ally", ally.id());
        saved.putUUID("capital", cap.getId().uuid());
        saved.putUUID("member", mem.getId().uuid());
        saved.putLong("day", nextDay);
        saved.putInt("loyalty", afterDay.loyalty());
        saved.putInt("vassalLoyalty", afterVc.loyalty());
        saved.putBoolean("vassalTributeWithheld", afterVc.tributeWithheld());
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
    public static void vassalLoyaltyFactorsDisobedienceHaltsTributeLogarithmicRiskAndChainUprising(GameTestHelper h) {
        ServerLevel level = h.getLevel();
        BlockPos base = nextOrigin(false);
        Village suzCap = village(level, "millenaire:norman", "VassalLoySuz", base, 4, true);
        Village vasACap = village(level, "millenaire:byzantines", "VassalLoyA", base.offset(900, 0, 0), 4, false);
        Village vasBCap = village(level, "millenaire:norman", "VassalLoyB", base.offset(150, 0, 0), 4, false);
        Village vasCCap = village(level, "millenaire:norman", "VassalLoyC", base.offset(-150, 0, 0), 4, false);
        try {
            seedCoin(level, suzCap);
            KingdomSavedData data = new KingdomSavedData();
            FeudalSavedData feudal = new FeudalSavedData();
            FeudalConfig.Settings cfg = FeudalConfig.current();
            var suz = data.create("LoySuz " + UUID.randomUUID(), suzCap.getId().uuid());
            var vasA = data.create("LoyVasA " + UUID.randomUUID(), vasACap.getId().uuid());
            var vasB = data.create("LoyVasB " + UUID.randomUUID(), vasBCap.getId().uuid());
            var vasC = data.create("LoyVasC " + UUID.randomUUID(), vasCCap.getId().uuid());
            data.startDay(1L, java.util.Map.of());

            VassalContract cA = VassalService.establishVassalage(level, data, feudal, vasA.id(), suz.id(), 50, 45, cfg);
            VassalContract cB = VassalService.establishVassalage(level, data, feudal, vasB.id(), suz.id(), 25, 40, cfg);
            VassalContract cC = VassalService.establishVassalage(level, data, feudal, vasC.id(), suz.id(), 0, 80, cfg);

            var bdA = VassalService.loyaltyBreakdown(level, data, feudal, cA, cfg);
            var bdC = VassalService.loyaltyBreakdown(level, data, feudal, cC, cfg);
            h.assertTrue(bdA.tributeDelta() == -4 && bdA.distancePenalty() > 0 && bdA.culturePenalty() > 0
                            && bdA.tributeWithheld(),
                    "High-tribute distant foreign vassal breakdown must reflect penalties and withholding: " + bdA);
            h.assertTrue(bdC.tributeDelta() == 3 && bdC.sameCulture() && !bdC.tributeWithheld(),
                    "Exempt same-culture vassal breakdown must show +3 tributeDelta and no withholding: " + bdC);
            h.assertTrue(VassalService.dailyTributeWithheld(data, feudal, vasA.id(), 20L) == 0L,
                    "Disobedient vassal (<50 loyalty) must withhold daily tribute");

            h.assertTrue(VassalService.runDay(level, data, feudal, 2L, AutonomySupport.no(), cfg), "Vassal day 2 runs");
            h.assertTrue(feudal.activeTributeForVassal(vasA.id()) == null
                            && feudal.activeTributeForVassal(vasB.id()) == null,
                    "Withholding vassals (<50 loyalty) must not dispatch tribute caravans");

            double p25 = VassalService.rebellionProbability(25, cfg);
            double p24 = VassalService.rebellionProbability(24, cfg);
            double p15 = VassalService.rebellionProbability(15, cfg);
            double p5 = VassalService.rebellionProbability(5, cfg);
            double p0 = VassalService.rebellionProbability(0, cfg);
            h.assertTrue(p25 == 0.0 && p24 > 0.0 && p5 > p15 && p15 > p24 && p0 == 1.0,
                    "Logarithmic rebellion probability must be 0 at 25, strictly increasing below 25, and 1.0 at 0");

            // Domino chain uprising: vasA at 0% rebels (even with random=no()), pulling vasB (<50) while vasC (80) stays loyal.
            VassalContract curA = feudal.vassalContract(vasA.id());
            VassalContract curB = feudal.vassalContract(vasB.id());
            VassalContract curC = feudal.vassalContract(vasC.id());
            feudal.putVassalContract(new VassalContract(curA.vassalKingdomId(), curA.suzerainKingdomId(),
                    curA.tributePercent(), curA.startDay(), curA.lastTributeDay(), 0, true));
            feudal.putVassalContract(new VassalContract(curB.vassalKingdomId(), curB.suzerainKingdomId(),
                    curB.tributePercent(), curB.startDay(), curB.lastTributeDay(), 40, true));
            feudal.putVassalContract(new VassalContract(curC.vassalKingdomId(), curC.suzerainKingdomId(),
                    curC.tributePercent(), curC.startDay(), curC.lastTributeDay(), 80, false));

            h.assertTrue(VassalService.runDay(level, data, feudal, 3L, AutonomySupport.no(), cfg), "Vassal day 3 runs");
            var warA = data.activeWarBetween(suz.id(), vasA.id());
            var warB = data.activeWarBetween(suz.id(), vasB.id());
            h.assertTrue(warA != null && feudal.isIndependenceWar(warA.id()) && feudal.vassalContract(vasA.id()) == null,
                    "Zero-loyalty vassal A must deterministically trigger an Independence War");
            h.assertTrue(warB != null && feudal.isIndependenceWar(warB.id()) && feudal.vassalContract(vasB.id()) == null,
                    "Disloyal sibling vassal B (<50) must join the domino chain uprising");
            h.assertTrue(feudal.vassalContract(vasC.id()) != null && data.activeWarBetween(suz.id(), vasC.id()) == null,
                    "Loyal vassal C (>=50) must remain bound and not join the uprising");
            h.succeed();
        } finally {
            remove(level, suzCap, vasACap, vasBCap, vasCCap);
        }
    }

    @GameTest(templateNamespace = NS, template = "empty", timeoutTicks = 200)
    public static void zeroLoyaltyTriggersChainVillageRebellionForAllVillagesBelowTwentyFive(GameTestHelper h) {
        ServerLevel level = h.getLevel();
        BlockPos base = nextOrigin(false);
        Village capital = village(level, "millenaire:norman", "ChainParent", base, 4, true);
        Village triggerRebel = village(level, "millenaire:byzantines", "ChainTrigger", base.offset(900, 0, 0), 3, false);
        Village chainRebel = village(level, "millenaire:byzantines", "ChainFollow", base.offset(1040, 0, 0), 1, false);
        Village loyalNear = village(level, "millenaire:byzantines", "ChainLoyal", base.offset(900, 0, 140), 1, false);
        Village otherCultureRebel = village(level, "millenaire:seljuk", "ChainSeljuk", base.offset(-900, 0, 0), 2, false);
        try {
            seedCoin(level, capital);
            KingdomSavedData data = KingdomSavedData.get(level);
            FeudalSavedData feudal = new FeudalSavedData();
            FeudalConfig.Settings cfg = FeudalConfig.current();
            var k = data.create("ParentChain " + UUID.randomUUID(), capital.getId().uuid());
            data.attach(k.id(), triggerRebel.getId().uuid());
            data.attach(k.id(), chainRebel.getId().uuid());
            data.attach(k.id(), loyalNear.getId().uuid());
            data.attach(k.id(), otherCultureRebel.getId().uuid());

            long day = Math.max(0L, data.day()) + 1L;
            feudal.putVillageState(new VillageLoyaltyState(triggerRebel.getId().uuid(), k.id(), 0, 0, -1L, -1L));
            feudal.putVillageState(new VillageLoyaltyState(chainRebel.getId().uuid(), k.id(), 20, 0, -1L, -1L));
            feudal.putVillageState(new VillageLoyaltyState(loyalNear.getId().uuid(), k.id(), 30, 0, -1L, -1L));
            feudal.putVillageState(new VillageLoyaltyState(otherCultureRebel.getId().uuid(), k.id(), 15, 0, -1L, -1L));

            var outcomes = SecessionService.stepDay(level, data, feudal, day, cfg);
            h.assertTrue(outcomes.size() == 1 && !outcomes.getFirst().realmShattered()
                            && outcomes.getFirst().createdKingdoms().size() == 2,
                    "Zero-loyalty village must chain all <25 villages grouped by culture and proximity into 2 realms");
            var created = outcomes.getFirst().createdKingdoms();
            var byzRealm = created.stream().filter(r -> r.capital().equals(triggerRebel.getId().uuid()))
                    .findFirst().orElse(null);
            var selRealm = created.stream().filter(r -> r.capital().equals(otherCultureRebel.getId().uuid()))
                    .findFirst().orElse(null);
            h.assertTrue(byzRealm != null
                            && data.members(byzRealm.id()).equals(
                                    Set.of(triggerRebel.getId().uuid(), chainRebel.getId().uuid()))
                            && selRealm != null
                            && data.members(selRealm.id()).equals(Set.of(otherCultureRebel.getId().uuid()))
                            && data.members(k.id()).equals(Set.of(capital.getId().uuid(), loyalNear.getId().uuid())),
                    "Byzantine <25 cluster must rebel together, Seljuk <25 separately, and 30-loyalty village must stay");
            for (var breakaway : created) {
                CrownClaim claim = feudal.activeClaim(k.id(), breakaway.id(), day);
                h.assertTrue(claim != null && claim.expiresDay() == day + cfg.crownClaimDurationDays()
                                && "REGIONAL_SECESSION".equals(claim.reason()),
                        "Parent kingdom must gain a 45-day REGIONAL_SECESSION crown claim on " + breakaway.name());
            }

            var foundings = HistoryHooks.store(level).query(
                    new HistoryStore.Query(byzRealm.id(), HistoryEvent.Kind.FOUNDING, 0, Long.MAX_VALUE, null, 4));
            h.assertTrue(!foundings.events().isEmpty(), "Secession must write a Chronicle FOUNDING event");
            HistoryEvent ev = foundings.events().getFirst();
            h.assertTrue(ev.realms().size() == 2 && "SECESSION".equals(ev.reason()) && "SECEDED".equals(ev.outcome()),
                    "Chronicle secession event must record both realms with SECESSION/SECEDED metadata");
            var en = ChronicleNarrator.render(ev, byzRealm.id(), "en_us");
            var tr = ChronicleNarrator.render(ev, byzRealm.id(), "tr_tr");
            h.assertTrue(!en.prose().isBlank() && !tr.prose().isBlank(),
                    "ChronicleNarrator must render secession event in en_us and tr_tr");
            h.succeed();
        } finally {
            remove(level, capital, triggerRebel, chainRebel, loyalNear, otherCultureRebel);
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

            feudal.putVillageState(new VillageLoyaltyState(loyal.getId().uuid(), k.id(), 80, 0, -1L, -1L));
            feudal.putVillageState(new VillageLoyaltyState(weakRebel.getId().uuid(), k.id(), 0, 0, -1L, -1L));
            feudal.putVillageState(new VillageLoyaltyState(strongRebel.getId().uuid(), k.id(), 0, 0, -1L, -1L));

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
        Village vasCap = village(level, "millenaire:norman", "EmpVasCap", base.offset(0, 0, -700), 4, false);
        boolean oldPublic = AtlasConfig.PUBLIC.get();
        try {
            AtlasConfig.PUBLIC.set(true);
            KingdomSavedData data = KingdomSavedData.get(level);
            FeudalSavedData feudal = FeudalSavedData.get(level);
            FeudalConfig.Settings cfg = FeudalConfig.current();
            var emp = data.create("Empire " + UUID.randomUUID(), capital.getId().uuid());
            for (Village v : List.of(inner, byz1, byz2, sel1, sel2, farNorm))
                data.attach(emp.id(), v.getId().uuid());
            var ruler = new Stage5Support.TestPlayer(level, "EmpRuler");
            data.claimRule(emp.id(), ruler.getUUID(), "EmpRuler", level.getGameTime());
            var vas = data.create("EmpVas " + UUID.randomUUID(), vasCap.getId().uuid());
            VassalService.establishVassalage(level, data, feudal, vas.id(), emp.id(), 25, cfg);

            long day = Math.max(0L, data.day());
            // Capital chest is empty + 0 owed -> bankrupt. Recent raid defeats on 2 members + average loyalty <= 25.
            feudal.putVillageState(new VillageLoyaltyState(inner.getId().uuid(), emp.id(), 45, 60, -1L, -1L));
            feudal.putVillageState(new VillageLoyaltyState(byz1.getId().uuid(), emp.id(), 15, 0, -1L, day));
            feudal.putVillageState(new VillageLoyaltyState(byz2.getId().uuid(), emp.id(), 15, 0, -1L, -1L));
            feudal.putVillageState(new VillageLoyaltyState(sel1.getId().uuid(), emp.id(), 15, 0, -1L, day));
            feudal.putVillageState(new VillageLoyaltyState(sel2.getId().uuid(), emp.id(), 15, 0, -1L, -1L));
            feudal.putVillageState(new VillageLoyaltyState(farNorm.getId().uuid(), emp.id(), 20, 60, -1L, -1L));

            int loadedBefore = level.getChunkSource().getLoadedChunksCount();
            var outcomes = SecessionService.stepDay(level, data, feudal, day, cfg);
            h.assertTrue(outcomes.size() == 1 && outcomes.getFirst().realmShattered(),
                    "Bankrupt defeated empire with widespread low loyalty must collapse completely");
            var created = outcomes.getFirst().createdKingdoms();
            h.assertTrue(created.size() >= 2 && created.size() <= 3,
                    "Total imperial collapse must yield 2 to 3 breakaway realms, got " + created.size());
            var afterEmp = data.kingdom(emp.id());
            h.assertTrue(afterEmp != null && afterEmp.fallen() && !afterEmp.active()
                            && KingdomSavedData.INTERNAL_COLLAPSE.equals(afterEmp.fallenInWar())
                            && data.ruler(emp.id()) == null
                            && data.owner(capital.getId().uuid()) == null
                            && feudal.vassalContract(vas.id()) == null,
                    "Collapsed empire must be marked fallen(INTERNAL_COLLAPSE), clear ruler, free capital and vassals");
            var collapses = HistoryHooks.store(level).query(
                    new HistoryStore.Query(emp.id(), HistoryEvent.Kind.COLLAPSE, 0, Long.MAX_VALUE, null, 4));
            h.assertTrue(collapses.events().stream().anyMatch(ev -> "INTERNAL_COLLAPSE".equals(ev.reason())),
                    "Chronicle must record COLLAPSE event with INTERNAL_COLLAPSE reason");

            var observer = new Stage5Support.TestPlayer(level, "AtlasObserver");
            var infoReq = new ChronicleRequestPayload(UUID.randomUUID(), 1, "INFO", Optional.of(emp.id()), "", 0,
                    Long.MAX_VALUE, Optional.empty(), "", Optional.empty(), Optional.empty());
            var infoView = AtlasViews.build(observer, infoReq).getCompound("info");
            h.assertTrue(infoView.getBoolean("fallen"),
                    "AtlasViews.info must report fallen=true for the collapsed empire");
            h.assertTrue(level.getChunkSource().getLoadedChunksCount() == loadedBefore,
                    "Realm collapse and AtlasViews must not force-load any chunks");
            h.succeed();
        } finally {
            AtlasConfig.PUBLIC.set(oldPublic);
            remove(level, capital, inner, byz1, byz2, sel1, sel2, farNorm, vasCap);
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

            // Case A: Attacking vassal brings suzerain into concurrent war even when already engaged elsewhere.
            var primary1 = VassalService.declareExternalWarWithFeudalRules(
                    level, data, feudal, enemy2.id(), vas.id(), level.getGameTime(), cfg);
            h.assertTrue(primary1.attackerKingdom().equals(enemy2.id())
                            && primary1.defenderKingdom().equals(vas.id())
                            && data.activeWarBetween(suz.id(), enemy2.id()) != null
                            && feudal.vassalContract(vas.id()) != null,
                    "Attacking vassal must open primary war on vassal and bring suzerain into concurrent war");

            Village enemy3Cap = village(level, "millenaire:japanese", "DefEnemy3Cap", base.offset(1500, 0, 0), 4, false);
            Village vasDisCap = village(level, "millenaire:byzantines", "DefVasDisCap", base.offset(-300, 0, 0), 4, false);
            Village enemy4Cap = village(level, "millenaire:norman", "DefEnemy4Cap", base.offset(-700, 0, 0), 4, false);
            try {
                var enemy3 = data.create("DefE3 " + UUID.randomUUID(), enemy3Cap.getId().uuid());
                var primary2 = VassalService.declareExternalWarWithFeudalRules(
                        level, data, feudal, enemy3.id(), vas.id(), level.getGameTime(), cfg);
                h.assertTrue(primary2.attackerKingdom().equals(enemy3.id())
                                && primary2.defenderKingdom().equals(vas.id())
                                && data.activeWarBetween(suz.id(), enemy3.id()) != null
                                && feudal.vassalContract(vas.id()) != null,
                        "Already-engaged suzerain must still enter a second concurrent war keeping contract intact");

                // Case B: Attacking suzerain pulls loyal vassal (>=50) into concurrent war, skipping disloyal (<50).
                var vasDis = data.create("DefVasDis " + UUID.randomUUID(), vasDisCap.getId().uuid());
                var enemy4 = data.create("DefE4 " + UUID.randomUUID(), enemy4Cap.getId().uuid());
                VassalService.establishVassalage(level, data, feudal, vasDis.id(), suz.id(), 25, 40, cfg);

                var onSuz = VassalService.declareExternalWarWithFeudalRules(
                        level, data, feudal, enemy4.id(), suz.id(), level.getGameTime(), cfg);
                h.assertTrue(onSuz.attackerKingdom().equals(enemy4.id())
                                && onSuz.defenderKingdom().equals(suz.id())
                                && data.activeWarBetween(vas.id(), enemy4.id()) != null
                                && data.activeWarBetween(vasDis.id(), enemy4.id()) == null,
                        "Attacking suzerain must pull loyal vassal (>=50) into concurrent war and skip disloyal (<50)");
            } finally {
                remove(level, enemy3Cap, vasDisCap, enemy4Cap);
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
            var settlements = atlasAfter.getList("settlements", 10);
            CompoundTag suzSite = null;
            CompoundTag vasSite = null;
            for (var raw : settlements) {
                CompoundTag st = (CompoundTag) raw;
                if (suzCap.getId().uuid().equals(st.getUUID("id")))
                    suzSite = st;
                else if (vasCap.getId().uuid().equals(st.getUUID("id")))
                    vasSite = st;
            }
            h.assertTrue(suzSite != null && vasSite != null
                            && !suzSite.contains("suzerainColor")
                            && suz.id().equals(vasSite.getUUID("suzerain"))
                            && suz.name().equals(vasSite.getString("suzerainName"))
                            && vasSite.getInt("suzerainColor") == suzSite.getInt("politicalColor")
                            && vasSite.getInt("vassalLoyalty") == FeudalConfig.Settings.DEFAULT.vassalDefaultLoyalty()
                            && !vasSite.getBoolean("tributeWithheld"),
                    "Vassal settlement in ATLAS view must carry suzerain metadata and color for diagonal marker");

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

            // Sign second pact so both van and peer protect a; put van in another active war first.
            var peerOut = FeudalDiplomacyService.proposeDefensivePact(level, data, feudal, a.id(), peer.id(), true, cfg);
            h.assertTrue(peerOut.resolution() == FeudalDiplomacyService.Resolution.EXECUTED,
                    "Second defensive pact within limit (2) must execute");
            data.declareWar(van.id(), att2.id(), level.getGameTime());

            int relBefore = peerCap.getRelation(att1Cap.getId());
            var directWar = VassalService.declareExternalWarWithFeudalRules(
                    level, data, feudal, att1.id(), a.id(), level.getGameTime(), cfg);
            h.assertTrue(directWar.attackerKingdom().equals(att1.id())
                            && directWar.defenderKingdom().equals(a.id())
                            && data.activeWarBetween(van.id(), att1.id()) != null
                            && data.activeWarBetween(peer.id(), att1.id()) != null
                            && peerCap.getRelation(att1Cap.getId()) == relBefore - 30
                            && feudal.activeClaim(peer.id(), att1.id(), 2L) != null,
                    "All active pact allies must enter concurrent wars (even if engaged elsewhere), apply -30 relation, and gain claim");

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

    @GameTest(templateNamespace = NS, template = "empty", timeoutTicks = 200)
    public static void hardcoreGovernanceDebtProsperityRoadUpkeepAndRaidDefeat(GameTestHelper h) {
        ServerLevel level = h.getLevel();
        BlockPos base = nextOrigin(false);
        Village cap = village(level, "millenaire:norman", "HC Capital", base, 0, true); // Lv1 = 4d gross
        Village farForeign = village(level, "millenaire:byzantines", "HC Far", base.offset(900, 0, 0), 0, false);
        Village rivalCap = village(level, "millenaire:norman", "HC Rival", base.offset(1600, 0, 0), 2, true);
        try {
            KingdomSavedData data = new KingdomSavedData();
            FeudalSavedData feudal = new FeudalSavedData();
            FeudalConfig.Settings cfg = FeudalConfig.current();
            var k = data.create("HC Realm " + UUID.randomUUID().toString().substring(0, 6), cap.getId().uuid());
            data.attach(k.id(), farForeign.getId().uuid());
            var rival = data.create("HC Rival " + UUID.randomUUID().toString().substring(0, 6), rivalCap.getId().uuid());

            // 1. Per-segment road upkeep (>500 blocks) and PAUSED_UPKEEP toggle.
            var roadCfg = com.millenairekingdoms.roads.RoadConfig.current();
            var segShort = new RoadSegment(UUID.randomUUID(), k.id(), cap.getId().uuid(), farForeign.getId().uuid(),
                    "millenaire:norman", cap.getVillageTypeId().toString(),
                    List.of(new Waypoint(base.getX(), base.getZ()), new Waypoint(base.getX() + 400, base.getZ())),
                    500, 500, Status.COMPLETED, 0L, 0L, 0L);
            var segLong = new RoadSegment(UUID.randomUUID(), k.id(), cap.getId().uuid(), farForeign.getId().uuid(),
                    "millenaire:norman", cap.getVillageTypeId().toString(),
                    List.of(new Waypoint(base.getX(), base.getZ()), new Waypoint(base.getX() + 750, base.getZ())),
                    751, 751, Status.COMPLETED, 0L, 0L, 0L);
            h.assertTrue(com.millenairekingdoms.roads.RoadService.segmentDailyUpkeep(segShort, roadCfg) == 0L,
                    "500-block road segment must cost 0 upkeep");
            h.assertTrue(com.millenairekingdoms.roads.RoadService.segmentDailyUpkeep(segLong, roadCfg) == 2L,
                    "751-block road segment must cost ceil((751-500)/250)=2 upkeep");
            segLong.setStatus(Status.PAUSED_UPKEEP);
            h.assertTrue(com.millenairekingdoms.roads.RoadService.segmentDailyUpkeep(segLong, roadCfg) == 0L,
                    "Paused road segment must cost 0 upkeep");

            // 2. Unrest + distance + foreign upkeep produces negative daily budget.
            feudal.putVillageState(new VillageLoyaltyState(farForeign.getId().uuid(), k.id(), 15, 0, -1L, -1L));
            var budget = EconomyService.dailyBudget(level, data, feudal, k.id());
            h.assertTrue(budget.villageUpkeep() >= 10L && budget.netDaily() < 0L,
                    "Distant foreign critical-unrest village must produce negative daily budget, got net="
                            + budget.netDaily() + " upkeep=" + budget.villageUpkeep());

            // 3. Physical coin deduction with silver -> bronze change-making.
            seedCoin(level, cap); // 1 silver = 64d
            long deducted = com.millenairekingdoms.economy.TreasuryService.deductFromStorage(level, k, 5L);
            long left = com.millenairekingdoms.economy.TreasuryService.stored(level, k).value();
            h.assertTrue(deducted == 5L && left == 59L,
                    "Deducting 5d from 1 silver chest must break change cleanly (deducted="
                            + deducted + ", left=" + left + ")");

            // 4. Escalating debt loyalty penalty.
            h.assertTrue(LoyaltyService.debtLoyaltyPenalty(10L, false, cfg) == 3
                            && LoyaltyService.debtLoyaltyPenalty(75L, false, cfg) == 4
                            && LoyaltyService.debtLoyaltyPenalty(200L, false, cfg) == 5
                            && LoyaltyService.debtLoyaltyPenalty(400L, false, cfg) == 6,
                    "Debt loyalty penalty must escalate -3/-4/-5/-6");

            // 5. Prosperity progression & Tuzak 2 (war declaration does not demote on day 1).
            long d = 10L;
            data.startDay(d, java.util.Map.of());
            feudal.putVillageState(new VillageLoyaltyState(
                    farForeign.getId().uuid(), k.id(), 95, 60, -1L, -1L,
                    FeudalSavedData.ProsperityTier.PROSPEROUS, 0, -1L));
            data.declareWar(k.id(), rival.id(), d * 24000L);
            LoyaltyService.stepDay(level, data, feudal, d + 1L, cfg);
            var afterWarDay1 = feudal.villageState(farForeign.getId().uuid());
            h.assertTrue(afterWarDay1 != null
                            && afterWarDay1.prosperityTier() == FeudalSavedData.ProsperityTier.PROSPEROUS,
                    "Declaring war must not immediately demote a Prosperous village on day 1 (Tuzak 2)");

            // 6. Emergency War Tax clears debt first, lowers loyalty by 15, sets cooldown.
            feudal.addTreasuryDebt(k.id(), 100L);
            int loyBeforeTax = afterWarDay1.loyalty();
            var taxRes = LoyaltyService.levyEmergencyWarTax(level, data, feudal, k.id(), cfg);
            int loyAfterTax = feudal.villageState(farForeign.getId().uuid()).loyalty();
            h.assertTrue(taxRes.collected() > 0L && taxRes.debtCleared() == Math.min(100L, taxRes.collected())
                            && loyAfterTax == Math.max(0, loyBeforeTax - cfg.emergencyTaxLoyaltyCost()),
                    "Emergency war tax must collect 3x gross, clear debt first, and apply -15 loyalty");

            // 7. Attacker raid defeat applies -5 loyalty on non-capital and 2d cooldown on capital & non-capital.
            LoyaltyService.onAttackerRaidDefeat(level, data, feudal, farForeign.getId().uuid());
            LoyaltyService.onAttackerRaidDefeat(level, data, feudal, cap.getId().uuid());
            h.assertTrue(feudal.villageState(farForeign.getId().uuid()).loyalty()
                                    == Math.max(0, loyAfterTax - cfg.raidDefeatLoyaltyPenalty())
                            && feudal.isVillageRaidOnCooldown(farForeign.getId().uuid(), d)
                            && feudal.isVillageRaidOnCooldown(cap.getId().uuid(), d)
                            && !feudal.isVillageRaidOnCooldown(cap.getId().uuid(), d + cfg.raidDefeatCooldownDays()),
                    "Attacker raid defeat must drop non-capital loyalty by 5 and apply 2d cooldown to capital and members");
            h.succeed();
        } finally {
            remove(level, cap, farForeign, rivalCap);
        }
    }

    private static Village typedVillage(ServerLevel level, String typeId, String name, BlockPos origin,
            int townHallPlanLevel, boolean loadChests) {
        var plan = ModCultures.getAllBuildingPlans().values().stream()
                .filter(p -> p.id().toString().equals("millenaire:byzantines/archives_a_0"))
                .findFirst()
                .orElseThrow();
        var type = ModCultures.getVillageType(ResourceLocation.parse(typeId));
        if (type == null)
            throw new IllegalStateException("Missing village type: " + typeId);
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

    @GameTest(templateNamespace = NS, template = "empty", timeoutTicks = 200)
    public static void npcPersonalityDrivenLoyaltyReliefAndVassalManagement(GameTestHelper h) {
        ServerLevel level = h.getLevel();
        BlockPos base = nextOrigin(false);
        Village agriCap = typedVillage(level, "millenaire:norman/agricole", "AgriCap", base, 8, false);
        Village agriM1 = typedVillage(level, "millenaire:byzantines/militaryvillage", "AgriMem1",
                base.offset(800, 0, 0), 0, false);
        Village agriM2 = typedVillage(level, "millenaire:byzantines/militaryvillage", "AgriMem2",
                base.offset(950, 0, 0), 0, false);
        Village agriVasCap = typedVillage(level, "millenaire:byzantines/militaryvillage", "AgriVasCap",
                base.offset(1100, 0, 0), 3, false);
        Village milCap = typedVillage(level, "millenaire:norman/militaire", "MilCap",
                base.offset(2400, 0, 0), 8, false);
        Village milMem = typedVillage(level, "millenaire:byzantines/militaryvillage", "MilMem",
                base.offset(3200, 0, 0), 0, false);
        Village milVasCap = typedVillage(level, "millenaire:norman/agricole", "MilVasCap",
                base.offset(2500, 0, 0), 3, false);
        try {
            KingdomSavedData data = new KingdomSavedData();
            FeudalSavedData feudal = new FeudalSavedData();
            FeudalConfig.Settings cfg = FeudalConfig.current();
            long day = 25L;
            data.startDay(day, java.util.Map.of());

            var agri = data.create("AgriRealm " + UUID.randomUUID().toString().substring(0, 6),
                    agriCap.getId().uuid());
            data.attach(agri.id(), agriM1.getId().uuid());
            data.attach(agri.id(), agriM2.getId().uuid());
            var agriVas = data.create("AgriVas " + UUID.randomUUID().toString().substring(0, 6),
                    agriVasCap.getId().uuid());

            // 1. AGRICULTURAL grants tax relief to BOTH restless declining villages (no artificial 1-village cap).
            feudal.putVillageState(new VillageLoyaltyState(agriM1.getId().uuid(), agri.id(), 28, 0, -1L, day));
            feudal.putVillageState(new VillageLoyaltyState(agriM2.getId().uuid(), agri.id(), 32, 0, -1L, day));
            var rng = net.minecraft.util.RandomSource.create(42L);
            for (int i = 0; i < 8; i++) {
                FeudalDiplomacyService.manageNpcLoyalty(level, data, feudal, agri, day, rng, cfg);
            }
            h.assertTrue(feudal.villageState(agriM1.getId().uuid()).isTaxReliefActive(day)
                            && feudal.villageState(agriM2.getId().uuid()).isTaxReliefActive(day),
                    "AGRICULTURAL kingdom must be able to grant tax relief to multiple restless villages when budget allows");

            // 2. Debt strictly blocks NPC tax relief.
            feudal.putVillageState(new VillageLoyaltyState(agriM1.getId().uuid(), agri.id(), 18, 0, -1L, day));
            feudal.addTreasuryDebt(agri.id(), 10L);
            int debtActions = FeudalDiplomacyService.manageNpcLoyalty(
                    level, data, feudal, agri, day, net.minecraft.util.RandomSource.create(1L), cfg);
            h.assertTrue(debtActions == 0
                            && !feudal.villageState(agriM1.getId().uuid()).isTaxReliefActive(day),
                    "In-debt NPC kingdom must not grant tax relief");
            feudal.clearTreasuryDebt(agri.id());

            // 3. MILITARY ignores non-critical unrest (30) and ignores even critical unrest (15) while at war.
            var mil = data.create("MilRealm " + UUID.randomUUID().toString().substring(0, 6),
                    milCap.getId().uuid());
            data.attach(mil.id(), milMem.getId().uuid());
            var milVas = data.create("MilVas " + UUID.randomUUID().toString().substring(0, 6),
                    milVasCap.getId().uuid());
            feudal.putVillageState(new VillageLoyaltyState(milMem.getId().uuid(), mil.id(), 30, 0, -1L, day));
            int milPeaceActions = 0;
            var milRng = net.minecraft.util.RandomSource.create(7L);
            for (int i = 0; i < 10; i++)
                milPeaceActions += FeudalDiplomacyService.manageNpcLoyalty(level, data, feudal, mil, day, milRng, cfg);
            h.assertTrue(milPeaceActions == 0,
                    "MILITARY kingdom must ignore unrest above criticalUnrestThreshold");

            feudal.putVillageState(new VillageLoyaltyState(milMem.getId().uuid(), mil.id(), 15, 0, -1L, day));
            var war = data.declareWar(mil.id(), agri.id(), day * 24000L);
            int milWarActions = 0;
            for (int i = 0; i < 10; i++)
                milWarActions += FeudalDiplomacyService.manageNpcLoyalty(level, data, feudal, mil, day, milRng, cfg);
            h.assertTrue(milWarActions == 0,
                    "MILITARY kingdom must not grant tax relief while at war");
            data.peace(war.id(), KingdomSavedData.PEACE_REASON, 0);

            // 4. AGRICULTURAL lowers tribute on a restless declining vassal.
            feudal.putVassalContract(new VassalContract(agriVas.id(), agri.id(), 40, day, -1L, 30, true));
            for (int i = 0; i < 12 && feudal.vassalContract(agriVas.id()).tributePercent() == 40; i++) {
                FeudalDiplomacyService.manageNpcVassals(level, data, feudal, agri, day, rng, cfg);
            }
            h.assertTrue(feudal.vassalContract(agriVas.id()).tributePercent() < 40,
                    "AGRICULTURAL suzerain must lower tribute on a restless declining vassal");

            // 5. Critical vassal at tribute floor receives the worst unprofitable/restless nearer village (+15 loyalty).
            feudal.putVillageState(new VillageLoyaltyState(agriM1.getId().uuid(), agri.id(), 30, 0, -1L, day));
            feudal.putVillageState(new VillageLoyaltyState(agriM2.getId().uuid(), agri.id(), 15, 0, -1L, day));
            feudal.putVassalContract(new VassalContract(agriVas.id(), agri.id(), 0, day, -1L, 18, true));
            int beforeTransferLoyalty = feudal.vassalContract(agriVas.id()).loyalty();
            for (int i = 0; i < 15 && agri.id().equals(data.owner(agriM2.getId().uuid())); i++) {
                FeudalDiplomacyService.manageNpcVassals(level, data, feudal, agri, day, rng, cfg);
            }
            h.assertTrue(agriVas.id().equals(data.owner(agriM2.getId().uuid()))
                            && agri.id().equals(data.owner(agriM1.getId().uuid()))
                            && feudal.vassalContract(agriVas.id()).loyalty()
                                    == Math.min(100, beforeTransferLoyalty + cfg.vassalTransferLoyaltyBonus()),
                    "AGRICULTURAL suzerain must transfer worst nearby unprofitable/restless village to critical vassal at floor tribute");

            // 6. MILITARY greedily raises tribute on very loyal vassal and refuses to lower tribute while in debt.
            feudal.putVassalContract(new VassalContract(milVas.id(), mil.id(), 25, day, -1L, 90, false));
            for (int i = 0; i < 30 && feudal.vassalContract(milVas.id()).tributePercent() == 25; i++) {
                FeudalDiplomacyService.manageNpcVassals(level, data, feudal, mil, day, milRng, cfg);
            }
            h.assertTrue(feudal.vassalContract(milVas.id()).tributePercent() > 25,
                    "MILITARY suzerain must opportunistically raise tribute on a very loyal vassal");

            feudal.addTreasuryDebt(mil.id(), 50L);
            feudal.putVassalContract(new VassalContract(milVas.id(), mil.id(), 35, day, -1L, 20, true));
            int milDebtVassalActions = 0;
            for (int i = 0; i < 15; i++)
                milDebtVassalActions += FeudalDiplomacyService.manageNpcVassals(
                        level, data, feudal, mil, day, milRng, cfg);
            h.assertTrue(feudal.vassalContract(milVas.id()).tributePercent() == 35 && milDebtVassalActions == 0,
                    "MILITARY suzerain in debt must refuse to lower vassal tribute");
            h.succeed();
        } finally {
            remove(level, agriCap, agriM1, agriM2, agriVasCap, milCap, milMem, milVasCap);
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
