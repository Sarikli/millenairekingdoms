package com.millenairekingdoms.autonomy;

import com.millenairekingdoms.autonomy.AutonomyConfig.Settings;
import com.millenairekingdoms.conquest.ConquestService;
import com.millenairekingdoms.economy.EconomyService;
import com.millenairekingdoms.economy.RoyalPaymentService;
import com.millenairekingdoms.economy.RoyalPaymentService.Purpose;
import com.millenairekingdoms.kingdom.KingdomSavedData;
import com.millenairekingdoms.kingdom.KingdomSavedData.Kingdom;
import com.millenairekingdoms.kingdom.KingdomSavedData.RaidOrder;
import com.millenairekingdoms.politics.PoliticsService;
import com.millenairekingdoms.util.KingdomException;
import com.mojang.logging.LogUtils;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.event.tick.LevelTickEvent;
import org.millenaire.culture.ModCultures;
import org.millenaire.village.Village;
import org.slf4j.Logger;

/**
 * The one trusted way real gameplay (player rulers and NPC kingdoms alike) starts a conquest raid. Unlike the operator
 * test command it enforces military readiness (Millénaire's own raid rules, see Military), the per-target cooldown, one
 * raid or order per kingdom and per target, and that the target village is loaded so Millénaire's NPCs really fight
 * there. Orders are stored in the kingdom data: a raid that cannot start yet waits (bounded by its expiry, never
 * retried forever), every attempt re-validates the politics, the target and the raiding village, and the order is
 * removed in the same snapshot that records the started raid, so a restart can never launch it twice. No chunk is ever
 * force-loaded.
 */
public final class RaidOrderService {
    private static final Logger LOGGER = LogUtils.getLogger();
    /** An NPC kingdom's preparation before its raid may leave (an eighth day), and every order's lifetime (one day). */
    public static final long NPC_PREPARATION = 3000L, ORDER_LIFETIME = 24000L, CHECK_INTERVAL = 50L;
    public enum Status { STARTED, RESOLVED, WAITING, DROPPED }
    public record Attempt(Status status, String reason, KingdomSavedData.Raid raid) {
        static Attempt waiting(String reason) {
            return new Attempt(Status.WAITING, reason, null);
        }
        static Attempt dropped(String reason) {
            return new Attempt(Status.DROPPED, reason, null);
        }
    }
    /** Why each waiting order did not start at its last attempt; memory only, for status displays. */
    private static final Map<UUID, String> WAITING = new HashMap<>();

    private RaidOrderService() {}

    public static String waitingReason(UUID orderId) {
        return WAITING.get(orderId);
    }

    public static void onLevelTick(LevelTickEvent.Post event) {
        if (event.getLevel() instanceof ServerLevel level && level.getGameTime() % CHECK_INTERVAL == 0)
            process(level);
    }

    /** Attempts every due order once; returns how many raids started. */
    public static int process(ServerLevel level) {
        var data = KingdomSavedData.get(level);
        new RoyalPaymentService(level).reconcileExpeditions(data);
        reconcilePendingExpeditionPayments(level, data);
        if (data.orders().isEmpty())
            return 0;
        Settings s = AutonomyConfig.current();
        long now = level.getGameTime();
        int started = 0;
        for (RaidOrder order :
                data.orders().stream().sorted(Comparator.comparingLong(RaidOrder::issuedGameTime)).toList()) {
            if (data.order(order.id()) == null || now < order.dueGameTime())
                continue;
            Attempt attempt;
            try {
                // An army still on the road is never resolved abstractly; once it has arrived, an unattended
                // (both-unloaded) NPC battle keeps the established strategic resolution.
                attempt = com.millenairekingdoms.march.MarchService.blocksStrategic(level, order.id())
                        ? null
                        : StrategicBattleService.attempt(level, data, order);
                if (attempt == null)
                    attempt = attempt(level, data, order, s);
            } catch (RuntimeException e) {
                // Never let one order stop the world tick; it is dropped instead of being retried every 50 ticks.
                LOGGER.error("[Kingdoms] Conquest order {} failed unexpectedly; it is dropped.", order.id(), e);
                attempt = Attempt.dropped("an unexpected error (see the server log)");
            }
            if (attempt.status() == Status.STARTED || attempt.status() == Status.RESOLVED) {
                if (attempt.status() == Status.RESOLVED)
                    acknowledgeOrderPayment(level, data, order);
                started++;
                WAITING.remove(order.id());
                continue;
            }
            if (attempt.status() == Status.DROPPED
                    || now >= order.expiresGameTime()
                            && !com.millenairekingdoms.march.MarchService.holdsOrder(level, order.id())) {
                com.millenairekingdoms.march.MarchService.finishArmy(level, order.id());
                data.removeOrder(order.id());
                refundOrder(level, data, order);
                String previous = WAITING.remove(order.id());
                String why = attempt.status() == Status.DROPPED ? attempt.reason()
                                                                : "expired while waiting: " + attempt.reason();
                if ("the order expired".equals(why) && previous != null)
                    why = "expired while waiting: " + previous;
                LOGGER.info("[Kingdoms] Conquest order {} of {} on {} dropped ({}).", order.id(),
                        data.kingdom(order.kingdom()) == null ? order.kingdom() : data.kingdom(order.kingdom()).name(),
                        order.target(), why);
                tell(level, data, order,
                        com.millenairekingdoms.localization.PublicText
                                .of("[Kingdoms] The conquest raid on %s was called off: %s.", targetName(level, order),
                                        attempt.status() == Status.DROPPED
                                                ? com.millenairekingdoms.localization.PublicText.error(why)
                                                : com.millenairekingdoms.localization.PublicText.of(
                                                          "expired while waiting: %s",
                                                          com.millenairekingdoms.localization.PublicText.error(
                                                                  attempt.reason())))
                                .withStyle(ChatFormatting.GRAY));
            } else
                WAITING.put(order.id(), attempt.reason());
        }
        return started;
    }

