package com.millenairekingdoms.roads;

import com.millenairekingdoms.roads.RoadPlanner.BiomeQuery;
import com.millenairekingdoms.roads.RoadPlanner.ExistingRoadQuery;
import com.millenairekingdoms.roads.RoadPlanner.FootprintQuery;
import com.millenairekingdoms.roads.RoadPlanner.HeightQuery;
import com.millenairekingdoms.roads.RoadSavedData.Waypoint;
import java.util.ArrayList;
import java.util.List;

/**
 * Post-processes planned 8-connected road routes so every water crossing (plus its shore abutments) runs along a
 * single straight cardinal axis (with a constant-step 45-degree fallback only when shores require it), absorbing any
 * lateral offset on dry land before/after the bridge.
 */
final class RoadBridgeStraightener {
    private record BridgeReplacement(int replaceFrom, int replaceTo, List<Waypoint> steps, int score) {}

    private RoadBridgeStraightener() {}

    static List<Waypoint> straightenWaterCrossings(List<Waypoint> steps, BiomeQuery biomeQuery,
            HeightQuery heightQuery, FootprintQuery fp, ExistingRoadQuery existingRoads, int maxBridgeWidth) {
        ExistingRoadQuery er = existingRoads == null ? ExistingRoadQuery.NONE : existingRoads;
        int n = steps.size();
        if (n < 5)
            return steps;
        boolean[] wet = new boolean[n];
        boolean anyWet = false;
        for (int i = 0; i < n; i++) {
            Waypoint w = steps.get(i);
            if (heightQuery.waterDepthAt(w.x(), w.z()) > 0) {
                wet[i] = true;
                anyWet = true;
            }
        }
        if (!anyWet)
            return steps;

        // Bridge narrow 1-3 block sandbars between adjacent water channels as one straight bridge.
        int idx = 0;
        while (idx < n) {
            if (!wet[idx]) {
                idx++;
                continue;
            }
            int nextDry = idx + 1;
            while (nextDry < n && wet[nextDry])
                nextDry++;
            int nextWet = nextDry;
            while (nextWet < n && !wet[nextWet] && nextWet - nextDry <= 3)
                nextWet++;
            if (nextWet < n && wet[nextWet] && nextWet - nextDry <= 3) {
                for (int fill = nextDry; fill < nextWet; fill++)
                    wet[fill] = true;
            }
            idx = nextDry;
        }

        List<int[]> runs = new ArrayList<>();
        int rIdx = 0;
        while (rIdx < n) {
            if (!wet[rIdx]) {
                rIdx++;
                continue;
            }
            int wStart = rIdx;
            while (rIdx + 1 < n && wet[rIdx + 1])
                rIdx++;
            int wEnd = rIdx;
            if (wStart >= 2 && wEnd <= n - 3) {
                runs.add(new int[] { wStart, wEnd });
            }
            rIdx++;
        }
        if (runs.isEmpty())
            return steps;

        List<Waypoint> out = new ArrayList<>(n + 16);
        int cursor = 0;
        for (int r = 0; r < runs.size(); r++) {
            int wStart = runs.get(r)[0];
            int wEnd = runs.get(r)[1];
            int minBefore = cursor;
            int maxAfter = (r + 1 < runs.size()) ? Math.max(wEnd + 1, runs.get(r + 1)[0] - 3) : n - 1;
            if (wStart <= minBefore || wEnd >= maxAfter)
                continue;

            int checkStart = Math.max(minBefore, wStart - 2);
            int checkEnd = Math.min(maxAfter, wEnd + 2);
            if (isReusingExistingBridge(steps, wStart, wEnd, er)
                    || isConstantCardinal(steps, checkStart, checkEnd)) {
                for (int k = cursor; k <= checkEnd; k++)
                    RoadPlanner.appendUniqueWaypoint(out, steps.get(k));
                cursor = checkEnd;
                continue;
            }

            BridgeReplacement rep = findStraightBridgeReplacement(
                    steps, wStart, wEnd, minBefore, maxAfter, biomeQuery, heightQuery, fp, er, maxBridgeWidth);
            if (rep != null) {
                for (int k = cursor; k <= rep.replaceFrom(); k++)
                    RoadPlanner.appendUniqueWaypoint(out, steps.get(k));
                for (int k = 1; k < rep.steps().size(); k++)
                    RoadPlanner.appendUniqueWaypoint(out, rep.steps().get(k));
                cursor = rep.replaceTo();
            }
        }
        for (int k = cursor; k < n; k++)
            RoadPlanner.appendUniqueWaypoint(out, steps.get(k));
        return out;
    }

