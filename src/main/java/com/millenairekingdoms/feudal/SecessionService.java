package com.millenairekingdoms.feudal;

import com.millenairekingdoms.capital.NaturalCapitals;
import com.millenairekingdoms.economy.EconomyService;
import com.millenairekingdoms.feudal.FeudalSavedData.CrownClaim;
import com.millenairekingdoms.feudal.FeudalSavedData.Fief;
import com.millenairekingdoms.feudal.FeudalSavedData.VillageLoyaltyState;
import com.millenairekingdoms.kingdom.KingdomSavedData;
import com.millenairekingdoms.kingdom.KingdomSavedData.Kingdom;
import com.millenairekingdoms.kingdom.KingdomSavedData.SecessionSpec;
import com.millenairekingdoms.kingdom.KingdomSavedData.War;
import com.millenairekingdoms.politics.PoliticsService;
import com.millenairekingdoms.roads.RoadConfig;
import com.millenairekingdoms.roads.RoadSavedData;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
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
import org.millenaire.culture.ModCultures;
import org.millenaire.culture.VillageType;
import org.millenaire.village.Village;

/**
 * Two-tier breakup mechanics:
 * Tier 1: instant zero-loyalty secession of a regional fief block or connected outer village cluster.
 * Tier 2: imperial realm shattering into 2 to 4 petty kingdoms under simultaneous bankruptcy, severe defeat,
 * and widespread low loyalty. Former suzerains retain 45-day historical crown claims over breakaway realms.
 */
public final class SecessionService {
    private static final double CLUSTER_LINK_DISTANCE = 450.0;
    private static final int MAX_SHATTER_BREAKAWAYS = 3;

    public record SecessionOutcome(UUID parentKingdomId, List<Kingdom> createdKingdoms, boolean realmShattered) {}

    private record PendingClaimMeta(String reason) {}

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
        FiefService.reconcileFiefs(kingdomData, feudalData);
        pruneClaims(kingdomData, feudalData, day);

