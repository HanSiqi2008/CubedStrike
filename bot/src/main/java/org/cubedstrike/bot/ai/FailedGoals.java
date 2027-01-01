// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.bot.ai;

import java.util.HashMap;
import java.util.Map;
import org.cubedstrike.api.bot.BotPosition;
import org.cubedstrike.bot.nav.NavMesh;

/** Briefly exclude failed destinations, including slightly jittered versions of the same goal. */
final class FailedGoals {
    private final Map<BotPosition,Integer> blocked = new HashMap<>();
    private NavMesh mesh;
    private int tick;

    void advance(NavMesh current, int now) {
        if (mesh != current) blocked.clear();
        mesh = current;
        tick = now;
        blocked.values().removeIf(until -> until <= now);
    }

    void clear() { blocked.clear(); }

    void reject(BotPosition goal) {
        blocked.put(goal, tick + 80);
    }

    boolean excludes(BotPosition goal) {
        if (goal == null || blocked.isEmpty()) return false;
        var area = mesh == null ? null : mesh.findNearestArea(goal.x(), goal.y(), goal.z());
        for (var failed : blocked.keySet()) {
            if (goal.distanceSquared(failed) <= 4) return true;
            if (area != null && area == mesh.findNearestArea(failed.x(), failed.y(), failed.z())) return true;
        }
        return false;
    }
}
