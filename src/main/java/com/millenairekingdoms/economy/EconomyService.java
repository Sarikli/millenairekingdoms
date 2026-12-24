package com.millenairekingdoms.economy;

import com.millenairekingdoms.kingdom.KingdomSavedData;
import com.millenairekingdoms.kingdom.KingdomSavedData.Kingdom;
import com.millenairekingdoms.politics.PoliticsService;
import com.mojang.logging.LogUtils;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.ChestBlock;
import org.millenaire.building.BuildingInstance;
import org.millenaire.building.BuildingInventory;
import org.millenaire.item.ModItems;
import org.millenaire.item.MoneyHelper;
import org.millenaire.village.Village;
import org.slf4j.Logger;

/**
 * Daily kingdom income paid in Millénaire's own coins into the capital town hall's existing storage.
 * No currency, treasury block or inventory of its own: earned but not yet stored deniers wait in the kingdom ledger.
 */
public final class EconomyService {
    private static final Logger LOGGER = LogUtils.getLogger();
    /** One attached village yields its town hall level times 4 deniers per Minecraft day. */
    public static final int DENIERS_PER_LEVEL = 4;
    public static final long DAY_TICKS = 24000L;
    /**
     * Upper bound per coin type and delivery, so a large backlog is stored over several attempts without int overflow.
     */
    private static final int MAX_COINS_PER_DELIVERY = 100_000;
    private record Coin(int value, java.util.function.Supplier<? extends Item> item) {}
    /** Millénaire 9.0.2 MoneyHelper denominations: denier d'or 4096, denier d'argent 64, denier 1. */
    private static final List<Coin> COINS = List.of(new Coin(MoneyHelper.OR_VALUE, ModItems.DENIER_OR),
            new Coin(MoneyHelper.ARGENT_VALUE, ModItems.DENIER_ARGENT), new Coin(1, ModItems.DENIER));

    private EconomyService() {}

    /**
     * The town hall's development level as Millénaire stores it, counted from 1: BuildingInstance.getLevel() is the
     * 0-based plan level (0 = first construction). A COMPLETE town hall at plan level n stands at level n+1; one
     * UPGRADING to plan level n still stands at its completed level n; a town hall still planned or under first
     * construction counts 0.
     */
    public static int centerLevel(Village village) {
        BuildingInstance townhall = village == null ? null : village.getTownhall();
        if (townhall == null)
            return 0;
        return switch (townhall.getStatus()) {
            case COMPLETE -> townhall.getLevel() + 1;
            case UPGRADING -> Math.max(0, townhall.getLevel());
            default -> 0;
        };
    }

    public record VillageUpkeepBreakdown(long base, long distance, long unrest, long foreign, long rawTotal,
            long afterProsperity) {
        public static final VillageUpkeepBreakdown ZERO = new VillageUpkeepBreakdown(0L, 0L, 0L, 0L, 0L, 0L);
    }

    public record DailyBudget(long grossIncome, long tributeWithheld, long obligationsWithheld, long villageUpkeep,
            long roadUpkeep, long totalUpkeep, long netDaily, UUID topDeficitVillageId, long topDeficitVillageNet,
            String topDeficitReason) {}

    /**
     * Income of an active, living kingdom: net daily income clamped at zero for callers expecting non-negative income
     * (such as reserve floors). Use {@link #dailyBudget} to inspect structural deficits.
     */
    public static long dailyIncome(ServerLevel level, KingdomSavedData data, UUID kingdomId) {
        var feudalCfg = com.millenairekingdoms.feudal.FeudalConfig.current();
        var feudalData = feudalCfg.enabled() ? com.millenairekingdoms.feudal.FeudalSavedData.get(level) : null;
        return dailyIncome(level, data, feudalData, kingdomId);
    }

    public static long dailyIncome(ServerLevel level, KingdomSavedData data,
            com.millenairekingdoms.feudal.FeudalSavedData feudalData, UUID kingdomId) {
        return Math.max(0L, dailyBudget(level, data, feudalData, kingdomId).netDaily());
    }

    /** Full daily income vs structural upkeep breakdown (can yield negative {@code netDaily}). */
    public static DailyBudget dailyBudget(ServerLevel level, KingdomSavedData data, UUID kingdomId) {
        var feudalCfg = com.millenairekingdoms.feudal.FeudalConfig.current();
        var feudalData = feudalCfg.enabled() ? com.millenairekingdoms.feudal.FeudalSavedData.get(level) : null;
        return dailyBudget(level, data, feudalData, kingdomId);
    }

