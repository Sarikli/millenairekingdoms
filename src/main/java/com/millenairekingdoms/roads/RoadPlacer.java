package com.millenairekingdoms.roads;

import com.millenairekingdoms.roads.RoadSavedData.RoadSegment;
import com.millenairekingdoms.roads.RoadSavedData.Waypoint;
import com.millenairekingdoms.roads.RoadTerrainScanner.ColumnInfo;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.SectionPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.SlabType;
import org.millenaire.block.ModBlocks;
import org.millenaire.culture.ModCultures;
import org.millenaire.culture.VillageType;
import org.millenaire.village.Village;
import org.millenaire.village.VillageSavedData;
import org.millenaire.village.path.PathMaterials;
import org.millenaire.village.path.PathMaterials.MaterialPair;

/**
 * Per-step, chunk-safe physical realizer for Royal Roads. Coordinates dry-land grading, transition slabs, and
 * milestones, delegating column/tree/protection checks to {@link RoadTerrainScanner} and atomic bridge/causeway
 * spans to {@link RoadBridgeBuilder}. Never force-loads or generates unloaded chunks.
 */
public final class RoadPlacer {
    private static final int MILESTONE_INTERVAL = 90;
    private static final int MAX_BACKFILL_DEPTH = 16;
    private static final int VILLAGE_PROTECTION_RADIUS = 192;

    public record RoadStyle(Block fullBlock, SlabBlock slabBlock, Block bridgeDeck, SlabBlock bridgeSlab) {}

    private RoadPlacer() {}

    /** Resolves the Millenaire cultural road blocks for a segment's source culture/village type. */
    public static RoadStyle styleFor(RoadSegment segment) {
        MaterialPair chosen = null;
        ResourceLocation typeId = parseLocation(segment.villageTypeId());
        if (typeId != null) {
            VillageType vt = ModCultures.getVillageType(typeId);
            if (vt != null && vt.pathMaterials() != null && !vt.pathMaterials().isEmpty()) {
                List<String> mats = vt.pathMaterials();
                String key = mats.get(mats.size() - 1);
                chosen = PathMaterials.resolve(key);
                if (chosen == null && mats.size() > 1)
                    chosen = PathMaterials.resolve(mats.get(0));
            }
        }
        if (chosen == null)
            chosen = PathMaterials.resolve("pathgravel");
        Block full = chosen != null && chosen.fullBlock() != null ? chosen.fullBlock() : ModBlocks.PATH_GRAVEL.get();
        SlabBlock slab = chosen != null && chosen.slabBlock() != null ? chosen.slabBlock() : ModBlocks.PATH_GRAVEL_SLAB.get();
        return new RoadStyle(full, slab, Blocks.OAK_PLANKS, (SlabBlock) Blocks.OAK_SLAB);
    }

    /** Resolves per-coordinate biome-adaptive road materials (snow paths only stay snow in cold snow biomes). */
    public static RoadStyle styleForPos(ServerLevel level, BlockPos pos, RoadStyle baseStyle) {
        if (baseStyle.fullBlock() != ModBlocks.PATH_SNOW.get()
                && baseStyle.slabBlock() != ModBlocks.PATH_SNOW_SLAB.get()) {
            return baseStyle;
        }
        Holder<Biome> biomeHolder = level.getBiome(pos);
        Biome biome = biomeHolder.value();
        if (biome.coldEnoughToSnow(pos) || biome.getBaseTemperature() < 0.15f) {
            return baseStyle;
        }
        if (RoadPlanner.isSwampBiome(biomeHolder)) {
            return new RoadStyle(
                    ModBlocks.PATH_DIRT.get(), ModBlocks.PATH_DIRT_SLAB.get(),
                    baseStyle.bridgeDeck(), baseStyle.bridgeSlab());
        }
        return new RoadStyle(
                ModBlocks.PATH_GRAVEL.get(), ModBlocks.PATH_GRAVEL_SLAB.get(),
                baseStyle.bridgeDeck(), baseStyle.bridgeSlab());
    }

