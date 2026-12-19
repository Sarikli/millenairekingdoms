package com.millenairekingdoms.feudal;

import com.millenairekingdoms.autonomy.Military;
import com.millenairekingdoms.economy.EconomyService;
import com.millenairekingdoms.feudal.FeudalSavedData.CrownClaim;
import com.millenairekingdoms.feudal.FeudalSavedData.TributeShipment;
import com.millenairekingdoms.feudal.FeudalSavedData.TributeStatus;
import com.millenairekingdoms.feudal.FeudalSavedData.VassalContract;
import com.millenairekingdoms.kingdom.KingdomSavedData;
import com.millenairekingdoms.kingdom.KingdomSavedData.Kingdom;
import com.millenairekingdoms.kingdom.KingdomSavedData.War;
import com.millenairekingdoms.kingdom.KingdomSavedData.WarClock;
import com.millenairekingdoms.kingdom.KingdomSavedData.WarStatus;
import com.millenairekingdoms.march.MarchService;
import com.millenairekingdoms.politics.DiplomacyService;
import com.millenairekingdoms.politics.PoliticsService;
import com.millenairekingdoms.roads.RoadConfig;
import com.millenairekingdoms.roads.RoadRouteSolver;
import com.millenairekingdoms.shipping.RoyalShipmentConfig;
import com.millenairekingdoms.economy.RoyalPrices;
import com.millenairekingdoms.util.KingdomException;
import java.util.List;
import java.util.UUID;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import org.millenaire.building.BuildingInventory;
import org.millenaire.village.Village;

/**
 * Vassal kingdoms (max hierarchy depth 1): daily tribute accrual and physical caravan delivery over cross-border
 * roads, suzerain auto-defense (or breach-of-protection dissolution when busy), and Independence Wars.
 */
public final class VassalService {
    private static final int MAX_TERMINAL_TRIBUTE_RECORDS = 64;

    private VassalService() {}

    public static VassalContract activeContract(KingdomSavedData kingdomData, FeudalSavedData feudalData,
            UUID vassalKingdomId) {
        if (kingdomData == null || feudalData == null || vassalKingdomId == null)
            return null;
        VassalContract vc = feudalData.vassalContract(vassalKingdomId);
        if (vc == null || vc.vassalKingdomId().equals(vc.suzerainKingdomId()))
            return null;
        Kingdom vassal = kingdomData.kingdom(vc.vassalKingdomId());
        Kingdom suzerain = kingdomData.kingdom(vc.suzerainKingdomId());
        if (vassal == null || vassal.fallen() || !vassal.active()
                || suzerain == null || suzerain.fallen() || !suzerain.active())
            return null;
        if (feudalData.vassalContract(vc.suzerainKingdomId()) != null)
            return null;
        if (MarchService.atWar(kingdomData, vc.vassalKingdomId(), vc.suzerainKingdomId()))
            return null;
        return vc;
    }

    public static boolean areFeudallyLinked(KingdomSavedData kingdomData, FeudalSavedData feudalData,
            UUID kingdomA, UUID kingdomB) {
        if (kingdomData == null || feudalData == null || kingdomA == null || kingdomB == null
                || kingdomA.equals(kingdomB))
            return false;
        VassalContract aToB = activeContract(kingdomData, feudalData, kingdomA);
        if (aToB != null && kingdomB.equals(aToB.suzerainKingdomId()))
            return true;
        VassalContract bToA = activeContract(kingdomData, feudalData, kingdomB);
        return bToA != null && kingdomA.equals(bToA.suzerainKingdomId());
    }

    public static long tributeShare(long grossIncome, VassalContract contract) {
        if (contract == null || grossIncome <= 0L)
            return 0L;
        int pct = Math.clamp(contract.tributePercent(), 0, 75);
        return (grossIncome * pct) / 100L;
    }

    public static long dailyTributeWithheld(KingdomSavedData kingdomData, FeudalSavedData feudalData,
            UUID kingdomId, long grossIncome) {
        return tributeShare(grossIncome, activeContract(kingdomData, feudalData, kingdomId));
    }

