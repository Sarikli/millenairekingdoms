package com.millenairekingdoms.roads;

import com.millenairekingdoms.roads.RoadPlanner.EdgeMatch;
import com.millenairekingdoms.roads.RoadSavedData.RoadSegment;
import com.millenairekingdoms.roads.RoadSavedData.Status;
import com.millenairekingdoms.roads.RoadSavedData.Waypoint;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.core.BlockPos;

/**
 * Spatial 16-block bucket index backing {@link RoadPlanner.ExistingRoadIndex} so new road plans detect and reuse
 * nearby active/completed road segments and bridges without rescanning every waypoint linearly.
 */
final class RoadIndexSupport {
    private static final int CELL_SHIFT = 4;
    private static final int CORRIDOR_PAD = 640;
    private static final int MIDPOINT_STEP_SLACK = 4;

    record Entry(int segIdx, int stepIdx, int x, int z) {}

    final List<List<Waypoint>> segments;
    private final Map<Long, List<Entry>> buckets;

    private RoadIndexSupport(List<List<Waypoint>> segments, Map<Long, List<Entry>> buckets) {
        this.segments = segments;
        this.buckets = buckets;
    }

    static List<List<Waypoint>> collectCorridorSegments(
            Collection<RoadSegment> allSegments, BlockPos a, BlockPos b) {
        if (allSegments == null || allSegments.isEmpty() || a == null || b == null)
            return List.of();
        int minX = Math.min(a.getX(), b.getX()) - CORRIDOR_PAD;
        int maxX = Math.max(a.getX(), b.getX()) + CORRIDOR_PAD;
        int minZ = Math.min(a.getZ(), b.getZ()) - CORRIDOR_PAD;
        int maxZ = Math.max(a.getZ(), b.getZ()) + CORRIDOR_PAD;

        List<List<Waypoint>> qualifying = new ArrayList<>();
        for (RoadSegment seg : allSegments) {
            if (seg == null || seg.status() == Status.CANCELLED)
                continue;
            List<Waypoint> steps = seg.steps();
            if (steps == null || steps.size() < 2)
                continue;
            boolean inCorridor = false;
            for (Waypoint w : steps) {
                if (w.x() >= minX && w.x() <= maxX && w.z() >= minZ && w.z() <= maxZ) {
                    inCorridor = true;
                    break;
                }
            }
            if (inCorridor) {
                qualifying.add(steps);
            }
        }
        return qualifying;
    }

    static RoadIndexSupport build(List<List<Waypoint>> routes) {
        if (routes == null || routes.isEmpty())
            return null;
        List<List<Waypoint>> segments = new ArrayList<>(routes.size());
        Map<Long, List<Entry>> buckets = new HashMap<>();
        for (List<Waypoint> route : routes) {
            if (route == null || route.size() < 2)
                continue;
            int segIdx = segments.size();
            segments.add(route);
            for (int s = 0; s < route.size(); s++) {
                Waypoint w = route.get(s);
                long key = RoadPlanner.pack(w.x() >> CELL_SHIFT, w.z() >> CELL_SHIFT);
                buckets.computeIfAbsent(key, k -> new ArrayList<>())
                        .add(new Entry(segIdx, s, w.x(), w.z()));
            }
        }
        if (segments.isEmpty())
            return null;
        return new RoadIndexSupport(List.copyOf(segments), buckets);
    }

    boolean mightBeNear(int x, int z, int radius) {
        int minBx = (x - radius) >> CELL_SHIFT;
        int maxBx = (x + radius) >> CELL_SHIFT;
        int minBz = (z - radius) >> CELL_SHIFT;
        int maxBz = (z + radius) >> CELL_SHIFT;
        for (int bx = minBx; bx <= maxBx; bx++) {
            for (int bz = minBz; bz <= maxBz; bz++) {
                if (buckets.containsKey(RoadPlanner.pack(bx, bz)))
                    return true;
            }
        }
        return false;
    }