    public static DailyBudget dailyBudget(ServerLevel level, KingdomSavedData data,
            com.millenairekingdoms.feudal.FeudalSavedData feudalData, UUID kingdomId) {
        Kingdom kingdom = data == null || kingdomId == null ? null : data.kingdom(kingdomId);
        if (kingdom == null || kingdom.fallen() || !kingdom.active())
            return new DailyBudget(0L, 0L, 0L, 0L, 0L, 0L, 0L, null, 0L, "");
        var roadCfg = com.millenairekingdoms.roads.RoadConfig.current();
        java.util.Set<UUID> connected = roadCfg.enabled()
                ? com.millenairekingdoms.roads.RoadSavedData.get(level).connectedToCapital(data, kingdomId)
                : java.util.Set.of();
        var feudalCfg = com.millenairekingdoms.feudal.FeudalConfig.current();
        long day = Math.max(0L, data.day());

        long gross = 0L;
        long villageUpkeep = 0L;
        UUID topDeficitVillageId = null;
        long topDeficitVillageNet = 0L;
        String topDeficitReason = "";

        for (UUID member : data.members(kingdomId)) {
            long mIncome = memberDailyIncome(level, data, kingdom, member, connected, roadCfg, feudalData, feudalCfg);
            gross += mIncome;
            if (feudalCfg.enabled() && !member.equals(kingdom.capital())) {
                VillageUpkeepBreakdown ub = villageDailyUpkeep(level, data, feudalData, kingdomId, member, day, feudalCfg);
                villageUpkeep += ub.afterProsperity();
                long mNet = mIncome - ub.afterProsperity();
                if (mNet < topDeficitVillageNet) {
                    topDeficitVillageNet = mNet;
                    topDeficitVillageId = member;
                    if (ub.distance() > 0L && ub.unrest() > 0L)
                        topDeficitReason = "distant_unrest";
                    else if (ub.unrest() > 0L)
                        topDeficitReason = "unrest";
                    else if (ub.foreign() > 0L)
                        topDeficitReason = "foreign";
                    else if (ub.distance() > 0L)
                        topDeficitReason = "distant";
                    else
                        topDeficitReason = "admin";
                }
            }
        }

        long tributeWithheld = 0L;
        long obligationsWithheld = 0L;
        if (feudalCfg.enabled() && feudalData != null && gross > 0L) {
            tributeWithheld = com.millenairekingdoms.feudal.VassalService.dailyTributeWithheld(
                    data, feudalData, kingdomId, gross);
            long afterTribute = Math.max(0L, gross - tributeWithheld);
            obligationsWithheld = com.millenairekingdoms.feudal.FeudalDiplomacyService.dailyObligationWithheld(
                    data, feudalData, kingdomId, afterTribute);
        }
        long roadUpkeep = com.millenairekingdoms.roads.RoadService.kingdomRoadDailyUpkeep(level, data, kingdomId);
        long totalUpkeep = villageUpkeep + roadUpkeep;
        long netDaily = gross - tributeWithheld - obligationsWithheld - totalUpkeep;
        if (topDeficitVillageId == null && roadUpkeep > 0L && netDaily < 0L) {
            topDeficitReason = "road";
        }
        return new DailyBudget(gross, tributeWithheld, obligationsWithheld, villageUpkeep, roadUpkeep, totalUpkeep,
                netDaily, topDeficitVillageId, topDeficitVillageNet, topDeficitReason);
    }