    /** One attempt to turn an order into a real Millénaire raid. */
    public static Attempt attempt(ServerLevel level, KingdomSavedData data, RaidOrder order, Settings s) {
        // Check before any village lookup or Millénaire mutation. process must not launch an expired order on its last
        // retry.
        if (!order.equals(data.order(order.id())))
            return Attempt.dropped("the order was withdrawn or replaced");
        var march = com.millenairekingdoms.march.MarchService.army(level, order.id());
        if (march != null && march.status() == com.millenairekingdoms.march.MarchSavedData.Status.DEFEATED)
            return armyDefeated(level, data, order);
        if (level.getGameTime() >= order.expiresGameTime()
                && !com.millenairekingdoms.march.MarchService.holdsOrder(level, order.id()))
            return Attempt.dropped("the order expired");
        Village target = PoliticsService.village(level, order.target());
        if (target == null)
            return Attempt.dropped("the target village no longer exists");
        // The order is only as good as the authority that gave it: an NPC order needs the kingdom to be still without a
        // ruler; a ruler's order needs that player to still rule, with the decision reputation (8192) at the capital.
        var ruler = data.ruler(order.kingdom());
        if (order.byNpc()) {
            if (ruler != null)
                return Attempt.dropped("the kingdom now has a ruler, who decides its raids");
        } else {
            if (ruler == null || !ruler.player().equals(order.issuer()))
                return Attempt.dropped("the ruler who ordered it no longer rules");
            Village capital = PoliticsService.village(level, data.kingdom(order.kingdom()).capital());
            if (capital == null
                    || capital.getCombinedReputation(level, order.issuer()) < PoliticsService.DECISION_REPUTATION)
                return Attempt.waiting(
                        "the ruler's reputation at the capital is below " + PoliticsService.DECISION_REPUTATION);
        }
        KingdomSavedData.Campaign campaign;
        try {
            campaign = data.campaignFor(order.kingdom(), order.target());
        } catch (IllegalArgumentException changed) {
            return Attempt.dropped(changed.getMessage());
        }
        if (!Objects.equals(campaign.warId(), order.warId()))
            return Attempt.dropped("the war changed");
        if (data.wins(campaign) >= KingdomSavedData.requiredWins(campaign))
            return Attempt.dropped("the campaign is complete");
        long cooldown = cooldownLeft(data, order.target(), s);
        if (cooldown > 0)
            return Attempt.waiting("cooldown, " + cooldown + " more day(s)");
        if (data.involves(order.target()) || Military.busy(target))
            return Attempt.waiting("the target is busy with another raid");
        Village source;
        UUID fixedSource = order.source() != null ? order.source() : march != null ? march.source() : null;
        if (fixedSource != null) {
            source = PoliticsService.village(level, fixedSource);
            if (source == null || !order.kingdom().equals(data.owner(fixedSource)))
                return Attempt.dropped("the raiding village left the kingdom");
            String problem = Military.problem(data, source, target);
            if (problem != null)
                return Attempt.waiting(PoliticsService.name(source) + ": " + problem);
        } else {
            source = Military.bestSource(level, data, order.kingdom(), target);
            if (source == null)
                return Attempt.waiting("no village of the kingdom is ready");
        }
        // Bannered expedition army: march along friendly roads and the planned approach first. The native raid (and its
        // 23000-tick timer) only starts once the army reaches the target perimeter.
        if (march == null && com.millenairekingdoms.march.MarchService.marchEligible(source, target))
            march = com.millenairekingdoms.march.MarchService.startArmy(
                    level, order.id(), order.kingdom(), source, target);
        if (march != null && march.marching()) {
            tellOnce(level, data, order, march, source, target);
            return Attempt.waiting("the army is marching on " + PoliticsService.name(target) + " ("
                    + march.remainingSteps() + " blocks to go)");
        }
        if (!level.isPositionEntityTicking(target.getCenter())) {
            if (!order.byNpc() && order.autoResolve())
                return resolveAutoPlayerBattle(level, data, order, source, target, campaign);
            return Attempt.waiting(PoliticsService.name(target) + " is not loaded (no player nearby)");
        }
        if (order.quotedCost() > 0) {
            int currentStrength = source.getVillageRaidingStrength();
            if (currentStrength <= 0)
                return Attempt.dropped("the raiding village no longer has available raiding strength");
            if (order.byNpc()) {
                int targetDefense = target.getVillageDefendingStrength();
                if (targetDefense < 0 || (targetDefense > 0 && 10L * currentStrength < 13L * targetDefense)
                        || currentStrength != order.quotedStrength())
                    return Attempt.dropped("source raiding strength changed; NPC will replan");
            } else if (currentStrength > order.quotedStrength()) {
                return Attempt.dropped(
                        "source raiding strength increased since quoting; place a new order at the updated cost");
            }
        }
        try {
            var raid = ConquestService.launch(level, source.getId().uuid(), order.target(), order.issuer(), order.id());
            com.millenairekingdoms.march.MarchService.finishArmy(level, order.id());
            acknowledgeOrderPayment(level, data, order);
            LOGGER.info("[Kingdoms] Conquest order {} started raid {}: {} -> {}.", order.id(), raid.id(),
                    PoliticsService.name(source), PoliticsService.name(target));
            tell(level, data, order,
                    com.millenairekingdoms.localization.PublicText
                            .of("[Kingdoms] %s sent its soldiers against %s.", PoliticsService.name(source),
                                    PoliticsService.name(target))
                            .withStyle(ChatFormatting.GOLD));
            return new Attempt(Status.STARTED, "", raid);
        } catch (IllegalArgumentException notNow) {
            return Attempt.waiting(notNow.getMessage());
        }
    }

