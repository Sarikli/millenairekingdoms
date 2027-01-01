package com.millenairekingdoms.politics;

import com.millenairekingdoms.autonomy.AutonomyConfig;
import com.millenairekingdoms.autonomy.AutonomyService;
import com.millenairekingdoms.autonomy.ExpeditionPricingService;
import com.millenairekingdoms.autonomy.Military;
import com.millenairekingdoms.autonomy.RaidOrderService;
import com.millenairekingdoms.feudal.FeudalConfig;
import com.millenairekingdoms.feudal.FeudalSavedData;
import com.millenairekingdoms.feudal.FeudalSavedData.AnnexationWrit;
import com.millenairekingdoms.feudal.FeudalSavedData.VillageLoyaltyState;
import com.millenairekingdoms.kingdom.KingdomSavedData;
import com.millenairekingdoms.kingdom.KingdomSavedData.Kingdom;
import com.millenairekingdoms.kingdom.KingdomSavedData.RaidOrder;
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
import org.millenaire.culture.ModCultures;
import org.millenaire.village.Village;
import org.millenaire.village.VillageSavedData;

/**
 * 11th-century non-ruler Annexation Writ (Summons to Fealty): a trusted envoy petitions an NPC capital leader for
 * a writ against a nearby independent village, carries it physically to that village, and delivers the summons.
 * Outcomes: bloodless surrender (low starting loyalty), panicked shelter with a rival kingdom, or defiance triggering
 * a real conquest raid order.
 */
public final class AnnexationService {
    public static final int WRIT_DURATION_DAYS = 5;
    public static final int REFUSAL_RELATION_PENALTY = -40;
    public static final int SHELTER_RIVAL_RELATION_PENALTY = -15;
    public static final int SURRENDER_REPUTATION_REWARD = 256;
    public static final int RAID_LAUNCH_REPUTATION_REWARD = 96;
    public static final int DELIVER_DISTANCE = 64;
    private static final int MAX_CANDIDATES = 12;

    public enum Outcome {
        SURRENDERED,
        SHELTERED,
        DEFIED_RAID_ORDERED,
        DEFIED_NO_ARMY
    }

    public record DeliverResult(Outcome outcome, UUID kingdomId, String kingdomName, UUID targetVillageId,
            String targetName, String detailName, RaidOrder order, int reputationReward) {}

    public record TargetCandidate(UUID villageId, String name, int distance, int relation, int defence, int x, int z,
            boolean ready, String blockKey, String blockFallback) {}

    private AnnexationService() {}

