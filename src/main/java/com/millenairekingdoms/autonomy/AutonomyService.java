package com.millenairekingdoms.autonomy;

import com.millenairekingdoms.autonomy.AutonomyConfig.Settings;
import com.millenairekingdoms.economy.EconomyService;
import com.millenairekingdoms.economy.RoyalPrices;
import com.millenairekingdoms.kingdom.KingdomSavedData;
import com.millenairekingdoms.kingdom.KingdomSavedData.Kingdom;
import com.millenairekingdoms.kingdom.KingdomSavedData.War;
import com.millenairekingdoms.kingdom.KingdomSavedData.WarStatus;
import com.millenairekingdoms.politics.DiplomacyService;
import com.millenairekingdoms.politics.PoliticsService;
import com.mojang.logging.LogUtils;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import org.millenaire.config.MillenaireServerConfig;
import org.millenaire.culture.ModCultures;
import org.millenaire.village.Village;
import org.millenaire.village.VillageSavedData;
import org.slf4j.Logger;

/**
 * Stage 6.2: the political decisions of NPC-governed kingdoms, taken once per decision interval (1 day by default)
 * from KingdomDay, never per tick. Everything is read from persistent data (Millénaire relations and villager records,
 * kingdom data), so unloaded villages take part in politics; nothing here fights or simulates a battle. Raid orders it
 * creates start only as real Millénaire raids (RaidOrderService). A kingdom with a player ruler is never decided for:
 * no war, peace, expansion or raid on its behalf. Order of each evaluation: peace, war, joining, campaigns.
 */
public final class AutonomyService {
    private static final Logger LOGGER = LogUtils.getLogger();
    /** Wars are not ended by NPC decision before this many days; after IDLE_DAYS without a victory they may be. */
    public static final int PEACE_AFTER_DAYS = 6, IDLE_DAYS = 3, LONG_WAR_DAYS = 18;
    /** Base chance per evaluation that an independent village with good relations joins (or applies to) a kingdom. */
    public static final double JOIN_CHANCE = 0.10;
    /** Military kingdoms declare inter-kingdom war at a less hostile relation threshold (+20, e.g. -50 instead of -70). */
    public static final int MILITARY_WAR_THRESHOLD_BONUS = 20;
    /** Extra border reach around any member village for opportunistic conquest of independent villages. */
    public static final int INDEPENDENT_BORDER_REACH = 900;
    public static final int MILITARY_INDEPENDENT_THRESHOLD = 15;
    public static final int GENERAL_INDEPENDENT_THRESHOLD = 0;
    public static final int GENERAL_FOREIGN_INDEPENDENT_THRESHOLD = 10;
    public static final int PEACEFUL_INDEPENDENT_THRESHOLD = -20;
    public static final long INDEPENDENT_MIN_NET_DAILY = 2L;
    /** Culture-aware peaceful join thresholds (normal and under nearby military threat). */
    public static final int SAME_CULTURE_JOIN_RELATION = 40;
    public static final int FOREIGN_CULTURE_JOIN_RELATION = 60;
    public static final int FEAR_SHELTER_SAME_CULTURE_JOIN_RELATION = 15;
    public static final int FEAR_SHELTER_FOREIGN_CULTURE_JOIN_RELATION = 30;
    public static final double SAME_CULTURE_JOIN_CHANCE_MULT = 1.5;
    public static final double FOREIGN_CULTURE_JOIN_CHANCE_MULT = 0.6;
    /** Lowered peaceful join relation fallback when an independent village is threatened by a nearby ready kingdom. */
    public static final int FEAR_SHELTER_JOIN_RELATION = 20;
    private static final String TAG = "[Kingdoms] ";

    public record Report(int joined, int applied, int wars, int peaces, int peaceOffers, int orders) {
        public static final Report NONE = new Report(0, 0, 0, 0, 0, 0);
    }

    private AutonomyService() {}

    public static Report evaluate(ServerLevel level, KingdomSavedData data, long day, RandomSource random, Settings s) {
        if (!s.autonomy() || data.kingdoms().isEmpty())
            return Report.NONE;
        int[] peace = peace(level, data, day, random, s);
        int wars = wars(level, data, day, random, s);
        int[] joins = s.joining() ? joins(level, data, random) : new int[2];
        int orders = s.campaigns() ? campaigns(level, data, day, random, s) : 0;
        if (com.millenairekingdoms.feudal.FeudalConfig.current().enabled()) {
            com.millenairekingdoms.feudal.FeudalDiplomacyService.evaluateNpcAutonomy(
                    level, data, com.millenairekingdoms.feudal.FeudalSavedData.get(level), day, random, s,
                    com.millenairekingdoms.feudal.FeudalConfig.current());
        }
        var report = new Report(joins[0], joins[1], wars, peace[0], peace[1], orders);
        LOGGER.info(
                "[Kingdoms] Political evaluation day {}: {} joined, {} applied, {} wars declared, {} peaces, {} peace offers, {} raid orders.",
                day, report.joined, report.applied, report.wars, report.peaces, report.peaceOffers, report.orders);
        return report;
    }

