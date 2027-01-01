package com.millenairekingdoms.atlas;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.TreeMap;

/**
 * Fixed-resolution natural-border political influence solver for the Political Atlas.
 * Uses additive same-kingdom core merging, natural terrain barriers, and gentle interior pocket closing.
 * Runs purely on cached 16-block terrain tiles so zooming never shifts borders and no chunks are loaded.
 */
public final class AtlasInfluence {
    public static final int MARGIN_CELLS = 50;
    public static final int CLAIM_THRESHOLD = 100;
    public static final int CAPITAL_BUDGET = 480;
    public static final int MEMBER_BUDGET = 410;
    public static final int INDEPENDENT_BUDGET = 210;

    public static final byte BORDER_N = 1;
    public static final byte BORDER_S = 2;
    public static final byte BORDER_W = 4;
    public static final byte BORDER_E = 8;

    private static final int[] DX = {0, 0, -1, 1, -1, 1, -1, 1};
    private static final int[] DZ = {-1, 1, 0, 0, -1, -1, 1, 1};
    private static final int[] BASE_COST = {10, 10, 10, 10, 14, 14, 14, 14};

    public record Site(int x, int z, short ownerId, int budget) {}
    public record OwnerStyle(int fillColor, int borderColor) {}
    public record InfluenceTile(short[] owner, byte[] border, boolean empty) {}

    public static final InfluenceTile EMPTY = new InfluenceTile(new short[0], new byte[0], true);

    @FunctionalInterface
    public interface TerrainSampler {
        byte cellAt(int worldCellX, int worldCellZ);
    }

    private AtlasInfluence() {}

    /** Terrain movement cost multiplier in tenths (10 = 1.0x), or -1 if impassable (ocean). */
    public static int terrainCostTenths(byte cat) {
        return switch (cat) {
            case AtlasTerrain.OCEAN, AtlasTerrain.DEEP_OCEAN -> -1;
            case AtlasTerrain.RIVER -> 28;
            case AtlasTerrain.MOUNTAIN -> 24;
            case AtlasTerrain.SWAMP, AtlasTerrain.SNOW, AtlasTerrain.ICE -> 17;
            case AtlasTerrain.FOREST, AtlasTerrain.TAIGA, AtlasTerrain.JUNGLE -> 14;
            case AtlasTerrain.SAVANNA, AtlasTerrain.DESERT, AtlasTerrain.BADLANDS, AtlasTerrain.NETHER -> 13;
            default -> 10;
        };
    }

    public static OwnerStyle styleFor(int politicalColor, boolean hasSuzerain, int suzerainColor,
            boolean independent) {
        int rgb = politicalColor & 0x00FFFFFF;
        if (independent) {
            return new OwnerStyle((0x34 << 24) | rgb, 0x995A4A38);
        }
        if (hasSuzerain) {
            return new OwnerStyle((0x4C << 24) | rgb, (0xE8 << 24) | (suzerainColor & 0x00FFFFFF));
        }
        int r = (((rgb >>> 16) & 0xFF) * 184) >>> 8;
        int g = (((rgb >>> 8) & 0xFF) * 184) >>> 8;
        int b = ((rgb & 0xFF) * 184) >>> 8;
        int border = (0xE0 << 24) | (r << 16) | (g << 8) | b;
        return new OwnerStyle((0x52 << 24) | rgb, border);
    }

