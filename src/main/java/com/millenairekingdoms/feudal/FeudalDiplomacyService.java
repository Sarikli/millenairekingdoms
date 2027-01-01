package com.millenairekingdoms.feudal;

import com.millenairekingdoms.autonomy.AutonomyConfig;
import com.millenairekingdoms.autonomy.AutonomyService;
import com.millenairekingdoms.autonomy.ExpeditionPricingService;
import com.millenairekingdoms.autonomy.Military;
import com.millenairekingdoms.economy.EconomyService;
import com.millenairekingdoms.economy.RoyalPaymentService;
import com.millenairekingdoms.economy.RoyalPrices;
import com.millenairekingdoms.economy.TreasuryService;
import com.millenairekingdoms.feudal.FeudalSavedData.CrownClaim;
import com.millenairekingdoms.feudal.FeudalSavedData.DefensivePact;
import com.millenairekingdoms.feudal.FeudalSavedData.DiplomaticProposal;
import com.millenairekingdoms.feudal.FeudalSavedData.PeaceProposal;
import com.millenairekingdoms.feudal.FeudalSavedData.PeaceTermKind;
import com.millenairekingdoms.feudal.FeudalSavedData.ProposalKind;
import com.millenairekingdoms.feudal.FeudalSavedData.ReparationObligation;
import com.millenairekingdoms.feudal.FeudalSavedData.VassalContract;
import com.millenairekingdoms.feudal.FeudalSavedData.VillageLoyaltyState;
import com.millenairekingdoms.kingdom.KingdomSavedData;
import com.millenairekingdoms.kingdom.KingdomSavedData.Kingdom;
import com.millenairekingdoms.kingdom.KingdomSavedData.Pair;
import com.millenairekingdoms.kingdom.KingdomSavedData.War;
import com.millenairekingdoms.kingdom.KingdomSavedData.WarClock;
import com.millenairekingdoms.kingdom.KingdomSavedData.WarStatus;
import com.millenairekingdoms.march.MarchService;
import com.millenairekingdoms.personality.KingdomPersonality;
import com.millenairekingdoms.politics.DiplomacyService;
import com.millenairekingdoms.politics.PoliticsService;
import com.millenairekingdoms.util.KingdomException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.RandomSource;
import org.millenaire.village.Village;
import org.millenaire.village.VillageSavedData;

/**
 * Phase 4 diplomacy: Defensive Pacts (with vanguard shield, wartime subsidies, and breach penalties),
 * diplomatic vassalage offers / protection requests, 4-option Peace Terms table, and NPC diplomacy autonomy.
 */
public final class FeudalDiplomacyService {
    public static final int PACT_BREAK_RELATION_PENALTY = -25;
    public static final int PACT_BREAK_TRUCE_DAYS = 5;
    public static final int PACT_VIOLATION_RELATION_PENALTY = -30;
    public static final int PROTECTION_GOODWILL_BONUS = 10;
    public static final int ALLY_SUBSIDY_PERCENT = 20;

    public enum Resolution {
        EXECUTED,
        PROPOSED,
        REFUSED
    }

    public record DiplomaticOutcome(Resolution resolution, DiplomaticProposal proposal, DefensivePact pact,
            VassalContract contract, String reason) {}

    public record PeaceOutcome(Resolution resolution, PeaceProposal proposal, War war, String reason) {}

    private FeudalDiplomacyService() {}

    // ---------------------------------------------------------------- defensive pacts

    public static boolean hasActivePact(FeudalSavedData feudalData, UUID a, UUID b, long currentDay) {
        return feudalData != null && feudalData.activePact(a, b, currentDay) != null;
    }

    public static long combinedAllianceDefence(ServerLevel level, KingdomSavedData data, FeudalSavedData feudalData,
            UUID targetId, long currentDay) {
        long total = Math.max(0L, Military.defence(level, data, targetId));
        if (feudalData == null || data == null || targetId == null)
            return total;
        FeudalConfig.Settings cfg = FeudalConfig.current();
        java.util.Set<UUID> counted = new java.util.HashSet<>();
        counted.add(targetId);
        for (DefensivePact pact : feudalData.activePactsOf(targetId, currentDay)) {
            UUID allyId = pactPartner(pact, targetId);
            Kingdom ally = data.kingdom(allyId);
            if (ally != null && ally.active() && !ally.fallen() && counted.add(allyId)) {
                total += Math.max(0L, Military.defence(level, data, allyId));
            }
        }
        VassalContract tc = VassalService.activeContract(data, feudalData, targetId);
        if (tc != null && cfg.vassalAutoDefense()) {
            UUID suzId = tc.suzerainKingdomId();
            Kingdom suz = data.kingdom(suzId);
            if (suz != null && suz.active() && !suz.fallen() && counted.add(suzId)) {
                total += Math.max(0L, Military.defence(level, data, suzId));
            }
        }
        for (VassalContract vc : feudalData.vassalsOf(targetId)) {
            VassalContract valid = VassalService.activeContract(data, feudalData, vc.vassalKingdomId());
            if (valid != null && valid.loyalty() >= cfg.vassalDisobedienceThreshold()
                    && counted.add(valid.vassalKingdomId())) {
                total += Math.max(0L, Military.defence(level, data, valid.vassalKingdomId()));
            }
        }
        return total;
    }

    public static DiplomaticOutcome proposeDefensivePact(ServerLevel level, KingdomSavedData data,
            FeudalSavedData feudalData, UUID proposerId, UUID recipientId, boolean throwOnNpcRefusal,
            FeudalConfig.Settings cfg) {
        FeudalConfig.Settings settings = cfg == null ? FeudalConfig.current() : cfg;
        KingdomException.check(settings.enabled(), "millenairekingdoms.feudal.disabled",
                "Feudal mechanics are currently disabled.");
        Kingdom proposer = validateLivingKingdom(data, proposerId);
        Kingdom recipient = validateLivingKingdom(data, recipientId);
        KingdomException.check(!proposerId.equals(recipientId), "millenairekingdoms.feudal.invalid_kingdom",
                "Select two distinct active kingdoms.");
        KingdomException.check(VassalService.activeContract(data, feudalData, proposerId) == null
                        && VassalService.activeContract(data, feudalData, recipientId) == null,
                "millenairekingdoms.feudal.pact_vassal_forbidden",
                "Vassal kingdoms cannot enter independent defensive pacts.");
        KingdomException.check(!MarchService.atWar(data, proposerId, recipientId),
                "millenairekingdoms.feudal.pact_at_war",
                "Kingdoms at war cannot sign a defensive pact.");
        long day = Math.max(0L, data.day());
        KingdomException.check(!hasActivePact(feudalData, proposerId, recipientId, day),
                "millenairekingdoms.feudal.pact_exists",
                "These kingdoms already have an active defensive pact.");
        KingdomException.check(
                feudalData.activePactsOf(proposerId, day).size() < settings.maxDefensivePactsPerKingdom()
                        && feudalData.activePactsOf(recipientId, day).size() < settings.maxDefensivePactsPerKingdom(),
                "millenairekingdoms.feudal.pact_limit",
                "One of these kingdoms has reached the maximum number of defensive pacts (%s).",
                settings.maxDefensivePactsPerKingdom());

        if (data.npcGoverned(recipientId)) {
            if (!npcAcceptsDefensivePact(level, data, feudalData, proposerId, recipientId, day, settings)) {
                if (throwOnNpcRefusal) {
                    throw new KingdomException("millenairekingdoms.feudal.pact_refused",
                            "%s refused your defensive pact proposal.", recipient.name());
                }
                return new DiplomaticOutcome(Resolution.REFUSED, null, null, null, "NPC_REFUSED");
            }
            DefensivePact pact = createPact(level, data, feudalData, proposerId, recipientId, day, settings);
            return new DiplomaticOutcome(Resolution.EXECUTED, null, pact, null, "ACCEPTED");
        }

        DiplomaticProposal reverse = feudalData.activeProposalBetween(
                ProposalKind.DEFENSIVE_PACT, recipientId, proposerId, day);
        if (reverse != null) {
            feudalData.removeProposal(reverse.id());
            DefensivePact pact = createPact(level, data, feudalData, proposerId, recipientId, day, settings);
            return new DiplomaticOutcome(Resolution.EXECUTED, null, pact, null, "MUTUAL_ACCEPT");
        }

        DiplomaticProposal proposal = new DiplomaticProposal(UUID.randomUUID(), ProposalKind.DEFENSIVE_PACT,
                proposerId, recipientId, 0, day, day + Math.max(1, settings.diplomaticProposalExpiryDays()));
        feudalData.putProposal(proposal);
        PoliticsService.notifyRuler(level, recipientId,
                Component.translatableWithFallback("millenairekingdoms.feudal.pact_proposed",
                                "[Kingdoms] %s proposed a Defensive Pact (expires day %s).",
                                proposer.name(), proposal.expiresDay())
                        .withStyle(ChatFormatting.GOLD));
        return new DiplomaticOutcome(Resolution.PROPOSED, proposal, null, null, "PROPOSED");
    }