    // ---- Package E: peace and truce ----

    /** Why an NPC side would end this war now, or null. The chance is applied by the caller. */
    public record PeaceMotive(double chance, String reason) {}
    public static PeaceMotive peaceMotive(ServerLevel level, KingdomSavedData data, War war, long day, Settings s) {
        var clock = data.warClock(war.id());
        if (clock == null)
            return null;
        long age = day - clock.startDay(), idle = day - clock.lastProgressDay();
        if (age < PEACE_AFTER_DAYS)
            return null;
        double p = 0;
        String reason = null;
        int taken = data.conquered(war.id());
        if (taken > 0) {
            p = 0.35;
            reason = "limited success (" + taken + " villages taken)";
        }
        if (idle >= IDLE_DAYS && 0.5 > p) {
            p = 0.5;
            reason = "no military progress for " + idle + " days";
        }
        Integer relation = relation(level, data.kingdom(war.attackerKingdom()), data.kingdom(war.defenderKingdom()));
        if (relation != null && relation > PoliticsService.HOSTILE_RELATION && 0.6 > p) {
            p = 0.6;
            reason = "relations recovered to " + relation;
        }
        if (!Military.anyReady(level, data, war.attackerKingdom()) && 0.7 > p) {
            p = 0.7;
            reason = "no army ready";
        }
        if (age >= LONG_WAR_DAYS && 0.8 > p) {
            p = 0.8;
            reason = "war lasted " + age + " days";
        }
        return reason == null ? null : new PeaceMotive(Math.min(0.95, p * s.frequency().peaceFactor), reason);
    }

    public enum PeaceDecision { NONE, MADE, OFFERED }
    private static int[] peace(ServerLevel level, KingdomSavedData data, long day, RandomSource random, Settings s) {
        int made = 0, offered = 0;
        for (War war : sortedWars(data.wars().stream().filter(w -> w.status() == WarStatus.ACTIVE).toList())) {
            switch (decidePeace(level, data, war, day, random, s)) {
                case MADE -> made++;
                case OFFERED -> offered++;
                default -> {
                }
            }
        }
        return new int[] {made, offered};
    }
    /** One war: an NPC attacker may end it; against a ruled attacker an NPC defender may only offer peace. */
    public static PeaceDecision decidePeace(
            ServerLevel level, KingdomSavedData data, War war, long day, RandomSource random, Settings s) {
        if (war.status() != WarStatus.ACTIVE)
            return PeaceDecision.NONE;
        boolean npcAttacker = data.npcGoverned(war.attackerKingdom()),
                npcDefender = data.npcGoverned(war.defenderKingdom());
        if (!npcAttacker && (!npcDefender || data.peaceOffered(war.id())))
            return PeaceDecision.NONE;
        PeaceMotive motive = peaceMotive(level, data, war, day, s);
        if (motive == null || random.nextDouble() >= motive.chance())
            return PeaceDecision.NONE;
        Kingdom attacker = data.kingdom(war.attackerKingdom()), defender = data.kingdom(war.defenderKingdom());
        if (npcAttacker) {
            boolean feudalOn = com.millenairekingdoms.feudal.FeudalConfig.current().enabled();
            var feudal = feudalOn ? com.millenairekingdoms.feudal.FeudalSavedData.get(level) : null;
            var feudalCfg = feudalOn ? com.millenairekingdoms.feudal.FeudalConfig.current() : null;
            if (feudalOn) {
                var rich = com.millenairekingdoms.feudal.FeudalDiplomacyService.tryNpcRichPeace(
                        level, data, feudal, war, day, s, feudalCfg);
                if (rich != null) {
                    if (rich.resolution() == com.millenairekingdoms.feudal.FeudalDiplomacyService.Resolution.EXECUTED)
                        return PeaceDecision.MADE;
                    if (rich.resolution() == com.millenairekingdoms.feudal.FeudalDiplomacyService.Resolution.PROPOSED)
                        return PeaceDecision.OFFERED;
                }
            }
            boolean independenceWar = feudal != null && feudal.isIndependenceWar(war.id());
            int truceDays = independenceWar ? Math.max(s.truceDays(), feudalCfg.independenceTruceDays()) : s.truceDays();
            try {
                data.peace(war.id(), KingdomSavedData.NPC_PEACE_REASON, truceDays);
            } catch (IllegalArgumentException raidsRunning) {
                return PeaceDecision.NONE;
            } // Retried at the next evaluation.
            DiplomacyService.treaty(level, data, war);
            if (independenceWar)
                com.millenairekingdoms.feudal.VassalService.onWarPeace(level, data, feudal, war, feudalCfg);
            LOGGER.info("[Kingdoms] {} made peace with {} ({}); truce {} days.", attacker.name(), defender.name(),
                    motive.reason(), truceDays);
            PoliticsService.notifyRuler(level, defender.id(),
                    com.millenairekingdoms.localization.PublicText
                            .of("%s%s made peace with your kingdom (%s). Truce: %s days.", TAG, attacker.name(),
                                    com.millenairekingdoms.localization.PublicText.error(motive.reason()),
                                    truceDays)
                            .withStyle(ChatFormatting.GREEN));
            return PeaceDecision.MADE;
        }
        // The attacker has a ruler: an NPC defender can only offer peace; the ruler decides.
        data.offerPeace(war.id());
        LOGGER.info("[Kingdoms] {} offers peace to {} ({}).", defender.name(), attacker.name(), motive.reason());
        PoliticsService.notifyRuler(level, attacker.id(),
                com.millenairekingdoms.localization.PublicText
                        .of("%s%s offers peace (%s). ", TAG, defender.name(),
                                com.millenairekingdoms.localization.PublicText.error(motive.reason()))
                        .withStyle(ChatFormatting.GOLD)
                        .append(PoliticsService.button(
                                com.millenairekingdoms.localization.PublicText.of("[Accept peace]"),
                                "/kingdom war peace " + defender.id(),
                                com.millenairekingdoms.localization.PublicText.of(
                                        "End the war with %s", defender.name()))));
        return PeaceDecision.OFFERED;
    }