    /** Dual-trigger entry point: realizes all currently loaded, unrealized steps across every road segment. */
    public static int realizeAvailableSteps(ServerLevel level, RoadSavedData roadData) {
        if (level == null || roadData == null)
            return 0;
        int totalPlaced = 0;
        boolean dirty = false;
        for (RoadSegment seg : roadData.allSegments()) {
            if (seg.status() == RoadSavedData.Status.CANCELLED && seg.completedBlocks() <= 0
                    && seg.constructedStepIndex() <= 0) {
                continue;
            }
            if (isFullyRealized(seg))
                continue;
            int beforeCard = seg.realizedSteps().cardinality();
            int placed = realizeAvailableSteps(level, seg);
            totalPlaced += placed;
            if (placed > 0 || seg.realizedSteps().cardinality() != beforeCard) {
                dirty = true;
            }
        }
        if (dirty) {
            roadData.setDirty();
        }
        return totalPlaced;
    }

    /** Realizes all currently loaded, unrealized steps {@code 0 .. constructedStepIndex} for {@code segment}. */
    public static int realizeAvailableSteps(ServerLevel level, RoadSegment segment) {
        List<Waypoint> steps = segment.steps();
        if (steps.isEmpty())
            return 0;
        int maxStep = Math.min(steps.size() - 1, segment.constructedStepIndex());
        if (maxStep < 0)
            return 0;

        if (isFullyRealized(segment))
            return 0;

        RoadStyle baseStyle = styleFor(segment);
        RoadConfig.Settings cfg = RoadConfig.current();
        Collection<Village> villages = villagesNear(level, steps);
        Map<Long, ColumnInfo> colCache = new HashMap<>();
        List<Integer> newlyDrySteps = new ArrayList<>();

        Set<Long> coreStepCoords = new HashSet<>(steps.size() * 2);
        for (Waypoint w : steps) {
            coreStepCoords.add(pack(w.x(), w.z()));
        }

        Map<Long, Integer> newlyPlacedDryY = new LinkedHashMap<>();
        Set<Long> adoptedExistingCols = new HashSet<>();
        int placed = 0;
        int i = 0;

        while (i <= maxStep) {
            if (segment.isStepRealized(i)) {
                i++;
                continue;
            }
            Waypoint wp = steps.get(i);
            if (!isStepNeighborhoodLoaded(level, wp.x(), wp.z())) {
                i++;
                continue;
            }

            int waterTriggerIdx = -1;
            int lookLimit = Math.min(steps.size() - 1, i + 2);
            for (int k = i; k <= lookLimit; k++) {
                Waypoint kw = steps.get(k);
                ColumnInfo kInfo = RoadTerrainScanner.inspectColumn(
                        level, colCache, kw.x(), kw.z(), baseStyle, villages);
                if (kInfo != null && !kInfo.ocean() && !kInfo.lava() && kInfo.water()) {
                    waterTriggerIdx = k;
                    break;
                }
            }

            if (waterTriggerIdx >= 0) {
                int wStart = waterTriggerIdx;
                while (wStart > 0) {
                    Waypoint prevW = steps.get(wStart - 1);
                    ColumnInfo prevInfo = RoadTerrainScanner.inspectColumn(
                            level, colCache, prevW.x(), prevW.z(), baseStyle, villages);
                    if (prevInfo != null && !prevInfo.ocean() && !prevInfo.lava() && prevInfo.water()) {
                        wStart--;
                    } else {
                        break;
                    }
                }

                int wEnd = wStart;
                boolean waterFullyLoaded = true;
                while (wEnd + 1 < steps.size()) {
                    Waypoint nextW = steps.get(wEnd + 1);
                    if (!isStepNeighborhoodLoaded(level, nextW.x(), nextW.z())) {
                        waterFullyLoaded = false;
                        break;
                    }
                    ColumnInfo nextInfo = RoadTerrainScanner.inspectColumn(
                            level, colCache, nextW.x(), nextW.z(), baseStyle, villages);
                    if (nextInfo == null) {
                        waterFullyLoaded = false;
                        break;
                    }
                    if (!nextInfo.ocean() && !nextInfo.lava() && nextInfo.water()) {
                        wEnd++;
                    } else {
                        break;
                    }
                }

                int spanStart = Math.max(0, wStart - 2);
                int spanEnd = Math.min(steps.size() - 1, wEnd + 2);

                if (waterFullyLoaded) {
                    for (int s = spanStart; s <= spanEnd; s++) {
                        Waypoint sw = steps.get(s);
                        if (!isStepNeighborhoodLoaded(level, sw.x(), sw.z())) {
                            waterFullyLoaded = false;
                            break;
                        }
                    }
                }

                if (!waterFullyLoaded) {
                    i = Math.max(i + 1, spanEnd + 1);
                    continue;
                }

                placed += RoadBridgeBuilder.realizeAtomicBridgeSpan(level, segment, steps, spanStart, wStart, wEnd,
                        spanEnd, baseStyle, villages, colCache, coreStepCoords, newlyPlacedDryY, cfg);
                for (int s = spanStart; s <= spanEnd; s++) {
                    if (!segment.isStepRealized(s))
                        continue;
                    Waypoint sw = steps.get(s);
                    segment.markChunkRealized(
                            ChunkPos.asLong(SectionPos.blockToSectionCoord(sw.x()),
                                    SectionPos.blockToSectionCoord(sw.z())),
                            segment.completedBlocks());
                }
                i = spanEnd + 1;
                continue;
            }

            ColumnInfo centerInfo = RoadTerrainScanner.inspectColumn(
                    level, colCache, wp.x(), wp.z(), baseStyle, villages);
            if (centerInfo == null) {
                i++;
                continue;
            }
            if (centerInfo.ocean() || centerInfo.lava()) {
                segment.markStepRealized(i);
                i++;
                continue;
            }

            int rawY = centerInfo.groundY();
            if (centerInfo.protectedCol() && i > 0) {
                int prevRealized = segment.getRealizedY(i - 1);
                if (prevRealized != Integer.MIN_VALUE)
                    rawY = prevRealized;
            }
            int targetY = computeClampedDryStepY(level, segment, steps, i, rawY, baseStyle, villages, colCache);
            placed += realizeDryStep(level, segment, steps, i, targetY, baseStyle, villages, colCache,
                    coreStepCoords, newlyPlacedDryY, adoptedExistingCols);
            segment.setRealizedY(i, targetY);
            segment.markStepRealized(i);
            segment.markChunkRealized(
                    ChunkPos.asLong(SectionPos.blockToSectionCoord(wp.x()), SectionPos.blockToSectionCoord(wp.z())),
                    segment.completedBlocks());
            if (!adoptedExistingCols.contains(pack(wp.x(), wp.z()))) {
                newlyDrySteps.add(i);
            }
            i++;
        }

        if (!newlyDrySteps.isEmpty()) {
            placeAlongRoadTransitionSlabs(
                    level, segment, steps, newlyDrySteps, baseStyle, villages, adoptedExistingCols);
        }
        return placed;
    }