    /** Computes one seamless 96x96 influence tile using a 50-cell apron for cross-tile continuity. */
    public static InfluenceTile computeTile(int tx, int tz, List<Site> allSites, TerrainSampler terrain) {
        if (allSites == null || allSites.isEmpty() || terrain == null)
            return EMPTY;
        int cellsPerSide = AtlasTerrain.FIXED_TILE_CELLS;
        int step = AtlasTerrain.FIXED_TILE_STEP;
        int baseCx = tx * cellsPerSide;
        int baseCz = tz * cellsPerSide;
        int winMinX = baseCx - MARGIN_CELLS;
        int winMinZ = baseCz - MARGIN_CELLS;
        int size = cellsPerSide + 2 * MARGIN_CELLS;
        int winMaxX = winMinX + size;
        int winMaxZ = winMinZ + size;

        TreeMap<Short, List<Site>> byOwner = null;
        for (Site s : allSites) {
            if (s.ownerId() <= 0 || s.budget() < CLAIM_THRESHOLD)
                continue;
            int scx = Math.floorDiv(s.x(), step);
            int scz = Math.floorDiv(s.z(), step);
            if (scx >= winMinX && scx < winMaxX && scz >= winMinZ && scz < winMaxZ) {
                if (byOwner == null)
                    byOwner = new TreeMap<>();
                byOwner.computeIfAbsent(s.ownerId(), k -> new ArrayList<>()).add(s);
            }
        }
        if (byOwner == null)
            return EMPTY;

        int total = size * size;
        byte[] localMult = new byte[total];
        for (int lz = 0; lz < size; lz++) {
            int wz = winMinZ + lz;
            int row = lz * size;
            for (int lx = 0; lx < size; lx++) {
                localMult[row + lx] = (byte) terrainCostTenths(terrain.cellAt(winMinX + lx, wz));
            }
        }

        int[] winScore = new int[total];
        short[] winOwner = new short[total];

        // Reusable workspace arrays with touched-cell resets (no full-grid clears per village).
        int[] siteRem = new int[total];
        Arrays.fill(siteRem, -1);
        int[] siteTouched = new int[total];
        int[] ownerSum = new int[total];
        int[] ownerTouched = new int[total];
        int[] heapCell = new int[512];
        int[] heapRem = new int[512];

        for (var entry : byOwner.entrySet()) {
            short ownerId = entry.getKey();
            List<Site> group = entry.getValue();
            boolean multi = group.size() >= 2;
            int minStop = multi ? 1 : CLAIM_THRESHOLD;
            int ownerTouchCount = 0;

            for (Site s : group) {
                int startLx = Math.floorDiv(s.x(), step) - winMinX;
                int startLz = Math.floorDiv(s.z(), step) - winMinZ;
                int startIdx = startLz * size + startLx;
                int startBudget = s.budget();

                int siteTouchCount = 0;
                int heapSize = 0;
                siteRem[startIdx] = startBudget;
                siteTouched[siteTouchCount++] = startIdx;
                heapSize = push(heapCell, heapRem, heapSize, startIdx, startBudget);

                while (heapSize > 0) {
                    int idx = heapCell[0];
                    int rem = heapRem[0];
                    heapSize--;
                    if (heapSize > 0) {
                        siftDown(heapCell, heapRem, heapSize, 0, heapCell[heapSize], heapRem[heapSize]);
                    }
                    if (rem < siteRem[idx])
                        continue;
                    int cx = idx % size;
                    int cz = idx / size;
                    for (int d = 0; d < 8; d++) {
                        int nx = cx + DX[d];
                        int nz = cz + DZ[d];
                        if (nx < 0 || nx >= size || nz < 0 || nz >= size)
                            continue;
                        int nIdx = nz * size + nx;
                        int mult = localMult[nIdx];
                        if (mult < 0)
                            continue;
                        int stepCost = Math.max(10, (BASE_COST[d] * mult) / 10);
                        int nextRem = rem - stepCost;
                        if (nextRem < minStop || nextRem <= siteRem[nIdx])
                            continue;
                        if (siteRem[nIdx] < 0)
                            siteTouched[siteTouchCount++] = nIdx;
                        siteRem[nIdx] = nextRem;
                        if (heapSize == heapCell.length) {
                            heapCell = Arrays.copyOf(heapCell, heapCell.length * 2);
                            heapRem = Arrays.copyOf(heapRem, heapRem.length * 2);
                        }
                        heapSize = push(heapCell, heapRem, heapSize, nIdx, nextRem);
                    }
                }

                for (int k = 0; k < siteTouchCount; k++) {
                    int idx = siteTouched[k];
                    int r = siteRem[idx];
                    siteRem[idx] = -1;
                    if (multi) {
                        if (ownerSum[idx] == 0)
                            ownerTouched[ownerTouchCount++] = idx;
                        ownerSum[idx] += r;
                    } else if (r > winScore[idx]
                            || (r == winScore[idx] && (winOwner[idx] == 0 || ownerId < winOwner[idx]))) {
                        winScore[idx] = r;
                        winOwner[idx] = ownerId;
                    }
                }
            }

            if (multi) {
                for (int k = 0; k < ownerTouchCount; k++) {
                    int idx = ownerTouched[k];
                    int score = ownerSum[idx];
                    ownerSum[idx] = 0;
                    if (score >= CLAIM_THRESHOLD && (score > winScore[idx]
                            || (score == winScore[idx] && (winOwner[idx] == 0 || ownerId < winOwner[idx])))) {
                        winScore[idx] = score;
                        winOwner[idx] = ownerId;
                    }
                }
            }
        }

        closeInteriorPockets(winOwner, localMult, size);

        short[] ownerOut = new short[cellsPerSide * cellsPerSide];
        byte[] borderOut = new byte[cellsPerSide * cellsPerSide];
        boolean anyOwned = false;
        for (int r = 0; r < cellsPerSide; r++) {
            int lr = r + MARGIN_CELLS;
            int localRow = lr * size;
            int outRow = r * cellsPerSide;
            for (int c = 0; c < cellsPerSide; c++) {
                int lc = c + MARGIN_CELLS;
                short o = winOwner[localRow + lc];
                if (o == 0)
                    continue;
                anyOwned = true;
                ownerOut[outRow + c] = o;
                byte mask = 0;
                if (winOwner[localRow - size + lc] != o)
                    mask |= BORDER_N;
                if (winOwner[localRow + size + lc] != o)
                    mask |= BORDER_S;
                if (winOwner[localRow + lc - 1] != o)
                    mask |= BORDER_W;
                if (winOwner[localRow + lc + 1] != o)
                    mask |= BORDER_E;
                borderOut[outRow + c] = mask;
            }
        }
        return anyOwned ? new InfluenceTile(ownerOut, borderOut, false) : EMPTY;
    }

