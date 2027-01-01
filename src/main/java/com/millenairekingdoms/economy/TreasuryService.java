package com.millenairekingdoms.economy;

import com.millenairekingdoms.feudal.FeudalConfig;
import com.millenairekingdoms.feudal.FeudalSavedData;
import com.millenairekingdoms.kingdom.KingdomSavedData;
import com.millenairekingdoms.kingdom.KingdomSavedData.Kingdom;
import com.millenairekingdoms.politics.PoliticsService;
import com.millenairekingdoms.util.KingdomException;
import com.mojang.logging.LogUtils;
import java.util.List;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.NonNullList;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import org.millenaire.building.BuildingInstance;
import org.millenaire.building.BuildingInventory;
import org.millenaire.item.ModItems;
import org.millenaire.item.MoneyHelper;
import org.millenaire.village.Village;
import org.slf4j.Logger;

/**
 * Package G: the ruler takes real Millénaire coins out of the capital town hall's own storage (the chests the daily
 * income fills). No virtual treasury, no new currency, no new chest: the coins are removed with Millénaire's
 * BuildingInventory.remove and handed over as the same coin items. Only the three loose coin items are touched, never
 * other goods, and the town hall's chests stay locked as Millénaire decides. Everything runs synchronously on the
 * server thread: a request first checks the stock and the player's free inventory space, then removes, then gives; a
 * shortfall is rolled back, so no request can lose or duplicate coins, and two requests can only run one after the
 * other.
 */
public final class TreasuryService {
    private static final Logger LOGGER = LogUtils.getLogger();
    /** Same reach as Millénaire's own village interaction and the claim rule. */
    public static final double REACH = PoliticsService.CAPITAL_REACH;

    /** Loose coins in the storage: denier d'or (4096), denier d'argent (64), denier (1). */
    public record Coins(int gold, int silver, int bronze) {
        public long value() {
            return (long) gold * MoneyHelper.OR_VALUE + (long) silver * MoneyHelper.ARGENT_VALUE + bronze;
        }
    }

    private TreasuryService() {}

    static Item gold() {
        return ModItems.DENIER_OR.get();
    }
    static Item silver() {
        return ModItems.DENIER_ARGENT.get();
    }
    static Item bronze() {
        return ModItems.DENIER.get();
    }

    public static BuildingInventory storage(ServerLevel level, Kingdom kingdom) {
        return EconomyService.storage(level, kingdom);
    }

    /**
     * Whether every chest of the capital's town hall storage is loaded, so that the scan below sees the whole stock.
     */
    public static boolean loaded(ServerLevel level, Kingdom kingdom) {
        BuildingInventory storage = storage(level, kingdom);
        return storage != null && storage.getChestPositions().stream().allMatch(level::isLoaded);
    }

    /** The coins in the capital's loaded town hall chests right now (Millénaire's own scan). */
    public static Coins stored(ServerLevel level, Kingdom kingdom) {
        BuildingInventory storage = storage(level, kingdom);
        if (storage == null)
            return new Coins(0, 0, 0);
        var contents = storage.scanChests(level);
        return new Coins(contents.getOrDefault(gold(), 0), contents.getOrDefault(silver(), 0),
                contents.getOrDefault(bronze(), 0));
    }

    /**
     * The coins that pay exactly amount from this stock (largest first; each value divides the next, so this finds a
     * way whenever one exists), or null.
     */
    public static Coins change(Coins stock, long amount) {
        if (amount <= 0)
            return null;
        int g = (int) Math.min(stock.gold, amount / MoneyHelper.OR_VALUE);
        long rest = amount - (long) g * MoneyHelper.OR_VALUE;
        int s = (int) Math.min(stock.silver, rest / MoneyHelper.ARGENT_VALUE);
        rest -= (long) s * MoneyHelper.ARGENT_VALUE;
        if (rest > stock.bronze)
            return null;
        return new Coins(g, s, (int) rest);
    }
    /** The largest amount at most `amount` that the stock can pay exactly. */
    public static long payable(Coins stock, long amount) {
        long want = Math.min(amount, stock.value());
        int g = (int) Math.min(stock.gold, want / MoneyHelper.OR_VALUE);
        long rest = want - (long) g * MoneyHelper.OR_VALUE;
        int s = (int) Math.min(stock.silver, rest / MoneyHelper.ARGENT_VALUE);
        rest -= (long) s * MoneyHelper.ARGENT_VALUE;
        return (long) g * MoneyHelper.OR_VALUE + (long) s * MoneyHelper.ARGENT_VALUE + Math.min(rest, stock.bronze);
    }

