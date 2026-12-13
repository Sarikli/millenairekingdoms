package com.millenairekingdoms.roads;

import com.millenairekingdoms.roads.RoadPlanner.BiomeQuery;
import com.millenairekingdoms.roads.RoadPlanner.EdgeMatch;
import com.millenairekingdoms.roads.RoadPlanner.ExistingRoadQuery;
import com.millenairekingdoms.roads.RoadPlanner.FootprintQuery;
import com.millenairekingdoms.roads.RoadPlanner.HeightQuery;
import com.millenairekingdoms.roads.RoadSavedData.Waypoint;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.Holder;
import net.minecraft.tags.BiomeTags;
import net.minecraft.world.level.biome.Biome;

/**
 * Dry-land organic Perlin curvature, Catmull-Rom cubic spline smoothing, and existing-road span assembly for
 * {@link RoadPlanner}. Keeps water/river spans uncurved and enforces strict ocean and village-boundary exclusions.
 */
final class RoadPathSmoother {
    private RoadPathSmoother() {}

    static List<Waypoint> assembleWithExistingRoads(List<Waypoint> rawPath, int gridStep, long seed,
            BiomeQuery biomeQuery, HeightQuery heightQuery, FootprintQuery fp, ExistingRoadQuery existingRoads,
            int snapRadius, int minStepDelta, int maxStepDelta) {
        if (rawPath.size() < 2)
            return null;
        int mCount = rawPath.size() - 1;
        EdgeMatch[] matches = new EdgeMatch[mCount];
        int prevSeg = -1;
        boolean anyMatch = false;
        for (int k = 0; k < mCount; k++) {
            Waypoint a = rawPath.get(k);
            Waypoint b = rawPath.get(k + 1);
            if (k == mCount - 1 && Math.hypot(b.x() - a.x(), b.z() - a.z()) < minStepDelta) {
                continue;
            }
            EdgeMatch m = existingRoads.matchEdge(
                    a.x(), a.z(), b.x(), b.z(), snapRadius, minStepDelta, maxStepDelta, prevSeg);
            if (m != null) {
                matches[k] = m;
                prevSeg = m.segmentIndex();
                anyMatch = true;
            } else {
                prevSeg = -1;
            }
        }
        if (!anyMatch)
            return null;

        List<Waypoint> assembled = new ArrayList<>();
        assembled.add(rawPath.getFirst());
        int k = 0;
        while (k < mCount) {
            if (matches[k] != null) {
                int runStart = k;
                while (k < mCount && matches[k] != null)
                    k++;
                int runEnd = k - 1;
                EdgeMatch prevMatch = null;
                for (int e = runStart; e <= runEnd; e++) {
                    EdgeMatch m = matches[e];
                    List<Waypoint> segSteps = existingRoads.segmentSteps(m.segmentIndex());
                    if (segSteps.isEmpty())
                        continue;
                    int fromIdx = (e > runStart && prevMatch != null && m.segmentIndex() == prevMatch.segmentIndex())
                            ? prevMatch.endStep()
                            : m.startStep();
                    appendStepRange(assembled, segSteps, fromIdx, m.endStep());
                    prevMatch = m;
                }
            } else {
                int runStart = k;
                while (k < mCount && matches[k] == null)
                    k++;
                int runEnd = k - 1;
                Waypoint startAnchor = assembled.getLast();
                Waypoint endAnchor;
                if (runEnd + 1 < mCount) {
                    EdgeMatch nextMatch = matches[runEnd + 1];
                    List<Waypoint> nextSeg = existingRoads.segmentSteps(nextMatch.segmentIndex());
                    endAnchor = !nextSeg.isEmpty() ? nextSeg.get(nextMatch.startStep()) : rawPath.get(runEnd + 1);
                } else {
                    endAnchor = rawPath.getLast();
                }

                List<Waypoint> freePts = new ArrayList<>((runEnd - runStart) + 2);
                freePts.add(startAnchor);
                for (int v = runStart + 1; v <= runEnd; v++) {
                    RoadPlanner.appendUniqueWaypoint(freePts, rawPath.get(v));
                }
                RoadPlanner.appendUniqueWaypoint(freePts, endAnchor);

                List<Waypoint> subPath = smoothFreeRun(
                        freePts, gridStep, seed ^ runStart, biomeQuery, heightQuery, fp, existingRoads);
                for (Waypoint w : subPath) {
                    RoadPlanner.appendUniqueWaypoint(assembled, w);
                }
            }
        }
        RoadPlanner.appendUniqueWaypoint(assembled, rawPath.getLast());
        return assembled;
    }

