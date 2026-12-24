package com.millenairekingdoms.feudal;

import com.millenairekingdoms.autonomy.Military;
import com.millenairekingdoms.economy.EconomyService;
import com.millenairekingdoms.economy.RoyalPrices;
import com.millenairekingdoms.feudal.FeudalSavedData.CrownClaim;
import com.millenairekingdoms.feudal.FeudalSavedData.TributeShipment;
import com.millenairekingdoms.feudal.FeudalSavedData.TributeStatus;
import com.millenairekingdoms.feudal.FeudalSavedData.VassalContract;
import com.millenairekingdoms.feudal.FeudalSavedData.VillageLoyaltyState;
import com.millenairekingdoms.kingdom.KingdomSavedData;
import com.millenairekingdoms.kingdom.KingdomSavedData.Kingdom;
import com.millenairekingdoms.kingdom.KingdomSavedData.SecessionSpec;
import com.millenairekingdoms.kingdom.KingdomSavedData.War;
import com.millenairekingdoms.kingdom.KingdomSavedData.WarClock;
import com.millenairekingdoms.kingdom.KingdomSavedData.WarStatus;
import com.millenairekingdoms.march.MarchService;
import com.millenairekingdoms.politics.DiplomacyService;
import com.millenairekingdoms.politics.PoliticsService;
import com.millenairekingdoms.roads.RoadConfig;
import com.millenairekingdoms.roads.RoadRouteSolver;
import com.millenairekingdoms.shipping.RoyalShipmentConfig;
import com.millenairekingdoms.util.KingdomException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import org.millenaire.building.BuildingInventory;
import org.millenaire.culture.ModCultures;
import org.millenaire.village.Village;

/**
 * Unified vassal kingdoms (max hierarchy depth 1): creating vassals from own developed member villages, transferring
 * villages to existing vassals, adjustable 0..50% tribute rate, daily vassal loyalty with tribute withholding (<50),
 * logarithmic independence rebellion risk (<25), domino chain vassal uprisings (<50), physical tribute caravans, and
 * full multi-front alliance/vassal war entry.
 */
public final class VassalService {
    private static final int MAX_TERMINAL_TRIBUTE_RECORDS = 64;