    public static void breakDefensivePact(ServerLevel level, KingdomSavedData data, FeudalSavedData feudalData,
            UUID breakerId, UUID partnerId) {
        long day = Math.max(0L, data.day());
        DefensivePact pact = feudalData == null ? null : feudalData.activePact(breakerId, partnerId, day);
        KingdomException.check(pact != null, "millenairekingdoms.feudal.pact_missing",
                "No active defensive pact exists between these kingdoms.");
        feudalData.removePact(breakerId, partnerId);
        adjustCapitalRelation(level, data, breakerId, partnerId, PACT_BREAK_RELATION_PENALTY);
        Kingdom breaker = data.kingdom(breakerId);
        Kingdom partner = data.kingdom(partnerId);
        if (breaker != null && !breaker.fallen() && partner != null && !partner.fallen()) {
            data.grantTruce(breakerId, partnerId, PACT_BREAK_TRUCE_DAYS);
            Component alert = Component.translatableWithFallback("millenairekingdoms.feudal.pact_broken",
                            "[Kingdoms] %s broke its Defensive Pact with %s (%s-day truce).",
                            breaker.name(), partner.name(), PACT_BREAK_TRUCE_DAYS)
                    .withStyle(ChatFormatting.RED);
            PoliticsService.notifyRuler(level, breakerId, alert);
            PoliticsService.notifyRuler(level, partnerId, alert);
        }
    }

    /** Brings all active Defensive Pact allies of {@code defenderId} into concurrent wars against {@code attackerId}. */
    public static void joinDefensivePactAllies(ServerLevel level, KingdomSavedData data, FeudalSavedData feudalData,
            UUID attackerId, UUID defenderId, long gameTime, FeudalConfig.Settings cfg) {
        if (feudalData == null || data == null)
            return;
        FeudalConfig.Settings settings = cfg == null ? FeudalConfig.current() : cfg;
        long day = Math.max(0L, data.day());
        Kingdom attacker = data.kingdom(attackerId);
        Kingdom defender = data.kingdom(defenderId);
        if (attacker == null || defender == null)
            return;
        List<DefensivePact> pacts = new ArrayList<>(feudalData.activePactsOf(defenderId, day));
        pacts.sort(Comparator.comparing(p -> pactPartner(p, defenderId)));
        for (DefensivePact pact : pacts) {
            UUID allyId = pactPartner(pact, defenderId);
            if (allyId.equals(attackerId) || hasActivePact(feudalData, attackerId, allyId, day))
                continue;
            Kingdom ally = data.kingdom(allyId);
            if (ally == null || ally.fallen() || !ally.active())
                continue;
            VassalContract allyContract = VassalService.activeContract(data, feudalData, allyId);
            if (allyContract != null && attackerId.equals(allyContract.suzerainKingdomId()))
                continue;
            adjustCapitalRelation(level, data, allyId, attackerId, PACT_VIOLATION_RELATION_PENALTY);
            feudalData.putClaim(new CrownClaim(allyId, attackerId, attacker.capital(), day,
                    day + Math.max(1, settings.crownClaimDurationDays()), "DEFENSIVE_PACT_ALLY"));
            if (data.activeWarBetween(allyId, attackerId) == null) {
                data.declareWar(allyId, attackerId, gameTime);
                Component alert = Component.translatableWithFallback("millenairekingdoms.feudal.pact_vanguard_triggered",
                                "[Kingdoms] %s stepped forward as defensive pact ally to defend %s against %s!",
                                ally.name(), defender.name(), attacker.name())
                        .withStyle(ChatFormatting.RED);
                PoliticsService.notifyRuler(level, attackerId, alert);
                PoliticsService.notifyRuler(level, defenderId, alert);
                PoliticsService.notifyRuler(level, allyId, alert);
            }
        }
    }

    private static DefensivePact createPact(ServerLevel level, KingdomSavedData data, FeudalSavedData feudalData,
            UUID a, UUID b, long day, FeudalConfig.Settings cfg) {
        removeProposalsBetween(feudalData, ProposalKind.DEFENSIVE_PACT, a, b);
        DefensivePact pact = new DefensivePact(Pair.of(a, b), day, day + Math.max(1, cfg.defensivePactDurationDays()));
        feudalData.putPact(pact);
        Kingdom ka = data.kingdom(a);
        Kingdom kb = data.kingdom(b);
        if (ka != null && kb != null) {
            Component alert = Component.translatableWithFallback("millenairekingdoms.feudal.pact_signed",
                            "[Kingdoms] %s and %s signed a Defensive Pact until day %s.",
                            ka.name(), kb.name(), pact.expiresDay())
                    .withStyle(ChatFormatting.GREEN);
            PoliticsService.notifyRuler(level, a, alert);
            PoliticsService.notifyRuler(level, b, alert);
        }
        return pact;
    }

    private static boolean npcAcceptsDefensivePact(ServerLevel level, KingdomSavedData data, FeudalSavedData feudalData,
            UUID proposerId, UUID recipientId, long day, FeudalConfig.Settings cfg) {
        if (feudalData.activeClaim(recipientId, proposerId, day) != null)
            return false;
        Integer relation = capitalRelation(level, data, recipientId, proposerId);
        if (relation == null)
            return false;
        KingdomPersonality.Category ethos = KingdomPersonality.forKingdom(level, recipientId).category();
        int threshold = cfg.defensivePactMinRelation();
        if (ethos == KingdomPersonality.Category.RELIGIOUS
                || ethos == KingdomPersonality.Category.AGRICULTURAL
                || ethos == KingdomPersonality.Category.ARTISAN) {
            threshold -= 5;
        } else if (ethos == KingdomPersonality.Category.MILITARY && !hasHostileNeighbor(level, data, recipientId)) {
            threshold += 10;
        }
        return relation >= threshold;
    }

    // ---------------------------------------------------------------- diplomatic vassalage

    public static DiplomaticOutcome offerVassalage(ServerLevel level, KingdomSavedData data,
            FeudalSavedData feudalData, UUID suzerainId, UUID targetVassalId, Integer tributePercent,
            boolean throwOnNpcRefusal, FeudalConfig.Settings cfg) {
        FeudalConfig.Settings settings = cfg == null ? FeudalConfig.current() : cfg;
        KingdomException.check(settings.enabled(), "millenairekingdoms.feudal.disabled",
                "Feudal mechanics are currently disabled.");
        Kingdom suzerain = validateLivingKingdom(data, suzerainId);
        Kingdom target = validateLivingKingdom(data, targetVassalId);
        validateVassalPairEligible(data, feudalData, suzerainId, targetVassalId, settings);

        int pct = tributePercent == null
                ? Math.clamp(settings.vassalDefaultTributePercent(), 0, 50)
                : Math.clamp(tributePercent, 0, 50);
        long day = Math.max(0L, data.day());

        if (data.npcGoverned(targetVassalId)) {
            if (!npcAcceptsVassalageOffer(level, data, feudalData, suzerainId, targetVassalId, pct, day, settings)) {
                if (throwOnNpcRefusal) {
                    throw new KingdomException("millenairekingdoms.feudal.vassal_offer_refused",
                            "%s refused your offer of vassalage.", target.name());
                }
                return new DiplomaticOutcome(Resolution.REFUSED, null, null, null, "NPC_REFUSED");
            }
            VassalContract contract = VassalService.establishVassalage(
                    level, data, feudalData, targetVassalId, suzerainId, pct, settings);
            return new DiplomaticOutcome(Resolution.EXECUTED, null, null, contract, "ACCEPTED");
        }

        DiplomaticProposal proposal = new DiplomaticProposal(UUID.randomUUID(), ProposalKind.OFFER_VASSALAGE,
                suzerainId, targetVassalId, pct, day, day + Math.max(1, settings.diplomaticProposalExpiryDays()));
        feudalData.putProposal(proposal);
        PoliticsService.notifyRuler(level, targetVassalId,
                Component.translatableWithFallback("millenairekingdoms.feudal.vassal_offer_received",
                                "[Kingdoms] %s offered vassalage protection (%s%% tribute, expires day %s).",
                                suzerain.name(), pct, proposal.expiresDay())
                        .withStyle(ChatFormatting.GOLD));
        return new DiplomaticOutcome(Resolution.PROPOSED, proposal, null, null, "PROPOSED");
    }