    /**
     * Plans coins to remove to cover at least {@code amount} (exact when possible, otherwise breaking the smallest
     * available higher denomination coin). Returns null if total stock value is less than {@code amount}.
     */
    public static Coins planCoinsWithChange(Coins stock, long amount) {
        if (amount <= 0L || stock.value() < amount)
            return null;
        Coins exact = change(stock, amount);
        if (exact != null)
            return exact;
        int g = (int) Math.min(stock.gold, amount / MoneyHelper.OR_VALUE);
        long rest = amount - (long) g * MoneyHelper.OR_VALUE;
        int s = (int) Math.min(stock.silver, rest / MoneyHelper.ARGENT_VALUE);
        rest -= (long) s * MoneyHelper.ARGENT_VALUE;
        int b = (int) Math.min(stock.bronze, rest);
        rest -= b;
        if (rest > 0L) {
            if (stock.silver - s > 0) {
                s += 1;
                b = 0;
            } else if (stock.gold - g > 0) {
                g += 1;
                s = 0;
                b = 0;
            } else {
                return null;
            }
        }
        return new Coins(g, s, b);
    }

    /** Splits an amount into canonical largest-first denominations (gold, silver, bronze). */
    public static Coins splitDeniers(long amount) {
        if (amount <= 0L)
            return new Coins(0, 0, 0);
        int g = (int) Math.min(Integer.MAX_VALUE, amount / MoneyHelper.OR_VALUE);
        long rest = amount - (long) g * MoneyHelper.OR_VALUE;
        int s = (int) (rest / MoneyHelper.ARGENT_VALUE);
        rest -= (long) s * MoneyHelper.ARGENT_VALUE;
        return new Coins(g, s, (int) rest);
    }

    /**
     * Deducts up to {@code amount} deniers in real coins from the capital town hall's loaded storage.
     * Breaks larger coins when needed and returns any change back into storage (or crownOwed if chests are full).
     * Never loads chunks and rolls back cleanly if chest contents change mid-operation.
     */
    public static long deductFromStorage(ServerLevel level, Kingdom kingdom, long amount) {
        if (level == null || kingdom == null || kingdom.fallen() || amount <= 0L)
            return 0L;
        if (!level.getServer().isSameThread() || !loaded(level, kingdom))
            return 0L;
        BuildingInventory storage = storage(level, kingdom);
        if (storage == null)
            return 0L;
        Coins stock = stored(level, kingdom);
        long target = Math.min(amount, stock.value());
        if (target <= 0L)
            return 0L;
        Coins take = planCoinsWithChange(stock, target);
        if (take == null)
            return 0L;
        int[] want = {take.gold, take.silver, take.bronze};
        Item[] items = {gold(), silver(), bronze()};
        int[] removed = new int[3];
        for (int i = 0; i < 3; i++) {
            if (want[i] <= 0)
                continue;
            removed[i] = storage.remove(level, items[i], want[i]);
            if (removed[i] < want[i]) {
                for (int j = 0; j <= i; j++)
                    if (removed[j] > 0)
                        storage.add(level, items[j], removed[j]);
                EconomyService.markChanged(level, storage);
                return 0L;
            }
        }
        long changeBack = take.value() - target;
        if (changeBack > 0L) {
            long returned = EconomyService.deliverCoinsToStorage(level, storage, changeBack);
            long unreturned = changeBack - returned;
            if (unreturned > 0L)
                FeudalSavedData.get(level).addCrownOwed(kingdom.id(), unreturned);
        }
        EconomyService.markChanged(level, storage);
        return target;
    }