    public static VassalContract establishVassalage(ServerLevel level, KingdomSavedData kingdomData,
            FeudalSavedData feudalData, UUID vassalKingdomId, UUID suzerainKingdomId, Integer customTributePercent,
            FeudalConfig.Settings cfg) {
        FeudalConfig.Settings settings = cfg == null ? FeudalConfig.current() : cfg;
        KingdomException.check(settings.enabled(), "millenairekingdoms.feudal.disabled",
                "Feudal mechanics are currently disabled.");
        KingdomException.check(vassalKingdomId != null && suzerainKingdomId != null
                        && !vassalKingdomId.equals(suzerainKingdomId),
                "millenairekingdoms.feudal.invalid_kingdom", "Select two distinct active kingdoms.");
        Kingdom vassal = validateLivingKingdom(kingdomData, vassalKingdomId);
        Kingdom suzerain = validateLivingKingdom(kingdomData, suzerainKingdomId);
        KingdomException.check(!MarchService.atWar(kingdomData, vassalKingdomId, suzerainKingdomId),
                "millenairekingdoms.feudal.vassal_at_war",
                "Kingdoms at war cannot enter a vassal contract.");
        KingdomException.check(feudalData.vassalContract(suzerainKingdomId) == null,
                "millenairekingdoms.feudal.suzerain_is_vassal",
                "A vassal kingdom cannot have vassals of its own (maximum hierarchy depth is 1).");
        KingdomException.check(feudalData.vassalsOf(vassalKingdomId).isEmpty(),
                "millenairekingdoms.feudal.vassal_has_vassals",
                "A kingdom that already holds vassals cannot become a vassal itself.");
        VassalContract existing = feudalData.vassalContract(vassalKingdomId);
        KingdomException.check(existing == null || existing.suzerainKingdomId().equals(suzerainKingdomId),
                "millenairekingdoms.feudal.already_vassal",
                "This kingdom is already bound as a vassal to another suzerain.");

        int pct = customTributePercent == null
                ? Math.clamp(settings.vassalDefaultTributePercent(), 0, 75)
                : Math.clamp(customTributePercent, 0, 75);
        long day = Math.max(0L, kingdomData.day());
        VassalContract contract = new VassalContract(vassalKingdomId, suzerainKingdomId, pct, day,
                existing == null ? -1L : existing.lastTributeDay());
        feudalData.putVassalContract(contract);
        feudalData.removeClaim(vassalKingdomId, suzerainKingdomId);
        feudalData.removeClaim(suzerainKingdomId, vassalKingdomId);
        for (FeudalSavedData.DefensivePact dp : feudalData.pactsOf(vassalKingdomId)) {
            feudalData.removePact(dp.kingdoms().low(), dp.kingdoms().high());
        }
        for (FeudalSavedData.DiplomaticProposal prop : feudalData.allProposals()) {
            if (vassalKingdomId.equals(prop.proposerKingdomId())
                    || vassalKingdomId.equals(prop.recipientKingdomId())) {
                feudalData.removeProposal(prop.id());
            }
        }

        PoliticsService.notifyRuler(level, suzerainKingdomId,
                Component.translatableWithFallback("millenairekingdoms.feudal.vassal_established",
                                "[Kingdoms] %s is now a vassal of %s (%s%% tribute).",
                                vassal.name(), suzerain.name(), pct)
                        .withStyle(ChatFormatting.GOLD));
        PoliticsService.notifyRuler(level, vassalKingdomId,
                Component.translatableWithFallback("millenairekingdoms.feudal.vassal_established",
                                "[Kingdoms] %s is now a vassal of %s (%s%% tribute).",
                                vassal.name(), suzerain.name(), pct)
                        .withStyle(ChatFormatting.GOLD));
        return contract;
    }

    public static void releaseVassal(ServerLevel level, KingdomSavedData kingdomData, FeudalSavedData feudalData,
            UUID suzerainKingdomId, UUID vassalKingdomId) {
        VassalContract vc = feudalData == null ? null : feudalData.vassalContract(vassalKingdomId);
        KingdomException.check(vc != null && vc.suzerainKingdomId().equals(suzerainKingdomId),
                "millenairekingdoms.feudal.not_your_vassal",
                "This kingdom is not a vassal of the specified suzerain.");
        feudalData.removeVassalContract(vassalKingdomId);
        refundPendingTribute(level, kingdomData, feudalData, vassalKingdomId);

        Kingdom vassal = kingdomData.kingdom(vassalKingdomId);
        Kingdom suzerain = kingdomData.kingdom(suzerainKingdomId);
        if (vassal != null && suzerain != null) {
            Component alert = Component.translatableWithFallback("millenairekingdoms.feudal.vassal_released",
                            "[Kingdoms] %s has been released from vassalage to %s.",
                            vassal.name(), suzerain.name())
                    .withStyle(ChatFormatting.GREEN);
            PoliticsService.notifyRuler(level, suzerainKingdomId, alert);
            PoliticsService.notifyRuler(level, vassalKingdomId, alert);
        }
    }

