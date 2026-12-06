package com.millenairekingdoms.roads;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import org.millenaire.building.BuildingInstance;
import org.millenaire.culture.ModCultures;
import org.millenaire.culture.VillageType;
import org.millenaire.village.Village;

/**
 * Flat 2D boundary footprint of Millénaire villages. Each village produces a solid axis-aligned boundary box
 * enclosing all of its buildings, internal path cells, symmetric perimeter wall/borderpost ring (closing the wide
 * gaps between border posts), and (when unwalled) its {@link VillageType#radius()} territory, inflated by a safety
 * margin. Built purely from saved village records, so it never loads or generates chunks.
 */
public final class VillageFootprint {
    /** Default margin (blocks) outside a village boundary (covers 3x3 road brush + 2-block shoulders + clearance). */
    public static final int DEFAULT_MARGIN = 4;
    private static final int FALLBACK_UNWALLED_RADIUS = 50;

    private final List<int[]> boxes;

    private VillageFootprint(List<int[]> boxes) {
        this.boxes = boxes;
    }

    public static VillageFootprint empty() {
        return new VillageFootprint(List.of());
    }

    public static VillageFootprint fromBoxes(Collection<int[]> boxes) {
        if (boxes == null || boxes.isEmpty())
            return empty();
        List<int[]> copy = new ArrayList<>(boxes.size());
        for (int[] b : boxes) {
            if (b != null && b.length >= 4)
                copy.add(new int[] { b[0], b[1], b[2], b[3] });
        }
        return copy.isEmpty() ? empty() : new VillageFootprint(List.copyOf(copy));
    }

    public static VillageFootprint of(Collection<Village> villages, int margin) {
        return of(villages, margin, false);
    }

    public static VillageFootprint of(Collection<Village> villages, int margin, boolean includeTypeRadius) {
        List<int[]> out = new ArrayList<>();
        if (villages != null) {
            for (Village v : villages) {
                int[] box = villageBoundaryBox(v, margin, includeTypeRadius);
                if (box != null)
                    out.add(box);
            }
        }
        return out.isEmpty() ? empty() : new VillageFootprint(List.copyOf(out));
    }

    /**
     * Computes the solid {@code {minX, minZ, maxX, maxZ}} territory box of {@code v}, closing all gaps between
     * border posts / walls and optionally including {@link VillageType#radius()} when no perimeter ring exists yet.
     */
    public static int[] villageBoundaryBox(Village v, int margin, boolean includeTypeRadius) {
        if (v == null)
            return null;
        BlockPos vc = v.getCenter();
        if (vc == null)
            return null;

        int minX = vc.getX();
        int maxX = vc.getX();
        int minZ = vc.getZ();
        int maxZ = vc.getZ();
        boolean hasPerimeter = false;
        int perimHalfSpan = 0;

        for (BuildingInstance b : v.getBuildings()) {
            int[] box = buildingBox(b);
            if (box == null)
                continue;
            minX = Math.min(minX, box[0]);
            minZ = Math.min(minZ, box[1]);
            maxX = Math.max(maxX, box[2]);
            maxZ = Math.max(maxZ, box[3]);
            if (isPerimeterStructure(b)) {
                hasPerimeter = true;
                int spanX = Math.max(Math.abs(box[0] - vc.getX()), Math.abs(box[2] - vc.getX()));
                int spanZ = Math.max(Math.abs(box[1] - vc.getZ()), Math.abs(box[3] - vc.getZ()));
                perimHalfSpan = Math.max(perimHalfSpan, Math.max(spanX, spanZ));
            }
        }

        var pathManager = v.getPathManager();
        if (pathManager != null) {
            int[] pathBounds = { minX, minZ, maxX, maxZ };
            pathManager.forEachPath((pos, lvl) -> {
                if (pos == null)
                    return;
                pathBounds[0] = Math.min(pathBounds[0], pos.getX());
                pathBounds[1] = Math.min(pathBounds[1], pos.getZ());
                pathBounds[2] = Math.max(pathBounds[2], pos.getX());
                pathBounds[3] = Math.max(pathBounds[3], pos.getZ());
            });
            minX = pathBounds[0];
            minZ = pathBounds[1];
            maxX = pathBounds[2];
            maxZ = pathBounds[3];
        }

        if (hasPerimeter && perimHalfSpan > 0) {
            minX = Math.min(minX, vc.getX() - perimHalfSpan);
            maxX = Math.max(maxX, vc.getX() + perimHalfSpan);
            minZ = Math.min(minZ, vc.getZ() - perimHalfSpan);
            maxZ = Math.max(maxZ, vc.getZ() + perimHalfSpan);
        } else if (includeTypeRadius) {
            int r = declaredRadius(v);
            minX = Math.min(minX, vc.getX() - r);
            maxX = Math.max(maxX, vc.getX() + r);
            minZ = Math.min(minZ, vc.getZ() - r);
            maxZ = Math.max(maxZ, vc.getZ() + r);
        }

        return new int[] { minX - margin, minZ - margin, maxX + margin, maxZ + margin };
    }

