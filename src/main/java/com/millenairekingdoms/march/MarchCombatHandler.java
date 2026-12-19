package com.millenairekingdoms.march;

import com.millenairekingdoms.kingdom.KingdomSavedData;
import com.millenairekingdoms.march.MarchRuntime.Squad;
import com.millenairekingdoms.march.MarchSavedData.Kind;
import com.millenairekingdoms.march.MarchSavedData.March;
import com.millenairekingdoms.politics.PoliticsService;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import net.neoforged.neoforge.event.entity.living.LivingDropsEvent;
import net.neoforged.neoforge.event.entity.living.LivingIncomingDamageEvent;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
import org.millenaire.culture.ModCultures;
import org.millenaire.entity.MillVillager;
import org.millenaire.village.Village;

/**
 * Roadside skirmish combat, player banditry retaliation, damage/death/loot event rules,
 * and reputation penalties for materialized armies and caravans.
 */
final class MarchCombatHandler {
    private static final double CHARGE_SPEED = 1.0;
    private static final double STRIKE_RANGE = 2.4;
    private static final double FOE_RANGE = 32.0;

    /** Players already charged the army-attack reputation, per army (one penalty per player and army). */
    private static final Map<UUID, Set<UUID>> ARMY_ATTACKERS = new ConcurrentHashMap<>();
    /** Enemy players who attacked a party; kept per march so the grudge survives the party re-forming. */
    private static final Map<UUID, Set<ServerPlayer>> FOES = new ConcurrentHashMap<>();

    private MarchCombatHandler() {}

    static void clearTracking() {
        ARMY_ATTACKERS.clear();
        FOES.clear();
    }

    static void clearMarch(UUID march) {
        FOES.remove(march);
        ARMY_ATTACKERS.remove(march);
    }

    /**
     * Real roadside combat between materialized parties. Returns true while the fight continues (no marching).
     * Each soldier charges the nearest living enemy and strikes within reach; deaths settle through
     * {@link #onDeath}.
     */
    static boolean fight(ServerLevel level, Squad squad, List<Entity> alive) {
        List<Entity> enemies = MarchRuntime.entities(level, squad.engagedWith);
        if (enemies.isEmpty()) {
            squad.engagedWith = null;
            return false;
        }
        charge(level, alive, enemies);
        return true;
    }

    /**
     * A party attacked by an enemy player turns on them: every soldier of an army, or the caravan leader (the pack
     * mules halt). Returns true while an attacker is still alive and within {@link #FOE_RANGE} of the party.
     */
    static boolean retaliate(ServerLevel level, March m, List<Entity> alive) {
        Entity leader = alive.getFirst();
        var foes = FOES.get(m.id());
        if (foes == null)
            return false;
        List<Entity> targets = new ArrayList<>();
        for (ServerPlayer p : foes)
            if (p.isAlive() && !p.isSpectator() && p.level() == level && p.distanceTo(leader) <= FOE_RANGE)
                targets.add(p);
        if (targets.isEmpty())
            return false;
        List<Entity> fighters = new ArrayList<>();
        for (Entity e : alive) {
            if (m.kind() == Kind.ARMY || e instanceof MillVillager)
                fighters.add(e);
            else if (e instanceof Mob mob)
                mob.getNavigation().stop();
        }
        charge(level, fighters, targets);
        return true;
    }

    private static void charge(ServerLevel level, List<Entity> alive, List<Entity> enemies) {
        // Roadside blows are heavier than villager scuffles so a skirmish ends well before natural regeneration.
        float damage = 8.0f;
        for (Entity e : alive) {
            if (!(e instanceof Mob mob))
                continue;
            Entity foe = enemies.stream().min(Comparator.comparingDouble(e::distanceToSqr)).orElse(null);
            if (foe == null)
                break;
            if (e.distanceTo(foe) <= STRIKE_RANGE) {
                mob.getNavigation().stop();
                mob.getLookControl().setLookAt(foe);
                mob.swing(InteractionHand.MAIN_HAND, true);
                if (e instanceof MillVillager v) {
                    var vt = ModCultures.getVillagerType(v.getVillagerTypeId());
                    if (vt != null)
                        damage = Math.clamp(6 + 2L * vt.baseAttackStrength(), 6, 16);
                }
                foe.hurt(level.damageSources().mobAttack(mob), damage);
            } else if (!mob.getNavigation().moveTo(foe, CHARGE_SPEED) || e.distanceTo(foe) < 8.0) {
                // Close in for the last few blocks directly (pathing between two crowded squads often stalls).
                double dx = foe.getX() - e.getX(), dz = foe.getZ() - e.getZ(), d = Math.hypot(dx, dz);
                if (d > 1e-3
                        && MarchRuntime.loaded(
                                level, (int) Math.floor(e.getX() + dx / d), (int) Math.floor(e.getZ() + dz / d))) {
                    double step = Math.min(1.0, d - 1.5);
                    if (step > 0)
                        mob.setPos(e.getX() + dx / d * step, foe.getY(), e.getZ() + dz / d * step);
                }
            }
        }
    }