    public record VassalLoyaltyBreakdown(int currentLoyalty, int roadBonus, int cultureBonus, int culturePenalty,
            int distancePenalty, int relationDelta, int powerBalanceDelta, int tributeDelta,
            int suzerainCrisisPenalty, int netDailyDelta, boolean roadConnected, boolean sameCulture,
            boolean tributeWithheld, double rebellionChance) {}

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
        if (contract == null || contract.tributeWithheld() || grossIncome <= 0L)
            return 0L;
        int pct = Math.clamp(contract.tributePercent(), 0, 50);
        return (grossIncome * pct) / 100L;
    }

    public static long dailyTributeWithheld(KingdomSavedData kingdomData, FeudalSavedData feudalData,
            UUID kingdomId, long grossIncome) {
        return tributeShare(grossIncome, activeContract(kingdomData, feudalData, kingdomId));
    }

    /** Daily logarithmic independence war probability once loyalty drops below {@code vassalRebellionThreshold}. */
    public static double rebellionProbability(int loyalty, FeudalConfig.Settings cfg) {
        int threshold = cfg == null ? FeudalConfig.Settings.DEFAULT.vassalRebellionThreshold()
                : Math.max(1, cfg.vassalRebellionThreshold());
        if (loyalty >= threshold)
            return 0.0;
        if (loyalty <= 0)
            return 1.0;
        return Math.clamp(1.0 - Math.log(loyalty + 1.0) / Math.log(threshold + 1.0), 0.0, 1.0);
    }

    public static VassalLoyaltyBreakdown loyaltyBreakdown(ServerLevel level, KingdomSavedData kingdomData,
            FeudalSavedData feudalData, VassalContract contract, FeudalConfig.Settings cfg) {
        FeudalConfig.Settings settings = cfg == null ? FeudalConfig.Settings.DEFAULT : cfg;
        if (contract == null) {
            return new VassalLoyaltyBreakdown(100, 0, 0, 0, 0, 0, 0, 0, 0, 0, false, true, false, 0.0);
        }
        Kingdom vassal = kingdomData == null ? null : kingdomData.kingdom(contract.vassalKingdomId());
        Kingdom suzerain = kingdomData == null ? null : kingdomData.kingdom(contract.suzerainKingdomId());
        if (level == null || vassal == null || suzerain == null || vassal.fallen() || suzerain.fallen()) {
            return new VassalLoyaltyBreakdown(contract.loyalty(), 0, 0, 0, 0, 0, 0, 0, 0, 0, false, true,
                    contract.tributeWithheld(), rebellionProbability(contract.loyalty(), settings));
        }

        Village vCap = PoliticsService.village(level, vassal.capital());
        Village sCap = PoliticsService.village(level, suzerain.capital());
        double dist = (vCap == null || sCap == null || vCap.getCenter() == null || sCap.getCenter() == null)
                ? 0.0
                : Math.hypot((double) vCap.getCenter().getX() - sCap.getCenter().getX(),
                        (double) vCap.getCenter().getZ() - sCap.getCenter().getZ());
        boolean roadConnected = RoadConfig.current().enabled()
                && RoadRouteSolver.tributeRoute(level, vassal.id(), suzerain.id(),
                        vassal.capital(), suzerain.capital()) != null;
        boolean sameCulture = vCap == null || sCap == null
                || Objects.equals(vCap.getCultureId(), sCap.getCultureId());

        int roadBonus = roadConnected ? 2 : 0;
        int cultureBonus = sameCulture ? 1 : 0;
        int culturePenalty = sameCulture ? 0 : 1;

        double fullDist = roadConnected ? settings.roadFullAuthorityDistance() : settings.fullAuthorityDistance();
        double auth = dist <= fullDist
                ? 1.0
                : Math.max(settings.minDistanceAuthority(),
                        1.0 - ((dist - fullDist) / Math.max(1.0, settings.authorityFalloffDistance()))
                                * (1.0 - settings.minDistanceAuthority()));
        if (roadConnected)
            auth = Math.min(1.0, auth + settings.roadAuthorityBonus());
        int distancePenalty = (int) Math.round((1.0 - Math.clamp(auth, 0.0, 1.0)) * 3.0);

        Integer rel = (vCap == null || sCap == null) ? null : sCap.getRelation(vCap.getId());
        int relationDelta = 0;
        if (rel != null) {
            if (rel >= 50)
                relationDelta = 2;
            else if (rel >= 20)
                relationDelta = 1;
            else if (rel <= -50)
                relationDelta = -2;
            else if (rel <= -20)
                relationDelta = -1;
        }

        long suzerainPower = Math.max(1L, Military.strength(level, kingdomData, suzerain.id())
                + Military.defence(level, kingdomData, suzerain.id()));
        long combinedVassalPower = 0L;
        for (VassalContract sibling : feudalData.vassalsOf(suzerain.id())) {
            if (activeContract(kingdomData, feudalData, sibling.vassalKingdomId()) != null) {
                combinedVassalPower += Math.max(0L, Military.strength(level, kingdomData, sibling.vassalKingdomId())
                        + Military.defence(level, kingdomData, sibling.vassalKingdomId()));
            }
        }
        int powerBalanceDelta;
        if (combinedVassalPower * 10L >= suzerainPower * 15L)
            powerBalanceDelta = -3;
        else if (combinedVassalPower >= suzerainPower)
            powerBalanceDelta = -2;
        else if (combinedVassalPower * 10L >= suzerainPower * 7L)
            powerBalanceDelta = -1;
        else if (combinedVassalPower * 2L <= suzerainPower)
            powerBalanceDelta = 1;
        else
            powerBalanceDelta = 0;

        int pct = Math.clamp(contract.tributePercent(), 0, 50);
        int tributeDelta = pct == 0 ? 3
                : pct <= 10 ? 2
                : pct <= 20 ? 1
                : pct <= 30 ? 0
                : pct <= 40 ? -2
                : -4;

        int suzerainCrisisPenalty = 0;
        long suzerainDebt = feudalData != null ? feudalData.treasuryDebt(suzerain.id()) : 0L;
        if (suzerainDebt > 250L)
            suzerainCrisisPenalty += 4;
        else if (suzerainDebt > 100L)
            suzerainCrisisPenalty += 3;
        else if (suzerainDebt > 0L || LoyaltyService.isKingdomBankrupt(level, kingdomData, feudalData, suzerain))
            suzerainCrisisPenalty += 2;
        boolean suzerainLosing = kingdomData.activeWars(suzerain.id()).stream().anyMatch(w
                -> w.defenderKingdom().equals(suzerain.id())
                        && (kingdomData.capitalOpen(w) || kingdomData.capitalHeld(w) >= 2));
        if (suzerainLosing)
            suzerainCrisisPenalty += 2;

        int net = (roadBonus + cultureBonus + relationDelta + powerBalanceDelta + tributeDelta)
                - (culturePenalty + distancePenalty + suzerainCrisisPenalty);
        return new VassalLoyaltyBreakdown(contract.loyalty(), roadBonus, cultureBonus, culturePenalty,
                distancePenalty, relationDelta, powerBalanceDelta, tributeDelta, suzerainCrisisPenalty, net,
                roadConnected, sameCulture, contract.tributeWithheld(),
                rebellionProbability(contract.loyalty(), settings));
    }

    public static VassalContract establishVassalage(ServerLevel level, KingdomSavedData kingdomData,
            FeudalSavedData feudalData, UUID vassalKingdomId, UUID suzerainKingdomId, Integer customTributePercent,
            FeudalConfig.Settings cfg) {
        return establishVassalage(level, kingdomData, feudalData, vassalKingdomId, suzerainKingdomId,
                customTributePercent, null, cfg);
    }

    public static VassalContract establishVassalage(ServerLevel level, KingdomSavedData kingdomData,
            FeudalSavedData feudalData, UUID vassalKingdomId, UUID suzerainKingdomId, Integer customTributePercent,
            Integer initialLoyalty, FeudalConfig.Settings cfg) {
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
                ? Math.clamp(settings.vassalDefaultTributePercent(), 0, 50)
                : Math.clamp(customTributePercent, 0, 50);
        int loyalty = initialLoyalty == null
                ? (existing == null ? settings.vassalDefaultLoyalty() : existing.loyalty())
                : Math.clamp(initialLoyalty, 0, 100);
        boolean withheld = loyalty < settings.vassalDisobedienceThreshold();
        long day = Math.max(0L, kingdomData.day());
        VassalContract contract = new VassalContract(vassalKingdomId, suzerainKingdomId, pct, day,
                existing == null ? -1L : existing.lastTributeDay(), loyalty, withheld);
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

    /** Creates a new Vassal Kingdom directly out of one of the suzerain's own developed member villages. */
    public static Kingdom createVassalFromVillage(ServerLevel level, KingdomSavedData kingdomData,
            FeudalSavedData feudalData, UUID suzerainKingdomId, UUID villageId, String customName,
            Integer customTributePercent, FeudalConfig.Settings cfg) {
        FeudalConfig.Settings settings = cfg == null ? FeudalConfig.current() : cfg;
        KingdomException.check(settings.enabled(), "millenairekingdoms.feudal.disabled",
                "Feudal mechanics are currently disabled.");
        Kingdom suzerain = validateLivingKingdom(kingdomData, suzerainKingdomId);
        KingdomException.check(activeContract(kingdomData, feudalData, suzerainKingdomId) == null,
                "millenairekingdoms.feudal.suzerain_is_vassal",
                "A vassal kingdom cannot have vassals of its own (maximum hierarchy depth is 1).");
        KingdomException.check(feudalData.vassalsOf(suzerainKingdomId).size() < settings.maxVassalsPerSuzerain(),
                "millenairekingdoms.feudal.vassal_limit",
                "This suzerain has reached the maximum number of vassals (%s).", settings.maxVassalsPerSuzerain());
        KingdomException.check(villageId != null && suzerainKingdomId.equals(kingdomData.owner(villageId))
                        && !villageId.equals(suzerain.capital()),
                "millenairekingdoms.feudal.vassal_village_invalid",
                "Select a non-capital member village of your kingdom.");
        KingdomException.check(!kingdomData.involves(villageId),
                "millenairekingdoms.feudal.vassal_village_busy",
                "A village currently in a raid cannot become a vassal capital.");
        Village v = PoliticsService.village(level, villageId);
        var type = v == null ? null : ModCultures.getVillageType(v.getVillageTypeId());
        KingdomException.check(v != null && v.getTownhall() != null && type != null && !type.loneBuilding(),
                "millenairekingdoms.feudal.vassal_village_invalid",
                "Select a political village with a town hall.");
        int lvl = EconomyService.centerLevel(v);
        KingdomException.check(lvl >= settings.vassalMinCapitalLevel(),
                "millenairekingdoms.feudal.vassal_capital_level",
                "A vassal capital requires town hall level %s (current level %s).",
                settings.vassalMinCapitalLevel(), lvl);

        String name;
        if (customName != null && !customName.isBlank()) {
            String trimmed = customName.strip();
            KingdomException.check(trimmed.length() <= 64
                            && trimmed.codePoints().noneMatch(Character::isISOControl),
                    "millenairekingdoms.feudal.vassal_name_invalid",
                    "Vassal kingdom name must contain 1-64 printable characters.");
            boolean taken = kingdomData.kingdoms().stream()
                    .anyMatch(k -> k.name().equalsIgnoreCase(trimmed));
            KingdomException.check(!taken,
                    "millenairekingdoms.feudal.vassal_name_taken",
                    "A kingdom named %s already exists.", trimmed);
            name = trimmed;
        } else {
            Set<String> reserved = new HashSet<>();
            kingdomData.kingdoms().forEach(k -> reserved.add(k.name().toLowerCase(Locale.ROOT)));
            name = SecessionService.uniqueBreakawayName(level, kingdomData, reserved, villageId);
        }

        Kingdom vassal = kingdomData.secede(suzerainKingdomId,
                List.of(new SecessionSpec(name, villageId, Set.of(villageId)))).getFirst();
        feudalData.removeVillageState(villageId);
        establishVassalage(level, kingdomData, feudalData, vassal.id(), suzerainKingdomId,
                customTributePercent, settings.vassalDefaultLoyalty(), settings);
        return vassal;
    }

    /** Transfers an additional non-capital member village of the suzerain to an existing vassal (+loyalty bonus). */
    public static VassalContract transferVillageToVassal(ServerLevel level, KingdomSavedData kingdomData,
            FeudalSavedData feudalData, UUID suzerainKingdomId, UUID vassalKingdomId, UUID villageId,
            FeudalConfig.Settings cfg) {
        FeudalConfig.Settings settings = cfg == null ? FeudalConfig.current() : cfg;
        KingdomException.check(settings.enabled(), "millenairekingdoms.feudal.disabled",
                "Feudal mechanics are currently disabled.");
        VassalContract vc = activeContract(kingdomData, feudalData, vassalKingdomId);
        KingdomException.check(vc != null && suzerainKingdomId.equals(vc.suzerainKingdomId()),
                "millenairekingdoms.feudal.not_your_vassal",
                "This kingdom is not a vassal of the specified suzerain.");
        kingdomData.transferMember(suzerainKingdomId, vassalKingdomId, villageId);
        feudalData.putVillageState(new VillageLoyaltyState(
                villageId, vassalKingdomId, settings.defaultLoyalty(), 0, -1L, -1L));

        int nextLoyalty = Math.clamp(vc.loyalty() + settings.vassalTransferLoyaltyBonus(), 0, 100);
        boolean withheld = nextLoyalty < settings.vassalDisobedienceThreshold();
        VassalContract updated = new VassalContract(vc.vassalKingdomId(), vc.suzerainKingdomId(),
                vc.tributePercent(), vc.startDay(), vc.lastTributeDay(), nextLoyalty, withheld);
        feudalData.putVassalContract(updated);

        Kingdom vassal = kingdomData.kingdom(vassalKingdomId);
        String vName = PoliticsService.name(PoliticsService.village(level, villageId));
        Component alert = Component.translatableWithFallback("millenairekingdoms.feudal.vassal_village_transferred",
                        "[Kingdoms] Transferred %s to vassal %s (vassal loyalty now %s/100).",
                        vName, vassal == null ? "?" : vassal.name(), nextLoyalty)
                .withStyle(ChatFormatting.GREEN);
        PoliticsService.notifyRuler(level, suzerainKingdomId, alert);
        PoliticsService.notifyRuler(level, vassalKingdomId, alert);
        return updated;
    }

    /** Adjusts the vassal tribute rate between 0% (exemption) and 50%. */
    public static VassalContract setTributeRate(ServerLevel level, KingdomSavedData kingdomData,
            FeudalSavedData feudalData, UUID suzerainKingdomId, UUID vassalKingdomId, int newPercent,
            FeudalConfig.Settings cfg) {
        FeudalConfig.Settings settings = cfg == null ? FeudalConfig.current() : cfg;
        KingdomException.check(settings.enabled(), "millenairekingdoms.feudal.disabled",
                "Feudal mechanics are currently disabled.");
        VassalContract vc = activeContract(kingdomData, feudalData, vassalKingdomId);
        KingdomException.check(vc != null && suzerainKingdomId.equals(vc.suzerainKingdomId()),
                "millenairekingdoms.feudal.not_your_vassal",
                "This kingdom is not a vassal of the specified suzerain.");
        KingdomException.check(newPercent >= 0 && newPercent <= 50,
                "millenairekingdoms.feudal.tribute_range",
                "Tribute percentage must be between 0 and 50.");

        VassalContract updated = new VassalContract(vc.vassalKingdomId(), vc.suzerainKingdomId(),
                newPercent, vc.startDay(), vc.lastTributeDay(), vc.loyalty(), vc.tributeWithheld());
        feudalData.putVassalContract(updated);
        Kingdom vassal = kingdomData.kingdom(vassalKingdomId);
        Component alert = Component.translatableWithFallback("millenairekingdoms.feudal.vassal_tribute_updated",
                        "[Kingdoms] Tribute rate for %s set to %s%%.",
                        vassal == null ? "?" : vassal.name(), newPercent)
                .withStyle(ChatFormatting.GOLD);
        PoliticsService.notifyRuler(level, suzerainKingdomId, alert);
        PoliticsService.notifyRuler(level, vassalKingdomId, alert);
        return updated;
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
                    && !kingdomData.hasActiveConquestInWar(war.id());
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
        if (level != null && vassal != null && !vassal.fallen() && suzerain != null) {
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
        return runDay(level, kingdomData, FeudalSavedData.get(level), day, level.getRandom(), FeudalConfig.current());
    }

    public static boolean runDay(ServerLevel level, KingdomSavedData kingdomData, long day, RandomSource random) {
        if (level == null)
            return false;
        return runDay(level, kingdomData, FeudalSavedData.get(level), day, random, FeudalConfig.current());
    }

    public static boolean runDay(ServerLevel level, KingdomSavedData kingdomData, FeudalSavedData feudalData,
            long day, FeudalConfig.Settings cfg) {
        if (level == null)
            return false;
        return runDay(level, kingdomData, feudalData, day, level.getRandom(), cfg);
    }

    public static boolean runDay(ServerLevel level, KingdomSavedData kingdomData, FeudalSavedData feudalData,
            long day, RandomSource random, FeudalConfig.Settings cfg) {
        if (level == null || kingdomData == null || feudalData == null || cfg == null || !cfg.enabled())
            return false;
        if (day <= feudalData.lastVassalDay())
            return false;

        reconcileVassals(level, kingdomData, feudalData, day, cfg);

        int interval = Math.max(1, cfg.vassalTributeIntervalDays());
        long nowTick = Math.max(0L, level.getGameTime());
        List<VassalContract> sortedContracts = new ArrayList<>(feudalData.allVassalContracts());
        sortedContracts.sort(Comparator.comparing(VassalContract::vassalKingdomId));

        for (VassalContract vc : sortedContracts) {
            VassalContract valid = activeContract(kingdomData, feudalData, vc.vassalKingdomId());
            if (valid == null)
                continue;
            VassalLoyaltyBreakdown bd = loyaltyBreakdown(level, kingdomData, feudalData, valid, cfg);
            int nextLoyalty = Math.clamp(valid.loyalty() + bd.netDailyDelta(), 0, 100);
            boolean withheld = nextLoyalty < cfg.vassalDisobedienceThreshold();
            if (!valid.tributeWithheld() && withheld) {
                Kingdom vassal = kingdomData.kingdom(valid.vassalKingdomId());
                PoliticsService.notifyRuler(level, valid.suzerainKingdomId(),
                        Component.translatableWithFallback("millenairekingdoms.feudal.vassal_withholding_tribute",
                                        "[Kingdoms] Vassal %s halted tribute shipments (loyalty %s/100)!",
                                        vassal == null ? "?" : vassal.name(), nextLoyalty)
                                .withStyle(ChatFormatting.RED));
            }
            long nextLastTributeDay = valid.lastTributeDay();
            VassalContract updated = new VassalContract(valid.vassalKingdomId(), valid.suzerainKingdomId(),
                    valid.tributePercent(), valid.startDay(), nextLastTributeDay, nextLoyalty, withheld);
            feudalData.putVassalContract(updated);

            if (!withheld && updated.tributePercent() > 0) {
                long gross = EconomyService.grossDailyIncome(level, kingdomData, feudalData, updated.vassalKingdomId());
                long tribute = tributeShare(gross, updated);
                if (tribute > 0L)
                    feudalData.addTributeAccrued(updated.vassalKingdomId(), tribute);

                long accrued = feudalData.tributeAccrued(updated.vassalKingdomId());
                boolean due = updated.lastTributeDay() < 0L || (day - updated.lastTributeDay()) >= interval;
                if (accrued > 0L && due && feudalData.activeTributeForVassal(updated.vassalKingdomId()) == null) {
                    Kingdom vassal = kingdomData.kingdom(updated.vassalKingdomId());
                    Kingdom suzerain = kingdomData.kingdom(updated.suzerainKingdomId());
                    if (vassal != null && suzerain != null) {
                        long duration = tributeTravelDuration(level, vassal, suzerain);
                        TributeShipment shipment = new TributeShipment(
                                UUID.randomUUID(), vassal.id(), suzerain.id(), vassal.capital(), suzerain.capital(),
                                accrued, day, nowTick, nowTick + duration, TributeStatus.IN_TRANSIT);
                        feudalData.clearTributeAccrued(vassal.id());
                        feudalData.putVassalContract(new VassalContract(
                                updated.vassalKingdomId(), updated.suzerainKingdomId(), updated.tributePercent(),
                                updated.startDay(), day, updated.loyalty(), false));
                        feudalData.putTributeShipment(shipment);
                        MarchService.ensureTributeCaravan(level, shipment);
                    }
                }
            }
        }

        // Daily logarithmic rebellion rolls; any single uprising also chains disloyal siblings (<50) automatically.
        for (VassalContract vc : sortedContracts) {
            VassalContract valid = activeContract(kingdomData, feudalData, vc.vassalKingdomId());
            if (valid == null || valid.loyalty() >= cfg.vassalRebellionThreshold())
                continue;
            if (kingdomData.truceUntil(valid.vassalKingdomId(), valid.suzerainKingdomId()) > day)
                continue;
            double p = rebellionProbability(valid.loyalty(), cfg);
            if (p >= 1.0 || random.nextDouble() < p) {
                try {
                    declareIndependenceWar(level, kingdomData, feudalData, valid.vassalKingdomId(), nowTick, cfg);
                } catch (IllegalArgumentException ignored) {
                    // Already at war or truce started meanwhile.
                }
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

    /**
     * Declares an Independence War for {@code vassalKingdomId} against its suzerain. All other vassals of that
     * suzerain with loyalty below {@code vassalDisobedienceThreshold} (<50) join simultaneously in a domino chain
     * uprising with concurrent Independence Wars.
     */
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

        War primary = startSingleIndependenceWar(level, kingdomData, feudalData, suzerain, vassal, gameTime, day,
                settings, "millenairekingdoms.feudal.independence_war_declared",
                "[Kingdoms] %s declared an Independence War against %s!");

        List<VassalContract> siblings = new ArrayList<>(feudalData.vassalsOf(suzerainId));
        siblings.sort(Comparator.comparing(VassalContract::vassalKingdomId));
        for (VassalContract sibling : siblings) {
            UUID sibId = sibling.vassalKingdomId();
            if (sibId.equals(vassalKingdomId))
                continue;
            VassalContract validSib = activeContract(kingdomData, feudalData, sibId);
            if (validSib == null || validSib.loyalty() >= settings.vassalDisobedienceThreshold())
                continue;
            if (kingdomData.activeWarBetween(suzerainId, sibId) != null)
                continue;
            Kingdom sibKingdom = kingdomData.kingdom(sibId);
            if (sibKingdom == null || sibKingdom.fallen() || !sibKingdom.active())
                continue;
            startSingleIndependenceWar(level, kingdomData, feudalData, suzerain, sibKingdom, gameTime, day,
                    settings, "millenairekingdoms.feudal.vassal_chain_uprising",
                    "[Kingdoms] %s joined the independence uprising against %s!");
        }
        return primary;
    }

    private static War startSingleIndependenceWar(ServerLevel level, KingdomSavedData kingdomData,
            FeudalSavedData feudalData, Kingdom suzerain, Kingdom vassal, long gameTime, long day,
            FeudalConfig.Settings settings, String messageKey, String fallback) {
        // Suzerain is the subjugating attacker and vassal defends, preventing instant-peace exploitation.
        War war = kingdomData.declareWar(suzerain.id(), vassal.id(), gameTime);
        feudalData.removeVassalContract(vassal.id());
        refundPendingTribute(level, kingdomData, feudalData, vassal.id());
        feudalData.putClaim(new CrownClaim(
                suzerain.id(), vassal.id(), vassal.capital(), day,
                day + Math.max(1, settings.crownClaimDurationDays()), "INDEPENDENCE_WAR"));
        feudalData.markIndependenceWar(war.id());

        Component alert = Component.translatableWithFallback(messageKey, fallback, vassal.name(), suzerain.name())
                .withStyle(ChatFormatting.RED);
        PoliticsService.notifyRuler(level, suzerain.id(), alert);
        PoliticsService.notifyRuler(level, vassal.id(), alert);
        return war;
    }

    /**
     * Full multi-front feudal war declaration:
     * - Declares the primary war against {@code targetKingdomId}.
     * - If target is a vassal, its suzerain enters a concurrent defensive war even if fighting elsewhere.
     * - If target is a suzerain, loyal vassals (loyalty >= 50) enter concurrent wars against the attacker.
     * - Active Defensive Pact allies of target enter concurrent wars against the attacker even if fighting elsewhere.
     */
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
        if (targetContract != null && attackerKingdomId.equals(targetContract.suzerainKingdomId())) {
            throw new KingdomException("millenairekingdoms.feudal.cannot_attack_own_vassal",
                    "A suzerain cannot declare war on its own vassal.");
        }

        long day = Math.max(0L, kingdomData.day());
        KingdomException.check(
                !FeudalDiplomacyService.hasActivePact(feudalData, attackerKingdomId, targetKingdomId, day),
                "millenairekingdoms.feudal.pact_blocks_war",
                "Break the active defensive pact before declaring war on this ally.");

        long truceUntil = kingdomData.truceUntil(attackerKingdomId, targetKingdomId);
        KingdomException.check(truceUntil <= day, "millenairekingdoms.war.truce",
                "%s and %s are bound by a truce until day %s.", attacker.name(), target.name(), truceUntil);
        if (targetContract != null) {
            UUID suzId = targetContract.suzerainKingdomId();
            long suzTruceUntil = kingdomData.truceUntil(attackerKingdomId, suzId);
            Kingdom suz = kingdomData.kingdom(suzId);
            KingdomException.check(suzTruceUntil <= day, "millenairekingdoms.war.truce",
                    "%s and %s are bound by a truce until day %s.",
                    attacker.name(), suz == null ? "?" : suz.name(), suzTruceUntil);
        }

        War primary = kingdomData.declareWar(attackerKingdomId, targetKingdomId, gameTime);

        // Case A: Attacking a vassal brings its suzerain into a concurrent war even if already engaged elsewhere.
        if (targetContract != null && settings.vassalAutoDefense()) {
            UUID suzerainId = targetContract.suzerainKingdomId();
            Kingdom suzerain = kingdomData.kingdom(suzerainId);
            if (suzerain != null && suzerain.active() && !suzerain.fallen()
                    && !suzerainId.equals(attackerKingdomId)
                    && kingdomData.activeWarBetween(suzerainId, attackerKingdomId) == null) {
                kingdomData.declareWar(suzerainId, attackerKingdomId, gameTime);
                Component alert = Component.translatableWithFallback(
                                "millenairekingdoms.feudal.auto_defense_triggered",
                                "[Kingdoms] %s intervened to defend its vassal %s against %s!",
                                suzerain.name(), target.name(), attacker.name())
                        .withStyle(ChatFormatting.RED);
                PoliticsService.notifyRuler(level, suzerainId, alert);
                PoliticsService.notifyRuler(level, targetKingdomId, alert);
                PoliticsService.notifyRuler(level, attackerKingdomId, alert);
            }
        }

        // Case B: Attacking a suzerain brings loyal vassals (loyalty >= 50) into concurrent wars against attacker.
        List<VassalContract> targetVassals = new ArrayList<>(feudalData.vassalsOf(targetKingdomId));
        targetVassals.sort(Comparator.comparing(VassalContract::vassalKingdomId));
        for (VassalContract vc : targetVassals) {
            UUID vId = vc.vassalKingdomId();
            VassalContract validVc = activeContract(kingdomData, feudalData, vId);
            if (validVc == null || validVc.loyalty() < settings.vassalDisobedienceThreshold())
                continue;
            if (vId.equals(attackerKingdomId) || kingdomData.activeWarBetween(vId, attackerKingdomId) != null)
                continue;
            Kingdom vasKingdom = kingdomData.kingdom(vId);
            if (vasKingdom == null || vasKingdom.fallen() || !vasKingdom.active())
                continue;
            kingdomData.declareWar(vId, attackerKingdomId, gameTime);
            Component alert = Component.translatableWithFallback(
                            "millenairekingdoms.feudal.vassal_joined_defense",
                            "[Kingdoms] Loyal vassal %s joined the defense of %s against %s!",
                            vasKingdom.name(), target.name(), attacker.name())
                    .withStyle(ChatFormatting.RED);
            PoliticsService.notifyRuler(level, vId, alert);
            PoliticsService.notifyRuler(level, targetKingdomId, alert);
            PoliticsService.notifyRuler(level, attackerKingdomId, alert);
        }

        // Case C: Defensive Pact allies join concurrently even if already fighting elsewhere.
        FeudalDiplomacyService.joinDefensivePactAllies(
                level, kingdomData, feudalData, attackerKingdomId, targetKingdomId, gameTime, settings);

        return primary;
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

    static boolean canVassalChallengeSuzerain(ServerLevel level, KingdomSavedData data, UUID vassalId,
            UUID suzerainId) {
        return Military.strength(level, data, vassalId) * 4L >= Military.defence(level, data, suzerainId) * 3L;
    }
}
