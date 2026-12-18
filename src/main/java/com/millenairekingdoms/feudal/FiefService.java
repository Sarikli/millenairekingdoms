package com.millenairekingdoms.feudal;

import com.millenairekingdoms.economy.EconomyService;
import com.millenairekingdoms.feudal.FeudalSavedData.Fief;
import com.millenairekingdoms.feudal.FeudalSavedData.VillageLoyaltyState;
import com.millenairekingdoms.kingdom.KingdomSavedData;
import com.millenairekingdoms.kingdom.KingdomSavedData.Kingdom;
import com.millenairekingdoms.politics.PoliticsService;
import com.millenairekingdoms.roads.RoadConfig;
import com.millenairekingdoms.roads.RoadSavedData;
import com.millenairekingdoms.util.KingdomException;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.UUID;
import net.minecraft.server.level.ServerLevel;
import org.millenaire.building.BuildingInstance;
import org.millenaire.building.BuildingInventory;
import org.millenaire.culture.ModCultures;
import org.millenaire.village.Village;

/**
 * Internal regional fiefs (march lordships): distant member villages attached to a developed fief seat compute
 * administrative distance and culture against the seat instead of the capital, retain 50% of daily tax locally in
 * the seat's town hall chest, and secede together as a single block if the seat's loyalty drops to 0.
 */
public final class FiefService {
    private FiefService() {}

    public static Fief createFief(ServerLevel level, KingdomSavedData kingdomData, FeudalSavedData feudalData,
            UUID kingdomId, UUID seatVillageId, String customName, Collection<UUID> initialAttached,
            FeudalConfig.Settings cfg) {
        FeudalConfig.Settings settings = cfg == null ? FeudalConfig.current() : cfg;
        KingdomException.check(settings.enabled(), "millenairekingdoms.feudal.disabled",
                "Feudal mechanics are currently disabled.");
        Kingdom kingdom = validateLivingKingdom(kingdomData, kingdomId);
        KingdomException.check(seatVillageId != null && kingdomId.equals(kingdomData.owner(seatVillageId))
                        && !seatVillageId.equals(kingdom.capital()),
                "millenairekingdoms.feudal.fief_seat_invalid",
                "A fief seat must be a non-capital member village of this kingdom.");
        KingdomException.check(feudalData.fiefGoverningVillage(kingdomId, seatVillageId) == null,
                "millenairekingdoms.feudal.fief_already_assigned",
                "This village already belongs to a regional fief.");

        Village seat = PoliticsService.village(level, seatVillageId);
        KingdomException.check(isPoliticalVillage(seat), "millenairekingdoms.feudal.fief_seat_invalid",
                "A fief seat must be a political village with a town hall.");
        int seatLevel = EconomyService.centerLevel(seat);
        KingdomException.check(seatLevel >= settings.fiefMinSeatLevel(),
                "millenairekingdoms.feudal.fief_seat_level",
                "A fief seat requires town hall level %s (current level %s).",
                settings.fiefMinSeatLevel(), seatLevel);

        LinkedHashSet<UUID> attached = new LinkedHashSet<>();
        if (initialAttached != null) {
            for (UUID vId : initialAttached) {
                validateAttachable(level, kingdomData, feudalData, kingdom, seat, vId, settings);
                attached.add(vId);
            }
        }

        String name = resolveFiefName(customName, seat);
        long day = Math.max(0L, kingdomData.day());
        Fief fief = new Fief(UUID.randomUUID(), kingdomId, seatVillageId, name, attached, day);
        feudalData.putFief(fief);

        assignVillageFief(kingdomData, feudalData, kingdomId, seatVillageId, fief.id(), settings);
        for (UUID vId : attached) {
            assignVillageFief(kingdomData, feudalData, kingdomId, vId, fief.id(), settings);
        }
        return fief;
    }