    public static void reconcileVassals(ServerLevel level, KingdomSavedData kingdomData, FeudalSavedData feudalData,
            long day, FeudalConfig.Settings cfg) {
        if (kingdomData == null || feudalData == null)
            return;
        FeudalConfig.Settings settings = cfg == null ? FeudalConfig.current() : cfg;

        for (VassalContract vc : feudalData.allVassalContracts()) {
            Kingdom vassal = kingdomData.kingdom(vc.vassalKingdomId());
            Kingdom suzerain = kingdomData.kingdom(vc.suzerainKingdomId());
            boolean invalid = vc.vassalKingdomId().equals(vc.suzerainKingdomId())
                    || vassal == null || vassal.fallen()
                    || suzerain == null || suzerain.fallen()
                    || feudalData.vassalContract(vc.suzerainKingdomId()) != null
                    || MarchService.atWar(kingdomData, vc.vassalKingdomId(), vc.suzerainKingdomId());
            if (invalid) {
                feudalData.removeVassalContract(vc.vassalKingdomId());
                if (vassal != null && !vassal.fallen())
                    refundPendingTribute(level, kingdomData, feudalData, vc.vassalKingdomId());
                else
                    cancelInTransitWithoutRefund(level, feudalData, vc.vassalKingdomId());
            }
        }

        for (UUID warId : List.copyOf(feudalData.independenceWars())) {
            War war = kingdomData.war(warId);
            if (war == null || war.status() == WarStatus.CONQUERED) {
                feudalData.unmarkIndependenceWar(warId);
                continue;
            }
            if (war.status() == WarStatus.PEACE) {
                onWarPeace(level, kingdomData, feudalData, war, settings);
                continue;
            }
            WarClock clock = kingdomData.warClock(war.id());
            if (clock == null)
                continue;
            long heldDays = day - clock.startDay();
            long idleDays = day - clock.lastProgressDay();
            int minIdle = Math.max(1, settings.independenceHoldDays() / 2);
            boolean unbreached = war.initialDefenderMembers().isEmpty()
                    ? kingdomData.capitalWins(war) == 0
                    : !kingdomData.capitalOpen(war);
            boolean canSettle = heldDays >= settings.independenceHoldDays()
                    && unbreached
                    && idleDays >= minIdle
                    && kingdomData.activeConquests(war.attackerKingdom()) == 0
                    && kingdomData.activeConquests(war.defenderKingdom()) == 0;
            if (canSettle) {
                try {
                    kingdomData.peace(war.id(), KingdomSavedData.NPC_PEACE_REASON, settings.independenceTruceDays());
                    DiplomacyService.treaty(level, kingdomData, war);
                    onWarPeace(level, kingdomData, feudalData, war, settings);
                } catch (IllegalArgumentException ignored) {
                    // Active conquest cleanup may still be pending; retry next day.
                }
            }
        }
    }

    public static void onWarPeace(ServerLevel level, KingdomSavedData kingdomData, FeudalSavedData feudalData,
            War war, FeudalConfig.Settings cfg) {
        if (war == null || feudalData == null || !feudalData.isIndependenceWar(war.id()))
            return;
        feudalData.unmarkIndependenceWar(war.id());
        feudalData.removeClaim(war.attackerKingdom(), war.defenderKingdom());
        Kingdom suzerain = kingdomData == null ? null : kingdomData.kingdom(war.attackerKingdom());
        Kingdom vassal = kingdomData == null ? null : kingdomData.kingdom(war.defenderKingdom());
        if (level != null && vassal != null && suzerain != null) {
            int truceDays = cfg == null ? FeudalConfig.Settings.DEFAULT.independenceTruceDays()
                    : cfg.independenceTruceDays();
            Component alert = Component.translatableWithFallback("millenairekingdoms.feudal.independence_won",
                            "[Kingdoms] %s secured independence from %s (%s-day truce).",
                            vassal.name(), suzerain.name(), truceDays)
                    .withStyle(ChatFormatting.GREEN);
            PoliticsService.notifyRuler(level, vassal.id(), alert);
            PoliticsService.notifyRuler(level, suzerain.id(), alert);
        }
    }