    /**
     * The order's army lost on the road: the expedition fee was spent (acknowledged, never refunded), the order ends
     * and the march record is removed. Reported as RESOLVED so the order is not refunded as a dropped one.
     */
    private static Attempt armyDefeated(ServerLevel level, KingdomSavedData data, RaidOrder order) {
        failDefeatedArmy(level, order.id());
        tell(level, data, order,
                com.millenairekingdoms.localization.PublicText
                        .of("[Kingdoms] The conquest raid on %s failed: the army was defeated on the road.",
                                targetName(level, order))
                        .withStyle(ChatFormatting.RED));
        return new Attempt(Status.RESOLVED, "the army was defeated on the road", null);
    }

    /**
     * Ends the order of a defeated army immediately: the expedition fee stays spent (acknowledged, never refunded),
     * the order is removed and the march leaves the road. Idempotent.
     */
    public static void failDefeatedArmy(ServerLevel level, UUID orderId) {
        var data = KingdomSavedData.get(level);
        RaidOrder order = data.order(orderId);
        if (order != null) {
            try {
                acknowledgeOrderPayment(level, data, order);
            } catch (RuntimeException deferred) {
                // reconcileExpeditions settles a launched/ended fee later; the order still ends now.
                LOGGER.warn("[Kingdoms] Defeated army {} fee acknowledgement deferred: {}", orderId,
                        deferred.getMessage());
            }
            if (order.source() != null) {
                com.millenairekingdoms.feudal.LoyaltyService.onAttackerRaidDefeat(level, data, order.source());
            }
            data.removeOrder(order.id());
            WAITING.remove(order.id());
            LOGGER.info("[Kingdoms] Conquest order {} failed: its army was defeated on the road.", order.id());
        }
        com.millenairekingdoms.march.MarchService.finishArmy(level, orderId);
    }

    private static final java.util.Set<UUID> ANNOUNCED = java.util.concurrent.ConcurrentHashMap.newKeySet();

    private static void tellOnce(ServerLevel level, KingdomSavedData data, RaidOrder order,
            com.millenairekingdoms.march.MarchSavedData.March march, Village source, Village target) {
        if (!ANNOUNCED.add(order.id()))
            return;
        tell(level, data, order,
                com.millenairekingdoms.localization.PublicText
                        .of("[Kingdoms] The army of %s marches on %s under its banner.", PoliticsService.name(source),
                                PoliticsService.name(target))
                        .withStyle(ChatFormatting.GOLD));
    }

