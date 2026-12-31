// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.bot.nav;

import java.util.ArrayList;
import java.util.List;

/**
 * Simple Stupid Funnel Algorithm (SSFA / String Pulling) over a NavMesh area corridor.
 *
 * <p>Converts a sequence of rectangular area portals into the shortest obstacle-free
 * straight-line polyline so bots walk directly across open plazas instead of zig-zagging
 * through intermediate area centers, while preserving exact corner clearance and
 * non-WALK traversal anchors (LADDER, JUMP, DROP, CROUCH).</p>
 */
public final class FunnelSmoother {
    private static final double EPS = 1e-6d;

    /**
     * A traversable doorway segment between two consecutive areas in a corridor.
     * The segment endpoints {@code (ax, az)} and {@code (bx, bz)} may be in either order;
     * {@link #smooth} orients them consistently using the corridor travel direction.
     */
    public record Portal(
            double ax,
            double az,
            double bx,
            double bz,
            double y,
            NavLinkType linkType,
            int targetAreaId,
            double fromCenterX,
            double fromCenterZ,
            double toCenterX,
            double toCenterZ
    ) {
        public double midX() {
            return (this.ax + this.bx) * 0.5d;
        }

        public double midZ() {
            return (this.az + this.bz) * 0.5d;
        }
    }

    public record SmoothWaypoint(
            double x,
            double y,
            double z,
            NavLinkType linkType,
            int targetAreaId
    ) {
    }

    private FunnelSmoother() {
    }

    /**
     * Runs SSFA on each contiguous WALK segment and keeps special links (LADDER/JUMP/DROP/CROUCH)
     * as exact anchor waypoints.
     */
    public static List<SmoothWaypoint> smooth(
            final double startX,
            final double startY,
            final double startZ,
            final List<Portal> portals,
            final double goalX,
            final double goalY,
            final double goalZ,
            final int goalAreaId
    ) {
        if (portals == null || portals.isEmpty()) {
            return List.of(new SmoothWaypoint(goalX, goalY, goalZ, NavLinkType.WALK, goalAreaId));
        }

        final List<SmoothWaypoint> result = new ArrayList<>();
        double segStartX = startX;
        double segStartY = startY;
        double segStartZ = startZ;
        int segBegin = 0;

        for (int i = 0; i < portals.size(); i++) {
            final Portal p = portals.get(i);
            if (p.linkType() != NavLinkType.WALK) {
                // Smooth the WALK prefix leading up to this special link's entry point.
                final double entryX = p.midX();
                final double entryZ = p.midZ();
                if (i > segBegin) {
                    final int prefixSize = result.size();
                    appendWalkSegment(
                            result,
                            segStartX, segStartY, segStartZ,
                            portals.subList(segBegin, i),
                            entryX, p.y(), entryZ,
                            p.targetAreaId()
                    );
                    // The funnel endpoint is the destination of the special link. A WALK
                    // there would require reaching the lower floor before starting a DROP.
                    if ((p.linkType() == NavLinkType.DROP || p.linkType() == NavLinkType.JUMP)
                            && result.size() > prefixSize) {
                        final SmoothWaypoint end = result.getLast();
                        if (end.linkType() == NavLinkType.WALK && end.targetAreaId() == p.targetAreaId()
                                && samePoint(end.x(), end.z(), entryX, entryZ)) {
                            result.removeLast();
                        }
                    }
                }
                // Emit the exact special-link anchor (LADDER / JUMP / DROP / CROUCH).
                appendIfDistinct(result, new SmoothWaypoint(
                        p.midX(), p.y(), p.midZ(), p.linkType(), p.targetAreaId()));
                segStartX = p.midX();
                segStartY = p.y();
                segStartZ = p.midZ();
                segBegin = i + 1;
            }
        }

        // Smooth the trailing WALK segment up to the final goal.
        appendWalkSegment(
                result,
                segStartX, segStartY, segStartZ,
                portals.subList(segBegin, portals.size()),
                goalX, goalY, goalZ,
                goalAreaId
        );

        if (result.isEmpty()) {
            result.add(new SmoothWaypoint(goalX, goalY, goalZ, NavLinkType.WALK, goalAreaId));
        }
        return result;
    }

