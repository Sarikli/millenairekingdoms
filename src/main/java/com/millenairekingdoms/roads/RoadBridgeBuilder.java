package com.millenairekingdoms.roads;

import com.millenairekingdoms.roads.RoadPlacer.RoadStyle;
import com.millenairekingdoms.roads.RoadSavedData.RoadSegment;
import com.millenairekingdoms.roads.RoadSavedData.Waypoint;
import com.millenairekingdoms.roads.RoadTerrainScanner.ColumnInfo;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BiomeTags;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.SlabType;
import org.millenaire.block.ModBlocks;
import org.millenaire.village.Village;

/**
 * Atomic water-crossing builder for {@link RoadPlacer}: arched river bridges, stone causeways, swamp causeways,
 * existing-bridge adoption, overlap-safe parapets/piers/lanterns, and local cardinal straightening for surprise ponds.
 */
final class RoadBridgeBuilder {
    private record BridgeCell(int x, int z, int y, boolean bottomSlab, boolean isCore) {}

    private RoadBridgeBuilder() {}

    static int realizeAtomicBridgeSpan(ServerLevel level, RoadSegment segment, List<Waypoint> steps,
            int spanStart, int wStart, int wEnd, int spanEnd, RoadStyle baseStyle, Collection<Village> villages,
            Map<Long, ColumnInfo> colCache, Set<Long> coreStepCoords, Map<Long, Integer> newlyPlacedDryY,
            RoadConfig.Settings cfg) {
        Waypoint firstW = steps.get(wStart);
        Waypoint lastW = steps.get(wEnd);
        int waterStepCount = wEnd - wStart + 1;
        int physicalWidth = (int) Math.ceil(
                Math.hypot((double) lastW.x() - firstW.x(), (double) lastW.z() - firstW.z())) + 1;
        int spanWidth = Math.max(waterStepCount, physicalWidth);

        int maxDepth = 0;
        int sumWaterY = 0;
        int waterCount = 0;
        int alreadyBridgeCount = 0;
        boolean spanIsSwamp = false;
        boolean spanIsRiver = false;

        for (int idx = wStart; idx <= wEnd; idx++) {
            Waypoint pt = steps.get(idx);
            ColumnInfo info = RoadTerrainScanner.inspectColumn(level, colCache, pt.x(), pt.z(), baseStyle, villages);
            if (info == null || info.ocean() || info.lava())
                return 0;
            maxDepth = Math.max(maxDepth, info.waterDepth());
            if (info.alreadyBridge())
                alreadyBridgeCount++;
            int wy = info.waterY();
            if (wy != Integer.MIN_VALUE) {
                sumWaterY += wy;
                waterCount++;
                Holder<Biome> b = level.getBiome(new BlockPos(pt.x(), wy, pt.z()));
                if (RoadPlanner.isSwampBiome(b))
                    spanIsSwamp = true;
                if (b.is(BiomeTags.IS_RIVER))
                    spanIsRiver = true;
            }
        }
        if (waterCount == 0)
            return 0;
        int avgWaterY = Math.round((float) sumWaterY / waterCount);
        int deckBaseY = avgWaterY + 1;

        if (spanWidth > cfg.maxBridgeWidth()) {
            int placed = 0;
            for (int idx = spanStart; idx < wStart; idx++) {
                ColumnInfo ci = RoadTerrainScanner.inspectColumn(
                        level, colCache, steps.get(idx).x(), steps.get(idx).z(), baseStyle, villages);
                if (ci != null && !ci.water()) {
                    placed += RoadPlacer.realizeDryStep(level, segment, steps, idx, ci.groundY(), baseStyle, villages,
                            colCache, coreStepCoords, newlyPlacedDryY);
                    segment.setRealizedY(idx, ci.groundY());
                    segment.markStepRealized(idx);
                }
            }
            for (int idx = wEnd + 1; idx <= spanEnd; idx++) {
                ColumnInfo ci = RoadTerrainScanner.inspectColumn(
                        level, colCache, steps.get(idx).x(), steps.get(idx).z(), baseStyle, villages);
                if (ci != null && !ci.water()) {
                    placed += RoadPlacer.realizeDryStep(level, segment, steps, idx, ci.groundY(), baseStyle, villages,
                            colCache, coreStepCoords, newlyPlacedDryY);
                    segment.setRealizedY(idx, ci.groundY());
                    segment.markStepRealized(idx);
                }
            }
            return placed;
        }

        if (alreadyBridgeCount >= Math.max(1, (waterCount + 1) / 2)) {
            int placed = 0;
            for (int idx = spanStart; idx < wStart; idx++) {
                placed += realizeBankAbutmentStep(level, segment, steps, idx, wStart - idx, deckBaseY, baseStyle,
                        villages, colCache, coreStepCoords, newlyPlacedDryY);
            }
            for (int idx = wEnd + 1; idx <= spanEnd; idx++) {
                placed += realizeBankAbutmentStep(level, segment, steps, idx, idx - wEnd, deckBaseY, baseStyle,
                        villages, colCache, coreStepCoords, newlyPlacedDryY);
            }
            for (int idx = wStart; idx <= wEnd; idx++) {
                Waypoint pt = steps.get(idx);
                ColumnInfo ci = RoadTerrainScanner.inspectColumn(level, colCache, pt.x(), pt.z(), baseStyle, villages);
                if (ci != null) {
                    segment.setRealizedY(idx, ci.groundY());
                }
            }
            segment.markStepsRealized(spanStart, spanEnd);
            return placed;
        }

        if (alreadyBridgeCount == 0 && !isConstantStepDirection(steps, spanStart, spanEnd)) {
            Integer straightened = tryRealizeStraightenedLocalBridge(level, segment, steps, spanStart, spanEnd,
                    avgWaterY, deckBaseY, maxDepth, spanIsSwamp, spanIsRiver, baseStyle, villages, colCache,
                    coreStepCoords, newlyPlacedDryY, cfg);
            if (straightened != null) {
                segment.markStepsRealized(spanStart, spanEnd);
                return straightened;
            }
        }

        int placed = 0;
        for (int idx = spanStart; idx < wStart; idx++) {
            placed += realizeBankAbutmentStep(level, segment, steps, idx, wStart - idx, deckBaseY, baseStyle,
                    villages, colCache, coreStepCoords, newlyPlacedDryY);
        }
        for (int idx = wEnd + 1; idx <= spanEnd; idx++) {
            placed += realizeBankAbutmentStep(level, segment, steps, idx, idx - wEnd, deckBaseY, baseStyle,
                    villages, colCache, coreStepCoords, newlyPlacedDryY);
        }

        if (spanIsSwamp && maxDepth <= 2 && !spanIsRiver) {
            placed += realizeSwampCauseway(level, segment, steps, wStart, wEnd, avgWaterY, baseStyle, villages, colCache);
        } else if (spanWidth <= 5 || (maxDepth <= 1 && !spanIsRiver)) {
            placed += realizeStoneCauseway(level, segment, steps, wStart, wEnd, avgWaterY, baseStyle, villages, colCache);
        } else {
            placed += realizeArchedBridge(level, segment, steps, wStart, wEnd, avgWaterY, baseStyle, villages, colCache);
        }
        segment.markStepsRealized(spanStart, spanEnd);
        return placed;
    }