    /** Gently fills tiny unclaimed land pockets surrounded by the same kingdom without crossing oceans. */
    private static void closeInteriorPockets(short[] winOwner, byte[] localMult, int size) {
        int[] stagedIdx = new int[256];
        short[] stagedOwner = new short[256];
        short[] neighborOwners = new short[8];
        for (int pass = 0; pass < 2; pass++) {
            int stagedCount = 0;
            for (int lz = 1; lz < size - 1; lz++) {
                int row = lz * size;
                for (int lx = 1; lx < size - 1; lx++) {
                    int idx = row + lx;
                    if (winOwner[idx] != 0 || localMult[idx] < 0)
                        continue;
                    int nonZero = 0;
                    for (int d = 0; d < 8; d++) {
                        short no = winOwner[(lz + DZ[d]) * size + (lx + DX[d])];
                        if (no != 0)
                            neighborOwners[nonZero++] = no;
                    }
                    if (nonZero < 3)
                        continue;
                    short chosen = 0;
                    int bestTotal = 0;
                    int bestCard = 0;
                    for (int i = 0; i < nonZero; i++) {
                        short cand = neighborOwners[i];
                        if (cand == chosen)
                            continue;
                        int card = 0;
                        if (winOwner[idx - size] == cand) card++;
                        if (winOwner[idx + size] == cand) card++;
                        if (winOwner[idx - 1] == cand) card++;
                        if (winOwner[idx + 1] == cand) card++;
                        int tot = 0;
                        for (int j = 0; j < nonZero; j++) {
                            if (neighborOwners[j] == cand)
                                tot++;
                        }
                        if (card >= 3 || tot >= 5) {
                            if (chosen == 0 || tot > bestTotal || (tot == bestTotal && card > bestCard)
                                    || (tot == bestTotal && card == bestCard && cand < chosen)) {
                                chosen = cand;
                                bestTotal = tot;
                                bestCard = card;
                            }
                        }
                    }
                    if (chosen != 0) {
                        if (stagedCount == stagedIdx.length) {
                            stagedIdx = Arrays.copyOf(stagedIdx, stagedIdx.length * 2);
                            stagedOwner = Arrays.copyOf(stagedOwner, stagedOwner.length * 2);
                        }
                        stagedIdx[stagedCount] = idx;
                        stagedOwner[stagedCount] = chosen;
                        stagedCount++;
                    }
                }
            }
            if (stagedCount == 0)
                break;
            for (int i = 0; i < stagedCount; i++) {
                winOwner[stagedIdx[i]] = stagedOwner[i];
            }
        }
    }

    private static int push(int[] heapCell, int[] heapRem, int size, int cell, int rem) {
        int i = size;
        while (i > 0) {
            int parent = (i - 1) >>> 1;
            if (heapRem[parent] >= rem)
                break;
            heapCell[i] = heapCell[parent];
            heapRem[i] = heapRem[parent];
            i = parent;
        }
        heapCell[i] = cell;
        heapRem[i] = rem;
        return size + 1;
    }

    private static void siftDown(int[] heapCell, int[] heapRem, int size, int index, int cell, int rem) {
        int i = index;
        int half = size >>> 1;
        while (i < half) {
            int child = (i << 1) + 1;
            int childRem = heapRem[child];
            int right = child + 1;
            if (right < size && heapRem[right] > childRem) {
                child = right;
                childRem = heapRem[right];
            }
            if (rem >= childRem)
                break;
            heapCell[i] = heapCell[child];
            heapRem[i] = childRem;
            i = child;
        }
        heapCell[i] = cell;
        heapRem[i] = rem;
    }
}