    public static Fief attachVillage(ServerLevel level, KingdomSavedData kingdomData, FeudalSavedData feudalData,
            UUID kingdomId, UUID fiefId, UUID villageId, FeudalConfig.Settings cfg) {
        FeudalConfig.Settings settings = cfg == null ? FeudalConfig.current() : cfg;
        KingdomException.check(settings.enabled(), "millenairekingdoms.feudal.disabled",
                "Feudal mechanics are currently disabled.");
        Kingdom kingdom = validateLivingKingdom(kingdomData, kingdomId);
        Fief fief = requireFief(feudalData, kingdomId, fiefId);
        Village seat = PoliticsService.village(level, fief.seatVillageId());
        KingdomException.check(isPoliticalVillage(seat), "millenairekingdoms.feudal.fief_seat_invalid",
                "The fief seat is no longer a valid political village.");
        validateAttachable(level, kingdomData, feudalData, kingdom, seat, villageId, settings);

        LinkedHashSet<UUID> next = new LinkedHashSet<>(fief.attachedVillages());
        next.add(villageId);
        Fief updated = new Fief(fief.id(), fief.kingdomId(), fief.seatVillageId(), fief.name(), next, fief.createdDay());
        feudalData.putFief(updated);
        assignVillageFief(kingdomData, feudalData, kingdomId, villageId, fief.id(), settings);
        return updated;
    }

    public static Fief detachVillage(ServerLevel level, KingdomSavedData kingdomData, FeudalSavedData feudalData,
            UUID kingdomId, UUID fiefId, UUID villageId, FeudalConfig.Settings cfg) {
        FeudalConfig.Settings settings = cfg == null ? FeudalConfig.current() : cfg;
        validateLivingKingdom(kingdomData, kingdomId);
        Fief fief = requireFief(feudalData, kingdomId, fiefId);
        KingdomException.check(villageId != null && fief.attachedVillages().contains(villageId),
                "millenairekingdoms.feudal.fief_detach_invalid",
                "This village is not attached to the selected fief.");

        LinkedHashSet<UUID> next = new LinkedHashSet<>(fief.attachedVillages());
        next.remove(villageId);
        Fief updated = new Fief(fief.id(), fief.kingdomId(), fief.seatVillageId(), fief.name(), next, fief.createdDay());
        feudalData.putFief(updated);
        penalizeAndClearFief(kingdomData, feudalData, kingdomId, villageId, settings.fiefRevokeLoyaltyPenalty() / 2,
                settings);
        return updated;
    }

    public static void revokeFief(ServerLevel level, KingdomSavedData kingdomData, FeudalSavedData feudalData,
            UUID kingdomId, UUID fiefId, FeudalConfig.Settings cfg) {
        FeudalConfig.Settings settings = cfg == null ? FeudalConfig.current() : cfg;
        validateLivingKingdom(kingdomData, kingdomId);
        Fief fief = requireFief(feudalData, kingdomId, fiefId);
        feudalData.removeFief(fiefId);
        penalizeAndClearFief(kingdomData, feudalData, kingdomId, fief.seatVillageId(),
                settings.fiefRevokeLoyaltyPenalty(), settings);
        for (UUID attached : fief.attachedVillages()) {
            penalizeAndClearFief(kingdomData, feudalData, kingdomId, attached,
                    settings.fiefRevokeLoyaltyPenalty() / 2, settings);
        }
    }

    public static void reconcileFiefs(KingdomSavedData kingdomData, FeudalSavedData feudalData) {
        if (kingdomData == null || feudalData == null)
            return;
        for (Fief f : feudalData.allFiefs()) {
            Kingdom k = kingdomData.kingdom(f.kingdomId());
            boolean invalidSeat = k == null || k.fallen()
                    || !f.kingdomId().equals(kingdomData.owner(f.seatVillageId()))
                    || f.seatVillageId().equals(k.capital());
            if (invalidSeat) {
                feudalData.removeFief(f.id());
                clearFiefReference(feudalData, f.id(), f.seatVillageId());
                for (UUID av : f.attachedVillages())
                    clearFiefReference(feudalData, f.id(), av);
                continue;
            }
            LinkedHashSet<UUID> validAttached = new LinkedHashSet<>();
            boolean changed = false;
            for (UUID av : f.attachedVillages()) {
                if (f.kingdomId().equals(kingdomData.owner(av)) && !av.equals(k.capital())
                        && !av.equals(f.seatVillageId())) {
                    validAttached.add(av);
                } else {
                    clearFiefReference(feudalData, f.id(), av);
                    changed = true;
                }
            }
            if (changed) {
                feudalData.putFief(new Fief(f.id(), f.kingdomId(), f.seatVillageId(), f.name(), validAttached,
                        f.createdDay()));
            }
        }
    }

