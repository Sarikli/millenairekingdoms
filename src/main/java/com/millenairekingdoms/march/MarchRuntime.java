package com.millenairekingdoms.march;

import com.millenairekingdoms.kingdom.KingdomSavedData;
import com.millenairekingdoms.march.MarchSavedData.Kind;
import com.millenairekingdoms.march.MarchSavedData.March;
import com.millenairekingdoms.march.MarchSavedData.Status;
import com.millenairekingdoms.politics.PoliticsService;
import com.millenairekingdoms.roads.RoadPlacer;
import com.millenairekingdoms.roads.RoadPlanner;
import com.millenairekingdoms.roads.RoadSavedData.Waypoint;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.SectionPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.RandomSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.goal.FloatGoal;
import net.minecraft.world.entity.animal.horse.Mule;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SlabBlock;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import net.neoforged.neoforge.event.entity.living.LivingDropsEvent;
import net.neoforged.neoforge.event.entity.living.LivingIncomingDamageEvent;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
import net.neoforged.neoforge.event.tick.LevelTickEvent;
import org.millenaire.block.ModBlocks;
import org.millenaire.culture.ModCultures;
import org.millenaire.culture.VillagerType;
import org.millenaire.entity.MillVillager;
import org.millenaire.entity.ModEntities;
import org.millenaire.entity.VillagerAppearanceFactory;
import org.millenaire.village.Village;
import org.millenaire.village.VillageBannerService;

/**
 * Proximity materialization coordinator for caravans and armies (same lifecycle as {@code RoadRuntime}):
 * <ul>
 *   <li>A march whose current step has a non-spectator player within {@code spawnRange} (80-96, default 88) and a
 *       loaded, entity-ticking chunk spawns real entities on {@link RoadPlacer#findWalkableY}, then walks the road with
 *       {@code PathNavigation}; background step jumps are suspended while it is physical.</li>
 *   <li>When every player is beyond {@code despawnRange} (96), the chunk unloads or the server stops, all entities are
 *       {@code discard()}ed and background progression resumes from the leader's exact road step.</li>
 *   <li>Entities are never persisted: untracked tagged entities are discarded on join, so restarts cannot duplicate
 *       them.</li>
 * </ul>
 */
public final class MarchRuntime {
    public static final String MARCH_TAG = "mk_march";
    public static final String MARCH_ID_TAG = "mk_march_id";
    public static final String CARAVAN_TAG = "mk_caravan";
    public static final String CARAVAN_ID_TAG = "mk_caravan_id";
    public static final String ARMY_TAG = "mk_army";
    public static final String ARMY_ID_TAG = "mk_army_id";
    public static final String BEARER_TAG = "mk_standard_bearer";
    public static final String LEADER_TAG = "mk_march_leader";
    private static final int SYNC_INTERVAL = 10;
    private static final int LOOKAHEAD = 16;
    /** MillVillager base speed is 0.55 (~2x vanilla), so these multipliers yield natural ~0.23-0.26 walking speeds. */
    private static final double CARAVAN_SPEED = 0.42;
    private static final double ARMY_SPEED = 0.48;
    private static final double SOLDIER_CATCHUP_SPEED = 0.56;
    private static final double MULE_BASE_SPEED = 0.23;
    private static final double MULE_FOLLOW_SPEED = 1.0;
    private static final double MAX_FOLLOW_GAP = 32.0;
    /** Leads break (and would drop an item) past 10 blocks; re-tie only within this range, untie beyond it. */
    private static final double LEASH_RANGE = 7.0;
    private static final int STUCK_THRESHOLD = 8;
    private static final RoadPlacer.RoadStyle WALK_STYLE = new RoadPlacer.RoadStyle(ModBlocks.PATH_GRAVEL.get(),
            ModBlocks.PATH_GRAVEL_SLAB.get(), Blocks.OAK_PLANKS, (SlabBlock) Blocks.OAK_SLAB);

