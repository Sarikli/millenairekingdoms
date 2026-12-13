package com.millenairekingdoms.feudal;

import com.millenairekingdoms.feudal.FeudalSavedData.Fief;
import com.millenairekingdoms.feudal.FeudalSavedData.VillageLoyaltyState;
import com.millenairekingdoms.kingdom.KingdomSavedData;
import com.millenairekingdoms.kingdom.KingdomSavedData.Kingdom;
import com.millenairekingdoms.politics.PoliticsService;
import com.millenairekingdoms.roads.RoadConfig;
import com.millenairekingdoms.roads.RoadSavedData;
import java.util.Objects;
import java.util.UUID;
import net.minecraft.server.level.ServerLevel;
import org.millenaire.village.Village;

/**
 * Pure chunk-free administrative authority and tax efficiency calculations based on real horizontal distance from
 * the village's governing seat (Kingdom Capital or assigned Fief Seat) and Royal Road connectivity.
 */
public final class AuthorityService {
    public record SeatContext(UUID governingSeatId, boolean governedByFiefSeat, UUID fiefId,
            double horizontalDistance, boolean roadConnected, boolean sameCulture) {}

    private AuthorityService() {}

    public static SeatContext resolveSeat(ServerLevel level, KingdomSavedData kingdomData, FeudalSavedData feudalData,
            UUID kingdomId, UUID villageId) {
        if (kingdomData == null || kingdomId == null || villageId == null)
            return new SeatContext(villageId, false, null, 0.0, false, true);
        Kingdom kingdom = kingdomData.kingdom(kingdomId);
        if (kingdom == null || kingdom.fallen())
            return new SeatContext(villageId, false, null, 0.0, false, true);

        UUID governingSeatId = kingdom.capital();
        boolean governedByFiefSeat = false;
        UUID fiefId = null;
        if (feudalData != null && !villageId.equals(kingdom.capital())) {
            Fief fief = feudalData.fiefGoverningVillage(kingdomId, villageId);
            if (fief != null) {
                fiefId = fief.id();
                if (!villageId.equals(fief.seatVillageId()) && fief.attachedVillages().contains(villageId)
                        && kingdomId.equals(kingdomData.owner(fief.seatVillageId()))) {
                    governingSeatId = fief.seatVillageId();
                    governedByFiefSeat = true;
                }
            }
        }

        if (villageId.equals(governingSeatId))
            return new SeatContext(governingSeatId, governedByFiefSeat, fiefId, 0.0, true, true);

        Village member = PoliticsService.village(level, villageId);
        Village seat = PoliticsService.village(level, governingSeatId);
        double horizontalDistance = (member == null || seat == null || member.getCenter() == null
                || seat.getCenter() == null)
                ? 0.0
                : Math.hypot((double) member.getCenter().getX() - seat.getCenter().getX(),
                        (double) member.getCenter().getZ() - seat.getCenter().getZ());
        boolean roadConnected = RoadConfig.current().enabled()
                && RoadSavedData.get(level).areLinkedOnNetwork(kingdomData, kingdomId, governingSeatId, villageId);
        boolean sameCulture = member == null || seat == null
                || Objects.equals(member.getCultureId(), seat.getCultureId());
        return new SeatContext(governingSeatId, governedByFiefSeat, fiefId, horizontalDistance, roadConnected,
                sameCulture);
    }

    public static double authority(SeatContext ctx, FeudalConfig.Settings cfg) {
        if (cfg == null || !cfg.enabled() || ctx == null || ctx.horizontalDistance() <= 0.0)
            return 1.0;
        double fullDist = ctx.roadConnected() ? cfg.roadFullAuthorityDistance() : cfg.fullAuthorityDistance();
        double base;
        if (ctx.horizontalDistance() <= fullDist) {
            base = 1.0;
        } else {
            double progress = (ctx.horizontalDistance() - fullDist) / Math.max(1.0, cfg.authorityFalloffDistance());
            base = Math.max(cfg.minDistanceAuthority(), 1.0 - progress * (1.0 - cfg.minDistanceAuthority()));
        }
        if (ctx.roadConnected())
            base = Math.min(1.0, base + cfg.roadAuthorityBonus());
        return Math.clamp(base, 0.0, 1.0);
    }

    public static double authority(ServerLevel level, KingdomSavedData kingdomData, FeudalSavedData feudalData,
            UUID kingdomId, UUID villageId, FeudalConfig.Settings cfg) {
        if (cfg == null || !cfg.enabled())
            return 1.0;
        return authority(resolveSeat(level, kingdomData, feudalData, kingdomId, villageId), cfg);
    }

    public static double taxEfficiency(ServerLevel level, KingdomSavedData kingdomData, FeudalSavedData feudalData,
            UUID kingdomId, UUID villageId, long currentDay, FeudalConfig.Settings cfg) {
        if (cfg == null || !cfg.enabled())
            return 1.0;
        Kingdom kingdom = kingdomData == null || kingdomId == null ? null : kingdomData.kingdom(kingdomId);
        if (kingdom == null || kingdom.fallen() || villageId == null)
            return 0.0;
        if (villageId.equals(kingdom.capital()))
            return 1.0;
        VillageLoyaltyState state = LoyaltyService.effectiveState(kingdomData, feudalData, kingdomId, villageId, cfg);
        if (state.isTaxReliefActive(currentDay))
            return 0.0;
        double eff = authority(level, kingdomData, feudalData, kingdomId, villageId, cfg);
        if (state.loyalty() < cfg.criticalUnrestThreshold())
            eff *= 0.25;
        else if (state.loyalty() < cfg.unrestThreshold())
            eff *= 0.50;
        return Math.clamp(eff, 0.0, 1.0);
    }
}
