package com.millenairekingdoms.atlas;

import java.util.Locale;
import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BiomeTags;
import net.minecraft.world.level.biome.Biome;

/**
 * Lightweight representative biome-terrain sampler for the Political Atlas.
 * Reads generator noise directly without loading or touching any chunks.
 */
public final class AtlasTerrain {
    public static final int MIN_STEP = 4;
    public static final int MAX_STEP = 4096;
    public static final int MAX_COLS = 96;
    public static final int MAX_ROWS = 96;
    public static final int MAX_CELLS = 9216;
    public static final int MAX_COORD = 30_000_000;
    public static final int FIXED_TILE_STEP = 16;
    public static final int FIXED_TILE_CELLS = 96;
    public static final int FIXED_TILE_BLOCKS = FIXED_TILE_STEP * FIXED_TILE_CELLS;

    public static final byte UNKNOWN = 0;
    public static final byte DEEP_OCEAN = 1;
    public static final byte OCEAN = 2;
    public static final byte RIVER = 3;
    public static final byte BEACH = 4;
    public static final byte PLAINS = 5;
    public static final byte FOREST = 6;
    public static final byte TAIGA = 7;
    public static final byte JUNGLE = 8;
    public static final byte SAVANNA = 9;
    public static final byte SWAMP = 10;
    public static final byte DESERT = 11;
    public static final byte BADLANDS = 12;
    public static final byte MOUNTAIN = 13;
    public static final byte SNOW = 14;
    public static final byte ICE = 15;
    public static final byte NETHER = 16;
    public static final byte END = 17;

    private static final int[] PALETTE = {
            0xFFCEC29E, // UNKNOWN (parchment)
            0xFF5D8AA8, // DEEP_OCEAN
            0xFF74A0BC, // OCEAN
            0xFF7FAFD0, // RIVER
            0xFFDDCFA0, // BEACH
            0xFFA8C67F, // PLAINS
            0xFF6B9456, // FOREST
            0xFF5C8265, // TAIGA
            0xFF538A46, // JUNGLE
            0xFFBCB46E, // SAVANNA
            0xFF788B63, // SWAMP
            0xFFDCC383, // DESERT
            0xFFC68A62, // BADLANDS
            0xFF9C988A, // MOUNTAIN
            0xFFDFDFD6, // SNOW
            0xFFA9CED6, // ICE
            0xFF8C5349, // NETHER
            0xFFB4AC88  // END
    };

    private AtlasTerrain() {}

    public static int paletteSize() {
        return PALETTE.length;
    }

    public static int color(byte id) {
        return id >= 0 && id < PALETTE.length ? PALETTE[id] : PALETTE[UNKNOWN];
    }

