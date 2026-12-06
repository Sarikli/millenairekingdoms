package com.millenairekingdoms.virtualeconomy;

import com.millenairekingdoms.construction.RoyalConstructionStore;
import com.millenairekingdoms.construction.VirtualGrowthAccess;
import com.millenairekingdoms.virtualeconomy.VirtualEconomySavedData.Credit;
import com.millenairekingdoms.virtualeconomy.VirtualEconomySavedData.CreditStage;
import com.millenairekingdoms.virtualeconomy.VirtualEconomySavedData.VillageState;
import com.millenairekingdoms.virtualeconomy.VirtualEconomyService.Handoff;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.storage.LevelResource;
import org.millenaire.building.AnywoodHelper;
import org.millenaire.building.BuildingId;
import org.millenaire.building.BuildingInstance;
import org.millenaire.building.BuildingPlanSet;
import org.millenaire.culture.ModCultures;
import org.millenaire.village.Village;
import org.millenaire.village.VillageSavedData;

/**
 * Background construction credit reservation, progress accrual while unloaded, and loaded hand-off
 * to Millénaire's native {@code PendingProject} and builder speed boosts.
 */
final class VirtualConstructionCredit {
    private VirtualConstructionCredit() {}

    static void advanceCredit(ServerLevel level, Village village, VillageState state, VirtualEconomyConfig.Settings s) {
        var credit = state.credit();
        if (credit == null) {
            if (village.getPendingProject() != null || VirtualGrowthAccess.nativeSlotBusy(village)
                    || royalOrderActive(level, village.getId().uuid()))
                return;
            credit = choose(level, village);
            if (credit == null)
                return;
            state.setCredit(credit);
        }
        switch (credit.stage()) {
            case RESERVING -> {
                if (royalOrderActive(level, village.getId().uuid()) || village.getPendingProject() != null
                        || !stillValid(village, credit)) {
                    state.setCredit(null); // nothing was deducted yet
                    return;
                }
                var definition = VirtualEconomyService.definition(credit);
                var take = allocate(state.virtualChest(),
                        definition.requiredResources() == null ? Map.of() : definition.requiredResources());
                if (take == null)
                    return;
                take.forEach(state::remove);
                credit.pay(take, level.getGameTime());
            }
            case PAID -> credit.setProgress(credit.progress() + 1.0 / s.creditDays());
            case HANDED_OFF -> {}
        }
    }

    /** Native growth candidates, upgrades of fixed buildings first, then by native priority. */
    static Credit choose(ServerLevel level, Village village) {
        var type = ModCultures.getVillageType(village.getVillageTypeId());
        if (type == null)
            return null;
        List<VirtualGrowthAccess.Candidate> candidates;
        try {
            candidates = VirtualGrowthAccess.candidates(level, village, type);
        } catch (RuntimeException unavailable) {
            return null; // the audited native API is unavailable: no invented candidates
        }
        var best = candidates.stream()
                           .filter(c -> c.set() != null && c.level() != null && resolvable(c.level()))
                           .filter(c -> !c.upgrade() || c.building() != null)
                           .sorted(Comparator.<VirtualGrowthAccess.Candidate>comparingInt(c -> c.upgrade() ? 0 : 1)
                                           .thenComparing(c -> -c.level().priority())
                                           .thenComparing(c -> c.set().id().toString()))
                           .findFirst()
                           .orElse(null);
        if (best == null)
            return null;
        return new Credit(best.set().id(), best.variant(), best.level().level(),
                best.upgrade() ? best.building().getId().uuid() : null, level.getGameTime());
    }

    private static boolean resolvable(BuildingPlanSet.LevelDef definition) {
        if (definition.requiredResources() == null)
            return true;
        for (var need : definition.requiredResources().keySet())
            if (!AnywoodHelper.isAnywood(need) && BuiltInRegistries.ITEM.getOptional(need).isEmpty())
                return false;
        return true;
    }

    /** Concrete items covering every requirement (anywood from any log), or null if the buffer cannot cover them. */
    static Map<ResourceLocation, Integer> allocate(
            Map<ResourceLocation, Integer> stock, Map<ResourceLocation, Integer> required) {
        var available = new LinkedHashMap<>(stock);
        var take = new LinkedHashMap<ResourceLocation, Integer>();
        int anywood = 0;
        for (var need : required.entrySet()) {
            int amount = Math.max(0, need.getValue());
            if (amount == 0)
                continue;
            if (AnywoodHelper.isAnywood(need.getKey())) {
                anywood += amount;
                continue;
            }
            int have = available.getOrDefault(need.getKey(), 0);
            if (have < amount)
                return null;
            available.put(need.getKey(), have - amount);
            take.merge(need.getKey(), amount, Integer::sum);
        }
        if (anywood > 0) {
            var logs = available.entrySet()
                               .stream()
                               .filter(e -> e.getValue() > 0 && VirtualEconomyService.isLog(e.getKey()))
                               .sorted(Map.Entry.comparingByKey(Comparator.comparing(ResourceLocation::toString)))
                               .toList();
            for (var log : logs) {
                if (anywood == 0)
                    break;
                int used = Math.min(anywood, log.getValue());
                take.merge(log.getKey(), used, Integer::sum);
                anywood -= used;
            }
            if (anywood > 0)
                return null;
        }
        return take;
    }

    private static boolean stillValid(Village village, Credit credit) {
        var definition = VirtualEconomyService.definition(credit);
        if (definition == null)
            return false;
        if (!credit.upgrade())
            return true;
        var building = village.getBuilding(new BuildingId(credit.upgradeBuildingId()));
        return building != null && building.getStatus() == BuildingInstance.Status.COMPLETE
                && credit.planSetId().equals(building.getPlanSetId()) && building.getLevel() < credit.targetLevel();
    }

