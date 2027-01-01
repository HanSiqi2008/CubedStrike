// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.bot.ai;

import java.util.List;
import org.cubedstrike.api.bot.BotPosition;
import org.cubedstrike.bot.nav.FunnelSmoother.SmoothWaypoint;

final class ThrowSafety {
    private ThrowSafety() {}

    static boolean shouldAbort(int elapsed, int releaseTick, boolean using, int usedTicks,
                               boolean enemyVisible, boolean manual) {
        if (elapsed >= Math.max(40, releaseTick + 20)) return true;
        if (!using && elapsed >= 5) return true;
        return enemyVisible && !manual && usedTicks < 17;
    }

    static boolean safe(String item, BotPosition from, BotPosition impact, List<SmoothWaypoint> path,
                        int index, BotPosition goal) {
        boolean fire = item.contains("molotov");
        boolean flash = item.contains("flash");
        if (!fire && !flash && !item.contains("m67")) return true;
        double radius = flash ? 12 : fire ? 7 : 10;
        if (Math.hypot(from.x()-impact.x(), from.z()-impact.z()) < radius) return false;
        // Account for the ground the thrower will cover before detonation or burnout.
        double remaining = fire ? 34 : 9;
        BotPosition start = from;
        for (int i = Math.max(0,index); i <= path.size() && remaining > 0; i++) {
            BotPosition end = goal;
            if (i < path.size()) {
                var p = path.get(i);
                end = new BotPosition(p.x(), p.y(), p.z());
            }
            if (end == null) break;
            double dx = end.x()-start.x(), dz = end.z()-start.z(), dy = end.y()-start.y();
            double length = Math.sqrt(dx*dx + dy*dy + dz*dz);
            if (length < 0.001) continue;
            double along = ((impact.x()-start.x())*dx + (impact.z()-start.z())*dz
                    + (impact.y()-start.y())*dy) / length;
            double fraction = Math.clamp(along, 0, Math.min(length, remaining)) / length;
            if (Math.abs(start.y()+dy*fraction-impact.y()) < 3.5
                    && Math.hypot(start.x()+dx*fraction-impact.x(), start.z()+dz*fraction-impact.z())
                    < (fire ? 5 : flash ? 9 : 7)) return false;
            remaining -= length;
            start = end;
        }
        return true;
    }
}
