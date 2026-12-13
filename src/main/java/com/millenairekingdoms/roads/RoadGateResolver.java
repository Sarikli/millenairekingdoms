package com.millenairekingdoms.roads;

import com.millenairekingdoms.economy.RoyalPrices;
import com.millenairekingdoms.roads.RoadSavedData.RoadSegment;
import com.millenairekingdoms.roads.RoadSavedData.Status;
import com.millenairekingdoms.roads.RoadSavedData.Waypoint;
import com.millenairekingdoms.roads.RoadService.GateEndpoint;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import org.millenaire.building.BuildingInstance;
import org.millenaire.culture.ModCultures;
import org.millenaire.village.Village;
import org.millenaire.village.VillageSavedData;

/**
 * Resolves where a Royal Road meets a village perimeter (border gates, border posts, outer path endpoints, or the
 * outer edge of the village boundary box) and assembles the corridor village-boundary exclusion footprint.
 */
final class RoadGateResolver {
    /** Straight approach length (blocks) between a village threshold and the open-country route. */
    private static final int APPROACH_LENGTH = 6;
    /** Extra blocks an approach may be extended so it leaves the village footprint before free routing starts. */
    private static final int MAX_APPROACH_EXTENSION = 64;
    /** Blocks of the straight line toward the other village inspected when scoring an endpoint. */
    private static final int SCORE_LOOKAHEAD = 96;

    private record Scored(GateEndpoint endpoint, double score) {}

    private RoadGateResolver() {}

    static boolean shouldUseEndpointTypeRadius(Village vA, Village vB) {
        if (vA == null || vB == null || vA.getCenter() == null || vB.getCenter() == null)
            return false;
        int rA = VillageFootprint.hasPerimeterStructures(vA) ? 0 : VillageFootprint.declaredRadius(vA);
        int rB = VillageFootprint.hasPerimeterStructures(vB) ? 0 : VillageFootprint.declaredRadius(vB);
        return RoyalPrices.horizontalDistance(vA.getCenter(), vB.getCenter()) > rA + rB + 24.0;
    }

    static boolean shouldUseSingleTypeRadius(Village village, BlockPos toward) {
        if (village == null || village.getCenter() == null || toward == null)
            return false;
        if (VillageFootprint.hasPerimeterStructures(village))
            return false;
        int r = VillageFootprint.declaredRadius(village);
        return RoyalPrices.horizontalDistance(village.getCenter(), toward) > r + 24.0;
    }

    static GateEndpoint resolveGateEndpoint(
            ServerLevel level, Village village, BlockPos toward, boolean includeTypeRadius) {
        VillageFootprint coreBorder = VillageFootprint.of(List.of(village), 0, includeTypeRadius);
        VillageFootprint footprint = VillageFootprint.of(
                List.of(village), VillageFootprint.DEFAULT_MARGIN, includeTypeRadius);
        GateEndpoint candidate = selectBaseGateEndpoint(village, toward, coreBorder, footprint);
        if (level != null) {
            GateEndpoint shared = findSharedExistingRoadExit(level, village, toward, coreBorder, footprint, candidate);
            if (shared != null)
                return shared;
        }
        return candidate;
    }

    private static GateEndpoint selectBaseGateEndpoint(
            Village village, BlockPos toward, VillageFootprint coreBorder, VillageFootprint footprint) {
        Scored best = bestBuildingEndpoint(village, toward, footprint, 1);
        if (best == null)
            best = bestBuildingEndpoint(village, toward, footprint, 2);
        if (best != null)
            return best.endpoint();

        Scored path = bestPathNetworkEndpoint(village, toward, coreBorder, footprint);
        Scored edge = footprintEdgeEndpoint(village, toward, coreBorder, footprint);
        if (path != null && (edge == null || path.score() <= edge.score() + 24.0))
            return path.endpoint();
        if (edge != null)
            return edge.endpoint();

        BlockPos vc = village.getCenter();
        int[] out = cardinalToward(toward.getX() - vc.getX(), toward.getZ() - vc.getZ());
        return new GateEndpoint(vc, vc.offset(out[0] * APPROACH_LENGTH, 0, out[1] * APPROACH_LENGTH));
    }