    static boolean isFullyRealized(RoadSegment segment) {
        int size = segment.steps().size();
        if (size == 0)
            return true;
        int maxStep = Math.min(size - 1, segment.constructedStepIndex());
        return segment.realizedSteps().nextClearBit(0) > maxStep;
    }

    private static Collection<Village> villagesNear(ServerLevel level, List<Waypoint> steps) {
        int minX = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE;
        int minZ = Integer.MAX_VALUE;
        int maxZ = Integer.MIN_VALUE;
        for (Waypoint w : steps) {
            minX = Math.min(minX, w.x());
            maxX = Math.max(maxX, w.x());
            minZ = Math.min(minZ, w.z());
            maxZ = Math.max(maxZ, w.z());
        }
        int pad = VILLAGE_PROTECTION_RADIUS;
        List<Village> out = new ArrayList<>();
        for (Village v : VillageSavedData.get(level).getVillageManager().getAllVillages()) {
            BlockPos c = v.getCenter();
            if (c == null)
                continue;
            if (c.getX() >= minX - pad && c.getX() <= maxX + pad && c.getZ() >= minZ - pad && c.getZ() <= maxZ + pad)
                out.add(v);
        }
        return out;
    }

    public static boolean isStepNeighborhoodLoaded(ServerLevel level, int x, int z) {
        int minCx = SectionPos.blockToSectionCoord(x - 2);
        int maxCx = SectionPos.blockToSectionCoord(x + 2);
        int minCz = SectionPos.blockToSectionCoord(z - 2);
        int maxCz = SectionPos.blockToSectionCoord(z + 2);
        for (int cx = minCx; cx <= maxCx; cx++) {
            for (int cz = minCz; cz <= maxCz; cz++) {
                if (!level.hasChunk(cx, cz))
                    return false;
            }
        }
        return true;
    }

    public static int realizeInLoadedChunk(ServerLevel level, RoadSegment segment, ChunkPos chunkPos) {
        if (!level.hasChunk(chunkPos.x, chunkPos.z))
            return 0;
        int placed = realizeAvailableSteps(level, segment);
        if (segment.completedBlocks() > 0) {
            segment.markChunkRealized(chunkPos.toLong(), segment.completedBlocks());
        }
        return placed;
    }

