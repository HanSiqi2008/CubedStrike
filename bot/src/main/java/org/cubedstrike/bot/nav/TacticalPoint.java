// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.bot.nav;

import java.util.List;

/** A precise tactical anchor. Area flags remain editor-owned. */
public record TacticalPoint(String type, int areaId, double x, double y, double z,
                            float yaw, float pitch, boolean crouch, String team,
                            double score, double cover, double sightRange,
                            List<Integer> watchAreas, int escapeArea, boolean generated) {
    public TacticalPoint {
        watchAreas = watchAreas == null ? List.of() : List.copyOf(watchAreas);
        team = team == null ? "ANY" : team;
    }

    boolean fits(NavArea area) {
        return area != null && type != null && !type.isBlank()
                && area.contains(x, y, z) && Math.abs(y - area.y()) < 0.35;
    }

    TacticalPoint on(NavArea area) {
        return new TacticalPoint(type, area.id(), x, area.y(), z, yaw, pitch, crouch,
                team, score, cover, sightRange, List.of(), -1, false);
    }
}
