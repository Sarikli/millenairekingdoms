package com.millenairekingdoms.gui;

import com.millenairekingdoms.autonomy.RaidOrderService;
import com.millenairekingdoms.economy.EconomyService;
import com.millenairekingdoms.economy.TreasuryService;
import com.millenairekingdoms.kingdom.KingdomSavedData;
import com.millenairekingdoms.network.KingdomActionPayload;
import com.millenairekingdoms.politics.PoliticsService;
import com.millenairekingdoms.util.KingdomException;
import com.mojang.logging.LogUtils;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import org.slf4j.Logger;

/**
 * Server side of the kingdom screen. Each request is mapped to the same service a command uses, for the connection's
 * own ServerPlayer: the client never names who acts, and every rule (ruler, reputation, distance, war, readiness,
 * treasury) is checked again here, so a stale or forged screen grants nothing. Requests closer than MIN_TICKS apart are
 * ignored, and an answer (a fresh snapshot) is sent only to the requesting player.
 */
public final class KingdomActions {
    private static final Logger LOGGER = LogUtils.getLogger();
    public static final long MIN_TICKS = 4;
    public enum Action {
        REFRESH,
        VIEW,
        CLAIM,
        ABDICATE,
        DECLARE_WAR,
        REQUEST_WAR,
        REQUEST_ANNEX_WRIT,
        DELIVER_ANNEX_WRIT,
        CANCEL_ANNEX_WRIT,
        PEACE,
        JOIN,
        ACCEPT,
        REFUSE,
        FOUND,
        RAID,
        RAID_MODE,
        CANCEL_RAID,
        WITHDRAW,
        DEPOSIT,
        EMERGENCY_TAX,
        CONSTRUCTION_SELECT,
        CONSTRUCTION_ORDER,
        CONSTRUCTION_RESUME,
        CONSTRUCTION_CANCEL,
        SHIPMENT_SOURCE,
        SHIPMENT_TARGET,
        SHIPMENT_PRODUCT,
        SHIPMENT_QUANTITY,
        SHIPMENT_ORDER,
        SHIPMENT_RESUME,
        SHIPMENT_CANCEL,
        ROAD_BUILD,
        ROAD_CANCEL,
        ROAD_TOGGLE_MAINTENANCE,
        FEUDAL_TAX_RELIEF,
        FEUDAL_VASSAL_CREATE,
        FEUDAL_VASSAL_TRANSFER,
        FEUDAL_VASSAL_TRIBUTE,
        FEUDAL_VASSAL_RELEASE,
        FEUDAL_INDEPENDENCE_WAR,
        FEUDAL_PACT_PROPOSE,
        FEUDAL_PACT_BREAK,
        FEUDAL_OFFER_VASSALAGE,
        FEUDAL_REQUEST_PROTECTION,
        FEUDAL_PROPOSAL_ACCEPT,
        FEUDAL_PROPOSAL_REFUSE,
        FEUDAL_PEACE_PROPOSE,
        FEUDAL_PEACE_ACCEPT,
        FEUDAL_PEACE_REFUSE
    }
    private static final Map<UUID, Long> LAST = new HashMap<>();

    private KingdomActions() {}

    public static void onLogout(PlayerEvent.PlayerLoggedOutEvent event) {
        LAST.remove(event.getEntity().getUUID());
        com.millenairekingdoms.history.ChronicleViews.forget(event.getEntity().getUUID());
        KingdomScreens.forget(event.getEntity().getUUID());
        RoyalConstructionView.forget(event.getEntity().getUUID());
        RoyalShipmentView.forget(event.getEntity().getUUID());
        com.millenairekingdoms.politics.ChiefInteraction.forget(event.getEntity().getUUID());
    }