    /** Lists up to 12 nearby independent villages a non-ruler envoy can petition for against {@code focus}. */
    public static List<TargetCandidate> petitionTargets(
            ServerPlayer player, KingdomSavedData data, Kingdom focus) {
        if (player == null || data == null || focus == null || focus.fallen() || !focus.active()
                || !data.npcGoverned(focus.id()))
            return List.of();
        ServerLevel level = player.serverLevel();
        Village capital = PoliticsService.village(level, focus.capital());
        if (capital == null)
            return List.of();
        FeudalSavedData feudal = FeudalSavedData.get(level);
        long day = Math.max(0L, data.day());
        AutonomyConfig.Settings autoCfg = AutonomyConfig.current();
        long debt = feudal.treasuryDebt(focus.id());
        long spendable = ExpeditionPricingService.spendableTreasury(level, data, focus.id());
        int playerRep = PoliticsService.reputation(level, focus, player.getUUID());
        boolean atCapital = focus.equals(PoliticsService.nearbyCapital(player));

        List<TargetCandidate> out = new ArrayList<>();
        for (Village v : VillageSavedData.get(level).getVillageManager().getAllVillages()) {
            UUID id = v.getId().uuid();
            if (data.owner(id) != null || v.getOwnerUUID() != null)
                continue;
            var type = ModCultures.getVillageType(v.getVillageTypeId());
            if (type == null || type.loneBuilding() || type.playerControlled() || v.getTownhall() == null)
                continue;
            if (!AutonomyService.withinIndependentReach(level, data, focus, capital, v))
                continue;
            int dist = (int) Math.round(Math.sqrt(capital.getCenter().distSqr(v.getCenter())));
            Integer rawRel = capital.getRelations().get(v.getId());
            int rel = rawRel == null ? 0 : rawRel;
            int def = v.getVillageDefendingStrength();

            String blockKey = null;
            String blockFallback = null;
            if (!atCapital) {
                blockKey = "millenairekingdoms.annex.error.petition_near";
                blockFallback = "Stand within 64 blocks of an NPC capital to request an annexation writ.";
            } else if (playerRep < PoliticsService.WAR_REQUEST_REPUTATION) {
                blockKey = "millenairekingdoms.gui.annex.blocked.reputation";
                blockFallback = "Higher reputation with the capital is required.";
            } else if (Military.busy(v) || data.orderAgainst(id) != null
                    || RaidOrderService.cooldownLeft(data, id, autoCfg) > 0) {
                blockKey = "millenairekingdoms.annex.error.busy_or_cooldown";
                blockFallback = "This village is already under attack, targeted, or on cooldown.";
            } else if (feudal.activeWritForTarget(focus.id(), id, day) != null) {
                blockKey = "millenairekingdoms.gui.annex.blocked.target_has_writ";
                blockFallback = "An active writ already targets this village.";
            } else if (!AutonomyService.isEligibleIndependentTarget(level, data, focus, v, autoCfg)) {
                blockKey = "millenairekingdoms.gui.annex.blocked.relation";
                blockFallback = "The capital leader refuses to target this village at current relations.";
            } else if (debt > 0L) {
                blockKey = "millenairekingdoms.annex.error.in_debt";
                blockFallback = "The kingdom cannot back a summons while in debt.";
            } else {
                Village src = Military.bestSource(level, data, focus.id(), v);
                if (src == null) {
                    blockKey = "millenairekingdoms.annex.error.no_army";
                    blockFallback = "No ready garrison has enough strength to back this writ.";
                } else {
                    long cost = ExpeditionPricingService.quote(level, data, focus.id(), src, v, false).cost();
                    if (cost > 0L && (spendable < 0L || spendable < cost)) {
                        blockKey = "millenairekingdoms.annex.error.low_treasury";
                        blockFallback = "The capital treasury cannot cover the expedition fee.";
                    }
                }
            }
            out.add(new TargetCandidate(id, PoliticsService.name(v), dist, rel, def,
                    v.getCenter().getX(), v.getCenter().getZ(),
                    blockKey == null, blockKey == null ? "" : blockKey, blockFallback == null ? "" : blockFallback));
        }
        out.sort(Comparator.comparing((TargetCandidate c) -> !c.ready())
                .thenComparingInt(TargetCandidate::distance)
                .thenComparing(TargetCandidate::name));
        return out.size() > MAX_CANDIDATES ? out.subList(0, MAX_CANDIDATES) : out;
    }