    public static boolean runDay(ServerLevel level, KingdomSavedData kingdomData, long day) {
        if (level == null)
            return false;
        return runDay(level, kingdomData, FeudalSavedData.get(level), day, FeudalConfig.current());
    }

    public static boolean runDay(ServerLevel level, KingdomSavedData kingdomData, FeudalSavedData feudalData,
            long day, FeudalConfig.Settings cfg) {
        if (level == null || kingdomData == null || feudalData == null || cfg == null || !cfg.enabled())
            return false;
        if (day <= feudalData.lastVassalDay())
            return false;

        reconcileVassals(level, kingdomData, feudalData, day, cfg);

        int interval = Math.max(1, cfg.vassalTributeIntervalDays());
        long nowTick = Math.max(0L, level.getGameTime());
        for (VassalContract vc : feudalData.allVassalContracts()) {
            VassalContract valid = activeContract(kingdomData, feudalData, vc.vassalKingdomId());
            if (valid == null)
                continue;
            long gross = EconomyService.grossDailyIncome(level, kingdomData, feudalData, valid.vassalKingdomId());
            long tribute = tributeShare(gross, valid);
            if (tribute > 0L)
                feudalData.addTributeAccrued(valid.vassalKingdomId(), tribute);

            long accrued = feudalData.tributeAccrued(valid.vassalKingdomId());
            boolean due = valid.lastTributeDay() < 0L || (day - valid.lastTributeDay()) >= interval;
            if (accrued > 0L && due && feudalData.activeTributeForVassal(valid.vassalKingdomId()) == null) {
                Kingdom vassal = kingdomData.kingdom(valid.vassalKingdomId());
                Kingdom suzerain = kingdomData.kingdom(valid.suzerainKingdomId());
                if (vassal == null || suzerain == null)
                    continue;
                long duration = tributeTravelDuration(level, vassal, suzerain);
                TributeShipment shipment = new TributeShipment(
                        UUID.randomUUID(),
                        vassal.id(),
                        suzerain.id(),
                        vassal.capital(),
                        suzerain.capital(),
                        accrued,
                        day,
                        nowTick,
                        nowTick + duration,
                        TributeStatus.IN_TRANSIT);
                feudalData.clearTributeAccrued(vassal.id());
                feudalData.putVassalContract(new VassalContract(
                        valid.vassalKingdomId(), valid.suzerainKingdomId(), valid.tributePercent(),
                        valid.startDay(), day));
                feudalData.putTributeShipment(shipment);
                MarchService.ensureTributeCaravan(level, shipment);
            }
        }

        feudalData.setLastVassalDay(day);
        feudalData.pruneTerminalTributeShipments(MAX_TERMINAL_TRIBUTE_RECORDS);
        tick(level, kingdomData, feudalData);
        deliverAllCrownOwed(level, kingdomData, feudalData);
        return true;
    }

    public static void tick(ServerLevel level, KingdomSavedData kingdomData) {
        if (level == null || kingdomData == null || !FeudalConfig.current().enabled())
            return;
        tick(level, kingdomData, FeudalSavedData.get(level));
    }