    public static void realizeLoadedAlong(ServerLevel level, RoadSegment segment, int fromBlock, int toBlock) {
        realizeAvailableSteps(level, segment);
    }

    static int computeClampedDryStepY(ServerLevel level, RoadSegment segment, List<Waypoint> steps,
            int i, int rawY, RoadStyle baseStyle, Collection<Village> villages, Map<Long, ColumnInfo> colCache) {
        Waypoint curW = steps.get(i);
        ColumnInfo curInfo = RoadTerrainScanner.inspectColumn(
                level, colCache, curW.x(), curW.z(), baseStyle, villages);
        if (curInfo != null && !curInfo.ocean() && !curInfo.lava() && !curInfo.water()) {
            BlockState curTop = level.getBlockState(new BlockPos(curW.x(), curInfo.groundY(), curW.z()));
            if (RoadTerrainScanner.isExistingDryRoadState(curTop, baseStyle)
                    || RoadTerrainScanner.isBridgeDeckBlock(curTop, baseStyle)) {
                return curInfo.groundY();
            }
        }

        int targetY = rawY;
        int lookMax = Math.min(steps.size() - 1, i + 12);
        for (int k = i + 1; k <= lookMax; k++) {
            int dist = k - i;
            int ky = segment.getRealizedY(k);
            if (ky == Integer.MIN_VALUE) {
                Waypoint kw = steps.get(k);
                ColumnInfo kc = RoadTerrainScanner.inspectColumn(
                        level, colCache, kw.x(), kw.z(), baseStyle, villages);
                if (kc == null || kc.ocean() || kc.lava())
                    break;
                if (kc.protectedCol())
                    continue;
                ky = kc.water() ? kc.waterY() + 1 : kc.groundY();
            }
            targetY = Math.clamp(targetY, ky - dist, ky + dist);
        }

        if (i > 0) {
            int prevY = segment.getRealizedY(i - 1);
            if (prevY == Integer.MIN_VALUE && segment.isStepRealized(i - 1)) {
                Waypoint pw = steps.get(i - 1);
                ColumnInfo pc = RoadTerrainScanner.inspectColumn(
                        level, colCache, pw.x(), pw.z(), baseStyle, villages);
                if (pc != null) {
                    prevY = pc.water() ? pc.waterY() + 1 : pc.groundY();
                }
            }
            if (prevY != Integer.MIN_VALUE) {
                targetY = Math.clamp(targetY, prevY - 1, prevY + 1);
            }
        }
        return targetY;
    }

    static int realizeDryStep(ServerLevel level, RoadSegment segment, List<Waypoint> steps,
            int i, int centerY, RoadStyle baseStyle, Collection<Village> villages, Map<Long, ColumnInfo> colCache,
            Set<Long> coreStepCoords, Map<Long, Integer> newlyPlacedDryY) {
        return realizeDryStep(level, segment, steps, i, centerY, baseStyle, villages, colCache,
                coreStepCoords, newlyPlacedDryY, null);
    }