    /** Daily administrative and garrison upkeep for one member village (zero for the capital). */
    public static VillageUpkeepBreakdown villageDailyUpkeep(ServerLevel level, KingdomSavedData data,
            com.millenairekingdoms.feudal.FeudalSavedData feudalData, UUID kingdomId, UUID member, long currentDay,
            com.millenairekingdoms.feudal.FeudalConfig.Settings cfg) {
        if (cfg == null || !cfg.enabled() || data == null || kingdomId == null || member == null)
            return VillageUpkeepBreakdown.ZERO;
        Kingdom kingdom = data.kingdom(kingdomId);
        if (kingdom == null || kingdom.fallen() || member.equals(kingdom.capital()))
            return VillageUpkeepBreakdown.ZERO;
        var ctx = com.millenairekingdoms.feudal.AuthorityService.resolveSeat(level, data, feudalData, kingdomId, member);
        double auth = com.millenairekingdoms.feudal.AuthorityService.authority(ctx, cfg);
        var state = com.millenairekingdoms.feudal.LoyaltyService.effectiveState(data, feudalData, kingdomId, member, cfg);

        long base = cfg.villageBaseUpkeep();
        long distance = Math.round((1.0 - auth) * cfg.villageMaxDistanceUpkeep());
        long unrest = state.loyalty() < cfg.criticalUnrestThreshold()
                ? cfg.villageCriticalUnrestUpkeep()
                : (state.loyalty() < cfg.unrestThreshold() ? cfg.villageUnrestUpkeep() : 0L);
        int reqDays = Math.max(1, cfg.integrationRequiredDays());
        long foreign = (!ctx.sameCulture() && state.integrationDays() < reqDays) ? cfg.villageForeignUpkeep() : 0L;
        long rawTotal = base + distance + unrest + foreign;
        long afterProsperity = Math.round(rawTotal * state.prosperityTier().upkeepMultiplier());
        return new VillageUpkeepBreakdown(base, distance, unrest, foreign, rawTotal, afterProsperity);
    }

    /** Gross daily income before subtracting any vassal tribute owed to a suzerain. */
    public static long grossDailyIncome(ServerLevel level, KingdomSavedData data, UUID kingdomId) {
        var feudalCfg = com.millenairekingdoms.feudal.FeudalConfig.current();
        var feudalData = feudalCfg.enabled() ? com.millenairekingdoms.feudal.FeudalSavedData.get(level) : null;
        return grossDailyIncome(level, data, feudalData, kingdomId);
    }

    public static long grossDailyIncome(ServerLevel level, KingdomSavedData data,
            com.millenairekingdoms.feudal.FeudalSavedData feudalData, UUID kingdomId) {
        Kingdom kingdom = data.kingdom(kingdomId);
        if (kingdom == null || kingdom.fallen() || !kingdom.active())
            return 0;
        var roadCfg = com.millenairekingdoms.roads.RoadConfig.current();
        java.util.Set<UUID> connected = roadCfg.enabled()
                ? com.millenairekingdoms.roads.RoadSavedData.get(level).connectedToCapital(data, kingdomId)
                : java.util.Set.of();
        var feudalCfg = com.millenairekingdoms.feudal.FeudalConfig.current();
        long income = 0;
        for (UUID member : data.members(kingdomId)) {
            income += memberDailyIncome(level, data, kingdom, member, connected, roadCfg, feudalData, feudalCfg);
        }
        return income;
    }

    /** Daily denier contribution of a single member village to its kingdom, scaled by feudal tax efficiency. */
    public static long memberDailyIncome(ServerLevel level, KingdomSavedData data, UUID kingdomId, UUID member) {
        var feudalCfg = com.millenairekingdoms.feudal.FeudalConfig.current();
        var feudalData = feudalCfg.enabled() ? com.millenairekingdoms.feudal.FeudalSavedData.get(level) : null;
        return memberDailyIncome(level, data, feudalData, kingdomId, member);
    }

    public static long memberDailyIncome(ServerLevel level, KingdomSavedData data,
            com.millenairekingdoms.feudal.FeudalSavedData feudalData, UUID kingdomId, UUID member) {
        Kingdom kingdom = data == null || kingdomId == null ? null : data.kingdom(kingdomId);
        if (kingdom == null || kingdom.fallen() || !kingdom.active() || !kingdomId.equals(data.owner(member)))
            return 0L;
        var roadCfg = com.millenairekingdoms.roads.RoadConfig.current();
        java.util.Set<UUID> connected = roadCfg.enabled()
                ? com.millenairekingdoms.roads.RoadSavedData.get(level).connectedToCapital(data, kingdomId)
                : java.util.Set.of();
        var feudalCfg = com.millenairekingdoms.feudal.FeudalConfig.current();
        return memberDailyIncome(level, data, kingdom, member, connected, roadCfg, feudalData, feudalCfg);
    }