    /**
     * Unified kingdom balance: stored loaded capital coins + pending deliveries - treasury debt.
     * Negative values indicate net crown debt.
     */
    public static long netTreasuryBalance(
            ServerLevel level, KingdomSavedData data, FeudalSavedData feudalData, UUID kingdomId) {
        Kingdom k = data == null || kingdomId == null ? null : data.kingdom(kingdomId);
        long debt = (feudalData != null && FeudalConfig.current().enabled()) ? feudalData.treasuryDebt(kingdomId) : 0L;
        long pending = (data != null ? data.owed(kingdomId) : 0L)
                + (feudalData != null ? feudalData.crownOwed(kingdomId) : 0L);
        long stored = (k != null && !k.fallen() && loaded(level, k)) ? stored(level, k).value() : 0L;
        return stored + pending - debt;
    }

    /** Total genuinely earned pending tax and crown deliveries available when the capital chunk is unloaded. */
    public static long pendingPool(ServerLevel level, KingdomSavedData data, UUID kingdomId) {
        if (level == null || data == null || kingdomId == null)
            return 0L;
        long owed = data.owed(kingdomId);
        long crown = FeudalConfig.current().enabled() ? FeudalSavedData.get(level).crownOwed(kingdomId) : 0L;
        long sum = owed + crown;
        return sum < 0L ? Long.MAX_VALUE : sum;
    }

    /** Atomically debits {@code amount} from owed tax first and then crownOwed without loading chunks. */
    public static boolean debitPendingPool(ServerLevel level, KingdomSavedData data, UUID kingdomId, long amount) {
        if (level == null || !level.getServer().isSameThread() || data == null || kingdomId == null || amount <= 0L)
            return false;
        if (pendingPool(level, data, kingdomId) < amount)
            return false;
        long fromOwed = Math.min(amount, data.owed(kingdomId));
        if (fromOwed > 0L)
            data.delivered(kingdomId, fromOwed);
        long rem = amount - fromOwed;
        if (rem > 0L)
            FeudalSavedData.get(level).consumeCrownOwed(kingdomId, rem);
        return true;
    }

    /** Refunds deniers back to the kingdom's undelivered treasury pool (delivered physically when capital loads). */
    public static void creditPendingPool(ServerLevel level, KingdomSavedData data, UUID kingdomId, long amount) {
        if (level == null || data == null || kingdomId == null || amount <= 0L)
            return;
        data.creditOwed(kingdomId, amount);
    }

    public record DepositResult(long deposited, long debtCleared, long storedOrOwed) {}

    /** Scans the player's main inventory for loose Millenaire coins. */
    public static Coins playerCoins(ServerPlayer player) {
        int g = 0;
        int s = 0;
        int b = 0;
        Item gi = gold();
        Item si = silver();
        Item bi = bronze();
        for (ItemStack stack : player.getInventory().items) {
            if (stack.isEmpty())
                continue;
            if (stack.getItem() == gi)
                g += stack.getCount();
            else if (stack.getItem() == si)
                s += stack.getCount();
            else if (stack.getItem() == bi)
                b += stack.getCount();
        }
        return new Coins(g, s, b);
    }