    /** Remaining cooldown days before the next conquest raid on target may start (0 = none). */
    public static long cooldownLeft(KingdomSavedData data, UUID target, Settings s) {
        long last = data.lastRaidDay(target);
        return last < 0 ? 0 : Math.max(0, last + s.raidCooldownDays() - Math.max(data.day(), 0));
    }

    /**
     * A ruler orders a conquest raid (GUI or /kingdom raid). source null = the strongest ready village of the kingdom.
     * Every rule is checked on the server, for the player's real UUID; the raid starts now when possible, otherwise the
     * order waits (for example until the target village is loaded) and expires after ORDER_LIFETIME.
     */
    public static Attempt order(ServerPlayer player, UUID targetId, UUID sourceId) {
        return order(player, targetId, sourceId, 0L, false);
    }

    public static Attempt order(ServerPlayer player, UUID targetId, UUID sourceId, long expectedCost) {
        return order(player, targetId, sourceId, expectedCost, false);
    }

    public static Attempt order(
            ServerPlayer player, UUID targetId, UUID sourceId, long expectedCost, boolean autoResolve) {
        ServerLevel level = player.serverLevel();
        var data = KingdomSavedData.get(level);
        ConquestService.reconcile(level);
        Kingdom kingdom = validate(player, targetId, sourceId);
        Village target = PoliticsService.village(level, targetId);
        Village source = sourceId != null ? PoliticsService.village(level, sourceId)
                                          : Military.bestSource(level, data, kingdom.id(), target);
        KingdomException.check(source != null, "millenairekingdoms.raid.no_source",
                "No village of your kingdom is ready to raid %s (raiders at home and enough strength are needed).",
                PoliticsService.name(target));
        if (com.millenairekingdoms.feudal.FeudalConfig.current().enabled()) {
            long today = Math.max(0L, data.day());
            var feudalData = com.millenairekingdoms.feudal.FeudalSavedData.get(level);
            long until = feudalData.villageRaidCooldownUntilDay(source.getId().uuid());
            if (until >= 0L && today < until) {
                throw new KingdomException("millenairekingdoms.raid.source_cooldown",
                        "%s is recovering from a recent raid defeat (%s day(s) remaining).",
                        PoliticsService.name(source), until - today);
            }
        }
        var quote = ExpeditionPricingService.quote(level, data, kingdom.id(), source, target, false);
        if (expectedCost > 0 && quote.cost() != expectedCost) {
            throw new KingdomException("millenairekingdoms.raid.price_changed",
                    "Expedition cost changed from %s to %s; confirm the updated price to launch.",
                    EconomyService.format(expectedCost), EconomyService.format(quote.cost()));
        }
        KingdomException.check(quote.treasuryKnown(), "millenairekingdoms.raid.treasury_unloaded",
                "Capital treasury storage is not loaded; cannot pay expedition cost of %s.",
                EconomyService.format(quote.cost()));
        KingdomException.check(quote.playerCanAfford(), "millenairekingdoms.raid.insufficient_funds",
                "Insufficient treasury: expedition costs %s, but only %s is spendable.",
                EconomyService.format(quote.cost()), EconomyService.format(quote.spendableTreasury()));
        UUID orderId = UUID.randomUUID();
        boolean capitalLoaded = com.millenairekingdoms.economy.TreasuryService.loaded(level, kingdom);
        var payments = new RoyalPaymentService(level);
        if (quote.cost() > 0) {
            if (capitalLoaded) {
                try {
                    payments.payPlayer(player, orderId, Purpose.EXPEDITION, orderId, quote.cost());
                } catch (IllegalStateException | IllegalArgumentException unavailable) {
                    throw new KingdomException("millenairekingdoms.raid.payment_failed",
                            "Could not pay expedition fee (%s): %s.", EconomyService.format(quote.cost()),
                            unavailable.getMessage());
                }
            } else {
                if (!com.millenairekingdoms.economy.TreasuryService.debitPendingPool(
                        level, data, kingdom.id(), quote.cost())) {
                    throw new KingdomException("millenairekingdoms.raid.insufficient_funds",
                            "Insufficient treasury: expedition costs %s, but only %s is spendable.",
                            EconomyService.format(quote.cost()),
                            EconomyService.format(
                                    com.millenairekingdoms.economy.TreasuryService.pendingPool(
                                            level, data, kingdom.id())));
                }
                com.millenairekingdoms.feudal.FeudalSavedData.get(level)
                        .putPendingExpeditionPayment(orderId, kingdom.id(), quote.cost());
            }
        }
        long now = level.getGameTime();
        RaidOrder order;
        try {
            order = data.addOrder(orderId, kingdom.id(), targetId, source.getId().uuid(), player.getUUID(), now, now,
                    now + ORDER_LIFETIME, quote.cost(), quote.strength());
            if (autoResolve) {
                data.setOrderAutoResolve(order.id(), true);
                order = data.order(order.id());
            }
        } catch (RuntimeException addFailed) {
            if (quote.cost() > 0) {
                if (capitalLoaded) {
                    payments.refundPlayer(player, orderId);
                } else {
                    com.millenairekingdoms.feudal.FeudalSavedData.get(level).removePendingExpeditionPayment(orderId);
                    com.millenairekingdoms.economy.TreasuryService.creditPendingPool(
                            level, data, kingdom.id(), quote.cost());
                }
            }
            throw addFailed;
        }
        Attempt attempt = attempt(level, data, order, AutonomyConfig.current());
        if (attempt.status() == Status.DROPPED) {
            data.removeOrder(order.id());
            refundOrder(level, data, order);
            throw new KingdomException("millenairekingdoms.raid.refused", "The raid cannot start: %s.",
                    com.millenairekingdoms.localization.PublicText.error(attempt.reason()));
        }
        if (attempt.status() == Status.WAITING)
            WAITING.put(order.id(), attempt.reason());
        return attempt;
    }

