package com.millenairekingdoms.roads;

import com.millenairekingdoms.roads.RoadSavedData.RoadSegment;
import com.millenairekingdoms.roads.RoadSavedData.Status;
import com.millenairekingdoms.roads.RoadSavedData.Waypoint;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BiomeTags;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.RandomState;

/**
 * Chunk-generation-free 2D road planner. Uses only {@link BiomeSource} and
 * {@link ChunkGenerator#getBaseHeight} noise sampling so ungenerated chunks are never loaded or generated
 * during planning.
 *
 * <p>Plans organic curved routes via weighted 2D A* with deterministic Perlin noise perturbation, strict Ocean
 * biome prohibition ({@link BiomeTags#IS_OCEAN}), high River/Mountain/Hill traversal penalties, severe steep-cliff
 * slope rejection for valley/shoreline-following routes, and Catmull-Rom cubic spline smoothing.
 */
public final class RoadPlanner {
    private static final int OCEAN_SAMPLE_STEP = 4;
    private static final double RIVER_COST_MULTIPLIER = 10.0;
    private static final double MOUNTAIN_COST_MULTIPLIER = 12.0;
    private static final double HILL_COST_MULTIPLIER = 8.0;
    private static final double SWAMP_COST_MULTIPLIER = 1.6;
    private static final double SLOPE_PENALTY_WEIGHT = 3.5;
    private static final double STEEP_CLIFF_COST_MULTIPLIER = 55.0;
    private static final double ELEVATION_ABOVE_BASE_WEIGHT = 0.65;
    private static final double PERLIN_FREQUENCY = 0.028;
    private static final int MAX_ASTAR_EXPANSIONS = 4096;
    private static final java.util.concurrent.atomic.AtomicLong PLAN_CALLS =
            new java.util.concurrent.atomic.AtomicLong();

    public static long planCallCount() {
        return PLAN_CALLS.get();
    }

    @FunctionalInterface
    public interface BiomeQuery {
        Holder<Biome> biomeAt(int x, int z);
    }

    @FunctionalInterface
    public interface HeightQuery {
        int heightAt(int x, int z);

        /**
         * Depth of standing water above the ground at {@code (x, z)} (0 = dry land). Lakes and rivers in non-river
         * biomes are otherwise invisible to the planner, because the surface height of water looks like flat land.
         */
        default int waterDepthAt(int x, int z) {
            return 0;
        }
    }

    /** Cost multiplier for A* cells over water (at least as expensive as a river biome). */
    private static final double WATER_COST_MULTIPLIER = 12.0;
    /** Cost multiplier for deep water ({@link #DEEP_WATER_DEPTH}+ blocks), e.g. the middle of a large lake. */
    private static final double DEEP_WATER_COST_MULTIPLIER = 24.0;
    private static final int DEEP_WATER_DEPTH = 5;
    /** Cost discount when riding along an existing road/bridge instead of building a parallel span. */
    private static final double EXISTING_ROAD_COST_MULTIPLIER = 0.55;
    /** Cost penalty for running parallel within {@link #PARALLEL_ROAD_EXCLUSION_RADIUS} of an existing road off-center. */
    private static final double PARALLEL_ROAD_COST_MULTIPLIER = 6.0;
    private static final int PARALLEL_ROAD_EXCLUSION_RADIUS = 12;

    /** Matched span along a previously planned/built road segment for A* edge {@code (x1,z1)->(x2,z2)}. */
    public record EdgeMatch(int segmentIndex, int startStep, int endStep) {}

    /** Spatial query allowing new road plans to detect and reuse existing roads and bridges. */
    public interface ExistingRoadQuery {
        ExistingRoadQuery NONE = new ExistingRoadQuery() {
            @Override
            public boolean mightBeNear(int x, int z, int radius) {
                return false;
            }

            @Override
            public EdgeMatch matchEdge(int x1, int z1, int x2, int z2, int radius,
                    int minStepDelta, int maxStepDelta, int preferredSegIdx) {
                return null;
            }

            @Override
            public List<Waypoint> segmentSteps(int segmentIndex) {
                return List.of();
            }
        };

        boolean mightBeNear(int x, int z, int radius);

        default boolean isNearPoint(int x, int z, int radius) {
            return false;
        }

        default boolean isParallelNear(int x1, int z1, int x2, int z2, int radius) {
            return false;
        }

        EdgeMatch matchEdge(int x1, int z1, int x2, int z2, int radius,
                int minStepDelta, int maxStepDelta, int preferredSegIdx);

        List<Waypoint> segmentSteps(int segmentIndex);
    }

    /** 16-block spatial hash index of non-cancelled roads inside the planning corridor. */
    public static final class ExistingRoadIndex implements ExistingRoadQuery {
        private final RoadIndexSupport support;

        private ExistingRoadIndex(RoadIndexSupport support) {
            this.support = support;
        }

        /** Indexes active/completed/paused segments touching the corridor between {@code a} and {@code b}. */
        public static ExistingRoadQuery fromSegments(
                Collection<RoadSegment> allSegments, BlockPos a, BlockPos b) {
            return fromWaypointLists(RoadIndexSupport.collectCorridorSegments(allSegments, a, b));
        }

        /** Builds an index directly from pre-planned waypoint sequences (primarily for tests). */
        public static ExistingRoadQuery fromWaypointLists(List<List<Waypoint>> routes) {
            RoadIndexSupport built = RoadIndexSupport.build(routes);
            return built == null ? ExistingRoadQuery.NONE : new ExistingRoadIndex(built);
        }

