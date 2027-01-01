// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.bot.ai;

import java.util.List;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.cubedstrike.bot.nav.NavMesh;
import org.cubedstrike.bot.nav.NavMeshPathfinder;
import org.cubedstrike.api.bot.BotPlayerSnapshot;
import org.cubedstrike.api.bot.BotPosition;

final class Defense {
    private Defense() {}

    static boolean supported(BotPlayerSnapshot self, BotPlayerSnapshot mate, BotPosition goal) {
        // The second player must be advancing into the same sector.
        return mate.position().horizontalDistanceSquared(goal) + 9 < self.position().horizontalDistanceSquared(goal);
    }

    static boolean crowded(BotPlayerSnapshot self, List<BotPlayerSnapshot> players) {
        for (var mate : players) {
            if (mate.alive() && mate.connected() && !mate.spectator() && mate.team().equals(self.team())
                    && mate.uuid().compareTo(self.uuid()) < 0 && mate.position().distanceSquared(self.position()) < 16
                    && AimController.isWithinYawCone(self.yaw(),mate.yaw(),40)) return true;
        }
        return false;
    }

    static double routeCost(NavMesh mesh, BotPosition from, BotPosition to) {
        if (mesh == null) return Math.sqrt(from.distanceSquared(to));
        var path = NavMeshPathfinder.findPath(mesh,from.x(),from.y(),from.z(),to.x(),to.y(),to.z(),Map.of());
        if (path.isEmpty()) return Double.POSITIVE_INFINITY;
        double cost = 0;
        BotPosition last = from;
        for (var step : path) {
            var point = new BotPosition(step.x(),step.y(),step.z());
            cost += Math.sqrt(last.distanceSquared(point)) * step.linkType().costMultiplier();
            if (mesh.area(step.areaId()).flags().contains("AVOID")) cost += 200;
            last = point;
        }
        return cost + Math.sqrt(last.distanceSquared(to));
    }

    /** Only defenders at their posts publish availability. Other players still count as cover. */
    static final class Roster {
        private final Map<UUID,Long> ready = new HashMap<>();
        private final Map<UUID,BotPosition> rotating = new HashMap<>();

        void update(UUID id, long tick, boolean eligible, BotPosition destination) {
            if (eligible) ready.put(id, tick);
            else ready.remove(id);
            if (destination == null) rotating.remove(id);
            else rotating.put(id, destination);
        }

        BotPosition uncoveredSite(BotPlayerSnapshot self, List<BotPlayerSnapshot> players,
                                  List<BotPosition> sites, NavMesh mesh, long now) {
            ready.values().removeIf(tick -> tick < now-1);
            if (!ready.containsKey(self.uuid())) return null;
            var team = players.stream().filter(p -> p.alive() && p.connected() && !p.spectator()
                    && p.team().equals(self.team())).toList();
            for (var site : sites) {
                if (team.stream().anyMatch(p -> site.equals(rotating.get(p.uuid())))) continue;
                if (team.stream().anyMatch(p -> p.position().distanceSquared(site) <= 18*18
                        && routeCost(mesh,p.position(),site) <= 18)) continue;
                BotPlayerSnapshot best = null;
                double least = Double.POSITIVE_INFINITY;
                for (var candidate : team) {
                    if (!ready.containsKey(candidate.uuid())) continue;
                    boolean soleGuard = sites.stream().anyMatch(home ->
                            candidate.position().distanceSquared(home) <= 18*18
                            && routeCost(mesh,candidate.position(),home) <= 18
                            && team.stream().noneMatch(mate -> !mate.uuid().equals(candidate.uuid())
                            && !rotating.containsKey(mate.uuid()) && mate.position().distanceSquared(home) <= 18*18
                            && routeCost(mesh,mate.position(),home) <= 18));
                    if (soleGuard) continue;
                    double cost = routeCost(mesh,candidate.position(),site);
                    if (cost < least || (cost == least && best != null
                            && candidate.uuid().compareTo(best.uuid()) < 0)) {
                        best = candidate;
                        least = cost;
                    }
                }
                if (best != null && best.uuid().equals(self.uuid())) return site;
            }
            return null;
        }
    }
}
