// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.bot.nav;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Baked navigation mesh for a single CubedStrike arena.
 */
public final class NavMesh {
    public static final int FORMAT_VERSION = 1;

    private final String arenaName;
    private final Map<Integer, NavArea> areas = new LinkedHashMap<>();

    public NavMesh(final String arenaName, final List<NavArea> areas) {
        this.arenaName = arenaName;
        for (final NavArea area : areas) {
            this.areas.put(area.id(), area);
        }
    }

    public String arenaName() {
        return this.arenaName;
    }

    public int areaCount() {
        return this.areas.size();
    }

    public Collection<NavArea> areas() {
        return Collections.unmodifiableCollection(this.areas.values());
    }

    public NavArea area(final int id) {
        return this.areas.get(id);
    }

    public NavArea findNearestArea(final double x, final double y, final double z) {
        NavArea best = null;
        double bestDistSq = Double.MAX_VALUE;
        for (final NavArea area : this.areas.values()) {
            if (area.contains(x, y, z)) {
                return area;
            }
            final double distSq = area.distanceSquaredTo(x, y, z);
            if (distSq < bestDistSq) {
                bestDistSq = distSq;
                best = area;
            }
        }
        return best;
    }
}