    private static boolean isReusingExistingBridge(
            List<Waypoint> steps, int wStart, int wEnd, ExistingRoadQuery er) {
        if (er == ExistingRoadQuery.NONE)
            return false;
        for (int i = wStart; i <= wEnd; i++) {
            Waypoint w = steps.get(i);
            if (er.isNearPoint(w.x(), w.z(), 2))
                return true;
        }
        return false;
    }

    private static boolean isConstantCardinal(List<Waypoint> steps, int from, int to) {
        if (to - from < 1)
            return true;
        int dx0 = steps.get(from + 1).x() - steps.get(from).x();
        int dz0 = steps.get(from + 1).z() - steps.get(from).z();
        if (Math.abs(dx0) + Math.abs(dz0) != 1)
            return false;
        for (int i = from + 1; i < to; i++) {
            if (steps.get(i + 1).x() - steps.get(i).x() != dx0
                    || steps.get(i + 1).z() - steps.get(i).z() != dz0) {
                return false;
            }
        }
        return true;
    }

    private static BridgeReplacement findStraightBridgeReplacement(List<Waypoint> steps, int wStart, int wEnd,
            int minBefore, int maxAfter, BiomeQuery biomeQuery, HeightQuery heightQuery, FootprintQuery fp,
            ExistingRoadQuery er, int maxBridgeWidth) {
        int iEntry = Math.max(minBefore, wStart - 3);
        int iExit = Math.min(maxAfter, wEnd + 3);
        Waypoint pEntry = steps.get(iEntry);
        Waypoint pExit = steps.get(iExit);
        int rawDx = pExit.x() - pEntry.x();
        int rawDz = pExit.z() - pEntry.z();
        int maxSpanAllowed = Math.min(maxBridgeWidth + 6, (wEnd - wStart + 1) * 2 + 20);

        BridgeReplacement best = null;
        boolean xPrimary = Math.abs(rawDx) >= Math.abs(rawDz);
        boolean[] axes = (rawDx != 0 && rawDz != 0)
                ? new boolean[] { xPrimary, !xPrimary }
                : new boolean[] { xPrimary };

        for (boolean alongX : axes) {
            int dir = alongX ? (rawDx >= 0 ? 1 : -1) : (rawDz >= 0 ? 1 : -1);
            int entryLat = alongX ? pEntry.z() : pEntry.x();
            int exitLat = alongX ? pExit.z() : pExit.x();
            int midLat = (entryLat + exitLat) / 2;

            List<Integer> candidates = new ArrayList<>(12);
            if (isConstantCardinal(steps, wStart, wEnd)) {
                int existingLat = alongX ? steps.get(wStart).z() : steps.get(wStart).x();
                candidates.add(existingLat);
            }
            for (int c : new int[] { midLat, entryLat, exitLat,
                    midLat - 2, midLat + 2, midLat - 4, midLat + 4,
                    midLat - 6, midLat + 6, midLat - 10, midLat + 10 }) {
                if (!candidates.contains(c))
                    candidates.add(c);
            }

            for (int lat : candidates) {
                BridgeReplacement cand = evaluateCardinalBridge(steps, wStart, wEnd, minBefore, maxAfter,
                        pEntry, pExit, alongX, dir, lat, maxBridgeWidth, maxSpanAllowed,
                        biomeQuery, heightQuery, fp, er);
                if (cand != null && (best == null || cand.score() < best.score())) {
                    best = cand;
                }
            }
            if (best != null)
                return best;
        }

        if (rawDx != 0 && rawDz != 0) {
            int sx = rawDx > 0 ? 1 : -1;
            int sz = rawDz > 0 ? 1 : -1;
            int midX = (pEntry.x() + pExit.x()) / 2;
            int midZ = (pEntry.z() + pExit.z()) / 2;
            int halfSpan = Math.max(4, (wEnd - wStart + 1) / 2 + 2);
            for (int shift : new int[] { 0, -2, 2, -4, 4 }) {
                int cx = midX - sz * shift;
                int cz = midZ + sx * shift;
                BridgeReplacement diag = evaluateDiagonalBridge(steps, wStart, wEnd, minBefore, maxAfter,
                        cx, cz, sx, sz, halfSpan, maxBridgeWidth, maxSpanAllowed, biomeQuery, heightQuery, fp, er);
                if (diag != null && (best == null || diag.score() < best.score())) {
                    best = diag;
                }
            }
        }
        return best;
    }

