// SPDX-License-Identifier: GPL-3.0-only
package org.cubedstrike.bot.nav;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Queue;
import java.util.Set;

/**
 * Polynomial-time rectilinear polygon partitioner (Ohtsuki / Imai-Asano / König's Theorem).
 *
 * <p>Given a single 4-connected component of unit grid cells {@code (x, z)} at a uniform
 * height, partitions the orthogonal polygon into a minimum (or near-minimum, in the presence
 * of holes) set of non-overlapping axis-aligned rectangles:</p>
 * <ol>
 *   <li>Identify all concave (reflex) grid vertices.</li>
 *   <li>Enumerate all interior horizontal and vertical chords connecting two concave vertices.</li>
 *   <li>Find a Maximum Independent Set (MIS) of the bipartite chord-intersection graph via
 *       Kuhn's maximum bipartite matching + König's theorem.</li>
 *   <li>Cut along all MIS chords, then resolve any remaining concave vertices with the shorter
 *       interior ray until hitting a boundary or existing cut.</li>
 *   <li>Extract each resulting connected region as a rectangle (with safe fallback if a saddle
 *       hole leaves a non-rectangular face).</li>
 * </ol>
 */
public final class RectilinearPartitioner {

    public record Rect(int minX, int maxX, int minZ, int maxZ) {
    }

    @FunctionalInterface
    public interface EdgePassableCheck {
        boolean canCross(int x1, int z1, int x2, int z2);
    }

    private record HChord(int z, int x1, int x2) {
    }

    private record VChord(int x, int z1, int z2) {
    }

    private RectilinearPartitioner() {
    }

    /**
     * Partitions a set of unit cells (possibly multiple disconnected components) into
     * non-overlapping rectangles without ever merging across disconnected components or
     * blocked edges.
     */
    public static List<Rect> partitionAll(
            final Set<Long> cells,
            final EdgePassableCheck edgeCheck
    ) {
        if (cells.isEmpty()) {
            return List.of();
        }
        final EdgePassableCheck check = edgeCheck != null ? edgeCheck : (x1, z1, x2, z2) -> true;
        final List<Rect> result = new ArrayList<>();
        final Set<Long> visited = new HashSet<>(cells.size());

        // Step 1: Split into 4-connected components respecting edge passability.
        for (final long start : cells) {
            if (!visited.add(start)) {
                continue;
            }
            final Set<Long> component = new HashSet<>();
            final Queue<Long> queue = new ArrayDeque<>();
            component.add(start);
            queue.add(start);
            while (!queue.isEmpty()) {
                final long cur = queue.poll();
                final int cx = unpackX(cur);
                final int cz = unpackZ(cur);
                final int[][] dirs = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
                for (final int[] d : dirs) {
                    final int nx = cx + d[0];
                    final int nz = cz + d[1];
                    final long nk = packXZ(nx, nz);
                    if (cells.contains(nk) && !visited.contains(nk)
                            && check.canCross(cx, cz, nx, nz)) {
                        visited.add(nk);
                        component.add(nk);
                        queue.add(nk);
                    }
                }
            }
            result.addAll(partitionComponent(component, check));
        }
        return result;
    }

