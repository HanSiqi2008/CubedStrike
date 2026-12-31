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

    static boolean usable(NavArea a) {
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
                double next = v.distance + RouteAnalysis.edgeCost(a, b, edge);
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
        return analyze(mesh, solid, ignored -> {});
    }

    public static List<TacticalPoint> analyze(NavMesh mesh, BallisticSolver.SegmentCollision solid,
                                               java.util.function.Consumer<String> progress) {
        progress.accept("[1/5] 计算双方到达代价、进攻与回防路线");
        var routes = RouteAnalysis.build(mesh, solid);
        progress.accept("[2/5] " + routes.lanes.size() + " 条路线，" + routes.gates.size()
                + " 个瓶颈候选，计算首次接敌视线");
        var encounters = new EncounterAnalysis(routes, solid);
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
        progress.accept("[3/5] 采样掩体与射界，共 " + reachable.size() + " 个可达区域");
        int completed = 0;
        for (NavArea a : reachable) {
            if (++completed % 250 == 0) progress.accept("射界采样 " + completed + "/" + reachable.size());
            if (a.flags().contains("CT_SPAWN") || a.flags().contains("T_SPAWN")) continue;
            var gate = routes.gates.get(a.id());
            var contact = encounters.contact.get(a.id());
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
            var samples = samples(a);
            if (gate != null) samples.add(new Position(gate.x(), gate.z()));
            for (Position sample : samples) {
                double x = sample.x, z = sample.z;
                boolean center = x == a.centerX() && z == a.centerZ();
                double eye = a.y() + (a.flags().contains("CROUCH") ? 1.27 : 1.62);
                int blocked = 0, low = 0;
                for (int i = 0; i < 8; i++) {
                    double angle = i * Math.PI / 4, px = x + 1.65 * Math.cos(angle), pz = z + 1.65 * Math.sin(angle);
                    if (solid.isBlocked(x, eye, z, px, eye, pz)) blocked++;
                    else if (solid.isBlocked(x, a.y()+0.9, z, px, a.y()+0.9, pz)) low++;
                }
                if (blocked == 8) continue;
                var views = new ArrayList<NavArea>();
                // Full center-to-center visibility within the tactical radius. For
                // off-center hiding spots, test approaches as well as distance strata.
                int count = center ? nearby.size() : Math.min(32, nearby.size());
                for (int i = 0; i < count; i++) {
                    NavArea b = nearby.get(i * (nearby.size()-1) / Math.max(1, count-1));
                    if (center ? encounters.visible(a,b)
                            : !solid.isBlocked(x, eye, z, b.centerX(), b.y()+1.35, b.centerZ())) views.add(b);
                }
                if (views.isEmpty()) continue;
                views.sort(Comparator.comparingDouble(b -> Math.hypot(x-b.centerX(), z-b.centerZ())));
                NavArea far = views.getLast();
                double range = Math.hypot(x-far.centerX(), z-far.centerZ());
                double cover = (blocked + low * 0.65) / 8.0;
                var lanes = views.stream().filter(b -> routes.traffic.containsKey(b.id())).toList();
                var watch = views.stream().sorted(Comparator.comparingInt((NavArea b) ->
                        routes.traffic.getOrDefault(b.id(),0)).reversed()).limit(16).map(NavArea::id).toList();
                boolean crouch = a.flags().contains("CROUCH");
                var spot = new Sample(a, x, z, eye, side, cover, range, watch, escape, crouch);
                NavArea approach = lanes.stream().filter(b -> t.containsKey(b.id()) && distance(a,b) >= 3)
                        .min(Comparator.comparingDouble(b -> t.get(b.id()))).orElse(far);
                if (gate != null && x == gate.x() && z == gate.z()) {
                    // Face through the gate, using a visible downstream step on an attack lane.
                    NavArea forward = downstream(routes, a, views, x, z, eye, solid);
                    spot.add(candidates, "CHOKE_POINT", forward != null ? forward : approach, gate.score());
                }
                if (center && contact != null && views.contains(contact)) {
                    spot.add(candidates, "ENCOUNTER", contact, 0.75 + Math.min(0.25, routes.traffic.getOrDefault(a.id(),0)*0.03));
                }
                if (center && exits >= 3 && routes.traffic.containsKey(a.id()) && gate == null) {
                    int branches = branches(mesh, a);
                    if (branches >= 3) spot.add(candidates, "JUNCTION", approach, 0.45 + 0.05*branches);
                    if (Math.abs(ct.getOrDefault(a.id(), Double.POSITIVE_INFINITY)
                            - t.getOrDefault(a.id(), Double.POSITIVE_INFINITY)) <= 9)
                        spot.add(candidates, "MID_CONTROL", approach, 0.6 + cover);
                }
                if (lanes.isEmpty()) continue;
                if (cover >= 0.35) spot.add(candidates, "COVER", approach, cover);
                NavArea farLane = lanes.getLast();
                double laneRange = Math.hypot(x - farLane.centerX(), z - farLane.centerZ());
                if (laneRange >= 22 && cover >= 0.22 && escape >= 0)
                    spot.add(candidates, "SNIPER_SPOT", farLane, laneRange/80 + cover);
                if (blocked >= 3 && escape >= 0) {
                    for (NavArea entry : lanes) {
                        double d = Math.hypot(x-entry.centerX(), z-entry.centerZ());
                        if (d >= 2 && d <= 12 && encounters.newlyExposed(x,eye,z,entry)) {
                            spot.add(candidates, "RAT_SPOT", entry, cover + 0.1);
                            break;
                        }
                    }
                }
                if (ct.containsKey(a.id()) && cover > 0 && escape >= 0) {
                    var site = sites.stream().filter(s -> s.placeName().matches("SITE_[A-Z]") && (distance(a,s) < 18
                            || (distance(a,s) <= 23 && cover >= 0.5 && views.contains(s)))
                            && Math.abs(a.y()-s.y()) < 5).min(Comparator.comparingDouble(s -> distance(a,s)));
                    site.ifPresent(s -> spot.add(candidates, "HOLD_" + s.placeName().substring(5),
                            approach, cover + Math.max(0,18-distance(a,s))/36));
                }
            }
        }
        progress.accept("[4/5] 筛选 " + candidates.size() + " 个候选点，合并相邻重复用途");
        var result = new ArrayList<TacticalPoint>();
        for (var p : mesh.points()) if (!p.generated() && p.fits(mesh.area(p.areaId()))) result.add(p);
        candidates.sort(Comparator.comparingDouble(TacticalPoint::score).reversed());
        for (var p : candidates) keep(result, p);
        progress.accept("[5/5] 验证烟、火、闪、雷的可用投掷来源");
        for (var p : List.copyOf(result)) {
            if (!p.generated() || !(p.type().equals("CHOKE_POINT") || p.type().equals("ENCOUNTER"))) continue;
            var fromIds = new ArrayList<Integer>();
            var sources = reachable.stream().filter(a -> {
                double d = Math.hypot(a.centerX()-p.x(), a.centerZ()-p.z());
                return d >= 8 && d <= 25 && Math.abs(a.y()-p.y()) <= 6;
            }).sorted(Comparator.comparingInt((NavArea a) -> routes.traffic.getOrDefault(a.id(),0)).reversed()
                    .thenComparingInt(NavArea::id)).limit(24).toList();
            for (NavArea from : sources) {
                if (fromIds.stream().anyMatch(id -> distance(mesh.area(id),from) < 4)) continue;
                if (BallisticSolver.solveThrow(from.centerX(), from.y()+(from.flags().contains("CROUCH") ? 1.2 : 1.55),
                        from.centerZ(), p.x(), p.y()+0.25, p.z(), solid).isPresent()) {
                    fromIds.add(from.id());
                    if (fromIds.size() == 3) break;
                }
            }
            if (fromIds.isEmpty()) continue;
            var types = p.type().equals("CHOKE_POINT") ? List.of("SMOKE_SPOT","MOLOTOV_SPOT")
                    : List.of("HE_SPOT","FLASH_SPOT");
            for (String type : types) keep(result, new TacticalPoint(type, p.areaId(), p.x(), p.y(), p.z(),
                    p.yaw(), p.pitch(), false, p.team(), p.score(), p.cover(), p.sightRange(), fromIds, -1, true));
        }
        return List.copyOf(result);
    }

    private static NavArea downstream(RouteAnalysis routes, NavArea area, List<NavArea> views, double x, double z, double eye,
                                      BallisticSolver.SegmentCollision solid) {
        NavArea best = null;
        NavArea portalTarget = null;
        double bestScore = Double.NEGATIVE_INFINITY;
        for (var lane : routes.lanes) {
            if (!lane.team().equals("T")) continue;
            var path = lane.path();
            for (int i = 0; i < path.size(); i++) {
                if (path.get(i).area() != area) continue;
                if (i+1 < path.size()) {
                    NavArea exit = path.get(i+1).area();
                    var edge = area.connectionTo(exit.id()).orElseThrow();
                    if (Math.hypot(edge.portalX()-x,edge.portalZ()-z) > 0.75
                            && !solid.isBlocked(x,eye,z,edge.portalX(),area.y()+1.35,edge.portalZ())) {
                        portalTarget = exit;
                    }
                }
                for (int j = i+1; j < path.size() && j <= i+6; j++) {
                    NavArea next = path.get(j).area();
                    double d = Math.hypot(next.centerX()-x, next.centerZ()-z);
                    if (d < 2 || !views.contains(next)) continue;
                    double score = -Math.abs(12-d) + Math.log1p(routes.traffic.getOrDefault(next.id(),0));
                    if (score > bestScore) {
                        bestScore = score;
                        best = next;
                    }
                }
            }
        }
        return best != null ? best : portalTarget;
    }

    // Adjacent fragments that immediately rejoin are a single exit from a small area.
    static int branches(NavMesh mesh, NavArea area) {
        var exits = new ArrayList<NavArea>();
        for (var edge : area.connections()) {
            NavArea next = mesh.area(edge.targetAreaId());
            if (!usable(next)) continue;
            if (area.maxX()-area.minX() < 4 && area.maxZ()-area.minZ() < 4
                    && exits.stream().anyMatch(b -> distance(b,next) <= 4
                    && b.connectionTo(next.id()).isPresent() && next.connectionTo(b.id()).isPresent())) continue;
            exits.add(next);
        }
        return exits.size();
    }

    private record Position(double x, double z) {}

    private static Set<Position> samples(NavArea a) {
        var result = new LinkedHashSet<Position>();
        result.add(new Position(a.centerX(), a.centerZ()));
        for (int x = a.minX(); ; x = Math.min(x+5,a.maxX())) {
            for (int z = a.minZ(); ; z = Math.min(z+5,a.maxZ())) {
                if (Math.hypot(x+0.5-a.centerX(),z+0.5-a.centerZ()) >= 1.2)
                    result.add(new Position(x+0.5,z+0.5));
                if (z == a.maxZ()) break;
            }
            if (x == a.maxX()) break;
        }
        return result;
    }

    private static long bucket(NavArea a, int dx, int dz) {
        int x = (int)Math.floor(a.centerX()/48) + dx, z = (int)Math.floor(a.centerZ()/48) + dz;
        return ((long)x << 32) | (z & 0xffffffffL);
    }

    private static void keep(List<TacticalPoint> result, TacticalPoint p) {
        int local = 0;
        boolean station = station(p.type());
        for (var old : result) {
            if (Math.abs(p.y()-old.y()) >= 2.5) continue;
            double d = Math.hypot(p.x()-old.x(),p.z()-old.z());
            boolean hold = p.type().startsWith("HOLD_");
            double separation = hold ? 6 : station ? 10 : 7;
            if (p.type().equals(old.type()) && (d < separation || old.areaId() == p.areaId())) return;
            if (station && !hold && station(old.type()) && d < 3 && ++local >= 2) return;
        }
        result.add(p);
    }

    private static boolean station(String type) {
        return type.equals("RAT_SPOT") || type.equals("SNIPER_SPOT") || type.startsWith("HOLD_")
                || type.equals("COVER") || type.equals("MID_CONTROL");
    }

    private record Sample(NavArea a, double x, double z, double eye, String side, double cover,
                          double range, List<Integer> watch, int escape, boolean crouch) {
        void add(List<TacticalPoint> list, String type, NavArea target, double score) {
            double dx = target.centerX()-x, dz = target.centerZ()-z;
            if (type.equals("CHOKE_POINT") && !watch.contains(target.id())) {
                var portal = a.connectionTo(target.id()).orElse(null);
                if (portal != null) {
                    dx = portal.portalX()-x;
                    dz = portal.portalZ()-z;
                }
            }
            float yaw = (float)Math.toDegrees(Math.atan2(-dx, dz));
            float pitch = (float)-Math.toDegrees(Math.atan2(target.y()+1.35-eye, Math.hypot(dx,dz)));
            var directed = new ArrayList<>(watch);
            directed.remove(Integer.valueOf(target.id()));
            directed.addFirst(target.id());
            list.add(new TacticalPoint(type, a.id(), x, a.y(), z, yaw, pitch, crouch,
                    type.startsWith("HOLD_") ? "CT" : side, Math.min(1, score), cover, range, directed, escape, true));
        }
    }
}