    /**
     * Deposits real deniers from the ruler's inventory into the kingdom treasury.
     * Clears treasury debt first; any surplus goes into loaded capital storage or pending crown deliveries.
     */
    public static DepositResult deposit(ServerPlayer player, long amount) {
        ServerLevel level = player.serverLevel();
        KingdomException.check(level.getServer().isSameThread(), "millenairekingdoms.treasury.thread",
                "Treasury actions run on the server thread.");
        Kingdom kingdom = PoliticsService.ruledKingdom(player);
        KingdomException.check(amount > 0 && amount <= Integer.MAX_VALUE, "millenairekingdoms.treasury.amount",
                "Choose an amount of at least one denier.");
        Coins stock = playerCoins(player);
        KingdomException.check(stock.value() >= amount, "millenairekingdoms.treasury.player_not_enough",
                "You only hold %s in loose coins.", EconomyService.format(stock.value()));
        Coins take = planCoinsWithChange(stock, amount);
        KingdomException.check(take != null, "millenairekingdoms.treasury.no_change",
                "Your coins cannot cover %s.", EconomyService.format(amount));
        long changeBack = take.value() - amount;
        Coins changeCoins = splitDeniers(changeBack);

        int[] want = {take.gold, take.silver, take.bronze};
        Item[] items = {gold(), silver(), bronze()};
        int[] removed = new int[3];
        NonNullList<ItemStack> inv = player.getInventory().items;
        for (int i = 0; i < 3; i++) {
            int left = want[i];
            for (int slot = 0; slot < inv.size() && left > 0; slot++) {
                ItemStack st = inv.get(slot);
                if (!st.isEmpty() && st.getItem() == items[i]) {
                    int takeNow = Math.min(left, st.getCount());
                    st.shrink(takeNow);
                    left -= takeNow;
                    removed[i] += takeNow;
                }
            }
            if (left > 0) {
                for (int j = 0; j <= i; j++)
                    if (removed[j] > 0)
                        player.getInventory().add(new ItemStack(items[j], removed[j]));
                player.getInventory().setChanged();
                throw new KingdomException("millenairekingdoms.treasury.changed",
                        "Your inventory changed; nothing was deposited.");
            }
        }
        int[] give = {changeCoins.gold, changeCoins.silver, changeCoins.bronze};
        for (int i = 0; i < 3; i++) {
            int left = give[i];
            while (left > 0) {
                ItemStack st = new ItemStack(items[i], Math.min(left, items[i].getDefaultMaxStackSize()));
                left -= st.getCount();
                player.getInventory().add(st);
                if (!st.isEmpty())
                    player.drop(st, false);
            }
        }
        player.getInventory().setChanged();

        FeudalSavedData feudalData = FeudalSavedData.get(level);
        long debtCleared = feudalData.reduceTreasuryDebt(kingdom.id(), amount);
        long excess = amount - debtCleared;
        if (excess > 0L) {
            long delivered = 0L;
            if (loaded(level, kingdom)) {
                BuildingInventory storage = storage(level, kingdom);
                if (storage != null)
                    delivered = EconomyService.deliverCoinsToStorage(level, storage, excess);
            }
            long undelivered = excess - delivered;
            if (undelivered > 0L)
                feudalData.addCrownOwed(kingdom.id(), undelivered);
        }
        LOGGER.info("[Kingdoms] {} deposited {} to {} (debt cleared: {}, excess: {}).",
                player.getGameProfile().getName(), EconomyService.format(amount), kingdom.name(),
                EconomyService.format(debtCleared), EconomyService.format(excess));
        return new DepositResult(amount, debtCleared, excess);
    }

    /** Whether the player's main inventory (36 slots) can take all these coins, simulated on copies. */
    public static boolean fits(ServerPlayer player, Coins coins) {
        NonNullList<ItemStack> items = player.getInventory().items;
        int[] counts = new int[items.size()];
        Item[] kinds = new Item[items.size()];
        for (int i = 0; i < items.size(); i++) {
            counts[i] = items.get(i).getCount();
            kinds[i] = items.get(i).isEmpty() ? null : items.get(i).getItem();
        }
        for (var entry : List.of(new Object[] {gold(), coins.gold}, new Object[] {silver(), coins.silver},
                     new Object[] {bronze(), coins.bronze})) {
            Item item = (Item) entry[0];
            int left = (Integer) entry[1];
            int max = item.getDefaultMaxStackSize();
            for (int i = 0; i < counts.length && left > 0; i++)
                if (kinds[i] == item && ItemStack.isSameItemSameComponents(items.get(i), new ItemStack(item))
                        && counts[i] < max) {
                    int add = Math.min(left, max - counts[i]);
                    counts[i] += add;
                    left -= add;
                }
            for (int i = 0; i < counts.length && left > 0; i++)
                if (kinds[i] == null) {
                    int add = Math.min(left, max);
                    kinds[i] = item;
                    counts[i] = add;
                    left -= add;
                }
            if (left > 0)
                return false;
        }
        return true;
    }