    public static DiplomaticOutcome requestProtection(ServerLevel level, KingdomSavedData data,
            FeudalSavedData feudalData, UUID vassalId, UUID targetSuzerainId, Integer tributePercent,
            boolean throwOnNpcRefusal, FeudalConfig.Settings cfg) {
        FeudalConfig.Settings settings = cfg == null ? FeudalConfig.current() : cfg;
        KingdomException.check(settings.enabled(), "millenairekingdoms.feudal.disabled",
                "Feudal mechanics are currently disabled.");
        Kingdom vassal = validateLivingKingdom(data, vassalId);
        Kingdom suzerain = validateLivingKingdom(data, targetSuzerainId);
        KingdomException.check(data.activeWar(vassalId) == null, "millenairekingdoms.feudal.protection_at_war",
                "A kingdom currently at war cannot request vassal protection.");
        validateVassalPairEligible(data, feudalData, targetSuzerainId, vassalId, settings);

        int pct = tributePercent == null
                ? Math.clamp(settings.vassalDefaultTributePercent(), 0, 50)
                : Math.clamp(tributePercent, 0, 50);
        long day = Math.max(0L, data.day());

        if (data.npcGoverned(targetSuzerainId)) {
            if (!npcAcceptsProtectionRequest(level, data, vassalId, targetSuzerainId, pct)) {
                if (throwOnNpcRefusal) {
                    throw new KingdomException("millenairekingdoms.feudal.protection_refused",
                            "%s refused your protection request.", suzerain.name());
                }
                return new DiplomaticOutcome(Resolution.REFUSED, null, null, null, "NPC_REFUSED");
            }
            VassalContract contract = VassalService.establishVassalage(
                    level, data, feudalData, vassalId, targetSuzerainId, pct, settings);
            adjustCapitalRelation(level, data, vassalId, targetSuzerainId, PROTECTION_GOODWILL_BONUS);
            return new DiplomaticOutcome(Resolution.EXECUTED, null, null, contract, "ACCEPTED");
        }

        DiplomaticProposal proposal = new DiplomaticProposal(UUID.randomUUID(), ProposalKind.REQUEST_PROTECTION,
                vassalId, targetSuzerainId, pct, day, day + Math.max(1, settings.diplomaticProposalExpiryDays()));
        feudalData.putProposal(proposal);
        PoliticsService.notifyRuler(level, targetSuzerainId,
                Component.translatableWithFallback("millenairekingdoms.feudal.protection_requested",
                                "[Kingdoms] %s requests vassal protection (%s%% tribute, expires day %s).",
                                vassal.name(), pct, proposal.expiresDay())
                        .withStyle(ChatFormatting.GOLD));
        return new DiplomaticOutcome(Resolution.PROPOSED, proposal, null, null, "PROPOSED");
    }

    public static DiplomaticOutcome acceptProposal(ServerLevel level, KingdomSavedData data,
            FeudalSavedData feudalData, UUID recipientKingdomId, UUID proposalId, FeudalConfig.Settings cfg) {
        FeudalConfig.Settings settings = cfg == null ? FeudalConfig.current() : cfg;
        long day = Math.max(0L, data.day());
        DiplomaticProposal p = feudalData == null ? null : feudalData.proposal(proposalId);
        KingdomException.check(p != null && recipientKingdomId.equals(p.recipientKingdomId()) && day <= p.expiresDay(),
                "millenairekingdoms.feudal.proposal_missing",
                "This diplomatic proposal is missing or has expired.");
        feudalData.removeProposal(proposalId);
        return switch (p.kind()) {
            case DEFENSIVE_PACT -> {
                validateLivingKingdom(data, p.proposerKingdomId());
                validateLivingKingdom(data, p.recipientKingdomId());
                KingdomException.check(VassalService.activeContract(data, feudalData, p.proposerKingdomId()) == null
                                && VassalService.activeContract(data, feudalData, p.recipientKingdomId()) == null,
                        "millenairekingdoms.feudal.pact_vassal_forbidden",
                        "Vassal kingdoms cannot enter independent defensive pacts.");
                KingdomException.check(!MarchService.atWar(data, p.proposerKingdomId(), p.recipientKingdomId()),
                        "millenairekingdoms.feudal.pact_at_war",
                        "Kingdoms at war cannot sign a defensive pact.");
                KingdomException.check(
                        feudalData.activePactsOf(p.proposerKingdomId(), day).size()
                                < settings.maxDefensivePactsPerKingdom()
                                && feudalData.activePactsOf(p.recipientKingdomId(), day).size()
                                        < settings.maxDefensivePactsPerKingdom(),
                        "millenairekingdoms.feudal.pact_limit",
                        "One of these kingdoms has reached the maximum number of defensive pacts (%s).",
                        settings.maxDefensivePactsPerKingdom());
                DefensivePact pact = createPact(
                        level, data, feudalData, p.proposerKingdomId(), p.recipientKingdomId(), day, settings);
                yield new DiplomaticOutcome(Resolution.EXECUTED, null, pact, null, "ACCEPTED");
            }
            case OFFER_VASSALAGE -> {
                validateVassalPairEligible(data, feudalData, p.proposerKingdomId(), p.recipientKingdomId(), settings);
                VassalContract vc = VassalService.establishVassalage(
                        level, data, feudalData, p.recipientKingdomId(), p.proposerKingdomId(), p.tributePercent(),
                        settings);
                yield new DiplomaticOutcome(Resolution.EXECUTED, null, null, vc, "ACCEPTED");
            }
            case REQUEST_PROTECTION -> {
                KingdomException.check(data.activeWar(p.proposerKingdomId()) == null,
                        "millenairekingdoms.feudal.protection_at_war",
                        "A kingdom currently at war cannot request vassal protection.");
                validateVassalPairEligible(data, feudalData, p.recipientKingdomId(), p.proposerKingdomId(), settings);
                VassalContract vc = VassalService.establishVassalage(
                        level, data, feudalData, p.proposerKingdomId(), p.recipientKingdomId(), p.tributePercent(),
                        settings);
                adjustCapitalRelation(level, data, p.proposerKingdomId(), p.recipientKingdomId(),
                        PROTECTION_GOODWILL_BONUS);
                yield new DiplomaticOutcome(Resolution.EXECUTED, null, null, vc, "ACCEPTED");
            }
        };
    }

    public static void refuseProposal(KingdomSavedData data, FeudalSavedData feudalData, UUID recipientKingdomId,
            UUID proposalId) {
        DiplomaticProposal p = feudalData == null ? null : feudalData.proposal(proposalId);
        KingdomException.check(p != null && recipientKingdomId.equals(p.recipientKingdomId()),
                "millenairekingdoms.feudal.proposal_missing",
                "This diplomatic proposal is missing or has expired.");
        feudalData.removeProposal(proposalId);
    }

    private static void validateVassalPairEligible(KingdomSavedData data, FeudalSavedData feudalData,
            UUID suzerainId, UUID vassalId, FeudalConfig.Settings cfg) {
        KingdomException.check(!suzerainId.equals(vassalId), "millenairekingdoms.feudal.invalid_kingdom",
                "Select two distinct active kingdoms.");
        KingdomException.check(!MarchService.atWar(data, suzerainId, vassalId),
                "millenairekingdoms.feudal.vassal_at_war",
                "Kingdoms at war cannot enter a vassal contract.");
        KingdomException.check(VassalService.activeContract(data, feudalData, suzerainId) == null,
                "millenairekingdoms.feudal.suzerain_is_vassal",
                "A vassal kingdom cannot have vassals of its own (maximum hierarchy depth is 1).");
        KingdomException.check(VassalService.activeContract(data, feudalData, vassalId) == null,
                "millenairekingdoms.feudal.already_vassal",
                "This kingdom is already bound as a vassal to another suzerain.");
        KingdomException.check(feudalData.vassalsOf(vassalId).isEmpty(),
                "millenairekingdoms.feudal.vassal_has_vassals",
                "A kingdom that already holds vassals cannot become a vassal itself.");
        KingdomException.check(feudalData.vassalsOf(suzerainId).size() < cfg.maxVassalsPerSuzerain(),
                "millenairekingdoms.feudal.vassal_limit",
                "This suzerain has reached the maximum number of vassals (%s).", cfg.maxVassalsPerSuzerain());
    }

    private static boolean npcAcceptsVassalageOffer(ServerLevel level, KingdomSavedData data,
            FeudalSavedData feudalData, UUID suzerainId, UUID targetId, int pct, long day, FeudalConfig.Settings cfg) {
        if (data.members(suzerainId).size() <= data.members(targetId).size())
            return false;
        if (pct > cfg.vassalDefaultTributePercent())
            return false;
        boolean military = KingdomPersonality.forKingdom(level, targetId).category()
                == KingdomPersonality.Category.MILITARY;
        long mult = military ? 3L : 2L;
        if (Military.strength(level, data, suzerainId) < mult * Math.max(1L, Military.defence(level, data, targetId)))
            return false;
        Integer relation = capitalRelation(level, data, targetId, suzerainId);
        if (relation == null)
            return false;
        if (relation >= cfg.vassalOfferMinRelation() + (military ? 15 : 0))
            return true;
        return SecessionService.hasActiveClaim(feudalData, suzerainId, targetId, day) && relation >= 0;
    }

    private static boolean npcAcceptsProtectionRequest(ServerLevel level, KingdomSavedData data,
            UUID vassalId, UUID suzerainId, int pct) {
        if (data.activeWar(suzerainId) != null || pct < 15)
            return false;
        Integer relation = capitalRelation(level, data, suzerainId, vassalId);
        if (relation == null || relation < 0)
            return false;
        return Military.defence(level, data, suzerainId) >= Military.defence(level, data, vassalId);
    }

    // ---------------------------------------------------------------- 4-option peace terms table