    private static List<Rect> partitionComponent(
            final Set<Long> component,
            final EdgePassableCheck check
    ) {
        if (component.isEmpty()) {
            return List.of();
        }
        // Fast path: check if the entire component is already a single axis-aligned rectangle
        // with no internal blocked edges.
        int minX = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE;
        int minZ = Integer.MAX_VALUE;
        int maxZ = Integer.MIN_VALUE;
        for (final long k : component) {
            final int x = unpackX(k);
            final int z = unpackZ(k);
            if (x < minX) minX = x;
            if (x > maxX) maxX = x;
            if (z < minZ) minZ = z;
            if (z > maxZ) maxZ = z;
        }
        final int width = maxX - minX + 1;
        final int height = maxZ - minZ + 1;
        if ((long) width * height == component.size() && hasNoInternalBlockedEdges(component, minX, maxX, minZ, maxZ, check)) {
            return List.of(new Rect(minX, maxX, minZ, maxZ));
        }

        // Precompute internal blocked edges as initial cuts.
        // cutH(x, vz) separates cell (x, vz-1) and cell (x, vz).
        // cutV(vx, z) separates cell (vx-1, z) and cell (vx, z).
        final Set<Long> cutH = new HashSet<>();
        final Set<Long> cutV = new HashSet<>();
        for (final long k : component) {
            final int x = unpackX(k);
            final int z = unpackZ(k);
            if (component.contains(packXZ(x + 1, z)) && !check.canCross(x, z, x + 1, z)) {
                cutV.add(packXZ(x + 1, z));
            }
            if (component.contains(packXZ(x, z + 1)) && !check.canCross(x, z, x, z + 1)) {
                cutH.add(packXZ(x, z + 1));
            }
        }

        // Step 2: Identify all concave (reflex) grid vertices (vx, vz).
        final Set<Long> concaveVertices = new HashSet<>();
        final Set<Long> candidateVertices = new HashSet<>(component.size() * 2);
        for (final long k : component) {
            final int x = unpackX(k);
            final int z = unpackZ(k);
            candidateVertices.add(packXZ(x, z));
            candidateVertices.add(packXZ(x + 1, z));
            candidateVertices.add(packXZ(x, z + 1));
            candidateVertices.add(packXZ(x + 1, z + 1));
        }

        for (final long vk : candidateVertices) {
            final int vx = unpackX(vk);
            final int vz = unpackZ(vk);
            final boolean sw = component.contains(packXZ(vx - 1, vz - 1));
            final boolean se = component.contains(packXZ(vx, vz - 1));
            final boolean nw = component.contains(packXZ(vx - 1, vz));
            final boolean ne = component.contains(packXZ(vx, vz));
            final int count = (sw ? 1 : 0) + (se ? 1 : 0) + (nw ? 1 : 0) + (ne ? 1 : 0);
            if (count == 3) {
                concaveVertices.add(vk);
            } else if (count == 2 && ((sw && ne) || (se && nw))) {
                concaveVertices.add(vk);
            }
        }

        // Step 3: Enumerate interior horizontal and vertical effective chords between concave vertices.
        final List<HChord> hChords = new ArrayList<>();
        final List<VChord> vChords = new ArrayList<>();
        final List<long[]> concaveList = new ArrayList<>(concaveVertices.size());
        for (final long vk : concaveVertices) {
            concaveList.add(new long[]{unpackX(vk), unpackZ(vk)});
        }

        // Group by z for horizontal chords.
        concaveList.sort((a, b) -> {
            final int cmp = Long.compare(a[1], b[1]);
            return cmp != 0 ? cmp : Long.compare(a[0], b[0]);
        });
        for (int i = 0; i < concaveList.size(); i++) {
            final int x1 = (int) concaveList.get(i)[0];
            final int z = (int) concaveList.get(i)[1];
            for (int j = i + 1; j < concaveList.size() && concaveList.get(j)[1] == z; j++) {
                final int x2 = (int) concaveList.get(j)[0];
                if (isInteriorHChord(component, cutH, cutV, z, x1, x2)) {
                    hChords.add(new HChord(z, x1, x2));
                    break; // Nearest concave partner along this horizontal line.
                }
            }
        }

        // Group by x for vertical chords.
        concaveList.sort((a, b) -> {
            final int cmp = Long.compare(a[0], b[0]);
            return cmp != 0 ? cmp : Long.compare(a[1], b[1]);
        });
        for (int i = 0; i < concaveList.size(); i++) {
            final int x = (int) concaveList.get(i)[0];
            final int z1 = (int) concaveList.get(i)[1];
            for (int j = i + 1; j < concaveList.size() && concaveList.get(j)[0] == x; j++) {
                final int z2 = (int) concaveList.get(j)[1];
                if (isInteriorVChord(component, cutH, cutV, x, z1, z2)) {
                    vChords.add(new VChord(x, z1, z2));
                    break; // Nearest concave partner along this vertical line.
                }
            }
        }

        // Step 4: Maximum Independent Set of the bipartite chord-intersection graph (König's theorem).
        final int nH = hChords.size();
        final int nV = vChords.size();
        final List<List<Integer>> adj = new ArrayList<>(nH);
        for (int i = 0; i < nH; i++) {
            final HChord h = hChords.get(i);
            final List<Integer> hits = new ArrayList<>();
            for (int j = 0; j < nV; j++) {
                final VChord v = vChords.get(j);
                if (v.x() >= h.x1() && v.x() <= h.x2() && h.z() >= v.z1() && h.z() <= v.z2()) {
                    hits.add(j);
                }
            }
            adj.add(hits);
        }

        final int[] matchV = new int[nV];
        final int[] matchH = new int[nH];
        Arrays.fill(matchV, -1);
        Arrays.fill(matchH, -1);
        for (int i = 0; i < nH; i++) {
            final boolean[] seenV = new boolean[nV];
            kuhnDfs(i, adj, matchV, matchH, seenV);
        }

        // König's theorem: alternate BFS/DFS from unmatched H vertices.
        final boolean[] visH = new boolean[nH];
        final boolean[] visV = new boolean[nV];
        final Queue<Integer> q = new ArrayDeque<>();
        for (int i = 0; i < nH; i++) {
            if (matchH[i] == -1) {
                visH[i] = true;
                q.add(i);
            }
        }
        while (!q.isEmpty()) {
            final int u = q.poll();
            for (final int v : adj.get(u)) {
                if (!visV[v]) {
                    visV[v] = true;
                    final int matchedU = matchV[v];
                    if (matchedU != -1 && !visH[matchedU]) {
                        visH[matchedU] = true;
                        q.add(matchedU);
                    }
                }
            }
        }

        // MIS = {h in H : visH[h]} U {v in V : !visV[v]}
        final Set<Long> resolvedConcave = new HashSet<>();
        for (int i = 0; i < nH; i++) {
            if (visH[i]) {
                final HChord h = hChords.get(i);
                for (int x = h.x1(); x < h.x2(); x++) {
                    cutH.add(packXZ(x, h.z()));
                }
                resolvedConcave.add(packXZ(h.x1(), h.z()));
                resolvedConcave.add(packXZ(h.x2(), h.z()));
            }
        }
        for (int j = 0; j < nV; j++) {
            if (!visV[j]) {
                final VChord v = vChords.get(j);
                for (int z = v.z1(); z < v.z2(); z++) {
                    cutV.add(packXZ(v.x(), z));
                }
                resolvedConcave.add(packXZ(v.x(), v.z1()));
                resolvedConcave.add(packXZ(v.x(), v.z2()));
            }
        }

        // Step 5: Resolve any remaining concave vertices with the shorter interior ray.
        for (final long vk : concaveVertices) {
            if (resolvedConcave.contains(vk)) {
                continue;
            }
            final int vx = unpackX(vk);
            final int vz = unpackZ(vk);
            resolveRemainingConcave(component, cutH, cutV, vx, vz);
        }

        // Step 6: Extract connected sub-regions bounded by cutH and cutV.
        final List<Rect> rects = new ArrayList<>();
        final Set<Long> extracted = new HashSet<>(component.size());
        for (final long start : component) {
            if (!extracted.add(start)) {
                continue;
            }
            final Set<Long> face = new HashSet<>();
            final Queue<Long> fq = new ArrayDeque<>();
            face.add(start);
            fq.add(start);
            int fMinX = unpackX(start);
            int fMaxX = fMinX;
            int fMinZ = unpackZ(start);
            int fMaxZ = fMinZ;

            while (!fq.isEmpty()) {
                final long cur = fq.poll();
                final int x = unpackX(cur);
                final int z = unpackZ(cur);
                // East: (x+1, z) separated by cutV(x+1, z)
                if (component.contains(packXZ(x + 1, z)) && !cutV.contains(packXZ(x + 1, z))
                        && extracted.add(packXZ(x + 1, z))) {
                    final long nk = packXZ(x + 1, z);
                    face.add(nk);
                    fq.add(nk);
                    if (x + 1 > fMaxX) fMaxX = x + 1;
                }
                // West: (x-1, z) separated by cutV(x, z)
                if (component.contains(packXZ(x - 1, z)) && !cutV.contains(packXZ(x, z))
                        && extracted.add(packXZ(x - 1, z))) {
                    final long nk = packXZ(x - 1, z);
                    face.add(nk);
                    fq.add(nk);
                    if (x - 1 < fMinX) fMinX = x - 1;
                }
                // South: (x, z+1) separated by cutH(x, z+1)
                if (component.contains(packXZ(x, z + 1)) && !cutH.contains(packXZ(x, z + 1))
                        && extracted.add(packXZ(x, z + 1))) {
                    final long nk = packXZ(x, z + 1);
                    face.add(nk);
                    fq.add(nk);
                    if (z + 1 > fMaxZ) fMaxZ = z + 1;
                }
                // North: (x, z-1) separated by cutH(x, z)
                if (component.contains(packXZ(x, z - 1)) && !cutH.contains(packXZ(x, z))
                        && extracted.add(packXZ(x, z - 1))) {
                    final long nk = packXZ(x, z - 1);
                    face.add(nk);
                    fq.add(nk);
                    if (z - 1 < fMinZ) fMinZ = z - 1;
                }
            }

            final int fw = fMaxX - fMinX + 1;
            final int fh = fMaxZ - fMinZ + 1;
            if ((long) fw * fh == face.size()) {
                rects.add(new Rect(fMinX, fMaxX, fMinZ, fMaxZ));
            } else {
                // Rare fallback for degenerate saddle holes: greedy-slice just this face.
                rects.addAll(greedySliceFallback(face));
            }
        }

        return rects;
    }

