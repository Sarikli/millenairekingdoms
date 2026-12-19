package com.millenairekingdoms.feudal;

import com.millenairekingdoms.economy.EconomyService;
import com.millenairekingdoms.economy.TreasuryService;
import com.millenairekingdoms.feudal.AuthorityService.SeatContext;
import com.millenairekingdoms.feudal.FeudalSavedData.VillageLoyaltyState;
import com.millenairekingdoms.kingdom.KingdomSavedData;
import com.millenairekingdoms.kingdom.KingdomSavedData.Kingdom;
import com.millenairekingdoms.kingdom.KingdomSavedData.War;
import com.millenairekingdoms.kingdom.KingdomSavedData.WarClock;
import com.millenairekingdoms.politics.PoliticsService;
import com.millenairekingdoms.util.KingdomException;
import java.util.UUID;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import org.millenaire.village.Village;

/**
 * Transparent daily loyalty (0..100), cultural integration, tax relief, unrest warnings, and defeat tracking.
 * All evaluations are chunk-free; bankruptcy checks inspect the capital chest only when it is already loaded.
 */
public final class LoyaltyService {
    public record LoyaltyBreakdown(int currentLoyalty, int roadBonus, int peaceBonus, int seatDevelopmentBonus,
            int taxReliefBonus, int fiefAutonomyBonus, int distancePenalty, int culturePenalty,
            int warExhaustionPenalty, int raidLossPenalty, int bankruptPenalty, int netDailyDelta, double authority,
            double integrationRatio, boolean taxReliefActive, boolean unrest, boolean criticalUnrest) {}

    private LoyaltyService() {}

    public static VillageLoyaltyState effectiveState(KingdomSavedData kingdomData, FeudalSavedData feudalData,
            UUID kingdomId, UUID villageId, FeudalConfig.Settings cfg) {
        FeudalConfig.Settings settings = cfg == null ? FeudalConfig.Settings.DEFAULT : cfg;
        Kingdom kingdom = kingdomData == null || kingdomId == null ? null : kingdomData.kingdom(kingdomId);
        if (kingdom != null && villageId != null && villageId.equals(kingdom.capital())) {
            return new VillageLoyaltyState(
                    villageId, kingdomId, 100, settings.integrationRequiredDays(), -1L, -1L, null);
        }
        VillageLoyaltyState existing = feudalData == null || villageId == null
                ? null
                : feudalData.villageState(villageId);
        if (existing == null || kingdomId == null || !kingdomId.equals(existing.ownerKingdomId())) {
            return new VillageLoyaltyState(villageId, kingdomId, settings.defaultLoyalty(), 0, -1L, -1L, null);
        }
        return existing;
    }

    public static boolean isKingdomBankrupt(ServerLevel level, KingdomSavedData kingdomData, Kingdom kingdom) {
        if (level == null || kingdomData == null || kingdom == null || kingdom.fallen())
            return false;
        return kingdomData.owed(kingdom.id()) <= 0L
                && TreasuryService.loaded(level, kingdom)
                && TreasuryService.stored(level, kingdom).value() <= 0L;
    }