        @Override
        public boolean mightBeNear(int x, int z, int radius) {
            return support.mightBeNear(x, z, radius);
        }

        @Override
        public boolean isNearPoint(int x, int z, int radius) {
            return support.isNearPoint(x, z, radius);
        }

        @Override
        public boolean isParallelNear(int x1, int z1, int x2, int z2, int radius) {
            return support.isParallelNear(x1, z1, x2, z2, radius);
        }

        @Override
        public EdgeMatch matchEdge(int x1, int z1, int x2, int z2, int radius,
                int minStepDelta, int maxStepDelta, int preferredSegIdx) {
            return support.matchEdge(x1, z1, x2, z2, radius, minStepDelta, maxStepDelta, preferredSegIdx);
        }

        @Override
        public List<Waypoint> segmentSteps(int segmentIndex) {
            return support.segmentSteps(segmentIndex);
        }
    }

    /** Returns true when {@code (x, z)} lies inside a village footprint the road should not cut through. */
    @FunctionalInterface
    public interface FootprintQuery {
        FootprintQuery NONE = (x, z) -> false;

        boolean blocked(int x, int z);
    }

    /** Cost multiplier when starting inside an endpoint threshold margin and stepping immediately outward. */
    private static final double FOOTPRINT_COST_MULTIPLIER = 40.0;

    public record PlanResult(boolean ok, List<Waypoint> waypoints, int totalBlocks, String failureReason) {
        public static PlanResult success(List<Waypoint> waypoints, int totalBlocks) {
            return new PlanResult(true, waypoints, totalBlocks, null);
        }
        public static PlanResult fail(String reason) {
            return new PlanResult(false, List.of(), 0, reason);
        }
    }

    public record Sample(int x, int z, double dirX, double dirZ) {}

    private RoadPlanner() {}

    /**
     * Plans a 2D route between {@code start} and {@code end} without loading or generating any chunks.
     */
    public static PlanResult plan(ServerLevel level, BlockPos start, BlockPos end, RoadConfig.Settings cfg) {
        BiomeQuery biomeQuery = chunkFreeBiomeQuery(level);
        HeightQuery heightQuery = chunkFreeHeightQuery(level);
        return plan(start, end, cfg, biomeQuery, heightQuery);
    }

    /**
     * Plans a 2D route between {@code startThresh} and {@code endThresh} using orthogonal flush approaches
     * ({@code startThresh -> startApproach} and {@code endApproach -> endThresh}) so roads meet village border
     * gates head-on without cutting diagonally across gate walls.
     */
    public static PlanResult planWithFlushApproaches(ServerLevel level, BlockPos startThresh, BlockPos startApproach,
            BlockPos endApproach, BlockPos endThresh, RoadConfig.Settings cfg) {
        return planWithFlushApproaches(level, startThresh, startApproach, endApproach, endThresh, cfg,
                FootprintQuery.NONE);
    }

    public static PlanResult planWithFlushApproaches(ServerLevel level, BlockPos startThresh, BlockPos startApproach,
            BlockPos endApproach, BlockPos endThresh, RoadConfig.Settings cfg, FootprintQuery footprint) {
        return planWithFlushApproaches(level, startThresh, startApproach, endApproach, endThresh, cfg, footprint,
                ExistingRoadQuery.NONE);
    }

    public static PlanResult planWithFlushApproaches(ServerLevel level, BlockPos startThresh, BlockPos startApproach,
            BlockPos endApproach, BlockPos endThresh, RoadConfig.Settings cfg, FootprintQuery footprint,
            ExistingRoadQuery existingRoads) {
        return planWithFlushApproaches(startThresh, startApproach, endApproach, endThresh, cfg,
                chunkFreeBiomeQuery(level), chunkFreeHeightQuery(level), footprint, existingRoads);
    }

    public static PlanResult planWithFlushApproaches(BlockPos startThresh, BlockPos startApproach,
            BlockPos endApproach, BlockPos endThresh, RoadConfig.Settings cfg,
            BiomeQuery biomeQuery, HeightQuery heightQuery) {
        return planWithFlushApproaches(startThresh, startApproach, endApproach, endThresh, cfg, biomeQuery,
                heightQuery, FootprintQuery.NONE, ExistingRoadQuery.NONE);
    }

    public static PlanResult planWithFlushApproaches(BlockPos startThresh, BlockPos startApproach,
            BlockPos endApproach, BlockPos endThresh, RoadConfig.Settings cfg,
            BiomeQuery biomeQuery, HeightQuery heightQuery, FootprintQuery footprint) {
        return planWithFlushApproaches(startThresh, startApproach, endApproach, endThresh, cfg, biomeQuery,
                heightQuery, footprint, ExistingRoadQuery.NONE);
    }