    private static boolean isConstantStepDirection(List<Waypoint> steps, int from, int to) {
        if (to - from < 2)
            return true;
        int dx0 = steps.get(from + 1).x() - steps.get(from).x();
        int dz0 = steps.get(from + 1).z() - steps.get(from).z();
        for (int i = from + 1; i < to; i++) {
            if (steps.get(i + 1).x() - steps.get(i).x() != dx0
                    || steps.get(i + 1).z() - steps.get(i).z() != dz0) {
                return false;
            }
        }
        return true;
    }

    private static Integer tryRealizeStraightenedLocalBridge(ServerLevel level, RoadSegment segment,
            List<Waypoint> steps, int spanStart, int spanEnd, int fallbackWaterY, int fallbackDeckY,
            int fallbackMaxDepth, boolean spanIsSwamp, boolean spanIsRiver, RoadStyle baseStyle,
            Collection<Village> villages, Map<Long, ColumnInfo> colCache, Set<Long> coreStepCoords,
            Map<Long, Integer> newlyPlacedDryY, RoadConfig.Settings cfg) {
        Waypoint pStart = steps.get(spanStart);
        Waypoint pEnd = steps.get(spanEnd);
        int rawDx = pEnd.x() - pStart.x();
        int rawDz = pEnd.z() - pStart.z();
        boolean xPrimary = Math.abs(rawDx) >= Math.abs(rawDz);
        boolean[] axes = (rawDx != 0 && rawDz != 0)
                ? new boolean[] { xPrimary, !xPrimary }
                : new boolean[] { xPrimary };

        for (boolean alongX : axes) {
            int a0 = alongX ? pStart.x() : pStart.z();
            int a1 = alongX ? pEnd.x() : pEnd.z();
            if (Math.abs(a1 - a0) < 3)
                continue;
            int latStart = alongX ? pStart.z() : pStart.x();
            int latEnd = alongX ? pEnd.z() : pEnd.x();
            for (boolean lockStartLat : new boolean[] { true, false }) {
                int lat = lockStartLat ? latStart : latEnd;
                Waypoint bridgeA = alongX ? new Waypoint(a0, lat) : new Waypoint(lat, a0);
                Waypoint bridgeB = alongX ? new Waypoint(a1, lat) : new Waypoint(lat, a1);
                List<Waypoint> straight = RoadPlanner.rasterize8Connected(List.of(bridgeA, bridgeB));
                List<Waypoint> dryJog = lockStartLat
                        ? RoadPlanner.rasterize8Connected(List.of(bridgeB, pEnd))
                        : RoadPlanner.rasterize8Connected(List.of(pStart, bridgeA));

                if (!areAllDryLoadedAndClear(level, dryJog, baseStyle, villages, colCache))
                    continue;
                int localWStart = -1;
                int localWEnd = -1;
                int maxDepth = fallbackMaxDepth;
                int sumWaterY = 0;
                int waterCount = 0;
                boolean ok = true;
                for (int k = 0; k < straight.size(); k++) {
                    Waypoint sw = straight.get(k);
                    if (!RoadPlacer.isStepNeighborhoodLoaded(level, sw.x(), sw.z())) {
                        ok = false;
                        break;
                    }
                    ColumnInfo ci = RoadTerrainScanner.inspectColumn(
                            level, colCache, sw.x(), sw.z(), baseStyle, villages);
                    if (ci == null || ci.ocean() || ci.lava()) {
                        ok = false;
                        break;
                    }
                    if (ci.water()) {
                        if (localWStart < 0)
                            localWStart = k;
                        localWEnd = k;
                        maxDepth = Math.max(maxDepth, ci.waterDepth());
                        if (ci.waterY() != Integer.MIN_VALUE) {
                            sumWaterY += ci.waterY();
                            waterCount++;
                        }
                    }
                }
                if (!ok)
                    continue;
                if (waterCount == 0) {
                    int placed = paveAuxiliaryDryWalk(level, segment, straight, baseStyle, villages, colCache,
                            coreStepCoords, newlyPlacedDryY);
                    placed += paveAuxiliaryDryWalk(level, segment, dryJog, baseStyle, villages, colCache,
                            coreStepCoords, newlyPlacedDryY);
                    fillMappedRealizedY(level, segment, steps, spanStart, spanEnd, fallbackDeckY - 1, baseStyle,
                            villages, colCache);
                    return placed;
                }
                if (localWStart < 1 || localWEnd >= straight.size() - 1)
                    continue;
                int spanW = localWEnd - localWStart + 1;
                if (spanW > cfg.maxBridgeWidth())
                    continue;

                int avgWY = Math.round((float) sumWaterY / waterCount);
                int deckY = avgWY + 1;
                RoadSegment localSeg = new RoadSegment(segment.id(), segment.kingdomId(), segment.villageA(),
                        segment.villageB(), segment.cultureId(), segment.villageTypeId(),
                        straight, straight.size(), straight.size(), segment.status(), 0L, 0L, 0L);
                Set<Long> localCore = new HashSet<>(coreStepCoords);
                for (Waypoint sw : straight)
                    localCore.add(RoadPlacer.pack(sw.x(), sw.z()));
                for (Waypoint jw : dryJog)
                    localCore.add(RoadPlacer.pack(jw.x(), jw.z()));

                int placed = 0;
                for (int idx = Math.max(0, localWStart - 2); idx < localWStart; idx++) {
                    placed += realizeBankAbutmentStep(level, localSeg, straight, idx, localWStart - idx, deckY,
                            baseStyle, villages, colCache, localCore, newlyPlacedDryY);
                }
                for (int idx = localWEnd + 1; idx <= Math.min(straight.size() - 1, localWEnd + 2); idx++) {
                    placed += realizeBankAbutmentStep(level, localSeg, straight, idx, idx - localWEnd, deckY,
                            baseStyle, villages, colCache, localCore, newlyPlacedDryY);
                }
                for (int idx = 0; idx < Math.max(0, localWStart - 2); idx++) {
                    ColumnInfo ci = RoadTerrainScanner.inspectColumn(
                            level, colCache, straight.get(idx).x(), straight.get(idx).z(), baseStyle, villages);
                    if (ci != null && !ci.water()) {
                        placed += RoadPlacer.realizeDryStep(level, localSeg, straight, idx, ci.groundY(), baseStyle,
                                villages, colCache, localCore, newlyPlacedDryY);
                    }
                }
                for (int idx = Math.min(straight.size() - 1, localWEnd + 2) + 1; idx < straight.size(); idx++) {
                    ColumnInfo ci = RoadTerrainScanner.inspectColumn(
                            level, colCache, straight.get(idx).x(), straight.get(idx).z(), baseStyle, villages);
                    if (ci != null && !ci.water()) {
                        placed += RoadPlacer.realizeDryStep(level, localSeg, straight, idx, ci.groundY(), baseStyle,
                                villages, colCache, localCore, newlyPlacedDryY);
                    }
                }

                if (spanIsSwamp && maxDepth <= 2 && !spanIsRiver) {
                    placed += realizeSwampCauseway(level, localSeg, straight, localWStart, localWEnd, avgWY,
                            baseStyle, villages, colCache);
                } else if (spanW <= 5 || (maxDepth <= 1 && !spanIsRiver)) {
                    placed += realizeStoneCauseway(level, localSeg, straight, localWStart, localWEnd, avgWY,
                            baseStyle, villages, colCache);
                } else {
                    placed += realizeArchedBridge(level, localSeg, straight, localWStart, localWEnd, avgWY,
                            baseStyle, villages, colCache);
                }

                placed += paveAuxiliaryDryWalk(level, segment, dryJog, baseStyle, villages, colCache,
                        localCore, newlyPlacedDryY);
                fillMappedRealizedY(level, segment, steps, spanStart, spanEnd, deckY, baseStyle, villages, colCache);
                return placed;
            }
        }
        return null;
    }

