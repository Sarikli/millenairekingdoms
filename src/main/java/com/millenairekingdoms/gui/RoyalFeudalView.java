package com.millenairekingdoms.gui;

import com.millenairekingdoms.economy.EconomyService;
import com.millenairekingdoms.feudal.AuthorityService;
import com.millenairekingdoms.feudal.FeudalConfig;
import com.millenairekingdoms.feudal.FeudalDiplomacyService;
import com.millenairekingdoms.feudal.FeudalSavedData;
import com.millenairekingdoms.feudal.FeudalSavedData.CrownClaim;
import com.millenairekingdoms.feudal.FeudalSavedData.DefensivePact;
import com.millenairekingdoms.feudal.FeudalSavedData.DiplomaticProposal;
import com.millenairekingdoms.feudal.FeudalSavedData.Fief;
import com.millenairekingdoms.feudal.FeudalSavedData.PeaceProposal;
import com.millenairekingdoms.feudal.FeudalSavedData.ReparationObligation;
import com.millenairekingdoms.feudal.FeudalSavedData.TributeShipment;
import com.millenairekingdoms.feudal.FeudalSavedData.VassalContract;
import com.millenairekingdoms.feudal.FeudalSavedData.VillageLoyaltyState;
import com.millenairekingdoms.feudal.LoyaltyService;
import com.millenairekingdoms.feudal.VassalService;
import com.millenairekingdoms.kingdom.KingdomSavedData;
import com.millenairekingdoms.kingdom.KingdomSavedData.Kingdom;
import com.millenairekingdoms.kingdom.KingdomSavedData.War;
import com.millenairekingdoms.politics.PoliticsService;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import org.millenaire.culture.ModCultures;
import org.millenaire.village.Village;

/**
 * Builds server-validated Feudalism and Diplomacy view state synced to
 * {@link com.millenairekingdoms.client.KingdomScreen}. Never forces chunks or exposes private
 * treasury balances or rival diplomatic inboxes.
 */
public final class RoyalFeudalView {
    private RoyalFeudalView() {}

    public static CompoundTag build(ServerPlayer player, UUID kingdomId) {
        ServerLevel level = player.serverLevel();
        KingdomSavedData data = KingdomSavedData.get(level);
        FeudalConfig.Settings cfg = FeudalConfig.current();
        FeudalSavedData feudal = FeudalSavedData.get(level);

        CompoundTag out = new CompoundTag();
        out.putBoolean("enabled", cfg.enabled());
        Kingdom kingdom = kingdomId == null ? null : data.kingdom(kingdomId);
        UUID ruled = data.ruledBy(player.getUUID());
        boolean isRuler = kingdom != null && kingdomId.equals(ruled);
        boolean canDecide = isRuler && kingdom.active() && !kingdom.fallen()
                && data.mayDecide(kingdomId, player.getUUID())
                && PoliticsService.reputation(level, kingdom, player.getUUID()) >= PoliticsService.DECISION_REPUTATION;
        out.putBoolean("isRuler", isRuler);
        out.putBoolean("canDecide", canDecide);
        out.putInt("minSeatLevel", cfg.fiefMinSeatLevel());
        out.putInt("maxAttachDistance", cfg.fiefMaxAttachDistance());
        out.putInt("defaultTributePercent", cfg.vassalDefaultTributePercent());
        out.putInt("taxReliefDays", cfg.taxReliefDurationDays());

        if (!cfg.enabled() || kingdom == null || kingdom.fallen())
            return out;

        long day = Math.max(0L, data.day());
        long gross = EconomyService.grossDailyIncome(level, data, feudal, kingdomId);
        long tributeWithheld = VassalService.dailyTributeWithheld(data, feudal, kingdomId, gross);
        long afterTribute = Math.max(0L, gross - tributeWithheld);
        long obligationWithheld = FeudalDiplomacyService.dailyObligationWithheld(data, feudal, kingdomId, afterTribute);
        out.putLong("grossIncome", gross);
        out.putLong("tributeWithheld", tributeWithheld);
        out.putLong("obligationWithheld", obligationWithheld);
        out.putLong("crownOwed", feudal.crownOwed(kingdomId));

        buildVillages(level, data, feudal, kingdom, day, cfg, canDecide, out);
        buildFiefs(level, data, feudal, kingdom, day, cfg, out);
        buildBonds(data, feudal, kingdomId, day, canDecide, out);

        if (isRuler) {
            ListTag proposals = new ListTag();
            List<DiplomaticProposal> inbox = feudal.activeProposalsForRecipient(kingdomId, day).stream()
                    .sorted(Comparator.comparingLong(DiplomaticProposal::expiresDay)
                            .thenComparing(DiplomaticProposal::id))
                    .toList();
            for (DiplomaticProposal p : inbox) {
                CompoundTag pt = new CompoundTag();
                pt.putUUID("id", p.id());
                pt.putString("kind", p.kind().name());
                pt.putUUID("proposerId", p.proposerKingdomId());
                pt.putString("proposerName", kingdomName(data, p.proposerKingdomId()));
                pt.putInt("tributePercent", p.tributePercent());
                pt.putLong("expiresDay", p.expiresDay());
                proposals.add(pt);
            }
            out.put("proposals", proposals);
        }

        War activeWar = data.activeWar(kingdomId);
        if (activeWar != null) {
            out.put("peaceTable", buildPeaceTable(level, data, feudal, kingdomId, gross, activeWar, cfg));
        }
        return out;
    }