    // ---- Package B: war decisions ----

    /** Relation threshold at or below which an NPC kingdom may declare war on another kingdom. */
    public static int warThresholdFor(ServerLevel level, Kingdom k, Settings s) {
        if (k == null || level == null)
            return s.warThreshold();
        var ethos = com.millenairekingdoms.personality.KingdomPersonality.forCapital(level, k).category();
        if (ethos == com.millenairekingdoms.personality.KingdomPersonality.Category.MILITARY)
            return Math.min(0, s.warThreshold() + MILITARY_WAR_THRESHOLD_BONUS);
        return s.warThreshold();
    }

    /** The kingdom an NPC kingdom would declare war on now (most hostile first, then nearest), or null. */
    public static Kingdom warTarget(ServerLevel level, KingdomSavedData data, Kingdom k, long day, Settings s) {
        if (!data.npcGoverned(k.id()) || !k.active() || Military.readySourceCount(level, data, k.id()) == 0
                || Military.capableSourceCount(level, data, k.id()) <= data.activeWars(k.id()).size())
            return null;
        if (!Military.anyReady(level, data, k.id()))
            return null;
        Village capital = PoliticsService.village(level, k.capital());
        if (capital == null)
            return null;
        boolean feudalOn = com.millenairekingdoms.feudal.FeudalConfig.current().enabled();
        var feudal = feudalOn ? com.millenairekingdoms.feudal.FeudalSavedData.get(level) : null;
        var feudalCfg = feudalOn ? com.millenairekingdoms.feudal.FeudalConfig.current() : null;
        if (feudal != null && feudal.treasuryDebt(k.id()) > 0L)
            return null;
        var myVassal = feudal == null ? null : com.millenairekingdoms.feudal.VassalService.activeContract(data, feudal, k.id());
        int warThreshold = warThresholdFor(level, k, s);
        Kingdom best = null;
        int bestRelation = 0;
        double bestDistance = 0;
        for (Kingdom t : sorted(data.kingdoms())) {
            if (t.id().equals(k.id()) || t.fallen() || !t.active() || data.activeWarBetween(k.id(), t.id()) != null
                    || data.truceUntil(k.id(), t.id()) > day)
                continue;
            if (myVassal != null) {
                if (!t.id().equals(myVassal.suzerainKingdomId())
                        || myVassal.loyalty() >= feudalCfg.vassalDisobedienceThreshold()
                        || Military.strength(level, data, k.id()) * 4L < Military.defence(level, data, t.id()) * 3L)
                    continue;
            }
            if (feudal != null && com.millenairekingdoms.feudal.FeudalDiplomacyService.hasActivePact(
                    feudal, k.id(), t.id(), day))
                continue;
            if (myVassal == null && feudal != null) {
                var tv = com.millenairekingdoms.feudal.VassalService.activeContract(data, feudal, t.id());
                if (tv != null && tv.suzerainKingdomId().equals(k.id()))
                    continue;
            }
            Village other = PoliticsService.village(level, t.capital());
            if (other == null)
                continue;
            int relation = capital.getRelation(other.getId());
            if (relation > warThreshold
                    || !neighbours(level, data, k, t)
                    || !targetable(level, data, k, t))
                continue;
            double distance = capital.getCenter().distSqr(other.getCenter());
            if (best == null || relation < bestRelation || relation == bestRelation && distance < bestDistance) {
                best = t;
                bestRelation = relation;
                bestDistance = distance;
            }
        }
        return best;
    }
    /**
     * Geographic reach: some village of k lies within Millénaire's relation radius of some village of t, the distance
     * within which Millénaire itself keeps relations and plans raids. Distant kingdoms do not go to war.
     */
    public static boolean neighbours(ServerLevel level, KingdomSavedData data, Kingdom k, Kingdom t) {
        long radius = joinRadius();
        for (UUID a : data.members(k.id())) {
            Village va = PoliticsService.village(level, a);
            if (va == null)
                continue;
            for (UUID b : data.members(t.id())) {
                Village vb = PoliticsService.village(level, b);
                if (vb != null && va.getCenter().distSqr(vb.getCenter()) <= radius * radius)
                    return true;
            }
        }
        return false;
    }
    /** Some village of t could be raided by a ready village of k now: its members, or its capital if it has none. */
    private static boolean targetable(ServerLevel level, KingdomSavedData data, Kingdom k, Kingdom t) {
        var members = new ArrayList<>(data.members(t.id()));
        if (members.size() > 1)
            members.remove(t.capital());
        for (UUID id : members) {
            Village v = PoliticsService.village(level, id);
            if (v != null && Military.bestSource(level, data, k.id(), v) != null)
                return true;
        }
        return false;
    }
    /**
     * Chance that k declares war on t at one evaluation: the profile's base, more for the stronger side, never
     * certain.
     */
    public static double declareChance(ServerLevel level, KingdomSavedData data, Kingdom k, Kingdom t, Settings s) {
        long defence = com.millenairekingdoms.feudal.FeudalConfig.current().enabled()
                ? com.millenairekingdoms.feudal.FeudalDiplomacyService.combinedAllianceDefence(
                        level, data, com.millenairekingdoms.feudal.FeudalSavedData.get(level), t.id(),
                        Math.max(0L, data.day()))
                : Military.defence(level, data, t.id());
        double ratio = (double) Military.strength(level, data, k.id()) / Math.max(1L, defence);
        double existing = s.frequency().declare * Math.max(0.5, Math.min(1.5, 0.5 + 0.5 * ratio));
        return RoyalInvestmentPolicy.aggression(existing,
                com.millenairekingdoms.personality.KingdomPersonality.forCapital(level, k).category(),
                RoyalNpcConfig.weights());
    }