    /** Returns the message shown to the player, or null when the request was ignored (unknown or too fast). */
    public static Component handle(ServerPlayer player, KingdomActionPayload request) {
        Action action;
        try {
            action = Action.valueOf(request.action());
        } catch (IllegalArgumentException unknown) {
            return null;
        }
        long now = player.serverLevel().getGameTime();
        Long last = LAST.get(player.getUUID());
        if (last != null && now >= last && now - last < MIN_TICKS)
            return null;
        LAST.put(player.getUUID(), now);
        Component message;
        try {
            message = run(player, action, request);
        } catch (IllegalArgumentException refused) {
            message = (action.name().startsWith("CONSTRUCTION_") || action.name().startsWith("SHIPMENT_"))
                            && !(refused instanceof KingdomException)
                    ? Component
                              .translatable("millenairekingdoms.gui.msg."
                                      + (action.name().startsWith("SHIPMENT_") ? "shipment_declined"
                                                                               : "construction_declined"))
                              .withStyle(ChatFormatting.DARK_RED)
                    : KingdomException.of(refused).withStyle(ChatFormatting.DARK_RED);
        } catch (RuntimeException failure) {
            LOGGER.error("[Kingdoms] Kingdom screen action {} by {} failed.", action, player.getGameProfile().getName(),
                    failure);
            message =
                    Component
                            .translatableWithFallback("millenairekingdoms.gui.msg.error",
                                    "The request could not finish. Refresh and inspect its saved status before retrying.")
                            .withStyle(ChatFormatting.DARK_RED);
        }
        KingdomScreens.send(player, message);
        return message;
    }

