// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.bot.nav;

import org.cubedstrike.bot.ai.BallisticSolver;
import java.util.*;

/** Deterministic analysis of a directed mesh. The caller supplies world collision queries. */
public final class TacticalAnalyzer {
    private TacticalAnalyzer() {}

    private record Visit(int id, double distance) {}

    private static double distance(NavArea a, NavArea b) {
        return Math.hypot(a.centerX() - b.centerX(), a.centerZ() - b.centerZ());
    }

    private static boolean usable(NavArea a) {
        return a != null && !a.flags().contains("AVOID");
    }

    // Multi-source Dijkstra. Distances are equivalent running blocks, not straight-line radii.
    static Map<Integer, Double> arrivals(NavMesh mesh, String spawn) {
        var result = new HashMap<Integer, Double>();
        var queue = new PriorityQueue<>(Comparator.comparingDouble(Visit::distance));
        for (NavArea a : mesh.areasWithFlag(spawn)) {
            if (!usable(a)) continue;
            result.put(a.id(), 0.0);
            queue.add(new Visit(a.id(), 0));
        }
        while (!queue.isEmpty()) {
            Visit v = queue.remove();
            if (v.distance > result.get(v.id)) continue;
            NavArea a = mesh.area(v.id);
            for (NavConnection edge : a.connections()) {
                NavArea b = mesh.area(edge.targetAreaId());
                if (!usable(b)) continue;
                double cost = Math.hypot(a.centerX() - edge.portalX(), a.centerZ() - edge.portalZ())
                        + Math.hypot(b.centerX() - edge.portalX(), b.centerZ() - edge.portalZ());
                double next = v.distance + Math.max(1, cost) * edge.type().costMultiplier();
                if (next < result.getOrDefault(b.id(), Double.POSITIVE_INFINITY)) {
                    result.put(b.id(), next);
                    queue.add(new Visit(b.id(), next));
                }
            }
        }
        return result;
    }

    /** Compare by site name because a full bake renumbers areas. Ignore route preferences here. */
    static Set<String> reachableSites(NavMesh mesh, String spawn) {
        var sites = new TreeSet<String>();
        var visited = new HashSet<Integer>();
        var queue = new ArrayDeque<>(mesh.areasWithFlag(spawn));
        while (!queue.isEmpty()) {
            var area = queue.remove();
            if (!visited.add(area.id())) continue;
            if (area.flags().contains("BOMB_SITE")) sites.add(area.placeName());
            for (var edge : area.connections()) {
                var next = mesh.area(edge.targetAreaId());
                if (next != null && !visited.contains(next.id())) queue.add(next);
            }
        }
        return sites;
    }

    public static int unreachableCount(NavMesh mesh) {
        var reached = new HashSet<Integer>();
        var queue = new ArrayDeque<>(mesh.areasWithFlag("CT_SPAWN"));
        queue.addAll(mesh.areasWithFlag("T_SPAWN"));
        while (!queue.isEmpty()) {
            var a = queue.remove();
            if (!reached.add(a.id())) continue;
            for (var link : a.connections()) {
                var next = mesh.area(link.targetAreaId());
                if (next != null && !reached.contains(next.id())) queue.add(next);
            }
        }
        return mesh.areaCount() - reached.size();
    }