    private static int wars(ServerLevel level, KingdomSavedData data, long day, RandomSource random, Settings s) {
        int declared = 0;
        for (Kingdom k : sorted(data.kingdoms()))
            if (!k.fallen() && decideWar(level, data, k, day, random, s) != null)
                declared++;
        return declared;
    }
    /** One NPC kingdom's war decision; returns the war it declared, or null. */
    public static War decideWar(
            ServerLevel level, KingdomSavedData data, Kingdom k, long day, RandomSource random, Settings s) {
        Kingdom t = warTarget(level, data, k, day, s);
        if (t == null || random.nextDouble() >= declareChance(level, data, k, t, s))
            return null;
        War war;
        try {
            if (com.millenairekingdoms.feudal.FeudalConfig.current().enabled()) {
                var feudal = com.millenairekingdoms.feudal.FeudalSavedData.get(level);
                war = com.millenairekingdoms.feudal.VassalService.declareExternalWarWithFeudalRules(
                        level, data, feudal, k.id(), t.id(), level.getGameTime(),
                        com.millenairekingdoms.feudal.FeudalConfig.current());
                if (feudal.isIndependenceWar(war.id()))
                    return war;
            } else {
                war = data.declareWar(k.id(), t.id(), level.getGameTime());
            }
        } catch (IllegalArgumentException refused) {
            return null;
        }
        Kingdom def = data.kingdom(war.defenderKingdom());
        LOGGER.info("[Kingdoms] {} declared war on {} (relation {}).", k.name(), def == null ? t.name() : def.name(),
                relation(level, k, t));
        PoliticsService.notifyRuler(level, war.defenderKingdom(),
                com.millenairekingdoms.localization.PublicText.of("%s%s declared war on your kingdom.", TAG, k.name())
                        .withStyle(ChatFormatting.RED));
        return war;
    }