    /** One materialized party: the leader first, then followers (mules or soldiers). */
    static final class Squad {
        final UUID march;
        final Kind kind;
        final List<UUID> members = new ArrayList<>();
        final int initial;
        UUID engagedWith;
        int lastStep = -1, stuck;
        int navTargetIdx = -1;
        double lastLeaderX = Double.NaN, lastLeaderZ = Double.NaN;
        Squad(UUID march, Kind kind, int initial) {
            this.march = march;
            this.kind = kind;
            this.initial = initial;
        }
    }

    static final Map<ResourceKey<Level>, Map<UUID, Squad>> ACTIVE = new ConcurrentHashMap<>();
    /** Extra observers that count as nearby players (server-side fake players such as automated test watchers). */
    private static final java.util.Set<ServerPlayer> WATCHERS = ConcurrentHashMap.newKeySet();

    private MarchRuntime() {}

    // ---------------------------------------------------------------- lifecycle hooks

    public static void onLevelTick(LevelTickEvent.Post event) {
        if (event.getLevel() instanceof ServerLevel level)
            tick(level);
    }

    public static void tick(ServerLevel level) {
        long now = level.getGameTime();
        if (now % 20L == 0L) {
            MarchService.advance(level, 20L);
            MarchService.resolveEncounters(level);
        }
        if (now % SYNC_INTERVAL == 0L)
            sync(level, observers(level));
        if (now % 200L == 0L)
            MarchService.sweep(level);
    }

    public static void onChunkUnload(ServerLevel level, ChunkPos chunk) {
        Map<UUID, Squad> squads = ACTIVE.get(level.dimension());
        if (squads == null || squads.isEmpty())
            return;
        for (Squad squad : List.copyOf(squads.values())) {
            boolean inside = false;
            for (UUID id : squad.members) {
                Entity e = level.getEntity(id);
                if (e == null || new ChunkPos(e.blockPosition()).equals(chunk)) {
                    inside = true;
                    break;
                }
            }
            if (inside)
                despawn(level, squad.march, true);
        }
    }

    public static void onEntityJoin(EntityJoinLevelEvent event) {
        Entity entity = event.getEntity();
        if (!(entity.level() instanceof ServerLevel level) || !isMarchEntity(entity))
            return;
        Map<UUID, Squad> squads = ACTIVE.get(level.dimension());
        UUID march = marchId(entity);
        Squad squad = squads == null || march == null ? null : squads.get(march);
        if (squad == null || !squad.members.contains(entity.getUUID()))
            event.setCanceled(true); // A saved leftover or duplicate: never let it into the world.
    }

    public static void cleanupAllOnServerBoundary(MinecraftServer server) {
        ACTIVE.clear();
        WATCHERS.clear();
        MarchCombatHandler.clearTracking();
        if (server == null)
            return;
        for (ServerLevel level : server.getAllLevels())
            for (Entity e : level.getAllEntities())
                if (isMarchEntity(e))
                    discardQuietly(e);
        MarchService.clear(server);
    }

    /** Registers a server-side fake player as an observer (it is not part of the level's player list). */
    public static void watch(ServerPlayer player) {
        WATCHERS.add(player);
    }

    public static void unwatch(ServerPlayer player) {
        WATCHERS.remove(player);
    }

    private static List<ServerPlayer> observers(ServerLevel level) {
        List<ServerPlayer> out = new ArrayList<>(level.players());
        for (ServerPlayer p : WATCHERS)
            if (p.level() == level && !out.contains(p))
                out.add(p);
        return out;
    }

    // ---------------------------------------------------------------- queries

    public static boolean isMarchEntity(Entity e) {
        return e != null && e.getPersistentData().getBoolean(MARCH_TAG);
    }

    public static UUID marchId(Entity e) {
        return e != null && e.getPersistentData().hasUUID(MARCH_ID_TAG) ? e.getPersistentData().getUUID(MARCH_ID_TAG)
                                                                        : null;
    }

    public static boolean isMaterialized(ServerLevel level, UUID march) {
        Map<UUID, Squad> squads = ACTIVE.get(level.dimension());
        return squads != null && squads.containsKey(march);
    }