    /** Creates an NPC-governed paid expedition order after verifying reserve H >= C + R. */
    public static RaidOrder orderNpc(ServerLevel level, KingdomSavedData data, UUID kingdomId, UUID targetId,
            UUID sourceId, long dueGameTime, long expiresGameTime) {
        if (com.millenairekingdoms.feudal.FeudalConfig.current().enabled()) {
            var feudalData = com.millenairekingdoms.feudal.FeudalSavedData.get(level);
            long debt = feudalData.treasuryDebt(kingdomId);
            if (debt > 0L)
                throw new IllegalStateException("Kingdom treasury is in debt (" + debt + "); cannot launch expedition");
            if (feudalData.isVillageRaidOnCooldown(sourceId, Math.max(0L, data.day())))
                throw new IllegalStateException("Source village is recovering from a recent raid defeat");
        }
        Kingdom k = data.kingdom(kingdomId);
        if (k == null || k.fallen())
            throw new IllegalStateException("Kingdom is missing or fallen");
        Village target = PoliticsService.village(level, targetId);
        Village source = PoliticsService.village(level, sourceId);
        var quote = ExpeditionPricingService.quote(level, data, kingdomId, source, target, true);
        if (!quote.npcCanAfford())
            throw new IllegalStateException("NPC treasury does not cover expedition cost plus reserve");
        UUID orderId = UUID.randomUUID();
        boolean capitalLoaded = com.millenairekingdoms.economy.TreasuryService.loaded(level, k);
        var payments = new RoyalPaymentService(level);
        if (quote.cost() > 0) {
            if (capitalLoaded) {
                payments.payNpc(kingdomId, orderId, Purpose.EXPEDITION, orderId, quote.cost());
            } else {
                if (!com.millenairekingdoms.economy.TreasuryService.debitPendingPool(
                        level, data, kingdomId, quote.cost()))
                    throw new IllegalStateException("Pending treasury pool cannot cover expedition cost");
                com.millenairekingdoms.feudal.FeudalSavedData.get(level)
                        .putPendingExpeditionPayment(orderId, kingdomId, quote.cost());
            }
        }
        try {
            return data.addOrder(orderId, kingdomId, targetId, sourceId, null, level.getGameTime(), dueGameTime,
                    expiresGameTime, quote.cost(), quote.strength());
        } catch (RuntimeException addFailed) {
            if (quote.cost() > 0) {
                if (capitalLoaded) {
                    payments.refundNpc(kingdomId, orderId);
                } else {
                    com.millenairekingdoms.feudal.FeudalSavedData.get(level).removePendingExpeditionPayment(orderId);
                    com.millenairekingdoms.economy.TreasuryService.creditPendingPool(
                            level, data, kingdomId, quote.cost());
                }
            }
            throw addFailed;
        }
    }