    // ---- Package A: diplomatic joining ----

    /**
     * Millénaire's own relation radius: villages farther apart have no relation and never join each other's kingdom.
     */
    public static int joinRadius() {
        try {
            return Math.max(1, MillenaireServerConfig.SERVER.backgroundRadius.get());
        } catch (RuntimeException notLoaded) {
            return 2000;
        }
    }

    /**
     * Whether another active, ready kingdom could opportunistically target this independent village, lowering the
     * relation needed for peaceful shelter with {@code candidateKingdomId}.
     */
    public static boolean isThreatenedIndependent(
            ServerLevel level, KingdomSavedData data, UUID candidateKingdomId, Village v, Settings s) {
        if (level == null || data == null || v == null)
            return false;
        for (Kingdom other : data.kingdoms()) {
            if (other.id().equals(candidateKingdomId) || other.fallen() || !other.active())
                continue;
            if (!Military.anyReady(level, data, other.id()))
                continue;
            Village otherCap = PoliticsService.village(level, other.capital());
            if (otherCap == null || otherCap.getRelations().get(v.getId()) == null)
                continue;
            if (isEligibleIndependentTarget(level, data, other, v, s))
                return true;
        }
        return false;
    }

    private static boolean sameCulture(Village capital, Village other) {
        return capital != null && other != null && capital.getCultureId() != null
                && capital.getCultureId().equals(other.getCultureId());
    }

    /**
     * Relation needed for an independent village to join or apply to {@code k}:
     * same culture 40 (15 under threat), foreign culture 60 (30 under threat).
     */
    public static int requiredJoinRelation(ServerLevel level, KingdomSavedData data, Kingdom k, Village v) {
        if (k == null || v == null)
            return PoliticsService.JOIN_RELATION;
        Village capital = PoliticsService.village(level, k.capital());
        boolean same = sameCulture(capital, v);
        boolean threatened = isThreatenedIndependent(level, data, k.id(), v, AutonomyConfig.current());
        if (threatened)
            return same ? FEAR_SHELTER_SAME_CULTURE_JOIN_RELATION : FEAR_SHELTER_FOREIGN_CULTURE_JOIN_RELATION;
        return same ? SAME_CULTURE_JOIN_RELATION : FOREIGN_CULTURE_JOIN_RELATION;
    }

    /**
     * The kingdom an independent village would join now (best relation meeting the required threshold with its capital,
     * same culture 40 / foreign 60, or 15 / 30 under nearby military threat, then nearest), or null. Player villages
     * (any Millénaire owner), hamlets and villages in a raid, order or application never join on their own.
     */
    public static Kingdom joinTarget(ServerLevel level, KingdomSavedData data, Village v) {
        UUID id = v.getId().uuid();
        var type = ModCultures.getVillageType(v.getVillageTypeId());
        if (type == null || type.loneBuilding() || type.playerControlled() || v.getTownhall() == null
                || v.getParentVillageId() != null || v.getOwnerUUID() != null || data.owner(id) != null
                || data.involves(id) || data.joinRequest(id) != null || data.orderAgainst(id) != null
                || Military.busy(v))
            return null;
        long radius = joinRadius();
        Kingdom best = null;
        int bestRelation = 0;
        double bestDistance = 0;
        for (Kingdom k : sorted(data.kingdoms())) {
            if (k.fallen() || !k.active())
                continue;
            Village capital = PoliticsService.village(level, k.capital());
            if (capital == null)
                continue;
            Integer relation = capital.getRelations().get(v.getId());
            double distance = capital.getCenter().distSqr(v.getCenter());
            int required = requiredJoinRelation(level, data, k, v);
            if (relation == null || relation < required || distance > radius * radius)
                continue;
            if (best == null || relation > bestRelation || relation == bestRelation && distance < bestDistance) {
                best = k;
                bestRelation = relation;
                bestDistance = distance;
            }
        }
        return best;
    }
    /** Measured, never certain: closer villages, smaller kingdoms, and matching cultures are likelier. */
    public static double joinChance(ServerLevel level, KingdomSavedData data, Kingdom k, Village v) {
        Village capital = PoliticsService.village(level, k.capital());
        double proximity = 1 - Math.min(1, Math.sqrt(capital.getCenter().distSqr(v.getCenter())) / joinRadius());
        double base = JOIN_CHANCE * (0.25 + 0.75 * proximity) / (1 + data.members(k.id()).size() / 5.0);
        double cultureMult = sameCulture(capital, v) ? SAME_CULTURE_JOIN_CHANCE_MULT : FOREIGN_CULTURE_JOIN_CHANCE_MULT;
        return Math.min(0.95, base * cultureMult);
    }