    public static PeaceOutcome proposePeaceTerms(ServerLevel level, KingdomSavedData data,
            FeudalSavedData feudalData, UUID proposerId, PeaceProposal rawProposal, boolean throwOnNpcRefusal,
            FeudalConfig.Settings cfg) {
        FeudalConfig.Settings settings = cfg == null ? FeudalConfig.current() : cfg;
        KingdomException.check(settings.enabled(), "millenairekingdoms.feudal.disabled",
                "Feudal mechanics are currently disabled.");
        War war = data.war(rawProposal.warId());
        KingdomException.check(war != null && war.status() == WarStatus.ACTIVE,
                "millenairekingdoms.feudal.no_active_war", "No active war matches this peace proposal.");
        KingdomException.check(proposerId.equals(war.attackerKingdom()) || proposerId.equals(war.defenderKingdom()),
                "millenairekingdoms.feudal.not_belligerent", "Only belligerents may propose peace terms.");
        UUID otherId = proposerId.equals(war.attackerKingdom()) ? war.defenderKingdom() : war.attackerKingdom();
        validatePeaceTerms(level, data, feudalData, war, rawProposal);

        if (rawProposal.kind() == PeaceTermKind.WHITE_PEACE && proposerId.equals(war.attackerKingdom())) {
            War ended = executePeaceTerms(level, data, feudalData, war, rawProposal,
                    KingdomSavedData.RULER_PEACE_REASON, settings);
            return new PeaceOutcome(Resolution.EXECUTED, null, ended, "WHITE_PEACE");
        }

        long day = Math.max(0L, data.day());
        if (data.npcGoverned(otherId)) {
            if (!npcAcceptsPeaceProposal(level, data, feudalData, war, rawProposal, otherId, day, settings)) {
                if (throwOnNpcRefusal) {
                    Kingdom other = data.kingdom(otherId);
                    throw new KingdomException("millenairekingdoms.feudal.peace_terms_refused",
                            "%s refused your peace terms.", other == null ? "?" : other.name());
                }
                return new PeaceOutcome(Resolution.REFUSED, null, null, "NPC_REFUSED");
            }
            String reason = data.npcGoverned(proposerId)
                    ? KingdomSavedData.NPC_PEACE_REASON
                    : KingdomSavedData.RULER_PEACE_REASON;
            War ended = executePeaceTerms(level, data, feudalData, war, rawProposal, reason, settings);
            return new PeaceOutcome(Resolution.EXECUTED, null, ended, "ACCEPTED");
        }

        feudalData.putPeaceProposal(rawProposal);
        if (proposerId.equals(war.defenderKingdom()))
            data.offerPeace(war.id());
        Kingdom proposer = data.kingdom(proposerId);
        PoliticsService.notifyRuler(level, otherId,
                Component.translatableWithFallback("millenairekingdoms.feudal.peace_terms_proposed",
                                "[Kingdoms] %s proposed peace terms (%s).",
                                proposer == null ? "?" : proposer.name(), rawProposal.kind().name())
                        .withStyle(ChatFormatting.GOLD));
        return new PeaceOutcome(Resolution.PROPOSED, rawProposal, null, "PROPOSED");
    }

    public static War acceptPeaceTerms(ServerLevel level, KingdomSavedData data, FeudalSavedData feudalData,
            UUID acceptorId, UUID warId, FeudalConfig.Settings cfg) {
        FeudalConfig.Settings settings = cfg == null ? FeudalConfig.current() : cfg;
        PeaceProposal proposal = feudalData == null ? null : feudalData.peaceProposal(warId);
        KingdomException.check(proposal != null, "millenairekingdoms.feudal.peace_proposal_missing",
                "No pending peace terms proposal exists for this war.");
        War war = data.war(warId);
        KingdomException.check(war != null && war.status() == WarStatus.ACTIVE,
                "millenairekingdoms.feudal.no_active_war", "This war is no longer active.");
        KingdomException.check((acceptorId.equals(war.attackerKingdom()) || acceptorId.equals(war.defenderKingdom()))
                        && !acceptorId.equals(proposal.proposerKingdomId()),
                "millenairekingdoms.feudal.not_belligerent", "Only the opposing belligerent may accept these terms.");
        validatePeaceTerms(level, data, feudalData, war, proposal);
        return executePeaceTerms(level, data, feudalData, war, proposal, KingdomSavedData.RULER_PEACE_REASON, settings);
    }

    public static void refusePeaceTerms(FeudalSavedData feudalData, UUID warId) {
        if (feudalData != null)
            feudalData.removePeaceProposal(warId);
    }

    private static void validatePeaceTerms(ServerLevel level, KingdomSavedData data, FeudalSavedData feudalData,
            War war, PeaceProposal proposal) {
        UUID a = war.attackerKingdom();
        UUID d = war.defenderKingdom();
        switch (proposal.kind()) {
            case WHITE_PEACE -> {}
            case WAR_REPARATIONS -> {
                UUID ben = proposal.beneficiaryKingdomId();
                KingdomException.check(a.equals(ben) || d.equals(ben),
                        "millenairekingdoms.feudal.peace_terms_invalid",
                        "Beneficiary must be a belligerent in this war.");
                UUID payer = a.equals(ben) ? d : a;
                long cap = maxReparationsAllowed(level, data, feudalData, payer);
                KingdomException.check(proposal.reparationsDeniers() > 0L && proposal.reparationsDeniers() <= cap,
                        "millenairekingdoms.feudal.reparations_cap",
                        "War reparations must be between 1 and %s deniers.", cap);
            }
            case CEDE_TERRITORY -> {
                UUID ben = proposal.beneficiaryKingdomId();
                KingdomException.check(a.equals(ben) || d.equals(ben),
                        "millenairekingdoms.feudal.peace_terms_invalid",
                        "Beneficiary must be a belligerent in this war.");
                UUID ceder = a.equals(ben) ? d : a;
                Kingdom cederRealm = data.kingdom(ceder);
                UUID village = proposal.cededVillageId();
                KingdomException.check(village != null && ceder.equals(data.owner(village))
                                && cederRealm != null && !village.equals(cederRealm.capital())
                                && !data.involves(village),
                        "millenairekingdoms.feudal.cession_invalid",
                        "Ceded territory must be a non-capital village not currently under raid.");
            }
            case FORCED_VASSALIZATION -> {
                UUID ben = proposal.beneficiaryKingdomId();
                KingdomException.check(a.equals(ben) || d.equals(ben),
                        "millenairekingdoms.feudal.peace_terms_invalid",
                        "Beneficiary must be a belligerent in this war.");
                KingdomException.check(VassalService.activeContract(data, feudalData, ben) == null,
                        "millenairekingdoms.feudal.suzerain_is_vassal",
                        "A vassal kingdom cannot impose vassalization on another realm.");
                KingdomException.check(proposal.tributePercent() >= 0 && proposal.tributePercent() <= 50,
                        "millenairekingdoms.feudal.tribute_range",
                        "Treaty tribute percentage must be between 0 and 50.");
            }
        }
    }

    public static long maxReparationsAllowed(ServerLevel level, KingdomSavedData data, FeudalSavedData feudalData,
            UUID payerId) {
        long gross = Math.max(4L, EconomyService.grossDailyIncome(level, data, feudalData, payerId));
        long spendable = Math.max(0L, ExpeditionPricingService.spendableTreasury(level, data, payerId));
        return Math.max(spendable, 10L * gross);
    }

    private static boolean npcAcceptsPeaceProposal(ServerLevel level, KingdomSavedData data,
            FeudalSavedData feudalData, War war, PeaceProposal proposal, UUID npcId, long day,
            FeudalConfig.Settings cfg) {
        UUID proposerId = proposal.proposerKingdomId();
        Integer rel = capitalRelation(level, data, npcId, proposerId);
        WarClock clock = data.warClock(war.id());
        long warAge = clock == null ? 0L : Math.max(0L, day - clock.startDay());

        if (proposal.kind() == PeaceTermKind.WHITE_PEACE) {
            return npcId.equals(war.defenderKingdom())
                    || (rel != null && rel > PoliticsService.HOSTILE_RELATION)
                    || AutonomyService.peaceMotive(level, data, war, day, AutonomyConfig.current()) != null;
        }

        UUID ben = proposal.beneficiaryKingdomId();
        if (npcId.equals(ben)) {
            long proposerGross = Math.max(4L, EconomyService.grossDailyIncome(level, data, feudalData, proposerId));
            return switch (proposal.kind()) {
                case WAR_REPARATIONS -> proposal.reparationsDeniers() >= Math.max(64L, 4L * proposerGross)
                        && (!isCapitalThreatened(data, war, proposerId)
                                || proposal.reparationsDeniers() >= 8L * proposerGross);
                case CEDE_TERRITORY -> true;
                case FORCED_VASSALIZATION -> proposal.tributePercent() >= 20
                        && feudalData.vassalsOf(npcId).size() < cfg.maxVassalsPerSuzerain();
                case WHITE_PEACE -> true;
            };
        }

        return switch (proposal.kind()) {
            case WAR_REPARATIONS -> (proposerId.equals(war.attackerKingdom())
                            && (data.conquered(war.id()) >= 1 || data.capitalOpen(war)
                                    || !Military.anyReady(level, data, npcId)))
                    || (proposerId.equals(war.defenderKingdom())
                            && warAge >= AutonomyService.PEACE_AFTER_DAYS
                            && data.conquered(war.id()) == 0
                            && !Military.anyReady(level, data, npcId));
            case CEDE_TERRITORY -> data.members(npcId).size() >= 2
                    && (data.conquered(war.id()) >= 1 || data.capitalOpen(war)
                            || hasWarWinOnVillage(data, war, proposerId, proposal.cededVillageId())
                            || (Military.strength(level, data, proposerId)
                                    >= 2L * Math.max(1L, Military.defence(level, data, npcId)) && warAge >= 3L));
            case FORCED_VASSALIZATION -> proposal.tributePercent() <= 35
                    && (isCapitalThreatened(data, war, npcId)
                            || (data.conquered(war.id()) >= 2 && !Military.anyReady(level, data, npcId)));
            case WHITE_PEACE -> true;
        };
    }