    public static void tick(ServerLevel level, KingdomSavedData kingdomData, FeudalSavedData feudalData) {
        if (level == null || kingdomData == null || feudalData == null)
            return;
        long now = level.getGameTime();
        for (TributeShipment ts : feudalData.inTransitTributeShipments()) {
            Kingdom vassal = kingdomData.kingdom(ts.vassalKingdomId());
            Kingdom suzerain = kingdomData.kingdom(ts.suzerainKingdomId());
            VassalContract vc = feudalData.vassalContract(ts.vassalKingdomId());
            boolean invalid = vassal == null || vassal.fallen() || suzerain == null || suzerain.fallen()
                    || vc == null || !ts.suzerainKingdomId().equals(vc.suzerainKingdomId())
                    || MarchService.atWar(kingdomData, ts.vassalKingdomId(), ts.suzerainKingdomId());
            if (invalid) {
                cancelTributeShipment(level, kingdomData, feudalData, ts, vassal != null && !vassal.fallen());
                continue;
            }
            MarchService.ensureTributeCaravan(level, ts);
            if (now >= ts.dueTick() && !MarchService.holdsDelivery(level, ts.id())) {
                feudalData.putTributeShipment(new TributeShipment(
                        ts.id(), ts.vassalKingdomId(), ts.suzerainKingdomId(), ts.sourceCapitalId(),
                        ts.destinationCapitalId(), ts.amountDeniers(), ts.dispatchedDay(), ts.dispatchedTick(),
                        ts.dueTick(), TributeStatus.DELIVERED));
                MarchService.removeCaravan(level, ts.id());
                if (ts.amountDeniers() > 0L) {
                    feudalData.addCrownOwed(ts.suzerainKingdomId(), ts.amountDeniers());
                    deliverCrownOwed(level, kingdomData, feudalData, ts.suzerainKingdomId());
                }
            }
        }
    }

    public static void deliverAllCrownOwed(ServerLevel level, KingdomSavedData kingdomData,
            FeudalSavedData feudalData) {
        if (level == null || kingdomData == null || feudalData == null)
            return;
        for (UUID kingdomId : feudalData.crownOwed().keySet()) {
            deliverCrownOwed(level, kingdomData, feudalData, kingdomId);
        }
    }

    public static long deliverCrownOwed(ServerLevel level, KingdomSavedData kingdomData, FeudalSavedData feudalData,
            UUID kingdomId) {
        if (level == null || kingdomData == null || feudalData == null || kingdomId == null)
            return 0L;
        long owed = feudalData.crownOwed(kingdomId);
        if (owed <= 0L)
            return 0L;
        Kingdom kingdom = kingdomData.kingdom(kingdomId);
        if (kingdom == null || kingdom.fallen())
            return 0L;
        BuildingInventory storage = EconomyService.storage(level, kingdom);
        if (storage == null)
            return 0L;
        long delivered = EconomyService.deliverCoinsToStorage(level, storage, owed);
        if (delivered <= 0L)
            return 0L;
        feudalData.consumeCrownOwed(kingdomId, delivered);
        return delivered;
    }

    public static War declareIndependenceWar(ServerLevel level, KingdomSavedData kingdomData,
            FeudalSavedData feudalData, UUID vassalKingdomId, long gameTime, FeudalConfig.Settings cfg) {
        FeudalConfig.Settings settings = cfg == null ? FeudalConfig.current() : cfg;
        KingdomException.check(settings.enabled(), "millenairekingdoms.feudal.disabled",
                "Feudal mechanics are currently disabled.");
        VassalContract vc = activeContract(kingdomData, feudalData, vassalKingdomId);
        KingdomException.check(vc != null, "millenairekingdoms.feudal.not_a_vassal",
                "This kingdom is not currently a vassal.");
        UUID suzerainId = vc.suzerainKingdomId();
        Kingdom vassal = validateLivingKingdom(kingdomData, vassalKingdomId);
        Kingdom suzerain = validateLivingKingdom(kingdomData, suzerainId);
        long day = Math.max(0L, kingdomData.day());
        long truceUntil = kingdomData.truceUntil(vassalKingdomId, suzerainId);
        KingdomException.check(truceUntil <= day, "millenairekingdoms.war.truce",
                "%s and %s are bound by a truce until day %s.", vassal.name(), suzerain.name(), truceUntil);

        // Suzerain is the subjugating attacker and vassal defends, preventing instant-peace exploitation.
        War war = kingdomData.declareWar(suzerainId, vassalKingdomId, gameTime);
        feudalData.removeVassalContract(vassalKingdomId);
        refundPendingTribute(level, kingdomData, feudalData, vassalKingdomId);
        feudalData.putClaim(new CrownClaim(
                suzerainId, vassalKingdomId, vassal.capital(), day,
                day + Math.max(1, settings.crownClaimDurationDays()), "INDEPENDENCE_WAR"));
        feudalData.markIndependenceWar(war.id());

        Component alert = Component.translatableWithFallback("millenairekingdoms.feudal.independence_war_declared",
                        "[Kingdoms] %s declared an Independence War against %s!",
                        vassal.name(), suzerain.name())
                .withStyle(ChatFormatting.RED);
        PoliticsService.notifyRuler(level, suzerainId, alert);
        PoliticsService.notifyRuler(level, vassalKingdomId, alert);
        return war;
    }