    private static void buildVillages(ServerLevel level, KingdomSavedData data, FeudalSavedData feudal,
            Kingdom kingdom, long day, FeudalConfig.Settings cfg, boolean canDecide, CompoundTag out) {
        UUID kingdomId = kingdom.id();
        List<Village> members = data.members(kingdomId).stream()
                .map(id -> PoliticsService.village(level, id))
                .filter(v -> v != null)
                .sorted(Comparator.comparing((Village v) -> !v.getId().uuid().equals(kingdom.capital()))
                        .thenComparing(PoliticsService::name))
                .toList();
        ListTag list = new ListTag();
        for (Village v : members) {
            UUID vId = v.getId().uuid();
            boolean isCap = vId.equals(kingdom.capital());
            int levelNum = EconomyService.centerLevel(v);
            AuthorityService.SeatContext ctx = AuthorityService.resolveSeat(level, data, feudal, kingdomId, vId);
            VillageLoyaltyState state = LoyaltyService.effectiveState(data, feudal, kingdomId, vId, cfg);
            LoyaltyService.LoyaltyBreakdown bd = LoyaltyService.breakdown(level, data, feudal, kingdomId, vId, day, cfg);
            Fief fief = isCap ? null : feudal.fiefGoverningVillage(kingdomId, vId);

            CompoundTag vt = new CompoundTag();
            vt.putUUID("id", vId);
            vt.putString("name", PoliticsService.name(v));
            vt.putBoolean("capital", isCap);
            vt.putInt("level", levelNum);
            vt.putInt("loyalty", bd.currentLoyalty());
            vt.putInt("delta", bd.netDailyDelta());
            vt.putInt("authorityPct", (int) Math.round(bd.authority() * 100.0));
            vt.putInt("integrationPct", (int) Math.round(bd.integrationRatio() * 100.0));
            vt.putInt("distance", (int) Math.round(ctx.horizontalDistance()));
            vt.putString("seatName", villageName(level, ctx.governingSeatId()));
            vt.putBoolean("governedByFief", ctx.governedByFiefSeat());
            vt.putBoolean("roadConnected", ctx.roadConnected());
            vt.putBoolean("sameCulture", ctx.sameCulture());
            vt.putBoolean("taxRelief", bd.taxReliefActive());
            vt.putLong("taxReliefUntil", state.taxReliefUntilDay());
            vt.putInt("taxReliefBonus", cfg.taxReliefDailyLoyaltyBonus());
            vt.putBoolean("unrest", bd.unrest());
            vt.putBoolean("criticalUnrest", bd.criticalUnrest());
            vt.putInt("roadBonus", bd.roadBonus());
            vt.putInt("peaceBonus", bd.peaceBonus());
            vt.putInt("distPenalty", bd.distancePenalty());
            vt.putInt("cultPenalty", bd.culturePenalty());
            if (fief != null) {
                vt.putUUID("fiefId", fief.id());
                vt.putString("fiefName", fief.name());
                vt.putBoolean("isFiefSeat", vId.equals(fief.seatVillageId()));
            }
            vt.putBoolean("canBeSeat", !isCap && fief == null && levelNum >= cfg.fiefMinSeatLevel());
            vt.putBoolean("canGrantRelief", canDecide && !isCap && !bd.taxReliefActive());
            list.add(vt);
        }
        out.put("villages", list);
    }

