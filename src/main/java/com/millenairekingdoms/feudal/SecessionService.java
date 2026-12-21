package com.millenairekingdoms.feudal;

import com.millenairekingdoms.capital.NaturalCapitals;
import com.millenairekingdoms.economy.EconomyService;
import com.millenairekingdoms.feudal.FeudalSavedData.CrownClaim;
import com.millenairekingdoms.feudal.FeudalSavedData.VillageLoyaltyState;
import com.millenairekingdoms.kingdom.KingdomSavedData;
import com.millenairekingdoms.kingdom.KingdomSavedData.Kingdom;
import com.millenairekingdoms.kingdom.KingdomSavedData.Ruler;
import com.millenairekingdoms.kingdom.KingdomSavedData.SecessionSpec;
import com.millenairekingdoms.localization.PublicText;
import com.millenairekingdoms.politics.PoliticsService;
import com.millenairekingdoms.roads.RoadConfig;
import com.millenairekingdoms.roads.RoadSavedData;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Queue;
import java.util.Set;
import java.util.UUID;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import org.millenaire.culture.ModCultures;
import org.millenaire.culture.VillageType;
import org.millenaire.village.Village;

/**
 * Two-tier breakup mechanics:
 * Tier 1: chain village rebellion. When any non-capital member village reaches 0 loyalty, all non-capital member
 * villages with loyalty below {@code villageChainRebellionThreshold} (default 25) rebel together, grouped by matching
 * culture and proximity/road link.
 * Tier 2: total imperial collapse. A 5+ village realm suffering bankruptcy or severe defeat alongside widespread low
 * loyalty dissolves completely (INTERNAL_COLLAPSE): ruler loses the throne, vassals become independent, outer villages
 * form petty kingdoms, and the former capital reverts to an independent unassigned village.
 */
public final class SecessionService {
    private static final double CLUSTER_LINK_DISTANCE = 450.0;
    private static final int MAX_SHATTER_BREAKAWAYS = 3;

    public record SecessionOutcome(UUID parentKingdomId, List<Kingdom> createdKingdoms, boolean realmShattered) {}

    private SecessionService() {}

    public static void pruneClaims(KingdomSavedData kingdomData, FeudalSavedData feudalData, long currentDay) {
        if (kingdomData == null || feudalData == null)
            return;
        for (CrownClaim claim : feudalData.allClaims()) {
            Kingdom claimant = kingdomData.kingdom(claim.claimantKingdomId());
            Kingdom target = kingdomData.kingdom(claim.targetKingdomId());
            if (currentDay > claim.expiresDay() || claimant == null || claimant.fallen()
                    || target == null || target.fallen()) {
                feudalData.removeClaim(claim.claimantKingdomId(), claim.targetKingdomId());
            }
        }
    }

    public static boolean hasActiveClaim(FeudalSavedData feudalData, UUID claimantKingdomId, UUID targetKingdomId,
            long currentDay) {
        return feudalData != null && feudalData.activeClaim(claimantKingdomId, targetKingdomId, currentDay) != null;
    }

    public static List<SecessionOutcome> stepDay(ServerLevel level, KingdomSavedData kingdomData, long day) {
        if (level == null)
            return List.of();
        return stepDay(level, kingdomData, FeudalSavedData.get(level), day, FeudalConfig.current());
    }

    public static List<SecessionOutcome> stepDay(ServerLevel level, KingdomSavedData kingdomData,
            FeudalSavedData feudalData, long day, FeudalConfig.Settings cfg) {
        if (level == null || kingdomData == null || feudalData == null || cfg == null || !cfg.enabled())
            return List.of();
        pruneClaims(kingdomData, feudalData, day);

        List<SecessionOutcome> outcomes = new ArrayList<>();
        for (Kingdom kingdom : List.copyOf(kingdomData.kingdoms())) {
            if (kingdom.fallen() || !kingdom.active())
                continue;
            SecessionOutcome collapsed = checkAndCollapseEmpire(level, kingdomData, feudalData, kingdom, day, cfg);
            if (collapsed != null) {
                outcomes.add(collapsed);
                continue;
            }
            SecessionOutcome seceded = evaluateChainRebellion(
                    level, kingdomData, feudalData, kingdom, day, cfg);
            if (seceded != null)
                outcomes.add(seceded);
        }
        return List.copyOf(outcomes);
    }