    static void appendStepRange(List<Waypoint> out, List<Waypoint> segSteps, int fromIdx, int toIdx) {
        if (segSteps.isEmpty())
            return;
        int clampedFrom = Math.clamp(fromIdx, 0, segSteps.size() - 1);
        int clampedTo = Math.clamp(toIdx, 0, segSteps.size() - 1);
        int dir = Integer.compare(clampedTo, clampedFrom);
        for (int idx = clampedFrom; ; idx += dir) {
            RoadPlanner.appendUniqueWaypoint(out, segSteps.get(idx));
            if (idx == clampedTo)
                break;
        }
    }

    private static List<Waypoint> smoothFreeRun(List<Waypoint> freePts, int gridStep, long seed,
            BiomeQuery biomeQuery, HeightQuery heightQuery, FootprintQuery fp, ExistingRoadQuery existingRoads) {
        if (freePts.size() < 2)
            return freePts;
        Waypoint first = freePts.getFirst();
        Waypoint last = freePts.getLast();
        boolean allowBend = Math.hypot((double) last.x() - first.x(), (double) last.z() - first.z()) >= 24.0;
        return smoothPath(freePts, gridStep, seed, biomeQuery, heightQuery, fp, existingRoads, allowBend);
    }

    static List<Waypoint> smoothPath(List<Waypoint> rawPts, int gridStep, long seed,
            BiomeQuery biomeQuery, HeightQuery heightQuery, FootprintQuery fp, ExistingRoadQuery existingRoads,
            boolean allowBend) {
        if (rawPts.size() < 2)
            return rawPts;
        ExistingRoadQuery er = existingRoads == null ? ExistingRoadQuery.NONE : existingRoads;
        List<Waypoint> rawSteps = RoadPlanner.rasterize8Connected(rawPts);
        int baseFootprint = fp != FootprintQuery.NONE ? RoadPlanner.footprintIntrusion(rawSteps, fp) : 0;
        int baseWater = RoadPlanner.waterSteps(rawSteps, heightQuery);

        List<Waypoint> bent = allowBend
                ? applyOrganicBend(rawPts, gridStep, seed, biomeQuery, heightQuery, fp, er)
                : rawPts;
        List<Waypoint> tier1 = catmullRomSmooth(bent, gridStep, biomeQuery, heightQuery, fp, er);
        if (isAcceptableSmooth(tier1, baseFootprint, baseWater, biomeQuery, heightQuery, fp))
            return tier1;

        if (allowBend) {
            List<Waypoint> tier2 = catmullRomSmooth(rawPts, gridStep, biomeQuery, heightQuery, fp, er);
            if (isAcceptableSmooth(tier2, baseFootprint, baseWater, biomeQuery, heightQuery, fp))
                return tier2;
        }
        return rawPts;
    }

    private static boolean isAcceptableSmooth(List<Waypoint> candidate, int baseFootprint, int baseWater,
            BiomeQuery biomeQuery, HeightQuery heightQuery, FootprintQuery fp) {
        if (!RoadPlanner.isRouteOceanFree(candidate, biomeQuery))
            return false;
        List<Waypoint> smoothSteps = RoadPlanner.rasterize8Connected(candidate);
        if (!RoadPlanner.isRouteOceanFree(smoothSteps, biomeQuery))
            return false;
        if (fp != FootprintQuery.NONE && RoadPlanner.footprintIntrusion(smoothSteps, fp) > baseFootprint)
            return false;
        return RoadPlanner.waterSteps(smoothSteps, heightQuery) <= baseWater + 3;
    }