    public static long grossMemberIncome(ServerLevel level, KingdomSavedData data, Kingdom kingdom, UUID member,
            Set<UUID> connected, RoadConfig.Settings roadCfg, FeudalSavedData feudalData,
            FeudalConfig.Settings feudalCfg) {
        long raw = (long) EconomyService.centerLevel(PoliticsService.village(level, member))
                * EconomyService.DENIERS_PER_LEVEL
                + (connected.contains(member) ? roadCfg.connectedVillageDailyBonus() : 0L);
        if (feudalCfg == null || !feudalCfg.enabled() || kingdom == null || member.equals(kingdom.capital()))
            return raw;
        double eff = AuthorityService.taxEfficiency(
                level, data, feudalData, kingdom.id(), member, Math.max(0L, data.day()), feudalCfg);
        return Math.round(raw * eff);
    }

    public static long crownShare(long gross, boolean inFief, FeudalConfig.Settings cfg) {
        if (!inFief || cfg == null || gross <= 0L)
            return Math.max(0L, gross);
        int pct = Math.clamp(cfg.fiefCrownTaxPercent(), 0, 100);
        return (gross * pct) / 100L;
    }

    public static long localFiefShare(long gross, boolean inFief, FeudalConfig.Settings cfg) {
        if (!inFief || cfg == null || gross <= 0L)
            return 0L;
        return Math.max(0L, gross - crownShare(gross, true, cfg));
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
        if (day <= feudalData.lastFiefTaxDay())
            return false;

        reconcileFiefs(kingdomData, feudalData);
        RoadConfig.Settings roadCfg = RoadConfig.current();
        for (Kingdom kingdom : kingdomData.kingdoms()) {
            if (kingdom.fallen() || !kingdom.active())
                continue;
            Set<UUID> connected = roadCfg.enabled()
                    ? RoadSavedData.get(level).connectedToCapital(kingdomData, kingdom.id())
                    : Set.of();
            for (Fief fief : feudalData.fiefsForKingdom(kingdom.id())) {
                long localTotal = 0L;
                if (kingdom.id().equals(kingdomData.owner(fief.seatVillageId()))) {
                    long grossSeat = grossMemberIncome(
                            level, kingdomData, kingdom, fief.seatVillageId(), connected, roadCfg, feudalData, cfg);
                    localTotal += localFiefShare(grossSeat, true, cfg);
                }
                for (UUID av : fief.attachedVillages()) {
                    if (!kingdom.id().equals(kingdomData.owner(av)))
                        continue;
                    long grossAv = grossMemberIncome(
                            level, kingdomData, kingdom, av, connected, roadCfg, feudalData, cfg);
                    localTotal += localFiefShare(grossAv, true, cfg);
                }
                if (localTotal > 0L) {
                    feudalData.addLocalOwed(fief.seatVillageId(), localTotal);
                }
            }
        }
        feudalData.setLastFiefTaxDay(day);
        deliverAll(level, feudalData);
        return true;
    }

    public static void deliverAll(ServerLevel level, FeudalSavedData feudalData) {
        if (level == null || feudalData == null)
            return;
        for (UUID villageId : feudalData.localOwed().keySet()) {
            deliverToVillage(level, feudalData, villageId);
        }
    }

    public static long deliverToVillage(ServerLevel level, FeudalSavedData feudalData, UUID villageId) {
        if (level == null || feudalData == null || villageId == null)
            return 0L;
        long owed = feudalData.localOwed(villageId);
        if (owed <= 0L)
            return 0L;
        Village village = PoliticsService.village(level, villageId);
        BuildingInstance townhall = village == null ? null : village.getTownhall();
        BuildingInventory storage = townhall == null ? null : townhall.getInventory();
        if (storage == null)
            return 0L;
        long delivered = EconomyService.deliverCoinsToStorage(level, storage, owed);
        if (delivered <= 0L)
            return 0L;
        feudalData.consumeLocalOwed(villageId, delivered);
        return delivered;
    }

    private static Kingdom validateLivingKingdom(KingdomSavedData kingdomData, UUID kingdomId) {
        Kingdom kingdom = kingdomData == null || kingdomId == null ? null : kingdomData.kingdom(kingdomId);
        KingdomException.check(kingdom != null && kingdom.active() && !kingdom.fallen(),
                "millenairekingdoms.feudal.invalid_kingdom",
                "This kingdom is not active.");
        return kingdom;
    }

    private static Fief requireFief(FeudalSavedData feudalData, UUID kingdomId, UUID fiefId) {
        Fief fief = feudalData == null || fiefId == null ? null : feudalData.fief(fiefId);
        KingdomException.check(fief != null && kingdomId.equals(fief.kingdomId()),
                "millenairekingdoms.feudal.fief_missing",
                "The selected regional fief does not belong to this kingdom.");
        return fief;
    }