    public static PlanResult planWithFlushApproaches(BlockPos startThresh, BlockPos startApproach,
            BlockPos endApproach, BlockPos endThresh, RoadConfig.Settings cfg,
            BiomeQuery biomeQuery, HeightQuery heightQuery, FootprintQuery footprint,
            ExistingRoadQuery existingRoads) {
        FootprintQuery fp = footprint == null ? FootprintQuery.NONE : footprint;
        ExistingRoadQuery er = existingRoads == null ? ExistingRoadQuery.NONE : existingRoads;
        double threshDist = Math.hypot((double) endThresh.getX() - startThresh.getX(),
                (double) endThresh.getZ() - startThresh.getZ());
        if (threshDist < 4.0)
            return PlanResult.fail("Villages are too close for a separate highway.");
        if (threshDist > cfg.maxSegmentDistance())
            return PlanResult.fail("OVER_DISTANCE");

        double approachDist = Math.hypot((double) endApproach.getX() - startApproach.getX(),
                (double) endApproach.getZ() - startApproach.getZ());
        boolean useApproaches = threshDist >= 16.0 && approachDist >= 4.0
                && (!startThresh.equals(startApproach) || !endThresh.equals(endApproach))
                && isSegmentOceanFree(startThresh.getX(), startThresh.getZ(),
                        startApproach.getX(), startApproach.getZ(), biomeQuery)
                && isSegmentOceanFree(endApproach.getX(), endApproach.getZ(),
                        endThresh.getX(), endThresh.getZ(), biomeQuery);

        if (!useApproaches) {
            return plan(startThresh, endThresh, cfg, biomeQuery, heightQuery, fp, er);
        }

        PlanResult middle = plan(startApproach, endApproach, cfg, biomeQuery, heightQuery, fp, er);
        if (!middle.ok()) {
            boolean approachItselfOcean =
                    isOceanBiome(biomeQuery.biomeAt(startApproach.getX(), startApproach.getZ()))
                            || isOceanBiome(biomeQuery.biomeAt(endApproach.getX(), endApproach.getZ()));
            if (approachItselfOcean || threshDist < 48.0) {
                return plan(startThresh, endThresh, cfg, biomeQuery, heightQuery, fp, er);
            }
            return middle;
        }

        List<Waypoint> combined = new ArrayList<>(middle.waypoints().size() + 16);
        Waypoint sT = new Waypoint(startThresh.getX(), startThresh.getZ());
        Waypoint eT = new Waypoint(endThresh.getX(), endThresh.getZ());
        combined.add(sT);
        Waypoint firstMid = middle.waypoints().getFirst();
        EdgeMatch startMatch = er != ExistingRoadQuery.NONE
                ? er.matchEdge(sT.x(), sT.z(), firstMid.x(), firstMid.z(), 4, 1, 80, -1)
                : null;
        if (startMatch != null) {
            RoadPathSmoother.appendStepRange(
                    combined, er.segmentSteps(startMatch.segmentIndex()), startMatch.startStep(), startMatch.endStep());
        }
        for (Waypoint w : middle.waypoints()) {
            if (combined.getLast().x() != w.x() || combined.getLast().z() != w.z()) {
                combined.add(w);
            }
        }
        Waypoint lastMid = combined.getLast();
        EdgeMatch endMatch = er != ExistingRoadQuery.NONE
                ? er.matchEdge(lastMid.x(), lastMid.z(), eT.x(), eT.z(), 4, 1, 80, -1)
                : null;
        if (endMatch != null) {
            RoadPathSmoother.appendStepRange(
                    combined, er.segmentSteps(endMatch.segmentIndex()), endMatch.startStep(), endMatch.endStep());
        }
        if (combined.getLast().x() != eT.x() || combined.getLast().z() != eT.z()) {
            combined.add(eT);
        }
        List<Waypoint> steps = rasterize8Connected(combined);
        int totalBlocks = steps.size();
        int maxAllowed = Math.max(cfg.maxSegmentDistance(), (int) Math.round(cfg.maxSegmentDistance() * 2.2));
        if (totalBlocks > maxAllowed) {
            return PlanResult.fail("OVER_DISTANCE");
        }
        return PlanResult.success(List.copyOf(steps), Math.max(1, totalBlocks));
    }

    private static BiomeQuery chunkFreeBiomeQuery(ServerLevel level) {
        BiomeSource biomeSource = level.getChunkSource().getGenerator().getBiomeSource();
        Climate.Sampler sampler = level.getChunkSource().randomState().sampler();
        int seaQuartY = QuartPos.fromBlock(level.getSeaLevel());
        Map<Long, Holder<Biome>> quartCache = new HashMap<>();
        return (x, z) -> {
            int qx = QuartPos.fromBlock(x);
            int qz = QuartPos.fromBlock(z);
            return quartCache.computeIfAbsent(
                    pack(qx, qz), k -> biomeSource.getNoiseBiome(qx, seaQuartY, qz, sampler));
        };
    }

    private static HeightQuery chunkFreeHeightQuery(ServerLevel level) {
        ChunkGenerator generator = level.getChunkSource().getGenerator();
        RandomState randomState = level.getChunkSource().randomState();
        BiomeQuery biomeQuery = chunkFreeBiomeQuery(level);
        int seaLevel = level.getSeaLevel();
        Map<Long, Integer> surfaceCache = new HashMap<>();
        Map<Long, Integer> waterCache = new HashMap<>();
        return new HeightQuery() {
            @Override
            public int heightAt(int x, int z) {
                return surfaceCache.computeIfAbsent(pack(x, z),
                        k -> generator.getBaseHeight(x, z, Heightmap.Types.WORLD_SURFACE_WG, level, randomState));
            }

            @Override
            public int waterDepthAt(int x, int z) {
                return waterCache.computeIfAbsent(pack(x, z), k -> {
                    int surface = heightAt(x, z);
                    // ChunkGenerator.getBaseHeight returns firstFreeY (topBlockY + 1); sea water fills below seaLevel,
                    // so any dry non-river surface above seaLevel has zero standing sea water.
                    if (surface > seaLevel && !biomeQuery.biomeAt(x, z).is(BiomeTags.IS_RIVER))
                        return 0;
                    // WORLD_SURFACE_WG counts fluids as surface, OCEAN_FLOOR_WG only motion-blocking blocks.
                    int floor = generator.getBaseHeight(x, z, Heightmap.Types.OCEAN_FLOOR_WG, level, randomState);
                    return Math.max(0, surface - floor);
                });
            }
        };
    }