    public static War declareExternalWarWithFeudalRules(ServerLevel level, KingdomSavedData kingdomData,
            FeudalSavedData feudalData, UUID attackerKingdomId, UUID targetKingdomId, long gameTime,
            FeudalConfig.Settings cfg) {
        FeudalConfig.Settings settings = cfg == null ? FeudalConfig.current() : cfg;
        Kingdom attacker = validateLivingKingdom(kingdomData, attackerKingdomId);
        Kingdom target = validateLivingKingdom(kingdomData, targetKingdomId);
        KingdomException.check(!attackerKingdomId.equals(targetKingdomId), "millenairekingdoms.politics.war_self",
                "A kingdom cannot declare war on itself.");

        VassalContract attackerContract = activeContract(kingdomData, feudalData, attackerKingdomId);
        if (attackerContract != null) {
            if (targetKingdomId.equals(attackerContract.suzerainKingdomId())) {
                return declareIndependenceWar(level, kingdomData, feudalData, attackerKingdomId, gameTime, settings);
            }
            throw new KingdomException("millenairekingdoms.feudal.vassal_cannot_attack",
                    "A vassal kingdom cannot declare external wars while bound to a suzerain.");
        }

        VassalContract targetContract = activeContract(kingdomData, feudalData, targetKingdomId);
        if (targetContract != null) {
            UUID suzerainId = targetContract.suzerainKingdomId();
            if (attackerKingdomId.equals(suzerainId)) {
                throw new KingdomException("millenairekingdoms.feudal.cannot_attack_own_vassal",
                        "A suzerain cannot declare war on its own vassal.");
            }
            if (settings.vassalAutoDefense()) {
                Kingdom suzerain = kingdomData.kingdom(suzerainId);
                boolean suzerainFree = suzerain != null && suzerain.active() && !suzerain.fallen()
                        && kingdomData.activeWar(suzerainId) == null
                        && kingdomData.activeConquests(suzerainId) == 0;
                if (suzerainFree) {
                    long day = Math.max(0L, kingdomData.day());
                    long truceUntil = kingdomData.truceUntil(attackerKingdomId, suzerainId);
                    KingdomException.check(truceUntil <= day, "millenairekingdoms.war.truce",
                            "%s and %s are bound by a truce until day %s.",
                            attacker.name(), suzerain.name(), truceUntil);
                    War war = kingdomData.declareWar(attackerKingdomId, suzerainId, gameTime);
                    Component alert = Component.translatableWithFallback(
                                    "millenairekingdoms.feudal.auto_defense_triggered",
                                    "[Kingdoms] %s intervened to defend its vassal %s against %s!",
                                    suzerain.name(), target.name(), attacker.name())
                            .withStyle(ChatFormatting.RED);
                    PoliticsService.notifyRuler(level, suzerainId, alert);
                    PoliticsService.notifyRuler(level, targetKingdomId, alert);
                    return war;
                }
                // Breach of protection: suzerain is busy in another conflict, so vassalage dissolves.
                feudalData.removeVassalContract(targetKingdomId);
                refundPendingTribute(level, kingdomData, feudalData, targetKingdomId);
                if (suzerain != null) {
                    Component breach = Component.translatableWithFallback(
                                    "millenairekingdoms.feudal.suzerain_breached_protection",
                                    "[Kingdoms] %s failed to defend %s against %s; the vassal contract is dissolved.",
                                    suzerain.name(), target.name(), attacker.name())
                            .withStyle(ChatFormatting.GOLD);
                    PoliticsService.notifyRuler(level, targetKingdomId, breach);
                    PoliticsService.notifyRuler(level, suzerainId, breach);
                }
            }
        }

        long day = Math.max(0L, kingdomData.day());
        KingdomException.check(!FeudalDiplomacyService.hasActivePact(feudalData, attackerKingdomId, targetKingdomId, day),
                "millenairekingdoms.feudal.pact_blocks_war",
                "Break the active defensive pact before declaring war on this ally.");
        return FeudalDiplomacyService.resolveDefensivePactResponse(
                level, kingdomData, feudalData, attackerKingdomId, targetKingdomId, gameTime, settings);
    }

