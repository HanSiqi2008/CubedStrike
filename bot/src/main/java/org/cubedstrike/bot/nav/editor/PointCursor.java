// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.bot.nav.editor;

import org.cubedstrike.bot.nav.NavArea;
import org.cubedstrike.bot.nav.NavMesh;
import org.cubedstrike.bot.nav.TacticalPoint;

/** Selected point is independent of hover and of the sword's multi-selection. */
record PointCursor(NavMesh mesh, NavArea area, int index, TacticalPoint point, int count) {
    static PointCursor select(NavMesh mesh, NavArea area, PointCursor previous) {
        var points = mesh.points().stream().filter(p -> p.areaId() == area.id()).toList();
        if (points.isEmpty()) return null;
        int index = previous != null && previous.mesh == mesh && previous.area == area
                ? (previous.index + 1) % points.size() : 0;
        return new PointCursor(mesh, area, index, points.get(index), points.size());
    }

    boolean valid(NavMesh current) {
        return mesh == current && mesh.area(area.id()) == area && area.contains(point.x(),point.y(),point.z())
                && Math.abs(area.y()-point.y()) < 0.35
                && mesh.points().stream().filter(p -> p.areaId() == area.id()).skip(index)
                        .findFirst().orElse(null) == point;
    }

    String label() {
        return "Area #" + area.id() + " [" + (index+1) + "/" + count + "] " + point.type();
    }
}