    public static LoyaltyBreakdown breakdown(ServerLevel level, KingdomSavedData kingdomData,
            FeudalSavedData feudalData, UUID kingdomId, UUID villageId, long currentDay, FeudalConfig.Settings cfg) {
        FeudalConfig.Settings settings = cfg == null ? FeudalConfig.Settings.DEFAULT : cfg;
        Kingdom kingdom = kingdomData == null || kingdomId == null ? null : kingdomData.kingdom(kingdomId);
        if (kingdom == null || kingdom.fallen() || villageId == null || villageId.equals(kingdom.capital())) {
            return new LoyaltyBreakdown(100, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1.0, 1.0, false, false, false);
        }

        SeatContext ctx = AuthorityService.resolveSeat(level, kingdomData, feudalData, kingdomId, villageId);
        double auth = AuthorityService.authority(ctx, settings);
        VillageLoyaltyState state = effectiveState(kingdomData, feudalData, kingdomId, villageId, settings);

        java.util.List<War> activeWars = kingdomData.activeWars(kingdomId);
        boolean atWar = !activeWars.isEmpty();
        boolean bankrupt = isKingdomBankrupt(level, kingdomData, kingdom);

        int roadBonus = ctx.roadConnected() ? settings.roadDailyLoyaltyBonus() : 0;
        int peaceBonus = (!atWar && !bankrupt) ? settings.peaceDailyLoyaltyBonus() : 0;
        Village seatVillage = PoliticsService.village(level, ctx.governingSeatId());
        int seatDevelopmentBonus = (!bankrupt && EconomyService.centerLevel(seatVillage) >= 3)
                ? settings.developedSeatDailyLoyaltyBonus()
                : 0;
        boolean relief = state.isTaxReliefActive(currentDay);
        int taxReliefBonus = relief ? settings.taxReliefDailyLoyaltyBonus() : 0;
        FeudalSavedData.Fief fief = feudalData == null ? null : feudalData.fiefGoverningVillage(kingdomId, villageId);
        int fiefAutonomyBonus = (fief != null && villageId.equals(fief.seatVillageId()))
                ? settings.fiefSeatAutonomyBonus()
                : 0;

        int distancePenalty = (int) Math.round((1.0 - auth) * settings.maxDistanceDailyPenalty());
        int reqDays = Math.max(1, settings.integrationRequiredDays());
        double integrationRatio = ctx.sameCulture()
                ? 1.0
                : Math.clamp((double) state.integrationDays() / reqDays, 0.0, 1.0);
        int culturePenalty = ctx.sameCulture()
                ? 0
                : (int) Math.ceil((1.0 - integrationRatio) * settings.foreignCultureDailyPenalty());

        int warExhaustionPenalty = 0;
        for (War activeWar : activeWars) {
            WarClock clock = kingdomData.warClock(activeWar.id());
            long startDay = clock != null
                    ? clock.startDay()
                    : Math.max(0L, activeWar.startGameTime() / EconomyService.DAY_TICKS);
            long warDays = Math.max(0L, currentDay - startDay);
            int p = 0;
            if (warDays >= 2L * settings.warExhaustionStartDays())
                p = 2;
            else if (warDays >= settings.warExhaustionStartDays())
                p = 1;
            warExhaustionPenalty = Math.max(warExhaustionPenalty, p);
        }

        int raidLossPenalty = state.hasRecentRaidLoss(currentDay, settings.raidLossMemoryDays())
                ? settings.raidLossDailyPenalty()
                : 0;
        int bankruptPenalty = bankrupt ? settings.bankruptDailyPenalty() : 0;

        int net = (roadBonus + peaceBonus + seatDevelopmentBonus + taxReliefBonus + fiefAutonomyBonus)
                - (distancePenalty + culturePenalty + warExhaustionPenalty + raidLossPenalty + bankruptPenalty);
        boolean unrest = state.loyalty() < settings.unrestThreshold();
        boolean criticalUnrest = state.loyalty() < settings.criticalUnrestThreshold();
        return new LoyaltyBreakdown(state.loyalty(), roadBonus, peaceBonus, seatDevelopmentBonus, taxReliefBonus,
                fiefAutonomyBonus, distancePenalty, culturePenalty, warExhaustionPenalty, raidLossPenalty,
                bankruptPenalty, net, auth, integrationRatio, relief, unrest, criticalUnrest);
    }

    public static boolean stepDay(ServerLevel level, KingdomSavedData kingdomData, long day) {
        return stepDay(level, kingdomData, day, FeudalConfig.current());
    }

    public static boolean stepDay(ServerLevel level, KingdomSavedData kingdomData, long day, FeudalConfig.Settings cfg) {
        if (level == null)
            return false;
        return stepDay(level, kingdomData, FeudalSavedData.get(level), day, cfg);
    }

    public static boolean stepDay(ServerLevel level, KingdomSavedData kingdomData, FeudalSavedData feudalData,
            long day, FeudalConfig.Settings cfg) {
        if (level == null || kingdomData == null || feudalData == null || cfg == null || !cfg.enabled())
            return false;
        if (day <= feudalData.lastProcessedDay())
            return false;

        for (VillageLoyaltyState vs : feudalData.allVillageStates()) {
            if (kingdomData.owner(vs.villageId()) == null)
                feudalData.removeVillageState(vs.villageId());
        }

        for (Kingdom kingdom : kingdomData.kingdoms()) {
            if (kingdom.fallen() || !kingdom.active())
                continue;
            for (UUID member : kingdomData.members(kingdom.id())) {
                if (member.equals(kingdom.capital())) {
                    feudalData.removeVillageState(member);
                    continue;
                }
                VillageLoyaltyState prev = effectiveState(kingdomData, feudalData, kingdom.id(), member, cfg);
                LoyaltyBreakdown bd = breakdown(level, kingdomData, feudalData, kingdom.id(), member, day, cfg);
                int nextLoyalty = Math.clamp(prev.loyalty() + bd.netDailyDelta(), 0, 100);

                SeatContext ctx = AuthorityService.resolveSeat(level, kingdomData, feudalData, kingdom.id(), member);
                int nextIntegrationDays;
                if (ctx.sameCulture()) {
                    nextIntegrationDays = cfg.integrationRequiredDays();
                } else if (!prev.hasRecentRaidLoss(day, cfg.raidLossMemoryDays())
                        && prev.loyalty() >= cfg.criticalUnrestThreshold()) {
                    int gain = (ctx.roadConnected() && prev.loyalty() >= cfg.unrestThreshold()) ? 2 : 1;
                    nextIntegrationDays = Math.min(cfg.integrationRequiredDays(), prev.integrationDays() + gain);
                } else {
                    nextIntegrationDays = prev.integrationDays();
                }

                long nextRelief = prev.isTaxReliefActive(day) ? prev.taxReliefUntilDay() : -1L;
                feudalData.putVillageState(new VillageLoyaltyState(member, kingdom.id(), nextLoyalty,
                        nextIntegrationDays, nextRelief, prev.lastRaidLossDay(), prev.governingFiefId()));

                notifyUnrestThresholdCrossed(level, kingdom.id(), member, prev.loyalty(), nextLoyalty, cfg);
            }
        }

        feudalData.setLastProcessedDay(day);
        return true;
    }