    static int realizeDryStep(ServerLevel level, RoadSegment segment, List<Waypoint> steps,
            int i, int centerY, RoadStyle baseStyle, Collection<Village> villages, Map<Long, ColumnInfo> colCache,
            Set<Long> coreStepCoords, Map<Long, Integer> newlyPlacedDryY, Set<Long> adoptedExistingCols) {
        Waypoint p = steps.get(i);
        Waypoint prev = i > 0 ? steps.get(i - 1) : p;
        Waypoint next = i + 1 < steps.size() ? steps.get(i + 1) : p;
        double dxForward = next.x() - prev.x();
        double dzForward = next.z() - prev.z();
        double len = Math.hypot(dxForward, dzForward);
        double px = len > 1e-6 ? -dzForward / len : 0.0;
        double pz = len > 1e-6 ? dxForward / len : 1.0;

        int placed = 0;
        for (int brushDz = -1; brushDz <= 1; brushDz++) {
            for (int brushDx = -1; brushDx <= 1; brushDx++) {
                if (brushDx * brushDx + brushDz * brushDz > 2)
                    continue;
                int bx = p.x() + brushDx;
                int bz = p.z() + brushDz;
                long colKey = pack(bx, bz);
                boolean isCenter = (brushDx == 0 && brushDz == 0);
                if (!isCenter && coreStepCoords.contains(colKey))
                    continue;
                ColumnInfo colInfo = RoadTerrainScanner.inspectColumn(
                        level, colCache, bx, bz, baseStyle, villages);
                if (colInfo == null || colInfo.ocean() || colInfo.lava() || colInfo.water())
                    continue;
                if (!isCenter && newlyPlacedDryY.containsKey(colKey))
                    continue;

                int placedY = placeDryColumn(
                        level, bx, bz, baseStyle, villages, colCache, centerY, !isCenter, adoptedExistingCols);
                if (placedY != Integer.MIN_VALUE) {
                    placed++;
                    newlyPlacedDryY.put(colKey, placedY);
                }
            }
        }

        for (int sl = -2; sl <= 2; sl += 4) {
            int sx = (int) Math.round(p.x() + px * sl);
            int sz = (int) Math.round(p.z() + pz * sl);
            RoadTerrainScanner.clearShoulderTrees(level, sx, sz, centerY, villages);
            shaveSideSlopeOverhang(level, sx, sz, centerY, baseStyle, villages);
        }

        if (i >= 40 && i % MILESTONE_INTERVAL == 0) {
            if (placeMilestoneIfDue(level, p.x(), p.z(), px, pz, centerY, villages, colCache, baseStyle)) {
                placed++;
            }
        }
        return placed;
    }

    private static int placeDryColumn(ServerLevel level, int x, int z, RoadStyle baseStyle, Collection<Village> villages,
            Map<Long, ColumnInfo> colCache, int referenceY, boolean lateralEdge, Set<Long> adoptedExistingCols) {
        ColumnInfo info = RoadTerrainScanner.inspectColumn(level, colCache, x, z, baseStyle, villages);
        if (info == null || info.ocean() || info.lava() || info.protectedCol() || info.water())
            return Integer.MIN_VALUE;

        BlockState topState = level.getBlockState(new BlockPos(x, info.groundY(), z));
        boolean existingConstructedRoad = RoadTerrainScanner.isExistingDryRoadState(topState, baseStyle)
                || RoadTerrainScanner.isBridgeDeckBlock(topState, baseStyle);
        if (existingConstructedRoad) {
            if (adoptedExistingCols != null)
                adoptedExistingCols.add(pack(x, z));
            if (lateralEdge)
                return Integer.MIN_VALUE;
            clearExistingRoadFoliageOnly(
                    level, x, z, info.groundY(), info.groundY() + RoadTerrainScanner.HEADROOM_HEIGHT, villages);
            return info.groundY();
        }

        boolean topIsRoad = RoadTerrainScanner.isRoadLayer(topState, baseStyle);
        if (lateralEdge) {
            if (topIsRoad && referenceY != Integer.MIN_VALUE && Math.abs(info.groundY() - referenceY) <= 2)
                return Integer.MIN_VALUE;
            if (referenceY != Integer.MIN_VALUE && Math.abs(info.groundY() - referenceY) >= 3)
                return Integer.MIN_VALUE;
        }

        int targetY = lateralEdge
                ? Math.clamp(info.groundY(), referenceY - 1, referenceY + 1)
                : referenceY;
        BlockPos groundPos = new BlockPos(x, targetY, z);
        if (RoadTerrainScanner.isProtected(level, groundPos, villages))
            return Integer.MIN_VALUE;

        if (!lateralEdge) {
            removeRoadLayersAbove(level, x, z, targetY, Math.max(info.groundY(), targetY) + 2, baseStyle, villages);
        }

        BlockState existing = level.getBlockState(groundPos);
        int clearTopY = Math.max(info.groundY(), targetY) + RoadTerrainScanner.HEADROOM_HEIGHT;
        clearColumnCutAndHeadroom(level, x, z, targetY, clearTopY, villages, !lateralEdge);

        RoadStyle localStyle = styleForPos(level, groundPos, baseStyle);
        if (!RoadTerrainScanner.isBridgeDeckBlock(existing, localStyle)) {
            Block blockToPlace = pickDryBlock(x, z, localStyle, lateralEdge, existing);
            if (!existing.is(blockToPlace))
                level.setBlock(groundPos, blockToPlace.defaultBlockState(), Block.UPDATE_CLIENTS);
        }
        backfillFoundation(level, groundPos, villages);
        return targetY;
    }

