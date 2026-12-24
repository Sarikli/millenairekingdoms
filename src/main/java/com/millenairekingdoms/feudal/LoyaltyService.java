package com.millenairekingdoms.feudal;

import com.millenairekingdoms.economy.EconomyService;
import com.millenairekingdoms.economy.TreasuryService;
import com.millenairekingdoms.feudal.AuthorityService.SeatContext;
import com.millenairekingdoms.feudal.FeudalSavedData.ProsperityTier;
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
import net.minecraft.server.level.ServerPlayer;
import org.millenaire.village.Village;

/**
 * Transparent daily loyalty (0..100), cultural integration, tax relief, unrest warnings, and defeat tracking.
 * All evaluations are chunk-free; bankruptcy checks inspect the capital chest only when it is already loaded.
 */
public final class LoyaltyService {
    public record LoyaltyBreakdown(int currentLoyalty, int roadBonus, int peaceBonus, int seatDevelopmentBonus,
            int taxReliefBonus, int distancePenalty, int culturePenalty,
            int warExhaustionPenalty, int raidLossPenalty, int bankruptPenalty, int netDailyDelta, double authority,
            double integrationRatio, boolean taxReliefActive, boolean unrest, boolean criticalUnrest) {}

    private LoyaltyService() {}

    public static VillageLoyaltyState effectiveState(KingdomSavedData kingdomData, FeudalSavedData feudalData,
            UUID kingdomId, UUID villageId, FeudalConfig.Settings cfg) {
        FeudalConfig.Settings settings = cfg == null ? FeudalConfig.Settings.DEFAULT : cfg;
        Kingdom kingdom = kingdomData == null || kingdomId == null ? null : kingdomData.kingdom(kingdomId);
        if (kingdom != null && villageId != null && villageId.equals(kingdom.capital())) {
            return new VillageLoyaltyState(
                    villageId, kingdomId, 100, settings.integrationRequiredDays(), -1L, -1L);
        }
        VillageLoyaltyState existing = feudalData == null || villageId == null
                ? null
                : feudalData.villageState(villageId);
        if (existing == null || kingdomId == null || !kingdomId.equals(existing.ownerKingdomId())) {
            return new VillageLoyaltyState(villageId, kingdomId, settings.defaultLoyalty(), 0, -1L, -1L);
        }
        return existing;
    }

    public static boolean isKingdomBankrupt(ServerLevel level, KingdomSavedData kingdomData, Kingdom kingdom) {
        if (level == null || kingdomData == null || kingdom == null || kingdom.fallen())
            return false;
        FeudalSavedData feudalData = FeudalConfig.current().enabled() ? FeudalSavedData.get(level) : null;
        return isKingdomBankrupt(level, kingdomData, feudalData, kingdom);
    }

    public static boolean isKingdomBankrupt(
            ServerLevel level, KingdomSavedData kingdomData, FeudalSavedData feudalData, Kingdom kingdom) {
        if (level == null || kingdomData == null || kingdom == null || kingdom.fallen())
            return false;
        if (feudalData != null && feudalData.treasuryDebt(kingdom.id()) > 0L)
            return true;
        return kingdomData.owed(kingdom.id()) <= 0L
                && TreasuryService.loaded(level, kingdom)
                && TreasuryService.stored(level, kingdom).value() <= 0L;
    }

    /** Escalating daily loyalty penalty based on treasury debt depth, or baseline penalty if chest is empty. */
    public static int debtLoyaltyPenalty(
            long debtDeniers, boolean chestEmptyBankrupt, FeudalConfig.Settings cfg) {
        if (debtDeniers > 300L)
            return 6;
        if (debtDeniers > 150L)
            return 5;
        if (debtDeniers > 50L)
            return 4;
        if (debtDeniers > 0L)
            return 3;
        return chestEmptyBankrupt ? cfg.bankruptDailyPenalty() : 0;
    }