    /**
     * If this village already has an active or completed road exiting on the same side (within 50 degrees of the
     * target direction and within 36 blocks of the candidate threshold), reuse its exact boundary exit so two roads
     * never punch parallel overlapping roadbeds side-by-side right outside the village.
     */
    private static GateEndpoint findSharedExistingRoadExit(ServerLevel level, Village village, BlockPos toward,
            VillageFootprint coreBorder, VillageFootprint footprint, GateEndpoint candidate) {
        BlockPos vc = village.getCenter();
        if (vc == null)
            return null;
        double targetDx = (double) toward.getX() - vc.getX();
        double targetDz = (double) toward.getZ() - vc.getZ();
        double targetLen = Math.hypot(targetDx, targetDz);
        if (targetLen < 1e-6)
            return null;
        UUID vid = village.getId().uuid();
        RoadSavedData roadData = RoadSavedData.get(level);
        GateEndpoint best = null;
        double bestDist = Double.POSITIVE_INFINITY;

        for (RoadSegment seg : roadData.allSegments()) {
            if (seg == null || seg.status() == Status.CANCELLED || seg.steps().size() < 2)
                continue;
            boolean startsAtVillage = vid.equals(seg.villageA());
            boolean endsAtVillage = vid.equals(seg.villageB());
            List<Waypoint> oriented;
            if (startsAtVillage) {
                oriented = seg.steps();
            } else if (endsAtVillage) {
                oriented = RoadSavedData.orientedSteps(seg, vid);
            } else {
                continue;
            }

            int threshIdx = -1;
            int searchLimit = Math.min(oriented.size(), 96);
            for (int i = 0; i < searchLimit; i++) {
                Waypoint w = oriented.get(i);
                if (!coreBorder.contains(w.x(), w.z())) {
                    threshIdx = i;
                    break;
                }
            }
            if (threshIdx < 0)
                continue;
            Waypoint wThresh = oriented.get(threshIdx);
            double exitDx = (double) wThresh.x() - vc.getX();
            double exitDz = (double) wThresh.z() - vc.getZ();
            double exitLen = Math.hypot(exitDx, exitDz);
            if (exitLen < 1e-6)
                continue;
            double cos = (exitDx * targetDx + exitDz * targetDz) / (exitLen * targetLen);
            if (cos < 0.64)
                continue;
            double candDist = Math.hypot(
                    (double) wThresh.x() - candidate.thresholdPos().getX(),
                    (double) wThresh.z() - candidate.thresholdPos().getZ());
            if (candDist > 36.0)
                continue;

            int appIdx = threshIdx;
            int appLimit = Math.min(oriented.size() - 1, threshIdx + APPROACH_LENGTH + MAX_APPROACH_EXTENSION);
            while (appIdx < appLimit) {
                Waypoint w = oriented.get(appIdx);
                if (!footprint.contains(w.x(), w.z()) && appIdx - threshIdx >= APPROACH_LENGTH)
                    break;
                appIdx++;
            }
            Waypoint wApp = oriented.get(appIdx);
            if (footprint.contains(wApp.x(), wApp.z()))
                continue;
            if (candDist < bestDist) {
                bestDist = candDist;
                best = new GateEndpoint(
                        new BlockPos(wThresh.x(), vc.getY(), wThresh.z()),
                        new BlockPos(wApp.x(), vc.getY(), wApp.z()));
            }
        }
        return best;
    }