    private static BridgeReplacement evaluateCardinalBridge(List<Waypoint> steps, int wStart, int wEnd,
            int minBefore, int maxAfter, Waypoint pEntry, Waypoint pExit, boolean alongX, int dir, int lat,
            int maxBridgeWidth, int maxSpanAllowed, BiomeQuery biomeQuery, HeightQuery heightQuery,
            FootprintQuery fp, ExistingRoadQuery er) {
        int a0 = alongX ? pEntry.x() : pEntry.z();
        int a1 = alongX ? pExit.x() : pExit.z();
        if ((a1 - a0) * dir < 2) {
            a1 = a0 + dir * Math.max(4, wEnd - wStart + 4);
        }

        int ext0 = 0;
        while (ext0 < 16 && (isWetAt(alongX, a0, lat, heightQuery)
                || isWetAt(alongX, a0 + dir, lat, heightQuery)
                || isWetAt(alongX, a0 + 2 * dir, lat, heightQuery))) {
            a0 -= dir;
            ext0++;
        }
        int ext1 = 0;
        while (ext1 < 16 && (isWetAt(alongX, a1, lat, heightQuery)
                || isWetAt(alongX, a1 - dir, lat, heightQuery)
                || isWetAt(alongX, a1 - 2 * dir, lat, heightQuery))) {
            a1 += dir;
            ext1++;
        }

        if (isWetAt(alongX, a0, lat, heightQuery) || isWetAt(alongX, a0 + dir, lat, heightQuery)
                || isWetAt(alongX, a1, lat, heightQuery) || isWetAt(alongX, a1 - dir, lat, heightQuery)) {
            return null;
        }

        int spanSteps = (a1 - a0) * dir;
        if (spanSteps < 4 || spanSteps > maxSpanAllowed)
            return null;

        Waypoint bStart = alongX ? new Waypoint(a0, lat) : new Waypoint(lat, a0);
        Waypoint bEnd = alongX ? new Waypoint(a1, lat) : new Waypoint(lat, a1);
        if (Math.abs(heightQuery.heightAt(bStart.x(), bStart.z()) - heightQuery.heightAt(bEnd.x(), bEnd.z())) > 8)
            return null;

        int waterCount = 0;
        List<Waypoint> bridge = new ArrayList<>(spanSteps + 1);
        for (int s = 0; s <= spanSteps; s++) {
            int a = a0 + s * dir;
            int x = alongX ? a : lat;
            int z = alongX ? lat : a;
            if (RoadPlanner.isOceanBiome(biomeQuery.biomeAt(x, z))
                    || (fp != FootprintQuery.NONE && fp.blocked(x, z))
                    || (er != ExistingRoadQuery.NONE && er.isNearPoint(x, z, 4)))
                return null;
            if (heightQuery.waterDepthAt(x, z) > 0)
                waterCount++;
            bridge.add(new Waypoint(x, z));
        }
        if (waterCount > maxBridgeWidth)
            return null;

        int latEntry = Math.abs(lat - (alongX ? pEntry.z() : pEntry.x()));
        int latExit = Math.abs(lat - (alongX ? pExit.z() : pExit.x()));
        int baseBack = Math.max(3, latEntry * 2 + 3);
        int baseFwd = Math.max(3, latExit * 2 + 3);

        for (int mult : new int[] { 1, 2 }) {
            int iBefore = Math.max(minBefore, wStart - baseBack * mult);
            int iAfter = Math.min(maxAfter, wEnd + baseFwd * mult);
            List<Waypoint> lead = RoadPlanner.rasterize8Connected(List.of(steps.get(iBefore), bStart));
            if (!isDrySafeConnector(lead, biomeQuery, heightQuery, fp))
                continue;
            List<Waypoint> tail = RoadPlanner.rasterize8Connected(List.of(bEnd, steps.get(iAfter)));
            if (!isDrySafeConnector(tail, biomeQuery, heightQuery, fp))
                continue;

            List<Waypoint> combined = new ArrayList<>(lead.size() + bridge.size() + tail.size());
            for (Waypoint w : lead)
                RoadPlanner.appendUniqueWaypoint(combined, w);
            for (Waypoint w : bridge)
                RoadPlanner.appendUniqueWaypoint(combined, w);
            for (Waypoint w : tail)
                RoadPlanner.appendUniqueWaypoint(combined, w);
            int score = waterCount * 3 + bridge.size() + lead.size() + tail.size() + (latEntry + latExit) * 2;
            return new BridgeReplacement(iBefore, iAfter, combined, score);
        }
        return null;
    }

