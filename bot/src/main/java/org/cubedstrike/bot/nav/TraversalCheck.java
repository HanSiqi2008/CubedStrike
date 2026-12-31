// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.bot.nav;

/** Conservative clearance check for adjacent links produced by the geometry baker. */
final class TraversalCheck {
    @FunctionalInterface
    interface Clearance {
        boolean clear(double x, double feetY, double z);
    }

    static int prune(NavMesh mesh, Clearance space) {
        int removed = 0;
        for (NavArea a : mesh.areas()) {
            int before = a.connections().size();
            a.connections().removeIf(c -> (c.type() == NavLinkType.JUMP || c.type() == NavLinkType.DROP)
                    && !passable(a, mesh.area(c.targetAreaId()), c, space));
            removed += before - a.connections().size();
        }
        if (removed != 0) mesh.invalidateIndexes();
        return removed;
    }

    static boolean passable(NavArea a, NavArea b, NavConnection c, Clearance space) {
        if (b == null) return false;
        if (a.flags().contains("DOOR") || b.flags().contains("DOOR")) return true;
        double rise = b.y()-a.y();
        boolean jump = c.type() == NavLinkType.JUMP;
        if (jump && rise > NavMeshBaker.MAX_JUMP_UP) return false;
        double ax = Math.clamp(c.portalX(), a.minX()+0.5, a.maxX()+0.5);
        double az = Math.clamp(c.portalZ(), a.minZ()+0.5, a.maxZ()+0.5);
        double bx = Math.clamp(c.portalX(), b.minX()+0.5, b.maxX()+0.5);
        double bz = Math.clamp(c.portalZ(), b.minZ()+0.5, b.maxZ()+0.5);
        // Off-mesh parkour links require a separate runway model.
        if (Math.hypot(ax-bx, az-bz) > 1.5) return true;
        if (!space.clear(bx, b.y(), bz)) return false;
        if (!jump) {
            for (int i = 0; i <= 5; i++) {
                double t = i/5.0;
                if (!space.clear(ax+(bx-ax)*t, a.y(), az+(bz-az)*t)) return false;
            }
            for (double y = a.y(); y > b.y(); y -= 0.2) {
                if (!space.clear(bx, y, bz)) return false;
            }
            return true;
        }
        // Vanilla jump impulse, gravity and air drag. Horizontal movement is clipped
        // at the riser until the feet clear the step. Try both walking and sprint approaches.
        for (double step : new double[]{0.13, 0.22, 0.30}) {
            double y = a.y(), vy = 0.42, t = 0;
            for (int tick = 0; tick < 16; tick++) {
                y += vy;
                vy = (vy-0.08)*0.98;
                if (vy < 0 && y <= b.y()) {
                    if (t >= 0.8) return true;
                    break;
                }
                double next = Math.min(1, t+step);
                if (space.clear(ax+(bx-ax)*next, y, az+(bz-az)*next)) t = next;
                else if (!space.clear(ax+(bx-ax)*t, y, az+(bz-az)*t)) break;
            }
        }
        return false;
    }
}