    /** The kingdom an attacker fights for: a ruling player's kingdom, or the kingdom of an army entity. */
    static UUID allegiance(ServerLevel level, Entity attacker) {
        if (attacker instanceof ServerPlayer player)
            return KingdomSavedData.get(level).ruledBy(player.getUUID());
        if (MarchRuntime.isMarchEntity(attacker)
                && attacker.getPersistentData().getBoolean(MarchRuntime.ARMY_TAG)) {
            March m = MarchSavedData.get(level).march(MarchRuntime.marchId(attacker));
            return m == null ? null : m.kingdom();
        }
        return null;
    }

    /**
     * Enemies at war and foreign/independent players (banditry) may hurt a marching party; own-kingdom rulers,
     * mobs and environmental damage are ignored.
     */
    static void onIncomingDamage(LivingIncomingDamageEvent event) {
        LivingEntity victim = event.getEntity();
        if (!(victim.level() instanceof ServerLevel level) || !MarchRuntime.isMarchEntity(victim))
            return;
        Entity attacker = event.getSource().getEntity();
        if (!hostile(level, victim, attacker)) {
            event.setCanceled(true);
            return;
        }
        if (attacker instanceof ServerPlayer player) {
            UUID marchId = MarchRuntime.marchId(victim);
            FOES.computeIfAbsent(marchId, k -> ConcurrentHashMap.newKeySet()).add(player);
            March m = MarchSavedData.get(level).march(marchId);
            if (m != null && m.kind() == Kind.ARMY
                    && ARMY_ATTACKERS.computeIfAbsent(marchId, k -> ConcurrentHashMap.newKeySet())
                            .add(player.getUUID()))
                punishArmyAttack(level, m, player);
        }
    }

    /** Attacking a kingdom's marching army is a grave offence: reputation loss at its source village and capital. */
    static void punishArmyAttack(ServerLevel level, March army, ServerPlayer player) {
        int amount = MarchConfig.current().armyAttackReputation();
        if (amount <= 0)
            return;
        var k = KingdomSavedData.get(level).kingdom(army.kingdom());
        Set<UUID> villages = new LinkedHashSet<>(List.of(army.source()));
        if (k != null)
            villages.add(k.capital());
        for (UUID id : villages) {
            Village v = PoliticsService.village(level, id);
            if (v != null)
                v.addReputation(player.getUUID(), -amount);
        }
    }

    private static boolean hostile(ServerLevel level, Entity victim, Entity attacker) {
        March m = MarchSavedData.get(level).march(MarchRuntime.marchId(victim));
        if (m == null || attacker == null)
            return false;
        UUID side = allegiance(level, attacker);
        UUID beneficiary = MarchService.caravanBeneficiaryKingdom(level, m);
        KingdomSavedData kd = KingdomSavedData.get(level);
        if (attacker instanceof ServerPlayer) {
            if (m.kingdom().equals(side))
                return false;
            if (beneficiary != null && beneficiary.equals(side))
                return MarchService.atWar(kd, side, m.kingdom());
            return true;
        }
        return MarchService.atWar(kd, side, m.kingdom())
                || (beneficiary != null && MarchService.atWar(kd, side, beneficiary));
    }

