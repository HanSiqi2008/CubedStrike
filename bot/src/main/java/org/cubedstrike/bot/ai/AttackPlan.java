// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.bot.ai;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.cubedstrike.api.bot.BotPosition;
import org.cubedstrike.bot.nav.NavMesh;
import org.cubedstrike.bot.nav.NavMeshPathfinder;

/** One main site for the carrier and entry group. A flanker can still sell a fake. */
record AttackPlan(int round, int site) {
    static AttackPlan initial(long salt, int round, int count) {
        return new AttackPlan(round, Math.floorMod((int)(salt >>> 8) + round, count));
    }

    static boolean escort(UUID player, UUID carrier, List<UUID> alive) {
        return alive.stream().filter(id -> !id.equals(carrier)).sorted().limit(2).anyMatch(player::equals);
    }

    static BotPosition plantPosition(NavMesh mesh, BotPosition from, BotPosition zone,
                                     double radius, FailedGoals failed) {
        if (mesh == null) return failed.excludes(zone) ? null : zone;
        double limit = Math.max(0, radius - 0.4);
        BotPosition best = null;
        double bestCost = Double.POSITIVE_INFINITY;
        for (var area : mesh.areas()) {
            if (area.flags().contains("AVOID")) continue;
            double x = Math.clamp(zone.x(), area.minX()+0.45, area.maxX()+0.55);
            double z = Math.clamp(zone.z(), area.minZ()+0.45, area.maxZ()+0.55);
            var point = new BotPosition(x,area.y(),z);
            if (point.horizontalDistanceSquared(zone) > limit*limit) continue;
            double cost = point.distanceSquared(zone) + (area.flags().contains("BOMB_SITE") ? 0 : 4);
            if (cost >= bestCost || failed.excludes(point)) continue;
            if (NavMeshPathfinder.findPath(mesh,from.x(),from.y(),from.z(),x,area.y(),z,Map.of()).isEmpty()) continue;
            best = point;
            bestCost = cost;
        }
        return best;
    }
}