    /** Living tracked entities of one march (leader first). */
    public static List<Entity> entities(ServerLevel level, UUID march) {
        Map<UUID, Squad> squads = ACTIVE.get(level.dimension());
        Squad squad = squads == null ? null : squads.get(march);
        List<Entity> out = new ArrayList<>();
        if (squad != null)
            for (UUID id : squad.members) {
                Entity e = level.getEntity(id);
                if (e != null && e.isAlive())
                    out.add(e);
            }
        return out;
    }

    /** Every tagged march entity in the level, tracked or not (for duplicate checks). */
    public static int countEntities(ServerLevel level, UUID march) {
        int n = 0;
        for (Entity e : level.getAllEntities())
            if (isMarchEntity(e) && e.isAlive() && (march == null || march.equals(marchId(e))))
                n++;
        return n;
    }

    /** The march this materialized army is currently fighting, or {@code null}. */
    public static UUID engagedWith(ServerLevel level, UUID march) {
        Map<UUID, Squad> squads = ACTIVE.get(level.dimension());
        Squad squad = squads == null ? null : squads.get(march);
        return squad == null ? null : squad.engagedWith;
    }

    static void engage(ServerLevel level, UUID a, UUID b) {
        Map<UUID, Squad> squads = ACTIVE.get(level.dimension());
        if (squads == null)
            return;
        Squad sa = squads.get(a), sb = squads.get(b);
        if (sa == null || sb == null)
            return;
        if (sa.kind == Kind.ARMY)
            sa.engagedWith = b;
        if (sb.kind == Kind.ARMY)
            sb.engagedWith = a;
    }

    // ---------------------------------------------------------------- materialization

    /** One proximity pass with an explicit player list (tests pass their own watchers). */
    public static void sync(ServerLevel level, Collection<? extends ServerPlayer> players) {
        sync(level, players, null);
    }

    /** As {@link #sync(ServerLevel, Collection)}, limited to the given marches when {@code only} is not null. */
    public static void sync(ServerLevel level, Collection<? extends ServerPlayer> players, java.util.Set<UUID> only) {
        var cfg = MarchConfig.current();
        var data = MarchSavedData.get(level);
        Map<UUID, Squad> squads = ACTIVE.computeIfAbsent(level.dimension(), k -> new ConcurrentHashMap<>());
        for (UUID id : List.copyOf(squads.keySet())) {
            if (only != null && !only.contains(id))
                continue;
            March m = data.march(id);
            if (m == null || m.status() == Status.DEFEATED)
                despawn(level, id, false);
        }
        double spawnSq = (double) cfg.spawnRange() * cfg.spawnRange();
        double despawnSq = (double) cfg.despawnRange() * cfg.despawnRange();
        for (March m : data.all()) {
            if (m.status() == Status.DEFEATED || only != null && !only.contains(m.id()))
                continue;
            if (m.kind() == Kind.CARAVAN ? !cfg.caravans() : !cfg.armies()) {
                despawn(level, m.id(), false);
                continue;
            }
            Squad squad = squads.get(m.id());
            if (squad != null) {
                Entity leader = leader(level, squad);
                if (leader == null) {
                    despawn(level, m.id(), true);
                    continue;
                }
                MarchService.syncFromLeader(level, m, leader.getX(), leader.getZ());
                if (!loaded(level, leader.blockPosition().getX(), leader.blockPosition().getZ())
                        || !anyPlayerWithin(players, leader.getX(), leader.getZ(), despawnSq)) {
                    despawn(level, m.id(), true);
                    continue;
                }
                if (m.kind() == Kind.ARMY && (!m.marching() || beyondBuiltRoad(m))) {
                    despawn(level, m.id(), true);
                    continue;
                }
                if (m.kind() == Kind.CARAVAN && !m.marching()) {
                    // Arrived at the destination square: rest until the shipment delivers and removes the caravan.
                    for (Entity e : entities(level, m.id()))
                        if (e instanceof Mob mob)
                            mob.getNavigation().stop();
                    continue;
                }
                steer(level, m, squad);
                continue;
            }
            if (!m.marching() || beyondBuiltRoad(m))
                continue;
            Waypoint here = m.position();
            if (!anyPlayerWithin(players, here.x() + 0.5, here.z() + 0.5, spawnSq) || !loaded(level, here.x(), here.z()))
                continue;
            spawn(level, m, squads);
        }
    }