    private static int[] joins(ServerLevel level, KingdomSavedData data, RandomSource random) {
        int joined = 0, applied = 0;
        Map<UUID, Integer> thisRound = new HashMap<>();
        List<Village> villages = new ArrayList<>(VillageSavedData.get(level).getVillageManager().getAllVillages());
        villages.sort(Comparator.comparing(v -> v.getId().uuid().toString()));
        for (Village v : villages) {
            Kingdom k = joinTarget(level, data, v);
            if (k == null || thisRound.getOrDefault(k.id(), 0) > 0)
                continue;
            switch (decideJoin(level, data, v, random)) {
                case JOINED -> {
                    joined++;
                    thisRound.merge(k.id(), 1, Integer::sum);
                }
                case APPLIED -> {
                    applied++;
                    thisRound.merge(k.id(), 1, Integer::sum);
                }
                default -> {
                }
            }
        }
        return new int[] {joined, applied};
    }
    public enum JoinDecision { NONE, JOINED, APPLIED }
    /** One independent village's choice: join an NPC-governed kingdom, or apply to a ruled one (its ruler decides). */
    public static JoinDecision decideJoin(ServerLevel level, KingdomSavedData data, Village v, RandomSource random) {
        Kingdom k = joinTarget(level, data, v);
        if (k == null || random.nextDouble() >= joinChance(level, data, k, v))
            return JoinDecision.NONE;
        UUID id = v.getId().uuid();
        try {
            if (data.npcGoverned(k.id())) {
                data.attach(k.id(), id);
                LOGGER.info("[Kingdoms] {} joined {} by its own choice (relation {}).", PoliticsService.name(v),
                        k.name(), PoliticsService.village(level, k.capital()).getRelation(v.getId()));
                return JoinDecision.JOINED;
            }
            data.requestJoin(id, k.id(), null, "", level.getGameTime());
            LOGGER.info("[Kingdoms] {} applies to join {}; its ruler decides.", PoliticsService.name(v), k.name());
            PoliticsService.notifyRuler(level, k.id(),
                    com.millenairekingdoms.localization.PublicText
                            .of("%s%s asks to join %s. ", TAG, PoliticsService.name(v), k.name())
                            .withStyle(ChatFormatting.GOLD)
                            .append(PoliticsService.button(
                                    com.millenairekingdoms.localization.PublicText.of("[Accept]"),
                                    "/kingdom accept " + id,
                                    com.millenairekingdoms.localization.PublicText.of(
                                            "Attach %s", PoliticsService.name(v))))
                            .append(" ")
                            .append(PoliticsService.button(
                                    com.millenairekingdoms.localization.PublicText.of("[Refuse]"),
                                    "/kingdom refuse " + id,
                                    com.millenairekingdoms.localization.PublicText.of("Refuse the application"))));
            return JoinDecision.APPLIED;
        } catch (IllegalArgumentException refused) {
            return JoinDecision.NONE; /* Changed meanwhile; considered again next time. */
        }
    }

    // ---- Package C: NPC conquest raid orders ----

    private record Plan(Village target, ExpeditionPricingService.NpcCandidate chosen,
            java.math.BigInteger campaignCost) {}

    /**
     * Evaluates politically legal targets with NPC source selection and economic reserve, tie-breaking equal-priority
     * targets by remaining required wins * selected expedition cost, then distance, then target UUID.
     */
    private static Plan plan(
            ServerLevel level, KingdomSavedData data, UUID kingdom, List<UUID> targets, long day, Settings s) {
        long spendable = ExpeditionPricingService.spendableTreasury(level, data, kingdom);
        if (spendable < 0)
            return null;
        long reserve = RoyalPrices.npcReserve(EconomyService.dailyIncome(level, data, kingdom));
        Plan best = null;
        for (UUID id : targets) {
            long last = data.lastRaidDay(id);
            if (last >= 0 && day - last < s.raidCooldownDays() || data.involves(id) || data.orderAgainst(id) != null)
                continue;
            Village target = PoliticsService.village(level, id);
            if (target == null || Military.busy(target))
                continue;
            KingdomSavedData.Campaign campaign;
            try {
                campaign = data.campaignFor(kingdom, id);
            } catch (IllegalArgumentException ineligible) {
                continue;
            }
            int remainingWins = Math.max(1, KingdomSavedData.requiredWins(campaign) - data.wins(campaign));
            var selection = ExpeditionPricingService.selectNpcSource(level, data, kingdom, target, spendable, reserve);
            if (!selection.ok())
                continue;
            var chosen = selection.chosen();
            java.math.BigInteger campaignCost =
                    java.math.BigInteger.valueOf(remainingWins).multiply(java.math.BigInteger.valueOf(chosen.cost()));
            if (best == null || isBetterPlan(target, chosen, campaignCost, best))
                best = new Plan(target, chosen, campaignCost);
        }
        return best;
    }