    private static boolean areAllDryLoadedAndClear(ServerLevel level, List<Waypoint> walk, RoadStyle baseStyle,
            Collection<Village> villages, Map<Long, ColumnInfo> colCache) {
        for (Waypoint w : walk) {
            if (!RoadPlacer.isStepNeighborhoodLoaded(level, w.x(), w.z()))
                return false;
            ColumnInfo ci = RoadTerrainScanner.inspectColumn(level, colCache, w.x(), w.z(), baseStyle, villages);
            if (ci == null || ci.ocean() || ci.lava() || ci.water() || ci.protectedCol())
                return false;
        }
        return true;
    }

    private static int paveAuxiliaryDryWalk(ServerLevel level, RoadSegment owner, List<Waypoint> walk,
            RoadStyle baseStyle, Collection<Village> villages, Map<Long, ColumnInfo> colCache,
            Set<Long> coreStepCoords, Map<Long, Integer> newlyPlacedDryY) {
        if (walk.size() <= 1)
            return 0;
        RoadSegment aux = new RoadSegment(owner.id(), owner.kingdomId(), owner.villageA(), owner.villageB(),
                owner.cultureId(), owner.villageTypeId(), walk, walk.size(), walk.size(), owner.status(), 0L, 0L, 0L);
        int placed = 0;
        List<Integer> dryIdxs = new ArrayList<>(walk.size());
        Set<Long> adoptedExistingCols = new HashSet<>();
        for (int i = 0; i < walk.size(); i++) {
            Waypoint w = walk.get(i);
            ColumnInfo ci = RoadTerrainScanner.inspectColumn(level, colCache, w.x(), w.z(), baseStyle, villages);
            if (ci == null || ci.water() || ci.ocean() || ci.lava())
                continue;
            int targetY = RoadPlacer.computeClampedDryStepY(
                    level, aux, walk, i, ci.groundY(), baseStyle, villages, colCache);
            placed += RoadPlacer.realizeDryStep(level, aux, walk, i, targetY, baseStyle, villages, colCache,
                    coreStepCoords, newlyPlacedDryY, adoptedExistingCols);
            aux.setRealizedY(i, targetY);
            if (!adoptedExistingCols.contains(RoadPlacer.pack(w.x(), w.z()))) {
                dryIdxs.add(i);
            }
        }
        if (!dryIdxs.isEmpty()) {
            RoadPlacer.placeAlongRoadTransitionSlabs(
                    level, aux, walk, dryIdxs, baseStyle, villages, adoptedExistingCols);
        }
        return placed;
    }