    private static void notifyUnrestThresholdCrossed(ServerLevel level, UUID kingdomId, UUID villageId,
            int previousLoyalty, int nextLoyalty, FeudalConfig.Settings cfg) {
        if (previousLoyalty >= cfg.criticalUnrestThreshold() && nextLoyalty < cfg.criticalUnrestThreshold()) {
            String villageName = PoliticsService.name(PoliticsService.village(level, villageId));
            PoliticsService.notifyRuler(level, kingdomId,
                    Component.translatableWithFallback("millenairekingdoms.feudal.critical_unrest",
                            "[Kingdoms] Critical unrest in %s (loyalty %s/100): secession is imminent unless loyalty is restored.",
                            villageName, nextLoyalty).withStyle(ChatFormatting.RED));
        } else if (previousLoyalty >= cfg.unrestThreshold() && nextLoyalty < cfg.unrestThreshold()) {
            String villageName = PoliticsService.name(PoliticsService.village(level, villageId));
            PoliticsService.notifyRuler(level, kingdomId,
                    Component.translatableWithFallback("millenairekingdoms.feudal.unrest",
                            "[Kingdoms] Unrest in %s (loyalty %s/100): tax collection is reduced.",
                            villageName, nextLoyalty).withStyle(ChatFormatting.GOLD));
        }
    }

    public static VillageLoyaltyState grantTaxRelief(ServerLevel level, KingdomSavedData kingdomData, UUID kingdomId,
            UUID villageId, FeudalConfig.Settings cfg) {
        return grantTaxRelief(level, kingdomData, FeudalSavedData.get(level), kingdomId, villageId, cfg);
    }

    public static VillageLoyaltyState grantTaxRelief(ServerLevel level, KingdomSavedData kingdomData,
            FeudalSavedData feudalData, UUID kingdomId, UUID villageId, FeudalConfig.Settings cfg) {
        FeudalConfig.Settings settings = cfg == null ? FeudalConfig.current() : cfg;
        Kingdom kingdom = kingdomData == null || kingdomId == null ? null : kingdomData.kingdom(kingdomId);
        KingdomException.check(
                kingdom != null && !kingdom.fallen() && villageId != null
                        && kingdomId.equals(kingdomData.owner(villageId))
                        && !villageId.equals(kingdom.capital()),
                "millenairekingdoms.feudal.invalid_tax_relief",
                "Tax relief can only be granted to a non-capital member village.");
        long baseDay = Math.max(0L, kingdomData.day());
        long untilDay = baseDay + settings.taxReliefDurationDays();
        VillageLoyaltyState cur = effectiveState(kingdomData, feudalData, kingdomId, villageId, settings);
        VillageLoyaltyState updated = new VillageLoyaltyState(villageId, kingdomId, cur.loyalty(),
                cur.integrationDays(), untilDay, cur.lastRaidLossDay(), cur.governingFiefId());
        feudalData.putVillageState(updated);
        return updated;
    }

    public static void onRaidDefeat(ServerLevel level, KingdomSavedData kingdomData, UUID villageId,
            boolean transferredToNewOwner) {
        if (level == null)
            return;
        onRaidDefeat(level, kingdomData, FeudalSavedData.get(level), villageId, transferredToNewOwner);
    }

    public static void onRaidDefeat(ServerLevel level, KingdomSavedData kingdomData, FeudalSavedData feudalData,
            UUID villageId, boolean transferredToNewOwner) {
        FeudalConfig.Settings cfg = FeudalConfig.current();
        if (level == null || kingdomData == null || feudalData == null || !cfg.enabled() || villageId == null)
            return;
        UUID owner = kingdomData.owner(villageId);
        if (owner == null)
            return;
        Kingdom kingdom = kingdomData.kingdom(owner);
        if (kingdom == null || kingdom.fallen() || villageId.equals(kingdom.capital()))
            return;
        long today = Math.max(0L, kingdomData.day());
        if (transferredToNewOwner) {
            feudalData.putVillageState(new VillageLoyaltyState(
                    villageId, owner, cfg.conqueredInitialLoyalty(), 0, -1L, today, null));
        } else {
            VillageLoyaltyState cur = effectiveState(kingdomData, feudalData, owner, villageId, cfg);
            feudalData.putVillageState(new VillageLoyaltyState(villageId, owner, cur.loyalty(),
                    cur.integrationDays(), cur.taxReliefUntilDay(), today, cur.governingFiefId()));
        }
    }
}