    /**
     * Every rule of a ruler's order, without side effects (also used to show the screen's per-target status).
     * Returns the player's kingdom or throws the reason.
     */
    public static Kingdom validate(ServerPlayer player, UUID targetId, UUID sourceId) {
        ServerLevel level = player.serverLevel();
        var data = KingdomSavedData.get(level);
        Kingdom kingdom = PoliticsService.ruledKingdom(player);
        if (com.millenairekingdoms.feudal.FeudalConfig.current().enabled()) {
            long debt = com.millenairekingdoms.feudal.FeudalSavedData.get(level).treasuryDebt(kingdom.id());
            KingdomException.check(debt <= 0L, "millenairekingdoms.economy.in_debt",
                    "Treasury is in debt (%s); clear debt before ordering new expeditions.",
                    EconomyService.formatSigned(-debt));
        }
        Village target = PoliticsService.village(level, targetId);
        var type = target == null ? null : ModCultures.getVillageType(target.getVillageTypeId());
        KingdomException.check(type != null && !type.loneBuilding() && target.getTownhall() != null,
                "millenairekingdoms.raid.unknown_target", "Unknown target village.");
        KingdomException.check(!kingdom.id().equals(data.owner(targetId)), "millenairekingdoms.raid.own_village",
                "%s already belongs to your kingdom.", PoliticsService.name(target));
        var campaign =
                data.campaignFor(kingdom.id(), targetId); // War, capital and campaign rules, with their own messages.
        KingdomException.check(data.wins(campaign) < KingdomSavedData.requiredWins(campaign),
                "millenairekingdoms.raid.complete", "This conquest campaign is complete.");
        KingdomException.check(data.ordersOf(kingdom.id()).stream().allMatch(o -> o.source() != null),
                "millenairekingdoms.raid.kingdom_busy",
                "Your kingdom already has a conquest raid under way; wait until it ends.");
        KingdomException.check(
                data.orderAgainst(targetId) == null && !data.involves(targetId) && !Military.busy(target),
                "millenairekingdoms.raid.target_busy", "%s is already the target of a raid.",
                PoliticsService.name(target));
        long cooldown = cooldownLeft(data, targetId, AutonomyConfig.current());
        KingdomException.check(cooldown == 0, "millenairekingdoms.raid.cooldown",
                "%s was raided recently; wait %s more day(s).", PoliticsService.name(target), cooldown);
        if (sourceId != null) {
            Village source = PoliticsService.village(level, sourceId);
            KingdomException.check(source != null && kingdom.id().equals(data.owner(sourceId)),
                    "millenairekingdoms.raid.foreign_source", "The raiding village must belong to your kingdom.");
            KingdomException.check(!data.sourceBusy(sourceId), "millenairekingdoms.raid.source_busy",
                    "%s already has a conquest raid waiting or under way.", PoliticsService.name(source));
            if (com.millenairekingdoms.feudal.FeudalConfig.current().enabled()) {
                long today = Math.max(0L, data.day());
                long until = com.millenairekingdoms.feudal.FeudalSavedData.get(level)
                        .villageRaidCooldownUntilDay(sourceId);
                KingdomException.check(until < 0L || today >= until, "millenairekingdoms.raid.source_cooldown",
                        "%s is recovering from a recent raid defeat (%s day(s) remaining).",
                        PoliticsService.name(source), Math.max(1L, until - today));
            }
            String problem = Military.problem(data, source, target);
            KingdomException.check(problem == null, "millenairekingdoms.raid.source_not_ready", "%s is not ready: %s.",
                    PoliticsService.name(source), problem);
        } else
            KingdomException.check(Military.bestSource(level, data, kingdom.id(), target) != null,
                    "millenairekingdoms.raid.no_source",
                    "No village of your kingdom is ready to raid %s (raiders at home and enough strength are needed).",
                    PoliticsService.name(target));
        return kingdom;
    }

    /** Updates whether a waiting player order resolves automatically when arriving at an unloaded target. */
    public static boolean setAutoResolve(ServerPlayer player, boolean autoResolve) {
        return setAutoResolve(player, null, autoResolve);
    }

    public static boolean setAutoResolve(ServerPlayer player, UUID idOrTarget, boolean autoResolve) {
        var data = KingdomSavedData.get(player.serverLevel());
        Kingdom kingdom = PoliticsService.ruledKingdom(player);
        List<RaidOrder> matching = data.ordersOf(kingdom.id())
                .stream()
                .filter(o -> !o.byNpc())
                .filter(o -> idOrTarget == null || idOrTarget.equals(o.id()) || idOrTarget.equals(o.target()))
                .toList();
        KingdomException.check(!matching.isEmpty(), "millenairekingdoms.raid.no_order",
                "Your kingdom has no conquest raid waiting.");
        for (RaidOrder order : matching) {
            data.setOrderAutoResolve(order.id(), autoResolve);
        }
        return autoResolve;
    }