    private static War executePeaceTerms(ServerLevel level, KingdomSavedData data, FeudalSavedData feudalData,
            War war, PeaceProposal proposal, String reason, FeudalConfig.Settings cfg) {
        boolean isInd = feudalData.isIndependenceWar(war.id());
        int baseTruce = isInd
                ? Math.max(KingdomSavedData.defaultTruceDays.getAsInt(), cfg.independenceTruceDays())
                : KingdomSavedData.defaultTruceDays.getAsInt();
        long day = Math.max(0L, data.day());
        feudalData.removePeaceProposal(war.id());

        return switch (proposal.kind()) {
            case WHITE_PEACE -> {
                War ended = data.peace(war.id(), reason, baseTruce);
                DiplomacyService.treaty(level, data, war);
                if (isInd)
                    VassalService.onWarPeace(level, data, feudalData, war, cfg);
                yield ended;
            }
            case WAR_REPARATIONS -> {
                UUID ben = proposal.beneficiaryKingdomId();
                UUID payer = war.attackerKingdom().equals(ben) ? war.defenderKingdom() : war.attackerKingdom();
                War ended = data.peace(war.id(), reason, baseTruce);
                DiplomacyService.treaty(level, data, war);
                if (isInd)
                    VassalService.onWarPeace(level, data, feudalData, war, cfg);
                long amount = proposal.reparationsDeniers();
                long paidNow = tryPayCoinsImmediately(level, data, payer, amount);
                if (paidNow > 0L) {
                    feudalData.addCrownOwed(ben, paidNow);
                    VassalService.deliverCrownOwed(level, data, feudalData, ben);
                }
                long remaining = Math.max(0L, amount - paidNow);
                if (remaining > 0L) {
                    feudalData.putReparation(new ReparationObligation(payer, ben, remaining, day));
                }
                yield ended;
            }
            case CEDE_TERRITORY -> {
                UUID ben = proposal.beneficiaryKingdomId();
                UUID ceder = war.attackerKingdom().equals(ben) ? war.defenderKingdom() : war.attackerKingdom();
                UUID village = proposal.cededVillageId();
                War ended = data.peaceWithCession(war.id(), reason, baseTruce, ceder, ben, village);
                DiplomacyService.treaty(level, data, war);
                if (isInd)
                    VassalService.onWarPeace(level, data, feudalData, war, cfg);
                feudalData.putVillageState(new VillageLoyaltyState(
                        village, ben, cfg.conqueredInitialLoyalty(), 0, -1L, -1L));
                Kingdom benRealm = data.kingdom(ben);
                feudalData.putClaim(new CrownClaim(ceder, ben, benRealm == null ? village : benRealm.capital(),
                        day, day + Math.max(1, cfg.crownClaimDurationDays()), "CEDED_TERRITORY"));
                yield ended;
            }
            case FORCED_VASSALIZATION -> {
                UUID suzerain = proposal.beneficiaryKingdomId();
                UUID vassal = war.attackerKingdom().equals(suzerain) ? war.defenderKingdom() : war.attackerKingdom();
                int truceDays = Math.max(baseTruce, cfg.independenceTruceDays());
                War ended = data.peace(war.id(), reason, truceDays);
                DiplomacyService.treaty(level, data, war);
                feudalData.unmarkIndependenceWar(war.id());
                // Release sub-vassals and dissolve pacts before establishing the new depth-1 vassal contract.
                for (VassalContract sub : feudalData.vassalsOf(vassal)) {
                    VassalService.releaseVassal(level, data, feudalData, vassal, sub.vassalKingdomId());
                }
                for (DefensivePact dp : feudalData.pactsOf(vassal)) {
                    feudalData.removePact(dp.kingdoms().low(), dp.kingdoms().high());
                }
                VassalService.establishVassalage(
                        level, data, feudalData, vassal, suzerain, proposal.tributePercent(),
                        cfg.conqueredInitialLoyalty(), cfg);
                yield ended;
            }
        };
    }

    private static long tryPayCoinsImmediately(ServerLevel level, KingdomSavedData data, UUID payerId, long amount) {
        if (amount <= 0L)
            return 0L;
        Kingdom payer = data.kingdom(payerId);
        if (payer == null || payer.fallen() || !TreasuryService.loaded(level, payer))
            return 0L;
        var ruler = data.ruler(payerId);
        RoyalPaymentService payments = new RoyalPaymentService(level);
        UUID txId = UUID.randomUUID();
        try {
            if (ruler == null) {
                if (TreasuryService.stored(level, payer).value() < amount)
                    return 0L;
                payments.payNpc(payerId, txId, RoyalPaymentService.Purpose.ADMINISTRATIVE, txId, amount);
                payments.commitNpc(payerId, txId);
                return amount;
            }
            ServerPlayer player = level.getServer().getPlayerList().getPlayer(ruler.player());
            if (player == null || player.serverLevel() != level)
                return 0L;
            if (TreasuryService.stored(level, payer).value() < amount)
                return 0L;
            payments.payPlayer(player, txId, RoyalPaymentService.Purpose.ADMINISTRATIVE, txId, amount);
            payments.commitPlayer(player, txId);
            return amount;
        } catch (RuntimeException deferred) {
            return 0L;
        }
    }

    // ---------------------------------------------------------------- daily garnishment, subsidies, & NPC autonomy

    public static long dailyObligationWithheld(KingdomSavedData data, FeudalSavedData feudalData, UUID kingdomId,
            long postTributeIncome) {
        if (data == null || feudalData == null || kingdomId == null || postTributeIncome <= 0L)
            return 0L;
        long repCut = reparationDailyCut(data, feudalData, kingdomId, postTributeIncome);
        long afterRep = Math.max(0L, postTributeIncome - repCut);
        long subsidy = allySubsidyShare(data, feudalData, kingdomId, afterRep, Math.max(0L, data.day()));
        return repCut + subsidy;
    }

    private static long reparationDailyCut(KingdomSavedData data, FeudalSavedData feudalData, UUID kingdomId,
            long postTributeIncome) {
        ReparationObligation rep = feudalData.reparation(kingdomId);
        if (rep == null || rep.remainingDeniers() <= 0L)
            return 0L;
        Kingdom ben = data.kingdom(rep.beneficiaryKingdomId());
        if (ben == null || ben.fallen() || !ben.active())
            return 0L;
        return Math.min(rep.remainingDeniers(), (postTributeIncome + 1L) / 2L);
    }

    private static long allySubsidyShare(KingdomSavedData data, FeudalSavedData feudalData, UUID kingdomId,
            long incomeBase, long day) {
        if (incomeBase <= 0L || data.activeWar(kingdomId) != null)
            return 0L;
        List<UUID> defendingAllies = defendingPactAllies(data, feudalData, kingdomId, day);
        if (defendingAllies.isEmpty())
            return 0L;
        return (incomeBase * ALLY_SUBSIDY_PERCENT) / 100L;
    }

    private static List<UUID> defendingPactAllies(KingdomSavedData data, FeudalSavedData feudalData, UUID kingdomId,
            long day) {
        List<UUID> out = new ArrayList<>();
        for (DefensivePact pact : feudalData.activePactsOf(kingdomId, day)) {
            UUID allyId = pactPartner(pact, kingdomId);
            boolean defending = data.activeWars(allyId).stream()
                    .anyMatch(war -> war.status() == WarStatus.ACTIVE && war.defenderKingdom().equals(allyId));
            if (defending)
                out.add(allyId);
        }
        out.sort(UUID::compareTo);
        return out;
    }

    public static boolean runDay(ServerLevel level, KingdomSavedData data, long day) {
        if (level == null)
            return false;
        return runDay(level, data, FeudalSavedData.get(level), day, FeudalConfig.current());
    }