    private static void fillMappedRealizedY(ServerLevel level, RoadSegment segment, List<Waypoint> steps,
            int spanStart, int spanEnd, int bridgeDeckY, RoadStyle baseStyle, Collection<Village> villages,
            Map<Long, ColumnInfo> colCache) {
        for (int idx = spanStart; idx <= spanEnd; idx++) {
            Waypoint wp = steps.get(idx);
            ColumnInfo ci = RoadTerrainScanner.inspectColumn(level, colCache, wp.x(), wp.z(), baseStyle, villages);
            int y = (ci != null && !ci.water()) ? ci.groundY() : bridgeDeckY;
            segment.setRealizedY(idx, y);
        }
    }

    private static int realizeBankAbutmentStep(ServerLevel level, RoadSegment segment, List<Waypoint> steps,
            int idx, int distFromWater, int deckBaseY, RoadStyle baseStyle, Collection<Village> villages,
            Map<Long, ColumnInfo> colCache, Set<Long> coreStepCoords, Map<Long, Integer> newlyPlacedDryY) {
        Waypoint wp = steps.get(idx);
        ColumnInfo info = RoadTerrainScanner.inspectColumn(level, colCache, wp.x(), wp.z(), baseStyle, villages);
        if (info == null || info.ocean() || info.lava() || info.water())
            return 0;

        BlockState centerTop = level.getBlockState(new BlockPos(wp.x(), info.groundY(), wp.z()));
        boolean centerExistingRoad = RoadTerrainScanner.isExistingDryRoadState(centerTop, baseStyle)
                || RoadTerrainScanner.isBridgeDeckBlock(centerTop, baseStyle);
        Set<Long> preExistingCols = new HashSet<>();
        for (int dz = -1; dz <= 1; dz++) {
            for (int dx = -1; dx <= 1; dx++) {
                if (dx * dx + dz * dz > 2)
                    continue;
                int bx = wp.x() + dx;
                int bz = wp.z() + dz;
                ColumnInfo bInfo = RoadTerrainScanner.inspectColumn(level, colCache, bx, bz, baseStyle, villages);
                if (bInfo == null || bInfo.water() || bInfo.ocean() || bInfo.lava())
                    continue;
                BlockState bTop = level.getBlockState(new BlockPos(bx, bInfo.groundY(), bz));
                if (RoadTerrainScanner.isExistingDryRoadState(bTop, baseStyle)
                        || RoadTerrainScanner.isBridgeDeckBlock(bTop, baseStyle)) {
                    preExistingCols.add(RoadPlacer.pack(bx, bz));
                }
            }
        }
        int stepY = centerExistingRoad
                ? info.groundY()
                : Math.clamp(deckBaseY - 1, info.groundY() - 1, info.groundY() + 1);
        int placed = RoadPlacer.realizeDryStep(level, segment, steps, idx, stepY, baseStyle, villages, colCache,
                coreStepCoords, newlyPlacedDryY);
        segment.setRealizedY(idx, stepY);

        if (!centerExistingRoad && distFromWater == 1 && deckBaseY > stepY) {
            for (int dz = -1; dz <= 1; dz++) {
                for (int dx = -1; dx <= 1; dx++) {
                    if (dx * dx + dz * dz > 2)
                        continue;
                    int bx = wp.x() + dx;
                    int bz = wp.z() + dz;
                    if (preExistingCols.contains(RoadPlacer.pack(bx, bz)))
                        continue;
                    ColumnInfo bInfo = RoadTerrainScanner.inspectColumn(level, colCache, bx, bz, baseStyle, villages);
                    if (bInfo == null || bInfo.water() || bInfo.protectedCol())
                        continue;
                    BlockPos slabPos = new BlockPos(bx, stepY + 1, bz);
                    if (!RoadTerrainScanner.isProtected(level, slabPos, villages)) {
                        BlockState st = level.getBlockState(slabPos);
                        if (st.isAir() || RoadTerrainScanner.isClearableFoliage(st)) {
                            RoadStyle localStyle = RoadPlacer.styleForPos(level, slabPos, baseStyle);
                            BlockState bottomSlab = localStyle.slabBlock().defaultBlockState()
                                    .setValue(SlabBlock.TYPE, SlabType.BOTTOM);
                            level.setBlock(slabPos, bottomSlab, Block.UPDATE_CLIENTS);
                            placed++;
                        }
                    }
                }
            }
        }
        return placed;
    }