    private static SecessionOutcome checkAndCollapseEmpire(ServerLevel level, KingdomSavedData kingdomData,
            FeudalSavedData feudalData, Kingdom kingdom, long day, FeudalConfig.Settings cfg) {
        Set<UUID> allMembers = kingdomData.members(kingdom.id());
        if (allMembers.size() < cfg.shatterMinVillages())
            return null;
        if (allMembers.stream().anyMatch(kingdomData::involves))
            return null;

        List<UUID> nonCapitals = new ArrayList<>();
        int recentDefeats = 0;
        int loyaltySum = 0;
        int unrestCount = 0;
        for (UUID v : allMembers) {
            if (v.equals(kingdom.capital()))
                continue;
            nonCapitals.add(v);
            VillageLoyaltyState state = LoyaltyService.effectiveState(kingdomData, feudalData, kingdom.id(), v, cfg);
            if (state.hasRecentRaidLoss(day, cfg.raidLossMemoryDays()))
                recentDefeats++;
            loyaltySum += state.loyalty();
            if (state.loyalty() < cfg.unrestThreshold())
                unrestCount++;
        }
        if (nonCapitals.isEmpty())
            return null;

        boolean bankrupt = LoyaltyService.isKingdomBankrupt(level, kingdomData, kingdom);
        boolean losingWar = kingdomData.activeWars(kingdom.id()).stream().anyMatch(w
                -> kingdomData.capitalOpen(w)
                        || (w.defenderKingdom().equals(kingdom.id()) && kingdomData.capitalHeld(w) >= 2));
        if (!bankrupt && !losingWar && recentDefeats < 2)
            return null;

        double avgLoyalty = (double) loyaltySum / nonCapitals.size();
        if (avgLoyalty > cfg.shatterLowLoyaltyAverage() || unrestCount * 2 < nonCapitals.size())
            return null;

        nonCapitals.sort(UUID::compareTo);
        int targetBlocs = Math.clamp(
                nonCapitals.size() >= 6 ? 3 : (nonCapitals.size() >= 2 ? 2 : 1), 1, MAX_SHATTER_BREAKAWAYS);

        Village capitalVillage = PoliticsService.village(level, kingdom.capital());
        ResourceLocation capitalCulture = capitalVillage == null ? null : capitalVillage.getCultureId();

        List<UUID> seeds = new ArrayList<>();
        Map<UUID, LinkedHashSet<UUID>> blocs = new LinkedHashMap<>();
        Set<UUID> assigned = new HashSet<>();
        Set<ResourceLocation> usedCultures = new HashSet<>();

        while (seeds.size() < targetBlocs) {
            UUID bestForeign = null;
            int bestForeignLevel = -1;
            double bestForeignDist = -1.0;
            for (UUID v : nonCapitals) {
                if (assigned.contains(v))
                    continue;
                Village vv = PoliticsService.village(level, v);
                ResourceLocation cul = vv == null ? null : vv.getCultureId();
                if (cul == null || Objects.equals(cul, capitalCulture) || usedCultures.contains(cul))
                    continue;
                int lvl = EconomyService.centerLevel(vv);
                double d = horizontalDistance(level, kingdom.capital(), v);
                if (lvl > bestForeignLevel || (lvl == bestForeignLevel && d > bestForeignDist)
                        || (lvl == bestForeignLevel && d == bestForeignDist && bestForeign != null
                                && v.compareTo(bestForeign) < 0)) {
                    bestForeign = v;
                    bestForeignLevel = lvl;
                    bestForeignDist = d;
                }
            }
            UUID chosen = bestForeign;
            if (chosen == null) {
                double bestMinDist = -1.0;
                for (UUID v : nonCapitals) {
                    if (assigned.contains(v))
                        continue;
                    double minDist = horizontalDistance(level, kingdom.capital(), v);
                    for (UUID s : seeds)
                        minDist = Math.min(minDist, horizontalDistance(level, s, v));
                    if (minDist > bestMinDist || (minDist == bestMinDist && chosen != null
                            && v.compareTo(chosen) < 0)) {
                        chosen = v;
                        bestMinDist = minDist;
                    }
                }
            }
            if (chosen == null)
                break;
            seeds.add(chosen);
            assigned.add(chosen);
            LinkedHashSet<UUID> bloc = new LinkedHashSet<>();
            bloc.add(chosen);
            blocs.put(chosen, bloc);
            Village cv = PoliticsService.village(level, chosen);
            if (cv != null && cv.getCultureId() != null)
                usedCultures.add(cv.getCultureId());
        }

        for (UUID v : nonCapitals) {
            if (assigned.contains(v))
                continue;
            Village vv = PoliticsService.village(level, v);
            UUID bestSeed = seeds.getFirst();
            double bestScore = Double.POSITIVE_INFINITY;
            for (UUID s : seeds) {
                Village sv = PoliticsService.village(level, s);
                boolean same = vv != null && sv != null && Objects.equals(vv.getCultureId(), sv.getCultureId());
                double score = horizontalDistance(level, v, s) * (same ? 0.65 : 1.0);
                if (score < bestScore || (score == bestScore && s.compareTo(bestSeed) < 0)) {
                    bestScore = score;
                    bestSeed = s;
                }
            }
            blocs.get(bestSeed).add(v);
            assigned.add(v);
        }

        Set<String> reservedNames = existingLowerNames(kingdomData);
        List<SecessionSpec> specs = new ArrayList<>();
        for (var entry : blocs.entrySet()) {
            Set<UUID> members = entry.getValue();
            if (members.isEmpty())
                continue;
            UUID cap = strongestVillage(level, members);
            String name = uniqueBreakawayName(level, kingdomData, reservedNames, cap);
            specs.add(new SecessionSpec(name, cap, members));
        }
        if (specs.isEmpty())
            return null;

        Ruler formerRuler = kingdomData.ruler(kingdom.id());
        List<Kingdom> created = kingdomData.dissolveCollapsedEmpire(kingdom.id(), specs);
        feudalData.removeVillageState(kingdom.capital());
        for (int i = 0; i < created.size(); i++) {
            Kingdom realm = created.get(i);
            SecessionSpec spec = specs.get(i);
            for (UUID v : spec.members()) {
                if (v.equals(realm.capital())) {
                    feudalData.removeVillageState(v);
                } else {
                    feudalData.putVillageState(new VillageLoyaltyState(
                            v, realm.id(), cfg.defaultLoyalty(), 0, -1L, -1L));
                }
            }
        }
        VassalService.reconcileVassals(level, kingdomData, feudalData, day, cfg);
        FeudalDiplomacyService.reconcileDiplomacy(kingdomData, feudalData, day);
        pruneClaims(kingdomData, feudalData, day);

        if (formerRuler != null) {
            ServerPlayer player = level.getServer().getPlayerList().getPlayer(formerRuler.player());
            if (player != null) {
                PublicText.send(player, Component.translatableWithFallback(
                                "millenairekingdoms.feudal.empire_collapsed",
                                "[Kingdoms] %s has collapsed completely! Your throne is lost, %s successor realms emerged, and the former capital is now independent.",
                                kingdom.name(), created.size())
                        .withStyle(ChatFormatting.DARK_RED));
            }
        }
        return new SecessionOutcome(kingdom.id(), created, true);
    }