    private static void buildFiefs(ServerLevel level, KingdomSavedData data, FeudalSavedData feudal,
            Kingdom kingdom, long day, FeudalConfig.Settings cfg, CompoundTag out) {
        UUID kingdomId = kingdom.id();
        List<Fief> fiefs = feudal.fiefsForKingdom(kingdomId).stream()
                .sorted(Comparator.comparing(Fief::name).thenComparing(Fief::id))
                .toList();
        ListTag fiefList = new ListTag();
        for (Fief f : fiefs) {
            Village seat = PoliticsService.village(level, f.seatVillageId());
            CompoundTag ft = new CompoundTag();
            ft.putUUID("id", f.id());
            ft.putString("name", f.name());
            ft.putUUID("seatId", f.seatVillageId());
            ft.putString("seatName", seat == null ? villageName(level, f.seatVillageId()) : PoliticsService.name(seat));
            ft.putInt("seatLoyalty", LoyaltyService.effectiveState(data, feudal, kingdomId, f.seatVillageId(), cfg).loyalty());
            ft.putLong("localOwed", feudal.localOwed(f.seatVillageId()));

            ListTag attached = new ListTag();
            List<UUID> sortedAttached = f.attachedVillages().stream()
                    .sorted(Comparator.comparing(id -> villageName(level, id)))
                    .toList();
            for (UUID avId : sortedAttached) {
                Village av = PoliticsService.village(level, avId);
                CompoundTag at = new CompoundTag();
                at.putUUID("id", avId);
                at.putString("name", av == null ? villageName(level, avId) : PoliticsService.name(av));
                at.putInt("loyalty", LoyaltyService.effectiveState(data, feudal, kingdomId, avId, cfg).loyalty());
                at.putInt("distance", horizontalDistance(seat, av));
                attached.add(at);
            }
            ft.put("attached", attached);
            ft.putInt("attachedCount", attached.size());

            ListTag attachable = new ListTag();
            if (seat != null && seat.getCenter() != null) {
                List<Village> candidates = data.members(kingdomId).stream()
                        .filter(id -> !id.equals(kingdom.capital()) && feudal.fiefGoverningVillage(kingdomId, id) == null)
                        .map(id -> PoliticsService.village(level, id))
                        .filter(RoyalFeudalView::isPoliticalVillage)
                        .filter(v -> horizontalDistance(seat, v) <= cfg.fiefMaxAttachDistance())
                        .sorted(Comparator.comparing(PoliticsService::name))
                        .toList();
                for (Village cand : candidates) {
                    CompoundTag ct = new CompoundTag();
                    ct.putUUID("id", cand.getId().uuid());
                    ct.putString("name", PoliticsService.name(cand));
                    ct.putInt("distance", horizontalDistance(seat, cand));
                    attachable.add(ct);
                }
            }
            ft.put("attachable", attachable);
            fiefList.add(ft);
        }
        out.put("fiefs", fiefList);
    }