    private static boolean beyondBuiltRoad(March m) {
        return m.kind() == Kind.ARMY && m.roadEndStep() >= 0 && m.stepIndex() >= m.roadEndStep();
    }

    private static void spawn(ServerLevel level, March m, Map<UUID, Squad> squads) {
        discardStrays(level, m.id());
        Squad squad = new Squad(m.id(), m.kind(), 1 + Math.max(0, m.kind() == Kind.CARAVAN ? m.squad() : m.squad() - 1));
        squads.put(m.id(), squad);
        int count = m.kind() == Kind.CARAVAN ? 1 + m.squad() : m.squad();
        for (int i = 0; i < count; i++) {
            int idx = Math.max(0, m.stepIndex() - 2 * i);
            Waypoint w = m.route().get(idx);
            if (!loaded(level, w.x(), w.z()))
                w = m.position();
            int y = RoadPlacer.findWalkableY(level, w.x(), w.z(), WALK_STYLE);
            Entity e = m.kind() == Kind.CARAVAN ? (i == 0 ? caravanLeader(level, m) : packMule(level, m))
                                                : soldier(level, m, i);
            if (e == null)
                continue;
            tag(e, m, i == 0);
            RoadPlanner.Sample s = RoadPlanner.sampleAt(m.route(), idx);
            float yaw = (float) (Math.toDegrees(Math.atan2(s.dirZ(), s.dirX())) - 90.0);
            e.moveTo(w.x() + 0.5, y, w.z() + 0.5, yaw, 0.0f);
            squad.members.add(e.getUUID());
            if (!level.addFreshEntity(e))
                squad.members.remove(e.getUUID());
        }
        if (m.kind() == Kind.CARAVAN)
            leashTrain(level, squad);
        if (squad.members.isEmpty())
            squads.remove(m.id());
    }

    /** Mule train: every pack mule is visibly leashed to the party member ahead of it (leader first). */
    static void leashTrain(ServerLevel level, Squad squad) {
        Entity ahead = null;
        for (UUID id : squad.members) {
            Entity e = level.getEntity(id);
            if (e == null || !e.isAlive())
                continue;
            if (ahead != null && e instanceof Mule mule) {
                if (!mule.isLeashed() || mule.getLeashHolder() != ahead) {
                    if (mule.distanceTo(ahead) <= LEASH_RANGE)
                        mule.setLeashedTo(ahead, true);
                    else if (mule.isLeashed())
                        unleash(mule);
                }
            }
            ahead = e;
        }
    }

    /** Removes a lead without ever dropping a lead item (marching parties never create loot). */
    static void unleash(Entity e) {
        if (e instanceof Mob mob && mob.isLeashed())
            mob.dropLeash(true, false);
    }

    private static void tag(Entity e, March m, boolean leader) {
        var t = e.getPersistentData();
        t.putBoolean(MARCH_TAG, true);
        t.putUUID(MARCH_ID_TAG, m.id());
        if (m.kind() == Kind.CARAVAN) {
            t.putBoolean(CARAVAN_TAG, true);
            t.putUUID(CARAVAN_ID_TAG, m.id());
        } else {
            t.putBoolean(ARMY_TAG, true);
            t.putUUID(ARMY_ID_TAG, m.id());
        }
        if (leader)
            t.putBoolean(LEADER_TAG, true);
    }