    private static SecessionOutcome evaluateChainRebellion(ServerLevel level, KingdomSavedData kingdomData,
            FeudalSavedData feudalData, Kingdom kingdom, long day, FeudalConfig.Settings cfg) {
        boolean triggered = false;
        List<UUID> eligibleNonCapitals = new ArrayList<>();
        for (UUID v : kingdomData.members(kingdom.id())) {
            if (v.equals(kingdom.capital()) || kingdomData.involves(v))
                continue;
            VillageLoyaltyState st = LoyaltyService.effectiveState(kingdomData, feudalData, kingdom.id(), v, cfg);
            eligibleNonCapitals.add(v);
            if (st.loyalty() <= 0)
                triggered = true;
        }
        if (!triggered)
            return null;

        int chainThreshold = cfg.villageChainRebellionThreshold();
        List<UUID> rebels = new ArrayList<>();
        for (UUID v : eligibleNonCapitals) {
            VillageLoyaltyState st = LoyaltyService.effectiveState(kingdomData, feudalData, kingdom.id(), v, cfg);
            if (st.loyalty() < chainThreshold)
                rebels.add(v);
        }
        if (rebels.isEmpty())
            return null;

        rebels.sort(UUID::compareTo);
        Set<String> reservedNames = existingLowerNames(kingdomData);
        List<SecessionSpec> specs = new ArrayList<>();
        Set<UUID> visited = new HashSet<>();
        RoadSavedData roads = RoadConfig.current().enabled() ? RoadSavedData.get(level) : null;

        for (UUID start : rebels) {
            if (!visited.add(start))
                continue;
            Village startV = PoliticsService.village(level, start);
            ResourceLocation startCulture = startV == null ? null : startV.getCultureId();
            LinkedHashSet<UUID> cluster = new LinkedHashSet<>();
            Queue<UUID> queue = new ArrayDeque<>();
            queue.add(start);
            cluster.add(start);
            while (!queue.isEmpty()) {
                UUID cur = queue.poll();
                for (UUID other : rebels) {
                    if (visited.contains(other))
                        continue;
                    Village otherV = PoliticsService.village(level, other);
                    ResourceLocation otherCulture = otherV == null ? null : otherV.getCultureId();
                    if (!Objects.equals(startCulture, otherCulture))
                        continue;
                    boolean close = horizontalDistance(level, cur, other) <= CLUSTER_LINK_DISTANCE;
                    boolean linked = roads != null
                            && roads.areLinkedOnNetwork(kingdomData, kingdom.id(), cur, other);
                    if (close || linked) {
                        visited.add(other);
                        cluster.add(other);
                        queue.add(other);
                    }
                }
            }
            UUID cap = strongestVillage(level, cluster);
            String name = uniqueBreakawayName(level, kingdomData, reservedNames, cap);
            specs.add(new SecessionSpec(name, cap, cluster));
        }

        if (specs.isEmpty())
            return null;

        List<Kingdom> created = kingdomData.secede(kingdom.id(), specs);
        long claimExpires = day + Math.max(1, cfg.crownClaimDurationDays());
        for (int i = 0; i < created.size(); i++) {
            Kingdom realm = created.get(i);
            SecessionSpec spec = specs.get(i);
            for (UUID v : spec.members()) {
                if (v.equals(realm.capital())) {
                    feudalData.removeVillageState(v);
                } else {
                    feudalData.putVillageState(new VillageLoyaltyState(
                            v, realm.id(), cfg.defaultLoyalty(), 0, -1L, -1L));
                }
            }
            feudalData.putClaim(new CrownClaim(
                    kingdom.id(), realm.id(), realm.capital(), day, claimExpires, "REGIONAL_SECESSION"));
        }

        String names = String.join(", ", created.stream().map(Kingdom::name).toList());
        PoliticsService.notifyRuler(level, kingdom.id(),
                Component.translatableWithFallback("millenairekingdoms.feudal.secession",
                                "[Kingdoms] Secession! %s broke away from your kingdom; crown claims last until day %s.",
                                names, claimExpires)
                        .withStyle(ChatFormatting.RED));
        return new SecessionOutcome(kingdom.id(), created, false);
    }