    /**
     * Plans an organic curved 2D route using the provided biome query and a flat height baseline.
     */
    public static PlanResult plan(BlockPos start, BlockPos end, RoadConfig.Settings cfg, BiomeQuery biomeQuery) {
        return plan(start, end, cfg, biomeQuery, (x, z) -> 64);
    }

    /**
     * Plans a valley-following, organic curved 2D route using chunk-free biome and base-height queries.
     */
    public static PlanResult plan(
            BlockPos start, BlockPos end, RoadConfig.Settings cfg, BiomeQuery biomeQuery, HeightQuery heightQuery) {
        return plan(start, end, cfg, biomeQuery, heightQuery, FootprintQuery.NONE);
    }

    /**
     * Plans a valley-following route that additionally treats village footprints as very expensive terrain, so the
     * highway runs around villages instead of through their interiors.
     */
    public static PlanResult plan(BlockPos start, BlockPos end, RoadConfig.Settings cfg, BiomeQuery biomeQuery,
            HeightQuery heightQuery, FootprintQuery footprint) {
        return plan(start, end, cfg, biomeQuery, heightQuery, footprint, ExistingRoadQuery.NONE);
    }

    /**
     * Plans a valley-following route that additionally treats village footprints as very expensive terrain and
     * reuses nearby existing roads/bridges when advantageous.
     */
    public static PlanResult plan(BlockPos start, BlockPos end, RoadConfig.Settings cfg, BiomeQuery biomeQuery,
            HeightQuery heightQuery, FootprintQuery footprint, ExistingRoadQuery existingRoads) {
        FootprintQuery fp = footprint == null ? FootprintQuery.NONE : footprint;
        ExistingRoadQuery er = existingRoads == null ? ExistingRoadQuery.NONE : existingRoads;
        double directDist = Math.hypot((double) end.getX() - start.getX(), (double) end.getZ() - start.getZ());
        if (directDist < 4.0)
            return PlanResult.fail("Villages are too close for a separate highway.");
        if (directDist > cfg.maxSegmentDistance())
            return PlanResult.fail("OVER_DISTANCE");

        if (isOceanBiome(biomeQuery.biomeAt(start.getX(), start.getZ()))
                || isOceanBiome(biomeQuery.biomeAt(end.getX(), end.getZ()))) {
            return PlanResult.fail("WIDE_OCEAN");
        }

        int gridStep = directDist < 80.0 ? 4 : directDist < 320.0 ? 8 : 16;
        int startX = start.getX();
        int startZ = start.getZ();
        int endX = end.getX();
        int endZ = end.getZ();

        int baseGoalGx = (int) Math.round((endX - startX) / (double) gridStep);
        int baseGoalGz = (int) Math.round((endZ - startZ) / (double) gridStep);
        int[] snappedGoal = selectGoalCell(
                startX, startZ, endX, endZ, baseGoalGx, baseGoalGz, gridStep, biomeQuery, fp);
        if (snappedGoal == null) {
            return PlanResult.fail("WIDE_OCEAN");
        }
        int goalGx = snappedGoal[0];
        int goalGz = snappedGoal[1];

        int pad = Math.max(128, Math.min(480, (int) Math.ceil(directDist * 0.55)));
        int minX = Math.min(startX, endX) - pad;
        int maxX = Math.max(startX, endX) + pad;
        int minZ = Math.min(startZ, endZ) - pad;
        int maxZ = Math.max(startZ, endZ) + pad;

        long seed = (((long) startX * 341873128712L) ^ ((long) endZ * 132897987541L));

        int snapRadius = Math.max(6, gridStep + 2);
        int minStepDelta = Math.max(2, gridStep / 2);
        int maxStepDelta = gridStep * 4 + snapRadius * 2;

        PLAN_CALLS.incrementAndGet();
        int[] expansionsOut = new int[1];
        List<Waypoint> rawPath = runWeightedAStar(startX, startZ, goalGx, goalGz, gridStep, minX, maxX, minZ, maxZ,
                seed, biomeQuery, heightQuery, fp, er, snapRadius, minStepDelta, maxStepDelta, expansionsOut);
        if (rawPath == null) {
            // Exhausting the search budget is not proof of an ocean; report a generic routing failure then.
            return PlanResult.fail(expansionsOut[0] >= MAX_ASTAR_EXPANSIONS ? "NO_ROUTE" : "WIDE_OCEAN");
        }
        if (rawPath.getLast().x() != endX || rawPath.getLast().z() != endZ) {
            rawPath.add(new Waypoint(endX, endZ));
        }

        List<Waypoint> rawSteps = rasterize8Connected(rawPath);
        int rawFootprint = fp != FootprintQuery.NONE ? footprintIntrusion(rawSteps, fp) : 0;

        List<Waypoint> assembled = er != ExistingRoadQuery.NONE
                ? RoadPathSmoother.assembleWithExistingRoads(rawPath, gridStep, seed, biomeQuery, heightQuery, fp, er,
                        snapRadius, minStepDelta, maxStepDelta)
                : null;

        List<Waypoint> steps;
        if (assembled != null) {
            steps = rasterize8Connected(assembled);
            if (!isRouteOceanFree(steps, biomeQuery)
                    || (fp != FootprintQuery.NONE && footprintIntrusion(steps, fp) > rawFootprint)) {
                if (!isRouteOceanFree(rawSteps, biomeQuery)) {
                    return PlanResult.fail("WIDE_OCEAN");
                }
                steps = rawSteps;
            }
        } else {
            List<Waypoint> smoothed = RoadPathSmoother.smoothPath(
                    rawPath, gridStep, seed, biomeQuery, heightQuery, fp, er, true);
            steps = rasterize8Connected(smoothed);
            if (!isRouteOceanFree(steps, biomeQuery)
                    || (fp != FootprintQuery.NONE && footprintIntrusion(steps, fp) > rawFootprint)) {
                if (!isRouteOceanFree(rawSteps, biomeQuery)) {
                    return PlanResult.fail("WIDE_OCEAN");
                }
                steps = rawSteps;
            }
        }

        steps = RoadBridgeStraightener.straightenWaterCrossings(
                steps, biomeQuery, heightQuery, fp, er, cfg.maxBridgeWidth());

        int length = steps.size();
        int maxAllowedPath = Math.max(cfg.maxSegmentDistance(), (int) Math.round(cfg.maxSegmentDistance() * 2.1));
        if (length > maxAllowedPath) {
            return PlanResult.fail("OVER_DISTANCE");
        }
        return PlanResult.success(List.copyOf(steps), Math.max(1, length));
    }