    public static long memberDailyIncome(ServerLevel level, KingdomSavedData data, Kingdom kingdom, UUID member,
            java.util.Set<UUID> connected, com.millenairekingdoms.roads.RoadConfig.Settings roadCfg,
            com.millenairekingdoms.feudal.FeudalSavedData feudalData,
            com.millenairekingdoms.feudal.FeudalConfig.Settings feudalCfg) {
        Village village = PoliticsService.village(level, member);
        long raw = (long) centerLevel(village) * DENIERS_PER_LEVEL
                + (connected.contains(member) ? roadCfg.connectedVillageDailyBonus() : 0L);
        boolean mobilized = data.sourceBusy(member)
                || (village != null && com.millenairekingdoms.autonomy.Military.busy(village));
        if (feudalCfg == null || !feudalCfg.enabled() || kingdom == null || member.equals(kingdom.capital()))
            return mobilized ? Math.round(raw * 0.5) : raw;
        double eff = com.millenairekingdoms.feudal.AuthorityService.taxEfficiency(
                level, data, feudalData, kingdom.id(), member, Math.max(0L, data.day()), feudalCfg);
        var vState = com.millenairekingdoms.feudal.LoyaltyService.effectiveState(
                data, feudalData, kingdom.id(), member, feudalCfg);
        long computed = Math.round(raw * eff * vState.prosperityTier().taxMultiplier());
        return mobilized ? Math.round(computed * 0.5) : computed;
    }

    /**
     * Pays day once: every active kingdom's income (rulers or NPC leaders alike) is booked with the day marker in one
     * ledger change, then stored. Returns false, paying nothing, for a day that already ran, an earlier day, or a
     * restart.
     */
    public static boolean runDay(ServerLevel level, KingdomSavedData data, long day) {
        if (day <= data.day())
            return false;
        var feudalCfg = com.millenairekingdoms.feudal.FeudalConfig.current();
        var feudalData = feudalCfg.enabled() ? com.millenairekingdoms.feudal.FeudalSavedData.get(level) : null;
        Map<UUID, Long> income = new HashMap<>();
        Map<UUID, Long> debtPaydowns = new HashMap<>();
        Map<UUID, DailyBudget> deficits = new HashMap<>();
        for (Kingdom kingdom : data.kingdoms()) {
            if (!kingdom.active() || kingdom.fallen())
                continue;
            DailyBudget budget = dailyBudget(level, data, feudalData, kingdom.id());
            if (budget.netDaily() >= 0L) {
                long debt = feudalData != null ? feudalData.treasuryDebt(kingdom.id()) : 0L;
                long payDebt = Math.min(debt, budget.netDaily());
                if (payDebt > 0L)
                    debtPaydowns.put(kingdom.id(), payDebt);
                income.put(kingdom.id(), budget.netDaily() - payDebt);
            } else {
                income.put(kingdom.id(), 0L);
                deficits.put(kingdom.id(), budget);
            }
        }
        if (!data.startDay(day, income))
            return false;
        if (feudalData != null) {
            debtPaydowns.forEach(feudalData::reduceTreasuryDebt);
            deficits.forEach((kingdomId, budget) -> settleDeficit(level, data, feudalData, kingdomId, budget, day));
        }
        income.forEach((k, v) -> {
            if (v > 0)
                LOGGER.info("Kingdom {} earned {} deniers on day {}.", data.kingdom(k).name(), v, day);
        });
        deliverAll(level, data);
        return true;
    }

    private static void settleDeficit(ServerLevel level, KingdomSavedData data,
            com.millenairekingdoms.feudal.FeudalSavedData feudalData, UUID kingdomId, DailyBudget budget, long day) {
        Kingdom kingdom = data.kingdom(kingdomId);
        if (kingdom == null || kingdom.fallen())
            return;
        long remaining = -budget.netDaily();
        if (remaining <= 0L)
            return;
        long fromOwed = Math.min(remaining, data.owed(kingdomId));
        if (fromOwed > 0L) {
            data.delivered(kingdomId, fromOwed);
            remaining -= fromOwed;
        }
        if (remaining > 0L) {
            long fromCrownOwed = Math.min(remaining, feudalData.crownOwed(kingdomId));
            if (fromCrownOwed > 0L) {
                feudalData.consumeCrownOwed(kingdomId, fromCrownOwed);
                remaining -= fromCrownOwed;
            }
        }
        if (remaining > 0L) {
            long fromChest = TreasuryService.deductFromStorage(level, kingdom, remaining);
            remaining -= fromChest;
        }
        if (remaining > 0L) {
            long prevDebt = feudalData.treasuryDebt(kingdomId);
            feudalData.addTreasuryDebt(kingdomId, remaining);
            long newDebt = feudalData.treasuryDebt(kingdomId);
            if (prevDebt == 0L && newDebt > 0L) {
                String sourceLabel;
                if (budget.topDeficitVillageId() != null) {
                    Village topV = PoliticsService.village(level, budget.topDeficitVillageId());
                    String vName = topV == null
                            ? budget.topDeficitVillageId().toString().substring(0, 8)
                            : PoliticsService.name(topV);
                    sourceLabel = vName + " (" + formatSigned(budget.topDeficitVillageNet()) + ", "
                            + budget.topDeficitReason() + ")";
                } else if ("road".equals(budget.topDeficitReason())) {
                    sourceLabel = "Royal Roads (-" + format(budget.roadUpkeep()) + ")";
                } else {
                    sourceLabel = "upkeep";
                }
                PoliticsService.notifyRuler(level, kingdomId,
                        net.minecraft.network.chat.Component.translatableWithFallback(
                                "millenairekingdoms.economy.deficit_entered",
                                "[Kingdoms] Treasury is now in debt (%s) on day %s! Daily net: %s | Top drain: %s",
                                formatSigned(-newDebt), day, formatSigned(budget.netDaily()), sourceLabel)
                                .withStyle(net.minecraft.ChatFormatting.RED));
            }
        }
        LOGGER.info("Kingdom {} ran a daily deficit of {} on day {} (unpaid debt added: {}).",
                kingdom.name(), -budget.netDaily(), day, remaining);
    }

