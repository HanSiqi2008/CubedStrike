// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.bot.nav;

import java.util.*;
import org.cubedstrike.bot.ai.BallisticSolver.SegmentCollision;

/** First sight between opposing routes and viewing angles exposed on entry to an area. */
final class EncounterAnalysis {
    private final SegmentCollision solid;
    private final Map<Long,Boolean> visibility = new HashMap<>();
    final Map<Integer,NavArea> contact = new HashMap<>();
    private final Map<Integer, Set<NavArea>> approaches = new HashMap<>();

    // Use the actual hiding position, since a corner can be hidden when its area center is visible.
    boolean newlyExposed(double x, double y, double z, NavArea lane) {
        for (var previous : approaches.getOrDefault(lane.id(), Set.of())) {
            if (solid.isBlocked(x,y,z,previous.centerX(),eye(previous),previous.centerZ())) return true;
        }
        return false;
    }

    EncounterAnalysis(RouteAnalysis routes, SegmentCollision solid) {
        this.solid = solid;
        for (var lane : routes.lanes) {
            for (int i = 1; i < lane.path().size(); i++) {
                var step = lane.path().get(i);
                approaches.computeIfAbsent(step.area().id(), k -> new LinkedHashSet<>())
                        .add(lane.path().get(i-1).area());
            }
        }
        for (var t : routes.lanes) {
            if (!t.team().equals("T")) continue;
            for (var ct : routes.lanes) {
                if (ct.team().equals("CT")) trace(t.path(),ct.path());
            }
        }
    }

    boolean visible(NavArea a, NavArea b) {
        if (a.id() == b.id()) return true;
        long key = ((long)Math.min(a.id(),b.id()) << 32) | (Math.max(a.id(),b.id()) & 0xffffffffL);
        return visibility.computeIfAbsent(key, ignored ->
                Math.hypot(a.centerX()-b.centerX(),a.centerZ()-b.centerZ()) <= 48
                && !solid.isBlocked(a.centerX(),eye(a),a.centerZ(),b.centerX(),eye(b),b.centerZ()));
    }

    private static double eye(NavArea a) {
        return a.y() + (a.flags().contains("CROUCH") ? 1.27 : 1.62);
    }

    // Advance to the next arrival event. The earlier team holds its destination.
    private void trace(List<RouteAnalysis.Step> attack, List<RouteAnalysis.Step> defense) {
        int i = 0, j = 0;
        while (true) {
            NavArea a = attack.get(i).area(), b = defense.get(j).area();
            if (visible(a,b)) {
                if (a != b) {
                    contact.putIfAbsent(a.id(), b);
                    contact.putIfAbsent(b.id(), a);
                } else {
                    if (j > 0) contact.putIfAbsent(a.id(), defense.get(j-1).area());
                    else if (i > 0) contact.putIfAbsent(a.id(), attack.get(i-1).area());
                }
                break;
            }
            double t = i+1 < attack.size() ? attack.get(i+1).cost() : Double.POSITIVE_INFINITY;
            double ct = j+1 < defense.size() ? defense.get(j+1).cost() : Double.POSITIVE_INFINITY;
            if (!Double.isFinite(Math.min(t,ct))) break;
            if (t <= ct) i++;
            if (ct <= t) j++;
        }
    }
}