    private static MillVillager caravanLeader(ServerLevel level, March m) {
        MillVillager v = ModEntities.MILL_VILLAGER.get().create(level);
        if (v == null)
            return null;
        VillagerType vt = pickType(MarchService.culture(m), false, List.of());
        prepareVillager(v, vt);
        v.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.LEAD));
        v.setCustomName(Component.translatable("millenairekingdoms.march.caravan_leader"));
        v.setCustomNameVisible(false);
        return v;
    }

    private static Mule packMule(ServerLevel level, March m) {
        Mule mule = EntityType.MULE.create(level);
        if (mule == null)
            return null;
        mule.setChest(true);
        mule.goalSelector.removeAllGoals(g -> true);
        mule.targetSelector.removeAllGoals(g -> true);
        mule.goalSelector.addGoal(0, new FloatGoal(mule));
        var speedAttr = mule.getAttribute(Attributes.MOVEMENT_SPEED);
        if (speedAttr != null)
            speedAttr.setBaseValue(MULE_BASE_SPEED);
        mule.setSilent(true);
        return mule;
    }

    private static MillVillager soldier(ServerLevel level, March m, int index) {
        MillVillager v = ModEntities.MILL_VILLAGER.get().create(level);
        if (v == null)
            return null;
        List<String> types = m.unitTypes();
        VillagerType vt = null;
        if (!types.isEmpty()) {
            var id = ResourceLocation.tryParse(types.get(index % types.size()));
            vt = id == null ? null : ModCultures.getVillagerType(id);
        }
        if (vt == null)
            vt = pickType(MarchService.culture(m), true, List.of());
        prepareVillager(v, vt);
        if (index == 0) {
            ItemStack banner = banner(level, m);
            v.setItemSlot(EquipmentSlot.HEAD, banner.copy());
            v.setItemInHand(InteractionHand.MAIN_HAND, banner.copy());
            v.setDropChance(EquipmentSlot.HEAD, 0.0f);
            v.setDropChance(EquipmentSlot.MAINHAND, 0.0f);
            v.getPersistentData().putBoolean(BEARER_TAG, true);
            v.setCustomName(Component.translatable("millenairekingdoms.march.standard_bearer"));
            v.setCustomNameVisible(true);
        } else
            v.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.IRON_SWORD));
        v.setDropChance(EquipmentSlot.MAINHAND, 0.0f);
        return v;
    }

    private static void prepareVillager(MillVillager v, VillagerType vt) {
        if (vt != null) {
            v.setVillagerTypeId(vt.id());
            v.syncTypeDerivedFlags(vt);
            VillagerAppearanceFactory.randomizeAppearance(v, vt);
        }
        v.setNoAi(false);
        v.goalSelector.removeAllGoals(g -> true);
        v.targetSelector.removeAllGoals(g -> true);
        v.goalSelector.addGoal(0, new FloatGoal(v));
        v.setSilent(true);
    }

    /** The source village's own banner, generated by Millénaire's native banner service when it has none yet. */
    public static ItemStack banner(ServerLevel level, March m) {
        var access = level.registryAccess();
        Village village = PoliticsService.village(level, m.source());
        ItemStack banner = ItemStack.EMPTY;
        try {
            if (village != null)
                banner = village.getBannerStack(access);
            if ((banner == null || banner.isEmpty()) && village != null) {
                var type = ModCultures.getVillageType(village.getVillageTypeId());
                if (type != null)
                    banner = VillageBannerService.generateVillageBanner(
                            type, access, RandomSource.create(m.source().getMostSignificantBits()));
            }
            if (banner == null || banner.isEmpty()) {
                var culture = MarchService.culture(m) == null ? null : ModCultures.getCulture(MarchService.culture(m));
                if (culture != null)
                    banner = VillageBannerService.getCultureBanner(culture, access);
            }
        } catch (RuntimeException unavailable) {
            banner = ItemStack.EMPTY;
        }
        return banner == null || banner.isEmpty() ? VillageBannerService.fallbackBanner() : banner;
    }

    private static VillagerType pickType(ResourceLocation culture, boolean raider, List<String> preferred) {
        var all = ModCultures.getAllVillagerTypes()
                          .values()
                          .stream()
                          .filter(vt -> !vt.isChild() && !vt.isHostile() && vt.isRaider() == raider)
                          .sorted(Comparator.comparing(vt -> vt.id().toString()))
                          .toList();
        var own = all.stream().filter(vt -> culture == null || culture.equals(vt.culture())).toList();
        var pool = own.isEmpty() ? all : own;
        if (!raider)
            for (var vt : pool)
                if (vt.id().getPath().contains("merchant") || vt.id().getPath().contains("trader"))
                    return vt;
        return pool.isEmpty() ? null : pool.getFirst();
    }

    // ---------------------------------------------------------------- steering

    private static void steer(ServerLevel level, March m, Squad squad) {
        long now = level.getGameTime();
        List<Entity> alive = entities(level, m.id());
        if (alive.isEmpty())
            return;
        Entity leader = alive.getFirst();
        if (MarchCombatHandler.retaliate(level, m, alive))
            return;
        if (squad.engagedWith != null && MarchCombatHandler.fight(level, squad, alive))
            return;
        if (m.kind() == Kind.CARAVAN) {
            int next = m.nextStop();
            if (next < m.stops().size() && m.stepIndex() >= m.stops().get(next)) {
                m.setPauseUntil(now + MarchConfig.current().villageStopTicks());
                m.setNextStop(next + 1);
                MarchSavedData.get(level).setDirty();
            }
            if (now < m.pauseUntil()) {
                for (Entity e : alive)
                    if (e instanceof Mob mob)
                        mob.getNavigation().stop();
                return;
            }
        }
        if (leader instanceof Mob mob) {
            boolean isStuck = stuck(squad, leader, m);
            boolean needNewPath = mob.getNavigation().isDone() || squad.navTargetIdx < 0
                    || squad.navTargetIdx <= m.stepIndex() + 4 || squad.navTargetIdx > m.lastIndex();
            if (needNewPath || isStuck) {
                double speed = m.kind() == Kind.CARAVAN ? CARAVAN_SPEED : ARMY_SPEED;
                int targetIdx = Math.min(m.lastIndex(), m.stepIndex() + LOOKAHEAD);
                int chosenIdx = loadedIndexToward(level, m, m.stepIndex(), targetIdx);
                if (chosenIdx >= 0) {
                    Waypoint target = m.route().get(chosenIdx);
                    int y = RoadPlacer.findWalkableY(level, target.x(), target.z(), WALK_STYLE);
                    boolean pathed = mob.getNavigation().moveTo(target.x() + 0.5, y, target.z() + 0.5, speed);
                    if (pathed && !isStuck) {
                        squad.navTargetIdx = chosenIdx;
                    } else if (isStuck) {
                        nudge(level, mob, m, squad);
                        squad.navTargetIdx = -1;
                    } else {
                        // Try shorter intermediate targets before ever falling back to setPos.
                        int fallbackIdx = tryIntermediateMove(level, mob, m, speed);
                        squad.navTargetIdx = fallbackIdx;
                    }
                } else if (isStuck) {
                    nudge(level, mob, m, squad);
                    squad.navTargetIdx = -1;
                }
            }
        }
        for (int i = 1; i < alive.size(); i++) {
            Entity f = alive.get(i);
            if (!(f instanceof Mob mob))
                continue;
            int idx = Math.max(0, m.stepIndex() - 2 * i);
            Waypoint slot = m.route().get(idx);
            double gap = f.distanceTo(leader);
            if (gap > MAX_FOLLOW_GAP && loaded(level, slot.x(), slot.z())) {
                // Safety only: a follower left behind (e.g. stuck in a hole) rejoins its party.
                int y = RoadPlacer.findWalkableY(level, slot.x(), slot.z(), WALK_STYLE);
                f.teleportTo(slot.x() + 0.5, y, slot.z() + 0.5);
                continue;
            }
            if (!loaded(level, slot.x(), slot.z()))
                continue;
            double distToSlot = Math.hypot(f.getX() - (slot.x() + 0.5), f.getZ() - (slot.z() + 0.5));
            if (distToSlot <= 1.6 && !mob.getNavigation().isDone())
                continue;
            if (mob.getNavigation().isDone() || distToSlot > 2.5) {
                int y = RoadPlacer.findWalkableY(level, slot.x(), slot.z(), WALK_STYLE);
                double followSpeed;
                if (f instanceof Mule)
                    followSpeed = distToSlot > 4.0 ? 1.15 : MULE_FOLLOW_SPEED;
                else
                    followSpeed = distToSlot > 4.5 ? SOLDIER_CATCHUP_SPEED : ARMY_SPEED;
                mob.getNavigation().moveTo(slot.x() + 0.5, y, slot.z() + 0.5, followSpeed);
            }
        }
        if (m.kind() == Kind.CARAVAN)
            leashTrain(level, squad);
    }

    private static int tryIntermediateMove(ServerLevel level, Mob mob, March m, double speed) {
        for (int offset : new int[] {4, 2}) {
            int idx = Math.min(m.lastIndex(), m.stepIndex() + offset);
            if (idx <= m.stepIndex())
                continue;
            int chosen = loadedIndexToward(level, m, m.stepIndex(), idx);
            if (chosen < 0)
                continue;
            Waypoint w = m.route().get(chosen);
            int y = RoadPlacer.findWalkableY(level, w.x(), w.z(), WALK_STYLE);
            if (mob.getNavigation().moveTo(w.x() + 0.5, y, w.z() + 0.5, speed))
                return chosen;
        }
        return -1;
    }

    private static boolean stuck(Squad squad, Entity leader, March m) {
        double x = leader.getX();
        double z = leader.getZ();
        boolean movedLittle = !Double.isNaN(squad.lastLeaderX)
                && Math.hypot(x - squad.lastLeaderX, z - squad.lastLeaderZ) < 0.25;
        squad.lastLeaderX = x;
        squad.lastLeaderZ = z;
        if (m.stepIndex() == squad.lastStep && movedLittle)
            squad.stuck++;
        else {
            squad.stuck = 0;
            squad.lastStep = m.stepIndex();
        }
        return squad.stuck >= STUCK_THRESHOLD;
    }

    /** One smooth block along the road when navigation cannot find a path, or past an obstacle if stalled. */
    private static void nudge(ServerLevel level, Mob mob, March m, Squad squad) {
        if (squad.stuck >= STUCK_THRESHOLD) {
            int nextIdx = Math.min(m.lastIndex(), m.stepIndex() + 2);
            Waypoint dst = m.route().get(nextIdx);
            if (loaded(level, dst.x(), dst.z())) {
                int y = RoadPlacer.findWalkableY(level, dst.x(), dst.z(), WALK_STYLE);
                mob.setPos(dst.x() + 0.5, y, dst.z() + 0.5);
                m.setStepIndex(nextIdx);
                if (nextIdx >= m.lastIndex() && m.marching())
                    m.setStatus(Status.ARRIVED, level.getGameTime());
                MarchSavedData.get(level).setDirty();
                squad.stuck = 0;
                squad.lastStep = nextIdx;
                squad.lastLeaderX = dst.x() + 0.5;
                squad.lastLeaderZ = dst.z() + 0.5;
                return;
            }
        }
        Waypoint next = m.route().get(Math.min(m.lastIndex(), m.stepIndex() + 1));
        if (!loaded(level, next.x(), next.z()))
            return;
        double dx = next.x() + 0.5 - mob.getX(), dz = next.z() + 0.5 - mob.getZ();
        double d = Math.hypot(dx, dz);
        if (d < 1e-3)
            return;
        double step = Math.min(1.0, d);
        int y = RoadPlacer.findWalkableY(level, next.x(), next.z(), WALK_STYLE);
        mob.setPos(mob.getX() + dx / d * step, y, mob.getZ() + dz / d * step);
    }

    private static int loadedIndexToward(ServerLevel level, March m, int from, int to) {
        for (int i = to; i > from; i--) {
            Waypoint w = m.route().get(i);
            if (loaded(level, w.x(), w.z()))
                return i;
        }
        return -1;
    }

    // ---------------------------------------------------------------- despawn

    /**
     * Discards every entity of a march. When {@code resume} is true the march keeps its leader's last road step and
     * continues in the background; nothing physical is ever persisted.
     */
    public static void despawn(ServerLevel level, UUID march, boolean resume) {
        Map<UUID, Squad> squads = ACTIVE.get(level.dimension());
        Squad squad = squads == null ? null : squads.remove(march);
        if (!resume)
            MarchCombatHandler.clearMarch(march);
        if (squad != null) {

            if (resume) {
                Entity leader = level.getEntity(squad.members.isEmpty() ? null : squad.members.getFirst());
                March m = MarchSavedData.get(level).march(march);
                if (leader != null && m != null)
                    MarchService.syncFromLeader(level, m, leader.getX(), leader.getZ());
            }
            for (UUID id : squad.members) {
                Entity e = level.getEntity(id);
                if (e != null)
                    unleash(e);
            }
            for (UUID id : squad.members) {
                Entity e = level.getEntity(id);
                if (e != null)
                    discardQuietly(e);
            }
        }
        discardStrays(level, march);
    }

    private static void discardStrays(ServerLevel level, UUID march) {
        for (Entity e : level.getAllEntities())
            if (isMarchEntity(e) && march.equals(marchId(e)))
                discardQuietly(e);
    }

    private static void discardQuietly(Entity e) {
        unleash(e);
        // A party member that is dying right now (its own death event is settling the march) finishes its death.
        if (e instanceof LivingEntity living && living.isDeadOrDying())
            return;
        e.discard();
    }

    private static Entity leader(ServerLevel level, Squad squad) {
        if (squad.members.isEmpty())
            return null;
        Entity e = level.getEntity(squad.members.getFirst());
        return e != null && e.isAlive() ? e : null;
    }

    // ---------------------------------------------------------------- combat rules (delegated to MarchCombatHandler)

    /** The kingdom an attacker fights for: a ruling player's kingdom, or the kingdom of an army entity. */
    static UUID allegiance(ServerLevel level, Entity attacker) {
        return MarchCombatHandler.allegiance(level, attacker);
    }

    public static void onIncomingDamage(LivingIncomingDamageEvent event) {
        MarchCombatHandler.onIncomingDamage(event);
    }

    static void punishArmyAttack(ServerLevel level, March army, ServerPlayer player) {
        MarchCombatHandler.punishArmyAttack(level, army, player);
    }

    public static void onDeath(LivingDeathEvent event) {
        MarchCombatHandler.onDeath(event);
    }

    static void punishCaravanKill(ServerLevel level, March caravan, ServerPlayer player) {
        MarchCombatHandler.punishCaravanKill(level, caravan, player);
    }

    public static void onDrops(LivingDropsEvent event) {
        MarchCombatHandler.onDrops(event);
    }

    public static void onInteract(PlayerInteractEvent.EntityInteract event) {
        MarchCombatHandler.onInteract(event);
    }

    public static void onInteractSpecific(PlayerInteractEvent.EntityInteractSpecific event) {
        MarchCombatHandler.onInteractSpecific(event);
    }

    // ---------------------------------------------------------------- helpers

    static boolean loaded(ServerLevel level, int x, int z) {
        return level.hasChunk(SectionPos.blockToSectionCoord(x), SectionPos.blockToSectionCoord(z));
    }

    private static boolean anyPlayerWithin(Collection<? extends ServerPlayer> players, double x, double z,
            double maxSq) {
        for (ServerPlayer p : players) {
            if (p.isSpectator())
                continue;
            double dx = p.getX() - x, dz = p.getZ() - z;
            if (dx * dx + dz * dz <= maxSq)
                return true;
        }
        return false;
    }
}