    private static int realizeSwampCauseway(ServerLevel level, RoadSegment segment, List<Waypoint> steps,
            int wStart, int wEnd, int fallbackWaterY, RoadStyle baseStyle, Collection<Village> villages,
            Map<Long, ColumnInfo> colCache) {
        Map<Long, BridgeCell> deckMap = new LinkedHashMap<>();
        int spanCount = wEnd - wStart + 1;

        for (int idx = wStart; idx <= wEnd; idx++) {
            Waypoint pt = steps.get(idx);
            ColumnInfo col = RoadTerrainScanner.inspectColumn(level, colCache, pt.x(), pt.z(), baseStyle, villages);
            int waterY = (col != null && col.waterY() != Integer.MIN_VALUE) ? col.waterY() : fallbackWaterY;
            int deckY = waterY + 1;
            segment.setRealizedY(idx, deckY);

            for (int dz = -1; dz <= 1; dz++) {
                for (int dx = -1; dx <= 1; dx++) {
                    if (dx * dx + dz * dz > 2)
                        continue;
                    int bx = pt.x() + dx;
                    int bz = pt.z() + dz;
                    long key = RoadPlacer.pack(bx, bz);
                    boolean core = (dx == 0 && dz == 0);
                    BridgeCell prevCell = deckMap.get(key);
                    if (prevCell == null || core || deckY > prevCell.y()) {
                        deckMap.put(key, new BridgeCell(bx, bz, deckY, false,
                                core || (prevCell != null && prevCell.isCore())));
                    }
                }
            }
        }

        int placed = 0;
        for (BridgeCell cell : deckMap.values()) {
            clearBridgeColumnAndCanopy(level, cell.x(), cell.z(), cell.y() - 1, cell.y(), villages);

            BlockPos deckPos = new BlockPos(cell.x(), cell.y(), cell.z());
            if (RoadTerrainScanner.isProtected(level, deckPos, villages)
                    || RoadTerrainScanner.isLavaOrHazard(level, deckPos)
                    || RoadTerrainScanner.hasExistingBridgeDeckInColumn(
                            level, cell.x(), cell.z(), cell.y() - 1, cell.y() + 5, baseStyle))
                continue;

            fillSwampCausewayFoundation(level, cell.x(), cell.z(), cell.y() - 1, villages);
            BlockState curDeck = level.getBlockState(deckPos);
            if (!RoadTerrainScanner.isExistingDryRoadState(curDeck, baseStyle)) {
                Block surface = cell.isCore()
                        ? ModBlocks.PATH_DIRT.get()
                        : pickSwampCausewayEdge(cell.x(), cell.z());
                level.setBlock(deckPos, surface.defaultBlockState(), Block.UPDATE_CLIENTS);
                placed++;
            }
        }

        for (int idx = wStart; idx <= wEnd; idx++) {
            int s = idx - wStart;
            Waypoint pt = steps.get(idx);
            double[] perp = perpVector(steps, idx);
            double edgeDist = (Math.abs(perp[0]) > 0.3 && Math.abs(perp[1]) > 0.3) ? 2.5 : 2.0;
            for (int side : new int[] { -1, 1 }) {
                int rx = (int) Math.round(pt.x() + perp[0] * side * edgeDist);
                int rz = (int) Math.round(pt.z() + perp[1] * side * edgeDist);
                long rKey = RoadPlacer.pack(rx, rz);
                if (deckMap.containsKey(rKey)
                        || RoadTerrainScanner.hasExistingBridgeDeckInColumn(
                                level, rx, rz, fallbackWaterY + 1, fallbackWaterY + 5, baseStyle))
                    continue;
                clearBridgeColumnAndCanopy(level, rx, rz, fallbackWaterY, fallbackWaterY + 1, villages);
                int deckY = fallbackWaterY + 1;
                BlockPos topPost = new BlockPos(rx, deckY + 1, rz);
                if (RoadTerrainScanner.isProtected(level, topPost, villages))
                    continue;
                if ((s % 3 == 0) || s == 0 || s == spanCount - 1) {
                    fillPilingColumn(level, rx, rz, deckY, Blocks.OAK_LOG, villages);
                    if (level.getBlockState(topPost).isAir()
                            || RoadTerrainScanner.isClearableFoliage(level.getBlockState(topPost))) {
                        level.setBlock(topPost, Blocks.OAK_FENCE.defaultBlockState(), Block.UPDATE_CLIENTS);
                    }
                }
            }
        }
        return placed;
    }