    private static Attempt resolveAutoPlayerBattle(ServerLevel level, KingdomSavedData data, RaidOrder order,
            Village source, Village target, KingdomSavedData.Campaign campaign) {
        int currentStrength = source.getVillageRaidingStrength();
        if (currentStrength <= 0)
            return Attempt.dropped("the raiding village no longer has available raiding strength");
        if (order.quotedCost() > 0 && currentStrength > order.quotedStrength()) {
            return Attempt.dropped(
                    "source raiding strength increased since quoting; place a new order at the updated cost");
        }
        int defense = Math.max(0, target.getVillageDefendingStrength());
        OpposedDice.Roll roll = defense == 0
                ? null
                : OpposedDice.roll(currentStrength, defense, level.getRandom(), StrategicCombatConfig.settings());
        boolean attackerWon = roll == null || roll.attackerWon();
        long tick = Math.max(1L, level.getGameTime());
        var raid = data.beginIdentified(
                source.getId().uuid(), order.target(), tick, order.issuer(), order.id(), order.id());
        if (attackerWon)
            data.recordVictory(raid);
        data.finish(data.raid(order.target()), KingdomSavedData.Outcome.LOST);
        var receipt = data.receipt(order.id());
        if (receipt != null && receipt.outcome() == KingdomSavedData.Outcome.WON) {
            com.millenairekingdoms.feudal.LoyaltyService.onRaidDefeat(
                    level, data, receipt.target(), receipt.transferred());
        } else if (!attackerWon) {
            com.millenairekingdoms.feudal.LoyaltyService.onAttackerRaidDefeat(level, data, source.getId().uuid());
        }
        com.millenairekingdoms.march.MarchService.finishArmy(level, order.id());
        acknowledgeOrderPayment(level, data, order);

        try {
            var facts = new HashMap<String, String>();
            facts.put("mode", "STRATEGIC_PLAYER_AUTO");
            facts.put("attackingStrength", Integer.toString(currentStrength));
            facts.put("defendingStrength", Integer.toString(defense));
            if (roll != null) {
                facts.put("attackerDie", Integer.toString(roll.attackDie()));
                facts.put("defenderDie", Integer.toString(roll.defenseDie()));
                facts.put("modifier", Integer.toString(roll.relativeModifier()));
            }
            UUID defenderOwner = data.owner(order.target());
            var realms = new java.util.ArrayList<com.millenairekingdoms.history.HistoryEvent.Realm>();
            if (defenderOwner != null && !defenderOwner.equals(order.kingdom())) {
                realms.add(com.millenairekingdoms.history.HistoryHooks.realm(
                        level, attackerWon ? order.kingdom() : defenderOwner));
                realms.add(com.millenairekingdoms.history.HistoryHooks.realm(
                        level, attackerWon ? defenderOwner : order.kingdom()));
            } else {
                realms.add(com.millenairekingdoms.history.HistoryHooks.realm(level, order.kingdom()));
            }
            var places = List.of(
                    com.millenairekingdoms.history.HistoryHooks.place(level, source.getId().uuid()),
                    com.millenairekingdoms.history.HistoryHooks.place(level, order.target()));
            com.millenairekingdoms.history.HistoryHooks.record(level,
                    com.millenairekingdoms.history.HistoryHooks.event(level,
                            com.millenairekingdoms.history.HistoryEvent.Kind.STRATEGIC_BATTLE,
                            "auto-assault:" + order.id(), realms, places, null, "", "PLAYER_AUTOMATIC_ASSAULT",
                            attackerWon ? "ATTACKER_VICTORY" : "DEFENDED", facts));
        } catch (RuntimeException failure) {
            LOGGER.warn("[Kingdoms] Auto-assault history {} not recorded: {}", order.id(), failure.getMessage());
        }

        if (attackerWon && receipt != null && receipt.transferred()) {
            tell(level, data, order,
                    Component.translatableWithFallback("millenairekingdoms.raid.auto_conquered",
                                     "[Kingdoms] Automatic assault succeeded: %s conquered %s (%s vs %s).",
                                     PoliticsService.name(source), PoliticsService.name(target), currentStrength,
                                     defense)
                            .withStyle(ChatFormatting.GOLD));
        } else if (attackerWon) {
            tell(level, data, order,
                    Component.translatableWithFallback("millenairekingdoms.raid.auto_won",
                                     "[Kingdoms] Automatic assault on %s succeeded (%s/%s victories, %s vs %s).",
                                     PoliticsService.name(target), data.wins(campaign),
                                     KingdomSavedData.requiredWins(campaign), currentStrength, defense)
                            .withStyle(ChatFormatting.GOLD));
        } else {
            tell(level, data, order,
                    Component.translatableWithFallback("millenairekingdoms.raid.auto_lost",
                                     "[Kingdoms] Automatic assault on %s was repelled by its defenders (%s vs %s).",
                                     PoliticsService.name(target), currentStrength, defense)
                            .withStyle(ChatFormatting.RED));
        }
        return new Attempt(Status.RESOLVED, "Automatic strategic battle resolved", null);
    }