    /** Petitions the nearby NPC capital leader for a physical Annexation Writ against {@code targetVillageId}. */
    public static AnnexationWrit requestAnnexationWrit(ServerPlayer player, UUID targetVillageId) {
        ServerLevel level = player.serverLevel();
        KingdomSavedData data = KingdomSavedData.get(level);
        Kingdom kingdom = PoliticsService.nearbyCapital(player);
        KingdomException.check(kingdom != null, "millenairekingdoms.annex.error.petition_near",
                "Stand within 64 blocks of an NPC capital to request an annexation writ.");
        KingdomException.check(kingdom.active() && !kingdom.fallen(), "millenairekingdoms.annex.error.npc_only",
                "Only an active NPC-governed kingdom leader can issue an annexation writ.");
        KingdomException.check(data.npcGoverned(kingdom.id()), "millenairekingdoms.annex.error.npc_only",
                "Only an active NPC-governed kingdom leader can issue an annexation writ.");
        int reputation = PoliticsService.reputation(level, kingdom, player.getUUID());
        KingdomException.check(reputation >= PoliticsService.WAR_REQUEST_REPUTATION,
                "millenairekingdoms.annex.error.reputation",
                "The leader of %s requires reputation %s (yours: %s).",
                kingdom.name(), PoliticsService.WAR_REQUEST_REPUTATION, reputation);

        long day = Math.max(0L, data.day());
        FeudalSavedData feudal = FeudalSavedData.get(level);
        feudal.purgeExpiredWrits(day);
        KingdomException.check(feudal.activeWritForPlayer(player.getUUID(), day) == null,
                "millenairekingdoms.annex.error.already_carrying",
                "You already carry an active annexation writ.");

        Village target = targetVillageId == null ? null : PoliticsService.village(level, targetVillageId);
        KingdomException.check(target != null, "millenairekingdoms.annex.error.invalid_target",
                "That independent village does not exist.");
        var type = ModCultures.getVillageType(target.getVillageTypeId());
        KingdomException.check(type != null && !type.loneBuilding() && target.getTownhall() != null
                        && data.owner(targetVillageId) == null,
                "millenairekingdoms.annex.error.invalid_target",
                "Only a proper independent village can receive an annexation writ.");
        KingdomException.check(!type.playerControlled() && target.getOwnerUUID() == null,
                "millenairekingdoms.annex.error.player_village",
                "Player-owned villages cannot be targeted by an annexation writ.");
        AutonomyConfig.Settings autoCfg = AutonomyConfig.current();
        KingdomException.check(!Military.busy(target) && data.orderAgainst(targetVillageId) == null
                        && RaidOrderService.cooldownLeft(data, targetVillageId, autoCfg) == 0,
                "millenairekingdoms.annex.error.busy_or_cooldown",
                "This village is already under attack, targeted, or on cooldown.");

        Village capital = PoliticsService.village(level, kingdom.capital());
        KingdomException.check(capital != null
                        && AutonomyService.withinIndependentReach(level, data, kingdom, capital, target),
                "millenairekingdoms.annex.error.too_far",
                "%s is beyond this kingdom's reach.", PoliticsService.name(target));
        KingdomException.check(AutonomyService.isEligibleIndependentTarget(level, data, kingdom, target, autoCfg),
                "millenairekingdoms.annex.error.leader_refuses_relation",
                "The leader of %s refuses to summon %s to fealty at current relations.",
                kingdom.name(), PoliticsService.name(target));
        KingdomException.check(feudal.activeWritForTarget(kingdom.id(), targetVillageId, day) == null,
                "millenairekingdoms.annex.error.target_has_writ",
                "An active annexation writ already targets %s.", PoliticsService.name(target));

        KingdomException.check(feudal.treasuryDebt(kingdom.id()) == 0L,
                "millenairekingdoms.annex.error.in_debt",
                "The kingdom cannot back a summons while in debt.");
        Village source = Military.bestSource(level, data, kingdom.id(), target);
        KingdomException.check(source != null, "millenairekingdoms.annex.error.no_army",
                "No ready garrison has enough strength to back this writ.");
        long spendable = ExpeditionPricingService.spendableTreasury(level, data, kingdom.id());
        long cost = ExpeditionPricingService.quote(level, data, kingdom.id(), source, target, false).cost();
        KingdomException.check(cost <= 0L || (spendable >= 0L && spendable >= cost),
                "millenairekingdoms.annex.error.low_treasury",
                "The capital treasury cannot cover the expedition fee.");

        AnnexationWrit writ = new AnnexationWrit(UUID.randomUUID(), player.getUUID(), kingdom.id(), targetVillageId,
                day, day + WRIT_DURATION_DAYS);
        feudal.putAnnexationWrit(writ);
        return writ;
    }

    /** Delivers the player's active Annexation Writ at the target village using the server random source. */
    public static DeliverResult deliverAnnexationWrit(ServerPlayer player) {
        return deliverAnnexationWrit(player, player.serverLevel().getRandom());
    }