    private static int[] selectGoalCell(int startX, int startZ, int endX, int endZ,
            int baseGoalGx, int baseGoalGz, int gridStep, BiomeQuery biomeQuery, FootprintQuery fp) {
        boolean endOutsideFp = fp == FootprintQuery.NONE || !fp.blocked(endX, endZ);
        int[] best = null;
        double bestDist = Double.POSITIVE_INFINITY;
        for (int dgx = -1; dgx <= 1; dgx++) {
            for (int dgz = -1; dgz <= 1; dgz++) {
                int gx = baseGoalGx + dgx;
                int gz = baseGoalGz + dgz;
                int sx = startX + gx * gridStep;
                int sz = startZ + gz * gridStep;
                if (isOceanBiome(biomeQuery.biomeAt(sx, sz))
                        || !isSegmentOceanFree(sx, sz, endX, endZ, biomeQuery)) {
                    continue;
                }
                if (endOutsideFp
                        && (fp.blocked(sx, sz) || !isSegmentFootprintFree(sx, sz, endX, endZ, fp))) {
                    continue;
                }
                double dist = Math.hypot((double) endX - sx, (double) endZ - sz);
                if (dist < bestDist) {
                    bestDist = dist;
                    best = new int[] { gx, gz };
                }
            }
        }
        if (best != null)
            return best;
        int fallbackX = startX + baseGoalGx * gridStep;
        int fallbackZ = startZ + baseGoalGz * gridStep;
        if (!isSegmentOceanFree(fallbackX, fallbackZ, endX, endZ, biomeQuery))
            return null;
        if (endOutsideFp
                && (fp.blocked(fallbackX, fallbackZ) || !isSegmentFootprintFree(fallbackX, fallbackZ, endX, endZ, fp))) {
            return null;
        }
        return new int[] { baseGoalGx, baseGoalGz };
    }

    static void appendUniqueWaypoint(List<Waypoint> out, Waypoint w) {
        if (out.isEmpty() || out.getLast().x() != w.x() || out.getLast().z() != w.z()) {
            out.add(w);
        }
    }

    private record Node(int gx, int gz, double f) {}