    /** The ruler cancels the kingdom's waiting order, refunding any upfront expedition fee. */
    public static RaidOrder cancel(ServerPlayer player) {
        return cancel(player, null);
    }

    public static RaidOrder cancel(ServerPlayer player, UUID idOrTargetOrSource) {
        var level = player.serverLevel();
        var data = KingdomSavedData.get(level);
        Kingdom kingdom = PoliticsService.ruledKingdom(player);
        List<RaidOrder> orders = data.ordersOf(kingdom.id());
        RaidOrder order = idOrTargetOrSource == null
                ? (orders.isEmpty() ? null : orders.getLast())
                : orders.stream()
                          .filter(o -> idOrTargetOrSource.equals(o.id()) || idOrTargetOrSource.equals(o.target())
                                  || idOrTargetOrSource.equals(o.source()))
                          .findFirst()
                          .orElse(null);
        KingdomException.check(
                order != null, "millenairekingdoms.raid.no_order", "Your kingdom has no conquest raid waiting.");
        data.removeOrder(order.id());
        WAITING.remove(order.id());
        com.millenairekingdoms.march.MarchService.finishArmy(level, order.id());
        refundOrder(level, data, order);
        return order;
    }

    static void acknowledgeOrderPayment(ServerLevel level, KingdomSavedData data, RaidOrder order) {
        if (order.quotedCost() <= 0)
            return;
        if (com.millenairekingdoms.feudal.FeudalSavedData.get(level).removePendingExpeditionPayment(order.id())
                != null)
            return;
        Kingdom k = data.kingdom(order.kingdom());
        if (k == null)
            return;
        new RoyalPaymentService(level).acknowledgeExpedition(
                order.id(), order.kingdom(), k.capital(), order.issuer(), order.quotedCost());
    }

    static void refundOrder(ServerLevel level, KingdomSavedData data, RaidOrder order) {
        if (order.quotedCost() <= 0)
            return;
        var pendingRes = com.millenairekingdoms.feudal.FeudalSavedData.get(level)
                .removePendingExpeditionPayment(order.id());
        if (pendingRes != null) {
            com.millenairekingdoms.economy.TreasuryService.creditPendingPool(
                    level, data, pendingRes.kingdomId(), pendingRes.amountDeniers());
            return;
        }
        Kingdom k = data.kingdom(order.kingdom());
        if (k == null)
            return;
        try {
            new RoyalPaymentService(level).settleRetiredExpedition(
                    order.id(), order.kingdom(), k.capital(), order.issuer(), order.quotedCost(), true);
        } catch (RuntimeException deferred) {
            LOGGER.warn("[Kingdoms] Deferred refund for retired expedition {} ({}): {}", order.id(),
                    order.quotedCost(), deferred.getMessage());
        }
    }

    private static void reconcilePendingExpeditionPayments(ServerLevel level, KingdomSavedData data) {
        var feudalData = com.millenairekingdoms.feudal.FeudalSavedData.get(level);
        for (var res : feudalData.allPendingExpeditionPayments()) {
            if (data.order(res.orderId()) != null)
                continue;
            boolean launched = data.activeRaids().stream().anyMatch(r -> r.id().equals(res.orderId()))
                    || data.receipt(res.orderId()) != null;
            if (!launched) {
                try {
                    var op = new StrategicBattleStore(level).read(res.orderId());
                    launched = op != null && op.status() != StrategicBattleStore.Status.ABORTED;
                } catch (RuntimeException ignored) {
                }
            }
            feudalData.removePendingExpeditionPayment(res.orderId());
            if (!launched) {
                com.millenairekingdoms.economy.TreasuryService.creditPendingPool(
                        level, data, res.kingdomId(), res.amountDeniers());
            }
        }
    }

    private static String targetName(ServerLevel level, RaidOrder order) {
        Village v = PoliticsService.village(level, order.target());
        return v == null ? order.target().toString() : PoliticsService.name(v);
    }
    /** The issuing player, or for an NPC order nobody (its kingdom has no ruler by definition). */
    private static void tell(ServerLevel level, KingdomSavedData data, RaidOrder order, Component message) {
        if (order.issuer() == null)
            return;
        var player = level.getServer().getPlayerList().getPlayer(order.issuer());
        if (player != null)
            com.millenairekingdoms.localization.PublicText.send(player, message);
    }
    static List<RaidOrder> of(KingdomSavedData data, UUID kingdom) {
        return data.orders().stream().filter(o -> o.kingdom().equals(kingdom)).toList();
    }
}