    public static List<TacticalPoint> analyze(NavMesh mesh, BallisticSolver.SegmentCollision solid) {
        var ct = arrivals(mesh, "CT_SPAWN");
        var t = arrivals(mesh, "T_SPAWN");
        var candidates = new ArrayList<TacticalPoint>();
        var sites = mesh.areasWithFlag("BOMB_SITE");
        var reachable = mesh.areas().stream().filter(a -> usable(a)
                && (ct.containsKey(a.id()) || t.containsKey(a.id()))).toList();
        // A view sample is useful only if it watches a playable approach.
        var grid = new HashMap<Long, List<NavArea>>();
        for (NavArea a : reachable) {
            grid.computeIfAbsent(bucket(a, 0, 0), k -> new ArrayList<>()).add(a);
        }
        for (NavArea a : reachable) {
            if (a.flags().contains("CT_SPAWN") || a.flags().contains("T_SPAWN")) continue;
            double delta = ct.getOrDefault(a.id(), Double.POSITIVE_INFINITY)
                    - t.getOrDefault(a.id(), Double.POSITIVE_INFINITY);
            boolean contested = Math.abs(delta) <= 9;
            String side = !ct.containsKey(a.id()) ? "T" : !t.containsKey(a.id()) ? "CT" : "ANY";
            int exits = 0, escape = -1;
            for (var link : a.connections()) {
                NavArea b = mesh.area(link.targetAreaId());
                if (!usable(b)) continue;
                exits++;
                if (link.type() == NavLinkType.WALK && b.connectionTo(a.id()).isPresent()) escape = b.id();
            }
            if (exits == 0) continue;
            var nearby = new ArrayList<NavArea>();
            for (int i = -1; i <= 1; i++) for (int j = -1; j <= 1; j++) {
                for (NavArea b : grid.getOrDefault(bucket(a, i, j), List.of())) {
                    if (b != a && distance(a, b) <= 48 && Math.abs(a.y() - b.y()) <= 10) nearby.add(b);
                }
            }
            nearby.sort(Comparator.comparingDouble(b -> distance(a, b)));
            int width = Math.min(a.maxX() - a.minX(), a.maxZ() - a.minZ()) + 1;
            boolean choke = exits >= 2 && (width <= 3 || a.flags().contains("DOOR"))
                    && (contested || exits >= 3);
            double[][] samples = {{a.centerX(), a.centerZ()}, {a.minX()+0.5, a.minZ()+0.5},
                    {a.maxX()+0.5, a.maxZ()+0.5}, {a.minX()+0.5, a.maxZ()+0.5}, {a.maxX()+0.5, a.minZ()+0.5}};
            for (int k = 0; k < samples.length; k++) {
                double x = samples[k][0], z = samples[k][1];
                if (k != 0 && Math.hypot(x - a.centerX(), z - a.centerZ()) < 1.2) continue;
                double eye = a.y() + (a.flags().contains("CROUCH") ? 1.27 : 1.62);
                int blocked = 0, low = 0;
                for (int i = 0; i < 8; i++) {
                    double angle = i * Math.PI / 4, px = x + 1.65 * Math.cos(angle), pz = z + 1.65 * Math.sin(angle);
                    if (solid.isBlocked(x, eye, z, px, eye, pz)) blocked++;
                    else if (solid.isBlocked(x, a.y()+0.9, z, px, a.y()+0.9, pz)) low++;
                }
                if (blocked == 8) continue;
                var views = new ArrayList<NavArea>();
                // Stratify by distance so short and long lanes both get tested.
                int count = Math.min(16, nearby.size());
                for (int i = 0; i < count; i++) {
                    NavArea b = nearby.get(i * (nearby.size()-1) / Math.max(1, count-1));
                    if (!solid.isBlocked(x, eye, z, b.centerX(), b.y()+1.35, b.centerZ())) views.add(b);
                }
                if (views.isEmpty()) continue;
                views.sort(Comparator.comparingDouble(b -> Math.hypot(x-b.centerX(), z-b.centerZ())));
                NavArea far = views.getLast();
                double range = Math.hypot(x-far.centerX(), z-far.centerZ());
                double cover = (blocked + low * 0.65) / 8.0;
                var watch = views.stream().map(NavArea::id).toList();
                boolean crouch = a.flags().contains("CROUCH");
                var spot = new Sample(a, x, z, eye, side, cover, range, watch, escape, crouch);
                NavArea approach = views.stream().filter(b -> t.containsKey(b.id()) && distance(a,b) >= 3)
                        .min(Comparator.comparingDouble(b -> t.get(b.id()))).orElse(far);
                if (k == 0 && choke) spot.add(candidates, "CHOKE_POINT", approach, 0.5 + 0.1 * exits);
                if (k == 0 && contested && exits >= 2) {
                    spot.add(candidates, "ENCOUNTER", approach, 1 - Math.abs(delta)/18);
                    if (exits >= 3) spot.add(candidates, "MID_CONTROL", approach, 0.6 + cover);
                }
                if (cover >= 0.22) spot.add(candidates, "COVER", approach, cover);
                if (range >= 22 && cover > 0 && escape >= 0)
                    spot.add(candidates, "SNIPER_SPOT", far, range/80 + cover);
                if (blocked >= 3 && escape >= 0 && distance(a, views.getFirst()) < 12)
                    spot.add(candidates, "RAT_SPOT", views.getFirst(), cover + 0.1);
                if (ct.containsKey(a.id()) && cover > 0 && escape >= 0) {
                    var site = sites.stream().filter(s -> s.placeName().matches("SITE_[A-Z]") && distance(a,s) < 18
                            && Math.abs(a.y()-s.y()) < 5).min(Comparator.comparingDouble(s -> distance(a,s)));
                    site.ifPresent(s -> spot.add(candidates, "HOLD_" + s.placeName().substring(5),
                            approach, cover + (18-distance(a,s))/36));
                }
            }
        }
        var result = new ArrayList<TacticalPoint>();
        for (var p : mesh.points()) if (!p.generated() && p.fits(mesh.area(p.areaId()))) result.add(p);
        candidates.sort(Comparator.comparingDouble(TacticalPoint::score).reversed());
        for (var p : candidates) keep(result, p);
        // Utility anchors are impact targets. Require a viable arc from a visible approach.
        for (var p : List.copyOf(result)) {
            if (!p.generated() || !(p.type().equals("CHOKE_POINT") || p.type().equals("ENCOUNTER"))) continue;
            for (int id : p.watchAreas().reversed()) {
                NavArea from = mesh.area(id);
                double d = Math.hypot(from.centerX()-p.x(), from.centerZ()-p.z());
                if (d < 8 || d > 25) continue;
                if (BallisticSolver.solveThrow(from.centerX(), from.y()+1.55, from.centerZ(),
                        p.x(), p.y()+0.25, p.z(), solid).isPresent()) {
                    var types = p.type().equals("CHOKE_POINT") ? List.of("SMOKE_SPOT", "MOLOTOV_SPOT")
                            : List.of("HE_SPOT", "FLASH_SPOT");
                    for (String type : types) keep(result, new TacticalPoint(type, p.areaId(), p.x(), p.y(), p.z(),
                            p.yaw(), p.pitch(), false, p.team(), p.score(), p.cover(), p.sightRange(),
                            List.of(id), -1, true));
                }
                break;
            }
        }
        return List.copyOf(result);
    }