    private static List<Waypoint> runWeightedAStar(int startX, int startZ, int goalGx, int goalGz, int gridStep,
            int minX, int maxX, int minZ, int maxZ, long seed, BiomeQuery biomeQuery, HeightQuery heightQuery,
            FootprintQuery footprint, ExistingRoadQuery existingRoads, int snapRadius, int minStepDelta,
            int maxStepDelta, int[] expansionsOut) {
        long startKey = pack(0, 0);
        long goalKey = pack(goalGx, goalGz);

        Map<Long, Double> gScore = new HashMap<>();
        Map<Long, Long> cameFrom = new HashMap<>();
        Map<Long, Holder<Biome>> biomeCache = new HashMap<>();
        Map<Long, Integer> heightCache = new HashMap<>();
        Map<Long, Integer> waterCache = new HashMap<>();

        int startY = cachedHeight(heightCache, heightQuery, startX, startZ);
        int goalY = cachedHeight(heightCache, heightQuery, startX + goalGx * gridStep, startZ + goalGz * gridStep);
        int valleyBaselineY = Math.min(startY, goalY) + 6;

        boolean hasExisting = existingRoads != null && existingRoads != ExistingRoadQuery.NONE;
        double hWeight = hasExisting ? EXISTING_ROAD_COST_MULTIPLIER : 1.0;

        PriorityQueue<Node> open = new PriorityQueue<>(Comparator.comparingDouble(Node::f));
        gScore.put(startKey, 0.0);
        open.add(new Node(0, 0, Math.hypot(goalGx, goalGz) * gridStep * hWeight));

        int expansions = 0;
        while (!open.isEmpty() && expansions < MAX_ASTAR_EXPANSIONS) {
            Node curr = open.poll();
            long currKey = pack(curr.gx, curr.gz);
            if (currKey == goalKey) {
                expansionsOut[0] = expansions;
                return reconstruct(cameFrom, goalKey, startX, startZ, gridStep);
            }
            double currG = gScore.getOrDefault(currKey, Double.POSITIVE_INFINITY);
            double expectedF = currG + Math.hypot(goalGx - curr.gx, goalGz - curr.gz) * gridStep * hWeight;
            if (curr.f > expectedF + 1e-4)
                continue;
            expansions++;

            int cx = startX + curr.gx * gridStep;
            int cz = startZ + curr.gz * gridStep;
            int currHeight = cachedHeight(heightCache, heightQuery, cx, cz);
            boolean currNearRoad = hasExisting && existingRoads.mightBeNear(cx, cz, snapRadius);
            boolean currInParallelBand = hasExisting && existingRoads.isNearPoint(cx, cz, PARALLEL_ROAD_EXCLUSION_RADIUS);
            boolean currOutsideFp = footprint == FootprintQuery.NONE || !footprint.blocked(cx, cz);

            for (int dgx = -1; dgx <= 1; dgx++) {
                for (int dgz = -1; dgz <= 1; dgz++) {
                    if (dgx == 0 && dgz == 0)
                        continue;
                    int ngx = curr.gx + dgx;
                    int ngz = curr.gz + dgz;
                    int nx = startX + ngx * gridStep;
                    int nz = startZ + ngz * gridStep;
                    if (nx < minX || nx > maxX || nz < minZ || nz > maxZ)
                        continue;

                    if (footprint != FootprintQuery.NONE && currOutsideFp) {
                        if (!isSegmentFootprintFree(cx, cz, nx, nz, footprint))
                            continue;
                        if (dgx != 0 && dgz != 0
                                && (footprint.blocked(cx, nz) || footprint.blocked(nx, cz))) {
                            continue;
                        }
                    }

                    Holder<Biome> nextBiome = cachedBiome(biomeCache, biomeQuery, nx, nz);
                    if (isOceanBiome(nextBiome))
                        continue;
                    int mx = (cx + nx) / 2;
                    int mz = (cz + nz) / 2;
                    Holder<Biome> midBiome = cachedBiome(biomeCache, biomeQuery, mx, mz);
                    if (isOceanBiome(midBiome))
                        continue;
                    if (dgx != 0 && dgz != 0
                            && (isOceanBiome(cachedBiome(biomeCache, biomeQuery, cx, nz))
                                    || isOceanBiome(cachedBiome(biomeCache, biomeQuery, nx, cz)))) {
                        continue;
                    }

                    double stepDist = Math.hypot(dgx, dgz) * gridStep;
                    double nextG;
                    if (currNearRoad && existingRoads.matchEdge(
                            cx, cz, nx, nz, snapRadius, minStepDelta, maxStepDelta, -1) != null) {
                        nextG = currG + stepDist * EXISTING_ROAD_COST_MULTIPLIER;
                    } else {
                        double mult = Math.max(
                                biomeTraversalMultiplier(nextBiome, nx, nz, seed),
                                biomeTraversalMultiplier(midBiome, mx, mz, seed));

                        int nextHeight = cachedHeight(heightCache, heightQuery, nx, nz);
                        int dy = Math.abs(nextHeight - currHeight);
                        int water = cachedWater(waterCache, heightQuery, nx, nz);
                        if (dgx != 0 && dgz != 0) {
                            int c1Height = cachedHeight(heightCache, heightQuery, cx, nz);
                            int c2Height = cachedHeight(heightCache, heightQuery, nx, cz);
                            int cornerMid = (c1Height + c2Height) / 2;
                            dy = Math.max(dy, Math.max(Math.abs(cornerMid - currHeight), Math.abs(nextHeight - cornerMid)));
                            water = Math.max(water, Math.min(
                                    cachedWater(waterCache, heightQuery, cx, nz),
                                    cachedWater(waterCache, heightQuery, nx, cz)));
                        } else if (gridStep >= 16 && (midBiome.is(BiomeTags.IS_RIVER)
                                || isMountainOrAlpineBiome(midBiome) || midBiome.is(BiomeTags.IS_HILL))) {
                            int midHeight = cachedHeight(heightCache, heightQuery, mx, mz);
                            dy = Math.max(dy, Math.max(Math.abs(midHeight - currHeight), Math.abs(nextHeight - midHeight)));
                            water = Math.max(water, cachedWater(waterCache, heightQuery, mx, mz));
                        }
                        int steepThreshold = Math.max(2, (int) Math.round(gridStep * 0.25));
                        double slopePenalty = (dy * (double) dy) * SLOPE_PENALTY_WEIGHT;
                        if (dy > steepThreshold) {
                            slopePenalty += stepDist * STEEP_CLIFF_COST_MULTIPLIER;
                        }
                        int elevAboveValley = Math.max(0, nextHeight - valleyBaselineY);
                        double elevationPenalty = elevAboveValley * ELEVATION_ABOVE_BASE_WEIGHT;

                        if (water >= DEEP_WATER_DEPTH)
                            mult = Math.max(mult, DEEP_WATER_COST_MULTIPLIER);
                        else if (water > 0)
                            mult = Math.max(mult, WATER_COST_MULTIPLIER);

                        if (currInParallelBand && existingRoads.isParallelNear(
                                cx, cz, nx, nz, PARALLEL_ROAD_EXCLUSION_RADIUS)) {
                            mult = Math.max(mult, PARALLEL_ROAD_COST_MULTIPLIER);
                        }

                        if (footprint != FootprintQuery.NONE && (footprint.blocked(nx, nz) || footprint.blocked(mx, mz)))
                            mult *= FOOTPRINT_COST_MULTIPLIER;
                        nextG = currG + stepDist * mult + slopePenalty + elevationPenalty;
                    }
                    long nextKey = pack(ngx, ngz);
                    if (nextG < gScore.getOrDefault(nextKey, Double.POSITIVE_INFINITY)) {
                        gScore.put(nextKey, nextG);
                        cameFrom.put(nextKey, currKey);
                        double h = Math.hypot(goalGx - ngx, goalGz - ngz) * gridStep * hWeight;
                        open.add(new Node(ngx, ngz, nextG + h));
                    }
                }
            }
        }
        expansionsOut[0] = expansions;
        return null;
    }