    private static Component run(ServerPlayer player, Action action, KingdomActionPayload r) {
        UUID first = r.first().orElse(null), second = r.second().orElse(null);
        var data = KingdomSavedData.get(player.serverLevel());
        return switch (action) {
            case REFRESH -> null;
            case VIEW -> {
                KingdomScreens.focus(player, first);
                yield null;
            }
            case CLAIM -> {
                PoliticsService.claim(player);
                UUID k = data.ruledBy(player.getUUID());
                KingdomScreens.focus(player, k);
                yield ok("claimed", "You now rule %s. The NPC leader keeps running the village.",
                        data.kingdom(k).name());
            }
            case ABDICATE -> ok("abdicated", "You gave up the rule of %s.", PoliticsService.abdicate(player).name());
            case DECLARE_WAR -> {
                var war = PoliticsService.declareWar(player, need(first));
                yield ok("war_declared", "%s declared war on %s.", data.kingdom(war.attackerKingdom()).name(),
                        data.kingdom(war.defenderKingdom()).name());
            }
            case REQUEST_WAR -> {
                var war = PoliticsService.requestWar(player, need(first));
                yield ok("war_granted", "The leader agreed: %s declared war on %s.",
                        data.kingdom(war.attackerKingdom()).name(), data.kingdom(war.defenderKingdom()).name());
            }
            case REQUEST_ANNEX_WRIT -> {
                var writ = com.millenairekingdoms.politics.AnnexationService.requestAnnexationWrit(
                        player, nonNull(first));
                var tv = PoliticsService.village(player.serverLevel(), writ.targetVillageId());
                String tName = tv == null ? writ.targetVillageId().toString() : PoliticsService.name(tv);
                yield Component.translatableWithFallback(
                        "millenairekingdoms.annex.msg.issued",
                        "Annexation writ issued for %s (expires day %s). Deliver it within 64 blocks.",
                        tName, writ.expiresDay()).withStyle(ChatFormatting.GREEN);
            }
            case DELIVER_ANNEX_WRIT -> {
                var res = com.millenairekingdoms.politics.AnnexationService.deliverAnnexationWrit(player);
                yield com.millenairekingdoms.politics.AnnexationService.describeOutcome(res)
                        .copy().withStyle(res.outcome()
                                == com.millenairekingdoms.politics.AnnexationService.Outcome.SHELTERED
                                ? ChatFormatting.GOLD : ChatFormatting.GREEN);
            }
            case CANCEL_ANNEX_WRIT -> {
                var writ = com.millenairekingdoms.politics.AnnexationService.cancelAnnexationWrit(player);
                var tv = PoliticsService.village(player.serverLevel(), writ.targetVillageId());
                String tName = tv == null ? writ.targetVillageId().toString() : PoliticsService.name(tv);
                yield Component.translatableWithFallback(
                        "millenairekingdoms.annex.msg.cancelled",
                        "Annexation writ for %s was cancelled.", tName).withStyle(ChatFormatting.YELLOW);
            }
            case PEACE ->
                PoliticsService.peace(player, first == null ? null : first.toString()) == PoliticsService.PeaceResult.MADE
                        ? ok("peace_made", "Peace made.")
                        : ok("peace_offered", "Peace offered; the attacking ruler decides.");
            case JOIN ->
                PoliticsService.join(player, need(first)) == PoliticsService.JoinResult.JOINED
                        ? ok("joined", "The village joined the kingdom.")
                        : ok("applied", "Application sent; the kingdom's ruler decides.");
            case ACCEPT ->
                ok("accepted", "%s joined your kingdom.",
                        PoliticsService.name(PoliticsService.accept(player, nonNull(first))));
            case REFUSE -> {
                PoliticsService.refuse(player, nonNull(first));
                yield ok("refused", "Application refused.");
            }
            case FOUND -> {
                var k = PoliticsService.found(player, r.text());
                KingdomScreens.focus(player, k.id());
                yield ok("founded", "You founded and rule %s.", k.name());
            }
            case RAID -> {
                boolean autoResolve = "AUTO".equalsIgnoreCase(r.text());
                var attempt = RaidOrderService.order(player, nonNull(first), second, r.amount(), autoResolve);
                yield attempt.status() == RaidOrderService.Status.STARTED
                        ? ok("raid_started", "Conquest raid started.")
                        : attempt.status() == RaidOrderService.Status.RESOLVED
                                ? ok("raid_started", "Conquest raid resolved.")
                                : ok("raid_waiting", "Conquest raid ordered; it starts when possible (%s).",
                                        attempt.reason());
            }
            case RAID_MODE -> {
                boolean auto = RaidOrderService.setAutoResolve(player, first, r.amount() != 0L);
                yield auto
                        ? ok("raid_mode_auto",
                                "Raid mode set to Automatic (resolves in the background if target is unloaded on arrival).")
                        : ok("raid_mode_player",
                                "Raid mode set to By Player (waits for you at the target for live combat).");
            }
            case CANCEL_RAID -> {
                RaidOrderService.cancel(player, first);
                yield ok("raid_cancelled", "The waiting conquest raid was called off.");
            }
            case WITHDRAW ->
                ok("withdrew", "You took %s from the capital's town hall storage.",
                        EconomyService.format(TreasuryService.withdraw(player, r.amount())));
            case DEPOSIT -> {
                var res = TreasuryService.deposit(player, r.amount());
                yield ok("deposited", "Deposited %s into the treasury (debt cleared: %s).",
                        EconomyService.format(res.deposited()), EconomyService.format(res.debtCleared()));
            }
            case EMERGENCY_TAX -> {
                var res = com.millenairekingdoms.feudal.LoyaltyService.levyPlayerEmergencyWarTax(player);
                yield ok("emergency_tax",
                        "Emergency war tax collected %s (debt cleared: %s); member villages lost loyalty.",
                        EconomyService.format(res.collected()), EconomyService.format(res.debtCleared()));
            }
            case CONSTRUCTION_SELECT -> {
                RoyalConstructionView.select(player, nonNull(first));
                yield null;
            }
            case CONSTRUCTION_ORDER -> {
                var order = RoyalConstructionView.order(player, nonNull(first), nonNull(second),
                        net.minecraft.resources.ResourceLocation.parse(r.text()));
                yield constructionStatus(order);
            }
            case CONSTRUCTION_RESUME ->
                constructionStatus(
                        new com.millenairekingdoms.construction.RoyalConstructionService(player.serverLevel())
                                .retryPlayer(player, nonNull(first)));
            case CONSTRUCTION_CANCEL ->
                constructionStatus(
                        new com.millenairekingdoms.construction.RoyalConstructionService(player.serverLevel())
                                .cancelPlayer(player, nonNull(first)));
            case SHIPMENT_SOURCE -> {
                RoyalShipmentView.selectVillage(player, nonNull(first), true);
                yield null;
            }
            case SHIPMENT_TARGET -> {
                RoyalShipmentView.selectVillage(player, nonNull(first), false);
                yield null;
            }
            case SHIPMENT_PRODUCT -> {
                RoyalShipmentView.selectProduct(player, net.minecraft.resources.ResourceLocation.parse(r.text()));
                yield null;
            }
            case SHIPMENT_QUANTITY -> {
                RoyalShipmentView.quantity(player, r.amount());
                yield null;
            }
            case SHIPMENT_ORDER -> shipmentStatus(RoyalShipmentView.order(player, nonNull(first)));
            case SHIPMENT_RESUME ->
                shipmentStatus(new com.millenairekingdoms.shipping.RoyalShipmentService(player.serverLevel())
                                .resumePlayer(player, nonNull(first)));
            case SHIPMENT_CANCEL ->
                shipmentStatus(new com.millenairekingdoms.shipping.RoyalShipmentService(player.serverLevel())
                                .cancelPlayer(player, nonNull(first)));
            case ROAD_BUILD -> {
                var seg = com.millenairekingdoms.roads.RoadService.orderPlayerRoad(
                        player, nonNull(first), nonNull(second));
                yield ok("road_started", "Royal road project started (%s blocks).", seg.totalBlocks());
            }
            case ROAD_CANCEL -> {
                com.millenairekingdoms.roads.RoadService.cancelPlayerRoad(player);
                yield ok("road_cancelled", "Active royal road project cancelled.");
            }
            case ROAD_TOGGLE_MAINTENANCE -> {
                boolean pause = r.amount() != 0L;
                var seg = com.millenairekingdoms.roads.RoadService.togglePlayerRoadMaintenance(
                        player, nonNull(first), pause);
                yield pause
                        ? ok("road_maintenance_paused",
                                "Road maintenance paused (%s blocks): upkeep and road bonuses disabled.",
                                seg.totalBlocks())
                        : ok("road_maintenance_resumed",
                                "Road maintenance resumed (%s blocks): upkeep and road bonuses active.",
                                seg.totalBlocks());
            }
            case FEUDAL_TAX_RELIEF -> {
                var ruled = PoliticsService.ruledKingdom(player);
                var level = player.serverLevel();
                var cfg = com.millenairekingdoms.feudal.FeudalConfig.current();
                com.millenairekingdoms.feudal.LoyaltyService.grantTaxRelief(
                        level, data, com.millenairekingdoms.feudal.FeudalSavedData.get(level),
                        ruled.id(), nonNull(first), cfg);
                yield ok("feudal_tax_relief", "Granted tax relief to %s (%s days).",
                        villageName(level, first), cfg.taxReliefDurationDays());
            }
            case FEUDAL_VASSAL_CREATE -> {
                var ruled = PoliticsService.ruledKingdom(player);
                var level = player.serverLevel();
                var cfg = com.millenairekingdoms.feudal.FeudalConfig.current();
                Integer pct = r.amount() > 0L ? (int) Math.clamp(r.amount(), 0L, 50L) : null;
                var vassal = com.millenairekingdoms.feudal.VassalService.createVassalFromVillage(
                        level, data, com.millenairekingdoms.feudal.FeudalSavedData.get(level),
                        ruled.id(), nonNull(first), r.text(), pct, cfg);
                yield ok("feudal_vassal_created", "Founded vassal kingdom %s.", vassal.name());
            }
            case FEUDAL_VASSAL_TRANSFER -> {
                var ruled = PoliticsService.ruledKingdom(player);
                var level = player.serverLevel();
                var cfg = com.millenairekingdoms.feudal.FeudalConfig.current();
                UUID vassalId = nonNull(first);
                UUID villageId = nonNull(second);
                com.millenairekingdoms.feudal.VassalService.transferVillageToVassal(
                        level, data, com.millenairekingdoms.feudal.FeudalSavedData.get(level),
                        ruled.id(), vassalId, villageId, cfg);
                yield ok("feudal_vassal_transferred", "Transferred %s to %s.",
                        villageName(level, villageId), kingdomName(data, vassalId));
            }
            case FEUDAL_VASSAL_TRIBUTE -> {
                var ruled = PoliticsService.ruledKingdom(player);
                var level = player.serverLevel();
                var cfg = com.millenairekingdoms.feudal.FeudalConfig.current();
                UUID vassalId = nonNull(first);
                int pct = (int) r.amount();
                com.millenairekingdoms.feudal.VassalService.setTributeRate(
                        level, data, com.millenairekingdoms.feudal.FeudalSavedData.get(level),
                        ruled.id(), vassalId, pct, cfg);
                yield ok("feudal_vassal_tribute_updated", "Set tribute rate for %s to %s%%.",
                        kingdomName(data, vassalId), pct);
            }
            case FEUDAL_VASSAL_RELEASE -> {
                var ruled = PoliticsService.ruledKingdom(player);
                var level = player.serverLevel();
                var feudal = com.millenairekingdoms.feudal.FeudalSavedData.get(level);
                UUID vassalId = nonNull(first);
                com.millenairekingdoms.feudal.VassalService.releaseVassal(level, data, feudal, ruled.id(), vassalId);
                yield ok("feudal_vassal_released", "Released %s from vassalage.", kingdomName(data, vassalId));
            }
            case FEUDAL_INDEPENDENCE_WAR -> {
                var ruled = PoliticsService.ruledKingdom(player);
                var level = player.serverLevel();
                var feudal = com.millenairekingdoms.feudal.FeudalSavedData.get(level);
                var contract = com.millenairekingdoms.feudal.VassalService.activeContract(data, feudal, ruled.id());
                KingdomException.check(contract != null, "millenairekingdoms.feudal.not_a_vassal",
                        "This kingdom is not currently a vassal.");
                var war = PoliticsService.declareWar(player, contract.suzerainKingdomId().toString());
                yield ok("feudal_independence_declared", "%s declared an Independence War against %s.",
                        ruled.name(), kingdomName(data, contract.suzerainKingdomId()));
            }
            case FEUDAL_PACT_PROPOSE -> {
                var ruled = PoliticsService.ruledKingdom(player);
                var level = player.serverLevel();
                var feudal = com.millenairekingdoms.feudal.FeudalSavedData.get(level);
                var cfg = com.millenairekingdoms.feudal.FeudalConfig.current();
                UUID targetId = nonNull(first);
                var outcome = com.millenairekingdoms.feudal.FeudalDiplomacyService.proposeDefensivePact(
                        level, data, feudal, ruled.id(), targetId, true, cfg);
                yield outcome.resolution() == com.millenairekingdoms.feudal.FeudalDiplomacyService.Resolution.EXECUTED
                        ? ok("feudal_pact_signed", "Signed a Defensive Pact with %s.", kingdomName(data, targetId))
                        : ok("feudal_pact_proposed", "Sent a Defensive Pact proposal to %s.",
                                kingdomName(data, targetId));
            }
            case FEUDAL_PACT_BREAK -> {
                var ruled = PoliticsService.ruledKingdom(player);
                var level = player.serverLevel();
                var feudal = com.millenairekingdoms.feudal.FeudalSavedData.get(level);
                UUID partnerId = nonNull(first);
                com.millenairekingdoms.feudal.FeudalDiplomacyService.breakDefensivePact(
                        level, data, feudal, ruled.id(), partnerId);
                yield ok("feudal_pact_broken", "Broke the Defensive Pact with %s.", kingdomName(data, partnerId));
            }
            case FEUDAL_OFFER_VASSALAGE -> {
                var ruled = PoliticsService.ruledKingdom(player);
                var level = player.serverLevel();
                var feudal = com.millenairekingdoms.feudal.FeudalSavedData.get(level);
                var cfg = com.millenairekingdoms.feudal.FeudalConfig.current();
                UUID targetId = nonNull(first);
                Integer pct = r.amount() > 0L ? (int) Math.clamp(r.amount(), 0L, 50L) : null;
                var outcome = com.millenairekingdoms.feudal.FeudalDiplomacyService.offerVassalage(
                        level, data, feudal, ruled.id(), targetId, pct, true, cfg);
                yield outcome.resolution() == com.millenairekingdoms.feudal.FeudalDiplomacyService.Resolution.EXECUTED
                        ? ok("feudal_vassal_accepted", "%s accepted your vassalage offer.", kingdomName(data, targetId))
                        : ok("feudal_vassal_offered", "Sent a vassalage offer to %s.", kingdomName(data, targetId));
            }
            case FEUDAL_REQUEST_PROTECTION -> {
                var ruled = PoliticsService.ruledKingdom(player);
                var level = player.serverLevel();
                var feudal = com.millenairekingdoms.feudal.FeudalSavedData.get(level);
                var cfg = com.millenairekingdoms.feudal.FeudalConfig.current();
                UUID targetId = nonNull(first);
                Integer pct = r.amount() > 0L ? (int) Math.clamp(r.amount(), 0L, 50L) : null;
                var outcome = com.millenairekingdoms.feudal.FeudalDiplomacyService.requestProtection(
                        level, data, feudal, ruled.id(), targetId, pct, true, cfg);
                yield outcome.resolution() == com.millenairekingdoms.feudal.FeudalDiplomacyService.Resolution.EXECUTED
                        ? ok("feudal_protection_accepted", "%s accepted your protection request.",
                                kingdomName(data, targetId))
                        : ok("feudal_protection_sent", "Sent a protection request to %s.",
                                kingdomName(data, targetId));
            }
            case FEUDAL_PROPOSAL_ACCEPT -> {
                var ruled = PoliticsService.ruledKingdom(player);
                var level = player.serverLevel();
                var feudal = com.millenairekingdoms.feudal.FeudalSavedData.get(level);
                var cfg = com.millenairekingdoms.feudal.FeudalConfig.current();
                com.millenairekingdoms.feudal.FeudalDiplomacyService.acceptProposal(
                        level, data, feudal, ruled.id(), nonNull(first), cfg);
                yield ok("feudal_proposal_accepted", "Diplomatic proposal accepted.");
            }
            case FEUDAL_PROPOSAL_REFUSE -> {
                var ruled = PoliticsService.ruledKingdom(player);
                var feudal = com.millenairekingdoms.feudal.FeudalSavedData.get(player.serverLevel());
                com.millenairekingdoms.feudal.FeudalDiplomacyService.refuseProposal(
                        data, feudal, ruled.id(), nonNull(first));
                yield ok("feudal_proposal_refused", "Diplomatic proposal refused.");
            }
            case FEUDAL_PEACE_PROPOSE -> {
                var ruled = PoliticsService.ruledKingdom(player);
                var level = player.serverLevel();
                var feudal = com.millenairekingdoms.feudal.FeudalSavedData.get(level);
                var cfg = com.millenairekingdoms.feudal.FeudalConfig.current();
                String rawText = r.text() == null ? "" : r.text();
                String[] parts = rawText.split("\\|", 2);
                com.millenairekingdoms.feudal.FeudalSavedData.PeaceTermKind kind;
                UUID explicitWarId = null;
                try {
                    kind = com.millenairekingdoms.feudal.FeudalSavedData.PeaceTermKind.valueOf(parts[0]);
                    if (parts.length == 2 && !parts[1].isBlank())
                        explicitWarId = UUID.fromString(parts[1].strip());
                } catch (IllegalArgumentException invalid) {
                    throw new KingdomException("millenairekingdoms.feudal.peace_terms_invalid",
                            "Beneficiary must be a belligerent in this war.");
                }
                var war = explicitWarId != null ? data.war(explicitWarId) : null;
                if (war != null && (war.status() != KingdomSavedData.WarStatus.ACTIVE
                        || (!ruled.id().equals(war.attackerKingdom()) && !ruled.id().equals(war.defenderKingdom()))))
                    war = null;
                if (war == null && first != null)
                    war = data.activeWarBetween(ruled.id(), first);
                if (war == null)
                    war = data.activeWar(ruled.id());
                KingdomException.check(war != null, "millenairekingdoms.feudal.no_active_war",
                        "No active war matches this peace proposal.");
                UUID ben = kind == com.millenairekingdoms.feudal.FeudalSavedData.PeaceTermKind.WHITE_PEACE
                        ? null
                        : nonNull(first);
                long repAmount = kind == com.millenairekingdoms.feudal.FeudalSavedData.PeaceTermKind.WAR_REPARATIONS
                        ? Math.max(0L, r.amount())
                        : 0L;
                UUID ceded = kind == com.millenairekingdoms.feudal.FeudalSavedData.PeaceTermKind.CEDE_TERRITORY
                        ? nonNull(second)
                        : null;
                int pct = kind == com.millenairekingdoms.feudal.FeudalSavedData.PeaceTermKind.FORCED_VASSALIZATION
                        ? (int) Math.clamp(r.amount() > 0L ? r.amount() : cfg.vassalDefaultTributePercent(), 0L, 50L)
                        : 0;
                var proposal = new com.millenairekingdoms.feudal.FeudalSavedData.PeaceProposal(
                        war.id(), ruled.id(), kind, ben, repAmount, ceded, pct, Math.max(0L, data.day()));
                var outcome = com.millenairekingdoms.feudal.FeudalDiplomacyService.proposePeaceTerms(
                        level, data, feudal, ruled.id(), proposal, true, cfg);
                yield outcome.resolution() == com.millenairekingdoms.feudal.FeudalDiplomacyService.Resolution.EXECUTED
                        ? ok("peace_made", "Peace made.")
                        : ok("feudal_peace_proposed", "Peace terms sent to the opposing ruler.");
            }
            case FEUDAL_PEACE_ACCEPT -> {
                var ruled = PoliticsService.ruledKingdom(player);
                var level = player.serverLevel();
                var feudal = com.millenairekingdoms.feudal.FeudalSavedData.get(level);
                var cfg = com.millenairekingdoms.feudal.FeudalConfig.current();
                var war = first != null ? data.war(first) : null;
                if (war == null) {
                    war = data.activeWars(ruled.id())
                            .stream()
                            .filter(w -> {
                                var p = feudal.peaceProposal(w.id());
                                return p != null && !ruled.id().equals(p.proposerKingdomId());
                            })
                            .findFirst()
                            .orElse(data.activeWar(ruled.id()));
                }
                KingdomException.check(war != null, "millenairekingdoms.feudal.no_active_war",
                        "No active war matches this peace proposal.");
                com.millenairekingdoms.feudal.FeudalDiplomacyService.acceptPeaceTerms(
                        level, data, feudal, ruled.id(), war.id(), cfg);
                yield ok("peace_made", "Peace made.");
            }
            case FEUDAL_PEACE_REFUSE -> {
                var ruled = PoliticsService.ruledKingdom(player);
                var feudal = com.millenairekingdoms.feudal.FeudalSavedData.get(player.serverLevel());
                var war = first != null ? data.war(first) : null;
                if (war == null) {
                    war = data.activeWars(ruled.id())
                            .stream()
                            .filter(w -> {
                                var p = feudal.peaceProposal(w.id());
                                return p != null && !ruled.id().equals(p.proposerKingdomId());
                            })
                            .findFirst()
                            .orElse(data.activeWar(ruled.id()));
                }
                KingdomException.check(war != null, "millenairekingdoms.feudal.no_active_war",
                        "No active war matches this peace proposal.");
                var pending = feudal.peaceProposal(war.id());
                KingdomException.check(pending != null && !ruled.id().equals(pending.proposerKingdomId()),
                        "millenairekingdoms.feudal.peace_proposal_missing",
                        "No pending peace terms proposal exists for this war.");
                com.millenairekingdoms.feudal.FeudalDiplomacyService.refusePeaceTerms(feudal, war.id());
                yield ok("feudal_peace_refused", "Peace terms refused.");
            }
        };
    }

