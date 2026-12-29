// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.bot.nav;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;

/**
 * A* pathfinder operating on a baked {@link NavMesh} with optional dynamic area danger weights.
 */
public final class NavMeshPathfinder {

    public record PathStep(
            int areaId,
            NavLinkType linkType,
            double x,
            double y,
            double z
    ) {
    }

    private NavMeshPathfinder() {
    }

    public static List<PathStep> findPath(
            final NavMesh mesh,
            final double startX,
            final double startY,
            final double startZ,
            final double goalX,
            final double goalY,
            final double goalZ,
            final Map<Integer, Double> areaDangerWeights
    ) {
        return findPath(mesh, startX, startY, startZ, goalX, goalY, goalZ, areaDangerWeights, 0L);
    }

    public static List<PathStep> findPath(
            final NavMesh mesh,
            final double startX,
            final double startY,
            final double startZ,
            final double goalX,
            final double goalY,
            final double goalZ,
            final Map<Integer, Double> areaDangerWeights,
            final long routeNoiseSeed
    ) {
        if (mesh == null || mesh.areaCount() == 0) {
            return List.of();
        }
        final NavArea start = mesh.findNearestArea(startX, startY, startZ);
        final NavArea goal = mesh.findNearestArea(goalX, goalY, goalZ);
        if (start == null || goal == null) {
            return List.of();
        }
        // Clamp final goal coordinates strictly inside the goal NavArea so out-of-bounds
        // tactical targets (e.g. geometric midpoint in a wall) never cause bots to walk into walls.
        final double clampedGoalX = clampToArea(goalX, goal.minX(), goal.maxX());
        final double clampedGoalY = goal.y();
        final double clampedGoalZ = clampToArea(goalZ, goal.minZ(), goal.maxZ());
        if (start.id() == goal.id()) {
            return List.of(new PathStep(goal.id(), NavLinkType.WALK, clampedGoalX, clampedGoalY, clampedGoalZ));
        }

        final Map<Integer, Double> gScore = new HashMap<>();
        final Map<Integer, Integer> cameFromArea = new HashMap<>();
        final Map<Integer, NavConnection> cameFromConn = new HashMap<>();
        final Map<Integer, double[]> entryPoint = new HashMap<>();
        final PriorityQueue<Node> open = new PriorityQueue<>(Comparator.comparingDouble(Node::f));

        gScore.put(start.id(), 0.0d);
        entryPoint.put(start.id(), new double[]{startX, startY, startZ});
        open.add(new Node(start.id(), heuristicDist(startX, startY, startZ, clampedGoalX, clampedGoalY, clampedGoalZ)));

        while (!open.isEmpty()) {
            final Node current = open.poll();
            if (current.areaId == goal.id()) {
                return reconstruct(cameFromArea, cameFromConn, start.id(), goal.id(),
                        clampedGoalX, clampedGoalY, clampedGoalZ);
            }
            final NavArea area = mesh.area(current.areaId);
            if (area == null) {
                continue;
            }
            final double currentG = gScore.getOrDefault(current.areaId, Double.MAX_VALUE);
            final double[] curEntry = entryPoint.getOrDefault(
                    current.areaId, new double[]{area.centerX(), area.centerY(), area.centerZ()});
            for (final NavConnection conn : area.connections()) {
                final NavArea next = mesh.area(conn.targetAreaId());
                if (next == null) {
                    continue;
                }
                // Portal-to-portal distance: free-fall DROP links discount vertical drop height
                // (falling 10 blocks takes ~0.8s ≈ 3 blocks of sprinting, not 10+ blocks of walking).
                final double rawDist = conn.type() == NavLinkType.DROP
                        ? dropDist(curEntry[0], curEntry[1], curEntry[2],
                                conn.portalX(), conn.portalY(), conn.portalZ())
                        : dist(curEntry[0], curEntry[1], curEntry[2],
                                conn.portalX(), conn.portalY(), conn.portalZ());
                final double stepDist = Math.max(0.25d, rawDist);
                final double danger = areaDangerWeights == null
                        ? 0.0d
                        : areaDangerWeights.getOrDefault(next.id(), 0.0d);
                final double avoidPenalty = (next.id() != goal.id() && next.flags().contains("AVOID"))
                        ? 200.0d
                        : 0.0d;
                final double noiseMult = routeNoiseSeed == 0L
                        ? 1.0d
                        : macroSectorCostMultiplier(routeNoiseSeed, next);
                // Mild preference (12% discount) for key CHOKE_POINT corridors so bots naturally
                // favor contested map lanes without taking large detours.
                final double chokeDiscount = (next.id() != goal.id() && next.flags().contains("CHOKE_POINT"))
                        ? 0.88d
                        : 1.0d;
                final double tentativeG = currentG
                        + stepDist * conn.type().costMultiplier() * noiseMult * chokeDiscount
                        + danger
                        + avoidPenalty;
                if (tentativeG < gScore.getOrDefault(next.id(), Double.MAX_VALUE)) {
                    gScore.put(next.id(), tentativeG);
                    cameFromArea.put(next.id(), area.id());
                    cameFromConn.put(next.id(), conn);
                    entryPoint.put(next.id(), new double[]{conn.portalX(), conn.portalY(), conn.portalZ()});
                    final double h = heuristicDist(conn.portalX(), conn.portalY(), conn.portalZ(), goalX, goalY, goalZ);
                    open.add(new Node(next.id(), tentativeG + h));
                }
            }
        }
        return List.of();
    }