    private static BridgeReplacement evaluateDiagonalBridge(List<Waypoint> steps, int wStart, int wEnd,
            int minBefore, int maxAfter, int cx, int cz, int sx, int sz, int halfSpan, int maxBridgeWidth,
            int maxSpanAllowed, BiomeQuery biomeQuery, HeightQuery heightQuery, FootprintQuery fp,
            ExistingRoadQuery er) {
        int t0 = -halfSpan;
        int t1 = halfSpan;
        int ext0 = 0;
        while (ext0 < 14 && (heightQuery.waterDepthAt(cx + t0 * sx, cz + t0 * sz) > 0
                || heightQuery.waterDepthAt(cx + (t0 + 1) * sx, cz + (t0 + 1) * sz) > 0
                || heightQuery.waterDepthAt(cx + (t0 + 2) * sx, cz + (t0 + 2) * sz) > 0)) {
            t0--;
            ext0++;
        }
        int ext1 = 0;
        while (ext1 < 14 && (heightQuery.waterDepthAt(cx + t1 * sx, cz + t1 * sz) > 0
                || heightQuery.waterDepthAt(cx + (t1 - 1) * sx, cz + (t1 - 1) * sz) > 0
                || heightQuery.waterDepthAt(cx + (t1 - 2) * sx, cz + (t1 - 2) * sz) > 0)) {
            t1++;
            ext1++;
        }
        int spanSteps = t1 - t0;
        if (spanSteps < 4 || spanSteps > maxSpanAllowed)
            return null;
        if (heightQuery.waterDepthAt(cx + t0 * sx, cz + t0 * sz) > 0
                || heightQuery.waterDepthAt(cx + t1 * sx, cz + t1 * sz) > 0) {
            return null;
        }

        Waypoint bStart = new Waypoint(cx + t0 * sx, cz + t0 * sz);
        Waypoint bEnd = new Waypoint(cx + t1 * sx, cz + t1 * sz);
        if (Math.abs(heightQuery.heightAt(bStart.x(), bStart.z()) - heightQuery.heightAt(bEnd.x(), bEnd.z())) > 8)
            return null;

        int waterCount = 0;
        List<Waypoint> bridge = new ArrayList<>(spanSteps + 1);
        for (int t = t0; t <= t1; t++) {
            int x = cx + t * sx;
            int z = cz + t * sz;
            if (RoadPlanner.isOceanBiome(biomeQuery.biomeAt(x, z))
                    || (fp != FootprintQuery.NONE && fp.blocked(x, z))
                    || (er != ExistingRoadQuery.NONE && er.isNearPoint(x, z, 4)))
                return null;
            if (t < t1 && fp != FootprintQuery.NONE
                    && (fp.blocked(x + sx, z) || fp.blocked(x, z + sz))) {
                return null;
            }
            if (heightQuery.waterDepthAt(x, z) > 0)
                waterCount++;
            bridge.add(new Waypoint(x, z));
        }
        if (waterCount > maxBridgeWidth)
            return null;

        for (int back : new int[] { 8, 16 }) {
            int iBefore = Math.max(minBefore, wStart - back);
            int iAfter = Math.min(maxAfter, wEnd + back);
            List<Waypoint> lead = RoadPlanner.rasterize8Connected(List.of(steps.get(iBefore), bStart));
            if (!isDrySafeConnector(lead, biomeQuery, heightQuery, fp))
                continue;
            List<Waypoint> tail = RoadPlanner.rasterize8Connected(List.of(bEnd, steps.get(iAfter)));
            if (!isDrySafeConnector(tail, biomeQuery, heightQuery, fp))
                continue;

            List<Waypoint> combined = new ArrayList<>(lead.size() + bridge.size() + tail.size());
            for (Waypoint w : lead)
                RoadPlanner.appendUniqueWaypoint(combined, w);
            for (Waypoint w : bridge)
                RoadPlanner.appendUniqueWaypoint(combined, w);
            for (Waypoint w : tail)
                RoadPlanner.appendUniqueWaypoint(combined, w);
            int score = waterCount * 4 + bridge.size() * 2 + lead.size() + tail.size();
            return new BridgeReplacement(iBefore, iAfter, combined, score);
        }
        return null;
    }

    private static boolean isWetAt(boolean alongX, int a, int lat, HeightQuery heightQuery) {
        return heightQuery.waterDepthAt(alongX ? a : lat, alongX ? lat : a) > 0;
    }

    private static boolean isDrySafeConnector(
            List<Waypoint> seg, BiomeQuery biomeQuery, HeightQuery heightQuery, FootprintQuery fp) {
        for (Waypoint w : seg) {
            if (heightQuery.waterDepthAt(w.x(), w.z()) > 0
                    || RoadPlanner.isOceanBiome(biomeQuery.biomeAt(w.x(), w.z()))
                    || (fp != FootprintQuery.NONE && fp.blocked(w.x(), w.z()))) {
                return false;
            }
        }
        return true;
    }
}