    private static int realizeStoneCauseway(ServerLevel level, RoadSegment segment, List<Waypoint> steps,
            int wStart, int wEnd, int fallbackWaterY, RoadStyle baseStyle, Collection<Village> villages,
            Map<Long, ColumnInfo> colCache) {
        Map<Long, BridgeCell> deckMap = new LinkedHashMap<>();
        int spanCount = wEnd - wStart + 1;

        for (int idx = wStart; idx <= wEnd; idx++) {
            Waypoint pt = steps.get(idx);
            ColumnInfo col = RoadTerrainScanner.inspectColumn(level, colCache, pt.x(), pt.z(), baseStyle, villages);
            if (col == null || col.ocean() || col.lava())
                continue;
            int waterY = col.waterY() != Integer.MIN_VALUE ? col.waterY() : fallbackWaterY;
            int deckY = waterY + 1;
            segment.setRealizedY(idx, deckY);

            for (int dz = -1; dz <= 1; dz++) {
                for (int dx = -1; dx <= 1; dx++) {
                    if (dx * dx + dz * dz > 2)
                        continue;
                    int bx = pt.x() + dx;
                    int bz = pt.z() + dz;
                    long key = RoadPlacer.pack(bx, bz);
                    boolean core = (dx == 0 && dz == 0);
                    BridgeCell prevCell = deckMap.get(key);
                    if (prevCell == null || core || deckY > prevCell.y()) {
                        deckMap.put(key, new BridgeCell(bx, bz, deckY, false,
                                core || (prevCell != null && prevCell.isCore())));
                    }
                }
            }
        }

        int placed = 0;
        for (BridgeCell cell : deckMap.values()) {
            clearBridgeColumnAndCanopy(level, cell.x(), cell.z(), cell.y() - 1, cell.y(), villages);

            BlockPos deckPos = new BlockPos(cell.x(), cell.y(), cell.z());
            if (RoadTerrainScanner.isProtected(level, deckPos, villages)
                    || RoadTerrainScanner.isLavaOrHazard(level, deckPos)
                    || RoadTerrainScanner.hasExistingBridgeDeckInColumn(
                            level, cell.x(), cell.z(), cell.y() - 1, cell.y() + 5, baseStyle))
                continue;

            fillCausewayFoundation(level, cell.x(), cell.z(), cell.y() - 1, !cell.isCore(), villages);
            if (!level.getBlockState(deckPos).is(baseStyle.bridgeDeck())) {
                level.setBlock(deckPos, baseStyle.bridgeDeck().defaultBlockState(), Block.UPDATE_CLIENTS);
                placed++;
            }
        }

        for (int idx = wStart; idx <= wEnd; idx++) {
            int s = idx - wStart;
            boolean pilingStep = (s % 2 == 0) || s == 0 || s == spanCount - 1;
            if (!pilingStep)
                continue;
            Waypoint pt = steps.get(idx);
            double[] perp = perpVector(steps, idx);
            double edgeDist = (Math.abs(perp[0]) > 0.3 && Math.abs(perp[1]) > 0.3) ? 2.5 : 2.0;
            int deckY = fallbackWaterY + 1;
            for (int side : new int[] { -1, 1 }) {
                int bx = (int) Math.round(pt.x() + perp[0] * side * edgeDist);
                int bz = (int) Math.round(pt.z() + perp[1] * side * edgeDist);
                if (deckMap.containsKey(RoadPlacer.pack(bx, bz))
                        || RoadTerrainScanner.hasExistingBridgeDeckInColumn(
                                level, bx, bz, fallbackWaterY + 1, fallbackWaterY + 5, baseStyle))
                    continue;
                clearBridgeColumnAndCanopy(level, bx, bz, fallbackWaterY, deckY, villages);
                BlockPos topPost = new BlockPos(bx, deckY + 1, bz);
                if (RoadTerrainScanner.isProtected(level, topPost, villages))
                    continue;
                fillPilingColumn(level, bx, bz, deckY, Blocks.OAK_LOG, villages);
                if (level.getBlockState(topPost).isAir()
                        || RoadTerrainScanner.isClearableFoliage(level.getBlockState(topPost))) {
                    level.setBlock(topPost, Blocks.OAK_FENCE.defaultBlockState(), Block.UPDATE_CLIENTS);
                }
            }
        }
        return placed;
    }