    boolean isNearPoint(int x, int z, int radius) {
        if (!mightBeNear(x, z, radius))
            return false;
        long rSq = (long) radius * radius;
        int minBx = (x - radius) >> CELL_SHIFT;
        int maxBx = (x + radius) >> CELL_SHIFT;
        int minBz = (z - radius) >> CELL_SHIFT;
        int maxBz = (z + radius) >> CELL_SHIFT;
        for (int bx = minBx; bx <= maxBx; bx++) {
            for (int bz = minBz; bz <= maxBz; bz++) {
                List<Entry> list = buckets.get(RoadPlanner.pack(bx, bz));
                if (list == null)
                    continue;
                for (Entry e : list) {
                    if (distSq(x, z, e.x, e.z) <= rSq)
                        return true;
                }
            }
        }
        return false;
    }

    boolean isParallelNear(int x1, int z1, int x2, int z2, int radius) {
        int mx = (x1 + x2) / 2;
        int mz = (z1 + z2) / 2;
        if (!mightBeNear(mx, mz, radius) && !mightBeNear(x2, z2, radius))
            return false;
        long rSq = (long) radius * radius;
        Entry closest = findSingleClosest(mx, mz, radius, rSq);
        if (closest == null)
            closest = findSingleClosest(x2, z2, radius, rSq);
        if (closest == null)
            return false;
        List<Waypoint> seg = segmentSteps(closest.segIdx);
        if (seg.size() < 2)
            return false;
        Waypoint a = seg.get(Math.max(0, closest.stepIdx - 3));
        Waypoint b = seg.get(Math.min(seg.size() - 1, closest.stepIdx + 3));
        double tx = (double) b.x() - a.x();
        double tz = (double) b.z() - a.z();
        double tLen = Math.hypot(tx, tz);
        double ex = (double) x2 - x1;
        double ez = (double) z2 - z1;
        double eLen = Math.hypot(ex, ez);
        if (tLen < 1e-6 || eLen < 1e-6)
            return false;
        double absCos = Math.abs(ex * tx + ez * tz) / (eLen * tLen);
        return absCos > 0.55;
    }

    private Entry findSingleClosest(int x, int z, int radius, long rSq) {
        Entry best = null;
        long bestDSq = rSq + 1;
        int minBx = (x - radius) >> CELL_SHIFT;
        int maxBx = (x + radius) >> CELL_SHIFT;
        int minBz = (z - radius) >> CELL_SHIFT;
        int maxBz = (z + radius) >> CELL_SHIFT;
        for (int bx = minBx; bx <= maxBx; bx++) {
            for (int bz = minBz; bz <= maxBz; bz++) {
                List<Entry> list = buckets.get(RoadPlanner.pack(bx, bz));
                if (list == null)
                    continue;
                for (Entry e : list) {
                    long dSq = distSq(x, z, e.x, e.z);
                    if (dSq <= rSq && dSq < bestDSq) {
                        bestDSq = dSq;
                        best = e;
                    }
                }
            }
        }
        return best;
    }