    private static void removeRoadLayersAbove(ServerLevel level, int x, int z, int roadY, int topY, RoadStyle style,
            Collection<Village> villages) {
        for (int y = roadY + 1; y <= topY; y++) {
            BlockPos pos = new BlockPos(x, y, z);
            BlockState st = level.getBlockState(pos);
            if (!RoadTerrainScanner.isRoadLayer(st, style) || RoadTerrainScanner.isProtected(level, pos, villages))
                continue;
            level.setBlock(pos, Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS);
        }
    }

    private static void clearExistingRoadFoliageOnly(
            ServerLevel level, int x, int z, int roadY, int clearTopY, Collection<Village> villages) {
        for (int y = roadY + 1; y <= clearTopY; y++) {
            BlockPos above = new BlockPos(x, y, z);
            if (RoadTerrainScanner.isProtected(level, above, villages))
                continue;
            BlockState st = level.getBlockState(above);
            if (st.isAir() || st.getBlock() instanceof SlabBlock
                    || RoadTerrainScanner.isWaterOrAquaticFluid(level, above))
                continue;
            if (RoadTerrainScanner.isNaturalLog(level, above, villages)) {
                RoadTerrainScanner.fellNaturalTree(level, above, villages);
            } else if (RoadTerrainScanner.isClearableFoliage(st)) {
                level.setBlock(above, Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS);
            }
        }
    }

    private static void clearColumnCutAndHeadroom(ServerLevel level, int x, int z, int roadY, int clearTopY,
            Collection<Village> villages, boolean clearMilestones) {
        for (int y = roadY + 1; y <= clearTopY; y++) {
            BlockPos above = new BlockPos(x, y, z);
            if (RoadTerrainScanner.isProtected(level, above, villages))
                continue;
            BlockState st = level.getBlockState(above);
            if (st.isAir() || RoadTerrainScanner.isWaterOrAquaticFluid(level, above))
                continue;
            if (RoadTerrainScanner.isNaturalLog(level, above, villages)) {
                RoadTerrainScanner.fellNaturalTree(level, above, villages);
            } else if (RoadTerrainScanner.isClearableFoliage(st)
                    || RoadTerrainScanner.isShavableNaturalBlock(st)
                    || (clearMilestones && (st.is(Blocks.COBBLESTONE_WALL)
                            || st.is(Blocks.OAK_FENCE) || st.is(Blocks.LANTERN)))) {
                level.setBlock(above, Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS);
            }
        }
    }

    private static Block pickDryBlock(int x, int z, RoadStyle style, boolean lateralEdge, BlockState existing) {
        if (!lateralEdge || existing.is(style.fullBlock()) || RoadTerrainScanner.isMillenairePathState(existing))
            return style.fullBlock();
        double r = coordHash01(x, z);
        if (r < 0.08)
            return Blocks.DIRT_PATH;
        if (r < 0.16)
            return Blocks.GRAVEL;
        if (r < 0.22)
            return Blocks.MOSSY_COBBLESTONE;
        return style.fullBlock();
    }

    static void placeAlongRoadTransitionSlabs(ServerLevel level, RoadSegment segment, List<Waypoint> steps,
            List<Integer> newlyDrySteps, RoadStyle baseStyle, Collection<Village> villages) {
        placeAlongRoadTransitionSlabs(level, segment, steps, newlyDrySteps, baseStyle, villages, null);
    }