    private static Scored bestBuildingEndpoint(Village village, BlockPos toward, VillageFootprint footprint, int tier) {
        Scored best = null;
        BlockPos vc = village.getCenter();
        for (BuildingInstance b : village.getBuildings()) {
            if (!matchesEndpointTier(b, tier))
                continue;
            BlockPos origin = b.getOrigin();
            if (origin == null)
                continue;
            int[] box = VillageFootprint.buildingBox(b);
            int boxCenterX = (box[0] + box[2]) / 2;
            int boxCenterZ = (box[1] + box[3]) / 2;
            // A gate opens outward: away from the village center (falling back to the target direction).
            int radialX = boxCenterX - vc.getX();
            int radialZ = boxCenterZ - vc.getZ();
            if (radialX == 0 && radialZ == 0) {
                radialX = toward.getX() - boxCenterX;
                radialZ = toward.getZ() - boxCenterZ;
            }
            int[] out = cardinalToward(radialX, radialZ);
            BlockPos threshold = gateThreshold(village, b, box, origin, out);
            BlockPos approach = extendOutOfFootprint(threshold, out, footprint);
            double score = endpointScore(approach, out, toward, footprint);
            if (best == null || score < best.score())
                best = new Scored(new GateEndpoint(threshold, approach), score);
        }
        return best;
    }

    /**
     * Threshold on the gate's center axis, just outside the gate opening. The axis comes from the village's own
     * path cells running through the gate; without those, from the explicit path start or the gate box center.
     */
    private static BlockPos gateThreshold(Village village, BuildingInstance b, int[] box, BlockPos origin, int[] out) {
        boolean alongX = out[0] != 0;
        int sign = alongX ? out[0] : out[1];
        var manager = village.getPathManager();
        if (manager != null) {
            long[] acc = new long[3];
            int[] outer = { Integer.MIN_VALUE };
            manager.forEachPath((pos, lvl) -> {
                if (pos == null || pos.getX() < box[0] - 1 || pos.getX() > box[2] + 1 || pos.getZ() < box[1] - 1
                        || pos.getZ() > box[3] + 1)
                    return;
                int along = (alongX ? pos.getX() : pos.getZ()) * sign;
                acc[0] += alongX ? pos.getZ() : pos.getX();
                acc[1]++;
                outer[0] = Math.max(outer[0], along);
            });
            if (acc[1] > 0) {
                int lateral = (int) Math.round((double) acc[0] / acc[1]);
                int along = (outer[0] + 1) * sign;
                return alongX ? new BlockPos(along, origin.getY(), lateral) : new BlockPos(lateral, origin.getY(), along);
            }
        }
        int lateral;
        if (b.hasExplicitPathStartPos() && b.getPathStartPos() != null) {
            lateral = alongX ? b.getPathStartPos().getZ() : b.getPathStartPos().getX();
        } else {
            lateral = alongX ? (box[1] + box[3]) / 2 : (box[0] + box[2]) / 2;
        }
        return alongX
                ? new BlockPos(origin.getX() + out[0], origin.getY(), lateral)
                : new BlockPos(lateral, origin.getY(), origin.getZ() + out[1]);
    }

    /** Picks an outer village path cell only when it already reaches the village boundary facing the target. */
    private static Scored bestPathNetworkEndpoint(
            Village village, BlockPos toward, VillageFootprint coreBorder, VillageFootprint footprint) {
        var manager = village.getPathManager();
        if (manager == null)
            return null;
        BlockPos vc = village.getCenter();
        double dirX = toward.getX() - vc.getX();
        double dirZ = toward.getZ() - vc.getZ();
        double len = Math.hypot(dirX, dirZ);
        if (len < 1e-6)
            return null;
        double ux = dirX / len;
        double uz = dirZ / len;
        BlockPos[] bestPos = new BlockPos[1];
        double[] bestValue = { Double.NEGATIVE_INFINITY };
        manager.forEachPath((pos, levelValue) -> {
            if (pos == null)
                return;
            double rx = pos.getX() - vc.getX();
            double rz = pos.getZ() - vc.getZ();
            double along = rx * ux + rz * uz;
            double lateral = Math.abs(rx * uz - rz * ux);
            double value = along - 0.6 * lateral;
            if (value > bestValue[0]) {
                bestValue[0] = value;
                bestPos[0] = pos;
            }
        });
        BlockPos p = bestPos[0];
        if (p == null || bestValue[0] <= 0.0)
            return null;
        int[] out = cardinalToward(toward.getX() - p.getX(), toward.getZ() - p.getZ());
        BlockPos threshold = p.offset(out[0], 0, out[1]);
        if (coreBorder.contains(threshold.getX(), threshold.getZ()))
            return null;
        BlockPos approach = extendOutOfFootprint(threshold, out, footprint);
        return new Scored(new GateEndpoint(threshold, approach), endpointScore(approach, out, toward, footprint));
    }