    /** Delivers the active Annexation Writ using an explicit {@link RandomSource} (deterministic in tests). */
    public static DeliverResult deliverAnnexationWrit(ServerPlayer player, RandomSource random) {
        ServerLevel level = player.serverLevel();
        KingdomSavedData data = KingdomSavedData.get(level);
        FeudalSavedData feudal = FeudalSavedData.get(level);
        long day = Math.max(0L, data.day());
        feudal.purgeExpiredWrits(day);
        AnnexationWrit writ = feudal.activeWritForPlayer(player.getUUID(), day);
        KingdomException.check(writ != null, "millenairekingdoms.annex.error.no_writ",
                "You do not carry an active annexation writ.");

        Kingdom kingdom = data.kingdom(writ.kingdomId());
        if (kingdom == null || kingdom.fallen() || !kingdom.active() || !data.npcGoverned(kingdom.id())) {
            feudal.removeAnnexationWrit(writ.id());
            throw new KingdomException("millenairekingdoms.annex.error.writ_void",
                    "The issuing kingdom can no longer enforce this writ; it is void.");
        }
        Village capital = PoliticsService.village(level, kingdom.capital());
        Village target = PoliticsService.village(level, writ.targetVillageId());
        if (capital == null || target == null || data.owner(writ.targetVillageId()) != null
                || target.getOwnerUUID() != null) {
            feudal.removeAnnexationWrit(writ.id());
            throw new KingdomException("millenairekingdoms.annex.error.writ_void",
                    "The target village is no longer independent; the writ is void.");
        }
        KingdomException.check(isWithin(player, target, DELIVER_DISTANCE),
                "millenairekingdoms.annex.error.stand_near_target",
                "Travel within %s blocks of %s to deliver the writ.", DELIVER_DISTANCE, PoliticsService.name(target));

        feudal.removeAnnexationWrit(writ.id());
        UUID targetId = target.getId().uuid();
        String targetName = PoliticsService.name(target);
        long kingdomAttack = Math.max(1L, Military.strength(level, data, kingdom.id()));
        long villageDef = Math.max(1L, target.getVillageDefendingStrength());
        int envoyVillageRep = target.getCombinedReputation(level, player.getUUID());
        boolean sameCulture = capital.getCultureId() != null && capital.getCultureId().equals(target.getCultureId());

        // Outcome 1: Bloodless surrender (low starting loyalty).
        boolean canSurrender = kingdomAttack >= 3L * villageDef
                || (envoyVillageRep >= PoliticsService.WAR_REQUEST_REPUTATION && kingdomAttack >= villageDef);
        if (canSurrender) {
            double chance;
            if (target.getVillageDefendingStrength() <= 0 && kingdomAttack >= 3L) {
                chance = 1.0;
            } else {
                chance = 0.35
                        + (kingdomAttack >= 4L * villageDef ? 0.25 : 0.0)
                        + (sameCulture ? 0.20 : 0.0)
                        + (envoyVillageRep >= PoliticsService.WAR_REQUEST_REPUTATION ? 0.25 : 0.0);
                chance = Math.min(0.85, chance);
            }
            if (random.nextDouble() < chance) {
                data.attach(kingdom.id(), targetId);
                FeudalConfig.Settings fCfg = FeudalConfig.current();
                if (fCfg.enabled()) {
                    feudal.putVillageState(new VillageLoyaltyState(
                            targetId, kingdom.id(), fCfg.conqueredInitialLoyalty(), 0, -1L, -1L));
                }
                capital.addReputation(player.getUUID(), SURRENDER_REPUTATION_REWARD);
                VillageSavedData.get(level).setDirty();
                return new DeliverResult(Outcome.SURRENDERED, kingdom.id(), kingdom.name(), targetId, targetName,
                        "", null, SURRENDER_REPUTATION_REWARD);
            }
        }

        // Outcome 2: Panicked shelter with a stronger friendly rival kingdom.
        Kingdom protector = null;
        Village protCapital = null;
        int bestRel = Integer.MIN_VALUE;
        double bestDist = Double.MAX_VALUE;
        boolean bestProtSameCulture = false;
        long joinRadiusSq = (long) AutonomyService.joinRadius() * AutonomyService.joinRadius();
        for (Kingdom other : data.kingdoms()) {
            if (other.id().equals(kingdom.id()) || other.fallen() || !other.active())
                continue;
            Village oc = PoliticsService.village(level, other.capital());
            if (oc == null || oc.getCenter().distSqr(target.getCenter()) > joinRadiusSq)
                continue;
            Integer rel = oc.getRelations().get(target.getId());
            boolean pSame = oc.getCultureId() != null && oc.getCultureId().equals(target.getCultureId());
            int minRel = pSame ? 20 : 35;
            if (rel == null || rel < minRel)
                continue;
            if (Military.defence(level, data, other.id()) * 2L < kingdomAttack)
                continue;
            double dist = oc.getCenter().distSqr(target.getCenter());
            if (protector == null || rel > bestRel || (rel == bestRel && dist < bestDist)) {
                protector = other;
                protCapital = oc;
                bestRel = rel;
                bestDist = dist;
                bestProtSameCulture = pSame;
            }
        }
        if (protector != null) {
            double shelterChance = (bestProtSameCulture && !sameCulture) ? 0.65 : 0.45;
            if (random.nextDouble() < shelterChance) {
                if (data.npcGoverned(protector.id())) {
                    data.attach(protector.id(), targetId);
                } else {
                    if (data.joinRequest(targetId) == null) {
                        data.requestJoin(targetId, protector.id(), null, "", level.getGameTime());
                    }
                    PoliticsService.notifyRuler(level, protector.id(),
                            Component.translatableWithFallback("millenairekingdoms.annex.shelter_applied",
                                            "[Kingdoms] %s seeks your protection after refusing %s's annexation writ!",
                                            targetName, kingdom.name())
                                    .withStyle(ChatFormatting.GOLD));
                }
                capital.adjustRelationSymmetric(level, protCapital.getId(), SHELTER_RIVAL_RELATION_PENALTY, false);
                VillageSavedData.get(level).setDirty();
                return new DeliverResult(Outcome.SHELTERED, kingdom.id(), kingdom.name(), targetId, targetName,
                        protector.name(), null, 0);
            }
        }

        // Outcome 3: Defiance triggers relation penalty and a real conquest raid order.
        capital.adjustRelationSymmetric(level, target.getId(), REFUSAL_RELATION_PENALTY, false);
        capital.addReputation(player.getUUID(), RAID_LAUNCH_REPUTATION_REWARD);
        VillageSavedData.get(level).setDirty();

        Village source = Military.bestSource(level, data, kingdom.id(), target);
        if (source != null) {
            long now = level.getGameTime();
            try {
                RaidOrder order = RaidOrderService.orderNpc(level, data, kingdom.id(), targetId, source.getId().uuid(),
                        now + RaidOrderService.NPC_PREPARATION, now + RaidOrderService.ORDER_LIFETIME);
                return new DeliverResult(Outcome.DEFIED_RAID_ORDERED, kingdom.id(), kingdom.name(), targetId,
                        targetName, PoliticsService.name(source), order, RAID_LAUNCH_REPUTATION_REWARD);
            } catch (IllegalArgumentException | IllegalStateException ignored) {}
        }
        return new DeliverResult(Outcome.DEFIED_NO_ARMY, kingdom.id(), kingdom.name(), targetId, targetName,
                "", null, RAID_LAUNCH_REPUTATION_REWARD);
    }