    static void placeAlongRoadTransitionSlabs(ServerLevel level, RoadSegment segment, List<Waypoint> steps,
            List<Integer> newlyDrySteps, RoadStyle baseStyle, Collection<Village> villages,
            Set<Long> adoptedExistingCols) {
        Set<Integer> candidates = new HashSet<>();
        for (int i : newlyDrySteps) {
            for (int k = i - 2; k <= i + 2; k++) {
                if (k >= 0 && k < steps.size())
                    candidates.add(k);
            }
        }
        for (int k : candidates) {
            Waypoint w = steps.get(k);
            if (adoptedExistingCols != null && adoptedExistingCols.contains(pack(w.x(), w.z())))
                continue;
            int y = segment.getRealizedY(k);
            if (y == Integer.MIN_VALUE)
                continue;
            int prevY = k > 0 ? segment.getRealizedY(k - 1) : Integer.MIN_VALUE;
            int nextY = k + 1 < steps.size() ? segment.getRealizedY(k + 1) : Integer.MIN_VALUE;
            boolean riseAhead = nextY == y + 1 && prevY == y;
            boolean riseBehind = prevY == y + 1 && nextY == y;
            if (!riseAhead && !riseBehind)
                continue;
            Waypoint toward = steps.get(riseAhead ? k + 1 : k - 1);
            int fx = Integer.signum(toward.x() - w.x());
            int fz = Integer.signum(toward.z() - w.z());
            int[][] cols = { { 0, 0 }, { -fz, fx }, { fz, -fx } };
            for (int[] c : cols) {
                int bx = w.x() + c[0];
                int bz = w.z() + c[1];
                if (adoptedExistingCols != null && adoptedExistingCols.contains(pack(bx, bz)))
                    continue;
                if (!level.hasChunk(SectionPos.blockToSectionCoord(bx), SectionPos.blockToSectionCoord(bz)))
                    continue;
                BlockPos below = new BlockPos(bx, y, bz);
                BlockPos slabPos = below.above();
                BlockState under = level.getBlockState(below);
                if (!RoadTerrainScanner.isRoadSurfaceBlock(under, baseStyle) || under.getBlock() instanceof SlabBlock)
                    continue;
                BlockState st = level.getBlockState(slabPos);
                if (!(st.isAir() || RoadTerrainScanner.isClearableFoliage(st))
                        || RoadTerrainScanner.isProtected(level, slabPos, villages))
                    continue;
                RoadStyle localStyle = styleForPos(level, slabPos, baseStyle);
                BlockState bottomSlab = localStyle.slabBlock().defaultBlockState().setValue(SlabBlock.TYPE, SlabType.BOTTOM);
                level.setBlock(slabPos, bottomSlab, Block.UPDATE_CLIENTS);
            }
        }
    }

    private static void backfillFoundation(ServerLevel level, BlockPos groundPos, Collection<Village> villages) {
        int minY = Math.max(level.getMinBuildHeight(), groundPos.getY() - MAX_BACKFILL_DEPTH);
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos(
                groundPos.getX(), groundPos.getY() - 1, groundPos.getZ());
        int depth = 0;
        while (cursor.getY() >= minY) {
            BlockState st = level.getBlockState(cursor);
            if (!st.isAir() && !st.canBeReplaced() && !RoadTerrainScanner.isClearableFoliage(st)) {
                break;
            }
            if (RoadTerrainScanner.isWaterOrAquaticFluid(level, cursor)
                    || RoadTerrainScanner.isLavaOrHazard(level, cursor)
                    || RoadTerrainScanner.isProtected(level, cursor, villages)) {
                break;
            }
            Block fill = depth == 0 ? Blocks.DIRT : Blocks.COBBLESTONE;
            level.setBlock(cursor, fill.defaultBlockState(), Block.UPDATE_CLIENTS);
            cursor.move(0, -1, 0);
            depth++;
        }
    }

    private static void shaveSideSlopeOverhang(
            ServerLevel level, int x, int z, int roadY, RoadStyle style, Collection<Village> villages) {
        if (!level.hasChunk(SectionPos.blockToSectionCoord(x), SectionPos.blockToSectionCoord(z)))
            return;
        if (isOceanBiome(level, x, z))
            return;
        int groundY = RoadTerrainScanner.findGroundOrWaterSurfaceY(level, x, z, style);
        if (groundY < roadY + 1 || groundY > roadY + 2)
            return;

        RoadTerrainScanner.clearTreeAndHeadroom(level, new BlockPos(x, groundY, z), villages);
        for (int y = groundY; y >= roadY + 1; y--) {
            BlockPos pos = new BlockPos(x, y, z);
            if (RoadTerrainScanner.isProtected(level, pos, villages))
                continue;
            BlockState st = level.getBlockState(pos);
            if (RoadTerrainScanner.isShavableNaturalBlock(st)) {
                level.setBlock(pos, Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS);
            }
        }
    }