    /** Counts all route steps inside any blocked village footprint. */
    static int footprintIntrusion(List<Waypoint> steps, FootprintQuery footprint) {
        int count = 0;
        for (int i = 0; i < steps.size(); i++) {
            Waypoint w = steps.get(i);
            if (footprint.blocked(w.x(), w.z()))
                count++;
        }
        return count;
    }

    static boolean isSegmentFootprintFree(int x0, int z0, int x1, int z1, FootprintQuery fp) {
        if (fp == null || fp == FootprintQuery.NONE)
            return true;
        int steps = Math.max(1, Math.max(Math.abs(x1 - x0), Math.abs(z1 - z0)));
        int samples = Math.max(1, (steps + 1) / 2);
        for (int s = 0; s <= samples; s++) {
            double t = (double) s / samples;
            int x = (int) Math.round(x0 + (x1 - x0) * t);
            int z = (int) Math.round(z0 + (z1 - z0) * t);
            if (fp.blocked(x, z))
                return false;
        }
        return true;
    }

    private static double biomeTraversalMultiplier(Holder<Biome> biome, int x, int z, long seed) {
        if (biome.is(BiomeTags.IS_RIVER))
            return RIVER_COST_MULTIPLIER;
        if (isMountainOrAlpineBiome(biome))
            return MOUNTAIN_COST_MULTIPLIER;
        if (biome.is(BiomeTags.IS_HILL))
            return HILL_COST_MULTIPLIER;
        double n = perlin01(x * PERLIN_FREQUENCY, z * PERLIN_FREQUENCY, seed);
        double base = 1.0 + 1.8 * n;
        return isSwampBiome(biome) ? base * SWAMP_COST_MULTIPLIER : base;
    }

    public static boolean isSwampBiome(Holder<Biome> biome) {
        if (biome == null)
            return false;
        if (biome.is(Biomes.SWAMP) || biome.is(Biomes.MANGROVE_SWAMP)
                || biome.is(BiomeTags.HAS_RUINED_PORTAL_SWAMP)) {
            return true;
        }
        String path = biome.unwrapKey().map(k -> k.location().getPath()).orElse("");
        return path.contains("swamp");
    }

    public static boolean isMountainOrAlpineBiome(Holder<Biome> biome) {
        if (biome == null)
            return false;
        if (biome.is(BiomeTags.IS_MOUNTAIN))
            return true;
        String path = biome.unwrapKey().map(k -> k.location().getPath()).orElse("");
        return path.contains("windswept") || path.contains("peaks") || path.contains("slopes");
    }

    private static List<Waypoint> reconstruct(
            Map<Long, Long> cameFrom, long goalKey, int startX, int startZ, int gridStep) {
        List<Waypoint> out = new ArrayList<>();
        long curr = goalKey;
        while (true) {
            int gx = (int) (curr >> 32);
            int gz = (int) curr;
            out.add(new Waypoint(startX + gx * gridStep, startZ + gz * gridStep));
            Long prev = cameFrom.get(curr);
            if (prev == null)
                break;
            curr = prev;
        }
        Collections.reverse(out);
        return out;
    }

    public static boolean isOceanBiome(Holder<Biome> biome) {
        return biome != null && (biome.is(BiomeTags.IS_OCEAN) || biome.is(BiomeTags.IS_DEEP_OCEAN));
    }

    static boolean isSegmentOceanFree(int x0, int z0, int x1, int z1, BiomeQuery query) {
        double dist = Math.hypot((double) x1 - x0, (double) z1 - z0);
        int steps = Math.max(1, (int) Math.ceil(dist / OCEAN_SAMPLE_STEP));
        for (int s = 0; s <= steps; s++) {
            double t = (double) s / steps;
            int x = (int) Math.round(x0 + (x1 - x0) * t);
            int z = (int) Math.round(z0 + (z1 - z0) * t);
            if (isOceanBiome(query.biomeAt(x, z)))
                return false;
        }
        return true;
    }

    static boolean isRouteOceanFree(List<Waypoint> waypoints, BiomeQuery query) {
        for (int i = 0; i < waypoints.size() - 1; i++) {
            Waypoint a = waypoints.get(i);
            Waypoint b = waypoints.get(i + 1);
            if (!isSegmentOceanFree(a.x(), a.z(), b.x(), b.z(), query))
                return false;
        }
        return true;
    }

    private static Holder<Biome> cachedBiome(Map<Long, Holder<Biome>> cache, BiomeQuery query, int x, int z) {
        int qx = QuartPos.fromBlock(x);
        int qz = QuartPos.fromBlock(z);
        long key = pack(qx, qz);
        return cache.computeIfAbsent(key, k -> query.biomeAt(x, z));
    }

    private static int cachedWater(Map<Long, Integer> cache, HeightQuery query, int x, int z) {
        return cache.computeIfAbsent(pack(x, z), k -> query.waterDepthAt(x, z));
    }

