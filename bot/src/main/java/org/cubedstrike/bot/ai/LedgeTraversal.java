// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.bot.ai;

import org.cubedstrike.bot.nav.NavArea;
import org.cubedstrike.bot.nav.NavLinkType;

/** Owns movement from the last steps on the upper lip or jump takeoff until touchdown. */
final class LedgeTraversal {
    enum Phase { APPROACH, TAKEOFF, CROSS, AIR, LANDED, FAILED }

    private Phase phase = Phase.APPROACH;
    private int started;
    private int touchdown = -1;
    private double x;
    private double z;

    boolean committed() {
        return phase == Phase.TAKEOFF || phase == Phase.CROSS || phase == Phase.AIR;
    }

    void reset() {
        phase = Phase.APPROACH;
    }

    static boolean landed(NavArea area, double x, double y, double z, boolean grounded) {
        return grounded && Math.abs(y - area.y()) <= 0.25
                && x >= area.minX() + 0.15 && x <= area.maxX() + 0.85
                && z >= area.minZ() + 0.15 && z <= area.maxZ() + 0.85;
    }

    Phase advance(int tick, boolean grounded, boolean atDestination) {
        if (atDestination && grounded) {
            return phase = Phase.LANDED;
        }
        // A player may touch down with only part of the footprint supported.
        // Keep steering inward for a few ticks before calling it a missed landing.
        if (grounded && phase == Phase.AIR) {
            touchdown = tick;
        }
        final boolean stalled = touchdown < 0 ? tick - started > 10 : tick - touchdown > 4;
        if (tick - started > 40 || (grounded && stalled)) {
            return phase = Phase.FAILED;
        }
        return phase = grounded ? Phase.CROSS : Phase.AIR;
    }

    Phase begin(NavLinkType type, int tick, boolean grounded,
                boolean gap, double rise, double distance, double targetX, double targetZ) {
        if (!grounded) {
            return Phase.APPROACH;
        }
        final boolean jump = type == NavLinkType.JUMP;
        if (jump ? !gap && !(rise > 0.35 && distance <= 1.45) : distance > 1.65 && !gap) {
            return Phase.APPROACH;
        }
        started = tick;
        touchdown = -1;
        x = targetX;
        z = targetZ;
        return phase = jump ? Phase.TAKEOFF : Phase.CROSS;
    }

    // Brake near the landing center rather than reversing full speed over a narrow ledge.
    double correctionX(double px, double vx) {
        return correction(x - px, vx);
    }

    double correctionZ(double pz, double vz) {
        return correction(z - pz, vz);
    }

    private static double correction(double remaining, double velocity) {
        final double desired = Math.clamp(remaining * 0.35, -0.28, 0.28);
        return desired - velocity;
    }
}