    public static int declaredRadius(Village v) {
        if (v == null || v.getVillageTypeId() == null)
            return FALLBACK_UNWALLED_RADIUS;
        VillageType vt = ModCultures.getVillageType(v.getVillageTypeId());
        if (vt != null && vt.radius() > 0)
            return vt.radius();
        return FALLBACK_UNWALLED_RADIUS;
    }

    public static boolean hasPerimeterStructures(Village v) {
        if (v == null)
            return false;
        for (BuildingInstance b : v.getBuildings()) {
            if (isPerimeterStructure(b))
                return true;
        }
        return false;
    }

    public static boolean isPerimeterStructure(BuildingInstance b) {
        if (b == null)
            return false;
        if (b.hasRuntimeTag("borderpostsign"))
            return true;
        ResourceLocation planSetId = b.getPlanSetId();
        ResourceLocation planId = b.getPlanId();
        String setPath = planSetId != null ? planSetId.getPath().toLowerCase(Locale.ROOT) : "";
        String planPath = planId != null ? planId.getPath().toLowerCase(Locale.ROOT) : "";
        if (setPath.contains("borderpost") || planPath.contains("borderpost")
                || setPath.contains("full_wall") || planPath.contains("full_wall")
                || setPath.endsWith("gateway") || planPath.contains("gateway")) {
            return true;
        }
        var set = planSetId != null ? ModCultures.getBuildingPlanSet(planSetId) : null;
        return set != null && (set.isBorderPost() || set.hasTag("borderpostsign"));
    }

    /** Returns {@code {minX, minZ, maxX, maxZ}} of a building in world coordinates, or {@code null}. */
    public static int[] buildingBox(BuildingInstance b) {
        if (b == null)
            return null;
        BlockPos origin = b.getOrigin();
        if (origin == null)
            return null;
        boolean hasBounds = b.getEffectiveWidth() > 0 && b.getEffectiveDepth() > 0;
        if (!hasBounds)
            return new int[] { origin.getX() - 1, origin.getZ() - 1, origin.getX() + 1, origin.getZ() + 1 };
        int minX = origin.getX() + b.getCachedMinX();
        int maxX = origin.getX() + b.getCachedMaxX();
        int minZ = origin.getZ() + b.getCachedMinZ();
        int maxZ = origin.getZ() + b.getCachedMaxZ();
        if (maxX < minX || maxZ < minZ)
            return new int[] { origin.getX() - 1, origin.getZ() - 1, origin.getX() + 1, origin.getZ() + 1 };
        return new int[] { minX, minZ, maxX, maxZ };
    }

    public boolean isEmpty() {
        return boxes.isEmpty();
    }

    public boolean contains(int x, int z) {
        for (int[] b : boxes) {
            if (x >= b[0] && x <= b[2] && z >= b[1] && z <= b[3])
                return true;
        }
        return false;
    }

    public static boolean boxContains(int[] box, int x, int z) {
        return box != null && x >= box[0] && x <= box[2] && z >= box[1] && z <= box[3];
    }

    /** Counts how many sampled points (every 2 blocks) of the straight segment fall inside the footprint. */
    public int insideSamples(int x0, int z0, int x1, int z1, int maxLength) {
        double dx = x1 - x0;
        double dz = z1 - z0;
        double len = Math.hypot(dx, dz);
        if (len < 1e-6)
            return contains(x0, z0) ? 1 : 0;
        double limit = Math.min(len, Math.max(1, maxLength));
        int count = 0;
        for (double t = 0.0; t <= limit; t += 2.0) {
            int x = (int) Math.round(x0 + dx * t / len);
            int z = (int) Math.round(z0 + dz * t / len);
            if (contains(x, z))
                count++;
        }
        return count;
    }
}