    /** Counts route steps over water (sampled every 4 blocks to keep noise lookups cheap). */
    static int waterSteps(List<Waypoint> steps, HeightQuery query) {
        int count = 0;
        for (int i = 0; i < steps.size(); i += 4) {
            Waypoint w = steps.get(i);
            if (query.waterDepthAt(w.x(), w.z()) > 0)
                count++;
        }
        return count;
    }

    private static int cachedHeight(Map<Long, Integer> cache, HeightQuery query, int x, int z) {
        return cache.computeIfAbsent(pack(x, z), k -> query.heightAt(x, z));
    }

    /** Deterministic 2D Perlin-style value/gradient noise in [0.0, 1.0]. */
    static double perlin01(double x, double z, long seed) {
        int xi = (int) Math.floor(x);
        int zi = (int) Math.floor(z);
        double xf = x - xi;
        double zf = z - zi;
        double u = xf * xf * (3.0 - 2.0 * xf);
        double v = zf * zf * (3.0 - 2.0 * zf);

        double n00 = hash01(xi, zi, seed);
        double n10 = hash01(xi + 1, zi, seed);
        double n01 = hash01(xi, zi + 1, seed);
        double n11 = hash01(xi + 1, zi + 1, seed);

        double nx0 = n00 + u * (n10 - n00);
        double nx1 = n01 + u * (n11 - n01);
        return nx0 + v * (nx1 - nx0);
    }

    private static double hash01(int x, int z, long seed) {
        long h = seed ^ (x * 0x9E3779B97F4A7C15L) ^ (z * 0xC2B2AE3D27D4EB4FL);
        h = (h ^ (h >>> 30)) * 0xBF58476D1CE4E5B9L;
        h = (h ^ (h >>> 27)) * 0x94D049BB133111EBL;
        h ^= (h >>> 31);
        return ((h >>> 11) & 0x1FFFFFL) / (double) (1L << 21);
    }

    static long pack(int x, int z) {
        return (((long) x) << 32) | (z & 0xffffffffL);
    }

    public static int polylineLength(List<Waypoint> waypoints) {
        double total = 0.0;
        for (int i = 0; i < waypoints.size() - 1; i++) {
            Waypoint a = waypoints.get(i);
            Waypoint b = waypoints.get(i + 1);
            total += Math.hypot((double) b.x() - a.x(), (double) b.z() - a.z());
        }
        return Math.max(1, (int) Math.ceil(total));
    }

    /**
     * Converts a 2D polyline into a continuous 8-connected integer {@code (x, z)} pixel sequence with
     * {@code max(|dx|, |dz|) <= 1} between every consecutive step.
     */
    public static List<Waypoint> rasterize8Connected(List<Waypoint> waypoints) {
        if (waypoints == null || waypoints.isEmpty())
            return List.of();
        List<Waypoint> pixels = new ArrayList<>();
        pixels.add(waypoints.getFirst());
        for (int i = 0; i < waypoints.size() - 1; i++) {
            int x0 = pixels.getLast().x();
            int z0 = pixels.getLast().z();
            int x1 = waypoints.get(i + 1).x();
            int z1 = waypoints.get(i + 1).z();
            int dx = Math.abs(x1 - x0);
            int dz = Math.abs(z1 - z0);
            int sx = Integer.compare(x1, x0);
            int sz = Integer.compare(z1, z0);
            int err = dx - dz;
            while (x0 != x1 || z0 != z1) {
                int e2 = 2 * err;
                if (e2 > -dz) {
                    err -= dz;
                    x0 += sx;
                }
                if (e2 < dx) {
                    err += dx;
                    z0 += sz;
                }
                if (pixels.getLast().x() != x0 || pixels.getLast().z() != z0) {
                    pixels.add(new Waypoint(x0, z0));
                }
            }
        }
        return pixels;
    }

    /** Samples integer {@code (x, z)} and normalized forward vector at a given step index along waypoints. */
    public static Sample sampleAt(List<Waypoint> waypoints, int stepIndex) {
        if (waypoints == null || waypoints.isEmpty()) {
            return new Sample(0, 0, 1.0, 0.0);
        }
        List<Waypoint> steps = isAlready8Connected(waypoints) ? waypoints : rasterize8Connected(waypoints);
        if (steps.size() < 2) {
            Waypoint w = steps.getFirst();
            return new Sample(w.x(), w.z(), 1.0, 0.0);
        }
        int idx = Math.clamp(stepIndex, 0, steps.size() - 1);
        Waypoint cur = steps.get(idx);
        Waypoint prev = steps.get(Math.max(0, idx - 1));
        Waypoint next = steps.get(Math.min(steps.size() - 1, idx + 1));
        double dx = (double) next.x() - prev.x();
        double dz = (double) next.z() - prev.z();
        double len = Math.hypot(dx, dz);
        double dirX = len > 1e-6 ? dx / len : 1.0;
        double dirZ = len > 1e-6 ? dz / len : 0.0;
        return new Sample(cur.x(), cur.z(), dirX, dirZ);
    }

    private static boolean isAlready8Connected(List<Waypoint> waypoints) {
        for (int i = 0; i < waypoints.size() - 1; i++) {
            Waypoint a = waypoints.get(i);
            Waypoint b = waypoints.get(i + 1);
            int cheb = Math.max(Math.abs(b.x() - a.x()), Math.abs(b.z() - a.z()));
            if (cheb != 1)
                return false;
        }
        return true;
    }
}
