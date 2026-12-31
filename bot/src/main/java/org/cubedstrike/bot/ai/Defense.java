// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.bot.ai;

import java.util.List;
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

    static BotPosition uncoveredSite(BotPlayerSnapshot self, List<BotPlayerSnapshot> players, List<BotPosition> sites) {
        // Only the nearest surplus defender leaves a covered site.
        for (var site : sites) {
            if (self.position().horizontalDistanceSquared(site) > 18*18) continue;
            var backup = players.stream().filter(p -> p.alive() && p.connected() && !p.spectator()
                    && p.team().equals(self.team()) && !p.uuid().equals(self.uuid())
                    && p.position().horizontalDistanceSquared(site) <= 18*18).toList();
            if (backup.isEmpty()) continue;
            for (var other : sites) {
                if (site.horizontalDistanceSquared(other) < 36*36) continue;
                var nearest = players.stream().filter(p -> p.connected() && p.alive() && !p.spectator()
                        && p.team().equals(self.team())).min(java.util.Comparator
                        .comparingDouble((BotPlayerSnapshot p) -> p.position().horizontalDistanceSquared(other))
                        .thenComparing(BotPlayerSnapshot::uuid));
                if (nearest.isPresent() && nearest.get().uuid().equals(self.uuid())) return other;
            }
        }
        return null;
    }
}