    /** A non-terminal player or NPC royal commission for this village always has priority. */
    static boolean royalOrderActive(ServerLevel level, UUID village) {
        var directory = level.getServer().getWorldPath(LevelResource.ROOT).resolve(
                "data/millenairekingdoms/royal-construction");
        if (!Files.exists(directory.resolve("orders.dat")))
            return false;
        String dimension = level.dimension().location().toString();
        try {
            for (var entry : new RoyalConstructionStore(directory).entries())
                if (entry.intent().village().equals(village) && entry.intent().dimension().equals(dimension)
                        && !entry.terminal())
                    return true;
        } catch (RuntimeException unreadable) {
            return true; // cannot prove the slot is free: defer to royal orders
        }
        return false;
    }

    /** Hands a paid background project to Millénaire, then follows it until a live ConstructionTask exists. */
    static Handoff handoff(ServerLevel level, Village village, VirtualEconomyConfig.Settings s) {
        var data = VirtualEconomySavedData.get(level);
        var state = data.state(village.getId().uuid());
        if (state == null || state.credit() == null)
            return Handoff.NONE;
        var credit = state.credit();
        if (credit.stage() == CreditStage.RESERVING) {
            // Nothing was locked; native growth decides on its own once loaded.
            state.setCredit(null);
            data.setDirty();
            return Handoff.NONE;
        }
        if (credit.stage() == CreditStage.HANDED_OFF)
            return follow(level, village, state, s);
        if (!stillValid(village, credit)) {
            credit.reserved().forEach(state::add);
            state.setCredit(null);
            data.setDirty();
            return Handoff.REFUNDED;
        }
        if (village.getPendingProject() != null || VirtualGrowthAccess.nativeSlotBusy(village)
                || royalOrderActive(level, village.getId().uuid()))
            return Handoff.WAITING;
        var chests = VirtualEconomyService.chests(level, village);
        if (chests == null)
            return Handoff.WAITING;
        // All-or-nothing: the native builder needs every requirement in the Town Hall to launch.
        var resolved = new LinkedHashMap<Item, Integer>();
        for (var e : credit.reserved().entrySet())
            BuiltInRegistries.ITEM.getOptional(e.getKey())
                    .ifPresent(item -> resolved.merge(item, e.getValue(), Integer::sum));
        if (!VirtualEconomyService.fits(chests, resolved))
            return Handoff.WAITING;
        resolved.forEach((item, count) -> VirtualEconomyService.insert(chests, item, count, false));
        village.getTownhall().getInventory().invalidateCache();
        var prior = new ArrayList<UUID>();
        for (var building : village.getBuildings())
            if (credit.planSetId().equals(building.getPlanSetId()))
                prior.add(building.getId().uuid());
        village.setPendingProject(new Village.PendingProject(credit.planSetId(), credit.variant(),
                credit.targetLevel(), credit.upgrade(),
                credit.upgrade() ? new BuildingId(credit.upgradeBuildingId()) : null));
        village.setNoProjectsLeftUntil(0);
        village.markDirty();
        VillageSavedData.get(level).setDirty();
        credit.handOff(prior, level.getGameTime());
        data.setDirty();
        return Handoff.HANDED_OFF;
    }

    private static Handoff follow(
            ServerLevel level, Village village, VillageState state, VirtualEconomyConfig.Settings s) {
        var data = VirtualEconomySavedData.get(level);
        var credit = state.credit();
        var live = liveTask(village, credit);
        if (live != null) {
            if (credit.progress() > 0)
                data.putBoost(new VirtualEconomySavedData.Boost(live.getId().uuid(), village.getId().uuid(),
                        credit.progress(), level.getGameTime()));
            state.setCredit(null);
            data.setDirty();
            return Handoff.STARTED;
        }
        var pending = village.getPendingProject();
        boolean ours = pending != null && credit.planSetId().equals(pending.planSetId())
                && pending.level() == credit.targetLevel();
        if (ours) {
            if (level.getGameTime() - credit.stageTick() < s.handoffTimeoutTicks())
                return Handoff.HANDED_OFF;
            state.setCredit(null);
            data.setDirty();
            return Handoff.RELEASED;
        }
        state.setCredit(null);
        data.setDirty();
        return Handoff.REJECTED;
    }

    private static BuildingInstance liveTask(Village village, Credit credit) {
        if (credit.upgrade()) {
            var building = village.getBuilding(new BuildingId(credit.upgradeBuildingId()));
            return building != null && building.isBeingBuilt() && building.getConstructionTask() != null ? building
                                                                                                         : null;
        }
        for (var building : village.getBuildings())
            if (credit.planSetId().equals(building.getPlanSetId()) && building.isBeingBuilt()
                    && building.getConstructionTask() != null
                    && !credit.priorBuildings().contains(building.getId().uuid()))
                return building;
        return null;
    }

    /** Drops bonuses whose construction finished or vanished. */
    static int expireBoosts(ServerLevel level, Village village) {
        var data = VirtualEconomySavedData.get(level);
        int removed = 0;
        for (var boost : List.copyOf(data.boosts().values())) {
            if (!boost.village().equals(village.getId().uuid()))
                continue;
            var building = village.getBuilding(new BuildingId(boost.building()));
            if (building == null || !building.isBeingBuilt() || building.getConstructionTask() == null
                    || building.getConstructionTask().isComplete()) {
                data.removeBoost(boost.building());
                removed++;
            }
        }
        return removed;
    }
}