    public static void deliverAll(ServerLevel level, KingdomSavedData data) {
        for (UUID kingdom : List.copyOf(data.owed().keySet()))
            deliver(level, data, kingdom);
    }

    /**
     * Moves a kingdom's undelivered income into its capital town hall's chests as coins, largest first. Millénaire's
     * BuildingInventory.add skips unloaded chests and reports what really fit; only that is booked as delivered,
     * so a full or unloaded storage keeps the rest owed and nothing is created twice or lost.
     */
    public static long deliver(ServerLevel level, KingdomSavedData data, UUID kingdomId) {
        long owed = data.owed(kingdomId);
        Kingdom kingdom = data.kingdom(kingdomId);
        if (owed <= 0 || kingdom == null || kingdom.fallen())
            return 0;
        BuildingInventory storage = storage(level, kingdom);
        if (storage == null)
            return 0;
        long delivered = deliverCoinsToStorage(level, storage, owed);
        if (delivered == 0)
            return 0;
        data.delivered(kingdomId, delivered);
        long remaining = owed - delivered;
        LOGGER.info("Kingdom {}: {} deniers placed in the capital storage ({} still owed).", kingdom.name(), delivered,
                remaining);
        return delivered;
    }

    /** Places up to {@code amount} deniers as Millénaire coins into {@code storage} without forcing unloaded chunks. */
    public static long deliverCoinsToStorage(ServerLevel level, BuildingInventory storage, long amount) {
        if (level == null || storage == null || amount <= 0L)
            return 0L;
        long remaining = amount;
        for (Coin coin : COINS) {
            int want = (int) Math.min(remaining / coin.value(), MAX_COINS_PER_DELIVERY);
            if (want > 0)
                remaining -= (long) storage.add(level, coin.item().get(), want) * coin.value();
        }
        long delivered = amount - remaining;
        if (delivered > 0L)
            markChanged(level, storage);
        return delivered;
    }

    /** The capital's existing Millénaire town hall storage, or null when the village or its storage is unavailable. */
    public static BuildingInventory storage(ServerLevel level, Kingdom kingdom) {
        Village capital = PoliticsService.village(level, kingdom.capital());
        BuildingInstance townhall = capital == null ? null : capital.getTownhall();
        return townhall == null ? null : townhall.getInventory();
    }

    public static String format(long deniers) {
        return MoneyHelper.formatPrice((int) Math.min(Integer.MAX_VALUE, Math.max(0L, deniers)));
    }

    public static String formatSigned(long deniers) {
        if (deniers < 0L)
            return "-" + MoneyHelper.formatPrice((int) Math.min(Integer.MAX_VALUE, -deniers));
        return MoneyHelper.formatPrice((int) Math.min(Integer.MAX_VALUE, deniers));
    }

    /** Container edits through ItemStack.grow do not mark the chest's chunk for saving by themselves. */
    public static void markChanged(ServerLevel level, BuildingInventory storage) {
        for (BlockPos pos : storage.getChestPositions()) {
            if (!level.isLoaded(pos))
                continue;
            var state = level.getBlockState(pos);
            if (state.getBlock() instanceof ChestBlock chest) {
                var container = ChestBlock.getContainer(chest, state, level, pos, true);
                if (container != null)
                    container.setChanged();
            }
        }
    }
}