    public static boolean runDay(ServerLevel level, KingdomSavedData data, FeudalSavedData feudalData, long day,
            FeudalConfig.Settings cfg) {
        if (level == null || data == null || feudalData == null || cfg == null || !cfg.enabled())
            return false;
        if (day <= feudalData.lastDiplomacyDay())
            return false;

        reconcileDiplomacy(data, feudalData, day);

        for (Kingdom k : data.kingdoms()) {
            if (k.fallen() || !k.active())
                continue;
            long gross = EconomyService.grossDailyIncome(level, data, feudalData, k.id());
            long afterTribute = Math.max(0L,
                    gross - VassalService.dailyTributeWithheld(data, feudalData, k.id(), gross));

            long paidCut = 0L;
            ReparationObligation rep = feudalData.reparation(k.id());
            if (rep != null && rep.remainingDeniers() > 0L) {
                paidCut = reparationDailyCut(data, feudalData, k.id(), afterTribute);
                if (paidCut > 0L) {
                    feudalData.consumeReparation(k.id(), paidCut);
                    feudalData.addCrownOwed(rep.beneficiaryKingdomId(), paidCut);
                }
                // NPC surplus treasury settlement when loaded and comfortably above reserve.
                ReparationObligation still = feudalData.reparation(k.id());
                if (still != null && data.npcGoverned(k.id()) && TreasuryService.loaded(level, k)) {
                    long reserve = RoyalPrices.npcReserve(afterTribute);
                    long spendable = TreasuryService.stored(level, k).value();
                    long surplus = Math.max(0L, spendable - reserve);
                    long lump = Math.min(still.remainingDeniers(), surplus);
                    if (lump > 0L) {
                        long paid = tryPayCoinsImmediately(level, data, k.id(), lump);
                        if (paid > 0L) {
                            feudalData.consumeReparation(k.id(), paid);
                            feudalData.addCrownOwed(still.beneficiaryKingdomId(), paid);
                        }
                    }
                }
            }

            long remainingIncome = Math.max(0L, afterTribute - paidCut);
            List<UUID> allies = defendingPactAllies(data, feudalData, k.id(), day);
            if (!allies.isEmpty() && data.activeWar(k.id()) == null) {
                long totalSubsidy = (remainingIncome * ALLY_SUBSIDY_PERCENT) / 100L;
                if (totalSubsidy > 0L) {
                    long each = totalSubsidy / allies.size();
                    long rem = totalSubsidy % allies.size();
                    for (int i = 0; i < allies.size(); i++) {
                        long share = each + (i == 0 ? rem : 0L);
                        if (share > 0L)
                            feudalData.addCrownOwed(allies.get(i), share);
                    }
                }
            }
        }

        feudalData.setLastDiplomacyDay(day);
        VassalService.deliverAllCrownOwed(level, data, feudalData);
        return true;
    }

    public static void reconcileDiplomacy(KingdomSavedData data, FeudalSavedData feudalData, long day) {
        for (DefensivePact pact : feudalData.allPacts()) {
            Kingdom a = data.kingdom(pact.kingdoms().low());
            Kingdom b = data.kingdom(pact.kingdoms().high());
            if (day > pact.expiresDay() || a == null || a.fallen() || b == null || b.fallen()
                    || VassalService.activeContract(data, feudalData, a.id()) != null
                    || VassalService.activeContract(data, feudalData, b.id()) != null) {
                feudalData.removePact(pact.kingdoms().low(), pact.kingdoms().high());
            }
        }
        for (DiplomaticProposal p : feudalData.allProposals()) {
            Kingdom a = data.kingdom(p.proposerKingdomId());
            Kingdom b = data.kingdom(p.recipientKingdomId());
            if (day > p.expiresDay() || a == null || a.fallen() || b == null || b.fallen())
                feudalData.removeProposal(p.id());
        }
        for (PeaceProposal pp : feudalData.allPeaceProposals()) {
            War w = data.war(pp.warId());
            if (w == null || w.status() != WarStatus.ACTIVE)
                feudalData.removePeaceProposal(pp.warId());
        }
        for (ReparationObligation ro : feudalData.allReparations()) {
            Kingdom payer = data.kingdom(ro.payerKingdomId());
            Kingdom ben = data.kingdom(ro.beneficiaryKingdomId());
            if (ro.remainingDeniers() <= 0L || payer == null || payer.fallen() || ben == null || ben.fallen())
                feudalData.removeReparation(ro.payerKingdomId());
        }
    }

    public static int evaluateNpcAutonomy(ServerLevel level, KingdomSavedData data, FeudalSavedData feudalData,
            long day, RandomSource random, AutonomyConfig.Settings autoCfg, FeudalConfig.Settings cfg) {
        if (level == null || data == null || feudalData == null || cfg == null || !cfg.enabled())
            return 0;
        int actions = 0;
        List<Kingdom> realms = data.kingdoms().stream()
                .filter(k -> k.active() && !k.fallen())
                .sorted(Comparator.comparing(k -> k.id().toString()))
                .toList();
        for (Kingdom k : realms) {
            if (data.npcGoverned(k.id())) {
                actions += adaptNpcEconomy(level, data, feudalData, k, day, cfg);
                actions += manageNpcLoyalty(level, data, feudalData, k, day, random, cfg);
                actions += manageNpcVassals(level, data, feudalData, k, day, random, cfg);
            }
            if (!data.npcGoverned(k.id()) || data.activeWar(k.id()) != null)
                continue;
            if (VassalService.activeContract(data, feudalData, k.id()) != null)
                continue;
            if (feudalData.activePactsOf(k.id(), day).size() < cfg.maxDefensivePactsPerKingdom()) {
                for (Kingdom other : realms) {
                    if (other.id().equals(k.id()) || !data.npcGoverned(other.id())
                            || VassalService.activeContract(data, feudalData, other.id()) != null
                            || hasActivePact(feudalData, k.id(), other.id(), day)
                            || feudalData.activePactsOf(other.id(), day).size() >= cfg.maxDefensivePactsPerKingdom()) {
                        continue;
                    }
                    if (random.nextDouble() < 0.15
                            && npcAcceptsDefensivePact(level, data, feudalData, k.id(), other.id(), day, cfg)
                            && npcAcceptsDefensivePact(level, data, feudalData, other.id(), k.id(), day, cfg)) {
                        createPact(level, data, feudalData, k.id(), other.id(), day, cfg);
                        actions++;
                        break;
                    }
                }
            }
            // Small threatened NPC kingdom may seek vassal protection from a friendly stronger sovereign.
            if (data.members(k.id()).size() <= 2 && VassalService.activeContract(data, feudalData, k.id()) == null
                    && hasHostileNeighbor(level, data, k.id())) {
                for (Kingdom suz : realms) {
                    if (suz.id().equals(k.id()) || !data.npcGoverned(suz.id())
                            || VassalService.activeContract(data, feudalData, suz.id()) != null
                            || feudalData.vassalsOf(suz.id()).size() >= cfg.maxVassalsPerSuzerain()
                            || data.members(suz.id()).size() <= data.members(k.id()).size()) {
                        continue;
                    }
                    if (random.nextDouble() < 0.10
                            && npcAcceptsProtectionRequest(level, data, k.id(), suz.id(),
                                    cfg.vassalDefaultTributePercent())) {
                        VassalService.establishVassalage(level, data, feudalData, k.id(), suz.id(),
                                cfg.vassalDefaultTributePercent(), cfg);
                        adjustCapitalRelation(level, data, k.id(), suz.id(), PROTECTION_GOODWILL_BONUS);
                        actions++;
                        break;
                    }
                }
            }
        }
        return actions;
    }