    private static long bucket(NavArea a, int dx, int dz) {
        int x = (int)Math.floor(a.centerX()/48) + dx, z = (int)Math.floor(a.centerZ()/48) + dz;
        return ((long)x << 32) | (z & 0xffffffffL);
    }

    private static void keep(List<TacticalPoint> result, TacticalPoint p) {
        int n = 0;
        for (var old : result) {
            if (!p.type().equals(old.type())) continue;
            if (++n >= 24 || (Math.abs(p.y()-old.y()) < 3 && Math.hypot(p.x()-old.x(), p.z()-old.z()) < 5)) return;
        }
        result.add(p);
    }

    private record Sample(NavArea a, double x, double z, double eye, String side, double cover,
                          double range, List<Integer> watch, int escape, boolean crouch) {
        void add(List<TacticalPoint> list, String type, NavArea target, double score) {
            double dx = target.centerX()-x, dz = target.centerZ()-z;
            float yaw = (float)Math.toDegrees(Math.atan2(-dx, dz));
            float pitch = (float)-Math.toDegrees(Math.atan2(target.y()+1.35-eye, Math.hypot(dx,dz)));
            list.add(new TacticalPoint(type, a.id(), x, a.y(), z, yaw, pitch, crouch,
                    type.startsWith("HOLD_") ? "CT" : side, Math.min(1, score), cover, range, watch, escape, true));
        }
    }
}