    public static void refundPendingTribute(ServerLevel level, KingdomSavedData kingdomData,
            FeudalSavedData feudalData, UUID vassalKingdomId) {
        long accrued = feudalData.clearTributeAccrued(vassalKingdomId);
        if (accrued > 0L)
            feudalData.addCrownOwed(vassalKingdomId, accrued);
        for (TributeShipment ts : feudalData.inTransitTributeShipments()) {
            if (vassalKingdomId.equals(ts.vassalKingdomId())) {
                cancelTributeShipment(level, kingdomData, feudalData, ts, true);
            }
        }
        deliverCrownOwed(level, kingdomData, feudalData, vassalKingdomId);
    }

    private static void cancelInTransitWithoutRefund(ServerLevel level, FeudalSavedData feudalData,
            UUID vassalKingdomId) {
        feudalData.clearTributeAccrued(vassalKingdomId);
        for (TributeShipment ts : feudalData.inTransitTributeShipments()) {
            if (vassalKingdomId.equals(ts.vassalKingdomId())) {
                feudalData.putTributeShipment(new TributeShipment(
                        ts.id(), ts.vassalKingdomId(), ts.suzerainKingdomId(), ts.sourceCapitalId(),
                        ts.destinationCapitalId(), ts.amountDeniers(), ts.dispatchedDay(), ts.dispatchedTick(),
                        ts.dueTick(), TributeStatus.CANCELLED));
                MarchService.removeCaravan(level, ts.id());
            }
        }
    }

    private static void cancelTributeShipment(ServerLevel level, KingdomSavedData kingdomData,
            FeudalSavedData feudalData, TributeShipment ts, boolean refundToVassal) {
        feudalData.putTributeShipment(new TributeShipment(
                ts.id(), ts.vassalKingdomId(), ts.suzerainKingdomId(), ts.sourceCapitalId(),
                ts.destinationCapitalId(), ts.amountDeniers(), ts.dispatchedDay(), ts.dispatchedTick(),
                ts.dueTick(), TributeStatus.CANCELLED));
        MarchService.removeCaravan(level, ts.id());
        if (refundToVassal && ts.amountDeniers() > 0L) {
            feudalData.addCrownOwed(ts.vassalKingdomId(), ts.amountDeniers());
            deliverCrownOwed(level, kingdomData, feudalData, ts.vassalKingdomId());
        }
    }

    private static long tributeTravelDuration(ServerLevel level, Kingdom vassal, Kingdom suzerain) {
        Village src = PoliticsService.village(level, vassal.capital());
        Village dst = PoliticsService.village(level, suzerain.capital());
        long distance = 200L;
        if (src != null && dst != null && src.getCenter() != null && dst.getCenter() != null) {
            distance = Math.max(1L, (long) Math.ceil(Math.hypot(
                    (double) src.getCenter().getX() - dst.getCenter().getX(),
                    (double) src.getCenter().getZ() - dst.getCenter().getZ())));
        }
        long duration = RoyalShipmentConfig.transit().duration(distance);
        RoadConfig.Settings roadCfg = RoadConfig.current();
        if (roadCfg.enabled()
                && RoadRouteSolver.tributeRoute(level, vassal.id(), suzerain.id(),
                        vassal.capital(), suzerain.capital()) != null) {
            duration = RoyalPrices.roadAcceleratedDuration(duration, roadCfg.shipmentDurationReductionPercent());
        }
        return Math.max(20L, duration);
    }

    private static Kingdom validateLivingKingdom(KingdomSavedData kingdomData, UUID kingdomId) {
        Kingdom kingdom = kingdomData == null || kingdomId == null ? null : kingdomData.kingdom(kingdomId);
        KingdomException.check(kingdom != null && kingdom.active() && !kingdom.fallen(),
                "millenairekingdoms.feudal.invalid_kingdom", "This kingdom is not active.");
        return kingdom;
    }

    /** Unused helper guard kept out; exposed for callers needing quick military comparison. */
    static boolean canVassalChallengeSuzerain(ServerLevel level, KingdomSavedData data, UUID vassalId,
            UUID suzerainId) {
        return Military.strength(level, data, vassalId) * 4L >= Military.defence(level, data, suzerainId) * 3L;
    }
}