    public static LoyaltyBreakdown breakdown(ServerLevel level, KingdomSavedData kingdomData,
            FeudalSavedData feudalData, UUID kingdomId, UUID villageId, long currentDay, FeudalConfig.Settings cfg) {
        FeudalConfig.Settings settings = cfg == null ? FeudalConfig.Settings.DEFAULT : cfg;
        Kingdom kingdom = kingdomData == null || kingdomId == null ? null : kingdomData.kingdom(kingdomId);
        if (kingdom == null || kingdom.fallen() || villageId == null || villageId.equals(kingdom.capital())) {
            return new LoyaltyBreakdown(100, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1.0, 1.0, false, false, false);
        }

        SeatContext ctx = AuthorityService.resolveSeat(level, kingdomData, feudalData, kingdomId, villageId);
        double auth = AuthorityService.authority(ctx, settings);
        VillageLoyaltyState state = effectiveState(kingdomData, feudalData, kingdomId, villageId, settings);

        java.util.List<War> activeWars = kingdomData.activeWars(kingdomId);
        boolean atWar = !activeWars.isEmpty();
        long debt = feudalData != null ? feudalData.treasuryDebt(kingdomId) : 0L;
        boolean emptyChestBankrupt = debt <= 0L
                && kingdomData.owed(kingdomId) <= 0L
                && TreasuryService.loaded(level, kingdom)
                && TreasuryService.stored(level, kingdom).value() <= 0L;
        boolean bankrupt = debt > 0L || emptyChestBankrupt;

        int roadBonus = ctx.roadConnected() ? settings.roadDailyLoyaltyBonus() : 0;
        int peaceBonus = (!atWar && !bankrupt) ? settings.peaceDailyLoyaltyBonus() : 0;
        Village seatVillage = PoliticsService.village(level, ctx.governingSeatId());
        int seatDevelopmentBonus = (!bankrupt && EconomyService.centerLevel(seatVillage) >= 3)
                ? settings.developedSeatDailyLoyaltyBonus()
                : 0;
        boolean relief = state.isTaxReliefActive(currentDay);
        int taxReliefBonus = relief ? settings.taxReliefDailyLoyaltyBonus() : 0;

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
        int bankruptPenalty = debtLoyaltyPenalty(debt, emptyChestBankrupt, settings);

        int net = (roadBonus + peaceBonus + seatDevelopmentBonus + taxReliefBonus)
                - (distancePenalty + culturePenalty + warExhaustionPenalty + raidLossPenalty + bankruptPenalty);
        boolean unrest = state.loyalty() < settings.unrestThreshold();
        boolean criticalUnrest = state.loyalty() < settings.criticalUnrestThreshold();
        return new LoyaltyBreakdown(state.loyalty(), roadBonus, peaceBonus, seatDevelopmentBonus, taxReliefBonus,
                distancePenalty, culturePenalty, warExhaustionPenalty, raidLossPenalty,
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

                // Prosperity progression (Tuzak 2 rule: only drop on raid loss, prolonged war crossing start threshold,
                // or loyalty dropping below tier floors; never punish merely for being declared on).
                boolean warJustProlonged = false;
                for (War activeWar : kingdomData.activeWars(kingdom.id())) {
                    WarClock clock = kingdomData.warClock(activeWar.id());
                    long startDay = clock != null
                            ? clock.startDay()
                            : Math.max(0L, activeWar.startGameTime() / EconomyService.DAY_TICKS);
                    if (Math.max(0L, day - startDay) == cfg.warExhaustionStartDays()) {
                        warJustProlonged = true;
                        break;
                    }
                }
                boolean prolongedWar = bd.warExhaustionPenalty() > 0;
                boolean recentRaidLoss = prev.hasRecentRaidLoss(day, cfg.raidLossMemoryDays());
                ProsperityTier nextTier = prev.prosperityTier();
                int nextStreak = prev.prosperityStreakDays();
                if (warJustProlonged) {
                    nextTier = nextTier.stepDown();
                    nextStreak = 0;
                } else if (prolongedWar || recentRaidLoss) {
                    nextStreak = 0;
                    if (nextTier == ProsperityTier.PROSPEROUS && nextLoyalty < cfg.stableLoyaltyThreshold()) {
                        nextTier = ProsperityTier.STABLE;
                    } else if (nextTier == ProsperityTier.STABLE && nextLoyalty < cfg.unrestThreshold()) {
                        nextTier = ProsperityTier.NORMAL;
                    }
                } else {
                    switch (nextTier) {
                        case NORMAL -> {
                            if (nextLoyalty >= cfg.stableLoyaltyThreshold()) {
                                nextStreak++;
                                if (nextStreak >= cfg.stableRequiredDays()) {
                                    nextTier = ProsperityTier.STABLE;
                                    nextStreak = 0;
                                }
                            } else {
                                nextStreak = 0;
                            }
                        }
                        case STABLE -> {
                            if (nextLoyalty >= cfg.prosperousLoyaltyThreshold()) {
                                nextStreak++;
                                if (nextStreak >= cfg.prosperousRequiredDays()) {
                                    nextTier = ProsperityTier.PROSPEROUS;
                                    nextStreak = 0;
                                }
                            } else if (nextLoyalty < cfg.unrestThreshold()) {
                                nextTier = ProsperityTier.NORMAL;
                                nextStreak = 0;
                            } else {
                                nextStreak = 0;
                            }
                        }
                        case PROSPEROUS -> {
                            if (nextLoyalty < cfg.stableLoyaltyThreshold()) {
                                nextTier = ProsperityTier.STABLE;
                                nextStreak = 0;
                            }
                        }
                    }
                }

                feudalData.putVillageState(new VillageLoyaltyState(member, kingdom.id(), nextLoyalty,
                        nextIntegrationDays, nextRelief, prev.lastRaidLossDay(),
                        nextTier, nextStreak, prev.raidCooldownUntilDay()));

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
                cur.integrationDays(), untilDay, cur.lastRaidLossDay(),
                cur.prosperityTier(), cur.prosperityStreakDays(), cur.raidCooldownUntilDay());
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
                    villageId, owner, cfg.conqueredInitialLoyalty(), 0, -1L, today,
                    ProsperityTier.NORMAL, 0, -1L));
        } else {
            VillageLoyaltyState cur = effectiveState(kingdomData, feudalData, owner, villageId, cfg);
            feudalData.putVillageState(new VillageLoyaltyState(villageId, owner, cur.loyalty(),
                    cur.integrationDays(), cur.taxReliefUntilDay(), today,
                    cur.prosperityTier().stepDown(), 0, cur.raidCooldownUntilDay()));
        }
    }

    public static void onAttackerRaidDefeat(ServerLevel level, KingdomSavedData kingdomData, UUID sourceVillageId) {
        if (level == null)
            return;
        onAttackerRaidDefeat(level, kingdomData, FeudalSavedData.get(level), sourceVillageId);
    }

    /**
     * Applies defeat consequences to an attacking source village: a persistent raid recovery cooldown
     * (applies to capitals and non-capitals alike) and an immediate loyalty drop for non-capital villages.
     */
    public static void onAttackerRaidDefeat(ServerLevel level, KingdomSavedData kingdomData,
            FeudalSavedData feudalData, UUID sourceVillageId) {
        FeudalConfig.Settings cfg = FeudalConfig.current();
        if (level == null || kingdomData == null || feudalData == null || !cfg.enabled() || sourceVillageId == null)
            return;
        long today = Math.max(0L, kingdomData.day());
        if (cfg.raidDefeatCooldownDays() > 0) {
            feudalData.setVillageRaidCooldownUntilDay(sourceVillageId, today + cfg.raidDefeatCooldownDays());
        }
        UUID owner = kingdomData.owner(sourceVillageId);
        if (owner == null)
            return;
        Kingdom kingdom = kingdomData.kingdom(owner);
        if (kingdom == null || kingdom.fallen() || sourceVillageId.equals(kingdom.capital()))
            return;
        if (cfg.raidDefeatLoyaltyPenalty() > 0) {
            VillageLoyaltyState cur = effectiveState(kingdomData, feudalData, owner, sourceVillageId, cfg);
            int nextLoyalty = Math.clamp(cur.loyalty() - cfg.raidDefeatLoyaltyPenalty(), 0, 100);
            feudalData.putVillageState(new VillageLoyaltyState(sourceVillageId, owner, nextLoyalty,
                    cur.integrationDays(), cur.taxReliefUntilDay(), cur.lastRaidLossDay(),
                    cur.prosperityTier(), cur.prosperityStreakDays(), cur.raidCooldownUntilDay()));
        }
    }

    public record EmergencyTaxResult(long collected, long debtCleared, long deliveredToTreasury) {}

    /** Player-ruler entry point to levy an Emergency War Tax. */
    public static EmergencyTaxResult levyPlayerEmergencyWarTax(ServerPlayer player) {
        ServerLevel level = player.serverLevel();
        Kingdom kingdom = PoliticsService.ruledKingdom(player);
        KingdomSavedData data = KingdomSavedData.get(level);
        KingdomException.check(data.mayDecide(kingdom.id(), player.getUUID())
                        && PoliticsService.reputation(level, kingdom, player.getUUID()) >= PoliticsService.DECISION_REPUTATION,
                "millenairekingdoms.feudal.authority", "Current rule and reputation are required.");
        return levyEmergencyWarTax(level, data, FeudalSavedData.get(level), kingdom.id(), FeudalConfig.current());
    }

    /**
     * Levies an Emergency War Tax: collects {@code emergencyTaxGrossDays} days of gross tax immediately,
     * pays down treasury debt first, and delivers any remainder to the capital treasury at the cost of
     * {@code emergencyTaxLoyaltyCost} loyalty across all non-capital member villages.
     */
    public static EmergencyTaxResult levyEmergencyWarTax(ServerLevel level, KingdomSavedData data,
            FeudalSavedData feudalData, UUID kingdomId, FeudalConfig.Settings cfg) {
        FeudalConfig.Settings settings = cfg == null ? FeudalConfig.current() : cfg;
        KingdomException.check(settings.enabled(), "millenairekingdoms.feudal.disabled",
                "Feudal mechanics are currently disabled.");
        Kingdom kingdom = data == null || kingdomId == null ? null : data.kingdom(kingdomId);
        KingdomException.check(kingdom != null && kingdom.active() && !kingdom.fallen(),
                "millenairekingdoms.feudal.invalid_kingdom", "Kingdom must be active.");
        long currentDay = Math.max(0L, data.day());
        long lastDay = feudalData.emergencyTaxLastDay(kingdomId);
        KingdomException.check(lastDay < 0L || currentDay - lastDay >= settings.emergencyTaxCooldownDays(),
                "millenairekingdoms.feudal.emergency_tax_cooldown",
                "Emergency war tax is on cooldown until day %s.",
                lastDay + settings.emergencyTaxCooldownDays());
        long grossPerDay = EconomyService.grossDailyIncome(level, data, feudalData, kingdomId);
        KingdomException.check(grossPerDay > 0L,
                "millenairekingdoms.feudal.emergency_tax_no_income",
                "Kingdom has no gross daily tax income to levy.");

        long collected = grossPerDay * settings.emergencyTaxGrossDays();
        for (UUID member : data.members(kingdomId)) {
            if (member.equals(kingdom.capital()))
                continue;
            VillageLoyaltyState cur = effectiveState(data, feudalData, kingdomId, member, settings);
            int nextLoyalty = Math.clamp(cur.loyalty() - settings.emergencyTaxLoyaltyCost(), 0, 100);
            ProsperityTier nextTier = cur.prosperityTier();
            if (nextTier == ProsperityTier.PROSPEROUS && nextLoyalty < settings.stableLoyaltyThreshold())
                nextTier = ProsperityTier.STABLE;
            else if (nextTier == ProsperityTier.STABLE && nextLoyalty < settings.unrestThreshold())
                nextTier = ProsperityTier.NORMAL;
            feudalData.putVillageState(new VillageLoyaltyState(member, kingdomId, nextLoyalty,
                    cur.integrationDays(), cur.taxReliefUntilDay(), cur.lastRaidLossDay(),
                    nextTier, 0, cur.raidCooldownUntilDay()));
        }

        feudalData.setEmergencyTaxLastDay(kingdomId, currentDay);
        long debtCleared = feudalData.reduceTreasuryDebt(kingdomId, collected);
        long excess = collected - debtCleared;
        if (excess > 0L) {
            feudalData.addCrownOwed(kingdomId, excess);
            VassalService.deliverCrownOwed(level, data, feudalData, kingdomId);
        }
        return new EmergencyTaxResult(collected, debtCleared, excess);
    }
}