    static void onDeath(LivingDeathEvent event) {
        LivingEntity victim = event.getEntity();
        if (!(victim.level() instanceof ServerLevel level) || !MarchRuntime.isMarchEntity(victim))
            return;
        UUID marchId = MarchRuntime.marchId(victim);
        var data = MarchSavedData.get(level);
        March m = data.march(marchId);
        Map<UUID, Squad> squads = MarchRuntime.ACTIVE.get(level.dimension());
        Squad squad = squads == null ? null : squads.get(marchId);
        MarchRuntime.unleash(victim);
        if (squad != null) {
            for (UUID id : squad.members) {
                Entity e = level.getEntity(id);
                if (e instanceof Mob mob && mob.getLeashHolder() == victim)
                    MarchRuntime.unleash(mob);
            }
            squad.members.remove(victim.getUUID());
        }
        if (m == null)
            return;
        Entity killer = event.getSource().getEntity();
        boolean enemy = hostile(level, victim, killer);
        UUID killerAllegiance = enemy ? allegiance(level, killer) : null;
        KingdomSavedData kd = KingdomSavedData.get(level);
        UUID beneficiary = m.kind() == Kind.CARAVAN ? MarchService.caravanBeneficiaryKingdom(level, m) : null;
        UUID side = killerAllegiance != null
                && (MarchService.atWar(kd, killerAllegiance, m.kingdom())
                        || (beneficiary != null && MarchService.atWar(kd, killerAllegiance, beneficiary)))
                ? killerAllegiance : null;
        UUID actorId = killer instanceof ServerPlayer player ? player.getUUID() : null;
        String actorName = killer instanceof ServerPlayer player ? player.getScoreboardName() : "";
        if (m.kind() == Kind.CARAVAN) {
            if (enemy && killer instanceof ServerPlayer player)
                punishCaravanKill(level, m, player);
            if (enemy)
                MarchService.ambushCaravan(level, m, victim.blockPosition(), side, true, actorId, actorName);
            else
                MarchRuntime.despawn(level, marchId, true); // Lost for other reasons: re-forms later from its last step.
            return;
        }
        if (squad == null)
            return;
        long left = squad.members.stream().map(level::getEntity).filter(e -> e != null && e.isAlive()).count();
        if (left > 0) {
            if (enemy) {
                // Casualties are permanent: a party that re-forms later never brings its dead back.
                int before = Math.max(1, m.squad());
                m.setSquad((int) left);
                m.setStrength(Math.max(1L, Math.round(m.strength() * (double) left / before)));
                data.setDirty();
            }
            return;
        }
        if (!enemy) {
            MarchRuntime.despawn(level, marchId, true);
            return;
        }
        UUID winnerMarch = MarchRuntime.isMarchEntity(killer) ? MarchRuntime.marchId(killer) : null;
        if (winnerMarch != null && squads != null) {
            March winner = data.march(winnerMarch);
            Squad ws = squads.get(winnerMarch);
            if (winner != null && ws != null) {
                long survivors = ws.members.stream().map(level::getEntity).filter(e -> e != null && e.isAlive()).count();
                long scaled = Math.max(1L, Math.round(winner.strength() * (double) survivors / Math.max(1, ws.initial)));
                winner.setStrength(scaled);
                winner.setSquad((int) Math.max(1, survivors));
                ws.engagedWith = null;
                data.setDirty();
            }
        }
        MarchService.defeat(level, m, side, winnerMarch,
                killer instanceof ServerPlayer ? "KILLED_BY_PLAYER" : "ROADSIDE_BATTLE",
                Map.of(), victim.blockPosition(), actorId, actorName);
    }

    /**
     * Killing a kingdom's caravan mule or leader costs the player reputation in the caravan's source and destination
     * villages and in the owning kingdom's capital (each village once).
     */
    static void punishCaravanKill(ServerLevel level, March caravan, ServerPlayer player) {
        int amount = MarchConfig.current().caravanKillReputation();
        if (amount <= 0)
            return;
        var k = KingdomSavedData.get(level).kingdom(caravan.kingdom());
        Set<UUID> villages = new LinkedHashSet<>(List.of(caravan.source(), caravan.destination()));
        if (k != null)
            villages.add(k.capital());
        for (UUID id : villages) {
            Village v = PoliticsService.village(level, id);
            if (v != null)
                v.addReputation(player.getUUID(), -amount);
        }
    }

    /** Marching parties never drop loot or equipment; ambushed cargo is dropped by the settlement itself. */
    static void onDrops(LivingDropsEvent event) {
        if (MarchRuntime.isMarchEntity(event.getEntity()))
            event.setCanceled(true);
    }

    /** No trading with, riding, leashing or opening a marching party. */
    static void onInteract(PlayerInteractEvent.EntityInteract event) {
        if (MarchRuntime.isMarchEntity(event.getTarget()))
            event.setCanceled(true);
    }

    static void onInteractSpecific(PlayerInteractEvent.EntityInteractSpecific event) {
        if (MarchRuntime.isMarchEntity(event.getTarget()))
            event.setCanceled(true);
    }
}