    private static Component constructionStatus(
            com.millenairekingdoms.construction.RoyalConstructionStore.Entry order) {
        return ok("construction_updated", "Order status: %s.",
                Component.translatable("millenairekingdoms.gui.construction.stage." + order.stage().name()));
    }
    private static Component shipmentStatus(com.millenairekingdoms.shipping.RoyalShipmentStore.Entry entry) {
        String stage = entry.cancellationRequested() && !entry.terminal()
                        && entry.stage() != com.millenairekingdoms.shipping.RoyalShipmentStore.Stage.RECOVERY_REQUIRED
                ? "CANCELLING"
                : entry.stage().name();
        return ok("shipment_updated", "Shipment status: %s.",
                Component.translatable("millenairekingdoms.gui.shipment.stage." + stage));
    }

    private static String need(UUID id) {
        return nonNull(id).toString();
    }
    private static UUID nonNull(UUID id) {
        if (id == null)
            throw new KingdomException("millenairekingdoms.gui.msg.nothing_selected", "Select something first.");
        return id;
    }
    private static String villageName(net.minecraft.server.level.ServerLevel level, UUID id) {
        if (id == null)
            return "?";
        var v = PoliticsService.village(level, id);
        return v == null ? id.toString().substring(0, 8) : PoliticsService.name(v);
    }
    private static String kingdomName(KingdomSavedData data, UUID id) {
        if (id == null)
            return "?";
        var k = data.kingdom(id);
        return k == null ? id.toString().substring(0, 8) : k.name();
    }
    private static Component ok(String key, String fallback, Object... args) {
        return Component.translatableWithFallback("millenairekingdoms.gui.msg." + key, fallback, args)
                .withStyle(ChatFormatting.DARK_GREEN);
    }
}