    private static void resolveRemainingConcave(
            final Set<Long> component,
            final Set<Long> cutH,
            final Set<Long> cutV,
            final int vx,
            final int vz
    ) {
        final boolean sw = component.contains(packXZ(vx - 1, vz - 1));
        final boolean se = component.contains(packXZ(vx, vz - 1));
        final boolean nw = component.contains(packXZ(vx - 1, vz));
        final boolean ne = component.contains(packXZ(vx, vz));

        // Determine the two inward ray directions from this reflex corner.
        // If NE is missing -> interior extends West (x-1) and South (z-1), etc.
        int hDir = 0; // +1 for east, -1 for west
        int vDir = 0; // +1 for south, -1 for north
        if (!ne && sw && se && nw) {
            hDir = -1;
            vDir = -1;
        } else if (!nw && sw && se && ne) {
            hDir = 1;
            vDir = -1;
        } else if (!se && sw && nw && ne) {
            hDir = -1;
            vDir = 1;
        } else if (!sw && se && nw && ne) {
            hDir = 1;
            vDir = 1;
        } else {
            // Diagonal saddle: cut horizontally if interior, else vertically.
            if (sw && ne) {
                cutV.add(packXZ(vx, vz - 1));
                cutV.add(packXZ(vx, vz));
            } else {
                cutH.add(packXZ(vx - 1, vz));
                cutH.add(packXZ(vx, vz));
            }
            return;
        }

        // Measure ray length along horizontal vs vertical until hitting boundary or existing cut.
        final List<Long> hRay = traceHRay(component, cutH, cutV, vx, vz, hDir);
        final List<Long> vRay = traceVRay(component, cutH, cutV, vx, vz, vDir);

        if (hRay.isEmpty() && vRay.isEmpty()) {
            return;
        }
        if (vRay.isEmpty() || (!hRay.isEmpty() && hRay.size() <= vRay.size())) {
            cutH.addAll(hRay);
        } else {
            cutV.addAll(vRay);
        }
    }