    private static void validateAttachable(ServerLevel level, KingdomSavedData kingdomData,
            FeudalSavedData feudalData, Kingdom kingdom, Village seat, UUID villageId, FeudalConfig.Settings cfg) {
        UUID seatId = seat.getId().uuid();
        KingdomException.check(villageId != null && !villageId.equals(seatId)
                        && !villageId.equals(kingdom.capital())
                        && kingdom.id().equals(kingdomData.owner(villageId)),
                "millenairekingdoms.feudal.fief_attach_invalid",
                "Only a non-capital member village of this kingdom can be attached to a fief.");
        KingdomException.check(feudalData.fiefGoverningVillage(kingdom.id(), villageId) == null,
                "millenairekingdoms.feudal.fief_already_assigned",
                "This village already belongs to a regional fief.");
        Village v = PoliticsService.village(level, villageId);
        KingdomException.check(isPoliticalVillage(v),
                "millenairekingdoms.feudal.fief_attach_invalid",
                "Attached village must be a political village with a town hall.");
        double dist = Math.hypot((double) v.getCenter().getX() - seat.getCenter().getX(),
                (double) v.getCenter().getZ() - seat.getCenter().getZ());
        KingdomException.check(dist <= cfg.fiefMaxAttachDistance(),
                "millenairekingdoms.feudal.fief_too_far",
                "Village is too far from the fief seat (%s blocks; max %s).",
                Math.round(dist), cfg.fiefMaxAttachDistance());
    }

    private static boolean isPoliticalVillage(Village v) {
        if (v == null || v.getCenter() == null || v.getTownhall() == null)
            return false;
        var type = ModCultures.getVillageType(v.getVillageTypeId());
        return type != null && !type.loneBuilding();
    }

    private static String resolveFiefName(String customName, Village seat) {
        if (customName != null && !customName.isBlank()) {
            String trimmed = customName.strip();
            boolean valid = trimmed.length() <= 64 && trimmed.codePoints().noneMatch(Character::isISOControl);
            if (valid)
                return trimmed;
            throw new KingdomException("millenairekingdoms.feudal.fief_name_invalid",
                    "Fief name must contain 1-64 printable characters.");
        }
        String fallback = "March of " + PoliticsService.name(seat);
        return fallback.length() > 64 ? fallback.substring(0, 64).strip() : fallback;
    }

    private static void assignVillageFief(KingdomSavedData kingdomData, FeudalSavedData feudalData,
            UUID kingdomId, UUID villageId, UUID fiefId, FeudalConfig.Settings cfg) {
        VillageLoyaltyState cur = LoyaltyService.effectiveState(kingdomData, feudalData, kingdomId, villageId, cfg);
        feudalData.putVillageState(new VillageLoyaltyState(villageId, kingdomId, cur.loyalty(), cur.integrationDays(),
                cur.taxReliefUntilDay(), cur.lastRaidLossDay(), fiefId));
    }

    private static void penalizeAndClearFief(KingdomSavedData kingdomData, FeudalSavedData feudalData,
            UUID kingdomId, UUID villageId, int penalty, FeudalConfig.Settings cfg) {
        if (!kingdomId.equals(kingdomData.owner(villageId))) {
            clearFiefReference(feudalData, null, villageId);
            return;
        }
        VillageLoyaltyState cur = LoyaltyService.effectiveState(kingdomData, feudalData, kingdomId, villageId, cfg);
        int nextLoyalty = Math.clamp(cur.loyalty() - Math.max(0, penalty), 0, 100);
        feudalData.putVillageState(new VillageLoyaltyState(villageId, kingdomId, nextLoyalty, cur.integrationDays(),
                cur.taxReliefUntilDay(), cur.lastRaidLossDay(), null));
    }

    private static void clearFiefReference(FeudalSavedData feudalData, UUID fiefId, UUID villageId) {
        VillageLoyaltyState cur = feudalData.villageState(villageId);
        if (cur == null || cur.governingFiefId() == null)
            return;
        if (fiefId == null || fiefId.equals(cur.governingFiefId())) {
            feudalData.putVillageState(new VillageLoyaltyState(cur.villageId(), cur.ownerKingdomId(), cur.loyalty(),
                    cur.integrationDays(), cur.taxReliefUntilDay(), cur.lastRaidLossDay(), null));
        }
    }
}