    private static int realizeArchedBridge(ServerLevel level, RoadSegment segment, List<Waypoint> steps,
            int wStart, int wEnd, int waterY, RoadStyle baseStyle, Collection<Village> villages,
            Map<Long, ColumnInfo> colCache) {
        int spanCount = wEnd - wStart + 1;
        int deckBaseY = waterY + 1;
        int archBays = spanCount > 24 ? Math.max(2, (int) Math.round(spanCount / 20.0)) : 1;
        double peakHalfBlocks = spanCount >= 12 ? 4.0 : 3.0;

        Map<Long, BridgeCell> deckMap = new LinkedHashMap<>();
        int[] stepBlockY = new int[spanCount];

        for (int idx = wStart; idx <= wEnd; idx++) {
            int s = idx - wStart;
            Waypoint pt = steps.get(idx);
            double bayProgress = ((s + 0.5) * archBays) / spanCount;
            double localT = bayProgress - Math.floor(bayProgress);
            int halfOffset = (int) Math.round(Math.sin(Math.PI * localT) * peakHalfBlocks);
            int blockY = deckBaseY + ((halfOffset + 1) / 2);
            boolean useBottomSlab = (halfOffset % 2) == 1;
            stepBlockY[s] = blockY;
            segment.setRealizedY(idx, blockY);

            for (int dz = -1; dz <= 1; dz++) {
                for (int dx = -1; dx <= 1; dx++) {
                    if (dx * dx + dz * dz > 2)
                        continue;
                    int bx = pt.x() + dx;
                    int bz = pt.z() + dz;
                    long key = RoadPlacer.pack(bx, bz);
                    boolean core = (dx == 0 && dz == 0);
                    BridgeCell prev = deckMap.get(key);
                    if (prev == null || blockY > prev.y()
                            || (blockY == prev.y() && prev.bottomSlab() && !useBottomSlab)) {
                        deckMap.put(key, new BridgeCell(bx, bz, blockY, useBottomSlab,
                                core || (prev != null && prev.isCore())));
                    }
                }
            }
        }

        int placed = 0;
        for (BridgeCell cell : deckMap.values()) {
            clearBridgeColumnAndCanopy(level, cell.x(), cell.z(), waterY + 1, cell.y(), villages);

            BlockPos deckPos = new BlockPos(cell.x(), cell.y(), cell.z());
            if (RoadTerrainScanner.isProtected(level, deckPos, villages)
                    || RoadTerrainScanner.isLavaOrHazard(level, deckPos))
                continue;

            for (int ay = waterY + 1; ay < cell.y(); ay++) {
                BlockPos under = new BlockPos(cell.x(), ay, cell.z());
                if (!RoadTerrainScanner.isProtected(level, under, villages)) {
                    BlockState ust = level.getBlockState(under);
                    if (!ust.isAir() && !RoadTerrainScanner.isBridgeDeckBlock(ust, baseStyle)) {
                        level.setBlock(under, Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS);
                    }
                }
            }
            int deckMaxY = Math.max(cell.y() + 2, waterY + 5);
            if (!RoadTerrainScanner.hasExistingBridgeDeckInColumn(level, cell.x(), cell.z(), waterY + 1, deckMaxY, baseStyle)) {
                BlockState deckState = cell.bottomSlab()
                        ? baseStyle.bridgeSlab().defaultBlockState().setValue(SlabBlock.TYPE, SlabType.BOTTOM)
                        : baseStyle.bridgeDeck().defaultBlockState();
                level.setBlock(deckPos, deckState, Block.UPDATE_CLIENTS);
                placed++;
            }
        }

        Set<Long> visitedRims = new HashSet<>();
        for (int idx = wStart; idx <= wEnd; idx++) {
            int s = idx - wStart;
            Waypoint pt = steps.get(idx);
            int blockY = stepBlockY[s];
            double[] perp = perpVector(steps, idx);
            double edgeDist = (Math.abs(perp[0]) > 0.3 && Math.abs(perp[1]) > 0.3) ? 2.5 : 2.0;

            boolean isEntrance = (s == 0 || s == spanCount - 1);
            boolean isBayJunction = archBays > 1 && s > 0 && s < spanCount - 1
                    && (int) ((s * archBays) / spanCount) != (int) (((s - 1) * archBays) / spanCount);
            boolean isPier = !isEntrance && (isBayJunction || (s % 4 == 0));
            for (int side : new int[] { -1, 1 }) {
                int rx = (int) Math.round(pt.x() + perp[0] * side * edgeDist);
                int rz = (int) Math.round(pt.z() + perp[1] * side * edgeDist);
                long rimKey = RoadPlacer.pack(rx, rz);
                if (deckMap.containsKey(rimKey) || !visitedRims.add(rimKey))
                    continue;
                if (RoadTerrainScanner.hasExistingBridgeDeckInColumn(
                        level, rx, rz, waterY + 1, Math.max(blockY + 2, waterY + 5), baseStyle))
                    continue;
                clearBridgeColumnAndCanopy(level, rx, rz, waterY + 1, blockY, villages);

                BlockPos rimBase = new BlockPos(rx, blockY, rz);
                if (RoadTerrainScanner.isProtected(level, rimBase, villages))
                    continue;

                if (isPier || isEntrance) {
                    fillPilingColumn(level, rx, rz, blockY, Blocks.STONE_BRICKS, villages);
                } else {
                    level.setBlock(rimBase, baseStyle.bridgeDeck().defaultBlockState(), Block.UPDATE_CLIENTS);
                }

                BlockPos rail1 = rimBase.above();
                if (!RoadTerrainScanner.isProtected(level, rail1, villages)) {
                    if (isEntrance || isBayJunction) {
                        level.setBlock(rail1, Blocks.COBBLESTONE_WALL.defaultBlockState(), Block.UPDATE_CLIENTS);
                        BlockPos rail2 = rimBase.above(2);
                        BlockPos lanternPos = rimBase.above(3);
                        if (!RoadTerrainScanner.isProtected(level, rail2, villages)
                                && !RoadTerrainScanner.isProtected(level, lanternPos, villages)) {
                            level.setBlock(rail2, Blocks.OAK_FENCE.defaultBlockState(), Block.UPDATE_CLIENTS);
                            level.setBlock(lanternPos, Blocks.LANTERN.defaultBlockState(), Block.UPDATE_CLIENTS);
                        }
                    } else {
                        Block railBlock = isPier ? Blocks.COBBLESTONE_WALL : Blocks.OAK_FENCE;
                        level.setBlock(rail1, railBlock.defaultBlockState(), Block.UPDATE_CLIENTS);
                    }
                }
            }
        }
        return placed;
    }