    /** Leaves the village boundary along the straight line from the village center toward the other village. */
    private static Scored footprintEdgeEndpoint(
            Village village, BlockPos toward, VillageFootprint coreBorder, VillageFootprint footprint) {
        BlockPos vc = village.getCenter();
        double dx = toward.getX() - vc.getX();
        double dz = toward.getZ() - vc.getZ();
        double len = Math.hypot(dx, dz);
        if (len < 1e-6)
            return null;
        int[] out = cardinalToward((int) Math.round(dx), (int) Math.round(dz));
        int limit = (int) Math.min(len, 256);
        for (int t = 0; t <= limit; t++) {
            int x = (int) Math.round(vc.getX() + dx * t / len);
            int z = (int) Math.round(vc.getZ() + dz * t / len);
            if (!coreBorder.contains(x, z)) {
                BlockPos threshold = new BlockPos(x, vc.getY(), z);
                BlockPos approach = extendOutOfFootprint(threshold, out, footprint);
                return new Scored(new GateEndpoint(threshold, approach),
                        endpointScore(approach, out, toward, footprint));
            }
        }
        return null;
    }

    /** Lower is better: distance plus heavy penalties for crossing the village or facing away from the target. */
    private static double endpointScore(BlockPos approach, int[] out, BlockPos toward, VillageFootprint footprint) {
        double dx = toward.getX() - approach.getX();
        double dz = toward.getZ() - approach.getZ();
        double dist = Math.hypot(dx, dz);
        double score = dist;
        score += 30.0 * footprint.insideSamples(approach.getX(), approach.getZ(), toward.getX(), toward.getZ(),
                SCORE_LOOKAHEAD);
        if (dist > 1e-6) {
            double facing = (out[0] * dx + out[1] * dz) / dist;
            if (facing < 0.0)
                score += 80.0 * -facing;
        }
        return score;
    }

    /** Standard 6-block approach, extended (straight) until it is outside the village footprint. */
    private static BlockPos extendOutOfFootprint(BlockPos threshold, int[] out, VillageFootprint footprint) {
        int length = APPROACH_LENGTH;
        while (length < APPROACH_LENGTH + MAX_APPROACH_EXTENSION
                && footprint.contains(threshold.getX() + out[0] * length, threshold.getZ() + out[1] * length)) {
            length++;
        }
        return threshold.offset(out[0] * length, 0, out[1] * length);
    }

    private static int[] cardinalToward(int dx, int dz) {
        if (dx == 0 && dz == 0)
            return new int[] { 1, 0 };
        if (Math.abs(dx) >= Math.abs(dz))
            return new int[] { dx >= 0 ? 1 : -1, 0 };
        return new int[] { 0, dz >= 0 ? 1 : -1 };
    }