    EdgeMatch matchEdge(int x1, int z1, int x2, int z2, int radius,
            int minStepDelta, int maxStepDelta, int preferredSegIdx) {
        if (!mightBeNear(x1, z1, radius) || !mightBeNear(x2, z2, radius))
            return null;
        long rSq = (long) radius * radius;
        Map<Integer, Entry> e1BySeg = findClosestBySeg(x1, z1, radius, rSq);
        if (e1BySeg.isEmpty())
            return null;

        Map<Integer, Entry> e2BySeg = new HashMap<>(4);
        int minBx2 = (x2 - radius) >> CELL_SHIFT;
        int maxBx2 = (x2 + radius) >> CELL_SHIFT;
        int minBz2 = (z2 - radius) >> CELL_SHIFT;
        int maxBz2 = (z2 + radius) >> CELL_SHIFT;
        for (int bx = minBx2; bx <= maxBx2; bx++) {
            for (int bz = minBz2; bz <= maxBz2; bz++) {
                List<Entry> list = buckets.get(RoadPlanner.pack(bx, bz));
                if (list == null)
                    continue;
                for (Entry e : list) {
                    Entry e1 = e1BySeg.get(e.segIdx);
                    if (e1 == null)
                        continue;
                    int delta = Math.abs(e.stepIdx - e1.stepIdx);
                    if (delta < minStepDelta || delta > maxStepDelta)
                        continue;
                    long dSq = distSq(x2, z2, e.x, e.z);
                    if (dSq > rSq)
                        continue;
                    Entry prevBest = e2BySeg.get(e.segIdx);
                    if (prevBest == null || dSq < distSq(x2, z2, prevBest.x, prevBest.z)) {
                        e2BySeg.put(e.segIdx, e);
                    }
                }
            }
        }
        if (e2BySeg.isEmpty())
            return null;

        int mx = (x1 + x2) / 2;
        int mz = (z1 + z2) / 2;
        Set<Integer> confirmed = new HashSet<>(4);
        int minBxm = (mx - radius) >> CELL_SHIFT;
        int maxBxm = (mx + radius) >> CELL_SHIFT;
        int minBzm = (mz - radius) >> CELL_SHIFT;
        int maxBzm = (mz + radius) >> CELL_SHIFT;
        for (int bx = minBxm; bx <= maxBxm; bx++) {
            for (int bz = minBzm; bz <= maxBzm; bz++) {
                List<Entry> list = buckets.get(RoadPlanner.pack(bx, bz));
                if (list == null)
                    continue;
                for (Entry e : list) {
                    Entry e1 = e1BySeg.get(e.segIdx);
                    Entry e2 = e2BySeg.get(e.segIdx);
                    if (e1 == null || e2 == null || confirmed.contains(e.segIdx))
                        continue;
                    if (distSq(mx, mz, e.x, e.z) > rSq)
                        continue;
                    int lo = Math.min(e1.stepIdx, e2.stepIdx) - MIDPOINT_STEP_SLACK;
                    int hi = Math.max(e1.stepIdx, e2.stepIdx) + MIDPOINT_STEP_SLACK;
                    if (e.stepIdx >= lo && e.stepIdx <= hi) {
                        confirmed.add(e.segIdx);
                    }
                }
            }
        }
        if (confirmed.isEmpty())
            return null;

        if (preferredSegIdx >= 0 && confirmed.contains(preferredSegIdx)) {
            Entry e1 = e1BySeg.get(preferredSegIdx);
            Entry e2 = e2BySeg.get(preferredSegIdx);
            return new EdgeMatch(preferredSegIdx, e1.stepIdx, e2.stepIdx);
        }

        int bestSeg = -1;
        long bestScore = Long.MAX_VALUE;
        for (int segIdx : confirmed) {
            Entry e1 = e1BySeg.get(segIdx);
            Entry e2 = e2BySeg.get(segIdx);
            long score = distSq(x1, z1, e1.x, e1.z) + distSq(x2, z2, e2.x, e2.z);
            if (score < bestScore) {
                bestScore = score;
                bestSeg = segIdx;
            }
        }
        Entry bestE1 = e1BySeg.get(bestSeg);
        Entry bestE2 = e2BySeg.get(bestSeg);
        return new EdgeMatch(bestSeg, bestE1.stepIdx, bestE2.stepIdx);
    }

    private Map<Integer, Entry> findClosestBySeg(int x, int z, int radius, long rSq) {
        Map<Integer, Entry> best = new HashMap<>(4);
        int minBx = (x - radius) >> CELL_SHIFT;
        int maxBx = (x + radius) >> CELL_SHIFT;
        int minBz = (z - radius) >> CELL_SHIFT;
        int maxBz = (z + radius) >> CELL_SHIFT;
        for (int bx = minBx; bx <= maxBx; bx++) {
            for (int bz = minBz; bz <= maxBz; bz++) {
                List<Entry> list = buckets.get(RoadPlanner.pack(bx, bz));
                if (list == null)
                    continue;
                for (Entry e : list) {
                    long dSq = distSq(x, z, e.x, e.z);
                    if (dSq > rSq)
                        continue;
                    Entry cur = best.get(e.segIdx);
                    if (cur == null || dSq < distSq(x, z, cur.x, cur.z)) {
                        best.put(e.segIdx, e);
                    }
                }
            }
        }
        return best;
    }

    List<Waypoint> segmentSteps(int segmentIndex) {
        return (segmentIndex >= 0 && segmentIndex < segments.size()) ? segments.get(segmentIndex) : List.of();
    }

    private static long distSq(int x1, int z1, int x2, int z2) {
        long dx = (long) x1 - x2;
        long dz = (long) z1 - z2;
        return dx * dx + dz * dz;
    }
}