    /** Cancels the player's currently carried Annexation Writ. */
    public static AnnexationWrit cancelAnnexationWrit(ServerPlayer player) {
        ServerLevel level = player.serverLevel();
        KingdomSavedData data = KingdomSavedData.get(level);
        FeudalSavedData feudal = FeudalSavedData.get(level);
        long day = Math.max(0L, data.day());
        feudal.purgeExpiredWrits(day);
        AnnexationWrit writ = feudal.activeWritForPlayer(player.getUUID(), day);
        KingdomException.check(writ != null, "millenairekingdoms.annex.error.no_writ",
                "You do not carry an active annexation writ.");
        feudal.removeAnnexationWrit(writ.id());
        return writ;
    }

    public static boolean isAtTarget(ServerPlayer player, AnnexationWrit writ) {
        if (player == null || writ == null)
            return false;
        Village target = PoliticsService.village(player.serverLevel(), writ.targetVillageId());
        return target != null && isWithin(player, target, DELIVER_DISTANCE);
    }

    private static boolean isWithin(ServerPlayer player, Village village, int maxBlocks) {
        double dx = player.getX() - (village.getCenter().getX() + 0.5);
        double dz = player.getZ() - (village.getCenter().getZ() + 0.5);
        return dx * dx + dz * dz <= (double) maxBlocks * maxBlocks;
    }

    /** Formats a localized chat/GUI feedback message for a completed writ delivery. */
    public static Component describeOutcome(DeliverResult result) {
        return switch (result.outcome()) {
            case SURRENDERED -> Component.translatableWithFallback(
                    "millenairekingdoms.annex.msg.surrendered",
                    "%s bowed to the writ and joined %s (reputation +%s).",
                    result.targetName(), result.kingdomName(), result.reputationReward());
            case SHELTERED -> Component.translatableWithFallback(
                    "millenairekingdoms.annex.msg.sheltered",
                    "%s panicked and sought shelter with %s!",
                    result.targetName(), result.detailName());
            case DEFIED_RAID_ORDERED -> Component.translatableWithFallback(
                    "millenairekingdoms.annex.msg.defied_raid",
                    "%s defied the writ! %s dispatched a conquest raid (reputation +%s).",
                    result.targetName(), result.detailName(), result.reputationReward());
            case DEFIED_NO_ARMY -> Component.translatableWithFallback(
                    "millenairekingdoms.annex.msg.defied_no_army",
                    "%s defied the writ! Relations collapsed, but no army is ready (reputation +%s).",
                    result.targetName(), result.reputationReward());
        };
    }
}