    private static List<Waypoint> applyOrganicBend(
            List<Waypoint> raw, int gridStep, long seed, BiomeQuery biomeQuery, HeightQuery heightQuery,
            FootprintQuery footprint, ExistingRoadQuery existingRoads) {
        if (raw.size() < 2)
            return raw;
        if (raw.size() == 2) {
            Waypoint a = raw.getFirst();
            Waypoint b = raw.getLast();
            if (Math.hypot((double) b.x() - a.x(), (double) b.z() - a.z()) < 24.0)
                return raw;
        }
        FootprintQuery fp = footprint == null ? FootprintQuery.NONE : footprint;
        List<Waypoint> ctrl = new ArrayList<>();
        ctrl.add(raw.getFirst());
        int spacing = Math.max(12, gridStep * 2);
        Waypoint last = raw.getFirst();
        for (int i = 1; i < raw.size() - 1; i++) {
            Waypoint w = raw.get(i);
            Waypoint next = raw.get(i + 1);
            int midX = (last.x() + next.x()) / 2;
            int midZ = (last.z() + next.z()) / 2;
            boolean protectsFootprint = fp != FootprintQuery.NONE
                    && fp.blocked(midX, midZ) && !fp.blocked(w.x(), w.z());
            boolean protectsWater = heightQuery.waterDepthAt(midX, midZ) > 0
                    && heightQuery.waterDepthAt(w.x(), w.z()) == 0;
            if (Math.hypot(w.x() - last.x(), w.z() - last.z()) >= spacing || protectsFootprint || protectsWater) {
                ctrl.add(w);
                last = w;
            }
        }
        ctrl.add(raw.getLast());
        if (ctrl.size() <= 2) {
            Waypoint a = ctrl.getFirst();
            Waypoint b = ctrl.getLast();
            ctrl = List.of(a, new Waypoint((a.x() + b.x()) / 2, (a.z() + b.z()) / 2), b);
        }

        List<Waypoint> bent = new ArrayList<>(ctrl.size());
        bent.add(ctrl.getFirst());
        double amplitude = Math.max(5.0, Math.min(18.0, gridStep * 1.1));
        int maxBendDeltaY = Math.max(3, gridStep / 2);
        for (int i = 1; i < ctrl.size() - 1; i++) {
            Waypoint prev = ctrl.get(i - 1);
            Waypoint curr = ctrl.get(i);
            Waypoint next = ctrl.get(i + 1);
            double dx = next.x() - prev.x();
            double dz = next.z() - prev.z();
            double len = Math.hypot(dx, dz);
            if (len < 1.0) {
                bent.add(curr);
                continue;
            }
            double px = -dz / len;
            double pz = dx / len;
            double envelope = Math.sin(Math.PI * i / (ctrl.size() - 1));
            double wave = (RoadPlanner.perlin01(curr.x() * 0.015, curr.z() * 0.015, seed ^ 0x9E3779B97F4A7C15L) - 0.5) * 2.0;
            if (Math.abs(wave) < 0.35)
                wave = wave >= 0.0 ? 0.55 : -0.55;
            int bx = (int) Math.round(curr.x() + px * amplitude * wave * envelope);
            int bz = (int) Math.round(curr.z() + pz * amplitude * wave * envelope);

            boolean currWet = heightQuery.waterDepthAt(curr.x(), curr.z()) > 0;
            boolean prevWet = heightQuery.waterDepthAt(prev.x(), prev.z()) > 0;
            boolean nextWet = heightQuery.waterDepthAt(next.x(), next.z()) > 0;
            Holder<Biome> origBiome = biomeQuery.biomeAt(curr.x(), curr.z());
            if (currWet || prevWet || nextWet || origBiome.is(BiomeTags.IS_RIVER)) {
                bent.add(curr);
                continue;
            }
            Holder<Biome> bentBiome = biomeQuery.biomeAt(bx, bz);
            int origY = heightQuery.heightAt(curr.x(), curr.z());
            int bentY = heightQuery.heightAt(bx, bz);
            boolean safeTerrain = Math.abs(bentY - origY) <= maxBendDeltaY
                    && (!RoadPlanner.isMountainOrAlpineBiome(bentBiome) || RoadPlanner.isMountainOrAlpineBiome(origBiome))
                    && (!bentBiome.is(BiomeTags.IS_HILL) || origBiome.is(BiomeTags.IS_HILL));
            boolean bentIntoWater = heightQuery.waterDepthAt(bx, bz) > 0;
            Waypoint prevAccepted = bent.getLast();
            boolean footprintSafe = fp == FootprintQuery.NONE
                    || (!fp.blocked(bx, bz)
                            && RoadPlanner.isSegmentFootprintFree(prevAccepted.x(), prevAccepted.z(), bx, bz, fp)
                            && RoadPlanner.isSegmentFootprintFree(bx, bz, next.x(), next.z(), fp));
            boolean roadOverlapSafe = existingRoads == ExistingRoadQuery.NONE
                    || existingRoads.isNearPoint(curr.x(), curr.z(), 4)
                    || !existingRoads.isNearPoint(bx, bz, 6);
            if (safeTerrain && !bentIntoWater && !RoadPlanner.isOceanBiome(bentBiome) && footprintSafe
                    && roadOverlapSafe && !bentBiome.is(BiomeTags.IS_RIVER)) {
                bent.add(new Waypoint(bx, bz));
            } else {
                bent.add(curr);
            }
        }
        bent.add(ctrl.getLast());
        return bent;
    }

