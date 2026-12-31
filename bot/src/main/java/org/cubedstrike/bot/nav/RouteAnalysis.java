// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.bot.nav;

import java.util.*;
import org.cubedstrike.bot.ai.BallisticSolver.SegmentCollision;

/** Directed attack, defense and rotation routes, independent of previous bake output. */
final class RouteAnalysis {
    record Step(NavArea area, double cost) {}
    record Lane(String team, List<Step> path) {}
    record Gate(double x, double z, double width, double score) {}

    final Map<Integer, Gate> gates = new HashMap<>();
    final Map<Integer, Integer> traffic = new HashMap<>();
    final List<Lane> lanes = new ArrayList<>();
    private final NavMesh mesh;

    private RouteAnalysis(NavMesh mesh) {
        this.mesh = mesh;
    }

    static RouteAnalysis build(NavMesh mesh, SegmentCollision solid) {
        var routes = new RouteAnalysis(mesh);
        var sites = new TreeMap<String,List<NavArea>>();
        for (var a : mesh.areasWithFlag("BOMB_SITE")) {
            sites.computeIfAbsent(a.placeName(), k -> new ArrayList<>()).add(a);
        }
        for (String team : List.of("T", "CT")) {
            var destinations = sites.isEmpty()
                    ? List.of(mesh.areasWithFlag(team.equals("T") ? "CT_SPAWN" : "T_SPAWN"))
                    : sites.values();
            for (NavArea start : mesh.areasWithFlag(team + "_SPAWN")) {
                for (var goal : destinations) routes.trace(team, start, goal);
            }
        }
        for (var from : sites.entrySet()) {
            for (var to : sites.entrySet()) {
                if (!from.getKey().equals(to.getKey())) routes.trace("ROTATE", from.getValue().getFirst(), to.getValue());
            }
        }
        for (var lane : routes.lanes) routes.inspect(lane.path, solid);
        return routes;
    }

    private void trace(String team, NavArea start, List<NavArea> targets) {
        if (targets.isEmpty() || !TacticalAnalyzer.usable(start)) return;
        var goals = new HashSet<Integer>();
        for (var a : targets) goals.add(a.id());
        var prior = new HashSet<Integer>();
        double shortest = Double.POSITIVE_INFINITY;
        for (int attempt = 0; attempt < 3; attempt++) {
            var path = path(start, goals, prior, -1);
            if (path.size() == 1 && attempt == 0) lanes.add(new Lane(team, path));
            if (path.size() < 2) break;
            double cost = path.getLast().cost;
            if (cost > shortest * 1.5) break;
            shortest = Math.min(shortest, cost);
            boolean novel = false;
            for (int i = 1; i+1 < path.size(); i++) novel |= prior.add(path.get(i).area.id());
            if (attempt > 0 && !novel) break;
            lanes.add(new Lane(team, path));
            for (Step step : path) traffic.merge(step.area.id(), 1, Integer::sum);
        }
    }

    private List<Step> path(NavArea start, Set<Integer> goals, Set<Integer> prior, int forbidden) {
        var costs = new HashMap<Integer,Double>();
        var prev = new HashMap<Integer,NavArea>();
        var queue = new PriorityQueue<>(Comparator.comparingDouble(Step::cost).thenComparingInt(s -> s.area.id()));
        costs.put(start.id(), 0.0);
        queue.add(new Step(start, 0));
        while (!queue.isEmpty()) {
            var node = queue.remove();
            NavArea a = node.area;
            if (node.cost > costs.get(a.id())) continue;
            if (goals.contains(a.id())) {
                var result = new ArrayDeque<NavArea>();
                for (var p = a; p != null; p = prev.get(p.id())) result.addFirst(p);
                var steps = new ArrayList<Step>();
                double cost = 0;
                for (var p : result) {
                    if (!steps.isEmpty()) {
                        var before = steps.getLast().area;
                        cost += edgeCost(before, p, before.connectionTo(p.id()).orElseThrow());
                    }
                    steps.add(new Step(p, cost));
                }
                return steps;
            }
            for (var edge : a.connections()) {
                var b = mesh.area(edge.targetAreaId());
                if (!TacticalAnalyzer.usable(b) || b.id() == forbidden) continue;
                double next = node.cost + edgeCost(a,b,edge) * (prior.contains(b.id()) ? 3 : 1);
                if (next >= costs.getOrDefault(b.id(), Double.POSITIVE_INFINITY)) continue;
                costs.put(b.id(), next);
                prev.put(b.id(), a);
                queue.add(new Step(b,next));
            }
        }
        return List.of();
    }