    private static void buildBonds(KingdomSavedData data, FeudalSavedData feudal, UUID kingdomId, long day,
            boolean canDecide, CompoundTag out) {
        VassalContract contract = VassalService.activeContract(data, feudal, kingdomId);
        if (contract != null) {
            CompoundTag suz = new CompoundTag();
            suz.putUUID("id", contract.suzerainKingdomId());
            suz.putString("name", kingdomName(data, contract.suzerainKingdomId()));
            suz.putInt("tributePercent", contract.tributePercent());
            suz.putLong("startDay", contract.startDay());
            suz.putLong("accrued", feudal.tributeAccrued(kingdomId));
            boolean canInd = canDecide
                    && data.activeWar(kingdomId) == null
                    && data.truceUntil(kingdomId, contract.suzerainKingdomId()) <= day;
            suz.putBoolean("canDeclareIndependence", canInd);
            TributeShipment transit = feudal.activeTributeForVassal(kingdomId);
            if (transit != null) {
                suz.putLong("transitAmount", transit.amountDeniers());
            }
            out.put("suzerain", suz);
        }

        ListTag vassals = new ListTag();
        for (VassalContract vc : feudal.vassalsOf(kingdomId)) {
            if (VassalService.activeContract(data, feudal, vc.vassalKingdomId()) == null)
                continue;
            CompoundTag vt = new CompoundTag();
            vt.putUUID("id", vc.vassalKingdomId());
            vt.putString("name", kingdomName(data, vc.vassalKingdomId()));
            vt.putInt("tributePercent", vc.tributePercent());
            vt.putLong("startDay", vc.startDay());
            vassals.add(vt);
        }
        out.put("vassals", vassals);

        ListTag pacts = new ListTag();
        for (DefensivePact dp : feudal.activePactsOf(kingdomId, day)) {
            UUID allyId = dp.kingdoms().low().equals(kingdomId) ? dp.kingdoms().high() : dp.kingdoms().low();
            CompoundTag pt = new CompoundTag();
            pt.putUUID("allyId", allyId);
            pt.putString("allyName", kingdomName(data, allyId));
            pt.putLong("expiresDay", dp.expiresDay());
            pacts.add(pt);
        }
        out.put("pacts", pacts);

        ListTag claims = new ListTag();
        for (CrownClaim cc : feudal.activeClaimsOf(kingdomId, day)) {
            CompoundTag ct = new CompoundTag();
            ct.putUUID("claimantId", cc.claimantKingdomId());
            ct.putString("claimantName", kingdomName(data, cc.claimantKingdomId()));
            ct.putUUID("targetId", cc.targetKingdomId());
            ct.putString("targetName", kingdomName(data, cc.targetKingdomId()));
            ct.putBoolean("outgoing", kingdomId.equals(cc.claimantKingdomId()));
            ct.putLong("expiresDay", cc.expiresDay());
            ct.putString("reason", cc.reason());
            claims.add(ct);
        }
        out.put("claims", claims);

        ReparationObligation rep = feudal.reparation(kingdomId);
        if (rep != null && rep.remainingDeniers() > 0L) {
            CompoundTag rt = new CompoundTag();
            rt.putUUID("beneficiaryId", rep.beneficiaryKingdomId());
            rt.putString("beneficiaryName", kingdomName(data, rep.beneficiaryKingdomId()));
            rt.putLong("remaining", rep.remainingDeniers());
            out.put("reparation", rt);
        }
    }