    private static boolean isBetterPlan(Village target, ExpeditionPricingService.NpcCandidate chosen,
            java.math.BigInteger campaignCost, Plan best) {
        int costCmp = campaignCost.compareTo(best.campaignCost);
        if (costCmp != 0)
            return costCmp < 0;
        int distCmp = Double.compare(chosen.distance(), best.chosen.distance());
        if (distCmp != 0)
            return distCmp < 0;
        return target.getId().uuid().compareTo(best.target.getId().uuid()) < 0;
    }

    /**
     * War targets of an NPC attacker: the capital once the 60% rule opens it, otherwise the defender's other villages.
     */
    public static List<UUID> warTargets(KingdomSavedData data, War war) {
        UUID capital = data.kingdom(war.defenderKingdom()).capital();
        if (data.capitalOpen(war))
            return List.of(capital);
        return data.members(war.defenderKingdom()).stream().filter(v -> !v.equals(capital)).sorted().toList();
    }
    /** Personality-based relation threshold for opportunistic peacetime conquest of an independent village. */
    public static int independentConquestThreshold(
            ServerLevel level, Kingdom k, Village capital, Village target, Settings s) {
        var ethos = com.millenairekingdoms.personality.KingdomPersonality.forCapital(level, k).category();
        boolean sameCulture = capital != null && capital.getCultureId() != null && target != null
                && capital.getCultureId().equals(target.getCultureId());
        int personalityThreshold = switch (ethos) {
            case MILITARY -> MILITARY_INDEPENDENT_THRESHOLD;
            case GENERAL -> sameCulture ? GENERAL_INDEPENDENT_THRESHOLD : GENERAL_FOREIGN_INDEPENDENT_THRESHOLD;
            case AGRICULTURAL, ARTISAN, RELIGIOUS -> PEACEFUL_INDEPENDENT_THRESHOLD;
        };
        return Math.max(personalityThreshold, s.warThreshold());
    }

    /** True if {@code target} lies within relation radius of the capital or within 900 blocks of any member. */
    public static boolean withinIndependentReach(
            ServerLevel level, KingdomSavedData data, Kingdom k, Village capital, Village target) {
        long radius = joinRadius();
        if (capital.getCenter().distSqr(target.getCenter()) <= radius * radius)
            return true;
        long borderSq = (long) INDEPENDENT_BORDER_REACH * INDEPENDENT_BORDER_REACH;
        for (UUID memberId : data.members(k.id())) {
            Village mv = PoliticsService.village(level, memberId);
            if (mv != null && mv.getCenter().distSqr(target.getCenter()) <= borderSq)
                return true;
        }
        return false;
    }

    /** Whether {@code v} is a legally targetable independent village for peacetime expansion by {@code k}. */
    public static boolean isEligibleIndependentTarget(
            ServerLevel level, KingdomSavedData data, Kingdom k, Village v, Settings s) {
        if (k == null || k.fallen() || !k.active() || v == null)
            return false;
        Village capital = PoliticsService.village(level, k.capital());
        if (capital == null)
            return false;
        UUID id = v.getId().uuid();
        var type = ModCultures.getVillageType(v.getVillageTypeId());
        if (type == null || type.loneBuilding() || type.playerControlled() || v.getTownhall() == null
                || v.getOwnerUUID() != null || data.owner(id) != null)
            return false;
        if (!withinIndependentReach(level, data, k, capital, v))
            return false;
        Integer rawRel = capital.getRelations().get(v.getId());
        int effectiveRel = rawRel == null ? 0 : rawRel;
        return effectiveRel <= independentConquestThreshold(level, k, capital, v, s);
    }

    /**
     * Independent villages eligible for opportunistic conquest by the kingdom based on personality threshold and
     * capital/border reach; player villages are never attacked by NPC decision.
     */
    public static List<UUID> hostileIndependents(ServerLevel level, KingdomSavedData data, Kingdom k, Settings s) {
        List<UUID> out = new ArrayList<>();
        for (Village v : VillageSavedData.get(level).getVillageManager().getAllVillages()) {
            if (isEligibleIndependentTarget(level, data, k, v, s))
                out.add(v.getId().uuid());
        }
        out.sort(Comparator.naturalOrder());
        return out;
    }

