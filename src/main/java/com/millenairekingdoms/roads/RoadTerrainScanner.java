package com.millenairekingdoms.roads;

import com.millenairekingdoms.roads.RoadPlacer.RoadStyle;
import java.util.ArrayDeque;
import java.util.Collection;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.Container;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.CropBlock;
import net.minecraft.world.level.block.DoublePlantBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.material.FluidState;
import org.millenaire.block.ModBlocks;
import org.millenaire.building.BuildingInstance;
import org.millenaire.village.Village;

/**
 * Chunk-safe surface/water column inspection, natural tree/foliage clearing, and Millenaire building/farm/container
 * protection rules for {@link RoadPlacer} and {@link RoadBridgeBuilder}.
 */
final class RoadTerrainScanner {
    static final int TREE_CANOPY_RADIUS = 4;
    static final int HEADROOM_HEIGHT = 5;

    record ColumnInfo(
            int groundY,
            int waterY,
            int walkY,
            int waterDepth,
            boolean water,
            boolean alreadyBridge,
            boolean ocean,
            boolean lava,
            boolean protectedCol) {}

    private RoadTerrainScanner() {}

    static ColumnInfo inspectColumn(ServerLevel level, Map<Long, ColumnInfo> cache, int x, int z,
            RoadStyle style, Collection<Village> villages) {
        if (!level.hasChunk(SectionPos.blockToSectionCoord(x), SectionPos.blockToSectionCoord(z)))
            return null;
        return cache.computeIfAbsent(RoadPlacer.pack(x, z), k -> computeColumnInfo(level, x, z, style, villages));
    }

    private static ColumnInfo computeColumnInfo(
            ServerLevel level, int x, int z, RoadStyle style, Collection<Village> villages) {
        boolean ocean = false;
        int topSurfaceY = findGroundOrWaterSurfaceY(level, x, z, style);
        if (topSurfaceY < level.getMinBuildHeight()) {
            return new ColumnInfo(topSurfaceY, Integer.MIN_VALUE, topSurfaceY, 0, false, false, true, false, false);
        }

        BlockPos pos = new BlockPos(x, topSurfaceY, z);
        BlockState st = level.getBlockState(pos);
        boolean lava = isLavaOrHazard(level, pos) || isLavaOrHazard(level, pos.above());
        boolean water = !lava && isWaterOrAquaticFluid(level, pos);
        int waterY = water ? topSurfaceY : Integer.MIN_VALUE;
        int waterDepth = water ? measureWaterDepth(level, x, z, topSurfaceY) : 0;

        int bridgeWaterY = (!water && (st.is(style.bridgeDeck()) || st.is(style.bridgeSlab())))
                ? findBridgeWaterSurfaceBelow(level, x, z, topSurfaceY, 6)
                : Integer.MIN_VALUE;
        boolean alreadyBridge = bridgeWaterY != Integer.MIN_VALUE;
        if (alreadyBridge) {
            water = true;
            waterY = bridgeWaterY;
            waterDepth = measureWaterDepth(level, x, z, bridgeWaterY);
        }

        boolean protectedCol = isProtected(level, pos, villages);
        int walkY = water ? waterY + 1 : topSurfaceY;
        return new ColumnInfo(
                topSurfaceY, waterY, walkY, waterDepth, water, alreadyBridge, ocean, lava, protectedCol);
    }