    /** Classifies any vanilla or modded biome into a parchment-friendly terrain color category. */
    public static byte classify(Holder<Biome> biome) {
        if (biome == null)
            return UNKNOWN;
        float temp = biome.value().getBaseTemperature();
        String path = biome.unwrapKey()
                .map(k -> k.location().getPath().toLowerCase(Locale.ROOT))
                .orElse("");

        if (biome.is(BiomeTags.IS_DEEP_OCEAN))
            return (temp < 0.05f || path.contains("frozen")) ? ICE : DEEP_OCEAN;
        if (biome.is(BiomeTags.IS_OCEAN))
            return (temp < 0.05f || path.contains("frozen")) ? ICE : OCEAN;
        if (biome.is(BiomeTags.IS_RIVER))
            return (temp < 0.05f || path.contains("frozen")) ? ICE : RIVER;
        if (biome.is(BiomeTags.IS_BEACH))
            return BEACH;
        if (biome.is(BiomeTags.IS_NETHER))
            return NETHER;
        if (biome.is(BiomeTags.IS_END))
            return END;
        if (biome.is(BiomeTags.IS_BADLANDS))
            return BADLANDS;
        if (biome.is(BiomeTags.IS_JUNGLE))
            return JUNGLE;
        if (biome.is(BiomeTags.IS_TAIGA))
            return temp < 0.0f ? SNOW : TAIGA;
        if (biome.is(BiomeTags.IS_FOREST))
            return FOREST;
        if (biome.is(BiomeTags.IS_SAVANNA))
            return SAVANNA;
        if (biome.is(BiomeTags.IS_MOUNTAIN))
            return temp < 0.15f ? SNOW : MOUNTAIN;

        if (path.contains("swamp") || path.contains("mangrove"))
            return SWAMP;
        if (path.contains("desert"))
            return DESERT;
        if (path.contains("ice") || path.contains("frozen"))
            return ICE;
        if (path.contains("snow") || path.contains("grove"))
            return SNOW;
        if (path.contains("mountain") || path.contains("peak") || path.contains("hill")
                || path.contains("cliff") || path.contains("stony"))
            return MOUNTAIN;
        if (path.contains("meadow") || path.contains("plains") || path.contains("flower")
                || path.contains("sunflower") || path.contains("cherry"))
            return PLAINS;

        if (temp <= 0.15f)
            return SNOW;
        if (temp >= 1.5f && !biome.value().hasPrecipitation())
            return DESERT;
        if (temp >= 1.0f)
            return SAVANNA;
        return PLAINS;
    }

    /**
     * Samples a bounded grid described by "minX,minZ,step,cols,rows" directly from biome noise.
     * Never forces or loads any chunks.
     */
    public static CompoundTag sample(ServerLevel level, String spec) {
        if (spec == null || spec.isEmpty())
            throw new IllegalArgumentException("Terrain spec is required");
        String[] parts = spec.split(",", -1);
        if (parts.length != 5)
            throw new IllegalArgumentException("Invalid terrain spec format");
        int minX;
        int minZ;
        int step;
        int cols;
        int rows;
        try {
            minX = Integer.parseInt(parts[0]);
            minZ = Integer.parseInt(parts[1]);
            step = Integer.parseInt(parts[2]);
            cols = Integer.parseInt(parts[3]);
            rows = Integer.parseInt(parts[4]);
        } catch (NumberFormatException bad) {
            throw new IllegalArgumentException("Invalid terrain spec numbers", bad);
        }
        if (step < MIN_STEP || step > MAX_STEP)
            throw new IllegalArgumentException("Terrain step out of bounds");
        if (cols < 1 || cols > MAX_COLS || rows < 1 || rows > MAX_ROWS || cols * rows > MAX_CELLS)
            throw new IllegalArgumentException("Terrain grid size out of bounds");
        if (Math.abs((long) minX) > MAX_COORD || Math.abs((long) minZ) > MAX_COORD)
            throw new IllegalArgumentException("Terrain origin out of bounds");

        var source = level.getChunkSource().getGenerator().getBiomeSource();
        var sampler = level.getChunkSource().randomState().sampler();
        int sampleY = Math.max(level.getMinBuildHeight(), Math.min(level.getMaxBuildHeight() - 1,
                level.getSeaLevel() + 8));
        int qy = QuartPos.fromBlock(sampleY);
        int half = step >> 1;

        byte[] cells = new byte[cols * rows];
        for (int r = 0; r < rows; r++) {
            int bz = minZ + r * step + half;
            int qz = QuartPos.fromBlock(bz);
            int rowOffset = r * cols;
            for (int c = 0; c < cols; c++) {
                int bx = minX + c * step + half;
                cells[rowOffset + c] = classify(source.getNoiseBiome(QuartPos.fromBlock(bx), qy, qz, sampler));
            }
        }

        CompoundTag out = new CompoundTag();
        out.putInt("minX", minX);
        out.putInt("minZ", minZ);
        out.putInt("step", step);
        out.putInt("cols", cols);
        out.putInt("rows", rows);
        out.putByteArray("cells", cells);
        return out;
    }
}