        List<SecessionOutcome> outcomes = new ArrayList<>();
        for (Kingdom kingdom : List.copyOf(kingdomData.kingdoms())) {
            if (kingdom.fallen() || !kingdom.active())
                continue;
            SecessionOutcome shattered = checkAndShatterRealm(level, kingdomData, feudalData, kingdom, day, cfg);
            if (shattered != null) {
                outcomes.add(shattered);
                continue;
            }
            SecessionOutcome seceded = evaluateZeroLoyaltySecessions(
                    level, kingdomData, feudalData, kingdom, day, cfg);
            if (seceded != null)
                outcomes.add(seceded);
        }
        return List.copyOf(outcomes);
    }

    private static SecessionOutcome checkAndShatterRealm(ServerLevel level, KingdomSavedData kingdomData,
            FeudalSavedData feudalData, Kingdom kingdom, long day, FeudalConfig.Settings cfg) {
        Set<UUID> allMembers = kingdomData.members(kingdom.id());
        if (allMembers.size() < cfg.shatterMinVillages())
            return null;
        if (!LoyaltyService.isKingdomBankrupt(level, kingdomData, kingdom))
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

        War war = kingdomData.activeWar(kingdom.id());
        boolean losingWar = war != null
                && (kingdomData.capitalOpen(war)
                        || (war.defenderKingdom().equals(kingdom.id()) && kingdomData.capitalHeld(war) >= 2));
        if (!losingWar && recentDefeats < 2)
            return null;

        double avgLoyalty = (double) loyaltySum / nonCapitals.size();
        if (avgLoyalty > cfg.shatterLowLoyaltyAverage() || unrestCount * 2 < nonCapitals.size())
            return null;

        Village capitalVillage = PoliticsService.village(level, kingdom.capital());
        ResourceLocation capitalCulture = capitalVillage == null ? null : capitalVillage.getCultureId();

        Set<UUID> heartland = new LinkedHashSet<>();
        heartland.add(kingdom.capital());
        List<UUID> outer = new ArrayList<>();
        for (UUID v : nonCapitals) {
            if (kingdomData.involves(v)) {
                heartland.add(v);
                continue;
            }
            boolean inFief = feudalData.fiefGoverningVillage(kingdom.id(), v) != null;
            VillageLoyaltyState st = LoyaltyService.effectiveState(kingdomData, feudalData, kingdom.id(), v, cfg);
            Village vv = PoliticsService.village(level, v);
            boolean sameCulture = vv == null || capitalCulture == null || Objects.equals(vv.getCultureId(), capitalCulture);
            double dist = horizontalDistance(level, kingdom.capital(), v);
            if (!inFief && sameCulture && dist <= cfg.fullAuthorityDistance() && st.loyalty() >= cfg.unrestThreshold()) {
                heartland.add(v);
            } else {
                outer.add(v);
            }
        }
        if (outer.isEmpty())
            return null;

        outer.sort(UUID::compareTo);
        Set<UUID> outerSet = new HashSet<>(outer);
        int targetBlocs = Math.clamp(outer.size() >= 6 ? 3 : (outer.size() >= 2 ? 2 : 1), 1, MAX_SHATTER_BREAKAWAYS);

        List<UUID> seeds = new ArrayList<>();
        Map<UUID, LinkedHashSet<UUID>> blocs = new LinkedHashMap<>();
        Set<UUID> assigned = new HashSet<>();
        Map<UUID, UUID> fixedCapital = new HashMap<>();

        // 1. Existing fiefs in outer territory remain cohesive blocs anchored at their fief seats.
        List<Fief> outerFiefs = new ArrayList<>();
        for (Fief f : feudalData.fiefsForKingdom(kingdom.id())) {
            if (outerSet.contains(f.seatVillageId()))
                outerFiefs.add(f);
        }
        outerFiefs.sort(Comparator.comparingInt((Fief f) -> f.attachedVillages().size()).reversed()
                .thenComparing(Comparator.comparingDouble(
                        (Fief f) -> horizontalDistance(level, kingdom.capital(), f.seatVillageId())).reversed())
                .thenComparing(Fief::id));
        for (Fief f : outerFiefs) {
            if (seeds.size() >= MAX_SHATTER_BREAKAWAYS)
                break;
            UUID seed = f.seatVillageId();
            seeds.add(seed);
            fixedCapital.put(seed, seed);
            LinkedHashSet<UUID> bloc = new LinkedHashSet<>();
            bloc.add(seed);
            assigned.add(seed);
            for (UUID av : f.attachedVillages()) {
                if (outerSet.contains(av) && assigned.add(av))
                    bloc.add(av);
            }
            blocs.put(seed, bloc);
        }

        // 2. Pick additional seeds favoring distinct foreign cultures, then maximin distance from existing seeds.
        Set<ResourceLocation> usedCultures = new HashSet<>();
        for (UUID s : seeds) {
            Village sv = PoliticsService.village(level, s);
            if (sv != null && sv.getCultureId() != null)
                usedCultures.add(sv.getCultureId());
        }
        while (seeds.size() < targetBlocs) {
            UUID bestForeign = null;
            int bestForeignLevel = -1;
            double bestForeignDist = -1.0;
            for (UUID v : outer) {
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
                for (UUID v : outer) {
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

        // 3. Assign every remaining outer village to the nearest seed, favoring matching culture.
        for (UUID v : outer) {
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
        List<PendingClaimMeta> metas = new ArrayList<>();
        for (var entry : blocs.entrySet()) {
            Set<UUID> members = entry.getValue();
            if (members.isEmpty())
                continue;
            UUID cap = fixedCapital.getOrDefault(entry.getKey(), strongestVillage(level, members));
            String name = uniqueBreakawayName(level, kingdomData, reservedNames, cap);
            specs.add(new SecessionSpec(name, cap, members));
            metas.add(new PendingClaimMeta("REALM_SHATTERING"));
        }
        if (specs.isEmpty())
            return null;

        List<Kingdom> created = commitBreakaways(level, kingdomData, feudalData, kingdom, specs, metas, day, cfg, true);
        return new SecessionOutcome(kingdom.id(), created, true);
    }

    private static SecessionOutcome evaluateZeroLoyaltySecessions(ServerLevel level, KingdomSavedData kingdomData,
            FeudalSavedData feudalData, Kingdom kingdom, long day, FeudalConfig.Settings cfg) {
        Set<String> reservedNames = existingLowerNames(kingdomData);
        List<SecessionSpec> specs = new ArrayList<>();
        List<PendingClaimMeta> metas = new ArrayList<>();
        Set<UUID> claimedVillages = new HashSet<>();

        // A. Regional fief block secessions when the fief seat hits 0 loyalty.
        List<Fief> fiefs = new ArrayList<>(feudalData.fiefsForKingdom(kingdom.id()));
        fiefs.sort(Comparator.comparing(Fief::id));
        for (Fief f : fiefs) {
            VillageLoyaltyState seatState = LoyaltyService.effectiveState(
                    kingdomData, feudalData, kingdom.id(), f.seatVillageId(), cfg);
            if (seatState.loyalty() > 0)
                continue;
            LinkedHashSet<UUID> bloc = new LinkedHashSet<>();
            if (kingdom.id().equals(kingdomData.owner(f.seatVillageId()))
                    && !f.seatVillageId().equals(kingdom.capital())) {
                bloc.add(f.seatVillageId());
            }
            for (UUID av : f.attachedVillages()) {
                if (kingdom.id().equals(kingdomData.owner(av)) && !av.equals(kingdom.capital()))
                    bloc.add(av);
            }
            if (bloc.isEmpty() || bloc.stream().anyMatch(kingdomData::involves))
                continue;
            String name = uniqueBreakawayName(level, kingdomData, reservedNames, f.seatVillageId());
            specs.add(new SecessionSpec(name, f.seatVillageId(), bloc));
            metas.add(new PendingClaimMeta("FIEF_SECESSION"));
            claimedVillages.addAll(bloc);
        }

        // B. Non-fief zero-loyalty villages grouped into connected outer clusters (450m or road-linked).
        List<UUID> rebels = new ArrayList<>();
        for (UUID v : kingdomData.members(kingdom.id())) {
            if (v.equals(kingdom.capital()) || claimedVillages.contains(v) || kingdomData.involves(v))
                continue;
            VillageLoyaltyState st = LoyaltyService.effectiveState(kingdomData, feudalData, kingdom.id(), v, cfg);
            if (st.loyalty() <= 0)
                rebels.add(v);
        }
        rebels.sort(UUID::compareTo);
        Set<UUID> visited = new HashSet<>();
        RoadSavedData roads = RoadConfig.current().enabled() ? RoadSavedData.get(level) : null;
        for (UUID start : rebels) {
            if (!visited.add(start))
                continue;
            LinkedHashSet<UUID> cluster = new LinkedHashSet<>();
            Queue<UUID> queue = new ArrayDeque<>();
            queue.add(start);
            cluster.add(start);
            while (!queue.isEmpty()) {
                UUID cur = queue.poll();
                for (UUID other : rebels) {
                    if (visited.contains(other))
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
            metas.add(new PendingClaimMeta("REGIONAL_SECESSION"));
        }

        if (specs.isEmpty())
            return null;
        List<Kingdom> created = commitBreakaways(
                level, kingdomData, feudalData, kingdom, specs, metas, day, cfg, false);
        return new SecessionOutcome(kingdom.id(), created, false);
    }

    private static List<Kingdom> commitBreakaways(ServerLevel level, KingdomSavedData kingdomData,
            FeudalSavedData feudalData, Kingdom parent, List<SecessionSpec> specs, List<PendingClaimMeta> metas,
            long day, FeudalConfig.Settings cfg, boolean shattered) {
        List<Kingdom> created = kingdomData.secede(parent.id(), specs);
        FiefService.reconcileFiefs(kingdomData, feudalData);

        long claimExpires = day + Math.max(1, cfg.crownClaimDurationDays());
        for (int i = 0; i < created.size(); i++) {
            Kingdom realm = created.get(i);
            SecessionSpec spec = specs.get(i);
            PendingClaimMeta meta = metas.get(i);
            for (UUID v : spec.members()) {
                if (v.equals(realm.capital())) {
                    feudalData.removeVillageState(v);
                } else {
                    feudalData.putVillageState(new VillageLoyaltyState(
                            v, realm.id(), cfg.defaultLoyalty(), 0, -1L, -1L, null));
                }
            }
            feudalData.putClaim(new CrownClaim(
                    parent.id(), realm.id(), realm.capital(), day, claimExpires, meta.reason()));
        }

        if (shattered) {
            PoliticsService.notifyRuler(level, parent.id(),
                    Component.translatableWithFallback("millenairekingdoms.feudal.realm_shattered",
                            "[Kingdoms] Your realm has shattered! %s breakaway kingdoms emerged; crown claims last until day %s.",
                            created.size(), claimExpires).withStyle(ChatFormatting.DARK_RED));
        } else {
            String names = String.join(", ", created.stream().map(Kingdom::name).toList());
            PoliticsService.notifyRuler(level, parent.id(),
                    Component.translatableWithFallback("millenairekingdoms.feudal.secession",
                            "[Kingdoms] Secession! %s broke away from your kingdom; crown claims last until day %s.",
                            names, claimExpires).withStyle(ChatFormatting.RED));
        }
        return created;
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