    private static double[] perpVector(List<Waypoint> steps, int idx) {
        Waypoint prev = idx > 0 ? steps.get(idx - 1) : steps.get(idx);
        Waypoint next = idx + 1 < steps.size() ? steps.get(idx + 1) : steps.get(idx);
        double dx = next.x() - prev.x();
        double dz = next.z() - prev.z();
        double len = Math.hypot(dx, dz);
        return len > 1e-6 ? new double[] { -dz / len, dx / len } : new double[] { 0.0, 1.0 };
    }

    private static Block pickSwampCausewayEdge(int x, int z) {
        double r = RoadPlacer.coordHash01(x, z);
        if (r < 0.35)
            return Blocks.DIRT_PATH;
        if (r < 0.65)
            return Blocks.GRAVEL;
        if (r < 0.85)
            return Blocks.MOSSY_COBBLESTONE;
        return ModBlocks.PATH_DIRT.get();
    }

    private static void fillSwampCausewayFoundation(
            ServerLevel level, int x, int z, int topFillY, Collection<Village> villages) {
        int minY = Math.max(level.getMinBuildHeight() + 1, topFillY - 24);
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos(x, topFillY, z);
        for (int y = topFillY; y >= minY; y--) {
            cursor.setY(y);
            BlockState st = level.getBlockState(cursor);
            if (!RoadTerrainScanner.isWaterOrAquaticFluid(level, cursor) && !st.isAir() && !st.canBeReplaced()
                    && !RoadTerrainScanner.isAquaticPlant(st))
                break;
            if (RoadTerrainScanner.isProtected(level, cursor, villages))
                break;
            Block fill = (y == topFillY) ? Blocks.DIRT : Blocks.COBBLESTONE;
            level.setBlock(cursor, fill.defaultBlockState(), Block.UPDATE_CLIENTS);
        }
    }

    private static void fillCausewayFoundation(
            ServerLevel level, int x, int z, int topFillY, boolean shoulder, Collection<Village> villages) {
        int minY = Math.max(level.getMinBuildHeight() + 1, topFillY - 24);
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos(x, topFillY, z);
        for (int y = topFillY; y >= minY; y--) {
            cursor.setY(y);
            BlockState st = level.getBlockState(cursor);
            if (!RoadTerrainScanner.isWaterOrAquaticFluid(level, cursor) && !st.isAir() && !st.canBeReplaced()
                    && !RoadTerrainScanner.isAquaticPlant(st))
                break;
            if (RoadTerrainScanner.isProtected(level, cursor, villages))
                break;
            boolean gravelAccent = shoulder && y == topFillY && RoadPlacer.coordHash01(x, z) < 0.3;
            Block fill = gravelAccent ? Blocks.GRAVEL : Blocks.COBBLESTONE;
            level.setBlock(cursor, fill.defaultBlockState(), Block.UPDATE_CLIENTS);
        }
    }

    private static void fillPilingColumn(
            ServerLevel level, int x, int z, int topY, Block supportBlock, Collection<Village> villages) {
        int minY = Math.max(level.getMinBuildHeight() + 1, topY - 48);
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos(x, topY, z);
        for (int y = topY; y >= minY; y--) {
            cursor.setY(y);
            BlockState st = level.getBlockState(cursor);
            boolean waterOrPlant = RoadTerrainScanner.isWaterOrAquaticFluid(level, cursor)
                    || RoadTerrainScanner.isAquaticPlant(st);
            if (!waterOrPlant && !st.isAir() && !st.canBeReplaced() && !st.is(supportBlock))
                break;
            if (RoadTerrainScanner.isProtected(level, cursor, villages))
                break;
            Block fill = waterOrPlant ? Blocks.COBBLESTONE : supportBlock;
            level.setBlock(cursor, fill.defaultBlockState(), Block.UPDATE_CLIENTS);
        }
    }

    private static void clearBridgeColumnAndCanopy(
            ServerLevel level, int x, int z, int minClearY, int deckY, Collection<Village> villages) {
        if (!level.hasChunk(SectionPos.blockToSectionCoord(x), SectionPos.blockToSectionCoord(z)))
            return;
        for (int y = Math.min(minClearY, deckY); y <= deckY + RoadTerrainScanner.HEADROOM_HEIGHT; y++) {
            BlockPos pos = new BlockPos(x, y, z);
            if (RoadTerrainScanner.isProtected(level, pos, villages))
                continue;
            BlockState st = level.getBlockState(pos);
            if (st.isAir())
                continue;
            if (st.is(Blocks.LILY_PAD)) {
                level.setBlock(pos, Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS);
                continue;
            }
            if (RoadTerrainScanner.isWaterOrAquaticFluid(level, pos))
                continue;
            if (RoadTerrainScanner.isNaturalLog(level, pos, villages)) {
                RoadTerrainScanner.fellNaturalTree(level, pos, villages);
            } else if (RoadTerrainScanner.isClearableFoliage(st)) {
                level.setBlock(pos, Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS);
            }
        }
        RoadTerrainScanner.clearShoulderTrees(level, x, z, deckY, villages);
    }
}