    public static int adaptNpcEconomy(ServerLevel level, KingdomSavedData data, FeudalSavedData feudalData,
            Kingdom k, long day, FeudalConfig.Settings cfg) {
        int actions = 0;
        EconomyService.DailyBudget budget = EconomyService.dailyBudget(level, data, feudalData, k.id());
        long debt = feudalData.treasuryDebt(k.id());
        var roadCfg = com.millenairekingdoms.roads.RoadConfig.current();
        var roadData = roadCfg.enabled() ? com.millenairekingdoms.roads.RoadSavedData.get(level) : null;

        if (debt > 0L || budget.netDaily() < 0L) {
            // 1. Pause costly >500-block completed roads starting from the most expensive segment.
            if (roadData != null) {
                var costlyRoads = roadData.segmentsForKingdom(k.id()).stream()
                        .filter(seg -> seg.isCompleted()
                                && k.id().equals(data.owner(seg.villageA()))
                                && k.id().equals(data.owner(seg.villageB()))
                                && com.millenairekingdoms.roads.RoadService.segmentDailyUpkeep(seg, roadCfg) > 0L)
                        .sorted(Comparator.comparingLong(
                                (com.millenairekingdoms.roads.RoadSavedData.RoadSegment seg)
                                        -> com.millenairekingdoms.roads.RoadService.segmentDailyUpkeep(seg, roadCfg))
                                .reversed()
                                .thenComparing(com.millenairekingdoms.roads.RoadSavedData.RoadSegment::id))
                        .toList();
                for (var seg : costlyRoads) {
                    if (budget.netDaily() >= 0L)
                        break;
                    try {
                        com.millenairekingdoms.roads.RoadService.setRoadMaintenancePaused(
                                level, data, k.id(), seg.id(), true);
                        actions++;
                        budget = EconomyService.dailyBudget(level, data, feudalData, k.id());
                    } catch (RuntimeException ignored) {}
                }
            }

            // 2. If still running a deficit, spin off the worst unprofitable Lv3+ non-capital village as a vassal.
            if (budget.netDaily() < 0L
                    && VassalService.activeContract(data, feudalData, k.id()) == null
                    && feudalData.vassalsOf(k.id()).size() < cfg.maxVassalsPerSuzerain()
                    && data.members(k.id()).size() >= 3) {
                var connected = roadData != null ? roadData.connectedToCapital(data, k.id()) : java.util.Set.<UUID>of();
                UUID worstId = null;
                long worstNet = 0L;
                for (UUID memberId : data.members(k.id())) {
                    if (memberId.equals(k.capital()) || data.involves(memberId) || data.sourceBusy(memberId))
                        continue;
                    Village v = PoliticsService.village(level, memberId);
                    if (v == null || v.getTownhall() == null || EconomyService.centerLevel(v) < cfg.vassalMinCapitalLevel())
                        continue;
                    long inc = EconomyService.memberDailyIncome(
                            level, data, k, memberId, connected, roadCfg, feudalData, cfg);
                    long upk = EconomyService.villageDailyUpkeep(level, data, feudalData, k.id(), memberId, day, cfg)
                            .afterProsperity();
                    long net = inc - upk;
                    if (net < worstNet) {
                        worstNet = net;
                        worstId = memberId;
                    }
                }
                if (worstId != null) {
                    try {
                        VassalService.createVassalFromVillage(
                                level, data, feudalData, k.id(), worstId, null,
                                cfg.vassalDefaultTributePercent(), cfg);
                        actions++;
                        budget = EconomyService.dailyBudget(level, data, feudalData, k.id());
                    } catch (RuntimeException ignored) {}
                }
            }

            // 3. Under severe debt (> 2x gross daily income), levy Emergency War Tax if avg loyalty is safe (>= 45).
            debt = feudalData.treasuryDebt(k.id());
            long lastTax = feudalData.emergencyTaxLastDay(k.id());
            if (debt > 2L * Math.max(1L, budget.grossIncome())
                    && (lastTax < 0L || day - lastTax >= cfg.emergencyTaxCooldownDays())) {
                int sumLoyalty = 0;
                int count = 0;
                for (UUID memberId : data.members(k.id())) {
                    if (memberId.equals(k.capital()))
                        continue;
                    sumLoyalty += LoyaltyService.effectiveState(data, feudalData, k.id(), memberId, cfg).loyalty();
                    count++;
                }
                if (count > 0 && sumLoyalty / count >= 45) {
                    try {
                        LoyaltyService.levyEmergencyWarTax(level, data, feudalData, k.id(), cfg);
                        actions++;
                    } catch (RuntimeException ignored) {}
                }
            }
        } else if (debt == 0L && roadData != null) {
            boolean artisan = KingdomPersonality.forCapital(level, k).category()
                    == KingdomPersonality.Category.ARTISAN;
            long minResumeNet = artisan ? com.millenairekingdoms.roads.RoadService.ARTISAN_RESUME_NET_DAILY : 4L;
            if (budget.netDaily() >= minResumeNet) {
                // Recovered: resume at most one paused road segment if upkeep fits within the surplus allowance.
                long maxResumeUpkeep = artisan ? Math.max(1L, budget.netDaily() - 1L) : budget.netDaily() / 2L;
                int step = Math.max(1, roadCfg.upkeepBlocksPerDenier());
                var paused = roadData.segmentsForKingdom(k.id()).stream()
                        .filter(seg -> seg.isPausedUpkeep()
                                && k.id().equals(data.owner(seg.villageA()))
                                && k.id().equals(data.owner(seg.villageB())))
                        .sorted(Comparator.comparingInt(
                                com.millenairekingdoms.roads.RoadSavedData.RoadSegment::totalBlocks))
                        .toList();
                for (var seg : paused) {
                    int excess = seg.totalBlocks() - roadCfg.upkeepFreeLengthBlocks();
                    long projectedUpkeep = excess <= 0 ? 0L : (long) (excess + step - 1) / step;
                    if (projectedUpkeep <= maxResumeUpkeep) {
                        try {
                            com.millenairekingdoms.roads.RoadService.setRoadMaintenancePaused(
                                    level, data, k.id(), seg.id(), false);
                            actions++;
                        } catch (RuntimeException ignored) {}
                        break;
                    }
                }
            }
        }
        return actions;
    }

    /**
     * Personality-driven internal loyalty management without an artificial village quota.
     * Bounded strictly by real treasury debt, daily budget surplus, wartime distraction, and kingdom ethos.
     */
    public static int manageNpcLoyalty(ServerLevel level, KingdomSavedData data, FeudalSavedData feudalData,
            Kingdom k, long day, RandomSource random, FeudalConfig.Settings cfg) {
        if (level == null || data == null || feudalData == null || k == null || cfg == null || !cfg.enabled())
            return 0;
        if (k.fallen() || !k.active() || !data.npcGoverned(k.id()))
            return 0;
        if (feudalData.treasuryDebt(k.id()) > 0L)
            return 0;
        EconomyService.DailyBudget budget = EconomyService.dailyBudget(level, data, feudalData, k.id());
        if (budget.netDaily() < 0L)
            return 0;

        boolean atWar = data.hasActiveWar(k.id());
        KingdomPersonality.Category ethos = KingdomPersonality.forCapital(level, k).category();
        int threshold;
        double chance;
        long minNetNormal;
        long minNetCritical;
        switch (ethos) {
            case RELIGIOUS, AGRICULTURAL, ARTISAN -> {
                threshold = atWar ? cfg.criticalUnrestThreshold() : cfg.unrestThreshold();
                chance = 0.75;
                minNetNormal = 0L;
                minNetCritical = -2L;
            }
            case MILITARY -> {
                if (atWar)
                    return 0;
                threshold = cfg.criticalUnrestThreshold();
                chance = 0.25;
                minNetNormal = 2L;
                minNetCritical = 2L;
            }
            default -> {
                if (atWar)
                    return 0;
                threshold = Math.max(cfg.criticalUnrestThreshold(),
                        (cfg.unrestThreshold() + cfg.criticalUnrestThreshold()) / 2);
                chance = 0.55;
                minNetNormal = 0L;
                minNetCritical = 0L;
            }
        }

        record Candidate(UUID villageId, int loyalty) {}
        List<Candidate> candidates = new ArrayList<>();
        for (UUID memberId : data.members(k.id())) {
            if (memberId.equals(k.capital()))
                continue;
            VillageLoyaltyState state = LoyaltyService.effectiveState(data, feudalData, k.id(), memberId, cfg);
            if (state.isTaxReliefActive(day) || state.loyalty() >= threshold)
                continue;
            var bd = LoyaltyService.breakdown(level, data, feudalData, k.id(), memberId, day, cfg);
            if (bd.netDailyDelta() >= 0)
                continue;
            candidates.add(new Candidate(memberId, state.loyalty()));
        }
        candidates.sort(Comparator.comparingInt(Candidate::loyalty).thenComparing(Candidate::villageId));

        long availableNet = budget.netDaily();
        int actions = 0;
        for (Candidate c : candidates) {
            long villageTax = EconomyService.memberDailyIncome(level, data, feudalData, k.id(), c.villageId());
            long projectedNet = availableNet - villageTax;
            long floor = c.loyalty() < cfg.criticalUnrestThreshold() ? minNetCritical : minNetNormal;
            if (projectedNet < floor)
                continue;
            if (random.nextDouble() < chance) {
                try {
                    LoyaltyService.grantTaxRelief(level, data, feudalData, k.id(), c.villageId(), cfg);
                    availableNet = projectedNet;
                    actions++;
                } catch (RuntimeException ignored) {}
            }
        }
        return actions;
    }