    private static List<Waypoint> catmullRomSmooth(List<Waypoint> pts, int gridStep,
            BiomeQuery biomeQuery, HeightQuery heightQuery, FootprintQuery footprint,
            ExistingRoadQuery existingRoads) {
        if (pts.size() <= 2)
            return pts;
        FootprintQuery fp = footprint == null ? FootprintQuery.NONE : footprint;
        List<Waypoint> out = new ArrayList<>();
        out.add(pts.getFirst());

        for (int i = 0; i < pts.size() - 1; i++) {
            Waypoint p0 = i > 0 ? pts.get(i - 1) : pts.get(0);
            Waypoint p1 = pts.get(i);
            Waypoint p2 = pts.get(i + 1);
            Waypoint p3 = i + 2 < pts.size() ? pts.get(i + 2) : pts.get(pts.size() - 1);

            int midX = (p1.x() + p2.x()) / 2;
            int midZ = (p1.z() + p2.z()) / 2;
            boolean chordHasWater = heightQuery.waterDepthAt(p1.x(), p1.z()) > 0
                    || heightQuery.waterDepthAt(p2.x(), p2.z()) > 0
                    || heightQuery.waterDepthAt(midX, midZ) > 0;
            boolean chordHasRiver = biomeQuery.biomeAt(p1.x(), p1.z()).is(BiomeTags.IS_RIVER)
                    || biomeQuery.biomeAt(p2.x(), p2.z()).is(BiomeTags.IS_RIVER)
                    || biomeQuery.biomeAt(midX, midZ).is(BiomeTags.IS_RIVER);

            if (chordHasWater || chordHasRiver) {
                if (out.getLast().x() != p2.x() || out.getLast().z() != p2.z())
                    out.add(p2);
                continue;
            }

            boolean chordInFootprint = fp != FootprintQuery.NONE
                    && (fp.blocked(p1.x(), p1.z()) || fp.blocked(p2.x(), p2.z()) || fp.blocked(midX, midZ));
            boolean chordEndpointsOffExisting = existingRoads != ExistingRoadQuery.NONE
                    && !existingRoads.isNearPoint(p1.x(), p1.z(), 4)
                    && !existingRoads.isNearPoint(p2.x(), p2.z(), 4);

            double segDist = Math.hypot(p2.x() - p1.x(), p2.z() - p1.z());
            int subdivs = Math.max(2, (int) Math.ceil(segDist / Math.max(3, Math.min(6, gridStep))));

            List<Waypoint> sub = new ArrayList<>(subdivs);
            boolean safe = !chordInFootprint;
            Waypoint prevSample = p1;
            for (int s = 1; s <= subdivs && safe; s++) {
                double t = (double) s / subdivs;
                Waypoint w = evalCatmullRom(p0, p1, p2, p3, t);
                Holder<Biome> wb = biomeQuery.biomeAt(w.x(), w.z());
                if (RoadPlanner.isOceanBiome(wb)
                        || heightQuery.waterDepthAt(w.x(), w.z()) > 0
                        || wb.is(BiomeTags.IS_RIVER)
                        || (chordEndpointsOffExisting && existingRoads.isNearPoint(w.x(), w.z(), 4))
                        || (fp != FootprintQuery.NONE
                                && (fp.blocked(w.x(), w.z())
                                        || !RoadPlanner.isSegmentFootprintFree(
                                                prevSample.x(), prevSample.z(), w.x(), w.z(), fp)))) {
                    safe = false;
                    break;
                }
                sub.add(w);
                prevSample = w;
            }
            if (safe) {
                for (Waypoint w : sub) {
                    if (out.isEmpty() || out.getLast().x() != w.x() || out.getLast().z() != w.z())
                        out.add(w);
                }
            } else {
                if (out.getLast().x() != p2.x() || out.getLast().z() != p2.z())
                    out.add(p2);
            }
        }
        if (out.getLast().x() != pts.getLast().x() || out.getLast().z() != pts.getLast().z()) {
            out.add(pts.getLast());
        }
        return out;
    }

    private static Waypoint evalCatmullRom(Waypoint p0, Waypoint p1, Waypoint p2, Waypoint p3, double t) {
        double t2 = t * t;
        double t3 = t2 * t;
        double x = 0.5 * ((2.0 * p1.x())
                + (-p0.x() + p2.x()) * t
                + (2.0 * p0.x() - 5.0 * p1.x() + 4.0 * p2.x() - p3.x()) * t2
                + (-p0.x() + 3.0 * p1.x() - 3.0 * p2.x() + p3.x()) * t3);
        double z = 0.5 * ((2.0 * p1.z())
                + (-p0.z() + p2.z()) * t
                + (2.0 * p0.z() - 5.0 * p1.z() + 4.0 * p2.z() - p3.z()) * t2
                + (-p0.z() + 3.0 * p1.z() - 3.0 * p2.z() + p3.z()) * t3);
        return new Waypoint((int) Math.round(x), (int) Math.round(z));
    }
}