    private static List<Long> traceHRay(
            final Set<Long> component,
            final Set<Long> cutH,
            final Set<Long> cutV,
            final int startVx,
            final int vz,
            final int dir
    ) {
        final List<Long> segs = new ArrayList<>();
        int vx = startVx;
        while (true) {
            final int cellX = dir > 0 ? vx : vx - 1;
            if (!component.contains(packXZ(cellX, vz - 1)) || !component.contains(packXZ(cellX, vz))) {
                break;
            }
            if (segs.size() > 0 && (cutV.contains(packXZ(vx, vz - 1)) || cutV.contains(packXZ(vx, vz)))) {
                break;
            }
            final long seg = packXZ(cellX, vz);
            if (cutH.contains(seg)) {
                break;
            }
            segs.add(seg);
            vx += dir;
        }
        return segs;
    }

    private static List<Long> traceVRay(
            final Set<Long> component,
            final Set<Long> cutH,
            final Set<Long> cutV,
            final int vx,
            final int startVz,
            final int dir
    ) {
        final List<Long> segs = new ArrayList<>();
        int vz = startVz;
        while (true) {
            final int cellZ = dir > 0 ? vz : vz - 1;
            if (!component.contains(packXZ(vx - 1, cellZ)) || !component.contains(packXZ(vx, cellZ))) {
                break;
            }
            if (segs.size() > 0 && (cutH.contains(packXZ(vx - 1, vz)) || cutH.contains(packXZ(vx, vz)))) {
                break;
            }
            final long seg = packXZ(vx, cellZ);
            if (cutV.contains(seg)) {
                break;
            }
            segs.add(seg);
            vz += dir;
        }
        return segs;
    }

