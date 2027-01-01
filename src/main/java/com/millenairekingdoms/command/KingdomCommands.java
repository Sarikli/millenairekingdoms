package com.millenairekingdoms.command;

import com.millenairekingdoms.autonomy.RaidOrderService;
import com.millenairekingdoms.conquest.ConquestService;
import com.millenairekingdoms.economy.EconomyService;
import com.millenairekingdoms.economy.TreasuryService;
import com.millenairekingdoms.gui.KingdomScreens;
import com.millenairekingdoms.kingdom.KingdomSavedData;
import com.millenairekingdoms.politics.PoliticsService;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.event.RegisterCommandsEvent;

/**
 * Player commands (permission 0). They act only for the executing player's real UUID; every reputation, distance,
 * ruler and war rule is re-checked in PoliticsService, so typing a command gives nothing a chat button would not.
 */
public final class KingdomCommands {
    private KingdomCommands() {}

    public static void register(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("kingdom")
                .then(Commands.literal("info").executes(c -> run(c, p -> {
                    PoliticsService.sendVillageOverview(p);
                    PoliticsService.sendOverview(p, PoliticsService.nearbyCapital(p));
                })))
                .then(Commands.literal("claim").executes(c -> run(c, p -> {
                    PoliticsService.claim(p);
                    reply(p, com.millenairekingdoms.localization.PublicText.of("You now rule %s. The NPC leader keeps running the village.", kingdomOf(p).name()));
                })))
                .then(Commands.literal("abdicate").executes(c -> run(c, p -> reply(p, com.millenairekingdoms.localization.PublicText.of("You gave up the rule of %s.", PoliticsService.abdicate(p).name())))))
                .then(Commands.literal("war")
                        .then(Commands.literal("request").then(target().executes(c -> run(c, p -> {
                            var war = PoliticsService.requestWar(p, StringArgumentType.getString(c, "target"));
                            reply(p, com.millenairekingdoms.localization.PublicText.of("The leader agreed: %s declared war on %s.", name(p, war.attackerKingdom()), name(p, war.defenderKingdom())));
                        }))))
                        .then(Commands.literal("declare").then(target().executes(c -> run(c, p -> {
                            var war = PoliticsService.declareWar(p, StringArgumentType.getString(c, "target"));
                            reply(p, com.millenairekingdoms.localization.PublicText.of("%s declared war on %s.", name(p, war.attackerKingdom()), name(p, war.defenderKingdom())));
                        }))))
                        .then(Commands.literal("peace")
                                .executes(c -> run(c, p -> reply(p,
                                        PoliticsService.peace(p, null) == PoliticsService.PeaceResult.MADE
                                                ? com.millenairekingdoms.localization.PublicText.of("Peace made.")
                                                : com.millenairekingdoms.localization.PublicText.of(
                                                          "Peace offered; the attacking ruler must accept."))))
                                .then(target().executes(c -> run(c, p -> reply(p,
                                        PoliticsService.peace(p, StringArgumentType.getString(c, "target"))
                                                        == PoliticsService.PeaceResult.MADE
                                                ? com.millenairekingdoms.localization.PublicText.of("Peace made.")
                                                : com.millenairekingdoms.localization.PublicText.of(
                                                          "Peace offered; the attacking ruler must accept.")))))))
                .then(Commands.literal("join").then(target().executes(c -> run(c, p -> reply(p,
                        PoliticsService.join(p, StringArgumentType.getString(c, "target")) == PoliticsService.JoinResult.JOINED ? com.millenairekingdoms.localization.PublicText.of("The village joined the kingdom.") : com.millenairekingdoms.localization.PublicText.of("Application sent; the kingdom's ruler decides."))))))
                .then(Commands.literal("accept").then(PoliticalArguments.villageArgument("village").executes(c -> run(c, p -> reply(p,
                        com.millenairekingdoms.localization.PublicText.of("%s joined your kingdom.", ConquestService.name(PoliticsService.accept(p, PoliticalArguments.village(c, "village")))))))))
                .then(Commands.literal("refuse").then(PoliticalArguments.villageArgument("village").executes(c -> run(c, p -> {
                    PoliticsService.refuse(p, PoliticalArguments.village(c, "village")); reply(p, com.millenairekingdoms.localization.PublicText.of("Application refused."));
                }))))
                .then(Commands.literal("found").then(Commands.argument("name", StringArgumentType.greedyString()).executes(c -> run(c, p -> reply(p,
                        com.millenairekingdoms.localization.PublicText.of("You founded and rule %s.", PoliticsService.found(p, StringArgumentType.getString(c, "name")).name()))))))
                .then(Commands.literal("raid")
                        .then(Commands.literal("status").executes(c -> run(c, KingdomCommands::raidStatus)))
                        .then(Commands.literal("cancel")
                                .executes(c -> run(c, p -> {
                                    RaidOrderService.cancel(p, null);
                                    reply(p, com.millenairekingdoms.localization.PublicText.of(
                                            "The waiting conquest raid was called off."));
                                }))
                                .then(PoliticalArguments.villageArgument("target").executes(c -> run(c, p -> {
                                    RaidOrderService.cancel(p, PoliticalArguments.village(c, "target"));
                                    reply(p, com.millenairekingdoms.localization.PublicText.of(
                                            "The waiting conquest raid was called off."));
                                }))))
                        .then(PoliticalArguments.villageArgument("target")
                                .executes(c -> run(c, p -> raid(p, PoliticalArguments.village(c, "target"), null)))
                                .then(PoliticalArguments.villageArgument("source")
                                        .executes(c -> run(c, p -> raid(p, PoliticalArguments.village(c, "target"), PoliticalArguments.village(c, "source")))))))
                .then(Commands.literal("treasury")
                        .executes(c -> run(c, p -> reply(p, TreasuryService.describeComponent(p))))
                        .then(Commands.literal("withdraw").then(Commands.argument("deniers", IntegerArgumentType.integer(1)).executes(c -> run(c, p -> reply(p,
                                com.millenairekingdoms.localization.PublicText.of("Withdrew %s from the capital's town hall storage.", EconomyService.format(TreasuryService.withdraw(p, IntegerArgumentType.getInteger(c, "deniers")))))))))
                        .then(Commands.literal("deposit").then(Commands.argument("deniers", IntegerArgumentType.integer(1)).executes(c -> run(c, p -> {
                            var res = TreasuryService.deposit(p, IntegerArgumentType.getInteger(c, "deniers"));
                            reply(p, Component.translatableWithFallback("millenairekingdoms.gui.msg.deposited",
                                    "Deposited %s into the treasury (debt cleared: %s).",
                                    EconomyService.format(res.deposited()), EconomyService.format(res.debtCleared())));
                        })))))
                .then(Commands.literal("road")
                        .then(Commands.literal("build")
                                .then(PoliticalArguments.villageArgument("villageA")
                                        .then(PoliticalArguments.villageArgument("villageB")
                                                .executes(c -> run(c, p -> roadBuild(p,
                                                        PoliticalArguments.village(c, "villageA"),
                                                        PoliticalArguments.village(c, "villageB")))))))
                        .then(Commands.literal("pause")
                                .then(PoliticalArguments.villageArgument("villageA")
                                        .then(PoliticalArguments.villageArgument("villageB")
                                                .executes(c -> run(c, p -> roadToggleMaintenance(p,
                                                        PoliticalArguments.village(c, "villageA"),
                                                        PoliticalArguments.village(c, "villageB"), true))))))
                        .then(Commands.literal("resume")
                                .then(PoliticalArguments.villageArgument("villageA")
                                        .then(PoliticalArguments.villageArgument("villageB")
                                                .executes(c -> run(c, p -> roadToggleMaintenance(p,
                                                        PoliticalArguments.village(c, "villageA"),
                                                        PoliticalArguments.village(c, "villageB"), false))))))
                        .then(Commands.literal("cancel").executes(c -> run(c, KingdomCommands::roadCancel)))
                        .then(Commands.literal("status").executes(c -> run(c, KingdomCommands::roadStatus))))
                .then(Commands.literal("feudal")
                        .then(Commands.literal("status").executes(c -> run(c, KingdomCommands::feudalStatus)))
                        .then(Commands.literal("emergencytax").executes(c -> run(c, p -> {
                            var res = com.millenairekingdoms.feudal.LoyaltyService.levyPlayerEmergencyWarTax(p);
                            reply(p, Component.translatableWithFallback("millenairekingdoms.gui.msg.emergency_tax",
                                    "Emergency war tax collected %s (debt cleared: %s); member villages lost loyalty.",
                                    EconomyService.format(res.collected()), EconomyService.format(res.debtCleared())));
                        })))
                        .then(Commands.literal("relief")
                                .then(PoliticalArguments.villageArgument("village")
                                        .executes(c -> run(c, p -> feudalRelief(p,
                                                PoliticalArguments.village(c, "village"))))))
                        .then(Commands.literal("pact")
                                .then(Commands.literal("propose")
                                        .then(target().executes(c -> run(c, p -> feudalPactPropose(p,
                                                StringArgumentType.getString(c, "target"))))))
                                .then(Commands.literal("break")
                                        .then(target().executes(c -> run(c, p -> feudalPactBreak(p,
                                                StringArgumentType.getString(c, "target")))))))
                        .then(Commands.literal("vassal")
                                .then(Commands.literal("create")
                                        .then(PoliticalArguments.villageArgument("village")
                                                .executes(c -> run(c, p -> feudalVassalCreate(p,
                                                        PoliticalArguments.village(c, "village"), "")))
                                                .then(Commands.argument("name", StringArgumentType.greedyString())
                                                        .executes(c -> run(c, p -> feudalVassalCreate(p,
                                                                PoliticalArguments.village(c, "village"),
                                                                StringArgumentType.getString(c, "name")))))))
                                .then(Commands.literal("transfer")
                                        .then(targetToken()
                                                .then(PoliticalArguments.villageArgument("village")
                                                        .executes(c -> run(c, p -> feudalVassalTransfer(p,
                                                                StringArgumentType.getString(c, "target"),
                                                                PoliticalArguments.village(c, "village")))))))
                                .then(Commands.literal("tribute")
                                        .then(targetToken()
                                                .then(Commands.argument("percent", IntegerArgumentType.integer(0, 50))
                                                        .executes(c -> run(c, p -> feudalVassalTribute(p,
                                                                StringArgumentType.getString(c, "target"),
                                                                IntegerArgumentType.getInteger(c, "percent")))))))
                                .then(Commands.literal("offer")
                                        .then(target().executes(c -> run(c, p -> feudalVassalOffer(p,
                                                StringArgumentType.getString(c, "target"))))))
                                .then(Commands.literal("protect")
                                        .then(target().executes(c -> run(c, p -> feudalVassalProtect(p,
                                                StringArgumentType.getString(c, "target"))))))
                                .then(Commands.literal("release")
                                        .then(target().executes(c -> run(c, p -> feudalVassalRelease(p,
                                                StringArgumentType.getString(c, "target"))))))
                                .then(Commands.literal("independence")
                                        .executes(c -> run(c, KingdomCommands::feudalIndependence)))))
                .then(Commands.literal("annex")
                        .then(Commands.literal("request").then(PoliticalArguments.villageArgument("village")
                                .executes(c -> run(c, p -> {
                                    var writ = com.millenairekingdoms.politics.AnnexationService.requestAnnexationWrit(
                                            p, PoliticalArguments.village(c, "village"));
                                    reply(p, Component.translatableWithFallback(
                                            "millenairekingdoms.annex.msg.issued",
                                            "Annexation writ issued for %s (expires day %s). Deliver it within 64 blocks.",
                                            villageName(p, writ.targetVillageId()), writ.expiresDay()));
                                }))))
                        .then(Commands.literal("deliver").executes(c -> run(c, p -> {
                            var res = com.millenairekingdoms.politics.AnnexationService.deliverAnnexationWrit(p);
                            reply(p, com.millenairekingdoms.politics.AnnexationService.describeOutcome(res));
                        })))
                        .then(Commands.literal("cancel").executes(c -> run(c, p -> {
                            var writ = com.millenairekingdoms.politics.AnnexationService.cancelAnnexationWrit(p);
                            reply(p, Component.translatableWithFallback(
                                    "millenairekingdoms.annex.msg.cancelled",
                                    "Annexation writ for %s was cancelled.",
                                    villageName(p, writ.targetVillageId())));
                        })))
                        .then(Commands.literal("status").executes(c -> run(c, p -> {
                            var data = KingdomSavedData.get(p.serverLevel());
                            var feudal = com.millenairekingdoms.feudal.FeudalSavedData.get(p.serverLevel());
                            long day = Math.max(0L, data.day());
                            feudal.purgeExpiredWrits(day);
                            var writ = feudal.activeWritForPlayer(p.getUUID(), day);
                            if (writ == null) {
                                reply(p, Component.translatableWithFallback(
                                        "millenairekingdoms.annex.msg.status_none",
                                        "You do not carry an active annexation writ."));
                            } else {
                                reply(p, Component.translatableWithFallback(
                                        "millenairekingdoms.annex.msg.status_active",
                                        "Annexation writ: %s -> %s (expires day %s).",
                                        name(p, writ.kingdomId()), villageName(p, writ.targetVillageId()),
                                        writ.expiresDay()));
                            }
                        }))))
                .then(Commands.literal("gui").executes(c -> run(c, KingdomScreens::open)))
                .executes(c -> run(c, KingdomScreens::open)));
    }

    private static void raid(ServerPlayer p, java.util.UUID target, java.util.UUID source) {
        var attempt = RaidOrderService.order(p, target, source);
        reply(p,
                attempt.status() == RaidOrderService.Status.STARTED
                        ? com.millenairekingdoms.localization.PublicText.of("Conquest raid started.")
                        : com.millenairekingdoms.localization.PublicText.of(
                                  "Conquest raid ordered; it starts when possible (%s). It is called off after one day.",
                                  com.millenairekingdoms.localization.PublicText.error(attempt.reason())));
    }
    private static void raidStatus(ServerPlayer p) {
        var data = KingdomSavedData.get(p.serverLevel());
        var kingdom = PoliticsService.ruledKingdom(p);
        var orders = data.ordersOf(kingdom.id());
        for (var order : orders)
            reply(p,
                    com.millenairekingdoms.localization.PublicText.of("Waiting order against %s%s",
                            villageName(p, order.target()),
                            (RaidOrderService.waitingReason(order.id()) == null
                                            ? ""
                                            : Component.literal(": ").append(
                                                      com.millenairekingdoms.localization.PublicText.error(
                                                              RaidOrderService.waitingReason(order.id()))))));
        data.activeRaids()
                .stream()
                .filter(r -> r.campaign() != null && kingdom.id().equals(r.campaign().attackerKingdom()))
                .forEach(r
                        -> reply(p,
                                com.millenairekingdoms.localization.PublicText.of("Raid under way: %s -> %s | %s/%s",
                                        villageName(p, r.attacker()), villageName(p, r.target()),
                                        data.wins(r.campaign()), KingdomSavedData.requiredWins(r.campaign()))));
        if (orders.isEmpty() && data.activeConquests(kingdom.id()) == 0)
            reply(p, com.millenairekingdoms.localization.PublicText.of("No conquest raid under way."));
    }

    private static void roadBuild(ServerPlayer p, java.util.UUID villageA, java.util.UUID villageB) {
        var seg = com.millenairekingdoms.roads.RoadService.orderPlayerRoad(p, villageA, villageB);
        reply(p, Component.translatable("millenairekingdoms.commands.road.started", villageName(p, seg.villageA()),
                villageName(p, seg.villageB()), seg.totalBlocks(), seg.stipendPaid()));
    }

    private static void roadCancel(ServerPlayer p) {
        var seg = com.millenairekingdoms.roads.RoadService.cancelPlayerRoad(p);
        reply(p, Component.translatable("millenairekingdoms.commands.road.cancelled", villageName(p, seg.villageA()),
                villageName(p, seg.villageB())));
    }

    private static void roadStatus(ServerPlayer p) {
        var level = p.serverLevel();
        var data = KingdomSavedData.get(level);
        var kingdom = PoliticsService.ruledKingdom(p);
        var roadData = com.millenairekingdoms.roads.RoadSavedData.get(level);
        var active = roadData.activeSegment(kingdom.id());
        if (active != null) {
            reply(p, Component.translatable("millenairekingdoms.commands.road.status_active",
                    villageName(p, active.villageA()), villageName(p, active.villageB()),
                    active.completedBlocks(), active.totalBlocks(),
                    Component.translatable("millenairekingdoms.gui.roads.status." + active.status().name())));
        } else {
            reply(p, Component.translatable("millenairekingdoms.commands.road.status_none"));
        }
        var connected = roadData.connectedToCapital(data, kingdom.id());
        long completedCount = roadData.segmentsForKingdom(kingdom.id())
                                      .stream()
                                      .filter(com.millenairekingdoms.roads.RoadSavedData.RoadSegment::isCompleted)
                                      .count();
        reply(p, Component.translatable("millenairekingdoms.commands.road.network_summary",
                connected.size(), completedCount));
    }

    private static void feudalStatus(ServerPlayer p) {
        var level = p.serverLevel();
        var data = KingdomSavedData.get(level);
        var ruled = PoliticsService.ruledKingdom(p);
        var feudal = com.millenairekingdoms.feudal.FeudalSavedData.get(level);
        var cfg = com.millenairekingdoms.feudal.FeudalConfig.current();
        long day = Math.max(0L, data.day());
        int vassalCount = (int) feudal.vassalsOf(ruled.id()).stream()
                .filter(vc -> com.millenairekingdoms.feudal.VassalService.activeContract(
                        data, feudal, vc.vassalKingdomId()) != null)
                .count();
        int pactCount = feudal.activePactsOf(ruled.id(), day).size();
        int minLoyalty = 100;
        for (var memberId : data.members(ruled.id())) {
            if (memberId.equals(ruled.capital()))
                continue;
            int l = com.millenairekingdoms.feudal.LoyaltyService.effectiveState(
                    data, feudal, ruled.id(), memberId, cfg).loyalty();
            if (l < minLoyalty)
                minLoyalty = l;
        }
        reply(p, Component.translatable("millenairekingdoms.commands.feudal.status_summary",
                ruled.name(), vassalCount, pactCount, minLoyalty));
        var contract = com.millenairekingdoms.feudal.VassalService.activeContract(data, feudal, ruled.id());
        if (contract != null) {
            reply(p, Component.translatable("millenairekingdoms.commands.feudal.status_suzerain",
                    name(p, contract.suzerainKingdomId()), contract.tributePercent()));
        }
        var rep = feudal.reparation(ruled.id());
        if (rep != null && rep.remainingDeniers() > 0L) {
            reply(p, Component.translatable("millenairekingdoms.commands.feudal.status_reparation",
                    rep.remainingDeniers(), name(p, rep.beneficiaryKingdomId())));
        }
    }

    private static void roadToggleMaintenance(
            ServerPlayer p, java.util.UUID villageA, java.util.UUID villageB, boolean pause) {
        var level = p.serverLevel();
        var kingdom = PoliticsService.ruledKingdom(p);
        var roadData = com.millenairekingdoms.roads.RoadSavedData.get(level);
        var seg = roadData.segmentsForKingdom(kingdom.id()).stream()
                .filter(s -> s.connects(villageA, villageB) && (s.isCompleted() || s.isPausedUpkeep()))
                .findFirst()
                .orElseThrow(() -> new com.millenairekingdoms.util.KingdomException(
                        "millenairekingdoms.road.error.not_found",
                        "No completed or paused road links those two villages."));
        com.millenairekingdoms.roads.RoadService.togglePlayerRoadMaintenance(p, seg.id(), pause);
        reply(p, Component.translatableWithFallback(
                pause ? "millenairekingdoms.gui.msg.road_maintenance_paused"
                      : "millenairekingdoms.gui.msg.road_maintenance_resumed",
                pause ? "Road maintenance paused (%s blocks): upkeep and road bonuses disabled."
                      : "Road maintenance resumed (%s blocks): upkeep and road bonuses active.",
                seg.totalBlocks()));
    }

    private static void feudalRelief(ServerPlayer p, java.util.UUID villageId) {
        var level = p.serverLevel();
        var data = KingdomSavedData.get(level);
        var ruled = PoliticsService.ruledKingdom(p);
        var cfg = com.millenairekingdoms.feudal.FeudalConfig.current();
        com.millenairekingdoms.feudal.LoyaltyService.grantTaxRelief(
                level, data, com.millenairekingdoms.feudal.FeudalSavedData.get(level), ruled.id(), villageId, cfg);
        reply(p, Component.translatable("millenairekingdoms.gui.msg.feudal_tax_relief",
                villageName(p, villageId), cfg.taxReliefDurationDays()));
    }

    private static void feudalVassalCreate(ServerPlayer p, java.util.UUID villageId, String name) {
        var level = p.serverLevel();
        var data = KingdomSavedData.get(level);
        var ruled = PoliticsService.ruledKingdom(p);
        var vassal = com.millenairekingdoms.feudal.VassalService.createVassalFromVillage(
                level, data, com.millenairekingdoms.feudal.FeudalSavedData.get(level),
                ruled.id(), villageId, name, null, com.millenairekingdoms.feudal.FeudalConfig.current());
        reply(p, Component.translatableWithFallback("millenairekingdoms.gui.msg.feudal_vassal_created",
                "Founded vassal kingdom %s.", vassal.name()));
    }

    private static void feudalVassalTransfer(ServerPlayer p, String targetText, java.util.UUID villageId) {
        var level = p.serverLevel();
        var data = KingdomSavedData.get(level);
        var ruled = PoliticsService.ruledKingdom(p);
        var target = resolveKingdomByNameOrUuid(data, targetText);
        com.millenairekingdoms.feudal.VassalService.transferVillageToVassal(
                level, data, com.millenairekingdoms.feudal.FeudalSavedData.get(level),
                ruled.id(), target.id(), villageId, com.millenairekingdoms.feudal.FeudalConfig.current());
        reply(p, Component.translatableWithFallback("millenairekingdoms.gui.msg.feudal_vassal_transferred",
                "Transferred %s to %s.", villageName(p, villageId), target.name()));
    }

    private static void feudalVassalTribute(ServerPlayer p, String targetText, int percent) {
        var level = p.serverLevel();
        var data = KingdomSavedData.get(level);
        var ruled = PoliticsService.ruledKingdom(p);
        var target = resolveKingdomByNameOrUuid(data, targetText);
        com.millenairekingdoms.feudal.VassalService.setTributeRate(
                level, data, com.millenairekingdoms.feudal.FeudalSavedData.get(level),
                ruled.id(), target.id(), percent, com.millenairekingdoms.feudal.FeudalConfig.current());
        reply(p, Component.translatableWithFallback("millenairekingdoms.gui.msg.feudal_vassal_tribute_updated",
                "Set tribute rate for %s to %s%%.", target.name(), percent));
    }

    private static void feudalPactPropose(ServerPlayer p, String targetText) {
        var level = p.serverLevel();
        var data = KingdomSavedData.get(level);
        var ruled = PoliticsService.ruledKingdom(p);
        var target = resolveKingdomByNameOrUuid(data, targetText);
        var outcome = com.millenairekingdoms.feudal.FeudalDiplomacyService.proposeDefensivePact(
                level, data, com.millenairekingdoms.feudal.FeudalSavedData.get(level),
                ruled.id(), target.id(), true, com.millenairekingdoms.feudal.FeudalConfig.current());
        String key = outcome.resolution() == com.millenairekingdoms.feudal.FeudalDiplomacyService.Resolution.EXECUTED
                ? "millenairekingdoms.gui.msg.feudal_pact_signed"
                : "millenairekingdoms.gui.msg.feudal_pact_proposed";
        reply(p, Component.translatable(key, target.name()));
    }

    private static void feudalPactBreak(ServerPlayer p, String targetText) {
        var level = p.serverLevel();
        var data = KingdomSavedData.get(level);
        var ruled = PoliticsService.ruledKingdom(p);
        var target = resolveKingdomByNameOrUuid(data, targetText);
        com.millenairekingdoms.feudal.FeudalDiplomacyService.breakDefensivePact(
                level, data, com.millenairekingdoms.feudal.FeudalSavedData.get(level), ruled.id(), target.id());
        reply(p, Component.translatable("millenairekingdoms.gui.msg.feudal_pact_broken", target.name()));
    }

    private static void feudalVassalOffer(ServerPlayer p, String targetText) {
        var level = p.serverLevel();
        var data = KingdomSavedData.get(level);
        var ruled = PoliticsService.ruledKingdom(p);
        var target = resolveKingdomByNameOrUuid(data, targetText);
        var outcome = com.millenairekingdoms.feudal.FeudalDiplomacyService.offerVassalage(
                level, data, com.millenairekingdoms.feudal.FeudalSavedData.get(level),
                ruled.id(), target.id(), null, true, com.millenairekingdoms.feudal.FeudalConfig.current());
        String key = outcome.resolution() == com.millenairekingdoms.feudal.FeudalDiplomacyService.Resolution.EXECUTED
                ? "millenairekingdoms.gui.msg.feudal_vassal_accepted"
                : "millenairekingdoms.gui.msg.feudal_vassal_offered";
        reply(p, Component.translatable(key, target.name()));
    }

    private static void feudalVassalProtect(ServerPlayer p, String targetText) {
        var level = p.serverLevel();
        var data = KingdomSavedData.get(level);
        var ruled = PoliticsService.ruledKingdom(p);
        var target = resolveKingdomByNameOrUuid(data, targetText);
        var outcome = com.millenairekingdoms.feudal.FeudalDiplomacyService.requestProtection(
                level, data, com.millenairekingdoms.feudal.FeudalSavedData.get(level),
                ruled.id(), target.id(), null, true, com.millenairekingdoms.feudal.FeudalConfig.current());
        String key = outcome.resolution() == com.millenairekingdoms.feudal.FeudalDiplomacyService.Resolution.EXECUTED
                ? "millenairekingdoms.gui.msg.feudal_protection_accepted"
                : "millenairekingdoms.gui.msg.feudal_protection_sent";
        reply(p, Component.translatable(key, target.name()));
    }

    private static void feudalVassalRelease(ServerPlayer p, String targetText) {
        var level = p.serverLevel();
        var data = KingdomSavedData.get(level);
        var ruled = PoliticsService.ruledKingdom(p);
        var target = resolveKingdomByNameOrUuid(data, targetText);
        com.millenairekingdoms.feudal.VassalService.releaseVassal(
                level, data, com.millenairekingdoms.feudal.FeudalSavedData.get(level), ruled.id(), target.id());
        reply(p, Component.translatable("millenairekingdoms.gui.msg.feudal_vassal_released", target.name()));
    }

    private static void feudalIndependence(ServerPlayer p) {
        var level = p.serverLevel();
        var data = KingdomSavedData.get(level);
        var ruled = PoliticsService.ruledKingdom(p);
        var feudal = com.millenairekingdoms.feudal.FeudalSavedData.get(level);
        var contract = com.millenairekingdoms.feudal.VassalService.activeContract(data, feudal, ruled.id());
        com.millenairekingdoms.util.KingdomException.check(contract != null,
                "millenairekingdoms.feudal.not_a_vassal", "This kingdom is not currently a vassal.");
        var war = PoliticsService.declareWar(p, contract.suzerainKingdomId().toString());
        reply(p, Component.translatable("millenairekingdoms.gui.msg.feudal_independence_declared",
                ruled.name(), name(p, war.defenderKingdom())));
    }

    private static KingdomSavedData.Kingdom resolveKingdomByNameOrUuid(KingdomSavedData data, String raw) {
        try {
            var k = data.kingdom(java.util.UUID.fromString(raw.strip()));
            if (k != null && !k.fallen())
                return k;
        } catch (IllegalArgumentException ignored) {}
        String needle = raw.strip();
        for (var k : data.kingdoms()) {
            if (!k.fallen() && k.name().equalsIgnoreCase(needle))
                return k;
        }
        throw new com.millenairekingdoms.util.KingdomException(
                "millenairekingdoms.feudal.invalid_kingdom", "This kingdom is not active.");
    }
    private static String villageName(ServerPlayer p, java.util.UUID id) {
        var v = PoliticsService.village(p.serverLevel(), id);
        return v == null ? id.toString() : PoliticsService.name(v);
    }
    private static RequiredArgumentBuilder<CommandSourceStack, String> targetToken() {
        return Commands.argument("target", StringArgumentType.string())
                .suggests(
                        (context, builder)
                                -> SharedSuggestionProvider.suggest(KingdomSavedData.get(context.getSource().getLevel())
                                                                            .kingdoms()
                                                                            .stream()
                                                                            .filter(k -> !k.fallen())
                                                                            .map(KingdomSavedData.Kingdom::name),
                                        builder));
    }
    private static RequiredArgumentBuilder<CommandSourceStack, String> target() {
        return Commands.argument("target", StringArgumentType.greedyString())
                .suggests(
                        (context, builder)
                                -> SharedSuggestionProvider.suggest(KingdomSavedData.get(context.getSource().getLevel())
                                                                            .kingdoms()
                                                                            .stream()
                                                                            .filter(k -> !k.fallen())
                                                                            .map(KingdomSavedData.Kingdom::name),
                                        builder));
    }
    interface Action {
        void run(ServerPlayer player);
    }
    private static int run(CommandContext<CommandSourceStack> c, Action action) throws CommandSyntaxException {
        ServerPlayer player = c.getSource().getPlayerOrException();
        try {
            action.run(player);
            return 1;
        } catch (IllegalArgumentException refused) {
            c.getSource().sendFailure(com.millenairekingdoms.util.KingdomException.of(refused));
            return 0;
        }
    }
    private static KingdomSavedData.Kingdom kingdomOf(ServerPlayer p) {
        var data = KingdomSavedData.get(p.serverLevel());
        return data.kingdom(data.ruledBy(p.getUUID()));
    }
    private static String name(ServerPlayer p, java.util.UUID kingdom) {
        return KingdomSavedData.get(p.serverLevel()).kingdom(kingdom).name();
    }
    private static void reply(ServerPlayer p, String text) {
        com.millenairekingdoms.localization.PublicText.send(p, Component.literal("[Kingdoms] " + text));
    }
    private static void reply(ServerPlayer p, Component text) {
        com.millenairekingdoms.localization.PublicText.send(p, Component.literal("[Kingdoms] ").append(text));
    }
}