    static int findGroundOrWaterSurfaceY(ServerLevel level, int x, int z, RoadStyle style) {
        int topY = Math.max(
                level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z),
                level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z));
        if (topY <= level.getMinBuildHeight())
            return level.getMinBuildHeight() - 1;
        int y = Math.min(level.getMaxBuildHeight() - 1, topY);
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos(x, y, z);
        while (y >= level.getMinBuildHeight()) {
            cursor.setY(y);
            BlockState st = level.getBlockState(cursor);
            if (st.isAir()) {
                y--;
                continue;
            }
            if ((st.is(style.bridgeDeck()) || st.is(style.bridgeSlab()))
                    && findBridgeWaterSurfaceBelow(level, x, z, y, 6) != Integer.MIN_VALUE) {
                return y;
            }
            if (isRoadSlabBlock(st, style)
                    || isSkippedSurfaceFloraOrCanopy(st)
                    || isFloatingOverhang(level, x, y, z, st)) {
                FluidState fs = st.getFluidState();
                if (!fs.isEmpty() && !fs.is(FluidTags.LAVA)) {
                    return y;
                }
                y--;
                continue;
            }
            FluidState fs = st.getFluidState();
            if (!fs.isEmpty()) {
                return y;
            }
            if (st.canBeReplaced()) {
                y--;
                continue;
            }
            return y;
        }
        return level.getMinBuildHeight() - 1;
    }

    static boolean isRoadSlabBlock(BlockState st, RoadStyle style) {
        return st != null && st.getBlock() instanceof SlabBlock
                && (st.is(style.slabBlock()) || isMillenairePathState(st));
    }

    private static boolean isFloatingOverhang(ServerLevel level, int x, int y, int z, BlockState st) {
        if (!(st.is(BlockTags.PLANKS) || st.is(BlockTags.STAIRS) || st.is(BlockTags.SLABS)
                || st.is(BlockTags.TRAPDOORS) || st.is(BlockTags.WOOL) || st.is(BlockTags.WOOL_CARPETS))) {
            return false;
        }
        int minY = Math.max(level.getMinBuildHeight(), y - 4);
        BlockPos.MutableBlockPos below = new BlockPos.MutableBlockPos(x, y - 1, z);
        for (int by = y - 1; by >= minY; by--) {
            below.setY(by);
            BlockState bst = level.getBlockState(below);
            if (bst.isAir() || isSkippedSurfaceFloraOrCanopy(bst))
                return true;
        }
        return false;
    }

    private static boolean isSkippedSurfaceFloraOrCanopy(BlockState st) {
        if (isAquaticPlant(st))
            return true;
        if (st.is(Blocks.SNOW))
            return true;
        if (st.is(Blocks.LANTERN) || st.is(Blocks.SOUL_LANTERN)
                || st.is(Blocks.TORCH) || st.is(Blocks.WALL_TORCH)
                || st.is(Blocks.SOUL_TORCH) || st.is(Blocks.SOUL_WALL_TORCH)
                || st.is(Blocks.REDSTONE_TORCH) || st.is(Blocks.REDSTONE_WALL_TORCH)
                || st.is(BlockTags.FENCES) || st.is(BlockTags.WALLS) || st.is(BlockTags.FENCE_GATES)
                || st.is(BlockTags.BANNERS) || st.is(BlockTags.ALL_SIGNS) || st.is(BlockTags.SIGNS)) {
            return true;
        }
        return st.is(BlockTags.LOGS) || st.is(Blocks.MUSHROOM_STEM) || isCanopyLeaf(st)
                || st.is(BlockTags.SMALL_FLOWERS) || st.is(BlockTags.TALL_FLOWERS) || st.is(BlockTags.FLOWERS)
                || st.getBlock() instanceof DoublePlantBlock || st.is(BlockTags.SAPLINGS)
                || st.is(Blocks.SHORT_GRASS) || st.is(Blocks.TALL_GRASS)
                || st.is(Blocks.FERN) || st.is(Blocks.LARGE_FERN)
                || st.is(Blocks.SWEET_BERRY_BUSH) || st.is(Blocks.DEAD_BUSH) || st.is(Blocks.BAMBOO);
    }

    static boolean isAquaticPlant(BlockState st) {
        return st.is(Blocks.LILY_PAD) || st.is(Blocks.SEAGRASS) || st.is(Blocks.TALL_SEAGRASS)
                || st.is(Blocks.KELP) || st.is(Blocks.KELP_PLANT);
    }

    static boolean isWaterOrAquaticFluid(ServerLevel level, BlockPos pos) {
        BlockState st = level.getBlockState(pos);
        FluidState fs = st.getFluidState();
        if (!fs.isEmpty() && !fs.is(FluidTags.LAVA))
            return true;
        return st.is(Blocks.WATER) || st.is(Blocks.SEAGRASS) || st.is(Blocks.TALL_SEAGRASS)
                || st.is(Blocks.KELP) || st.is(Blocks.KELP_PLANT);
    }

    private static int measureWaterDepth(ServerLevel level, int x, int z, int surfaceY) {
        int depth = 0;
        int minY = Math.max(level.getMinBuildHeight() + 1, surfaceY - 32);
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos(x, surfaceY, z);
        for (int y = surfaceY; y >= minY; y--) {
            cursor.setY(y);
            if (!isWaterOrAquaticFluid(level, cursor))
                break;
            depth++;
        }
        return depth;
    }

    private static int findBridgeWaterSurfaceBelow(ServerLevel level, int x, int z, int topY, int maxDrop) {
        int direct = findWaterSurfaceBelow(level, x, z, topY, maxDrop);
        if (direct != Integer.MIN_VALUE)
            return direct;
        // Causeways and bridge piers replace water directly under the deck with cobblestone/stone bricks/gravel;
        // check adjacent columns within 2 blocks so existing causeways and pier steps still register as bridges.
        BlockPos underPos = new BlockPos(x, topY - 1, z);
        BlockState under = level.getBlockState(underPos);
        if (!(under.is(Blocks.COBBLESTONE) || under.is(Blocks.STONE_BRICKS)
                || under.is(Blocks.GRAVEL) || under.is(Blocks.DIRT))) {
            return Integer.MIN_VALUE;
        }
        int minY = Math.max(level.getMinBuildHeight() + 1, topY - maxDrop);
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        for (int y = topY - 1; y >= minY; y--) {
            int waterNeighbors = 0;
            for (int dx = -2; dx <= 2; dx++) {
                for (int dz = -2; dz <= 2; dz++) {
                    if (dx == 0 && dz == 0)
                        continue;
                    int nx = x + dx;
                    int nz = z + dz;
                    if (!level.hasChunk(SectionPos.blockToSectionCoord(nx), SectionPos.blockToSectionCoord(nz)))
                        continue;
                    cursor.set(nx, y, nz);
                    if (isWaterOrAquaticFluid(level, cursor)) {
                        waterNeighbors++;
                        if (waterNeighbors >= 2)
                            return y;
                    }
                }
            }
        }
        return Integer.MIN_VALUE;
    }

    private static int findWaterSurfaceBelow(ServerLevel level, int x, int z, int topY, int maxDrop) {
        int minY = Math.max(level.getMinBuildHeight() + 1, topY - maxDrop);
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos(x, topY - 1, z);
        for (int y = topY - 1; y >= minY; y--) {
            cursor.setY(y);
            if (isWaterOrAquaticFluid(level, cursor))
                return y;
        }
        return Integer.MIN_VALUE;
    }

    static int findWalkableY(ServerLevel level, int x, int z, RoadStyle style) {
        if (!level.hasChunk(SectionPos.blockToSectionCoord(x), SectionPos.blockToSectionCoord(z)))
            return level.getSeaLevel() + 1;
        int topY = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
        int surfY = findGroundOrWaterSurfaceY(level, x, z, style);
        return Math.max(surfY + 1, topY);
    }

    static boolean isBridgeDeckBlock(BlockState st, RoadStyle style) {
        return st != null && (st.is(style.bridgeDeck()) || st.is(style.bridgeSlab()));
    }

    static boolean hasExistingBridgeDeckInColumn(
            ServerLevel level, int x, int z, int minY, int maxY, RoadStyle style) {
        if (!level.hasChunk(SectionPos.blockToSectionCoord(x), SectionPos.blockToSectionCoord(z)))
            return false;
        int lo = Math.max(level.getMinBuildHeight(), minY);
        int hi = Math.min(level.getMaxBuildHeight() - 1, maxY);
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos(x, lo, z);
        for (int y = lo; y <= hi; y++) {
            cursor.setY(y);
            if (isBridgeDeckBlock(level.getBlockState(cursor), style))
                return true;
        }
        return false;
    }

    static boolean isRoadLayer(BlockState st, RoadStyle style) {
        if (st == null || st.isAir())
            return false;
        return isRoadSurfaceBlock(st, style) || st.is(style.slabBlock());
    }

    static boolean isRoadSurfaceBlock(BlockState st, RoadStyle style) {
        return st.is(style.fullBlock()) || isMillenairePathState(st)
                || st.is(Blocks.DIRT_PATH) || st.is(Blocks.GRAVEL) || st.is(Blocks.MOSSY_COBBLESTONE);
    }

    /** True only for unmistakable constructed road surface blocks (excludes natural gravel/mossy stone). */
    static boolean isExistingDryRoadState(BlockState st, RoadStyle style) {
        if (st == null || st.isAir() || st.getBlock() instanceof SlabBlock)
            return false;
        return st.is(style.fullBlock()) || isMillenairePathState(st) || st.is(Blocks.DIRT_PATH);
    }

    static boolean isMillenairePathState(BlockState st) {
        if (st == null || st.isAir())
            return false;
        ResourceLocation key = BuiltInRegistries.BLOCK.getKey(st.getBlock());
        return "millenaire".equals(key.getNamespace()) && key.getPath().startsWith("path");
    }

    static boolean isShavableNaturalBlock(BlockState st) {
        return st.is(BlockTags.DIRT) || st.is(BlockTags.SAND) || st.is(Blocks.GRASS_BLOCK)
                || st.is(Blocks.DIRT) || st.is(Blocks.COARSE_DIRT) || st.is(Blocks.PODZOL)
                || st.is(Blocks.GRAVEL) || st.is(Blocks.STONE) || st.is(Blocks.ANDESITE)
                || st.is(Blocks.GRANITE) || st.is(Blocks.DIORITE) || st.is(Blocks.TUFF)
                || st.is(Blocks.SNOW_BLOCK);
    }

    static void clearTreeAndHeadroom(ServerLevel level, BlockPos surfacePos, Collection<Village> villages) {
        for (int dy = 1; dy <= HEADROOM_HEIGHT; dy++) {
            BlockPos above = surfacePos.above(dy);
            if (isProtected(level, above, villages))
                continue;
            BlockState st = level.getBlockState(above);
            if (st.isAir())
                continue;
            if (isNaturalLog(level, above, villages)) {
                fellNaturalTree(level, above, villages);
            } else if (isClearableFoliage(st)) {
                level.setBlock(above, Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS);
            }
        }
    }

    static void clearShoulderTrees(
            ServerLevel level, int x, int z, int roadY, Collection<Village> villages) {
        if (!level.hasChunk(SectionPos.blockToSectionCoord(x), SectionPos.blockToSectionCoord(z)))
            return;
        for (int dy = 0; dy <= HEADROOM_HEIGHT; dy++) {
            BlockPos pos = new BlockPos(x, roadY + dy, z);
            if (isNaturalLog(level, pos, villages)) {
                fellNaturalTree(level, pos, villages);
                break;
            }
        }
    }

    static void fellNaturalTree(ServerLevel level, BlockPos seedLog, Collection<Village> villages) {
        ArrayDeque<BlockPos> queue = new ArrayDeque<>();
        Set<BlockPos> logs = new HashSet<>();
        BlockPos base = seedLog;
        while (base.getY() > level.getMinBuildHeight() + 1 && isNaturalLog(level, base.below(), villages)) {
            base = base.below();
        }
        queue.add(base);
        logs.add(base);
        while (!queue.isEmpty() && logs.size() < 64) {
            BlockPos curr = queue.poll();
            for (int dx = -1; dx <= 1; dx++) {
                for (int dy = 0; dy <= 1; dy++) {
                    for (int dz = -1; dz <= 1; dz++) {
                        if (dx == 0 && dy == 0 && dz == 0)
                            continue;
                        BlockPos next = curr.offset(dx, dy, dz);
                        if (!logs.contains(next)
                                && level.hasChunk(SectionPos.blockToSectionCoord(next.getX()),
                                        SectionPos.blockToSectionCoord(next.getZ()))
                                && isNaturalLog(level, next, villages)) {
                            logs.add(next);
                            queue.add(next);
                        }
                    }
                }
            }
        }
        int minY = Integer.MAX_VALUE;
        int maxY = Integer.MIN_VALUE;
        for (BlockPos logPos : logs) {
            level.setBlock(logPos, Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS);
            if (logPos.getY() < minY)
                minY = logPos.getY();
            if (logPos.getY() > maxY)
                maxY = logPos.getY();
        }
        for (BlockPos logPos : logs) {
            for (int dx = -TREE_CANOPY_RADIUS; dx <= TREE_CANOPY_RADIUS; dx++) {
                for (int dz = -TREE_CANOPY_RADIUS; dz <= TREE_CANOPY_RADIUS; dz++) {
                    if (dx * dx + dz * dz > TREE_CANOPY_RADIUS * TREE_CANOPY_RADIUS)
                        continue;
                    int cx = logPos.getX() + dx;
                    int cz = logPos.getZ() + dz;
                    if (!level.hasChunk(SectionPos.blockToSectionCoord(cx), SectionPos.blockToSectionCoord(cz)))
                        continue;
                    for (int y = Math.max(logPos.getY() - 1, minY); y <= Math.min(logPos.getY() + 3, maxY + 3); y++) {
                        BlockPos lp = new BlockPos(cx, y, cz);
                        if (isProtected(level, lp, villages))
                            continue;
                        BlockState lst = level.getBlockState(lp);
                        if (isCanopyLeaf(lst)) {
                            level.setBlock(lp, Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS);
                        }
                    }
                }
            }
        }
    }

    static boolean isNaturalLog(ServerLevel level, BlockPos pos, Collection<Village> villages) {
        if (isProtected(level, pos, villages))
            return false;
        BlockState st = level.getBlockState(pos);
        if (!st.is(BlockTags.LOGS) && !st.is(Blocks.MUSHROOM_STEM))
            return false;
        String path = BuiltInRegistries.BLOCK.getKey(st.getBlock()).getPath();
        if (path.contains("stripped"))
            return false;
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                if (dx == 0 && dz == 0)
                    continue;
                BlockPos adj = pos.offset(dx, 0, dz);
                if (!level.hasChunk(SectionPos.blockToSectionCoord(adj.getX()),
                        SectionPos.blockToSectionCoord(adj.getZ())))
                    continue;
                BlockState ast = level.getBlockState(adj);
                if (ast.is(BlockTags.PLANKS) || ast.is(BlockTags.DOORS) || ast.is(BlockTags.WOODEN_STAIRS)
                        || ast.is(Blocks.GLASS) || ast.is(Blocks.GLASS_PANE) || ast.is(Blocks.TORCH)
                        || ast.is(Blocks.LANTERN)) {
                    return false;
                }
            }
        }
        return true;
    }

    static boolean isCanopyLeaf(BlockState st) {
        return st.is(BlockTags.LEAVES) || st.is(BlockTags.WART_BLOCKS) || st.is(Blocks.SHROOMLIGHT)
                || st.is(Blocks.BROWN_MUSHROOM_BLOCK) || st.is(Blocks.RED_MUSHROOM_BLOCK)
                || st.is(Blocks.VINE) || st.is(Blocks.MANGROVE_ROOTS) || st.is(Blocks.MUDDY_MANGROVE_ROOTS)
                || st.is(Blocks.MOSS_CARPET) || st.is(Blocks.HANGING_ROOTS);
    }

    static boolean isClearableFoliage(BlockState st) {
        return isCanopyLeaf(st) || isAquaticPlant(st) || st.canBeReplaced()
                || st.is(BlockTags.SMALL_FLOWERS) || st.is(BlockTags.TALL_FLOWERS) || st.is(BlockTags.FLOWERS)
                || st.getBlock() instanceof DoublePlantBlock || st.is(BlockTags.SNOW)
                || st.is(BlockTags.SAPLINGS) || st.is(Blocks.SHORT_GRASS) || st.is(Blocks.TALL_GRASS)
                || st.is(Blocks.FERN) || st.is(Blocks.LARGE_FERN) || st.is(Blocks.SWEET_BERRY_BUSH)
                || st.is(Blocks.DEAD_BUSH) || st.is(Blocks.BAMBOO);
    }

    static boolean isOceanBiome(ServerLevel level, int x, int z) {
        Holder<Biome> biome = level.getBiome(new BlockPos(x, level.getSeaLevel(), z));
        return RoadPlanner.isOceanBiome(biome);
    }

    static boolean isLavaOrHazard(ServerLevel level, BlockPos pos) {
        BlockState st = level.getBlockState(pos);
        return st.getFluidState().is(FluidTags.LAVA) || st.is(Blocks.LAVA) || st.is(Blocks.MAGMA_BLOCK)
                || st.is(Blocks.FIRE) || st.is(Blocks.SOUL_FIRE) || st.is(Blocks.CACTUS);
    }

    static boolean isProtected(ServerLevel level, BlockPos pos, Collection<Village> villages) {
        for (Village v : villages) {
            for (BuildingInstance b : v.getBuildings()) {
                if (isInsideBuildingFootprint(level, b, pos))
                    return true;
            }
        }
        for (int dy = -1; dy <= 2; dy++) {
            BlockPos check = pos.offset(0, dy, 0);
            if (!level.hasChunk(SectionPos.blockToSectionCoord(check.getX()),
                    SectionPos.blockToSectionCoord(check.getZ())))
                continue;
            if (level.getBlockEntity(check) != null)
                return true;
            BlockState st = level.getBlockState(check);
            if (isProtectedState(st))
                return true;
        }
        return false;
    }

    private static boolean isInsideBuildingFootprint(ServerLevel level, BuildingInstance b, BlockPos pos) {
        boolean isGate = RoadService.isGateOrBorderPost(b);
        if (isGate) {
            if (!b.containsPos(pos))
                return false;
            BlockPos origin = b.getOrigin();
            if (origin != null && pos.getY() > origin.getY())
                return true;
            if (level.hasChunk(SectionPos.blockToSectionCoord(pos.getX()), SectionPos.blockToSectionCoord(pos.getZ()))) {
                BlockState st = level.getBlockState(pos);
                return !st.isAir() && !isShavableNaturalBlock(st) && !isMillenairePathState(st)
                        && !isClearableFoliage(st);
            }
            return false;
        }

        if (b.containsPos(pos))
            return true;
        BlockPos origin = b.getOrigin();
        int ox = origin != null ? origin.getX() : 0;
        int oz = origin != null ? origin.getZ() : 0;
        b.getEffectiveWidth();
        int minX = ox + b.getCachedMinX();
        int maxX = ox + b.getCachedMaxX();
        int minZ = oz + b.getCachedMinZ();
        int maxZ = oz + b.getCachedMaxZ();
        if (origin != null && b.getEffectiveWidth() > 0 && maxX >= minX) {
            return pos.getX() >= minX - 1 && pos.getX() <= maxX + 1
                    && pos.getZ() >= minZ - 1 && pos.getZ() <= maxZ + 1;
        }
        return origin != null && Math.abs(pos.getX() - origin.getX()) <= 1
                && Math.abs(pos.getZ() - origin.getZ()) <= 1;
    }

    private static boolean isProtectedState(BlockState st) {
        Block block = st.getBlock();
        if (st.isAir())
            return false;
        if (block instanceof CropBlock || block instanceof ChestBlock || block instanceof Container)
            return true;
        if (st.is(BlockTags.CROPS) || st.is(Blocks.FARMLAND) || st.is(BlockTags.DOORS)
                || st.is(BlockTags.FENCE_GATES) || st.is(BlockTags.BANNERS)
                || st.is(BlockTags.BEDS) || st.is(BlockTags.SIGNS) || st.is(BlockTags.ALL_SIGNS)
                || st.is(BlockTags.SHULKER_BOXES) || st.is(Blocks.BARREL) || st.is(Blocks.HOPPER)
                || st.is(Blocks.DISPENSER) || st.is(Blocks.DROPPER) || st.is(Blocks.FURNACE)
                || st.is(Blocks.BLAST_FURNACE) || st.is(Blocks.SMOKER) || st.is(Blocks.CRAFTING_TABLE)
                || st.is(Blocks.ANVIL) || st.is(ModBlocks.RICE_PADDY.get())) {
            return true;
        }
        ResourceLocation key = BuiltInRegistries.BLOCK.getKey(block);
        if ("millenaire".equals(key.getNamespace())) {
            String path = key.getPath();
            if (path.contains("crop") || path.contains("chest") || path.contains("sign")
                    || path.contains("firepit") || path.contains("kiln") || path.contains("panel"))
                return true;
        }
        return false;
    }
}