    /**
     * Personality-driven vassal stewardship: appeasing restless vassals via delayed tribute cuts or
     * geographical village transfers, and opportunistically raising tribute on very loyal vassals.
     */
    public static int manageNpcVassals(ServerLevel level, KingdomSavedData data, FeudalSavedData feudalData,
            Kingdom k, long day, RandomSource random, FeudalConfig.Settings cfg) {
        if (level == null || data == null || feudalData == null || k == null || cfg == null || !cfg.enabled())
            return 0;
        if (k.fallen() || !k.active() || !data.npcGoverned(k.id()))
            return 0;
        List<VassalContract> vassals = new ArrayList<>(feudalData.vassalsOf(k.id()));
        if (vassals.isEmpty())
            return 0;

        KingdomPersonality.Category ethos = KingdomPersonality.forCapital(level, k).category();
        long suzerainDebt = feudalData.treasuryDebt(k.id());
        boolean atWar = data.hasActiveWar(k.id());

        int appeaseThreshold;
        double appeaseChance;
        int minFloor;
        boolean allowLowerInDebt;
        int greedTargetPct;
        int greedMinLoyalty;
        int greedMinDelta;
        double greedChance;
        switch (ethos) {
            case RELIGIOUS, AGRICULTURAL, ARTISAN -> {
                appeaseThreshold = 40;
                appeaseChance = 0.60;
                minFloor = 5;
                allowLowerInDebt = true;
                greedTargetPct = 20;
                greedMinLoyalty = 85;
                greedMinDelta = 2;
                greedChance = 0.15;
            }
            case MILITARY -> {
                appeaseThreshold = cfg.vassalRebellionThreshold();
                appeaseChance = 0.30;
                minFloor = 15;
                allowLowerInDebt = false;
                greedTargetPct = 35;
                greedMinLoyalty = 75;
                greedMinDelta = 1;
                greedChance = 0.20;
            }
            default -> {
                appeaseThreshold = 35;
                appeaseChance = 0.45;
                minFloor = 10;
                allowLowerInDebt = true;
                greedTargetPct = 25;
                greedMinLoyalty = 85;
                greedMinDelta = 2;
                greedChance = 0.15;
            }
        }

        vassals.sort(Comparator.comparingInt(VassalContract::loyalty)
                .thenComparing(VassalContract::vassalKingdomId));

        Village suzCap = PoliticsService.village(level, k.capital());
        var roadCfg = com.millenairekingdoms.roads.RoadConfig.current();
        var connected = roadCfg.enabled()
                ? com.millenairekingdoms.roads.RoadSavedData.get(level).connectedToCapital(data, k.id())
                : java.util.Set.<UUID>of();

        boolean transferredThisDay = false;
        int actions = 0;
        for (VassalContract vc : vassals) {
            if (VassalService.activeContract(data, feudalData, vc.vassalKingdomId()) == null)
                continue;
            var bd = VassalService.loyaltyBreakdown(level, data, feudalData, vc, cfg);

            // Case 1: Appease a restless declining vassal.
            if (vc.loyalty() < appeaseThreshold
                    && (bd.netDailyDelta() < 0 || vc.loyalty() < cfg.vassalRebellionThreshold())) {
                if (random.nextDouble() >= appeaseChance)
                    continue;
                int floor = (vc.loyalty() < 20 && ethos != KingdomPersonality.Category.MILITARY)
                        ? Math.max(0, minFloor - 5)
                        : minFloor;
                if (vc.tributePercent() > floor && (allowLowerInDebt || suzerainDebt == 0L)) {
                    int nextPct = Math.max(floor, vc.tributePercent() - 10);
                    try {
                        VassalService.setTributeRate(
                                level, data, feudalData, k.id(), vc.vassalKingdomId(), nextPct, cfg);
                        actions++;
                        continue;
                    } catch (RuntimeException ignored) {}
                }

                // Sub-action B: geographical village transfer (at most 1 per suzerain per day).
                if (!transferredThisDay && vc.loyalty() < 30 && vc.tributePercent() <= floor + 5
                        && data.members(k.id()).size() >= 3
                        && (ethos != KingdomPersonality.Category.MILITARY || vc.loyalty() < 20)) {
                    Kingdom vasRealm = data.kingdom(vc.vassalKingdomId());
                    Village vasCap = vasRealm == null ? null : PoliticsService.village(level, vasRealm.capital());
                    if (suzCap != null && suzCap.getCenter() != null
                            && vasCap != null && vasCap.getCenter() != null) {
                        UUID bestId = null;
                        long bestNet = Long.MAX_VALUE;
                        double bestDist = Double.MAX_VALUE;
                        for (UUID memberId : data.members(k.id())) {
                            if (memberId.equals(k.capital()) || data.involves(memberId) || data.sourceBusy(memberId))
                                continue;
                            Village mv = PoliticsService.village(level, memberId);
                            if (mv == null || mv.getCenter() == null)
                                continue;
                            double distToVas = mv.getCenter().distSqr(vasCap.getCenter());
                            double distToSuz = mv.getCenter().distSqr(suzCap.getCenter());
                            if (distToVas >= distToSuz)
                                continue;
                            long inc = EconomyService.memberDailyIncome(
                                    level, data, k, memberId, connected, roadCfg, feudalData, cfg);
                            long upk = EconomyService.villageDailyUpkeep(
                                    level, data, feudalData, k.id(), memberId, day, cfg).afterProsperity();
                            long net = inc - upk;
                            int vLoyalty = LoyaltyService.effectiveState(
                                    data, feudalData, k.id(), memberId, cfg).loyalty();
                            if (net >= 0L && vLoyalty >= cfg.unrestThreshold())
                                continue;
                            if (net < bestNet || (net == bestNet && distToVas < bestDist)
                                    || (net == bestNet && distToVas == bestDist
                                            && bestId != null && memberId.compareTo(bestId) < 0)) {
                                bestNet = net;
                                bestDist = distToVas;
                                bestId = memberId;
                            }
                        }
                        if (bestId != null) {
                            try {
                                VassalService.transferVillageToVassal(
                                        level, data, feudalData, k.id(), vc.vassalKingdomId(), bestId, cfg);
                                transferredThisDay = true;
                                actions++;
                            } catch (RuntimeException ignored) {}
                        }
                    }
                }
                continue;
            }

            // Case 2: Opportunistic tribute increase on strongly loyal, stable vassals.
            if (!atWar && vc.loyalty() >= greedMinLoyalty && bd.netDailyDelta() >= greedMinDelta
                    && vc.tributePercent() < greedTargetPct && random.nextDouble() < greedChance) {
                int nextPct = Math.min(greedTargetPct, vc.tributePercent() + 5);
                try {
                    VassalService.setTributeRate(
                            level, data, feudalData, k.id(), vc.vassalKingdomId(), nextPct, cfg);
                    actions++;
                } catch (RuntimeException ignored) {}
            }
        }
        return actions;
    }

    public static PeaceOutcome tryNpcRichPeace(ServerLevel level, KingdomSavedData data, FeudalSavedData feudalData,
            War war, long day, AutonomyConfig.Settings autoCfg, FeudalConfig.Settings cfg) {
        if (war == null || war.status() != WarStatus.ACTIVE || cfg == null || !cfg.enabled())
            return null;
        UUID attackerId = war.attackerKingdom();
        UUID defenderId = war.defenderKingdom();
        if (!data.npcGoverned(attackerId))
            return null;
        if (isCapitalThreatened(data, war, defenderId)
                && VassalService.activeContract(data, feudalData, attackerId) == null
                && feudalData.vassalsOf(attackerId).size() < cfg.maxVassalsPerSuzerain()) {
            PeaceProposal pp = new PeaceProposal(war.id(), attackerId, PeaceTermKind.FORCED_VASSALIZATION,
                    attackerId, 0L, null, Math.min(35, cfg.vassalDefaultTributePercent()), day);
            return proposePeaceTerms(level, data, feudalData, attackerId, pp, false, cfg);
        }
        return null;
    }

    // ---------------------------------------------------------------- helpers

    private static boolean hasWarWinOnVillage(KingdomSavedData data, War war, UUID attackerId, UUID villageId) {
        if (villageId == null || !war.attackerKingdom().equals(attackerId))
            return false;
        return data.progress(villageId).entrySet().stream()
                .anyMatch(e -> war.id().equals(e.getKey().warId()) && e.getValue() > 0);
    }

    private static boolean isCapitalThreatened(KingdomSavedData data, War war, UUID defenderId) {
        if (!war.defenderKingdom().equals(defenderId))
            return false;
        return war.initialDefenderMembers().isEmpty()
                ? data.capitalWins(war) >= 1
                : data.capitalOpen(war);
    }

    private static void removeProposalsBetween(FeudalSavedData feudalData, ProposalKind kind, UUID a, UUID b) {
        for (DiplomaticProposal p : feudalData.allProposals()) {
            if (p.kind() == kind && ((p.proposerKingdomId().equals(a) && p.recipientKingdomId().equals(b))
                    || (p.proposerKingdomId().equals(b) && p.recipientKingdomId().equals(a)))) {
                feudalData.removeProposal(p.id());
            }
        }
    }

    private static UUID pactPartner(DefensivePact pact, UUID kingdomId) {
        return pact.kingdoms().low().equals(kingdomId) ? pact.kingdoms().high() : pact.kingdoms().low();
    }

    private static boolean hasHostileNeighbor(ServerLevel level, KingdomSavedData data, UUID kingdomId) {
        Kingdom k = data.kingdom(kingdomId);
        if (k == null)
            return false;
        for (Kingdom other : data.kingdoms()) {
            if (other.id().equals(kingdomId) || other.fallen() || !other.active())
                continue;
            Integer rel = capitalRelation(level, data, kingdomId, other.id());
            if (rel != null && rel <= PoliticsService.HOSTILE_RELATION
                    && AutonomyService.neighbours(level, data, k, other)) {
                return true;
            }
        }
        return false;
    }

    private static Integer capitalRelation(ServerLevel level, KingdomSavedData data, UUID aId, UUID bId) {
        Kingdom a = data.kingdom(aId);
        Kingdom b = data.kingdom(bId);
        if (a == null || b == null)
            return null;
        Village ca = PoliticsService.village(level, a.capital());
        Village cb = PoliticsService.village(level, b.capital());
        return ca == null || cb == null ? null : ca.getRelation(cb.getId());
    }

    private static void adjustCapitalRelation(ServerLevel level, KingdomSavedData data, UUID aId, UUID bId, int delta) {
        Kingdom a = data.kingdom(aId);
        Kingdom b = data.kingdom(bId);
        if (a == null || b == null || delta == 0)
            return;
        Village ca = PoliticsService.village(level, a.capital());
        Village cb = PoliticsService.village(level, b.capital());
        if (ca == null || cb == null)
            return;
        ca.adjustRelationSymmetric(level, cb.getId(), delta, false);
        VillageSavedData.get(level).setDirty();
    }

    private static Kingdom validateLivingKingdom(KingdomSavedData data, UUID kingdomId) {
        Kingdom k = data == null || kingdomId == null ? null : data.kingdom(kingdomId);
        KingdomException.check(k != null && k.active() && !k.fallen(),
                "millenairekingdoms.feudal.invalid_kingdom", "This kingdom is not active.");
        return k;
    }
}