    private static UUID strongestVillage(ServerLevel level, Set<UUID> villages) {
        return villages.stream()
                .sorted(Comparator.comparingInt((UUID v) -> EconomyService.centerLevel(PoliticsService.village(level, v)))
                        .reversed()
                        .thenComparing(UUID::compareTo))
                .findFirst()
                .orElseThrow();
    }

    private static Set<String> existingLowerNames(KingdomSavedData data) {
        Set<String> names = new HashSet<>();
        data.kingdoms().forEach(k -> names.add(k.name().toLowerCase(Locale.ROOT)));
        return names;
    }

    public static String uniqueBreakawayName(ServerLevel level, KingdomSavedData data, Set<String> reservedLowerNames,
            UUID capitalId) {
        Village village = PoliticsService.village(level, capitalId);
        VillageType type = village == null ? null : ModCultures.getVillageType(village.getVillageTypeId());
        String base;
        if (village != null && type != null) {
            base = NaturalCapitals.name(data, village, type);
        } else {
            String label = village == null ? capitalId.toString().substring(0, 8) : PoliticsService.name(village);
            base = "Kingdom of " + label;
        }
        if (base.length() > 64)
            base = base.substring(0, 64).strip();
        String candidate = base;
        for (int n = 2; !reservedLowerNames.add(candidate.toLowerCase(Locale.ROOT)); n++) {
            String suffix = " " + roman(n);
            int room = Math.max(1, 64 - suffix.length());
            String head = base.length() > room ? base.substring(0, room).strip() : base;
            candidate = head + suffix;
        }
        return candidate;
    }

    private static String roman(int n) {
        String[] table = {"", "I", "II", "III", "IV", "V", "VI", "VII", "VIII", "IX", "X"};
        return n < table.length ? table[n] : Integer.toString(n);
    }

    private static double horizontalDistance(ServerLevel level, UUID a, UUID b) {
        Village va = PoliticsService.village(level, a);
        Village vb = PoliticsService.village(level, b);
        if (va == null || vb == null || va.getCenter() == null || vb.getCenter() == null)
            return 0.0;
        return Math.hypot((double) va.getCenter().getX() - vb.getCenter().getX(),
                (double) va.getCenter().getZ() - vb.getCenter().getZ());
    }
}