    private static int campaigns(ServerLevel level, KingdomSavedData data, long day, RandomSource random, Settings s) {
        int orders = 0;
        for (Kingdom k : sorted(data.kingdoms())) {
            int maxLaunches = Math.max(1, data.members(k.id()).size());
            for (int i = 0; i < maxLaunches && Military.readySourceCount(level, data, k.id()) > 0; i++) {
                if (decideCampaign(level, data, k, day, random, s) == null)
                    break;
                orders++;
            }
        }
        return orders;
    }
    /**
     * One NPC kingdom's conquest decision: up to one waiting order per ready source village, for an enemy village in
     * an offensive war or, at peace, an eligible independent village; the order starts later, only as a real Millénaire
     * raid. Returns the order or null.
     */
    public static KingdomSavedData.RaidOrder decideCampaign(
            ServerLevel level, KingdomSavedData data, Kingdom k, long day, RandomSource random, Settings s) {
        long now = level.getGameTime();
        if (k.fallen() || !k.active() || !data.npcGoverned(k.id()) || Military.readySourceCount(level, data, k.id()) == 0)
            return null;
        List<War> offensiveWars =
                data.activeWars(k.id()).stream().filter(w -> w.attackerKingdom().equals(k.id())).toList();
        boolean attacking = !offensiveWars.isEmpty();
        if (!attacking && data.hasActiveWar(k.id()))
            return null; // A defender does not counter-conquer (stage-4 directional wars).
        if (!attacking && com.millenairekingdoms.feudal.FeudalConfig.current().enabled()) {
            var feudalData = com.millenairekingdoms.feudal.FeudalSavedData.get(level);
            if (feudalData.treasuryDebt(k.id()) > 0L)
                return null;
            if (EconomyService.dailyBudget(level, data, feudalData, k.id()).netDaily() < INDEPENDENT_MIN_NET_DAILY)
                return null;
        }
        double chance = campaignChance(level, k, attacking, s);
        if (random.nextDouble() >= chance)
            return null;
        List<UUID> candidateTargets = attacking
                ? offensiveWars.stream().flatMap(w -> warTargets(data, w).stream()).distinct().sorted().toList()
                : hostileIndependents(level, data, k, s);
        Plan plan = plan(level, data, k.id(), candidateTargets, day, s);
        if (plan == null)
            return null;
        UUID target = plan.target.getId().uuid();
        War targetWar = attacking ? data.activeWarBetween(k.id(), data.owner(target)) : null;
        KingdomSavedData.RaidOrder order;
        try {
            order = RaidOrderService.orderNpc(level, data, k.id(), target, plan.chosen.sourceId(),
                    now + RaidOrderService.NPC_PREPARATION, now + RaidOrderService.ORDER_LIFETIME);
        } catch (IllegalArgumentException | IllegalStateException refused) {
            return null;
        }
        LOGGER.info("[Kingdoms] {} prepares a conquest raid from {} on {} for {} deniers{}.", k.name(),
                plan.chosen.sourceName(), PoliticsService.name(plan.target), order.quotedCost(),
                targetWar != null ? " (war on " + data.kingdom(targetWar.defenderKingdom()).name() + ")"
                                  : " (independent village)");
        if (targetWar != null)
            PoliticsService.notifyRuler(level, targetWar.defenderKingdom(),
                    com.millenairekingdoms.localization.PublicText
                            .of("%s%s prepares a conquest raid on %s.", TAG, k.name(),
                                    PoliticsService.name(plan.target))
                            .withStyle(ChatFormatting.RED));
        return order;
    }

    /** Personality scales the old draw only; all source/target/directional/60%/cooldown checks remain in place. */
    public static double campaignChance(ServerLevel level, Kingdom k, boolean attacking, Settings settings) {
        return RoyalInvestmentPolicy.aggression(
                attacking ? settings.frequency().campaign : settings.frequency().independent,
                com.millenairekingdoms.personality.KingdomPersonality.forCapital(level, k).category(),
                RoyalNpcConfig.weights());
    }

    // ---- helpers ----

    public static Integer relation(ServerLevel level, Kingdom a, Kingdom b) {
        if (a == null || b == null)
            return null;
        Village ca = PoliticsService.village(level, a.capital()), cb = PoliticsService.village(level, b.capital());
        return ca == null || cb == null ? null : ca.getRelation(cb.getId());
    }
    private static List<Kingdom> sorted(java.util.Collection<Kingdom> kingdoms) {
        return kingdoms.stream().sorted(Comparator.comparing(k -> k.id().toString())).toList();
    }
    private static List<War> sortedWars(List<War> wars) {
        return wars.stream().sorted(Comparator.comparing(w -> w.id().toString())).toList();
    }
}