    /** Why this player cannot withdraw from their kingdom's treasury now, or null. */
    public static String problem(ServerPlayer player) {
        try {
            check(player);
            return null;
        } catch (IllegalArgumentException e) {
            return e.getMessage();
        }
    }
    public static net.minecraft.network.chat.Component problemComponent(ServerPlayer player) {
        try {
            check(player);
            return null;
        } catch (IllegalArgumentException e) {
            return KingdomException.of(e);
        }
    }
    private static Kingdom check(ServerPlayer player) {
        ServerLevel level = player.serverLevel();
        Kingdom kingdom =
                PoliticsService.ruledKingdom(player); // Only the ruler, with decision reputation, of an active kingdom.
        Village capital = PoliticsService.capital(level, kingdom);
        BuildingInstance hall = capital.getTownhall();
        KingdomException.check(hall != null && hall.getInventory() != null, "millenairekingdoms.treasury.no_storage",
                "The capital %s has no town hall storage.", PoliticsService.name(capital));
        BlockPos at = hall.getOrigin() == null ? capital.getCenter() : hall.getOrigin();
        KingdomException.check(PoliticsService.near(player, at) || PoliticsService.near(player, capital.getCenter()),
                "millenairekingdoms.treasury.too_far",
                "Stand within %s blocks of the town hall of %s to take coins from its storage.", (int) REACH,
                PoliticsService.name(capital));
        return kingdom;
    }

    /** Takes exactly `amount` deniers out of the capital storage into the ruler's inventory and returns it. */
    public static long withdraw(ServerPlayer player, long amount) {
        ServerLevel level = player.serverLevel();
        KingdomException.check(level.getServer().isSameThread(), "millenairekingdoms.treasury.thread",
                "Treasury actions run on the server thread.");
        Kingdom kingdom = check(player);
        KingdomException.check(amount > 0 && amount <= Integer.MAX_VALUE, "millenairekingdoms.treasury.amount",
                "Choose an amount of at least one denier.");
        BuildingInventory storage = storage(level, kingdom);
        try {
            RoyalEconomicReservations.requireWithdrawalAvailable(
                    level, RoyalTreasurySnapshot.forPlayer(player).positions());
        } catch (IllegalStateException unavailable) {
            LOGGER.warn(
                    "Royal withdrawal postponed to preserve native container evidence: {}", unavailable.getMessage());
            throw new KingdomException("millenairekingdoms.treasury.pending_operation",
                    "Town hall storage has an unresolved economic operation or is unavailable; settle it before withdrawing.");
        }
        Coins stock = stored(level, kingdom);
        KingdomException.check(stock.value() >= amount, "millenairekingdoms.treasury.not_enough",
                "The storage holds only %s.", EconomyService.format(stock.value()));
        Coins coins = change(stock, amount);
        KingdomException.check(coins != null, "millenairekingdoms.treasury.no_change",
                "The storage has no coins to pay exactly %s; it can pay %s.", EconomyService.format(amount),
                EconomyService.format(payable(stock, amount)));
        KingdomException.check(fits(player, coins), "millenairekingdoms.treasury.no_space",
                "Your inventory has no room for these coins; nothing was taken.");
        int[] want = {coins.gold, coins.silver, coins.bronze};
        Item[] items = {gold(), silver(), bronze()};
        int[] removed = new int[3];
        for (int i = 0; i < 3; i++) {
            removed[i] = storage.remove(level, items[i], want[i]);
            if (removed[i] < want[i]) {
                for (int j = 0; j <= i; j++)
                    if (removed[j] > 0)
                        storage.add(level, items[j], removed[j]);
                EconomyService.markChanged(level, storage);
                throw new KingdomException(
                        "millenairekingdoms.treasury.changed", "The storage changed; nothing was taken.");
            }
        }
        for (int i = 0; i < 3; i++) {
            int left = want[i];
            while (left > 0) {
                ItemStack stack = new ItemStack(items[i], Math.min(left, items[i].getDefaultMaxStackSize()));
                left -= stack.getCount();
                player.getInventory().add(stack);
                if (!stack.isEmpty()) {
                    // Cannot happen after fits(); never lose a coin: back into the storage, or at the player's feet.
                    int back = storage.add(level, items[i], stack.getCount());
                    if (back < stack.getCount())
                        player.drop(new ItemStack(items[i], stack.getCount() - back), false);
                    LOGGER.warn("[Kingdoms] {} coins did not fit into {}'s inventory and were returned.",
                            stack.getCount(), player.getGameProfile().getName());
                }
            }
        }
        EconomyService.markChanged(level, storage);
        player.getInventory().setChanged();
        LOGGER.info("[Kingdoms] {} withdrew {} ({} gold, {} silver, {} deniers) from the storage of {} ({} left).",
                player.getGameProfile().getName(), EconomyService.format(amount), coins.gold, coins.silver,
                coins.bronze, kingdom.name(), EconomyService.format(stored(level, kingdom).value()));
        return amount;
    }