    /**
     * Admissible (>= 1.0) coarse 16x16 macro-sector route preference multiplier in [1.0, 2.6]
     * so entire corridors (e.g. B-doors vs B-tunnels vs Mid) are preferred or avoided coherently
     * per round/retake while preserving A* heuristic admissibility (no backtracking detours).
     */
    private static double macroSectorCostMultiplier(final long seed, final NavArea area) {
        final long sectorX = (long) Math.floor(area.centerX() / 16.0d);
        final long sectorZ = (long) Math.floor(area.centerZ() / 16.0d);
        final long sectorKey = (sectorX * 73856093L) ^ (sectorZ * 19349663L);
        final double macro = hashUnit(seed ^ sectorKey);
        final double micro = hashUnit(seed ^ (area.id() * 0x9E3779B97F4A7C15L));
        return 1.0d + macro * 1.45d + micro * 0.15d;
    }

    private static double hashUnit(long z) {
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        z = z ^ (z >>> 31);
        return ((z >>> 11) & 0x1FFFFFFFFFFFFFL) / (double) (1L << 53);
    }

    private static List<PathStep> reconstruct(
            final Map<Integer, Integer> cameFromArea,
            final Map<Integer, NavConnection> cameFromConn,
            final int startId,
            final int goalId,
            final double goalX,
            final double goalY,
            final double goalZ
    ) {
        final List<PathStep> steps = new ArrayList<>();
        steps.add(new PathStep(goalId, NavLinkType.WALK, goalX, goalY, goalZ));
        int cursor = goalId;
        while (cursor != startId) {
            final NavConnection conn = cameFromConn.get(cursor);
            final Integer prev = cameFromArea.get(cursor);
            if (conn == null || prev == null) {
                break;
            }
            steps.add(new PathStep(cursor, conn.type(),
                    conn.portalX(), conn.portalY(), conn.portalZ()));
            cursor = prev;
        }
        Collections.reverse(steps);
        return steps;
    }

    public static boolean areaIntersectsCircle(
            final NavArea area,
            final double centerX,
            final double centerY,
            final double centerZ,
            final double radius,
            final double maxVerticalDiff
    ) {
        if (Math.abs(area.y() - centerY) > maxVerticalDiff) {
            return false;
        }
        final double closestX = Math.max(area.minX(), Math.min(area.maxX() + 1.0d, centerX));
        final double closestZ = Math.max(area.minZ(), Math.min(area.maxZ() + 1.0d, centerZ));
        final double dx = centerX - closestX;
        final double dz = centerZ - closestZ;
        return dx * dx + dz * dz <= radius * radius;
    }

    private static double clampToArea(final double coord, final int minBlock, final int maxBlock) {
        if (minBlock == maxBlock) {
            return minBlock + 0.5d;
        }
        final double lo = minBlock + 0.45d;
        final double hi = maxBlock + 0.55d;
        return Math.max(lo, Math.min(hi, coord));
    }

    private static double heuristic(final NavArea a, final NavArea b) {
        return dist(a.centerX(), a.centerY(), a.centerZ(), b.centerX(), b.centerY(), b.centerZ());
    }

    private static double dropDist(
            final double x1, final double y1, final double z1,
            final double x2, final double y2, final double z2
    ) {
        final double horiz = Math.hypot(x1 - x2, z1 - z2);
        return horiz + Math.abs(y1 - y2) * 0.25d;
    }

    private static double heuristicDist(
            final double x1, final double y1, final double z1,
            final double x2, final double y2, final double z2
    ) {
        final double horiz = Math.hypot(x1 - x2, z1 - z2);
        final double dy = y1 - y2;
        return dy > 0.0d ? (horiz + dy * 0.25d) : Math.hypot(horiz, dy);
    }

    private static double dist(
            final double x1, final double y1, final double z1,
            final double x2, final double y2, final double z2
    ) {
        final double dx = x1 - x2;
        final double dy = y1 - y2;
        final double dz = z1 - z2;
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    private record Node(int areaId, double f) {
    }
}