    private static boolean placeMilestoneIfDue(ServerLevel level, int cx, int cz,
            double px, double pz, int roadY, Collection<Village> villages,
            Map<Long, ColumnInfo> colCache, RoadStyle style) {
        if (hasNearbyMilestone(level, cx, cz, roadY, 6))
            return false;
        int[] sides = { 2, -2 };
        for (int side : sides) {
            int mx = (int) Math.round(cx + px * side);
            int mz = (int) Math.round(cz + pz * side);
            ColumnInfo info = RoadTerrainScanner.inspectColumn(level, colCache, mx, mz, style, villages);
            if (info == null || info.ocean() || info.water() || info.lava() || info.protectedCol())
                continue;
            if (Math.abs(info.groundY() - roadY) > 2)
                continue;

            BlockPos base = new BlockPos(mx, info.groundY(), mz);
            BlockState baseSt = level.getBlockState(base);
            if (RoadTerrainScanner.isRoadLayer(baseSt, style) || RoadTerrainScanner.isBridgeDeckBlock(baseSt, style))
                continue;
            BlockPos p1 = base.above();
            BlockPos p2 = base.above(2);
            BlockPos p3 = base.above(3);
            if (RoadTerrainScanner.isProtected(level, p1, villages)
                    || RoadTerrainScanner.isProtected(level, p2, villages)
                    || RoadTerrainScanner.isProtected(level, p3, villages))
                continue;
            BlockState st1 = level.getBlockState(p1);
            BlockState st2 = level.getBlockState(p2);
            BlockState st3 = level.getBlockState(p3);
            if (!(st1.isAir() || RoadTerrainScanner.isClearableFoliage(st1))
                    || !(st2.isAir() || RoadTerrainScanner.isClearableFoliage(st2))
                    || !(st3.isAir() || RoadTerrainScanner.isClearableFoliage(st3))) {
                continue;
            }
            RoadTerrainScanner.clearTreeAndHeadroom(level, base, villages);
            level.setBlock(p1, Blocks.COBBLESTONE_WALL.defaultBlockState(), Block.UPDATE_CLIENTS);
            level.setBlock(p2, Blocks.OAK_FENCE.defaultBlockState(), Block.UPDATE_CLIENTS);
            level.setBlock(p3, Blocks.LANTERN.defaultBlockState(), Block.UPDATE_CLIENTS);
            return true;
        }
        return false;
    }

    private static boolean hasNearbyMilestone(ServerLevel level, int cx, int cz, int roadY, int radius) {
        int minY = Math.max(level.getMinBuildHeight(), roadY - 1);
        int maxY = Math.min(level.getMaxBuildHeight() - 1, roadY + 5);
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        for (int dx = -radius; dx <= radius; dx++) {
            int x = cx + dx;
            int chunkX = SectionPos.blockToSectionCoord(x);
            for (int dz = -radius; dz <= radius; dz++) {
                int z = cz + dz;
                if (!level.hasChunk(chunkX, SectionPos.blockToSectionCoord(z)))
                    continue;
                for (int y = minY; y <= maxY; y++) {
                    cursor.set(x, y, z);
                    BlockState st = level.getBlockState(cursor);
                    if (st.is(Blocks.LANTERN) || st.is(Blocks.SOUL_LANTERN))
                        return true;
                }
            }
        }
        return false;
    }

    public static boolean isAquaticPlant(BlockState st) {
        return RoadTerrainScanner.isAquaticPlant(st);
    }

    public static int findWalkableY(ServerLevel level, int x, int z, RoadStyle style) {
        return RoadTerrainScanner.findWalkableY(level, x, z, style);
    }

    public static boolean isMillenairePathState(BlockState st) {
        return RoadTerrainScanner.isMillenairePathState(st);
    }

    public static boolean isOceanBiome(ServerLevel level, int x, int z) {
        return RoadTerrainScanner.isOceanBiome(level, x, z);
    }

    public static boolean isProtected(ServerLevel level, BlockPos pos, Collection<Village> villages) {
        return RoadTerrainScanner.isProtected(level, pos, villages);
    }

    static double coordHash01(int x, int z) {
        long h = 0x517cc1b727220a95L ^ (x * 0x9E3779B97F4A7C15L) ^ (z * 0xC2B2AE3D27D4EB4FL);
        h = (h ^ (h >>> 30)) * 0xBF58476D1CE4E5B9L;
        h = (h ^ (h >>> 27)) * 0x94D049BB133111EBL;
        h ^= (h >>> 31);
        return ((h >>> 11) & 0x1FFFFFL) / (double) (1L << 21);
    }

    static long pack(int x, int z) {
        return (((long) x) << 32) | (z & 0xffffffffL);
    }

    private static ResourceLocation parseLocation(String raw) {
        if (raw == null || raw.isBlank())
            return null;
        return ResourceLocation.tryParse(raw);
    }
}
