// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.bot.ai;

import java.util.List;
import org.cubedstrike.api.bot.BotPlayerSnapshot;
import org.cubedstrike.api.bot.BotPosition;
import org.cubedstrike.bot.nav.NavMesh;
import org.cubedstrike.bot.nav.TacticalPoint;

/** Keep the chosen role and sightline even when multiple roles share one location. */
record SpotChoice(BotPosition position, TacticalPoint anchor) {
    static SpotChoice of(NavMesh mesh, NavMesh.FlagCluster cluster) {
        return new SpotChoice(new BotPosition(cluster.centerX(), cluster.centerY(), cluster.centerZ()),
                mesh.anchor(cluster.colorId()));
    }

    String locationKey(String arena, String team) {
        return arena + "|" + team + "|position|" + position.x() + "|" + position.y() + "|" + position.z();
    }

    double score(BotPlayerSnapshot self, List<BotPlayerSnapshot> players, BotPosition sector, BotPosition threat) {
        double value = anchor == null ? 2 : anchor.score() + anchor.cover() + (anchor.generated() ? 0 : 1);
        value -= Math.sqrt(position.distanceSquared(self.position())) / 45;
        if (sector != null) value -= Math.sqrt(position.distanceSquared(sector)) / 18;
        if (anchor != null && threat != null && position.horizontalDistanceSquared(threat) < 48*48) {
            float bearing = AimController.computeYaw(threat.x()-position.x(), threat.z()-position.z());
            if (AimController.isWithinYawCone(anchor.yaw(), bearing, 40)) value += 1.5;
        }
        for (var mate : players) {
            if (!mate.connected() || !mate.alive() || mate.spectator() || mate.uuid().equals(self.uuid())
                    || !mate.team().equals(self.team())) continue;
            double d = position.distanceSquared(mate.position());
            if (d < 4) return Double.NEGATIVE_INFINITY;
            if (d < 36) {
                value -= 0.6;
                if (anchor != null && AimController.isWithinYawCone(mate.yaw(), anchor.yaw(), 35)) value -= 1.2;
            }
        }
        return value;
    }
}