    private static CompoundTag buildPeaceTable(ServerLevel level, KingdomSavedData data, FeudalSavedData feudal,
            UUID kingdomId, long ourGross, War war, FeudalConfig.Settings cfg) {
        UUID opponentId = war.attackerKingdom().equals(kingdomId) ? war.defenderKingdom() : war.attackerKingdom();
        long theirGross = EconomyService.grossDailyIncome(level, data, feudal, opponentId);

        CompoundTag pt = new CompoundTag();
        pt.putUUID("warId", war.id());
        pt.putBoolean("independenceWar", feudal.isIndependenceWar(war.id()));
        pt.putUUID("opponentId", opponentId);
        pt.putString("opponentName", kingdomName(data, opponentId));
        pt.putLong("ourReparationHint", 10L * Math.max(4L, ourGross));
        pt.putLong("theirReparationHint", 10L * Math.max(4L, theirGross));
        pt.put("ourCedableVillages", cedableVillages(level, data, kingdomId));
        pt.put("theirCedableVillages", cedableVillages(level, data, opponentId));
        pt.putBoolean("canDemandVassal",
                VassalService.activeContract(data, feudal, kingdomId) == null
                        && feudal.vassalsOf(opponentId).isEmpty()
                        && feudal.vassalsOf(kingdomId).size() < cfg.maxVassalsPerSuzerain());
        pt.putBoolean("canSubmitAsVassal",
                VassalService.activeContract(data, feudal, opponentId) == null
                        && feudal.vassalsOf(kingdomId).isEmpty()
                        && feudal.vassalsOf(opponentId).size() < cfg.maxVassalsPerSuzerain());

        PeaceProposal pending = feudal.peaceProposal(war.id());
        if (pending != null) {
            CompoundTag pTag = new CompoundTag();
            pTag.putUUID("proposerId", pending.proposerKingdomId());
            pTag.putString("proposerName", kingdomName(data, pending.proposerKingdomId()));
            pTag.putBoolean("fromOpponent", !pending.proposerKingdomId().equals(kingdomId));
            pTag.putString("kind", pending.kind().name());
            if (pending.beneficiaryKingdomId() != null) {
                pTag.putUUID("beneficiaryId", pending.beneficiaryKingdomId());
                pTag.putString("beneficiaryName", kingdomName(data, pending.beneficiaryKingdomId()));
            }
            pTag.putLong("reparations", pending.reparationsDeniers());
            if (pending.cededVillageId() != null) {
                pTag.putUUID("cededVillageId", pending.cededVillageId());
                pTag.putString("cededVillageName", villageName(level, pending.cededVillageId()));
            }
            pTag.putInt("tributePercent", pending.tributePercent());
            pt.put("pending", pTag);
        }
        return pt;
    }

    private static ListTag cedableVillages(ServerLevel level, KingdomSavedData data, UUID kingdomId) {
        ListTag out = new ListTag();
        Kingdom k = data.kingdom(kingdomId);
        if (k == null || k.fallen())
            return out;
        List<Village> eligible = data.members(kingdomId).stream()
                .filter(id -> !id.equals(k.capital()) && !data.involves(id))
                .map(id -> PoliticsService.village(level, id))
                .filter(v -> v != null)
                .sorted(Comparator.comparing(PoliticsService::name))
                .toList();
        for (Village v : eligible) {
            CompoundTag vt = new CompoundTag();
            vt.putUUID("id", v.getId().uuid());
            vt.putString("name", PoliticsService.name(v));
            out.add(vt);
        }
        return out;
    }

    private static boolean isPoliticalVillage(Village v) {
        if (v == null || v.getTownhall() == null)
            return false;
        var type = ModCultures.getVillageType(v.getVillageTypeId());
        return type != null && !type.loneBuilding();
    }

    private static int horizontalDistance(Village a, Village b) {
        if (a == null || b == null || a.getCenter() == null || b.getCenter() == null)
            return Integer.MAX_VALUE;
        return (int) Math.round(Math.hypot(
                (double) a.getCenter().getX() - b.getCenter().getX(),
                (double) a.getCenter().getZ() - b.getCenter().getZ()));
    }

    private static String kingdomName(KingdomSavedData data, UUID id) {
        if (id == null)
            return "?";
        Kingdom k = data.kingdom(id);
        return k == null ? id.toString().substring(0, 8) : k.name();
    }

    private static String villageName(ServerLevel level, UUID id) {
        if (id == null)
            return "?";
        Village v = PoliticsService.village(level, id);
        return v == null ? id.toString().substring(0, 8) : PoliticsService.name(v);
    }
}