    /** Solid boundary footprint of every village near the corridor between two endpoints. */
    static VillageFootprint corridorFootprint(ServerLevel level, Village vA, Village vB,
            GateEndpoint epA, GateEndpoint epB, boolean useEndpointTypeRadius) {
        BlockPos a = epA.thresholdPos();
        BlockPos b = epB.thresholdPos();
        BlockPos appA = epA.approachPos();
        BlockPos appB = epB.approachPos();
        double pad = 480.0 + 180.0;
        int minX = Math.min(a.getX(), b.getX());
        int maxX = Math.max(a.getX(), b.getX());
        int minZ = Math.min(a.getZ(), b.getZ());
        int maxZ = Math.max(a.getZ(), b.getZ());
        UUID idA = vA.getId().uuid();
        UUID idB = vB.getId().uuid();
        List<int[]> boxes = new ArrayList<>();
        for (Village v : VillageSavedData.get(level).getVillageManager().getAllVillages()) {
            BlockPos c = v.getCenter();
            if (c == null)
                continue;
            if (c.getX() < minX - pad || c.getX() > maxX + pad || c.getZ() < minZ - pad || c.getZ() > maxZ + pad)
                continue;
            UUID vid = v.getId().uuid();
            if (vid.equals(idA) || vid.equals(idB)) {
                int[] box = VillageFootprint.villageBoundaryBox(
                        v, VillageFootprint.DEFAULT_MARGIN, useEndpointTypeRadius);
                if (box != null)
                    boxes.add(box);
            } else {
                int[] fullBox = VillageFootprint.villageBoundaryBox(v, VillageFootprint.DEFAULT_MARGIN, true);
                if (fullBox != null
                        && !VillageFootprint.boxContains(fullBox, appA.getX(), appA.getZ())
                        && !VillageFootprint.boxContains(fullBox, appB.getX(), appB.getZ())) {
                    boxes.add(fullBox);
                } else {
                    int[] hullBox = VillageFootprint.villageBoundaryBox(v, VillageFootprint.DEFAULT_MARGIN, false);
                    if (hullBox != null
                            && !VillageFootprint.boxContains(hullBox, appA.getX(), appA.getZ())
                            && !VillageFootprint.boxContains(hullBox, appB.getX(), appB.getZ())) {
                        boxes.add(hullBox);
                    }
                }
            }
        }
        return VillageFootprint.fromBoxes(boxes);
    }

    static boolean isGateOrBorderPost(BuildingInstance b) {
        return matchesEndpointTier(b, 1) || matchesEndpointTier(b, 2);
    }

    private static boolean matchesEndpointTier(BuildingInstance b, int tier) {
        if (b == null)
            return false;
        ResourceLocation planSetId = b.getPlanSetId();
        ResourceLocation planId = b.getPlanId();
        String setPath = planSetId != null ? planSetId.getPath().toLowerCase(Locale.ROOT) : "";
        String planPath = planId != null ? planId.getPath().toLowerCase(Locale.ROOT) : "";

        if (isExcludedPerimeterStructure(setPath) || isExcludedPerimeterStructure(planPath))
            return false;

        var set = planSetId != null ? ModCultures.getBuildingPlanSet(planSetId) : null;
        if (tier == 1) {
            return setPath.contains("borderpost_gate") || planPath.contains("borderpost_gate")
                    || setPath.contains("full_wall_gateway") || planPath.contains("full_wall_gateway")
                    || setPath.endsWith("gateway") || planPath.contains("gateway");
        }
        if (tier == 2) {
            if (b.hasRuntimeTag("borderpostsign"))
                return true;
            if (setPath.contains("borderpost") || planPath.contains("borderpost"))
                return true;
            return set != null && (set.isBorderPost() || set.hasTag("borderpostsign"));
        }
        if (tier == 3) {
            if (set != null && set.isTownHall())
                return true;
            return setPath.contains("townhall") || setPath.contains("chiefhouse")
                    || setPath.contains("fort") || setPath.contains("abbey");
        }
        return false;
    }

    private static boolean isExcludedPerimeterStructure(String path) {
        if (path == null || path.isEmpty())
            return false;
        return path.contains("corner") || path.contains("tower") || path.contains("watchtower")
                || path.contains("slope") || path.contains("cap") || path.contains("outpost")
                || path.equals("full_wall") || path.endsWith("/full_wall") || path.contains("/full_wall_a_");
    }
}