    private static boolean isInteriorHChord(
            final Set<Long> component,
            final Set<Long> cutH,
            final Set<Long> cutV,
            final int z,
            final int x1,
            final int x2
    ) {
        if (x2 <= x1) {
            return false;
        }
        for (int x = x1; x < x2; x++) {
            if (!component.contains(packXZ(x, z - 1)) || !component.contains(packXZ(x, z))) {
                return false;
            }
            if (cutH.contains(packXZ(x, z))) {
                return false;
            }
            if (x > x1 && (cutV.contains(packXZ(x, z - 1)) || cutV.contains(packXZ(x, z)))) {
                return false;
            }
        }
        return true;
    }

    private static boolean isInteriorVChord(
            final Set<Long> component,
            final Set<Long> cutH,
            final Set<Long> cutV,
            final int x,
            final int z1,
            final int z2
    ) {
        if (z2 <= z1) {
            return false;
        }
        for (int z = z1; z < z2; z++) {
            if (!component.contains(packXZ(x - 1, z)) || !component.contains(packXZ(x, z))) {
                return false;
            }
            if (cutV.contains(packXZ(x, z))) {
                return false;
            }
            if (z > z1 && (cutH.contains(packXZ(x - 1, z)) || cutH.contains(packXZ(x, z)))) {
                return false;
            }
        }
        return true;
    }

    private static boolean kuhnDfs(
            final int u,
            final List<List<Integer>> adj,
            final int[] matchV,
            final int[] matchH,
            final boolean[] seenV
    ) {
        for (final int v : adj.get(u)) {
            if (seenV[v]) {
                continue;
            }
            seenV[v] = true;
            if (matchV[v] == -1 || kuhnDfs(matchV[v], adj, matchV, matchH, seenV)) {
                matchV[v] = u;
                matchH[u] = v;
                return true;
            }
        }
        return false;
    }

    private static boolean hasNoInternalBlockedEdges(
            final Set<Long> component,
            final int minX, final int maxX,
            final int minZ, final int maxZ,
            final EdgePassableCheck check
    ) {
        for (int x = minX; x <= maxX; x++) {
            for (int z = minZ; z <= maxZ; z++) {
                if (x < maxX && !check.canCross(x, z, x + 1, z)) {
                    return false;
                }
                if (z < maxZ && !check.canCross(x, z, x, z + 1)) {
                    return false;
                }
            }
        }
        return true;
    }

    private static List<Rect> greedySliceFallback(final Set<Long> face) {
        final List<Rect> out = new ArrayList<>();
        final Set<Long> rem = new HashSet<>(face);
        final List<long[]> coords = new ArrayList<>(face.size());
        for (final long k : face) {
            coords.add(new long[]{unpackX(k), unpackZ(k)});
        }
        coords.sort((a, b) -> {
            final int cmp = Long.compare(a[0], b[0]);
            return cmp != 0 ? cmp : Long.compare(a[1], b[1]);
        });
        for (final long[] c : coords) {
            final int sx = (int) c[0];
            final int sz = (int) c[1];
            if (!rem.contains(packXZ(sx, sz))) {
                continue;
            }
            int ex = sx;
            while (rem.contains(packXZ(ex + 1, sz))) {
                ex++;
            }
            int ez = sz;
            while (true) {
                boolean ok = true;
                for (int x = sx; x <= ex; x++) {
                    if (!rem.contains(packXZ(x, ez + 1))) {
                        ok = false;
                        break;
                    }
                }
                if (!ok) break;
                ez++;
            }
            out.add(new Rect(sx, ex, sz, ez));
            for (int x = sx; x <= ex; x++) {
                for (int z = sz; z <= ez; z++) {
                    rem.remove(packXZ(x, z));
                }
            }
        }
        return out;
    }

    public static long packXZ(final int x, final int z) {
        return (((long) x) << 32) | (z & 0xFFFFFFFFL);
    }

    private static int unpackX(final long key) {
        return (int) (key >> 32);
    }

    private static int unpackZ(final long key) {
        return (int) key;
    }
}