    /** Localized chat presentation over the same existing authority/storage facts; never a new transaction. */
    public static net.minecraft.network.chat.Component describeComponent(ServerPlayer player) {
        var level = player.serverLevel();
        var data = KingdomSavedData.get(level);
        var id = data.ruledBy(player.getUUID());
        KingdomException.check(
                id != null, "millenairekingdoms.treasury.not_ruler", "Only a kingdom's ruler can use its treasury.");
        var kingdom = data.kingdom(id);
        var feudalData = FeudalConfig.current().enabled() ? FeudalSavedData.get(level) : null;
        var stock = stored(level, kingdom);
        long netBalance = netTreasuryBalance(level, data, feudalData, id);
        var budget = EconomyService.dailyBudget(level, data, feudalData, id);
        var problem = problemComponent(player);
        var text = net.minecraft.network.chat.Component.translatableWithFallback(
                "millenairekingdoms.treasury.summary",
                "%s treasury: %s (%s gold, %s silver, %s deniers in chest) | net daily %s%s (gross %s - upkeep %s)",
                kingdom.name(), EconomyService.formatSigned(netBalance), stock.gold(), stock.silver(), stock.bronze(),
                budget.netDaily() >= 0 ? "+" : "", EconomyService.formatSigned(budget.netDaily()),
                EconomyService.format(budget.grossIncome()), EconomyService.format(budget.totalUpkeep()));
        if (data.owed(id) > 0)
            text.append(com.millenairekingdoms.localization.PublicText.of(
                    " | waiting for storage space: %s", EconomyService.format(data.owed(id))));
        if (problem != null)
            text.append(
                    com.millenairekingdoms.localization.PublicText.of(" | withdrawal not possible now: %s", problem));
        return text;
    }

    public static String describe(ServerPlayer player) {
        ServerLevel level = player.serverLevel();
        var data = KingdomSavedData.get(level);
        var id = data.ruledBy(player.getUUID());
        KingdomException.check(
                id != null, "millenairekingdoms.treasury.not_ruler", "Only a kingdom's ruler can use its treasury.");
        Kingdom kingdom = data.kingdom(id);
        FeudalSavedData feudalData = FeudalConfig.current().enabled() ? FeudalSavedData.get(level) : null;
        Coins stock = stored(level, kingdom);
        long netBalance = netTreasuryBalance(level, data, feudalData, id);
        var budget = EconomyService.dailyBudget(level, data, feudalData, id);
        String problem = problem(player);
        return kingdom.name() + " treasury: " + EconomyService.formatSigned(netBalance) + " ("
                + stock.gold + " gold, " + stock.silver + " silver, " + stock.bronze + " deniers in chest) | net daily "
                + (budget.netDaily() >= 0 ? "+" : "") + EconomyService.formatSigned(budget.netDaily())
                + " (gross " + EconomyService.format(budget.grossIncome())
                + " - upkeep " + EconomyService.format(budget.totalUpkeep()) + ")"
                + (data.owed(id) > 0 ? " | waiting for storage space: " + EconomyService.format(data.owed(id)) : "")
                + (problem == null ? "" : " | withdrawal not possible now: " + problem);
    }
}