    static double edgeCost(NavArea a, NavArea b, NavConnection edge) {
        double length = Math.hypot(a.centerX()-edge.portalX(), a.centerZ()-edge.portalZ())
                + Math.hypot(b.centerX()-edge.portalX(), b.centerZ()-edge.portalZ());
        return Math.max(1, Math.hypot(length, a.y()-b.y())) * edge.type().costMultiplier();
    }

    private void inspect(List<Step> steps, SegmentCollision solid) {
        for (int i = 1; i+1 < steps.size(); i++) {
            NavArea a = steps.get(i).area;
            NavArea prev = steps.get(i-1).area, next = steps.get(i+1).area;
            var in = prev.connectionTo(a.id()).orElseThrow();
            var out = a.connectionTo(next.id()).orElseThrow();
            double dx = out.portalX()-in.portalX(), dz = out.portalZ()-in.portalZ();
            double length = Math.hypot(dx,dz);
            if (length < 0.5) continue;
            double nx = -dz/length, nz = dx/length;
            double y = a.y()+1.1;
            double min = 4.6, x = 0, z = 0;
            // Measure perpendicular to motion at intervals along the actual portal crossing.
            int samples = (int)Math.clamp(Math.ceil(length), 1, 32);
            for (int k = 0; k < samples; k++) {
                double t = (k+0.5)/samples;
                double px = Math.clamp(in.portalX()+dx*t, a.minX()+0.4, a.maxX()+0.6);
                double pz = Math.clamp(in.portalZ()+dz*t, a.minZ()+0.4, a.maxZ()+0.6);
                double width = width(px,y,pz,nx,nz,solid);
                if (width < min) {
                    min = width;
                    x = px;
                    z = pz;
                }
            }
            if (min > 4.5) continue;
            double approach = Math.max(width(prev.centerX(),prev.y()+1.1,prev.centerZ(),nx,nz,solid),
                    width(next.centerX(),next.y()+1.1,next.centerZ(),nx,nz,solid));
            double narrowing = Math.max(0, 1-min/approach);
            var alternate = path(steps.getFirst().area, Set.of(steps.getLast().area.id()), Set.of(), a.id());
            double loss = alternate.isEmpty() ? 1 : Math.clamp((alternate.getLast().cost-steps.getLast().cost)/18,0,1);
            double flow = (double)traffic.get(a.id()) / lanes.size();
            if (loss < 0.1 && narrowing < 0.22 && flow < 0.25) continue;
            double score = 0.35*loss + 0.3*flow + 0.2*(1-min/5) + 0.15*narrowing;
            if (score >= 0.16) {
                gates.merge(a.id(), new Gate(x,z,min,score), (l,r) -> l.score >= r.score ? l : r);
            }
        }
    }

    private static double width(double x, double y, double z, double nx, double nz, SegmentCollision solid) {
        double span = 0;
        for (int side : new int[]{-1,1}) {
            double d = 0.25;
            while (d <= 5 && !solid.isBlocked(x,y,z,x+nx*d*side,y,z+nz*d*side)) d += 0.25;
            if (d <= 0.25 || d > 5) return 10;
            span += d;
        }
        return span;
    }
}