    private static void appendWalkSegment(
            final List<SmoothWaypoint> out,
            final double startX,
            final double startY,
            final double startZ,
            final List<Portal> walkPortals,
            final double endX,
            final double endY,
            final double endZ,
            final int endAreaId
    ) {
        if (walkPortals.isEmpty()) {
            appendIfDistinct(out, new SmoothWaypoint(endX, endY, endZ, NavLinkType.WALK, endAreaId));
            return;
        }

        final int n = walkPortals.size() + 1;
        final double[] leftX = new double[n];
        final double[] leftZ = new double[n];
        final double[] rightX = new double[n];
        final double[] rightZ = new double[n];
        final double[] ys = new double[n];
        final int[] areaIds = new int[n];

        for (int i = 0; i < walkPortals.size(); i++) {
            final Portal p = walkPortals.get(i);
            // Orient (ax, az) and (bx, bz) so that cross(from -> to, from -> right) <= cross(from -> to, from -> left).
            final double cA = triArea2(p.fromCenterX(), p.fromCenterZ(), p.toCenterX(), p.toCenterZ(), p.ax(), p.az());
            final double cB = triArea2(p.fromCenterX(), p.fromCenterZ(), p.toCenterX(), p.toCenterZ(), p.bx(), p.bz());
            if (cA <= cB) {
                rightX[i] = p.ax();
                rightZ[i] = p.az();
                leftX[i] = p.bx();
                leftZ[i] = p.bz();
            } else {
                rightX[i] = p.bx();
                rightZ[i] = p.bz();
                leftX[i] = p.ax();
                leftZ[i] = p.az();
            }
            ys[i] = p.y();
            areaIds[i] = p.targetAreaId();
        }
        // Final degenerate portal at the segment end point.
        leftX[n - 1] = endX;
        leftZ[n - 1] = endZ;
        rightX[n - 1] = endX;
        rightZ[n - 1] = endZ;
        ys[n - 1] = endY;
        areaIds[n - 1] = endAreaId;

        double apexX = startX;
        double apexZ = startZ;
        double portalLeftX = startX;
        double portalLeftZ = startZ;
        double portalRightX = startX;
        double portalRightZ = startZ;
        int apexIndex = 0;
        int leftIndex = 0;
        int rightIndex = 0;

        for (int i = 0; i < n; i++) {
            final double nlx = leftX[i];
            final double nlz = leftZ[i];
            final double nrx = rightX[i];
            final double nrz = rightZ[i];

            // Update right boundary of the funnel.
            if (triArea2(apexX, apexZ, portalRightX, portalRightZ, nrx, nrz) >= -EPS) {
                if (samePoint(apexX, apexZ, portalRightX, portalRightZ)
                        || triArea2(apexX, apexZ, portalLeftX, portalLeftZ, nrx, nrz) < 0.0d) {
                    portalRightX = nrx;
                    portalRightZ = nrz;
                    rightIndex = i;
                } else {
                    // Right crossed over left: emit left corner and restart funnel from it.
                    appendIfDistinct(out, new SmoothWaypoint(
                            portalLeftX, ys[leftIndex], portalLeftZ,
                            NavLinkType.WALK, areaIds[leftIndex]));
                    apexX = portalLeftX;
                    apexZ = portalLeftZ;
                    apexIndex = leftIndex;
                    portalLeftX = apexX;
                    portalLeftZ = apexZ;
                    portalRightX = apexX;
                    portalRightZ = apexZ;
                    leftIndex = apexIndex;
                    rightIndex = apexIndex;
                    i = apexIndex;
                    continue;
                }
            }

            // Update left boundary of the funnel.
            if (triArea2(apexX, apexZ, portalLeftX, portalLeftZ, nlx, nlz) <= EPS) {
                if (samePoint(apexX, apexZ, portalLeftX, portalLeftZ)
                        || triArea2(apexX, apexZ, portalRightX, portalRightZ, nlx, nlz) > 0.0d) {
                    portalLeftX = nlx;
                    portalLeftZ = nlz;
                    leftIndex = i;
                } else {
                    // Left crossed over right: emit right corner and restart funnel from it.
                    appendIfDistinct(out, new SmoothWaypoint(
                            portalRightX, ys[rightIndex], portalRightZ,
                            NavLinkType.WALK, areaIds[rightIndex]));
                    apexX = portalRightX;
                    apexZ = portalRightZ;
                    apexIndex = rightIndex;
                    portalLeftX = apexX;
                    portalLeftZ = apexZ;
                    portalRightX = apexX;
                    portalRightZ = apexZ;
                    leftIndex = apexIndex;
                    rightIndex = apexIndex;
                    i = apexIndex;
                }
            }
        }

        appendIfDistinct(out, new SmoothWaypoint(endX, endY, endZ, NavLinkType.WALK, endAreaId));
    }

    private static void appendIfDistinct(
            final List<SmoothWaypoint> out,
            final SmoothWaypoint wp
    ) {
        if (!out.isEmpty()) {
            final SmoothWaypoint prev = out.get(out.size() - 1);
            if (prev.linkType() == wp.linkType()
                    && samePoint(prev.x(), prev.z(), wp.x(), wp.z())
                    && Math.abs(prev.y() - wp.y()) < 0.25d) {
                return;
            }
        }
        out.add(wp);
    }

    private static boolean samePoint(
            final double x1, final double z1,
            final double x2, final double z2
    ) {
        final double dx = x1 - x2;
        final double dz = z1 - z2;
        return (dx * dx + dz * dz) < 1e-4d;
    }

    private static double triArea2(
            final double ax, final double az,
            final double bx, final double bz,
            final double cx, final double cz
    ) {
        return (bx - ax) * (cz - az) - (bz - az) * (cx - ax);
    }
}
