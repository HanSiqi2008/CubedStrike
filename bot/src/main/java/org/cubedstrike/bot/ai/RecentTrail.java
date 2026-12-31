// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.bot.ai;

import java.util.ArrayDeque;

/** Keep a short path history so a turn does not immediately make the approach a scan target. */
final class RecentTrail {
    private record Step(double x, double y, double z, int tick) {}
    private final ArrayDeque<Step> steps = new ArrayDeque<>();

    void clear() { steps.clear(); }

    void record(double x, double y, double z, int tick) {
        while (!steps.isEmpty() && tick - steps.getFirst().tick > 110) steps.removeFirst();
        var last = steps.peekLast();
        if (last != null) {
            double distance = Math.hypot(x-last.x, z-last.z);
            if (distance > 8 || Math.abs(y-last.y) > 5) clear();
            else if (distance < 1) return;
        }
        steps.addLast(new Step(x,y,z,tick));
    }

    boolean behind(double x, double y, double z, float yaw) {
        for (var it = steps.descendingIterator(); it.hasNext();) {
            var p = it.next();
            double d = Math.hypot(p.x-x, p.z-z);
            if (d < 2.5 || Math.abs(y-p.y) > 2.5) continue;
            if (d > 9) break;
            if (AimController.isWithinYawCone(yaw, AimController.computeYaw(p.x-x, p.z-z), 32)) return true;
        }
        return false;
    }
}
